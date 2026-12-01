package dev.sagaorders.inventory.application;

import dev.sagaorders.inventory.domain.StockLevel;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
public class StockAdminService {

    private final StockRepository stock;

    public StockAdminService(StockRepository stock) {
        this.stock = stock;
    }

    /** Sets on-hand; refuses to go below what is currently reserved. */
    @Transactional
    public StockLevel setOnHand(String sku, int onHand) {
        StockLevel updated = stock.lockOrCreate(sku).withOnHand(onHand);
        stock.update(List.of(updated));
        return updated;
    }

    @Transactional(readOnly = true)
    public Optional<StockLevel> find(String sku) {
        return stock.find(sku);
    }
}
