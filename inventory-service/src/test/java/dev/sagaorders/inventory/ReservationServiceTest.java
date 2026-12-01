package dev.sagaorders.inventory;

import dev.sagaorders.inventory.api.ApiTestBase;
import dev.sagaorders.inventory.application.ReservationService;
import dev.sagaorders.inventory.application.StockAdminService;
import dev.sagaorders.inventory.domain.ReservationLine;
import dev.sagaorders.inventory.domain.ReservationRules;
import dev.sagaorders.inventory.domain.StockLevel;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/** Reservation logic against real Postgres: locking, all-or-nothing, tombstones. */
class ReservationServiceTest extends ApiTestBase {

    @Autowired
    ReservationService reservations;
    @Autowired
    StockAdminService admin;
    @Autowired
    JdbcClient jdbc;

    private String sku(int onHand) {
        String sku = "S-" + UUID.randomUUID().toString().substring(0, 8);
        admin.setOnHand(sku, onHand);
        return sku;
    }

    private StockLevel level(String sku) {
        return admin.find(sku).orElseThrow();
    }

    @Test
    void reserveReleaseAndCommitMoveStockCorrectly() {
        String a = sku(5);
        UUID o1 = UUID.randomUUID();
        UUID o2 = UUID.randomUUID();

        assertThat(reservations.reserve(o1, List.of(new ReservationLine(a, 2)))).isInstanceOf(ReservationRules.Reserved.class);
        assertThat(reservations.reserve(o2, List.of(new ReservationLine(a, 3)))).isInstanceOf(ReservationRules.Reserved.class);
        assertThat(level(a)).isEqualTo(new StockLevel(a, 5, 5));

        assertThat(reservations.release(o1)).isInstanceOf(ReservationRules.Released.class);
        assertThat(level(a)).isEqualTo(new StockLevel(a, 5, 3));

        assertThat(reservations.commit(o2)).isInstanceOf(ReservationRules.Committed.class);
        assertThat(level(a)).isEqualTo(new StockLevel(a, 2, 0));
    }

    @Test
    void failedReservationHoldsNothing() {
        String a = sku(5);
        String b = sku(1);
        UUID order = UUID.randomUUID();

        var decision = reservations.reserve(order, List.of(new ReservationLine(a, 2), new ReservationLine(b, 2)));

        assertThat(decision).isEqualTo(new ReservationRules.Failed(ReservationRules.FailureReason.OUT_OF_STOCK, b));
        assertThat(level(a).reserved()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM reservations WHERE order_id = ?").param(order).query(Long.class).single())
                .isZero();
    }

    @Test
    void releaseBeforeReserveLeavesATombstoneThatBlocksTheLateReserve() {
        String a = sku(5);
        UUID order = UUID.randomUUID();

        assertThat(reservations.release(order)).isInstanceOf(ReservationRules.TombstoneWritten.class);
        assertThat(reservations.reserve(order, List.of(new ReservationLine(a, 1))))
                .isInstanceOf(ReservationRules.BlockedByRelease.class);
        assertThat(level(a).reserved()).isZero();
    }

    @Test
    void repeatingCommandsChangesNothing() {
        String a = sku(5);
        UUID order = UUID.randomUUID();
        reservations.reserve(order, List.of(new ReservationLine(a, 2)));

        assertThat(reservations.reserve(order, List.of(new ReservationLine(a, 2)))).isInstanceOf(ReservationRules.AlreadyReserved.class);
        assertThat(level(a).reserved()).isEqualTo(2);

        reservations.commit(order);
        assertThat(reservations.commit(order)).isInstanceOf(ReservationRules.AlreadyCommitted.class);
        assertThat(reservations.release(order)).isInstanceOf(ReservationRules.ReleaseAfterCommit.class);
        assertThat(level(a)).isEqualTo(new StockLevel(a, 3, 0));
    }

    @Test
    void racingOrdersForTheLastUnitReserveItExactlyOnce() throws Exception {
        String last = sku(1);
        List<Callable<ReservationRules.ReserveDecision>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            calls.add(() -> reservations.reserve(UUID.randomUUID(), List.of(new ReservationLine(last, 1))));
        }
        List<ReservationRules.ReserveDecision> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(20)) {
            for (var f : pool.invokeAll(calls)) {
                results.add(f.get());
            }
        }
        assertThat(results).filteredOn(r -> r instanceof ReservationRules.Reserved).hasSize(1);
        assertThat(results).filteredOn(r -> r instanceof ReservationRules.Failed).hasSize(19);
        assertThat(level(last)).isEqualTo(new StockLevel(last, 1, 1));
    }

    @Test
    void crossLockingOrdersDoNotDeadlock() throws Exception {
        String a = sku(100);
        String b = sku(100);
        List<Callable<ReservationRules.ReserveDecision>> calls = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            List<ReservationLine> lines = i % 2 == 0
                    ? List.of(new ReservationLine(a, 1), new ReservationLine(b, 1))
                    : List.of(new ReservationLine(b, 1), new ReservationLine(a, 1));
            calls.add(() -> reservations.reserve(UUID.randomUUID(), lines));
        }
        try (var pool = Executors.newFixedThreadPool(20)) {
            for (var f : pool.invokeAll(calls)) {
                assertThat(f.get()).isInstanceOf(ReservationRules.Reserved.class);
            }
        }
        assertThat(level(a).reserved()).isEqualTo(20);
        assertThat(level(b).reserved()).isEqualTo(20);
    }
}
