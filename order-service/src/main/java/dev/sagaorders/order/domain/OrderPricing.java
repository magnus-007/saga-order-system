package dev.sagaorders.order.domain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Validates a draft against the catalog and computes the total. Pure: the caller loads the
 * catalog rows. Money stays in long minor units and overflow fails loudly (Math.*Exact).
 */
public final class OrderPricing {

    public static final int MAX_LINES = 20;
    public static final int MAX_QUANTITY = 100;

    private OrderPricing() {
    }

    public sealed interface Result permits Priced, Rejected {
    }

    public record Priced(PricedOrder order) implements Result {
    }

    public record Rejected(List<FieldError> errors) implements Result {
        public Rejected {
            errors = List.copyOf(errors);
        }
    }

    public static Result price(OrderDraft draft, Map<String, CatalogItem> catalog) {
        List<FieldError> errors = new ArrayList<>();
        List<OrderLine> lines = draft.lines();
        if (lines.isEmpty() || lines.size() > MAX_LINES) {
            errors.add(new FieldError("items", "must contain 1 to " + MAX_LINES + " items"));
        }
        Set<String> seen = new HashSet<>();
        List<PricedOrder.Line> priced = new ArrayList<>();
        long total = 0;
        for (int i = 0; i < lines.size(); i++) {
            OrderLine line = lines.get(i);
            String field = "items[" + i + "]";
            if (line.quantity() < 1 || line.quantity() > MAX_QUANTITY) {
                errors.add(new FieldError(field + ".quantity", "must be between 1 and " + MAX_QUANTITY));
                continue;
            }
            if (!seen.add(line.sku())) {
                errors.add(new FieldError(field + ".sku", "duplicate SKU; combine the quantities"));
                continue;
            }
            CatalogItem item = catalog.get(line.sku());
            if (item == null || !item.active()) {
                errors.add(new FieldError(field + ".sku", "unknown or inactive SKU"));
                continue;
            }
            if (!item.currency().equals(draft.currency())) {
                errors.add(new FieldError("currency", "does not match the catalog currency of " + line.sku()));
                continue;
            }
            total = Math.addExact(total, Math.multiplyExact(item.unitPriceMinor(), (long) line.quantity()));
            priced.add(new PricedOrder.Line(line.sku(), line.quantity(), item.unitPriceMinor()));
        }
        if (!errors.isEmpty()) {
            return new Rejected(errors);
        }
        return new Priced(new PricedOrder(draft.currency(), total, priced));
    }
}
