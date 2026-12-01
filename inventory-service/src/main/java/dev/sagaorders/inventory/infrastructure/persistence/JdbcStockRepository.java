package dev.sagaorders.inventory.infrastructure.persistence;

import dev.sagaorders.inventory.application.StockRepository;
import dev.sagaorders.inventory.domain.StockLevel;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
class JdbcStockRepository implements StockRepository {

    private static final RowMapper<StockLevel> ROW =
            (rs, n) -> new StockLevel(rs.getString("sku"), rs.getInt("on_hand"), rs.getInt("reserved"));

    private final JdbcClient jdbc;

    JdbcStockRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Map<String, StockLevel> lock(List<String> skusInLockOrder) {
        Map<String, StockLevel> locked = new LinkedHashMap<>();
        if (skusInLockOrder.isEmpty()) {
            return locked;
        }
        // ORDER BY makes Postgres take the row locks in SKU order.
        jdbc.sql("SELECT sku, on_hand, reserved FROM stock WHERE sku IN (:skus) ORDER BY sku FOR UPDATE")
                .param("skus", skusInLockOrder)
                .query(ROW)
                .list()
                .forEach(s -> locked.put(s.sku(), s));
        return locked;
    }

    @Override
    public StockLevel lockOrCreate(String sku) {
        jdbc.sql("INSERT INTO stock (sku, on_hand, reserved) VALUES (:sku, 0, 0) ON CONFLICT DO NOTHING")
                .param("sku", sku)
                .update();
        return lock(List.of(sku)).get(sku);
    }

    @Override
    public Optional<StockLevel> find(String sku) {
        return jdbc.sql("SELECT sku, on_hand, reserved FROM stock WHERE sku = :sku").param("sku", sku).query(ROW).optional();
    }

    @Override
    public void update(List<StockLevel> levels) {
        for (StockLevel s : levels) {
            jdbc.sql("UPDATE stock SET on_hand = :onHand, reserved = :reserved, version = version + 1 WHERE sku = :sku")
                    .param("onHand", s.onHand())
                    .param("reserved", s.reserved())
                    .param("sku", s.sku())
                    .update();
        }
    }
}
