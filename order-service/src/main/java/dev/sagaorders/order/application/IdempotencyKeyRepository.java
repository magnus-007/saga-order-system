package dev.sagaorders.order.application;

import java.util.Optional;
import java.util.UUID;

/** Port: idempotency keys, scoped per customer. */
public interface IdempotencyKeyRepository {

    record Entry(String requestHash, UUID orderId) {
    }

    /**
     * Inserts the key unless it exists. Returns false if it was already there. A concurrent
     * insert of the same key blocks until the other transaction ends, so callers never see a
     * half-created order.
     */
    boolean claim(String customerId, UUID key, String requestHash, UUID orderId);

    Optional<Entry> find(String customerId, UUID key);
}
