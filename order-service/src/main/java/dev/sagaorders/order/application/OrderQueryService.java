package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.OrderStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class OrderQueryService {

    public record Page(List<OrderView> items, UUID nextCursor) {
    }

    private final OrderRepository orders;

    public OrderQueryService(OrderRepository orders) {
        this.orders = orders;
    }

    /** Another customer's order is indistinguishable from a missing one (404, spec section 10). */
    public Optional<OrderView> findOwned(String customerId, UUID orderId) {
        return orders.find(orderId).filter(o -> o.customerId().equals(customerId));
    }

    public Page list(String customerId, OrderStatus status, UUID before, int limit) {
        List<OrderView> rows = orders.listForCustomer(customerId, status, before, limit + 1);
        if (rows.size() <= limit) {
            return new Page(rows, null);
        }
        List<OrderView> page = rows.subList(0, limit);
        return new Page(page, page.getLast().id());
    }
}
