package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.SagaState;
import dev.sagaorders.order.domain.SagaTimeoutPolicy;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.Map;

/**
 * Step timeouts (spec section 9): 30 s by default, configurable per step under
 * {@code saga.timeouts.steps.<STATE>}; re-send and backoff limits for the policy.
 */
@ConfigurationProperties("saga.timeouts")
public record SagaTimeouts(@DefaultValue("PT30S") Duration defaultTimeout, Map<SagaState, Duration> steps,
                           @DefaultValue("PT5M") Duration backoffCap, @DefaultValue("2") int maxResends,
                           @DefaultValue("10") int alertAfter) {

    public SagaTimeouts {
        steps = steps == null ? Map.of() : Map.copyOf(steps);
    }

    public Duration forStep(SagaState state) {
        return steps.getOrDefault(state, defaultTimeout);
    }

    public SagaTimeoutPolicy policy() {
        return new SagaTimeoutPolicy(defaultTimeout, backoffCap, maxResends, alertAfter);
    }
}
