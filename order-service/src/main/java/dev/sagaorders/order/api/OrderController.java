package dev.sagaorders.order.api;

import dev.sagaorders.order.application.OrderQueryService;
import dev.sagaorders.order.application.PlaceOrderService;
import dev.sagaorders.order.domain.OrderDraft;
import dev.sagaorders.order.domain.OrderLine;
import dev.sagaorders.order.domain.OrderStatus;
import dev.sagaorders.order.domain.PageCursor;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders")
class OrderController {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;

    private final PlaceOrderService placeOrder;
    private final OrderQueryService queries;

    OrderController(PlaceOrderService placeOrder, OrderQueryService queries) {
        this.placeOrder = placeOrder;
        this.queries = queries;
    }

    public record PlacedResponse(UUID orderId, String status) {
    }

    public record PageResponse(List<OrderResponse> items, String nextCursor) {
    }

    @PostMapping
    ResponseEntity<PlacedResponse> place(@AuthenticationPrincipal Jwt jwt,
                                         @RequestHeader("Idempotency-Key") String idempotencyKey,
                                         @Valid @RequestBody PlaceOrderRequest request) {
        UUID key = parseUuid(idempotencyKey, "Idempotency-Key");
        // customer_id is the verified token subject, never a body field (spec section 6).
        OrderDraft draft = new OrderDraft(request.currency(), request.paymentToken(),
                request.items().stream().map(i -> new OrderLine(i.sku(), i.quantity())).toList());
        PlaceOrderService.Result result = placeOrder.place(jwt.getSubject(), key, draft);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/orders/" + result.orderId()))
                .body(new PlacedResponse(result.orderId(), result.status().name()));
    }

    @GetMapping("/{id}")
    ResponseEntity<OrderResponse> get(@AuthenticationPrincipal Jwt jwt, @PathVariable("id") String id) {
        UUID orderId;
        try {
            orderId = UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
        return queries.findOwned(jwt.getSubject(), orderId)
                .map(o -> ResponseEntity.ok(OrderResponse.from(o)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping
    PageResponse list(@AuthenticationPrincipal Jwt jwt,
                      @RequestParam(name = "status", required = false) String status,
                      @RequestParam(name = "cursor", required = false) String cursor,
                      @RequestParam(name = "limit", required = false) Integer limit) {
        Map<String, String> errors = new java.util.LinkedHashMap<>();
        OrderStatus statusFilter = null;
        if (status != null) {
            try {
                statusFilter = OrderStatus.valueOf(status);
            } catch (IllegalArgumentException e) {
                errors.put("status", "must be one of PENDING, CONFIRMED, CANCELLED");
            }
        }
        UUID before = null;
        if (cursor != null) {
            before = PageCursor.decode(cursor).orElse(null);
            if (before == null) {
                errors.put("cursor", "is not a valid cursor");
            }
        }
        int pageSize = limit == null ? DEFAULT_LIMIT : limit;
        if (pageSize < 1 || pageSize > MAX_LIMIT) {
            errors.put("limit", "must be between 1 and " + MAX_LIMIT);
        }
        if (!errors.isEmpty()) {
            throw new InvalidRequestException(errors);
        }
        OrderQueryService.Page page = queries.list(jwt.getSubject(), statusFilter, before, pageSize);
        return new PageResponse(page.items().stream().map(OrderResponse::from).toList(),
                page.nextCursor() == null ? null : PageCursor.encode(page.nextCursor()));
    }

    private static UUID parseUuid(String value, String field) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new InvalidRequestException(Map.of(field, "must be a UUID"));
        }
    }
}
