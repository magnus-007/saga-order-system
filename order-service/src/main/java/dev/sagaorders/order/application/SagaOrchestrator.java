package dev.sagaorders.order.application;

import dev.sagaorders.messaging.Envelope;
import dev.sagaorders.messaging.MessageTypes;
import dev.sagaorders.messaging.OutboxWriter;
import dev.sagaorders.order.domain.SagaState;
import dev.sagaorders.order.domain.SagaStateMachine;
import dev.sagaorders.order.domain.SagaStateMachine.Command;
import dev.sagaorders.order.domain.SagaStateMachine.Input;
import dev.sagaorders.order.domain.SagaTimeoutPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Drives sagas (spec sections 8 and 9). Two entry points, each inside one local transaction:
 * a participant's reply ({@link #handle}, called within the inbox transaction) and an expired
 * deadline ({@link #onDeadline}, called by the sweeper). Either way the new state, step-log
 * row, outgoing commands and any order change commit together or not at all.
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

    private static final Map<Command, String> COMMAND_TYPES = Map.of(
            Command.RESERVE_STOCK, MessageTypes.RESERVE_STOCK,
            Command.CHARGE_PAYMENT, MessageTypes.CHARGE_PAYMENT,
            Command.COMMIT_STOCK, MessageTypes.COMMIT_STOCK,
            Command.REFUND_PAYMENT, MessageTypes.REFUND_PAYMENT,
            Command.RELEASE_STOCK, MessageTypes.RELEASE_STOCK);

    private final SagaRepository sagas;
    private final OrderRepository orders;
    private final SagaCommands commands;
    private final OutboxWriter outbox;
    private final SagaTimeouts timeouts;
    private final SagaMetrics metrics;

    public SagaOrchestrator(SagaRepository sagas, OrderRepository orders, SagaCommands commands, OutboxWriter outbox,
                            SagaTimeouts timeouts, SagaMetrics metrics) {
        this.sagas = sagas;
        this.orders = orders;
        this.commands = commands;
        this.outbox = outbox;
        this.timeouts = timeouts;
        this.metrics = metrics;
    }

    /** Starts a saga for a newly placed order: first state, deadline and first command. */
    public void start(UUID sagaId, OrderForSaga order) {
        SagaStateMachine.Moved first = SagaStateMachine.start();
        sagas.create(sagaId, order.orderId(), first.to(), timeouts.forStep(first.to()), "ORDER_PLACED");
        first.commands().forEach(c -> outbox.write(commands.build(c, sagaId, order, null)));
        metrics.sagaStarted();
    }

    /** Applies a participant's reply. */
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
                // A reservation failure says why; use that as the cancel reason.
                Optional<String> reason = input == Input.STOCK_RESERVATION_FAILED
                        ? Optional.of(reply.payload().path("reason").asString()).filter(s -> !s.isBlank()).or(moved::cancelReason)
                        : moved.cancelReason();
                apply(saga, moved, reason, reply.messageId(), reply.type());
            }
        }
    }

    /**
     * Handles an expired deadline for a saga the caller has locked with {@link SagaRepository#lockIfDue}:
     * re-send the pending command, or give up and start compensation (spec section 9).
     */
    public void onDeadline(SagaRecord saga) {
        SagaState state = saga.state();
        Duration stepTimeout = timeouts.forStep(state);
        metrics.timeout(state.name());
        switch (timeouts.policy().onDeadline(state, saga.attempt(), stepTimeout)) {
            case SagaTimeoutPolicy.Decision.None none -> { }
            case SagaTimeoutPolicy.Decision.Resend resend -> {
                resendPending(saga);
                String note = "TIMEOUT_RESEND attempt " + (saga.attempt() + 1);
                if (resend.alert()) {
                    // Documented alert (spec section 11): a step after the pivot or a compensation is stuck.
                    log.error("ALERT saga {} for order {} stuck in {} after {} re-sends", saga.id(), saga.orderId(),
                            state, saga.attempt() + 1);
                    note += " ALERT";
                }
                sagas.rescheduled(saga, resend.nextDeadlineIn(), note);
                log.warn("Saga {} timed out in {}; re-sent ({}), next deadline in {}", saga.id(), state,
                        saga.attempt() + 1, resend.nextDeadlineIn());
            }
            case SagaTimeoutPolicy.Decision.GiveUp giveUp -> {
                if (SagaStateMachine.transition(state, Input.TIMEOUT) instanceof SagaStateMachine.Moved moved) {
                    log.warn("Saga {} gave up on {} after {} re-sends; compensating", saga.id(), state, saga.attempt());
                    apply(saga, moved, moved.cancelReason(), null, "TIMEOUT");
                }
            }
        }
    }

    private void apply(SagaRecord saga, SagaStateMachine.Moved moved, Optional<String> cancelReason, UUID trigger,
                       String note) {
        cancelReason.ifPresent(r -> orders.recordCancelReason(saga.orderId(), r));
        Duration age = sagas.moveTo(saga, moved.to(), timeouts.forStep(moved.to()), trigger, note);
        OrderForSaga order = orders.findForSaga(saga.orderId()).orElseThrow();
        moved.commands().forEach(c -> outbox.write(commands.build(c, saga.id(), order, trigger)));
        moved.orderStatus().ifPresent(s -> orders.updateStatus(saga.orderId(), s));
        switch (moved.to()) {
            case CONFIRMED -> metrics.sagaConfirmed(age);
            case CANCELLED -> metrics.sagaCancelled(order.cancelReason(), age);
            default -> { }
        }
        log.info("Saga {} {} -> {}", saga.id(), saga.state(), moved.to());
    }

    /** Re-publishes the pending command with its original messageId so participants dedupe it. */
    private void resendPending(SagaRecord saga) {
        Command pending = SagaStateMachine.pendingCommand(saga.state()).orElseThrow();
        if (!outbox.republish(saga.orderId().toString(), COMMAND_TYPES.get(pending))) {
            // The original row was cleaned up (older than the outbox retention): send a fresh copy.
            log.warn("Original {} for order {} is gone; sending a new copy", pending, saga.orderId());
            outbox.write(commands.build(pending, saga.id(), orders.findForSaga(saga.orderId()).orElseThrow(), null));
        }
    }
}
