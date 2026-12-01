package dev.sagaorders.inventory.application;

import dev.sagaorders.inventory.domain.Ids;
import dev.sagaorders.inventory.domain.Reservation;
import dev.sagaorders.inventory.domain.ReservationLine;
import dev.sagaorders.inventory.domain.ReservationRules;
import dev.sagaorders.inventory.domain.ReservationRules.CommitDecision;
import dev.sagaorders.inventory.domain.ReservationRules.ReleaseDecision;
import dev.sagaorders.inventory.domain.ReservationRules.ReserveDecision;
import dev.sagaorders.inventory.domain.StockLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Applies the reservation rules in one local transaction each. Lock order is always the
 * reservation row first, then stock rows sorted by SKU, so concurrent orders never deadlock.
 * The M2 command handlers call these methods and turn the decisions into replies.
 */
@Service
public class ReservationService {

    private static final Logger log = LoggerFactory.getLogger(ReservationService.class);

    private final ReservationRepository reservations;
    private final StockRepository stock;

    public ReservationService(ReservationRepository reservations, StockRepository stock) {
        this.reservations = reservations;
        this.stock = stock;
    }

    @Transactional
    public ReserveDecision reserve(UUID orderId, List<ReservationLine> lines) {
        Optional<Reservation> existing = reservations.lockByOrderId(orderId);
        Map<String, StockLevel> locked = existing.isPresent() ? Map.of() : stock.lock(ReservationRules.skusToLock(lines));
        ReserveDecision decision = ReservationRules.reserve(Ids.newId(), orderId, lines, existing, locked);
        if (decision instanceof ReservationRules.Reserved r) {
            stock.update(r.updatedStock());
            reservations.insert(r.reservation());
        }
        return decision;
    }

    @Transactional
    public ReleaseDecision release(UUID orderId) {
        Optional<Reservation> existing = reservations.lockByOrderId(orderId);
        var locked = stock.lock(existing.map(ReservationService::skus).orElse(List.of()));
        ReleaseDecision decision = ReservationRules.release(Ids.newId(), orderId, existing, locked);
        switch (decision) {
            case ReservationRules.Released r -> {
                stock.update(r.updatedStock());
                reservations.updateStatus(r.reservation().id(), r.reservation().status());
            }
            case ReservationRules.TombstoneWritten t -> reservations.insert(t.tombstone());
            case ReservationRules.ReleaseAfterCommit r ->
                    log.error("ReleaseStock for order {} after its stock was committed; ignored", orderId);
            case ReservationRules.AlreadyReleased r -> { }
        }
        return decision;
    }

    @Transactional
    public CommitDecision commit(UUID orderId) {
        Optional<Reservation> existing = reservations.lockByOrderId(orderId);
        var locked = stock.lock(existing.map(ReservationService::skus).orElse(List.of()));
        CommitDecision decision = ReservationRules.commit(existing, locked);
        switch (decision) {
            case ReservationRules.Committed c -> {
                stock.update(c.updatedStock());
                reservations.updateStatus(c.reservation().id(), c.reservation().status());
            }
            case ReservationRules.NothingToCommit n ->
                    log.error("CommitStock for order {} with no HELD reservation; ignored", orderId);
            case ReservationRules.AlreadyCommitted c -> { }
        }
        return decision;
    }

    private static List<String> skus(Reservation r) {
        return r.lines().stream().map(ReservationLine::sku).sorted().toList();
    }
}
