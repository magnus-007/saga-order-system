package dev.sagaorders.order.infrastructure.persistence;

import dev.sagaorders.order.application.NewOrder;
import dev.sagaorders.order.application.OrderForSaga;
import dev.sagaorders.order.application.OrderRepository;
import dev.sagaorders.order.application.OrderView;
import dev.sagaorders.order.domain.OrderStatus;
import dev.sagaorders.order.domain.SagaState;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JpaOrderRepository implements OrderRepository {

    private final EntityManager em;
    private final JdbcClient jdbc;

    JpaOrderRepository(EntityManager em, JdbcClient jdbc) {
        this.em = em;
        this.jdbc = jdbc;
    }

    @Override
    public void insert(NewOrder order) {
        Instant now = Instant.now();
        var items = order.priced().lines().stream()
                .map(l -> new OrderEntity.Item(l.sku(), l.quantity(), l.unitPriceMinor()))
                .toList();
        em.persist(new OrderEntity(order.orderId(), order.customerId(), OrderStatus.PENDING.name(),
                order.priced().currency(), order.priced().totalMinor(), order.paymentToken(), now, items));
        // M1 records the saga at its first state; M2 adds the ReserveStock outbox row and deadline.
        em.persist(new SagaInstanceEntity(order.sagaId(), order.orderId(), SagaState.RESERVING_STOCK.name(), now));
        em.persist(new SagaStepLogEntity(order.sagaId(), null, SagaState.RESERVING_STOCK.name(), null,
                "ORDER_PLACED", now));
    }

    @Override
    public Optional<OrderView> find(UUID orderId) {
        return Optional.ofNullable(em.find(OrderEntity.class, orderId)).map(JpaOrderRepository::toView);
    }

    @Override
    public Optional<OrderForSaga> findForSaga(UUID orderId) {
        return Optional.ofNullable(em.find(OrderEntity.class, orderId)).map(e -> new OrderForSaga(e.getId(),
                e.getCurrency(), e.getTotalMinor(), e.getPaymentToken(),
                e.getItems().stream().map(i -> new OrderForSaga.Line(i.getSku(), i.getQuantity())).toList()));
    }

    @Override
    public void updateStatus(UUID orderId, OrderStatus status, String cancelReason) {
        em.find(OrderEntity.class, orderId).finish(status.name(), cancelReason, Instant.now());
    }

    @Override
    public List<OrderView> listForCustomer(String customerId, OrderStatus status, UUID before, int limit) {
        // Keyset pagination: uses the (customer_id, id DESC) index, stable under inserts.
        List<UUID> ids = jdbc.sql("""
                        SELECT id FROM orders
                        WHERE customer_id = :customer
                          AND (CAST(:status AS TEXT) IS NULL OR status = :status)
                          AND (CAST(:before AS UUID) IS NULL OR id < :before)
                        ORDER BY id DESC
                        LIMIT :limit""")
                .param("customer", customerId)
                .param("status", status == null ? null : status.name())
                .param("before", before)
                .param("limit", limit)
                .query(UUID.class)
                .list();
        if (ids.isEmpty()) {
            return List.of();
        }
        var byId = em.createQuery("SELECT o FROM OrderEntity o WHERE o.id IN :ids", OrderEntity.class)
                .setParameter("ids", ids)
                .getResultStream()
                .collect(java.util.stream.Collectors.toMap(OrderEntity::getId, JpaOrderRepository::toView));
        return ids.stream().map(byId::get).toList();
    }

    private static OrderView toView(OrderEntity e) {
        return new OrderView(e.getId(), e.getCustomerId(), OrderStatus.valueOf(e.getStatus()), e.getCurrency(),
                e.getTotalMinor(), e.getCancelReason(), e.getCreatedAt(), e.getUpdatedAt(),
                e.getItems().stream()
                        .map(i -> new OrderView.Item(i.getSku(), i.getQuantity(), i.getUnitPriceMinor()))
                        .toList());
    }
}
