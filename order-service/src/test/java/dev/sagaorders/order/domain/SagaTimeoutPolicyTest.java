package dev.sagaorders.order.domain;

import dev.sagaorders.order.domain.SagaTimeoutPolicy.Decision;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Spec section 9, "Timeouts". */
class SagaTimeoutPolicyTest {

    private final SagaTimeoutPolicy policy = new SagaTimeoutPolicy(Duration.ofSeconds(30), Duration.ofMinutes(5), 2, 10);

    @Test
    void stepsBeforeThePivotAreResentTwiceThenGiveUp() {
        for (SagaState s : new SagaState[]{SagaState.RESERVING_STOCK, SagaState.CHARGING_PAYMENT}) {
            assertThat(policy.onDeadline(s, 0, Duration.ofSeconds(30))).isEqualTo(new Decision.Resend(Duration.ofSeconds(30), false));
            assertThat(policy.onDeadline(s, 1, Duration.ofSeconds(30))).isEqualTo(new Decision.Resend(Duration.ofSeconds(30), false));
            assertThat(policy.onDeadline(s, 2, Duration.ofSeconds(30))).isEqualTo(new Decision.GiveUp());
        }
    }

    @Test
    void stepsAfterThePivotAndCompensationsNeverGiveUpAndBackOff() {
        for (SagaState s : new SagaState[]{SagaState.COMMITTING_STOCK, SagaState.REFUNDING_PAYMENT, SagaState.RELEASING_STOCK}) {
            assertThat(policy.onDeadline(s, 0, Duration.ofSeconds(30))).isEqualTo(new Decision.Resend(Duration.ofSeconds(60), false));
            assertThat(policy.onDeadline(s, 1, Duration.ofSeconds(30))).isEqualTo(new Decision.Resend(Duration.ofSeconds(120), false));
            assertThat(policy.onDeadline(s, 2, Duration.ofSeconds(30))).isEqualTo(new Decision.Resend(Duration.ofSeconds(240), false));
            // capped at 5 minutes
            assertThat(policy.onDeadline(s, 5, Duration.ofSeconds(30))).isEqualTo(new Decision.Resend(Duration.ofMinutes(5), false));
            // alert from the 10th re-send on, and it keeps going
            assertThat(policy.onDeadline(s, 9, Duration.ofSeconds(30))).isEqualTo(new Decision.Resend(Duration.ofMinutes(5), true));
            assertThat(policy.onDeadline(s, 500, Duration.ofSeconds(30))).isEqualTo(new Decision.Resend(Duration.ofMinutes(5), true));
        }
    }

    @Test
    void terminalStatesHaveNoDeadline() {
        assertThat(policy.onDeadline(SagaState.CONFIRMED, 0, Duration.ofSeconds(30))).isEqualTo(new Decision.None());
        assertThat(policy.onDeadline(SagaState.CANCELLED, 0, Duration.ofSeconds(30))).isEqualTo(new Decision.None());
    }
}
