package dev.sagaorders.inventory.domain;

import java.util.List;
import java.util.UUID;

/**
 * Stock held for one order. A RELEASED reservation with no lines is a tombstone: it records
 * that the saga gave up on this order before anything was held (spec section 5).
 */
public record Reservation(UUID id, UUID orderId, ReservationStatus status, List<ReservationLine> lines) {

    public Reservation {
        lines = List.copyOf(lines);
    }

    public boolean isTombstone() {
        return status == ReservationStatus.RELEASED && lines.isEmpty();
    }

    Reservation withStatus(ReservationStatus newStatus) {
        return new Reservation(id, orderId, newStatus, lines);
    }
}
