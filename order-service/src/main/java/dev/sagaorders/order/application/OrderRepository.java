package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.OrderStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Port: order persistence. Implemented in infrastructure. */
public interface OrderRepository {

    /** Inserts the PENDING order, its items, its saga row and the first step-log entry. */
    void insert(NewOrder order);

    Optional<OrderView> find(UUID orderId);

    Optional<OrderForSaga> findForSaga(UUID orderId);

    /** Sets the final status once the saga ends (CONFIRMED or CANCELLED). */
    void updateStatus(UUID orderId, OrderStatus status);

    /**
     * Records why the saga is cancelling when compensation starts; the order stays PENDING
     * until compensation finishes, then becomes CANCELLED with this reason.
     */
    void recordCancelReason(UUID orderId, String reason);

    /** Newest first; {@code before} is the keyset cursor (exclusive), may be null. */
    List<OrderView> listForCustomer(String customerId, OrderStatus status, UUID before, int limit);
}
