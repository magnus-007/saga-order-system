package dev.sagaorders.order.domain;

import dev.sagaorders.order.domain.SagaStateMachine.Command;
import dev.sagaorders.order.domain.SagaStateMachine.Ignored;
import dev.sagaorders.order.domain.SagaStateMachine.Input;
import dev.sagaorders.order.domain.SagaStateMachine.Moved;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** M2 scope: the happy path; every other (state, input) pair is ignored. M3 completes the table. */
class SagaStateMachineTest {

    @Test
    void startReservesStock() {
        assertThat(SagaStateMachine.start())
                .isEqualTo(new Moved(null, SagaState.RESERVING_STOCK, List.of(Command.RESERVE_STOCK), Optional.empty()));
    }

    @Test
    void happyPathTransitions() {
        assertThat(SagaStateMachine.transition(SagaState.RESERVING_STOCK, Input.STOCK_RESERVED)).isEqualTo(
                new Moved(SagaState.RESERVING_STOCK, SagaState.CHARGING_PAYMENT, List.of(Command.CHARGE_PAYMENT), Optional.empty()));
        assertThat(SagaStateMachine.transition(SagaState.CHARGING_PAYMENT, Input.PAYMENT_CHARGED)).isEqualTo(
                new Moved(SagaState.CHARGING_PAYMENT, SagaState.COMMITTING_STOCK, List.of(Command.COMMIT_STOCK), Optional.empty()));
        assertThat(SagaStateMachine.transition(SagaState.COMMITTING_STOCK, Input.STOCK_COMMITTED)).isEqualTo(
                new Moved(SagaState.COMMITTING_STOCK, SagaState.CONFIRMED, List.of(Command.ORDER_CONFIRMED),
                        Optional.of(OrderStatus.CONFIRMED)));
    }

    @Test
    void everyOtherPairIsIgnored() {
        Set<String> happy = Set.of("RESERVING_STOCK/STOCK_RESERVED", "CHARGING_PAYMENT/PAYMENT_CHARGED",
                "COMMITTING_STOCK/STOCK_COMMITTED");
        for (SagaState state : SagaState.values()) {
            for (Input input : Input.values()) {
                var outcome = SagaStateMachine.transition(state, input);
                if (happy.contains(state + "/" + input)) {
                    assertThat(outcome).isInstanceOf(Moved.class);
                } else {
                    assertThat(outcome).as(state + " + " + input).isEqualTo(new Ignored(state, input));
                }
            }
        }
    }

    @Test
    void terminalStatesIgnoreEverything() {
        for (Input input : Input.values()) {
            assertThat(SagaStateMachine.transition(SagaState.CONFIRMED, input)).isInstanceOf(Ignored.class);
            assertThat(SagaStateMachine.transition(SagaState.CANCELLED, input)).isInstanceOf(Ignored.class);
        }
    }
}
