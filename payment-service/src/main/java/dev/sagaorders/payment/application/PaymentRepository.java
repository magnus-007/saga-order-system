package dev.sagaorders.payment.application;

import dev.sagaorders.payment.domain.Payment;

import java.util.Optional;
import java.util.UUID;

/** Port: payment records, at most one per order. */
public interface PaymentRepository {

    Optional<Payment> findByOrderId(UUID orderId);

    /** Inserts unless the order already has a record; returns false in that case. */
    boolean insertIfAbsent(Payment payment);

    /** Optimistic update on {@code version}; returns false if the row changed meanwhile. */
    boolean update(Payment payment);
}
