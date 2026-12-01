package dev.sagaorders.order.application;

import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.messaging.OutboxWriter;
import dev.sagaorders.order.domain.SagaStateMachine;
import dev.sagaorders.order.domain.SagaStateMachine.Input;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;

/**
 * Applies a participant's reply to its saga (spec section 8). Runs inside the inbox
 * transaction: new state, step-log row, outgoing commands and the order status change commit
 * together or not at all.
 */
@Service
public class SagaOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(SagaOrchestrator.class);

    private static final Map<String, Input> INPUTS = Map.of(
            MessageTypes.STOCK_RESERVED, Input.STOCK_RESERVED,
            MessageTypes.STOCK_RESERVATION_FAILED, Input.STOCK_RESERVATION_FAILED,
            MessageTypes.STOCK_RELEASED, Input.STOCK_RELEASED,
            MessageTypes.STOCK_COMMITTED, Input.STOCK_COMMITTED,
            MessageTypes.PAYMENT_CHARGED, Input.PAYMENT_CHARGED,
            MessageTypes.PAYMENT_DECLINED, Input.PAYMENT_DECLINED,
            MessageTypes.PAYMENT_REFUNDED, Input.PAYMENT_REFUNDED);

    private final SagaRepository sagas;
    private final OrderRepository orders;
    private final SagaCommands commands;
    private final OutboxWriter outbox;

    public SagaOrchestrator(SagaRepository sagas, OrderRepository orders, SagaCommands commands, OutboxWriter outbox) {
        this.sagas = sagas;
        this.orders = orders;
        this.commands = commands;
        this.outbox = outbox;
    }

    public void handle(Envelope reply) {
        Input input = INPUTS.get(reply.type());
        Optional<SagaRecord> found = sagas.findByOrderId(reply.orderId());
        if (input == null || found.isEmpty()) {
            log.warn("Ignoring {} for unknown saga of order {}", reply.type(), reply.orderId());
            return;
        }
        SagaRecord saga = found.get();
        switch (SagaStateMachine.transition(saga.state(), input)) {
            case SagaStateMachine.Ignored ignored -> {
                log.info("Ignoring stale {} in state {}", reply.type(), saga.state());
                sagas.log(saga, reply.messageId(), "IGNORED_STALE_REPLY " + reply.type());
            }
            case SagaStateMachine.Moved moved -> {
                sagas.moveTo(saga, moved.to(), reply.messageId(), reply.type());
                OrderForSaga order = orders.findForSaga(saga.orderId()).orElseThrow();
                moved.commands().forEach(c -> outbox.write(commands.build(c, saga.id(), order, reply.messageId())));
                moved.orderStatus().ifPresent(s -> orders.updateStatus(saga.orderId(), s, null));
                log.info("Saga {} -> {}", saga.state(), moved.to());
            }
        }
    }
}
