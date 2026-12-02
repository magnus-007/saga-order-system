package dev.sagaorders.messaging;

import io.opentelemetry.context.Scope;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Publishes committed outbox rows (spec section 9). One thread per service, every 200 ms:
 * claim up to 100 unpublished rows with FOR UPDATE SKIP LOCKED, send them, and mark each
 * published only after the broker acknowledges it. A failed send stops the batch so later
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

    /**
     * Returns how many rows were published. The whole batch is handed to the producer at once
     * and the acknowledgements are awaited in order afterwards (ADR-0013): one round trip per
     * batch instead of one per message. Order per orderId is unchanged: all of an order's
     * messages share a partition, and the idempotent producer keeps a partition's order across
     * retries. Rows are marked published up to the first failure; that row's attempts go up and
     * it and everything after it are retried next cycle (a copy that did arrive is deduplicated).
     */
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
        List<List<CompletableFuture<?>>> acks = new ArrayList<>(rows.size());
        for (Row row : rows) {
            List<CompletableFuture<?>> forRow = new ArrayList<>(2);
            try (var a = MDC.putCloseable("orderId", row.key());
                 var b = MDC.putCloseable("messageId", row.id().toString())) {
                forRow.add(send(row));
                if (props.test().duplicatePublish()) {
                    forRow.add(send(row)); // failure-matrix row 5: every message delivered twice
                }
            } catch (RuntimeException e) {
                forRow.add(CompletableFuture.failedFuture(e)); // e.g. the producer's buffer is full
            }
            acks.add(forRow);
        }

        long deadline = System.nanoTime() + props.relay().sendTimeout().toNanos();
        List<UUID> published = new ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            try {
                for (CompletableFuture<?> ack : acks.get(i)) {
                    ack.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                }
            } catch (Exception e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                log.warn("Publishing outbox row {} to {} failed; retrying next cycle: {}", row.id(), row.topic(),
                        e instanceof ExecutionException ee ? ee.getCause().toString() : e.toString());
                jdbc.sql("UPDATE outbox SET attempts = attempts + 1 WHERE id = :id").param("id", row.id()).update();
                break;
            }
            published.add(row.id());
        }
        if (!published.isEmpty()) {
            jdbc.sql("UPDATE outbox SET published_at = now() WHERE id IN (:ids)").param("ids", published).update();
        }
        return published.size();
    }

    private CompletableFuture<?> send(Row row) {
        ProducerRecord<String, String> record = new ProducerRecord<>(row.topic(), row.key(), row.payload());
        if (row.traceParent() != null) {
            record.headers().add(TraceContext.HEADER, row.traceParent().getBytes(StandardCharsets.US_ASCII));
        }
        // With the OpenTelemetry agent, the producer span becomes a child of the saved trace.
        try (Scope ignored = TraceContext.restore(row.traceParent()).makeCurrent()) {
            return kafka.send(record);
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
