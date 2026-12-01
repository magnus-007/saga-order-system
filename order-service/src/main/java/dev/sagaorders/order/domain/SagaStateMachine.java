package dev.sagaorders.order.domain;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The saga's transition table (spec section 8) as a pure function: given the current state and
 * an input (a participant's reply, or a timeout whose re-sends are used up), return the next
 * state, the commands to send, any order status change and, when compensation starts, why.
 * No I/O: the orchestrator loads the saga, calls this, and saves the result in one transaction.
 *
 * The charge is the pivot. Before it, any failure undoes the earlier steps; after it, the
 * remaining step only retries. Anything not in the table is ignored (IGNORED_STALE_REPLY).
 */
public final class SagaStateMachine {

    public static final String REASON_STOCK_UNAVAILABLE = "STOCK_UNAVAILABLE";
    public static final String REASON_PAYMENT_DECLINED = "PAYMENT_DECLINED";
    public static final String REASON_TIMEOUT_RESERVING_STOCK = "TIMEOUT_RESERVING_STOCK";
    public static final String REASON_TIMEOUT_CHARGING_PAYMENT = "TIMEOUT_CHARGING_PAYMENT";

    /** Replies from participants, plus TIMEOUT: the current step's re-sends are used up. */
    public enum Input {
        STOCK_RESERVED, STOCK_RESERVATION_FAILED, STOCK_RELEASED, STOCK_COMMITTED,
        PAYMENT_CHARGED, PAYMENT_DECLINED, PAYMENT_REFUNDED, TIMEOUT
    }

    /** Messages the orchestrator sends: commands to participants and order events. */
    public enum Command {
        RESERVE_STOCK, CHARGE_PAYMENT, COMMIT_STOCK, RELEASE_STOCK, REFUND_PAYMENT, ORDER_CONFIRMED, ORDER_CANCELLED
    }

    public sealed interface Outcome {
    }

    /** {@code cancelReason} is set on the transition that starts compensation. */
    public record Moved(SagaState from, SagaState to, List<Command> commands, Optional<OrderStatus> orderStatus,
                        Optional<String> cancelReason) implements Outcome {
        public Moved {
            commands = List.copyOf(commands);
        }
    }

    public record Ignored(SagaState state, Input input) implements Outcome {
    }

    private record Key(SagaState state, Input input) {
    }

    private static final Set<SagaState> GIVE_UP_ON_TIMEOUT = EnumSet.of(SagaState.RESERVING_STOCK, SagaState.CHARGING_PAYMENT);

    private static final Map<Key, Moved> TABLE = Map.of(
            new Key(SagaState.RESERVING_STOCK, Input.STOCK_RESERVED),
            next(SagaState.RESERVING_STOCK, SagaState.CHARGING_PAYMENT, Command.CHARGE_PAYMENT, null, null),
            new Key(SagaState.RESERVING_STOCK, Input.STOCK_RESERVATION_FAILED),
            next(SagaState.RESERVING_STOCK, SagaState.CANCELLED, Command.ORDER_CANCELLED, OrderStatus.CANCELLED,
                    REASON_STOCK_UNAVAILABLE),
            // Nothing may have been held, but a delayed ReserveStock might still land: release
            // writes a tombstone that refuses it (spec section 5).
            new Key(SagaState.RESERVING_STOCK, Input.TIMEOUT),
            next(SagaState.RESERVING_STOCK, SagaState.RELEASING_STOCK, Command.RELEASE_STOCK, null,
                    REASON_TIMEOUT_RESERVING_STOCK),
            new Key(SagaState.CHARGING_PAYMENT, Input.PAYMENT_CHARGED),
            next(SagaState.CHARGING_PAYMENT, SagaState.COMMITTING_STOCK, Command.COMMIT_STOCK, null, null),
            new Key(SagaState.CHARGING_PAYMENT, Input.PAYMENT_DECLINED),
            next(SagaState.CHARGING_PAYMENT, SagaState.RELEASING_STOCK, Command.RELEASE_STOCK, null,
                    REASON_PAYMENT_DECLINED),
            // The charge's outcome is unknown: refund if it happened, void (tombstone) if not.
            new Key(SagaState.CHARGING_PAYMENT, Input.TIMEOUT),
            next(SagaState.CHARGING_PAYMENT, SagaState.REFUNDING_PAYMENT, Command.REFUND_PAYMENT, null,
                    REASON_TIMEOUT_CHARGING_PAYMENT),
            new Key(SagaState.REFUNDING_PAYMENT, Input.PAYMENT_REFUNDED),
            next(SagaState.REFUNDING_PAYMENT, SagaState.RELEASING_STOCK, Command.RELEASE_STOCK, null, null),
            new Key(SagaState.RELEASING_STOCK, Input.STOCK_RELEASED),
            next(SagaState.RELEASING_STOCK, SagaState.CANCELLED, Command.ORDER_CANCELLED, OrderStatus.CANCELLED, null),
            new Key(SagaState.COMMITTING_STOCK, Input.STOCK_COMMITTED),
            next(SagaState.COMMITTING_STOCK, SagaState.CONFIRMED, Command.ORDER_CONFIRMED, OrderStatus.CONFIRMED, null));

    private SagaStateMachine() {
    }

    private static Moved next(SagaState from, SagaState to, Command command, OrderStatus status, String reason) {
        return new Moved(from, to, List.of(command), Optional.ofNullable(status), Optional.ofNullable(reason));
    }

    /** "none → order placed": the first transition, taken when the order is accepted. */
    public static Moved start() {
        return new Moved(null, SagaState.RESERVING_STOCK, List.of(Command.RESERVE_STOCK), Optional.empty(),
                Optional.empty());
    }

    public static Outcome transition(SagaState current, Input input) {
        Moved moved = TABLE.get(new Key(current, input));
        return moved != null ? moved : new Ignored(current, input);
    }

    /**
     * True for the steps before the pivot, which compensate once re-sends are used up. The
     * others (commit after the pivot, and every compensation) retry forever (spec section 9).
     */
    public static boolean givesUpOnTimeout(SagaState state) {
        return GIVE_UP_ON_TIMEOUT.contains(state);
    }

    /** The command the saga is waiting on in {@code state}; re-sent when its deadline passes. */
    public static Optional<Command> pendingCommand(SagaState state) {
        return Optional.ofNullable(switch (state) {
            case RESERVING_STOCK -> Command.RESERVE_STOCK;
            case CHARGING_PAYMENT -> Command.CHARGE_PAYMENT;
            case COMMITTING_STOCK -> Command.COMMIT_STOCK;
            case REFUNDING_PAYMENT -> Command.REFUND_PAYMENT;
            case RELEASING_STOCK -> Command.RELEASE_STOCK;
            case CONFIRMED, CANCELLED -> null;
        });
    }
}
