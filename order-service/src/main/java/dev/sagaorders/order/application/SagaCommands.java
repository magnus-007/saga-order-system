package dev.sagaorders.order.application;

import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.MessageCodec;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.order.domain.SagaStateMachine.Command;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Builds the messages for the state machine's commands. Amounts and the payment token come
 * from the order record, never from a reply (spec section 7).
 */
@Component
public class SagaCommands {

    private final MessageCodec codec;

    public SagaCommands(MessageCodec codec) {
        this.codec = codec;
    }

    public Envelope build(Command command, UUID sagaId, OrderForSaga order, UUID cause) {
        return switch (command) {
            case RESERVE_STOCK -> envelope(MessageTypes.RESERVE_STOCK, sagaId, order, cause, Map.of("lines",
                    order.lines().stream().map(l -> Map.of("sku", l.sku(), "quantity", l.quantity())).toList()));
            case CHARGE_PAYMENT -> envelope(MessageTypes.CHARGE_PAYMENT, sagaId, order, cause, Map.of(
                    "amountMinor", order.totalMinor(), "currency", order.currency(),
                    "paymentToken", order.paymentToken()));
            case COMMIT_STOCK -> envelope(MessageTypes.COMMIT_STOCK, sagaId, order, cause, Map.of());
            case ORDER_CONFIRMED -> envelope(MessageTypes.ORDER_CONFIRMED, sagaId, order, cause, Map.of());
            case RELEASE_STOCK, REFUND_PAYMENT, ORDER_CANCELLED ->
                    throw new UnsupportedOperationException(command + " arrives with compensations in M3");
        };
    }

    private Envelope envelope(String type, UUID sagaId, OrderForSaga order, UUID cause, Map<String, ?> payload) {
        return Envelope.create(type, sagaId, order.orderId(), cause, codec.payload(new LinkedHashMap<>(payload)));
    }
}
