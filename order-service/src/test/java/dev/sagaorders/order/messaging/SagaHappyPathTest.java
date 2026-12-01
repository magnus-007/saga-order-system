package dev.sagaorders.order.messaging;

import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.InboundProcessor;
import dev.sagaorders.messaging.MessageCodec;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.order.api.ApiTestBase;
import dev.sagaorders.order.application.SagaOrchestrator;
import dev.sagaorders.testsupport.TestJwt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Drives the orchestrator with participant replies, each delivered twice, and checks that the
 * saga, order, step log and outbox change exactly once per step (failure-matrix row 5 at the
 * service level; the end-to-end version runs in chaos-tests).
 */
class SagaHappyPathTest extends ApiTestBase {

    @Autowired
    InboundProcessor processor;
    @Autowired
    SagaOrchestrator orchestrator;
    @Autowired
    MessageCodec codec;
    @Autowired
    JdbcClient jdbc;

    UUID orderId;
    String token;

    @BeforeEach
    void placeOrder() {
        String admin = TestJwt.admin(AUDIENCE);
        api.put("/admin/v1/catalog/BOOK-001", "{\"unitPriceMinor\":49900,\"currency\":\"INR\",\"active\":true}")
                .bearer(admin).send();
        token = TestJwt.customer("customer-" + UUID.randomUUID(), AUDIENCE);
        var res = api.post("/api/v1/orders", "{\"currency\":\"INR\",\"paymentToken\":\"tok_ok\",\"items\":[{\"sku\":\"BOOK-001\",\"quantity\":2}]}")
                .bearer(token).header("Idempotency-Key", UUID.randomUUID().toString()).send();
        Matcher m = Pattern.compile("\"orderId\":\"([0-9a-f-]{36})\"").matcher(res.body());
        assertThat(m.find()).isTrue();
        orderId = UUID.fromString(m.group(1));
    }

    private Envelope lastOutbox() {
        return codec.decode(jdbc.sql("SELECT payload::text FROM outbox WHERE message_key = ? ORDER BY created_at DESC, id DESC LIMIT 1")
                .param(orderId.toString()).query(String.class).single());
    }

    private List<String> outboxTypes() {
        return jdbc.sql("SELECT payload->>'type' FROM outbox WHERE message_key = ? ORDER BY created_at, id")
                .param(orderId.toString()).query(String.class).list();
    }

    private String state() {
        return jdbc.sql("SELECT state FROM saga_instances WHERE order_id = ?").param(orderId).query(String.class).single();
    }

    private String replyTo(Envelope command, String type, Map<String, ?> payload) {
        return codec.encode(Envelope.replyTo(command, type, codec.payload(payload)));
    }

    private void deliverTwice(String json) {
        processor.process(json, null, orchestrator::handle);
        processor.process(json, null, orchestrator::handle);
    }

    @Test
    void placingAnOrderWritesReserveStockInTheSameTransaction() {
        Envelope reserve = lastOutbox();
        assertThat(reserve.type()).isEqualTo(MessageTypes.RESERVE_STOCK);
        assertThat(reserve.causationId()).isNull();
        assertThat(reserve.payload().path("lines").get(0).path("quantity").asInt()).isEqualTo(2);
        assertThat(state()).isEqualTo("RESERVING_STOCK");
    }

    @Test
    void repliesDriveTheSagaToConfirmedOnceEach() {
        Envelope reserve = lastOutbox();
        deliverTwice(replyTo(reserve, MessageTypes.STOCK_RESERVED, Map.of("reservationId", UUID.randomUUID().toString())));
        assertThat(state()).isEqualTo("CHARGING_PAYMENT");

        Envelope charge = lastOutbox();
        assertThat(charge.type()).isEqualTo(MessageTypes.CHARGE_PAYMENT);
        assertThat(charge.payload().path("amountMinor").asLong()).isEqualTo(99_800);
        assertThat(charge.payload().path("paymentToken").asString()).isEqualTo("tok_ok");

        deliverTwice(replyTo(charge, MessageTypes.PAYMENT_CHARGED,
                Map.of("paymentId", UUID.randomUUID().toString(), "providerRef", "ref-1")));
        assertThat(state()).isEqualTo("COMMITTING_STOCK");

        Envelope commit = lastOutbox();
        deliverTwice(replyTo(commit, MessageTypes.STOCK_COMMITTED, Map.of()));

        assertThat(state()).isEqualTo("CONFIRMED");
        assertThat(api.get("/api/v1/orders/" + orderId).bearer(token).send().body()).contains("\"status\":\"CONFIRMED\"");
        assertThat(outboxTypes()).containsExactly(MessageTypes.RESERVE_STOCK, MessageTypes.CHARGE_PAYMENT,
                MessageTypes.COMMIT_STOCK, MessageTypes.ORDER_CONFIRMED);
        assertThat(jdbc.sql("""
                        SELECT l.to_state FROM saga_step_log l JOIN saga_instances s ON s.id = l.saga_id
                        WHERE s.order_id = ? ORDER BY l.id""").param(orderId).query(String.class).list())
                .containsExactly("RESERVING_STOCK", "CHARGING_PAYMENT", "COMMITTING_STOCK", "CONFIRMED");
    }

    @Test
    void aReplyThatDoesNotFitTheStateIsLoggedAndIgnored() {
        Envelope reserve = lastOutbox();
        processor.process(replyTo(reserve, MessageTypes.STOCK_COMMITTED, Map.of()), null, orchestrator::handle);

        assertThat(state()).isEqualTo("RESERVING_STOCK");
        assertThat(outboxTypes()).containsExactly(MessageTypes.RESERVE_STOCK);
        assertThat(jdbc.sql("""
                        SELECT l.note FROM saga_step_log l JOIN saga_instances s ON s.id = l.saga_id
                        WHERE s.order_id = ? ORDER BY l.id DESC LIMIT 1""").param(orderId).query(String.class).single())
                .startsWith("IGNORED_STALE_REPLY");
    }
}
