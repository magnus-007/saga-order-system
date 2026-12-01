package dev.sagaorders.inventory.api;

import dev.sagaorders.inventory.application.StockAdminService;
import dev.sagaorders.inventory.domain.StockBelowReservedException;
import dev.sagaorders.inventory.domain.StockLevel;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/v1/stock")
class StockAdminController {

    private static final String SKU = "[A-Za-z0-9._-]{1,64}";

    private final StockAdminService stock;

    StockAdminController(StockAdminService stock) {
        this.stock = stock;
    }

    public record SetStockRequest(@NotNull @Min(0) @Max(1_000_000) Integer onHand) {
    }

    public record StockResponse(String sku, int onHand, int reserved, int available) {
        static StockResponse from(StockLevel s) {
            return new StockResponse(s.sku(), s.onHand(), s.reserved(), s.available());
        }
    }

    @PutMapping("/{sku}")
    StockResponse put(@PathVariable("sku") @Pattern(regexp = SKU) String sku, @Valid @RequestBody SetStockRequest request) {
        return StockResponse.from(stock.setOnHand(sku, request.onHand()));
    }

    @GetMapping("/{sku}")
    ResponseEntity<StockResponse> get(@PathVariable("sku") @Pattern(regexp = SKU) String sku) {
        return stock.find(sku).map(s -> ResponseEntity.ok(StockResponse.from(s)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** On-hand below what is reserved would break the stock invariant: 409. */
    @ExceptionHandler(StockBelowReservedException.class)
    ProblemDetail belowReserved(StockBelowReservedException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        p.setTitle("On-hand below reserved");
        return p;
    }
}
