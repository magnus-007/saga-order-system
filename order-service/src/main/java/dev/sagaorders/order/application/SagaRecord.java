package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.SagaState;

import java.util.UUID;

public record SagaRecord(UUID id, UUID orderId, SagaState state) {
}
