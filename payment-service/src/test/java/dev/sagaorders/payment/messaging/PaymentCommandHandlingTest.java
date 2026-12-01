package dev.sagaorders.payment.messaging;

import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.InboundProcessor;
import dev.sagaorders.messaging.MessageCodec;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.payment.api.ApiTestBase;
import dev.sagaorders.payment.application.PaymentCommandHandler;
import dev.sagaorders.payment.application.PaymentService;
import dev.sagaorders.payment.domain.PaymentStatus;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Every handler receives the same message twice (spec section 12, service integration). */
class PaymentCommandHandlingTest extends ApiTestBase {

    @Autowired
    InboundProcessor processor;
    @Autowired
    PaymentCommandHandler handler;
    @Autowired
    MessageCodec codec;
    @Autowired
    PaymentService payments;
    @Autowired
    JdbcClient jdbc;

    private final UUID saga = UUID.randomUUID();
    private final UUID order = UUID.randomUUID();

    private String message(String type, Map<String, ?> payload) {
        return codec.encode(Envelope.create(type, saga, order, null, codec.payload(payload)));
    }

    private void deliver(String json) {
        processor.process(json, null, handler::handle);
    }

    private List<String> replies() {
        return jdbc.sql("SELECT payload->>'type' FROM outbox WHERE message_key = ? ORDER BY created_at, id")
                .param(order.toString()).query(String.class).list();
    }

    @Test
    void duplicateChargeChargesOnceAndRepliesOnce() {
        String charge = message(MessageTypes.CHARGE_PAYMENT,
                Map.of("amountMinor", 1500, "currency", "INR", "paymentToken", "tok_ok"));

        deliver(charge);
        deliver(charge);

        assertThat(payments.find(order).orElseThrow().status()).isEqualTo(PaymentStatus.CHARGED);
        assertThat(replies()).containsExactly(MessageTypes.PAYMENT_CHARGED);
        assertThat(jdbc.sql("SELECT payload::text FROM outbox WHERE message_key = ?").param(order.toString())
                .query(String.class).single()).doesNotContain("tok_ok");
    }

    @Test
    void declineRepliesPaymentDeclinedWithTheProviderReason() {
        deliver(message(MessageTypes.CHARGE_PAYMENT, Map.of("amountMinor", 1500, "currency", "INR", "paymentToken", "tok_decline")));

        assertThat(replies()).containsExactly(MessageTypes.PAYMENT_DECLINED);
        assertThat(jdbc.sql("SELECT payload->'payload'->>'reason' FROM outbox WHERE message_key = ?")
                .param(order.toString()).query(String.class).single()).isEqualTo("CARD_DECLINED");
    }

    @Test
    void duplicateRefundRefundsOnce() {
        deliver(message(MessageTypes.CHARGE_PAYMENT, Map.of("amountMinor", 1500, "currency", "INR", "paymentToken", "tok_ok")));
        String refund = message(MessageTypes.REFUND_PAYMENT, Map.of("amountMinor", 1500, "currency", "INR", "reason", "TIMEOUT"));

        deliver(refund);
        deliver(refund);

        assertThat(payments.find(order).orElseThrow().status()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(replies()).containsExactly(MessageTypes.PAYMENT_CHARGED, MessageTypes.PAYMENT_REFUNDED);
    }
}
