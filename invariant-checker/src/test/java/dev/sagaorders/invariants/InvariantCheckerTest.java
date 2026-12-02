package dev.sagaorders.invariants;

import dev.sagaorders.testsupport.ServicePostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs the checker as the real read-only users against databases built by the services' own
 * Flyway migrations, so a schema change that breaks a query fails here, not in a chaos run.
 */
class InvariantCheckerTest {

    private static final Map<String, String> MIGRATIONS = Map.of(
            "order", "order-service", "inventory", "inventory-service", "payment", "payment-service");

    private final InvariantChecker checker = new InvariantChecker(InvariantCheckerTest::reader, Duration.ofMinutes(10));

    @BeforeAll
    static void migrate() {
        MIGRATIONS.forEach((svc, module) -> Flyway.configure()
                .dataSource(ServicePostgres.jdbcUrl(svc), svc + "_migrator", ServicePostgres.password(svc, "migrator"))
                .locations("filesystem:" + repoRoot().resolve(module + "/src/main/resources/db/migration"))
                .placeholders(Map.of("appRole", svc + "_app"))
                .load().migrate());
    }

    @BeforeEach
    void empty() throws SQLException {
        exec("order", "TRUNCATE saga_step_log, saga_instances, order_items, idempotency_keys, orders CASCADE");
        exec("inventory", "TRUNCATE reservation_lines, reservations, stock CASCADE");
        exec("payment", "TRUNCATE payments");
    }

    @Test
    void aConsistentSystemPassesEveryInvariant() throws SQLException {
        UUID confirmed = order("CONFIRMED", 5_000, "CONFIRMED");
        payment(confirmed, "CHARGED", 5_000);
        reservation(confirmed, "COMMITTED", "BOOK-1", 2);
        UUID declined = order("CANCELLED", 1_000, "CANCELLED");
        payment(declined, "DECLINED", 1_000);
        reservation(declined, "RELEASED", "BOOK-1", 1);
        UUID timedOut = order("CANCELLED", 2_000, "CANCELLED");
        payment(timedOut, "VOIDED", 2_000);          // tombstone: the charge never happened
        UUID lateCharge = order("CANCELLED", 3_000, "CANCELLED");
        payment(lateCharge, "REFUNDED", 3_000);
        stock("BOOK-1", 10, 0);

        Report report = checker.check();

        assertThat(report.ok()).as(report.render(20)).isTrue();
        assertThat(report.checks()).extracting(Report.Check::outcome).containsOnly(Report.Outcome.PASS);
        assertThat(report.ordersByStatus()).containsEntry("CONFIRMED", 1L).containsEntry("CANCELLED", 3L);
    }

    @Test
    void runningSagasAreNotJudgedAndSkipTheTotals() throws SQLException {
        UUID pending = order("PENDING", 4_000, "CHARGING_PAYMENT");
        reservation(pending, "HELD", "PEN-1", 3);
        stock("PEN-1", 5, 3);

        Report report = checker.check();

        assertThat(report.ok()).as(report.render(20)).isTrue();
        assertThat(report.checks().get(4).outcome()).isEqualTo(Report.Outcome.SKIP);
    }

    @Test
    void reportsEachKindOfViolation() throws SQLException {
        stock("DRIFT-1", 10, 4);                                     // 1: nothing HELD
        UUID unpaid = order("CONFIRMED", 5_000, "CONFIRMED");        // 2: payment missing
        reservation(unpaid, "COMMITTED", "DRIFT-1", 1);
        UUID wrongAmount = order("CONFIRMED", 5_000, "CONFIRMED");   // 2: charged the wrong amount
        payment(wrongAmount, "CHARGED", 4_000);
        reservation(wrongAmount, "COMMITTED", "DRIFT-1", 1);
        UUID charged = order("CANCELLED", 1_000, "CANCELLED");       // 3: money kept
        payment(charged, "CHARGED", 1_000);
        UUID held = order("CANCELLED", 1_000, "CANCELLED");          // 3: stock kept (and 1 drifts back)
        reservation(held, "HELD", "DRIFT-1", 4);
        UUID orphan = order("PENDING", 1_000, null);                  // 4: no saga
        UUID mismatch = order("PENDING", 1_000, "CONFIRMED");         // 4: order and saga disagree
        UUID stuck = order("PENDING", 1_000, "COMMITTING_STOCK");     // 4: stuck for an hour
        exec("order", "UPDATE saga_instances SET created_at = now() - interval '1 hour' WHERE order_id = '" + stuck + "'");

        Report report = checker.check();
        String text = report.render(20);

        assertThat(report.ok()).isFalse();
        assertThat(report.checks()).extracting(Report.Check::outcome).containsExactly(
                Report.Outcome.PASS, Report.Outcome.FAIL, Report.Outcome.FAIL, Report.Outcome.FAIL, Report.Outcome.SKIP);
        assertThat(report.checks().get(1).problems()).hasSize(2);
        assertThat(report.checks().get(2).problems()).hasSize(2);
        assertThat(text).contains(unpaid + " is CONFIRMED but its payment is missing",
                wrongAmount + " totals 5000 INR but was charged 4000 INR",
                charged + " is CANCELLED but its payment is CHARGED",
                held + " is CANCELLED but its reservation is still HELD",
                orphan + " (PENDING) has no saga",
                mismatch + " is PENDING but its saga is CONFIRMED",
                "saga of order " + stuck + " has been COMMITTING_STOCK for 01:00:");
    }

    @Test
    void detectsStockDriftAndMismatchedTotals() throws SQLException {
        stock("DRIFT-2", 10, 1);
        UUID a = order("CONFIRMED", 5_000, "CONFIRMED");
        payment(a, "CHARGED", 5_000);
        reservation(a, "COMMITTED", "DRIFT-2", 1);
        UUID stray = order("CANCELLED", 700, "CANCELLED");
        payment(stray, "REFUNDED", 700);
        // A CHARGED payment for an order that does not exist: totals no longer match.
        payment(UUID.randomUUID(), "CHARGED", 700);

        Report report = checker.check();

        assertThat(report.checks().get(0).problems()).containsExactly("SKU DRIFT-2: reserved 1 but HELD reservations hold 0");
        assertThat(report.checks().get(4).problems()).containsExactly("INR: CHARGED payments total 5700 but CONFIRMED orders total 5000");
    }

    @Test
    void cliRefusesUnverifiedTlsBadArgumentsAndMissingPasswords() throws SQLException {
        Map<String, String> env = Map.of(
                "INVARIANTS_DB_HOST", ServicePostgres.container().getHost() + ":" + ServicePostgres.container().getMappedPort(5432),
                "ORDER_DB_READER_PASSWORD", ServicePostgres.password("order", "reader"),
                "INVENTORY_DB_READER_PASSWORD", ServicePostgres.password("inventory", "reader"),
                "PAYMENT_DB_READER_PASSWORD", ServicePostgres.password("payment", "reader"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();

        // The CLI verifies the server against the dev CA (verify-full) and never falls back to an
        // unverified connection: without that CA it cannot connect. Exit 2, no password echoed.
        int status = Main.run(new String[0], env::get, new PrintStream(out), new PrintStream(err));
        assertThat(status).isEqualTo(2);
        assertThat(err.toString()).doesNotContain(env.get("ORDER_DB_READER_PASSWORD"));

        assertThat(Main.run(new String[]{"--bogus"}, env::get, new PrintStream(out), new PrintStream(err))).isEqualTo(2);
        assertThat(Main.run(new String[0], Map.<String, String>of()::get, new PrintStream(out), new PrintStream(err))).isEqualTo(2);
        assertThat(err.toString()).contains("ORDER_DB_READER_PASSWORD is not set");
    }

    @Test
    void readersCannotWrite() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
            try (Connection c = reader(InvariantChecker.Database.PAYMENTS)) {
                c.createStatement().executeUpdate("DELETE FROM payments");
            }
        }).isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
    }

    // ---- fixtures (written as each service's app user) -----------------------------------------

    private static UUID order(String status, long total, String sagaState) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = app("order")) {
            update(c, "INSERT INTO orders (id, customer_id, status, currency, total_minor, payment_token) VALUES (?, 'c1', ?, 'INR', ?, 'tok_ok')",
                    id, status, total);
            if (sagaState != null) {
                update(c, "INSERT INTO saga_instances (id, order_id, state) VALUES (?, ?, ?)", UUID.randomUUID(), id, sagaState);
            }
        }
        return id;
    }

    private static void payment(UUID orderId, String status, long amount) throws SQLException {
        try (Connection c = app("payment")) {
            update(c, "INSERT INTO payments (id, order_id, amount_minor, currency, status) VALUES (?, ?, ?, 'INR', ?)",
                    UUID.randomUUID(), orderId, amount, status);
        }
    }

    private static void stock(String sku, int onHand, int reserved) throws SQLException {
        try (Connection c = app("inventory")) {
            update(c, """
                    INSERT INTO stock (sku, on_hand, reserved) VALUES (?, ?, ?)
                    ON CONFLICT (sku) DO UPDATE SET on_hand = EXCLUDED.on_hand, reserved = EXCLUDED.reserved""",
                    sku, onHand, reserved);
        }
    }

    private static void reservation(UUID orderId, String status, String sku, int quantity) throws SQLException {
        UUID id = UUID.randomUUID();
        try (Connection c = app("inventory")) {
            update(c, "INSERT INTO stock (sku, on_hand, reserved) VALUES (?, 100, 0) ON CONFLICT DO NOTHING", sku);
            update(c, "INSERT INTO reservations (id, order_id, status) VALUES (?, ?, ?)", id, orderId, status);
            update(c, "INSERT INTO reservation_lines (reservation_id, sku, quantity) VALUES (?, ?, ?)", id, sku, quantity);
        }
    }

    private static void update(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setObject(i + 1, params[i]);
            }
            ps.executeUpdate();
        }
    }

    private static void exec(String svc, String sql) throws SQLException {
        try (Connection c = DriverManager.getConnection(ServicePostgres.jdbcUrl(svc), svc + "_migrator",
                ServicePostgres.password(svc, "migrator"))) {
            c.createStatement().execute(sql);
        }
    }

    private static Connection app(String svc) throws SQLException {
        return DriverManager.getConnection(ServicePostgres.jdbcUrl(svc), svc + "_app", ServicePostgres.password(svc, "app"));
    }

    private static Connection reader(InvariantChecker.Database db) throws SQLException {
        String svc = switch (db) {
            case ORDERS -> "order";
            case INVENTORY -> "inventory";
            case PAYMENTS -> "payment";
        };
        return DriverManager.getConnection(ServicePostgres.jdbcUrl(svc), svc + "_reader", ServicePostgres.password(svc, "reader"));
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("order-service/src/main/resources/db/migration"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("repository root not found");
        }
        return dir;
    }
}
