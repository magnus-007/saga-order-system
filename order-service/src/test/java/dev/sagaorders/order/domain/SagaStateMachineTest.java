package dev.sagaorders.order.domain;

import dev.sagaorders.order.domain.SagaStateMachine.Command;
import dev.sagaorders.order.domain.SagaStateMachine.Ignored;
import dev.sagaorders.order.domain.SagaStateMachine.Input;
import dev.sagaorders.order.domain.SagaStateMachine.Moved;
import dev.sagaorders.order.domain.SagaStateMachine.Outcome;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static dev.sagaorders.order.domain.SagaState.CANCELLED;
import static dev.sagaorders.order.domain.SagaState.CHARGING_PAYMENT;
import static dev.sagaorders.order.domain.SagaState.COMMITTING_STOCK;
import static dev.sagaorders.order.domain.SagaState.CONFIRMED;
import static dev.sagaorders.order.domain.SagaState.REFUNDING_PAYMENT;
import static dev.sagaorders.order.domain.SagaState.RELEASING_STOCK;
import static dev.sagaorders.order.domain.SagaState.RESERVING_STOCK;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The transition table from spec section 8, written out independently of the implementation.
 * Every (state, input) pair is checked: the listed ones move, every other one is ignored.
 */
class SagaStateMachineTest {

    private static final Optional<OrderStatus> NO_STATUS = Optional.empty();
    private static final Optional<String> NO_REASON = Optional.empty();

    private static Moved moved(SagaState from, SagaState to, Command command, Optional<OrderStatus> status,
                               Optional<String> reason) {
        return new Moved(from, to, List.of(command), status, reason);
    }

    /** The authoritative table, as data. */
    private static final Map<String, Moved> EXPECTED = new HashMap<>();

    static {
        expect(RESERVING_STOCK, Input.STOCK_RESERVED,
                moved(RESERVING_STOCK, CHARGING_PAYMENT, Command.CHARGE_PAYMENT, NO_STATUS, NO_REASON));
        expect(RESERVING_STOCK, Input.STOCK_RESERVATION_FAILED,
                moved(RESERVING_STOCK, CANCELLED, Command.ORDER_CANCELLED, Optional.of(OrderStatus.CANCELLED),
                        Optional.of(SagaStateMachine.REASON_STOCK_UNAVAILABLE)));
        expect(RESERVING_STOCK, Input.TIMEOUT,
                moved(RESERVING_STOCK, RELEASING_STOCK, Command.RELEASE_STOCK, NO_STATUS,
                        Optional.of(SagaStateMachine.REASON_TIMEOUT_RESERVING_STOCK)));
        expect(CHARGING_PAYMENT, Input.PAYMENT_CHARGED,
                moved(CHARGING_PAYMENT, COMMITTING_STOCK, Command.COMMIT_STOCK, NO_STATUS, NO_REASON));
        expect(CHARGING_PAYMENT, Input.PAYMENT_DECLINED,
                moved(CHARGING_PAYMENT, RELEASING_STOCK, Command.RELEASE_STOCK, NO_STATUS,
                        Optional.of(SagaStateMachine.REASON_PAYMENT_DECLINED)));
        expect(CHARGING_PAYMENT, Input.TIMEOUT,
                moved(CHARGING_PAYMENT, REFUNDING_PAYMENT, Command.REFUND_PAYMENT, NO_STATUS,
                        Optional.of(SagaStateMachine.REASON_TIMEOUT_CHARGING_PAYMENT)));
        expect(REFUNDING_PAYMENT, Input.PAYMENT_REFUNDED,
                moved(REFUNDING_PAYMENT, RELEASING_STOCK, Command.RELEASE_STOCK, NO_STATUS, NO_REASON));
        expect(RELEASING_STOCK, Input.STOCK_RELEASED,
                moved(RELEASING_STOCK, CANCELLED, Command.ORDER_CANCELLED, Optional.of(OrderStatus.CANCELLED), NO_REASON));
        expect(COMMITTING_STOCK, Input.STOCK_COMMITTED,
                moved(COMMITTING_STOCK, CONFIRMED, Command.ORDER_CONFIRMED, Optional.of(OrderStatus.CONFIRMED), NO_REASON));
    }

    private static void expect(SagaState state, Input input, Moved outcome) {
        EXPECTED.put(state + "/" + input, outcome);
    }

    @Test
    void startReservesStock() {
        assertThat(SagaStateMachine.start())
                .isEqualTo(new Moved(null, RESERVING_STOCK, List.of(Command.RESERVE_STOCK), NO_STATUS, NO_REASON));
    }

    @Test
    void everyStateAndInputPairMatchesTheSpec() {
        int moves = 0;
        for (SagaState state : SagaState.values()) {
            for (Input input : Input.values()) {
                Outcome actual = SagaStateMachine.transition(state, input);
                Moved expected = EXPECTED.get(state + "/" + input);
                if (expected != null) {
                    assertThat(actual).as(state + " + " + input).isEqualTo(expected);
                    moves++;
                } else {
                    assertThat(actual).as(state + " + " + input + " must be ignored")
                            .isEqualTo(new Ignored(state, input));
                }
            }
        }
        assertThat(moves).isEqualTo(9);
    }

    @Test
    void lateChargeWhileRefundingIsIgnored() {
        // Why late replies are safe (spec section 8): the refund follows the charge on one partition.
        assertThat(SagaStateMachine.transition(REFUNDING_PAYMENT, Input.PAYMENT_CHARGED)).isInstanceOf(Ignored.class);
    }

    @Test
    void terminalStatesIgnoreEverything() {
        for (Input input : Input.values()) {
            assertThat(SagaStateMachine.transition(CONFIRMED, input)).isInstanceOf(Ignored.class);
            assertThat(SagaStateMachine.transition(CANCELLED, input)).isInstanceOf(Ignored.class);
        }
    }

    @Test
    void theChargeIsThePivot() {
        // Before the charge, compensation undoes; after it, the remaining step only retries.
        assertThat(SagaStateMachine.givesUpOnTimeout(RESERVING_STOCK)).isTrue();
        assertThat(SagaStateMachine.givesUpOnTimeout(CHARGING_PAYMENT)).isTrue();
        assertThat(SagaStateMachine.givesUpOnTimeout(COMMITTING_STOCK)).isFalse();
        assertThat(SagaStateMachine.givesUpOnTimeout(REFUNDING_PAYMENT)).isFalse();
        assertThat(SagaStateMachine.givesUpOnTimeout(RELEASING_STOCK)).isFalse();
    }
}
