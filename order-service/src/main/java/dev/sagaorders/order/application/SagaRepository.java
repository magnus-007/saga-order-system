package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.SagaState;

import java.util.Optional;
import java.util.UUID;

/** Port: saga instances and their append-only step log. */
public interface SagaRepository {

    Optional<SagaRecord> findByOrderId(UUID orderId);

    /**
     * Moves the saga to {@code to} and appends a step-log row. Optimistic locking: if the saga
     * changed since it was read, the transaction fails and the message is retried.
     */
    void moveTo(SagaRecord saga, SagaState to, UUID triggerMessageId, String note);

    /** Appends a step-log row without changing state (for example IGNORED_STALE_REPLY). */
    void log(SagaRecord saga, UUID triggerMessageId, String note);
}
