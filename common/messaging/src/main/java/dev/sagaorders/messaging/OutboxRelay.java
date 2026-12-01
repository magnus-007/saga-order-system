package dev.sagaorders.messaging;

import io.opentelemetry.context.Scope;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Publishes committed outbox rows (spec section 9). One thread per service, every 200 ms:
 * claim up to 100 unpublished rows with FOR UPDATE SKIP LOCKED, send each, and mark it
 * published only after the broker acknowledges. A failed send stops the batch so later
 * messages for the same order never overtake it; the row is retried next cycle.
 */
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    record Row(UUID id, String topic, String key, String payload, String traceParent) {
    }

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final MessagingProperties props;

    public OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate tx,
                       MessagingProperties props) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.tx = tx;
        this.props = props;
    }

    @Scheduled(fixedDelayString = "${saga.messaging.relay.interval:PT0.2S}")
    public void relay() {
        if (!props.relay().enabled()) {
            return;
        }
        try {
            Integer sent;
            do {
                sent = tx.execute(s -> publishBatch());
            } while (sent != null && sent == props.relay().batchSize());
        } catch (RuntimeException e) {
            log.warn("Outbox relay cycle failed; will retry: {}", e.toString());
        }
    }

    /** Returns how many rows were published. */
    public int publishBatch() {
        List<Row> rows = jdbc.sql("""
                        SELECT id, topic, message_key, payload::text, trace_parent FROM outbox
                        WHERE published_at IS NULL
                        ORDER BY created_at, id
                        LIMIT :limit
                        FOR UPDATE SKIP LOCKED""")
                .param("limit", props.relay().batchSize())
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5)))
                .list();
        int published = 0;
        for (Row row : rows) {
            try {
                send(row);
                if (props.test().duplicatePublish()) {
                    send(row); // failure-matrix row 5: every message delivered twice
                }
            } catch (Exception e) {
                log.warn("Publishing outbox row {} to {} failed; retrying next cycle: {}", row.id(), row.topic(),
                        e.toString());
                jdbc.sql("UPDATE outbox SET attempts = attempts + 1 WHERE id = :id").param("id", row.id()).update();
                break;
            }
            jdbc.sql("UPDATE outbox SET published_at = now() WHERE id = :id").param("id", row.id()).update();
            published++;
        }
        return published;
    }

    private void send(Row row) throws Exception {
        ProducerRecord<String, String> record = new ProducerRecord<>(row.topic(), row.key(), row.payload());
        if (row.traceParent() != null) {
            record.headers().add(TraceContext.HEADER, row.traceParent().getBytes(StandardCharsets.US_ASCII));
        }
        // With the OpenTelemetry agent, the producer span becomes a child of the saved trace.
        try (Scope ignored = TraceContext.restore(row.traceParent()).makeCurrent()) {
            kafka.send(record).get(props.relay().sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    /** Published rows older than the retention are deleted nightly (spec section 9). */
    @Scheduled(cron = "${saga.messaging.cleanup-cron:0 30 3 * * *}", zone = "UTC")
    public void deleteOldPublishedRows() {
        Duration keep = props.retention();
        int deleted = jdbc.sql("DELETE FROM outbox WHERE published_at < now() - make_interval(secs => :secs)")
                .param("secs", keep.toSeconds())
                .update();
        if (deleted > 0) {
            log.info("Deleted {} published outbox rows older than {}", deleted, keep);
        }
    }
}
