package dev.sagaorders.order.application;

import dev.sagaorders.order.domain.Ids;
import dev.sagaorders.order.domain.OrderDraft;
import dev.sagaorders.order.domain.OrderLine;
import dev.sagaorders.order.domain.OrderPricing;
import dev.sagaorders.order.domain.OrderStatus;
import dev.sagaorders.order.domain.RequestFingerprint;
import dev.sagaorders.order.domain.SagaStateMachine;
import dev.sagaorders.messaging.OutboxWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Accepts an order: claims the idempotency key, prices the draft from the catalog and stores
 * a PENDING order with its saga row, all in one local transaction.
 */
@Service
public class PlaceOrderService {

    public record Result(UUID orderId, OrderStatus status, boolean replayed) {
    }

    private final IdempotencyKeyRepository idempotencyKeys;
    private final CatalogRepository catalog;
    private final OrderRepository orders;
    private final SagaCommands commands;
    private final OutboxWriter outbox;

    public PlaceOrderService(IdempotencyKeyRepository idempotencyKeys, CatalogRepository catalog,
                             OrderRepository orders, SagaCommands commands, OutboxWriter outbox) {
        this.idempotencyKeys = idempotencyKeys;
        this.catalog = catalog;
        this.orders = orders;
        this.commands = commands;
        this.outbox = outbox;
    }

    @Transactional
    public Result place(String customerId, UUID idempotencyKey, OrderDraft draft) {
        String fingerprint = RequestFingerprint.of(draft);
        UUID orderId = Ids.newId();

        // Key first: a replay must return the original order even if the catalog has changed since.
        if (!idempotencyKeys.claim(customerId, idempotencyKey, fingerprint, orderId)) {
            IdempotencyKeyRepository.Entry existing = idempotencyKeys.find(customerId, idempotencyKey)
                    .orElseThrow(() -> new IllegalStateException("claimed key vanished"));
            if (!existing.requestHash().equals(fingerprint)) {
                throw new IdempotencyKeyReusedException();
            }
            OrderView original = orders.find(existing.orderId())
                    .orElseThrow(() -> new IllegalStateException("idempotency key points at a missing order"));
            return new Result(original.id(), original.status(), true);
        }

        var skus = draft.lines().stream().map(OrderLine::sku).toList();
        // A rejection throws, rolling back the key claim so the client can retry with a fixed body.
        return switch (OrderPricing.price(draft, catalog.findBySkus(skus))) {
            case OrderPricing.Rejected r -> throw new OrderValidationException(r.errors());
            case OrderPricing.Priced p -> {
                UUID sagaId = Ids.newId();
                orders.insert(new NewOrder(orderId, sagaId, customerId, draft.paymentToken(), p.order()));
                // The saga's first command commits with the order (transactional outbox).
                OrderForSaga order = new OrderForSaga(orderId, p.order().currency(), p.order().totalMinor(),
                        draft.paymentToken(), p.order().lines().stream()
                        .map(l -> new OrderForSaga.Line(l.sku(), l.quantity())).toList());
                SagaStateMachine.start().commands().forEach(c -> outbox.write(commands.build(c, sagaId, order, null)));
                yield new Result(orderId, OrderStatus.PENDING, false);
            }
        };
    }
}
