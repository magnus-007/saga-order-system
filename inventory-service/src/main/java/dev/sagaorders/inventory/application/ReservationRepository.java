package dev.sagaorders.inventory.application;

import dev.sagaorders.inventory.domain.Reservation;
import dev.sagaorders.inventory.domain.ReservationStatus;

import java.util.Optional;
import java.util.UUID;

/** Port: reservations, at most one per order. */
public interface ReservationRepository {

    /** Locks the order's reservation row if it exists. */
    Optional<Reservation> lockByOrderId(UUID orderId);

    void insert(Reservation reservation);

    void updateStatus(UUID reservationId, ReservationStatus status);
}
