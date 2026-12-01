package dev.sagaorders.order.domain;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderPricingTest {

    private static final Map<String, CatalogItem> CATALOG = Map.of(
            "BOOK-001", new CatalogItem("BOOK-001", 49_900, "INR", true),
            "PEN-010", new CatalogItem("PEN-010", 2_500, "INR", true),
            "OLD-1", new CatalogItem("OLD-1", 100, "INR", false),
            "USD-1", new CatalogItem("USD-1", 100, "USD", true));

    private static OrderDraft draft(OrderLine... lines) {
        return new OrderDraft("INR", "tok_ok", List.of(lines));
    }

    @Test
    void pricesFromCatalogAndSumsInMinorUnits() {
        var result = OrderPricing.price(draft(new OrderLine("BOOK-001", 2), new OrderLine("PEN-010", 1)), CATALOG);

        assertThat(result).isInstanceOf(OrderPricing.Priced.class);
        PricedOrder order = ((OrderPricing.Priced) result).order();
        assertThat(order.totalMinor()).isEqualTo(2 * 49_900 + 2_500);
        assertThat(order.lines()).containsExactly(
                new PricedOrder.Line("BOOK-001", 2, 49_900), new PricedOrder.Line("PEN-010", 1, 2_500));
    }

    @Test
    void rejectsUnknownAndInactiveSkus() {
        var result = OrderPricing.price(draft(new OrderLine("NOPE", 1), new OrderLine("OLD-1", 1)), CATALOG);

        assertThat(((OrderPricing.Rejected) result).errors()).extracting(FieldError::field)
                .containsExactly("items[0].sku", "items[1].sku");
    }

    @Test
    void rejectsCurrencyMismatch() {
        var result = OrderPricing.price(draft(new OrderLine("USD-1", 1)), CATALOG);

        assertThat(((OrderPricing.Rejected) result).errors()).extracting(FieldError::field).containsExactly("currency");
    }

    @Test
    void rejectsQuantitiesOutsideOneToHundred() {
        var result = OrderPricing.price(draft(new OrderLine("BOOK-001", 0), new OrderLine("PEN-010", 101)), CATALOG);

        assertThat(((OrderPricing.Rejected) result).errors()).extracting(FieldError::field)
                .containsExactly("items[0].quantity", "items[1].quantity");
    }

    @Test
    void rejectsDuplicateSkus() {
        var result = OrderPricing.price(draft(new OrderLine("PEN-010", 1), new OrderLine("PEN-010", 2)), CATALOG);

        assertThat(((OrderPricing.Rejected) result).errors()).extracting(FieldError::field).containsExactly("items[1].sku");
    }

    @Test
    void rejectsEmptyAndOversizedOrders() {
        assertThat(OrderPricing.price(draft(), CATALOG)).isInstanceOf(OrderPricing.Rejected.class);

        OrderLine[] many = IntStream.range(0, 21).mapToObj(i -> new OrderLine("S" + i, 1)).toArray(OrderLine[]::new);
        var catalog = new java.util.HashMap<String, CatalogItem>();
        for (OrderLine l : many) {
            catalog.put(l.sku(), new CatalogItem(l.sku(), 1, "INR", true));
        }
        assertThat(OrderPricing.price(draft(many), catalog)).isInstanceOf(OrderPricing.Rejected.class);
    }

    @Test
    void overflowFailsInsteadOfWrapping() {
        var huge = Map.of("BIG", new CatalogItem("BIG", Long.MAX_VALUE / 2, "INR", true));
        assertThatThrownBy(() -> OrderPricing.price(draft(new OrderLine("BIG", 3)), huge))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void draftToStringNeverContainsThePaymentToken() {
        assertThat(new OrderDraft("INR", "tok_secret_123", List.of()).toString()).doesNotContain("tok_secret_123");
    }
}
