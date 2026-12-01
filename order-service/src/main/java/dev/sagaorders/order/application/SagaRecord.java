package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.SagaState;

import java.util.UUID;

/** A saga as loaded for one decision; {@code version} guards the write that follows. */
public record SagaRecord(UUID id, UUID orderId, SagaState state, int attempt, long version) {
}
