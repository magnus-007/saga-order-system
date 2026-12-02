package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.SagaState;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Port: saga instances and their append-only step log. Deadlines are computed with the
 * database clock (spec section 14), so service clocks never matter.
 */
public interface SagaRepository {

    /** Inserts the saga in its first state with a deadline, plus the first step-log row. */
    void create(UUID sagaId, UUID orderId, SagaState state, Duration timeout, String note);

    Optional<SagaRecord> findByOrderId(UUID orderId);

    /** Ids of non-terminal sagas whose deadline has passed, oldest first. */
    List<UUID> dueSagaIds(int limit);

    /** Locks a due saga (FOR UPDATE SKIP LOCKED); empty if no longer due or locked elsewhere. */
    Optional<SagaRecord> lockIfDue(UUID sagaId);

    /**
     * Moves the saga and logs the step. A non-terminal state gets a fresh deadline and a reset
     * attempt counter. Fails if the saga changed since it was read (optimistic locking), so the
     * triggering message is retried on fresh state.
     *
     * @return how long ago the saga started, on the database clock
     */
    Duration moveTo(SagaRecord saga, SagaState to, Duration timeout, UUID triggerMessageId, String note);

    /** Same state, one more re-send, new deadline; logs the step. Optimistic like moveTo. */
    void rescheduled(SagaRecord saga, Duration nextDeadlineIn, String note);

    /** Appends a step-log row without changing state (for example IGNORED_STALE_REPLY). */
    void log(SagaRecord saga, UUID triggerMessageId, String note);

    record Step(SagaState fromState, SagaState toState, UUID triggerMessageId, String note, Instant at) {
    }

    record SagaDetails(UUID sagaId, UUID orderId, SagaState state, Instant deadlineAt, int attempt,
                       Instant createdAt, Instant updatedAt, List<Step> steps) {
    }

    Optional<SagaDetails> details(UUID orderId);
}
