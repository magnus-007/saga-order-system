package dev.sagaorders.order.domain;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The saga's transition table (spec section 8) as a pure function: given the current state and
 * an incoming reply, return the next state, the commands to send and any order status change.
 * No I/O; the orchestrator loads the saga, calls this, and saves the result in one transaction.
 *
 * M2 implements the happy path; compensations and timeouts arrive in M3. Any reply that is not
 * valid for the current state is ignored and recorded as IGNORED_STALE_REPLY.
 */
public final class SagaStateMachine {

    /** Replies (and, from M3, timeouts) that drive the saga. */
    public enum Input {
        STOCK_RESERVED, STOCK_RESERVATION_FAILED, STOCK_RELEASED, STOCK_COMMITTED,
        PAYMENT_CHARGED, PAYMENT_DECLINED, PAYMENT_REFUNDED
    }

    /** Messages the orchestrator sends: commands to participants and order events. */
    public enum Command {
        RESERVE_STOCK, CHARGE_PAYMENT, COMMIT_STOCK, RELEASE_STOCK, REFUND_PAYMENT, ORDER_CONFIRMED, ORDER_CANCELLED
    }

    public sealed interface Outcome {
    }

    public record Moved(SagaState from, SagaState to, List<Command> commands, Optional<OrderStatus> orderStatus)
            implements Outcome {
        public Moved {
            commands = List.copyOf(commands);
        }
    }

    public record Ignored(SagaState state, Input input) implements Outcome {
    }

    private record Key(SagaState state, Input input) {
    }

    private static final Map<Key, Moved> TABLE = Map.of(
            new Key(SagaState.RESERVING_STOCK, Input.STOCK_RESERVED),
            new Moved(SagaState.RESERVING_STOCK, SagaState.CHARGING_PAYMENT, List.of(Command.CHARGE_PAYMENT),
                    Optional.empty()),
            new Key(SagaState.CHARGING_PAYMENT, Input.PAYMENT_CHARGED),
            new Moved(SagaState.CHARGING_PAYMENT, SagaState.COMMITTING_STOCK, List.of(Command.COMMIT_STOCK),
                    Optional.empty()),
            new Key(SagaState.COMMITTING_STOCK, Input.STOCK_COMMITTED),
            new Moved(SagaState.COMMITTING_STOCK, SagaState.CONFIRMED, List.of(Command.ORDER_CONFIRMED),
                    Optional.of(OrderStatus.CONFIRMED)));

    private SagaStateMachine() {
    }

    /** "none → order placed": the first transition, taken when the order is accepted. */
    public static Moved start() {
        return new Moved(null, SagaState.RESERVING_STOCK, List.of(Command.RESERVE_STOCK), Optional.empty());
    }

    public static Outcome transition(SagaState current, Input input) {
        Moved moved = TABLE.get(new Key(current, input));
        return moved != null ? moved : new Ignored(current, input);
    }
}
