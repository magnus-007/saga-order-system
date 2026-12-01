package dev.sagaorders.order.messaging;

import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.InboundProcessor;
import dev.sagaorders.messaging.MessageCodec;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.order.api.ApiTestBase;
import dev.sagaorders.order.application.SagaOrchestrator;
import dev.sagaorders.order.application.SagaRecord;
import dev.sagaorders.order.application.SagaRepository;
import dev.sagaorders.order.domain.SagaState;
import dev.sagaorders.testsupport.TestJwt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Compensations and timeouts against real Postgres (spec sections 8 and 9). */
class SagaCompensationTest extends ApiTestBase {

    @Autowired
    InboundProcessor processor;
    @Autowired
    SagaOrchestrator orchestrator;
    @Autowired
    SagaRepository sagas;
    @Autowired
    MessageCodec codec;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    TransactionTemplate tx;

    UUID orderId;
    String token;

    @BeforeEach
    void placeOrder() {
        api.put("/admin/v1/catalog/BOOK-001", "{\"unitPriceMinor\":49900,\"currency\":\"INR\",\"active\":true}")
                .bearer(TestJwt.admin(AUDIENCE)).send();
        token = TestJwt.customer("customer-" + UUID.randomUUID(), AUDIENCE);
        var res = api.post("/api/v1/orders", "{\"currency\":\"INR\",\"paymentToken\":\"tok_ok\",\"items\":[{\"sku\":\"BOOK-001\",\"quantity\":2}]}")
                .bearer(token).header("Idempotency-Key", UUID.randomUUID().toString()).send();
        Matcher m = Pattern.compile("\"orderId\":\"([0-9a-f-]{36})\"").matcher(res.body());
        assertThat(m.find()).isTrue();
        orderId = UUID.fromString(m.group(1));
        jdbc.sql("UPDATE outbox SET published_at = now() WHERE message_key = ?").param(orderId.toString()).update();
    }

    // ---- helpers ----------------------------------------------------------------------

    private Envelope last(String type) {
        return codec.decode(jdbc.sql("""
                        SELECT payload::text FROM outbox WHERE message_key = ? AND payload->>'type' = ?
                        ORDER BY created_at DESC, id DESC LIMIT 1""")
                .param(orderId.toString()).param(type).query(String.class).single());
    }

    private void reply(Envelope command, String type, Map<String, ?> payload) {
        processor.process(codec.encode(Envelope.replyTo(command, type, codec.payload(payload))), null, orchestrator::handle);
    }

    private String state() {
        return jdbc.sql("SELECT state FROM saga_instances WHERE order_id = ?").param(orderId).query(String.class).single();
    }

    private String orderStatus() {
        return jdbc.sql("SELECT status || ':' || coalesce(cancel_reason, '') FROM orders WHERE id = ?")
                .param(orderId).query(String.class).single();
    }

    private List<String> outboxTypes() {
        return jdbc.sql("SELECT payload->>'type' FROM outbox WHERE message_key = ? ORDER BY created_at, id")
                .param(orderId.toString()).query(String.class).list();
    }

    /** Moves the deadline into the past (database clock) and runs one sweeper pass for this saga. */
    private void expireDeadline() {
        jdbc.sql("UPDATE saga_instances SET deadline_at = now() - interval '1 second' WHERE order_id = ?")
                .param(orderId).update();
        UUID sagaId = sagas.findByOrderId(orderId).orElseThrow().id();
        tx.executeWithoutResult(s -> sagas.lockIfDue(sagaId).ifPresent(orchestrator::onDeadline));
    }

    private long unpublished(String type) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE message_key = ? AND payload->>'type' = ? AND published_at IS NULL")
                .param(orderId.toString()).param(type).query(Long.class).single();
    }

    // ---- tests --------------------------------------------------------------------------

    @Test
    void enteringAWaitingStateSetsADeadlineFromTheDatabaseClock() {
        Boolean inWindow = jdbc.sql("""
                        SELECT deadline_at BETWEEN now() + interval '25 seconds' AND now() + interval '31 seconds'
                        FROM saga_instances WHERE order_id = ?""").param(orderId).query(Boolean.class).single();
        assertThat(inWindow).isTrue();
    }

    @Test
    void outOfStockCancelsWithTheParticipantsReason() {
        reply(last(MessageTypes.RESERVE_STOCK), MessageTypes.STOCK_RESERVATION_FAILED, Map.of("reason", "OUT_OF_STOCK", "sku", "BOOK-001"));

        assertThat(state()).isEqualTo("CANCELLED");
        assertThat(orderStatus()).isEqualTo("CANCELLED:OUT_OF_STOCK");
        assertThat(outboxTypes()).containsExactly(MessageTypes.RESERVE_STOCK, MessageTypes.ORDER_CANCELLED);
        assertThat(last(MessageTypes.ORDER_CANCELLED).payload().path("reason").asString()).isEqualTo("OUT_OF_STOCK");
        assertThat(jdbc.sql("SELECT deadline_at IS NULL FROM saga_instances WHERE order_id = ?").param(orderId)
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void declinedPaymentReleasesStockThenCancels() {
        reply(last(MessageTypes.RESERVE_STOCK), MessageTypes.STOCK_RESERVED, Map.of("reservationId", UUID.randomUUID().toString()));
        reply(last(MessageTypes.CHARGE_PAYMENT), MessageTypes.PAYMENT_DECLINED, Map.of("reason", "CARD_DECLINED"));

        assertThat(state()).isEqualTo("RELEASING_STOCK");
        assertThat(orderStatus()).isEqualTo("PENDING:PAYMENT_DECLINED");

        reply(last(MessageTypes.RELEASE_STOCK), MessageTypes.STOCK_RELEASED, Map.of());

        assertThat(state()).isEqualTo("CANCELLED");
        assertThat(orderStatus()).isEqualTo("CANCELLED:PAYMENT_DECLINED");
        assertThat(outboxTypes()).containsExactly(MessageTypes.RESERVE_STOCK, MessageTypes.CHARGE_PAYMENT,
                MessageTypes.RELEASE_STOCK, MessageTypes.ORDER_CANCELLED);
    }

    @Test
    void reservingTimesOutAfterTwoResendsAndReleases() {
        Envelope reserve = last(MessageTypes.RESERVE_STOCK);

        expireDeadline();
        assertThat(state()).isEqualTo("RESERVING_STOCK");
        assertThat(unpublished(MessageTypes.RESERVE_STOCK)).as("re-sent").isEqualTo(1);
        // the re-send is the same message, so participants deduplicate it
        assertThat(outboxTypes()).containsExactly(MessageTypes.RESERVE_STOCK);
        assertThat(last(MessageTypes.RESERVE_STOCK).messageId()).isEqualTo(reserve.messageId());

        expireDeadline();
        assertThat(state()).isEqualTo("RESERVING_STOCK");
        expireDeadline();

        assertThat(state()).isEqualTo("RELEASING_STOCK");
        assertThat(orderStatus()).isEqualTo("PENDING:TIMEOUT_RESERVING_STOCK");
        assertThat(outboxTypes()).containsExactly(MessageTypes.RESERVE_STOCK, MessageTypes.RELEASE_STOCK);
        assertThat(jdbc.sql("""
                        SELECT l.note FROM saga_step_log l JOIN saga_instances s ON s.id = l.saga_id
                        WHERE s.order_id = ? ORDER BY l.id""").param(orderId).query(String.class).list())
                .containsExactly("ORDER_PLACED", "TIMEOUT_RESEND attempt 1", "TIMEOUT_RESEND attempt 2", "TIMEOUT");
    }

    @Test
    void chargingTimeoutRefundsAndALateChargeIsIgnored() {
        reply(last(MessageTypes.RESERVE_STOCK), MessageTypes.STOCK_RESERVED, Map.of("reservationId", UUID.randomUUID().toString()));
        Envelope charge = last(MessageTypes.CHARGE_PAYMENT);
        expireDeadline();
        expireDeadline();
        expireDeadline();

        assertThat(state()).isEqualTo("REFUNDING_PAYMENT");
        Envelope refund = last(MessageTypes.REFUND_PAYMENT);
        assertThat(refund.payload().path("amountMinor").asLong()).isEqualTo(99_800);
        assertThat(refund.payload().path("currency").asString()).isEqualTo("INR");

        // The charge lands late: ignored while refunding (spec section 8).
        reply(charge, MessageTypes.PAYMENT_CHARGED, Map.of("paymentId", UUID.randomUUID().toString(), "providerRef", "late"));
        assertThat(state()).isEqualTo("REFUNDING_PAYMENT");

        reply(refund, MessageTypes.PAYMENT_REFUNDED, Map.of("outcome", "REFUNDED"));
        reply(last(MessageTypes.RELEASE_STOCK), MessageTypes.STOCK_RELEASED, Map.of());

        assertThat(state()).isEqualTo("CANCELLED");
        assertThat(orderStatus()).isEqualTo("CANCELLED:TIMEOUT_CHARGING_PAYMENT");
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM saga_step_log l JOIN saga_instances s ON s.id = l.saga_id
                        WHERE s.order_id = ? AND l.note = 'IGNORED_STALE_REPLY PaymentCharged'""")
                .param(orderId).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void stepsAfterThePivotNeverGiveUpAndAlertAfterTenResends() {
        reply(last(MessageTypes.RESERVE_STOCK), MessageTypes.STOCK_RESERVED, Map.of("reservationId", UUID.randomUUID().toString()));
        reply(last(MessageTypes.CHARGE_PAYMENT), MessageTypes.PAYMENT_CHARGED,
                Map.of("paymentId", UUID.randomUUID().toString(), "providerRef", "ref"));
        for (int i = 0; i < 12; i++) {
            expireDeadline();
        }

        assertThat(state()).isEqualTo("COMMITTING_STOCK");
        assertThat(outboxTypes()).containsExactly(MessageTypes.RESERVE_STOCK, MessageTypes.CHARGE_PAYMENT,
                MessageTypes.COMMIT_STOCK);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM saga_step_log l JOIN saga_instances s ON s.id = l.saga_id
                        WHERE s.order_id = ? AND l.note LIKE 'TIMEOUT_RESEND%ALERT'""")
                .param(orderId).query(Long.class).single()).isEqualTo(3);
        Boolean capped = jdbc.sql("""
                        SELECT deadline_at <= now() + interval '5 minutes 1 second' FROM saga_instances WHERE order_id = ?""")
                .param(orderId).query(Boolean.class).single();
        assertThat(capped).isTrue();
    }

    @Test
    void aStaleSagaVersionCannotBeWritten() {
        SagaRecord stale = sagas.findByOrderId(orderId).orElseThrow();
        reply(last(MessageTypes.RESERVE_STOCK), MessageTypes.STOCK_RESERVED, Map.of("reservationId", UUID.randomUUID().toString()));

        assertThatThrownBy(() -> tx.executeWithoutResult(s -> sagas.moveTo(stale, SagaState.RELEASING_STOCK,
                java.time.Duration.ofSeconds(30), null, "test")))
                .isInstanceOf(OptimisticLockingFailureException.class);
        assertThat(state()).isEqualTo("CHARGING_PAYMENT");
    }

    @Test
    void adminSagaEndpointShowsStateAndStepLog() {
        reply(last(MessageTypes.RESERVE_STOCK), MessageTypes.STOCK_RESERVED, Map.of("reservationId", UUID.randomUUID().toString()));

        var res = api.get("/admin/v1/sagas/" + orderId).bearer(TestJwt.admin(AUDIENCE)).send();
        assertThat(res.statusCode()).isEqualTo(200);
        assertThat(res.body()).contains("\"state\":\"CHARGING_PAYMENT\"", "\"note\":\"ORDER_PLACED\"",
                "\"note\":\"StockReserved\"", "\"toState\":\"CHARGING_PAYMENT\"");

        assertThat(api.get("/admin/v1/sagas/" + orderId).bearer(token).send().statusCode()).isEqualTo(403);
        assertThat(api.get("/admin/v1/sagas/" + orderId).send().statusCode()).isEqualTo(401);
        assertThat(api.get("/admin/v1/sagas/" + UUID.randomUUID()).bearer(TestJwt.admin(AUDIENCE)).send().statusCode())
                .isEqualTo(404);
    }
}
