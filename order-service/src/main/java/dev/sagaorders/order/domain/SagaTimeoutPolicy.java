package dev.sagaorders.order.domain;

import java.time.Duration;

/**
 * What to do when a saga's deadline passes (spec section 9). {@code attempt} is how many times
 * the current command has already been re-sent.
 * <ul>
 *   <li>Before the pivot: re-send up to {@code maxResends} times, then give up (compensate).</li>
 *   <li>After the pivot and during compensation: re-send forever with exponential backoff
 *       capped at {@code backoffCap}, alerting from the {@code alertAfter}-th re-send on.</li>
 * </ul>
 */
public record SagaTimeoutPolicy(Duration defaultTimeout, Duration backoffCap, int maxResends, int alertAfter) {

    public sealed interface Decision {
        record Resend(Duration nextDeadlineIn, boolean alert) implements Decision {
        }

        record GiveUp() implements Decision {
        }

        record None() implements Decision {
        }
    }

    public Decision onDeadline(SagaState state, int attempt, Duration stepTimeout) {
        if (state.isTerminal()) {
            return new Decision.None();
        }
        if (SagaStateMachine.givesUpOnTimeout(state)) {
            return attempt < maxResends ? new Decision.Resend(stepTimeout, false) : new Decision.GiveUp();
        }
        int doublings = Math.min(attempt + 1, 20); // 2^20 × any sane timeout is past the cap
        Duration backoff = stepTimeout.multipliedBy(1L << doublings);
        Duration next = backoff.compareTo(backoffCap) > 0 ? backoffCap : backoff;
        return new Decision.Resend(next, attempt + 1 >= alertAfter);
    }
}
