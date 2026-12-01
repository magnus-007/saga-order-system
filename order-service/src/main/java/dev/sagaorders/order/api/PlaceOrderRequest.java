package dev.sagaorders.order.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/** SKUs and quantities only: any price or total a client sends is ignored (spec section 6). */
public record PlaceOrderRequest(
        @NotNull @Pattern(regexp = "[A-Z]{3}", message = "must be an ISO 4217 code") String currency,
        @NotBlank @Size(max = 128) String paymentToken,
        @NotNull @Size(min = 1, max = 20) List<@NotNull @Valid Item> items) {

    public record Item(
            @NotBlank @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9._-]+") String sku,
            @NotNull @Min(1) @Max(100) Integer quantity) {
    }

    @Override
    public String toString() {
        return "PlaceOrderRequest[currency=" + currency + ", items=" + items + "]";
    }
}
