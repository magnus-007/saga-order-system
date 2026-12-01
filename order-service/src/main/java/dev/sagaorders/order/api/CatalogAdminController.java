package dev.sagaorders.order.api;

import dev.sagaorders.order.application.CatalogAdminService;
import dev.sagaorders.order.domain.CatalogItem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/admin/v1/catalog")
class CatalogAdminController {

    private final CatalogAdminService catalog;

    CatalogAdminController(CatalogAdminService catalog) {
        this.catalog = catalog;
    }

    public record CatalogRequest(@NotNull @Positive Long unitPriceMinor,
                                 @NotNull @Pattern(regexp = "[A-Z]{3}", message = "must be an ISO 4217 code") String currency,
                                 @NotNull Boolean active) {
    }

    public record CatalogResponse(String sku, long unitPriceMinor, String currency, boolean active) {
    }

    @PutMapping("/{sku}")
    CatalogResponse put(@PathVariable("sku") String sku, @Valid @RequestBody CatalogRequest request) {
        if (!sku.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new InvalidRequestException(Map.of("sku", "must be 1-64 letters, digits, '.', '_' or '-'"));
        }
        CatalogItem saved = catalog.upsert(new CatalogItem(sku, request.unitPriceMinor(), request.currency(), request.active()));
        return new CatalogResponse(saved.sku(), saved.unitPriceMinor(), saved.currency(), saved.active());
    }
}
