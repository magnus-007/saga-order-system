package dev.sagaorders.payment.infrastructure.persistence;

import dev.sagaorders.payment.application.PaymentRepository;
import dev.sagaorders.payment.domain.Payment;
import dev.sagaorders.payment.domain.PaymentStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcPaymentRepository implements PaymentRepository {

    private static final RowMapper<Payment> ROW = (rs, n) -> new Payment(
            rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class), rs.getLong("amount_minor"),
            rs.getString("currency"), PaymentStatus.valueOf(rs.getString("status")), rs.getString("provider_ref"),
            rs.getLong("version"));

    private final JdbcClient jdbc;

    JdbcPaymentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Payment> findByOrderId(UUID orderId) {
        return jdbc.sql("""
                        SELECT id, order_id, amount_minor, currency, status, provider_ref, version
                        FROM payments WHERE order_id = :orderId""")
                .param("orderId", orderId).query(ROW).optional();
    }

    @Override
    public boolean insertIfAbsent(Payment p) {
        return jdbc.sql("""
                        INSERT INTO payments (id, order_id, amount_minor, currency, status, provider_ref)
                        VALUES (:id, :orderId, :amount, :currency, :status, :ref)
                        ON CONFLICT (order_id) DO NOTHING""")
                .param("id", p.id())
                .param("orderId", p.orderId())
                .param("amount", p.amountMinor())
                .param("currency", p.currency())
                .param("status", p.status().name())
                .param("ref", p.providerRef())
                .update() == 1;
    }

    @Override
    public boolean update(Payment p) {
        return jdbc.sql("""
                        UPDATE payments SET status = :status, provider_ref = :ref, updated_at = now(),
                                            version = version + 1
                        WHERE id = :id AND version = :version""")
                .param("status", p.status().name())
                .param("ref", p.providerRef())
                .param("id", p.id())
                .param("version", p.version())
                .update() == 1;
    }
}
