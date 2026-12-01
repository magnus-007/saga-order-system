package dev.sagaorders.inventory.infrastructure.persistence;

import dev.sagaorders.inventory.application.ReservationRepository;
import dev.sagaorders.inventory.domain.Reservation;
import dev.sagaorders.inventory.domain.ReservationLine;
import dev.sagaorders.inventory.domain.ReservationStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
class JdbcReservationRepository implements ReservationRepository {

    private final JdbcClient jdbc;

    JdbcReservationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Reservation> lockByOrderId(UUID orderId) {
        record Row(UUID id, String status) {
        }
        Optional<Row> row = jdbc.sql("SELECT id, status FROM reservations WHERE order_id = :orderId FOR UPDATE")
                .param("orderId", orderId)
                .query((rs, n) -> new Row(rs.getObject("id", UUID.class), rs.getString("status")))
                .optional();
        return row.map(r -> new Reservation(r.id(), orderId, ReservationStatus.valueOf(r.status()), lines(r.id())));
    }

    private List<ReservationLine> lines(UUID reservationId) {
        return jdbc.sql("SELECT sku, quantity FROM reservation_lines WHERE reservation_id = :id ORDER BY sku")
                .param("id", reservationId)
                .query((rs, n) -> new ReservationLine(rs.getString("sku"), rs.getInt("quantity")))
                .list();
    }

    @Override
    public void insert(Reservation r) {
        jdbc.sql("INSERT INTO reservations (id, order_id, status) VALUES (:id, :orderId, :status)")
                .param("id", r.id())
                .param("orderId", r.orderId())
                .param("status", r.status().name())
                .update();
        for (ReservationLine line : r.lines()) {
            jdbc.sql("INSERT INTO reservation_lines (reservation_id, sku, quantity) VALUES (:id, :sku, :qty)")
                    .param("id", r.id())
                    .param("sku", line.sku())
                    .param("qty", line.quantity())
                    .update();
        }
    }

    @Override
    public void updateStatus(UUID reservationId, ReservationStatus status) {
        jdbc.sql("UPDATE reservations SET status = :status, updated_at = now() WHERE id = :id")
                .param("status", status.name())
                .param("id", reservationId)
                .update();
    }
}
