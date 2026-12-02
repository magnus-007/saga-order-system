package dev.sagaorders.invariants;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Checks the five cross-service invariants of spec section 12 with read-only database users.
 *
 * <p>Each database is read in one REPEATABLE READ, read-only transaction, so every query in it
 * sees the same snapshot. orders_db is read first: an order only becomes CONFIRMED or CANCELLED
 * after the replies proving its inventory and payment effects were committed, and those effects
 * never change afterwards, so any terminal order seen in the first snapshot has its effects
 * visible in the later two. Orders still PENDING are not judged by invariants 2 and 3.
 */
public final class InvariantChecker {

    /** Opens a connection as a database's read-only user. */
    @FunctionalInterface
    public interface Databases {
        Connection open(Database db) throws SQLException;
    }

    public enum Database { ORDERS, INVENTORY, PAYMENTS }

    private record Order(UUID id, String status, String currency, long totalMinor, String sagaState) {
    }

    private record Payment(String status, long amountMinor, String currency) {
    }

    private final Databases databases;
    private final Duration stuckAfter;

    /**
     * @param stuckAfter invariant 4's "maximum timeout plus a margin": a saga that has not
     *                   reached a terminal state this long after it started is a violation
     */
    public InvariantChecker(Databases databases, Duration stuckAfter) {
        this.databases = Objects.requireNonNull(databases);
        this.stuckAfter = Objects.requireNonNull(stuckAfter);
    }

    public Report check() throws SQLException {
        Map<UUID, Order> orders = new HashMap<>();
        List<String> missingSagas = new ArrayList<>();
        List<String> mismatchedStatus = new ArrayList<>();
        List<String> stuck = new ArrayList<>();
        int running;
        try (Connection c = snapshot(Database.ORDERS)) {
            readOrders(c, orders);
            orders.values().stream().filter(o -> o.sagaState() == null)
                    .forEach(o -> missingSagas.add("order " + o.id() + " (" + o.status() + ") has no saga"));
            for (Order o : orders.values()) {
                String expected = expectedOrderStatus(o.sagaState());
                if (o.sagaState() != null && !expected.equals(o.status())) {
                    mismatchedStatus.add("order " + o.id() + " is " + o.status() + " but its saga is " + o.sagaState());
                }
            }
            running = (int) orders.values().stream().filter(o -> "PENDING".equals(o.status())).count();
            readStuckSagas(c, stuck);
            c.commit();
        }

        List<String> stockDrift = new ArrayList<>();
        Map<UUID, String> reservations = new HashMap<>();
        int skus;
        try (Connection c = snapshot(Database.INVENTORY)) {
            skus = readStockDrift(c, stockDrift);
            readReservations(c, reservations);
            c.commit();
        }

        Map<UUID, Payment> payments = new HashMap<>();
        try (Connection c = snapshot(Database.PAYMENTS)) {
            readPayments(c, payments);
            c.commit();
        }

        List<Report.Check> checks = new ArrayList<>();
        checks.add(new Report.Check(1, "stock.reserved equals the HELD reservation quantities, per SKU",
                stockDrift, skus + " SKUs"));
        checks.add(checkConfirmed(orders, payments, reservations));
        checks.add(checkCancelled(orders, payments, reservations));
        List<String> sagaProblems = new ArrayList<>(missingSagas);
        sagaProblems.addAll(mismatchedStatus);
        sagaProblems.addAll(stuck);
        checks.add(new Report.Check(4, "every order has exactly one saga, none non-terminal for over " + stuckAfter,
                sagaProblems, running + " sagas still running"));
        checks.add(running > 0
                ? Report.Check.skipped(5, "CHARGED payment total equals CONFIRMED order total, per currency",
                        running + " sagas still running; this holds only once all are terminal")
                : checkTotals(orders, payments));

        Map<String, Long> byStatus = new TreeMap<>();
        orders.values().forEach(o -> byStatus.merge(o.status(), 1L, Long::sum));
        return new Report(checks, byStatus);
    }

    // ---- invariants 2, 3, 5 ------------------------------------------------------------------

    private static Report.Check checkConfirmed(Map<UUID, Order> orders, Map<UUID, Payment> payments,
                                               Map<UUID, String> reservations) {
        List<String> problems = new ArrayList<>();
        int n = 0;
        for (Order o : orders.values()) {
            if (!"CONFIRMED".equals(o.status())) {
                continue;
            }
            n++;
            Payment p = payments.get(o.id());
            if (p == null || !"CHARGED".equals(p.status())) {
                problems.add("order " + o.id() + " is CONFIRMED but its payment is " + (p == null ? "missing" : p.status()));
            } else if (p.amountMinor() != o.totalMinor() || !p.currency().equals(o.currency())) {
                problems.add("order " + o.id() + " totals " + o.totalMinor() + " " + o.currency()
                        + " but was charged " + p.amountMinor() + " " + p.currency());
            }
            String r = reservations.get(o.id());
            if (!"COMMITTED".equals(r)) {
                problems.add("order " + o.id() + " is CONFIRMED but its reservation is " + (r == null ? "missing" : r));
            }
        }
        return new Report.Check(2, "every CONFIRMED order has a CHARGED payment (for its total) and a COMMITTED reservation",
                problems, n + " confirmed orders");
    }

    private static Report.Check checkCancelled(Map<UUID, Order> orders, Map<UUID, Payment> payments,
                                               Map<UUID, String> reservations) {
        List<String> problems = new ArrayList<>();
        int n = 0;
        for (Order o : orders.values()) {
            if (!"CANCELLED".equals(o.status())) {
                continue;
            }
            n++;
            Payment p = payments.get(o.id());
            if (p != null && "CHARGED".equals(p.status())) {
                problems.add("order " + o.id() + " is CANCELLED but its payment is CHARGED");
            }
            if ("HELD".equals(reservations.get(o.id()))) {
                problems.add("order " + o.id() + " is CANCELLED but its reservation is still HELD");
            }
        }
        return new Report.Check(3, "every CANCELLED order has no CHARGED payment and no HELD reservation",
                problems, n + " cancelled orders");
    }

    private static Report.Check checkTotals(Map<UUID, Order> orders, Map<UUID, Payment> payments) {
        Map<String, Long> confirmed = new TreeMap<>();
        Map<String, Long> charged = new TreeMap<>();
        orders.values().stream().filter(o -> "CONFIRMED".equals(o.status()))
                .forEach(o -> confirmed.merge(o.currency(), o.totalMinor(), Long::sum));
        payments.values().stream().filter(p -> "CHARGED".equals(p.status()))
                .forEach(p -> charged.merge(p.currency(), p.amountMinor(), Long::sum));
        List<String> problems = new ArrayList<>();
        java.util.Set<String> currencies = new java.util.TreeSet<>(confirmed.keySet());
        currencies.addAll(charged.keySet());
        for (String cur : currencies) {
            long want = confirmed.getOrDefault(cur, 0L);
            long got = charged.getOrDefault(cur, 0L);
            if (want != got) {
                problems.add(cur + ": CHARGED payments total " + got + " but CONFIRMED orders total " + want);
            }
        }
        return new Report.Check(5, "CHARGED payment total equals CONFIRMED order total, per currency",
                problems, confirmed.isEmpty() ? "no confirmed orders" : "confirmed totals " + confirmed);
    }

    private static String expectedOrderStatus(String sagaState) {
        if (sagaState == null) {
            return "";
        }
        return switch (sagaState) {
            case "CONFIRMED" -> "CONFIRMED";
            case "CANCELLED" -> "CANCELLED";
            default -> "PENDING";
        };
    }

    // ---- queries -------------------------------------------------------------------------------

    private Connection snapshot(Database db) throws SQLException {
        Connection c = databases.open(db);
        c.setAutoCommit(false);
        c.setReadOnly(true);
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        return c;
    }

    private static void readOrders(Connection c, Map<UUID, Order> into) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT o.id, o.status, o.currency, o.total_minor, s.state
                FROM orders o LEFT JOIN saga_instances s ON s.order_id = o.id""");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                UUID id = rs.getObject(1, UUID.class);
                into.put(id, new Order(id, rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5)));
            }
        }
    }

    /** Invariant 4's time bound, measured with the database clock like the deadlines are. */
    private void readStuckSagas(Connection c, List<String> into) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT order_id, state, date_trunc('second', now() - created_at)::text FROM saga_instances
                WHERE state NOT IN ('CONFIRMED', 'CANCELLED')
                  AND created_at < now() - make_interval(secs => ?)
                ORDER BY created_at""")) {
            ps.setLong(1, stuckAfter.toSeconds());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    into.add("saga of order " + rs.getObject(1, UUID.class) + " has been " + rs.getString(2)
                            + " for " + rs.getString(3));
                }
            }
        }
    }

    /** Returns the number of SKUs checked. */
    private static int readStockDrift(Connection c, List<String> into) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT s.sku, s.reserved, COALESCE(h.held, 0), count(*) OVER ()
                FROM stock s
                LEFT JOIN (SELECT l.sku, sum(l.quantity) AS held
                           FROM reservation_lines l JOIN reservations r ON r.id = l.reservation_id
                           WHERE r.status = 'HELD' GROUP BY l.sku) h ON h.sku = s.sku""");
             ResultSet rs = ps.executeQuery()) {
            int skus = 0;
            while (rs.next()) {
                skus = rs.getInt(4);
                if (rs.getLong(2) != rs.getLong(3)) {
                    into.add("SKU " + rs.getString(1) + ": reserved " + rs.getLong(2) + " but HELD reservations hold "
                            + rs.getLong(3));
                }
            }
            return skus;
        }
    }

    private static void readReservations(Connection c, Map<UUID, String> into) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT order_id, status FROM reservations");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                into.put(rs.getObject(1, UUID.class), rs.getString(2));
            }
        }
    }

    private static void readPayments(Connection c, Map<UUID, Payment> into) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT order_id, status, amount_minor, currency FROM payments");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                into.put(rs.getObject(1, UUID.class), new Payment(rs.getString(2), rs.getLong(3), rs.getString(4)));
            }
        }
    }
}
