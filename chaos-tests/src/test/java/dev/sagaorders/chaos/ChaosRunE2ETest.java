package dev.sagaorders.chaos;

import dev.sagaorders.invariants.Report;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The M4 acceptance run (spec section 13): place N orders (10,000 by default) while faults are
 * injected in a loop, wait until every saga has ended, then require zero invariant violations.
 *
 * <p>Run it on its own against the stack: {@code mvn -Pchaos -pl chaos-tests verify}
 * ({@code -Dchaos.orders=1000} for a shorter run, {@code -Dchaos.rate=20} orders per second, the default).
 *
 * <p>Orders mix plentiful and scarce SKUs (out-of-stock cancellations), {@code tok_ok} and
 * {@code tok_decline}. The fault loop repeats, until every order is placed: SIGKILL of each
 * service in turn, a 5 s reset of every database connection, and a 30 s Kafka outage. Placing
 * survives order-service being down because every request keeps its Idempotency-Key across
 * retries, so a request that was committed but never answered returns the same order.
 * A summary is written to chaos-tests/target/chaos-run.md.
 */
@EnabledIfSystemProperty(named = "chaos.orders", matches = "[1-9][0-9]*")
class ChaosRunE2ETest {

    private static final int ORDERS = Integer.getInteger("chaos.orders", 0);
    private static final int RATE = Integer.getInteger("chaos.rate", 20);
    private static final long SEED = Long.getLong("chaos.seed", System.nanoTime());
    private static final Duration PAUSE_BETWEEN_FAULTS = Duration.ofSeconds(15);

    private final List<String> faultLog = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void chaosProfile() {
        Stack.ensure(Stack.Profile.TEST_CHAOS);
    }

    @AfterAll
    static void testProfile() {
        Stack.ensure(Stack.Profile.TEST);
    }

    @Test
    void ordersPlacedUnderFaultsKeepEveryInvariant() throws Exception {
        String run = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        Random random = new Random(SEED);
        String admin = Stack.adminToken();
        List<String> plentiful = new ArrayList<>();
        List<String> scarce = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String sku = "CH-" + run + "-P" + i;
            Stack.putCatalog(admin, sku, 100 + random.nextInt(4_900));
            Stack.putStock(admin, sku, 1_000_000);
            plentiful.add(sku);
        }
        for (int i = 0; i < 2; i++) {
            String sku = "CH-" + run + "-S" + i;
            Stack.putCatalog(admin, sku, 100 + random.nextInt(4_900));
            Stack.putStock(admin, sku, Math.max(5, ORDERS / 100)); // runs out early in the run
            scarce.add(sku);
        }
        Tokens tokens = new Tokens();

        // ---- place orders at a steady rate while the fault loop runs --------------------------
        Set<UUID> placed = ConcurrentHashMap.newKeySet();
        AtomicInteger retries = new AtomicInteger();
        AtomicBoolean placing = new AtomicBoolean(true);
        List<Throwable> failures = Collections.synchronizedList(new ArrayList<>());
        Thread faults = Thread.ofPlatform().name("fault-loop").start(() -> {
            try {
                faultLoop(placing);
            } catch (Throwable t) {
                failures.add(t);
            }
        });

        Instant start = Instant.now();
        Semaphore inFlight = new Semaphore(32);
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            long intervalNanos = TimeUnit.SECONDS.toNanos(1) / RATE;
            long next = System.nanoTime();
            for (int i = 0; i < ORDERS; i++) {
                String body = orderBody(random, plentiful, scarce);
                int customer = i % 2;
                long wait = next - System.nanoTime();
                if (wait > 0) {
                    TimeUnit.NANOSECONDS.sleep(wait);
                }
                next += intervalNanos;
                inFlight.acquire();
                pool.submit(() -> {
                    try {
                        placed.add(placeWithRetries(tokens, customer, body, retries));
                    } catch (Throwable t) {
                        failures.add(t);
                    } finally {
                        inFlight.release();
                    }
                });
                if (i > 0 && i % 1000 == 0) {
                    System.out.printf("[chaos] %d orders submitted after %s%n", i, since(start));
                }
            }
        }
        Duration placingTook = Duration.between(start, Instant.now());
        placing.set(false);
        faults.join();
        assertThat(failures).as("placement or fault injection errors").isEmpty();
        assertThat(placed).as("distinct orders accepted").hasSize(ORDERS);

        // ---- every saga ends --------------------------------------------------------------------
        UUID[] ids = placed.toArray(UUID[]::new);
        Instant drainStart = Instant.now();
        Stack.await(Duration.ofMinutes(30), () -> {
            long pending = Stack.queryLong("order", "SELECT count(*) FROM orders WHERE id = ANY(?) AND status = 'PENDING'",
                    (Object) ids);
            System.out.printf("[chaos] %d orders still PENDING after %s%n", pending, since(start));
            return pending == 0 ? true : null;
        }, "every chaos order to reach a terminal state");
        Duration drain = Duration.between(drainStart, Instant.now());

        Report report = InvariantsHold.checkWhenQuiet(InvariantsHold.QUIESCENCE);
        List<KafkaProbe.Message> deadLetters = KafkaProbe.deadLetters(placed);
        writeSummary(run, placingTook, drain, retries.get(), outcomes(ids), report, deadLetters.size());
        System.out.print(report.render(50));

        assertThat(report.ok()).as(report.render(50)).isTrue();
        assertThat(deadLetters).as("dead-lettered messages for chaos orders").isEmpty();
    }

    // ---- faults ---------------------------------------------------------------------------------

    private void faultLoop(AtomicBoolean placing) throws Exception {
        List<Fault> cycle = List.of(
                new Fault("kill -9 inventory-service", () -> Stack.killAndRestart("inventory-service")),
                new Fault("reset every database connection for 5 s", () -> {
                    Stack.resetDatabaseConnections("chaos-reset");
                    try {
                        Thread.sleep(5_000);
                    } finally {
                        Stack.removeToxic("chaos-reset");
                    }
                }),
                new Fault("kill -9 payment-service", () -> Stack.killAndRestart("payment-service")),
                new Fault("stop Kafka for 30 s", () -> {
                    Stack.composeActive("stop", "kafka");
                    try {
                        Thread.sleep(30_000);
                    } finally {
                        Stack.composeActive("up", "-d", "--wait", "--wait-timeout", "300", "kafka");
                    }
                }),
                new Fault("kill -9 order-service", () -> Stack.killAndRestart("order-service")));
        Thread.sleep(PAUSE_BETWEEN_FAULTS.toMillis());
        for (int i = 0; placing.get(); i++) {
            Fault f = cycle.get(i % cycle.size());
            Instant at = Instant.now();
            f.action().run();
            faultLog.add(at + "  " + f.name() + " (back after " + since(at) + ")");
            System.out.println("[chaos] fault: " + f.name());
            Thread.sleep(PAUSE_BETWEEN_FAULTS.toMillis());
        }
    }

    private record Fault(String name, ThrowingRunnable action) {
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    // ---- placing orders ---------------------------------------------------------------------------

    private static String orderBody(Random random, List<String> plentiful, List<String> scarce) {
        StringBuilder items = new StringBuilder();
        int lines = 1 + random.nextInt(3);
        List<String> pool = new ArrayList<>(plentiful);
        Collections.shuffle(pool, random);
        for (int l = 0; l < lines; l++) {
            // About one order in twenty asks for a scarce SKU as well.
            String sku = l == 0 && random.nextInt(20) == 0 ? scarce.get(random.nextInt(scarce.size())) : pool.get(l);
            items.append(l == 0 ? "" : ",").append("{\"sku\":\"").append(sku).append("\",\"quantity\":")
                    .append(1 + random.nextInt(3)).append('}');
        }
        String token = random.nextInt(10) == 0 ? "tok_decline" : "tok_ok";
        return "{\"currency\":\"INR\",\"paymentToken\":\"" + token + "\",\"items\":[" + items + "]}";
    }

    /** Retries the same request (same Idempotency-Key, same body) until it is accepted. */
    private static UUID placeWithRetries(Tokens tokens, int customer, String body, AtomicInteger retries) throws Exception {
        Map<String, String> headers = Map.of("Idempotency-Key", UUID.randomUUID().toString());
        Instant deadline = Instant.now().plus(Duration.ofMinutes(10));
        while (true) {
            Stack.Response r;
            try {
                r = Stack.call("POST", "https://localhost:8080/api/v1/orders", tokens.get(customer), body, headers);
            } catch (IllegalStateException e) {
                r = null; // order-service is down or restarting
            }
            if (r != null && r.status() == 202) {
                return UUID.fromString(r.body().get("orderId").asString());
            }
            if (r != null && r.status() / 100 == 4 && r.status() != 429 && r.status() != 401) {
                throw new AssertionError("POST /orders rejected: " + r.status() + " " + r.raw());
            }
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("POST /orders not accepted within 10 minutes; last status "
                        + (r == null ? "no response" : r.status()));
            }
            if (r != null && r.status() == 401) {
                tokens.refresh(customer);
            }
            retries.incrementAndGet();
            Thread.sleep(1_000);
        }
    }

    /** Access tokens live 5 minutes; refresh each customer's at 4. */
    private static final class Tokens {
        private final String[][] users = {{"customer1", "KC_CUSTOMER1_PASSWORD"}, {"customer2", "KC_CUSTOMER2_PASSWORD"}};
        private final String[] token = new String[2];
        private final Instant[] fetched = new Instant[2];

        synchronized String get(int customer) {
            if (token[customer] == null || fetched[customer].isBefore(Instant.now().minus(Duration.ofMinutes(4)))) {
                refresh(customer);
            }
            return token[customer];
        }

        synchronized void refresh(int customer) {
            token[customer] = Stack.token(users[customer][0], users[customer][1], "orders:write");
            fetched[customer] = Instant.now();
        }
    }

    // ---- summary ------------------------------------------------------------------------------------

    private static Map<String, Long> outcomes(UUID[] ids) throws Exception {
        Map<String, Long> counts = new TreeMap<>();
        try (Connection c = Stack.reader("order"); PreparedStatement ps = c.prepareStatement("""
                SELECT status || COALESCE(' ' || cancel_reason, ''), count(*) FROM orders
                WHERE id = ANY(?) GROUP BY 1""")) {
            ps.setArray(1, c.createArrayOf("uuid", ids));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    counts.put(rs.getString(1), rs.getLong(2));
                }
            }
        }
        return counts;
    }

    private void writeSummary(String run, Duration placing, Duration drain, int retries, Map<String, Long> outcomes,
                              Report report, int deadLetters) throws Exception {
        StringBuilder md = new StringBuilder("# Chaos run " + run + "\n\n");
        md.append("- Orders: ").append(ORDERS).append(" at ").append(RATE).append("/s target, seed ").append(SEED).append('\n');
        md.append("- Placing took ").append(fmt(placing)).append(String.format(" (%.1f orders/s)",
                ORDERS / Math.max(1.0, placing.toMillis() / 1000.0))).append("; ").append(retries)
                .append(" POST retries (same Idempotency-Key)\n");
        md.append("- Last saga ended ").append(fmt(drain)).append(" after the last order was placed\n");
        md.append("- Dead-lettered messages: ").append(deadLetters).append("\n\n## Outcomes\n\n| Status | Orders |\n|---|---|\n");
        outcomes.forEach((k, v) -> md.append("| ").append(k).append(" | ").append(v).append(" |\n"));
        md.append("\n## Faults injected\n\n");
        faultLog.forEach(f -> md.append("- ").append(f).append('\n'));
        md.append("\n## Invariants (whole database)\n\n```\n").append(report.render(50)).append("```\n");
        Path out = Stack.ROOT.resolve("chaos-tests/target/chaos-run.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, md);
        System.out.println("[chaos] summary written to " + out);
    }

    private static String since(Instant t) {
        return fmt(Duration.between(t, Instant.now()));
    }

    private static String fmt(Duration d) {
        return d.toMinutesPart() + d.toHoursPart() * 60 + "m " + d.toSecondsPart() + "s";
    }
}
