package dev.sagaorders.order.messaging;

import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.InboundProcessor;
import dev.sagaorders.messaging.MessageCodec;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.order.api.ApiTestBase;
import dev.sagaorders.order.application.SagaOrchestrator;
import dev.sagaorders.testsupport.TestJwt;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Spec section 11 metrics, recorded only for changes that commit. */
class SagaMetricsTest extends ApiTestBase {

    @Autowired
    InboundProcessor processor;
    @Autowired
    SagaOrchestrator orchestrator;
    @Autowired
    MessageCodec codec;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void catalog() {
        api.put("/admin/v1/catalog/BOOK-001", "{\"unitPriceMinor\":49900,\"currency\":\"INR\",\"active\":true}")
                .bearer(TestJwt.admin(AUDIENCE)).send();
    }

    @Test
    void aConfirmedSagaCountsAsStartedAndCompletedWithItsDuration() {
        double started = counter("saga.started");
        double completed = counter("saga.completed");
        long timed = durations("CONFIRMED");

        UUID orderId = place();
        assertThat(counter("saga.started")).isEqualTo(started + 1);
        reply(orderId, MessageTypes.RESERVE_STOCK, MessageTypes.STOCK_RESERVED, Map.of("reservationId", UUID.randomUUID().toString()));
        reply(orderId, MessageTypes.CHARGE_PAYMENT, MessageTypes.PAYMENT_CHARGED,
                Map.of("paymentId", UUID.randomUUID().toString(), "providerRef", "ref"));
        reply(orderId, MessageTypes.COMMIT_STOCK, MessageTypes.STOCK_COMMITTED, Map.of());

        assertThat(counter("saga.completed")).isEqualTo(completed + 1);
        assertThat(durations("CONFIRMED")).isEqualTo(timed + 1);
    }

    @Test
    void aCancelledSagaCountsAsCompensatedByReason() {
        double declined = meters.counter("saga.compensated", "reason", "PAYMENT_DECLINED").count();
        long timed = durations("CANCELLED");

        UUID orderId = place();
        reply(orderId, MessageTypes.RESERVE_STOCK, MessageTypes.STOCK_RESERVED, Map.of("reservationId", UUID.randomUUID().toString()));
        reply(orderId, MessageTypes.CHARGE_PAYMENT, MessageTypes.PAYMENT_DECLINED, Map.of("reason", "CARD_DECLINED"));
        assertThat(meters.counter("saga.compensated", "reason", "PAYMENT_DECLINED").count())
                .as("not yet: the stock is still being released").isEqualTo(declined);
        reply(orderId, MessageTypes.RELEASE_STOCK, MessageTypes.STOCK_RELEASED, Map.of());

        assertThat(meters.counter("saga.compensated", "reason", "PAYMENT_DECLINED").count()).isEqualTo(declined + 1);
        assertThat(durations("CANCELLED")).isEqualTo(timed + 1);
    }

    @Test
    void aRolledBackTransitionIsNotCounted() {
        UUID orderId = place();
        reply(orderId, MessageTypes.RESERVE_STOCK, MessageTypes.STOCK_RESERVED, Map.of("reservationId", UUID.randomUUID().toString()));
        reply(orderId, MessageTypes.CHARGE_PAYMENT, MessageTypes.PAYMENT_CHARGED,
                Map.of("paymentId", UUID.randomUUID().toString(), "providerRef", "ref"));
        double completed = counter("saga.completed");
        Envelope commit = last(orderId, MessageTypes.COMMIT_STOCK);

        // The reply is applied, then the transaction fails before it commits.
        assertThatThrownBy(() -> processor.process(codec.encode(Envelope.replyTo(commit, MessageTypes.STOCK_COMMITTED,
                codec.payload(Map.of()))), null, e -> {
            orchestrator.handle(e);
            throw new IllegalStateException("crash before commit");
        })).hasMessage("crash before commit");

        assertThat(counter("saga.completed")).isEqualTo(completed);
    }

    @Test
    void outboxGaugesShowWaitingRowsAndTheirAge() throws Exception {
        jdbc.sql("UPDATE outbox SET published_at = now() WHERE published_at IS NULL").update();
        place();
        Thread.sleep(1_100); // the gauges reuse a reading for a second

        assertThat(meters.get("outbox.unpublished.rows").gauge().value()).isEqualTo(1.0);
        assertThat(meters.get("outbox.publish.lag").gauge().value()).isGreaterThan(1.0);
    }

    // ---- helpers ----------------------------------------------------------------------------

    private UUID place() {
        var res = api.post("/api/v1/orders", "{\"currency\":\"INR\",\"paymentToken\":\"tok_ok\",\"items\":[{\"sku\":\"BOOK-001\",\"quantity\":1}]}")
                .bearer(TestJwt.customer("customer-" + UUID.randomUUID(), AUDIENCE))
                .header("Idempotency-Key", UUID.randomUUID().toString()).send();
        Matcher m = Pattern.compile("\"orderId\":\"([0-9a-f-]{36})\"").matcher(res.body());
        assertThat(m.find()).as(res.body()).isTrue();
        return UUID.fromString(m.group(1));
    }

    private Envelope last(UUID orderId, String type) {
        return codec.decode(jdbc.sql("""
                        SELECT payload::text FROM outbox WHERE message_key = ? AND payload->>'type' = ?
                        ORDER BY created_at DESC, id DESC LIMIT 1""")
                .param(orderId.toString()).param(type).query(String.class).single());
    }

    private void reply(UUID orderId, String commandType, String replyType, Map<String, ?> payload) {
        Envelope command = last(orderId, commandType);
        processor.process(codec.encode(Envelope.replyTo(command, replyType, codec.payload(payload))), null, orchestrator::handle);
    }

    private double counter(String name) {
        return meters.counter(name).count();
    }

    private long durations(String outcome) {
        Timer t = meters.find("saga.duration").tag("outcome", outcome).timer();
        return t == null ? 0 : t.count();
    }
}
