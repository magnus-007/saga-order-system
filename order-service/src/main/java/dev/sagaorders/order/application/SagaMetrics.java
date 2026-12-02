package dev.sagaorders.order.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;

/**
 * Saga outcome metrics (spec section 11). Each is recorded only after the transaction that made
 * the change commits: a transaction that rolls back and is retried (optimistic-lock conflict,
 * database reset) would otherwise be counted once per attempt.
 */
@Component
public class SagaMetrics {

    private final MeterRegistry meters;
    private final Counter started;
    private final Counter completed;

    public SagaMetrics(MeterRegistry meters) {
        this.meters = meters;
        this.started = Counter.builder("saga.started").description("Sagas started").register(meters);
        this.completed = Counter.builder("saga.completed").description("Sagas ending CONFIRMED").register(meters);
    }

    void sagaStarted() {
        afterCommit(started::increment);
    }

    void sagaConfirmed(Duration age) {
        afterCommit(() -> {
            completed.increment();
            duration("CONFIRMED").record(age);
        });
    }

    void sagaCancelled(String reason, Duration age) {
        String tag = reason == null || reason.isBlank() ? "UNKNOWN" : reason;
        afterCommit(() -> {
            Counter.builder("saga.compensated").tag("reason", tag)
                    .description("Sagas ending CANCELLED, by reason").register(meters).increment();
            duration("CANCELLED").record(age);
        });
    }

    /** A deadline expired in {@code step} (re-send or give-up). */
    void timeout(String step) {
        afterCommit(() -> Counter.builder("saga.timeouts").tag("step", step)
                .description("Saga deadline expiries per step").register(meters).increment());
    }

    /** Start to terminal state. Exported as a histogram so Prometheus can compute p95 across instances. */
    private Timer duration(String outcome) {
        return Timer.builder("saga.duration").tag("outcome", outcome)
                .description("Saga start to terminal state")
                .publishPercentileHistogram()
                .minimumExpectedValue(Duration.ofMillis(10))
                .maximumExpectedValue(Duration.ofMinutes(10))
                .register(meters);
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
