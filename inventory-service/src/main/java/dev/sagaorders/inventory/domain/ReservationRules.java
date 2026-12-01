package dev.sagaorders.inventory.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The reservation decisions from spec section 7, as pure functions. The caller loads the
 * order's reservation (if any) and the affected stock rows under lock, applies the decision,
 * and saves the returned rows in the same transaction.
 *
 * Each rule is also safe to apply twice: a repeated command finds the earlier result and
 * reports it again without touching stock. Message-level deduplication (M2) is the first line
 * of defence; this is the second.
 */
public final class ReservationRules {

    private ReservationRules() {
    }

    public enum FailureReason { OUT_OF_STOCK, UNKNOWN_SKU }

    // ---- Reserve -------------------------------------------------------------------------

    public sealed interface ReserveDecision {
    }

    /** New reservation: save it and the updated stock. */
    public record Reserved(Reservation reservation, List<StockLevel> updatedStock) implements ReserveDecision {
    }

    /** The order already holds (or has committed) stock: answer StockReserved again, change nothing. */
    public record AlreadyReserved(Reservation reservation) implements ReserveDecision {
    }

    /** Not enough stock or an unknown SKU: nothing is held for any line. */
    public record Failed(FailureReason reason, String sku) implements ReserveDecision {
    }

    /** A RELEASED reservation or tombstone exists: the saga already gave up on this order. */
    public record BlockedByRelease(Reservation existing) implements ReserveDecision {
    }

    /** SKUs whose stock rows the caller must lock before {@link #reserve}, in lock order. */
    public static List<String> skusToLock(List<ReservationLine> lines) {
        return List.copyOf(merge(lines).keySet());
    }

    public static ReserveDecision reserve(UUID newReservationId, UUID orderId, List<ReservationLine> requested,
                                          Optional<Reservation> existing, Map<String, StockLevel> lockedStock) {
        if (existing.isPresent()) {
            Reservation r = existing.get();
            return r.status() == ReservationStatus.RELEASED ? new BlockedByRelease(r) : new AlreadyReserved(r);
        }
        Map<String, Integer> wanted = merge(requested);
        if (wanted.isEmpty()) {
            throw new IllegalArgumentException("a reservation needs at least one line");
        }
        List<StockLevel> updated = new ArrayList<>();
        for (Map.Entry<String, Integer> line : wanted.entrySet()) {
            StockLevel stock = lockedStock.get(line.getKey());
            if (stock == null) {
                return new Failed(FailureReason.UNKNOWN_SKU, line.getKey());
            }
            if (stock.available() < line.getValue()) {
                return new Failed(FailureReason.OUT_OF_STOCK, line.getKey());
            }
            updated.add(stock.reserve(line.getValue()));
        }
        List<ReservationLine> lines = wanted.entrySet().stream()
                .map(e -> new ReservationLine(e.getKey(), e.getValue())).toList();
        return new Reserved(new Reservation(newReservationId, orderId, ReservationStatus.HELD, lines), updated);
    }

    // ---- Release (compensation) ----------------------------------------------------------

    public sealed interface ReleaseDecision {
    }

    /** HELD stock returned to available. */
    public record Released(Reservation reservation, List<StockLevel> updatedStock) implements ReleaseDecision {
    }

    /** Nothing was ever held: record a tombstone so a late ReserveStock is refused. */
    public record TombstoneWritten(Reservation tombstone) implements ReleaseDecision {
    }

    /** Already released (or tombstoned): answer StockReleased again. */
    public record AlreadyReleased(Reservation reservation) implements ReleaseDecision {
    }

    /**
     * Stock was already committed. The orchestrator never releases after the pivot, so this
     * signals a bug; nothing is changed and the caller should alert.
     */
    public record ReleaseAfterCommit(Reservation reservation) implements ReleaseDecision {
    }

    public static ReleaseDecision release(UUID tombstoneId, UUID orderId, Optional<Reservation> existing,
                                          Map<String, StockLevel> lockedStock) {
        if (existing.isEmpty()) {
            return new TombstoneWritten(new Reservation(tombstoneId, orderId, ReservationStatus.RELEASED, List.of()));
        }
        Reservation r = existing.get();
        return switch (r.status()) {
            case RELEASED -> new AlreadyReleased(r);
            case COMMITTED -> new ReleaseAfterCommit(r);
            case HELD -> new Released(r.withStatus(ReservationStatus.RELEASED),
                    apply(r.lines(), lockedStock, StockLevel::release));
        };
    }

    // ---- Commit (after the pivot) --------------------------------------------------------

    public sealed interface CommitDecision {
    }

    /** HELD stock leaves the warehouse. */
    public record Committed(Reservation reservation, List<StockLevel> updatedStock) implements CommitDecision {
    }

    public record AlreadyCommitted(Reservation reservation) implements CommitDecision {
    }

    /**
     * Commit for an order with no HELD reservation. The orchestrator only commits after a
     * successful reserve and charge, so this signals a bug; nothing is changed.
     */
    public record NothingToCommit(Optional<Reservation> existing) implements CommitDecision {
    }

    public static CommitDecision commit(Optional<Reservation> existing, Map<String, StockLevel> lockedStock) {
        if (existing.isEmpty()) {
            return new NothingToCommit(existing);
        }
        Reservation r = existing.get();
        return switch (r.status()) {
            case COMMITTED -> new AlreadyCommitted(r);
            case RELEASED -> new NothingToCommit(existing);
            case HELD -> new Committed(r.withStatus(ReservationStatus.COMMITTED),
                    apply(r.lines(), lockedStock, StockLevel::commit));
        };
    }

    // ---- helpers -------------------------------------------------------------------------

    private interface StockChange {
        StockLevel apply(StockLevel level, int quantity);
    }

    private static List<StockLevel> apply(List<ReservationLine> lines, Map<String, StockLevel> lockedStock,
                                          StockChange change) {
        List<StockLevel> updated = new ArrayList<>();
        for (ReservationLine line : lines) {
            StockLevel stock = lockedStock.get(line.sku());
            if (stock == null) {
                throw new IllegalStateException("stock row " + line.sku() + " was not locked");
            }
            updated.add(change.apply(stock, line.quantity()));
        }
        return updated;
    }

    /** Sums duplicate SKUs; sorted so locks are always taken in the same order (no deadlocks). */
    private static Map<String, Integer> merge(List<ReservationLine> lines) {
        Map<String, Integer> merged = new TreeMap<>();
        for (ReservationLine l : lines) {
            merged.merge(l.sku(), l.quantity(), Math::addExact);
        }
        return new LinkedHashMap<>(merged);
    }
}
