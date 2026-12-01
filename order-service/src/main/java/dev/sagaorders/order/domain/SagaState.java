package dev.sagaorders.order.domain;

/** Saga states from spec section 8; names are stored as-is in saga_instances.state. */
public enum SagaState {
    RESERVING_STOCK,
    CHARGING_PAYMENT,
    COMMITTING_STOCK,
    REFUNDING_PAYMENT,
    RELEASING_STOCK,
    CONFIRMED,
    CANCELLED;

    public boolean isTerminal() {
        return this == CONFIRMED || this == CANCELLED;
    }
}
