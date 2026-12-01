package dev.sagaorders.inventory.application;

import dev.sagaorders.inventory.domain.StockLevel;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Port: stock rows. */
public interface StockRepository {

    /** Locks the rows (SELECT ... FOR UPDATE) in the given order; missing SKUs are absent. */
    Map<String, StockLevel> lock(List<String> skusInLockOrder);

    /** Creates the row with zero stock if it does not exist, then locks it. */
    StockLevel lockOrCreate(String sku);

    Optional<StockLevel> find(String sku);

    void update(List<StockLevel> levels);
}
