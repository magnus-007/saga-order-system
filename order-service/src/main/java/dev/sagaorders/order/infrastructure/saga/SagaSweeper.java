package dev.sagaorders.order.infrastructure.saga;

import dev.sagaorders.order.application.SagaOrchestrator;
import dev.sagaorders.order.application.SagaRepository;
import dev.sagaorders.order.application.SagaTimeouts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

/**
 * Fires saga timeouts (spec section 9): every second, find sagas whose deadline has passed and
 * handle each in its own transaction, claimed with FOR UPDATE SKIP LOCKED so a saga being
 * handled elsewhere is skipped. Deadlines live in the database, so timeouts survive restarts
 * (failure-matrix row 10).
 */
@Component
@EnableConfigurationProperties(SagaTimeouts.class)
class SagaSweeper {

    private static final Logger log = LoggerFactory.getLogger(SagaSweeper.class);

    private final SagaRepository sagas;
    private final SagaOrchestrator orchestrator;
    private final TransactionTemplate tx;
    private final boolean enabled;

    SagaSweeper(SagaRepository sagas, SagaOrchestrator orchestrator, TransactionTemplate tx,
                @Value("${saga.sweeper.enabled:true}") boolean enabled) {
        this.sagas = sagas;
        this.orchestrator = orchestrator;
        this.tx = tx;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${saga.sweeper.interval:PT1S}")
    void sweep() {
        if (!enabled) {
            return;
        }
        for (UUID id : sagas.dueSagaIds(100)) {
            try (var a = MDC.putCloseable("sagaId", id.toString())) {
                tx.executeWithoutResult(s -> sagas.lockIfDue(id).ifPresent(saga -> {
                    try (var b = MDC.putCloseable("orderId", saga.orderId().toString())) {
                        orchestrator.onDeadline(saga);
                    }
                }));
            } catch (RuntimeException e) {
                log.warn("Timeout handling for saga {} failed; will retry: {}", id, e.toString());
            }
        }
    }
}
