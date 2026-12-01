package dev.sagaorders.inventory.domain;

import dev.sagaorders.inventory.domain.ReservationRules.AlreadyCommitted;
import dev.sagaorders.inventory.domain.ReservationRules.AlreadyReleased;
import dev.sagaorders.inventory.domain.ReservationRules.AlreadyReserved;
import dev.sagaorders.inventory.domain.ReservationRules.BlockedByRelease;
import dev.sagaorders.inventory.domain.ReservationRules.Committed;
import dev.sagaorders.inventory.domain.ReservationRules.Failed;
import dev.sagaorders.inventory.domain.ReservationRules.FailureReason;
import dev.sagaorders.inventory.domain.ReservationRules.NothingToCommit;
import dev.sagaorders.inventory.domain.ReservationRules.ReleaseAfterCommit;
import dev.sagaorders.inventory.domain.ReservationRules.Released;
import dev.sagaorders.inventory.domain.ReservationRules.Reserved;
import dev.sagaorders.inventory.domain.ReservationRules.TombstoneWritten;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReservationRulesTest {

    private static final UUID ORDER = UUID.randomUUID();
    private static final UUID NEW_ID = UUID.randomUUID();

    private static Map<String, StockLevel> stock(StockLevel... levels) {
        return List.of(levels).stream().collect(Collectors.toMap(StockLevel::sku, Function.identity()));
    }

    private static Reservation held(ReservationLine... lines) {
        return new Reservation(UUID.randomUUID(), ORDER, ReservationStatus.HELD, List.of(lines));
    }

    @Nested
    class Reserve {

        @Test
        void holdsEveryLineWhenAllAreAvailable() {
            var decision = ReservationRules.reserve(NEW_ID, ORDER,
                    List.of(new ReservationLine("A", 2), new ReservationLine("B", 1)), Optional.empty(),
                    stock(new StockLevel("A", 5, 1), new StockLevel("B", 1, 0)));

            var reserved = (Reserved) decision;
            assertThat(reserved.reservation().status()).isEqualTo(ReservationStatus.HELD);
            assertThat(reserved.reservation().lines()).containsExactly(new ReservationLine("A", 2), new ReservationLine("B", 1));
            assertThat(reserved.updatedStock()).containsExactly(new StockLevel("A", 5, 3), new StockLevel("B", 1, 1));
        }

        @Test
        void isAllOrNothingWhenOneLineIsShort() {
            var decision = ReservationRules.reserve(NEW_ID, ORDER,
                    List.of(new ReservationLine("A", 2), new ReservationLine("B", 2)), Optional.empty(),
                    stock(new StockLevel("A", 5, 0), new StockLevel("B", 3, 2)));

            assertThat(decision).isEqualTo(new Failed(FailureReason.OUT_OF_STOCK, "B"));
        }

        @Test
        void unknownSkuFails() {
            var decision = ReservationRules.reserve(NEW_ID, ORDER, List.of(new ReservationLine("ZZZ", 1)),
                    Optional.empty(), stock());

            assertThat(decision).isEqualTo(new Failed(FailureReason.UNKNOWN_SKU, "ZZZ"));
        }

        @Test
        void reservedUnitsAreNotAvailableToOthers() {
            var decision = ReservationRules.reserve(NEW_ID, ORDER, List.of(new ReservationLine("A", 1)),
                    Optional.empty(), stock(new StockLevel("A", 1, 1)));

            assertThat(decision).isEqualTo(new Failed(FailureReason.OUT_OF_STOCK, "A"));
        }

        @Test
        void duplicateSkusAreSummed() {
            var decision = ReservationRules.reserve(NEW_ID, ORDER,
                    List.of(new ReservationLine("A", 2), new ReservationLine("A", 3)), Optional.empty(),
                    stock(new StockLevel("A", 5, 0)));

            assertThat(((Reserved) decision).updatedStock()).containsExactly(new StockLevel("A", 5, 5));
        }

        @Test
        void repeatedReserveForAHeldOrderChangesNothing() {
            Reservation existing = held(new ReservationLine("A", 1));
            var decision = ReservationRules.reserve(NEW_ID, ORDER, List.of(new ReservationLine("A", 1)),
                    Optional.of(existing), stock(new StockLevel("A", 5, 1)));

            assertThat(decision).isEqualTo(new AlreadyReserved(existing));
        }

        @Test
        void lateReserveAfterReleaseIsBlockedByTheTombstone() {
            Reservation tombstone = new Reservation(UUID.randomUUID(), ORDER, ReservationStatus.RELEASED, List.of());
            var decision = ReservationRules.reserve(NEW_ID, ORDER, List.of(new ReservationLine("A", 1)),
                    Optional.of(tombstone), stock(new StockLevel("A", 5, 0)));

            assertThat(decision).isEqualTo(new BlockedByRelease(tombstone));
        }

        @Test
        void locksAreRequestedInSkuOrder() {
            assertThat(ReservationRules.skusToLock(List.of(new ReservationLine("C", 1), new ReservationLine("A", 1),
                    new ReservationLine("B", 1), new ReservationLine("A", 2)))).containsExactly("A", "B", "C");
        }
    }

    @Nested
    class Release {

        @Test
        void returnsHeldStock() {
            Reservation existing = held(new ReservationLine("A", 2));
            var decision = (Released) ReservationRules.release(NEW_ID, ORDER, Optional.of(existing),
                    stock(new StockLevel("A", 5, 3)));

            assertThat(decision.reservation().status()).isEqualTo(ReservationStatus.RELEASED);
            assertThat(decision.updatedStock()).containsExactly(new StockLevel("A", 5, 1));
        }

        @Test
        void writesATombstoneWhenNothingWasHeld() {
            var decision = (TombstoneWritten) ReservationRules.release(NEW_ID, ORDER, Optional.empty(), stock());

            assertThat(decision.tombstone().isTombstone()).isTrue();
            assertThat(decision.tombstone().orderId()).isEqualTo(ORDER);
        }

        @Test
        void repeatedReleaseChangesNothing() {
            Reservation released = new Reservation(UUID.randomUUID(), ORDER, ReservationStatus.RELEASED,
                    List.of(new ReservationLine("A", 1)));

            assertThat(ReservationRules.release(NEW_ID, ORDER, Optional.of(released), stock()))
                    .isEqualTo(new AlreadyReleased(released));
        }

        @Test
        void releaseAfterCommitIsRefused() {
            Reservation committed = new Reservation(UUID.randomUUID(), ORDER, ReservationStatus.COMMITTED,
                    List.of(new ReservationLine("A", 1)));

            assertThat(ReservationRules.release(NEW_ID, ORDER, Optional.of(committed), stock()))
                    .isEqualTo(new ReleaseAfterCommit(committed));
        }
    }

    @Nested
    class Commit {

        @Test
        void dropsOnHandAndReservedTogether() {
            Reservation existing = held(new ReservationLine("A", 2));
            var decision = (Committed) ReservationRules.commit(Optional.of(existing), stock(new StockLevel("A", 5, 3)));

            assertThat(decision.reservation().status()).isEqualTo(ReservationStatus.COMMITTED);
            assertThat(decision.updatedStock()).containsExactly(new StockLevel("A", 3, 1));
        }

        @Test
        void repeatedCommitChangesNothing() {
            Reservation committed = new Reservation(UUID.randomUUID(), ORDER, ReservationStatus.COMMITTED,
                    List.of(new ReservationLine("A", 1)));

            assertThat(ReservationRules.commit(Optional.of(committed), stock())).isEqualTo(new AlreadyCommitted(committed));
        }

        @Test
        void commitWithoutAHeldReservationIsRefused() {
            assertThat(ReservationRules.commit(Optional.empty(), stock())).isInstanceOf(NothingToCommit.class);
            Reservation tombstone = new Reservation(UUID.randomUUID(), ORDER, ReservationStatus.RELEASED, List.of());
            assertThat(ReservationRules.commit(Optional.of(tombstone), stock())).isInstanceOf(NothingToCommit.class);
        }
    }

    @Nested
    class Levels {

        @Test
        void onHandCannotDropBelowReserved() {
            assertThatThrownBy(() -> new StockLevel("A", 5, 3).withOnHand(2))
                    .isInstanceOf(StockBelowReservedException.class);
            assertThat(new StockLevel("A", 5, 3).withOnHand(3).available()).isZero();
        }

        @Test
        void invalidLevelsCannotExist() {
            assertThatThrownBy(() -> new StockLevel("A", 1, 2)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new StockLevel("A", -1, 0)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
