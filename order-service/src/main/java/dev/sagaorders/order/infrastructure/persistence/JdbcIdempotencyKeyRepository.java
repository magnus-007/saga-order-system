package dev.sagaorders.order.infrastructure.persistence;

import dev.sagaorders.order.application.IdempotencyKeyRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcIdempotencyKeyRepository implements IdempotencyKeyRepository {

    private final JdbcClient jdbc;

    JdbcIdempotencyKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean claim(String customerId, UUID key, String requestHash, UUID orderId) {
        // ON CONFLICT DO NOTHING waits for a concurrent uncommitted insert of the same key,
        // then reports 0 rows if that transaction committed.
        int inserted = jdbc.sql("""
                        INSERT INTO idempotency_keys (customer_id, key, request_hash, order_id)
                        VALUES (:customer, :key, :hash, :orderId)
                        ON CONFLICT DO NOTHING""")
                .param("customer", customerId)
                .param("key", key)
                .param("hash", requestHash)
                .param("orderId", orderId)
                .update();
        return inserted == 1;
    }

    @Override
    public Optional<Entry> find(String customerId, UUID key) {
        return jdbc.sql("SELECT request_hash, order_id FROM idempotency_keys WHERE customer_id = :customer AND key = :key")
                .param("customer", customerId)
                .param("key", key)
                .query((rs, n) -> new Entry(rs.getString(1), rs.getObject(2, UUID.class)))
                .optional();
    }
}
