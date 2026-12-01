package dev.sagaorders.payment.application;

import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.MessageCodec;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.messaging.OutboxWriter;
import dev.sagaorders.payment.domain.PaymentStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * Handles payment.commands (spec section 7) inside the inbox transaction: the payment record
 * and the reply in the outbox commit together. The amount always comes from the order record
 * via the command, never from a client.
 */
@Service
public class PaymentCommandHandler {

    private static final Logger log = LoggerFactory.getLogger(PaymentCommandHandler.class);

    record ChargePaymentPayload(long amountMinor, String currency, String paymentToken) {
        @Override
        public String toString() {
            return "ChargePaymentPayload[amountMinor=" + amountMinor + ", currency=" + currency + "]";
        }
    }

    record RefundPaymentPayload(long amountMinor, String currency, String reason) {
    }

    private final PaymentService payments;
    private final OutboxWriter outbox;
    private final MessageCodec codec;

    public PaymentCommandHandler(PaymentService payments, OutboxWriter outbox, MessageCodec codec) {
        this.payments = payments;
        this.outbox = outbox;
        this.codec = codec;
    }

    public void handle(Envelope command) {
        switch (command.type()) {
            case MessageTypes.CHARGE_PAYMENT -> charge(command);
            case MessageTypes.REFUND_PAYMENT -> refund(command);
            default -> log.warn("Ignoring {} on payment.commands", command.type());
        }
    }

    private void charge(Envelope command) {
        var p = codec.payload(command, ChargePaymentPayload.class);
        switch (payments.charge(command.orderId(), p.amountMinor(), p.currency(), p.paymentToken())) {
            case PaymentService.Recorded r when r.payment().status() == PaymentStatus.DECLINED ->
                    reply(command, MessageTypes.PAYMENT_DECLINED, Map.of("reason", r.declineReason()));
            case PaymentService.Recorded r -> reply(command, MessageTypes.PAYMENT_CHARGED, Map.of(
                    "paymentId", r.payment().id().toString(), "providerRef", r.payment().providerRef()));
            // A void tombstone means the saga gave up; it ignores any answer, so send none.
            case PaymentService.Refused r ->
                    log.warn("ChargePayment for order {} refused by its void tombstone", command.orderId());
        }
    }

    private void refund(Envelope command) {
        var p = codec.payload(command, RefundPaymentPayload.class);
        var result = payments.refund(command.orderId(), p.amountMinor(), p.currency());
        reply(command, MessageTypes.PAYMENT_REFUNDED, Map.of("outcome", result.outcome().name()));
    }

    private void reply(Envelope command, String type, Map<String, ?> payload) {
        outbox.write(Envelope.replyTo(command, type, codec.payload(payload)));
    }
}
