package dev.sagaorders.chaos;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Access to the running Compose stack (deploy/up.sh) the way an outside client sees it: HTTPS
 * with the dev CA, Keycloak tokens, read-only database users and docker compose.
 */
final class Stack {

    static final Path ROOT = findRoot();
    static final Path DEPLOY = ROOT.resolve("deploy");
    static final Path CA = DEPLOY.resolve("certs/ca.crt");
    static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Map<String, String> ENV = readEnv();
    private static final HttpClient HTTP = httpClient();

    private Stack() {
    }

    // ---- HTTP ---------------------------------------------------------------------------

    record Response(int status, JsonNode body, String raw) {
    }

    static Response call(String method, String url, String bearer, String json, Map<String, String> headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        headers.forEach(b::header);
        if (json != null) {
            b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(json));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        try {
            HttpResponse<String> res = HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
            JsonNode body = res.body().isBlank() ? null : JSON.readTree(res.body());
            return new Response(res.statusCode(), body, res.body());
        } catch (Exception e) {
            throw new IllegalStateException(method + " " + url + " failed. Is the stack up (deploy/up.sh)?", e);
        }
    }

    static String token(String user, String passwordVar, String scope) {
        String form = "grant_type=password&client_id=demo-cli&username=" + user + "&password="
                + URLEncoder.encode(ENV.get(passwordVar), StandardCharsets.UTF_8)
                + (scope == null ? "" : "&scope=" + URLEncoder.encode(scope, StandardCharsets.UTF_8));
        try {
            HttpResponse<String> res = HTTP.send(HttpRequest.newBuilder(
                            URI.create("https://localhost:8443/realms/saga/protocol/openid-connect/token"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() != 200) {
                throw new IllegalStateException("Keycloak token request for " + user + " returned " + res.statusCode());
            }
            return JSON.readTree(res.body()).get("access_token").asString();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Keycloak unreachable. Is the stack up (deploy/up.sh)?", e);
        }
    }

    static String adminToken() {
        return token("admin1", "KC_ADMIN1_PASSWORD", null);
    }

    static String customerToken() {
        return token("customer1", "KC_CUSTOMER1_PASSWORD", "orders:write");
    }

    // ---- Domain helpers -----------------------------------------------------------------

    static void putCatalog(String admin, String sku, long price) {
        Response r = call("PUT", "https://localhost:8080/admin/v1/catalog/" + sku, admin,
                "{\"unitPriceMinor\":" + price + ",\"currency\":\"INR\",\"active\":true}", Map.of());
        require(r.status() == 200, "catalog PUT " + r.status());
    }

    static void putStock(String admin, String sku, int onHand) {
        Response r = call("PUT", "https://localhost:8082/admin/v1/stock/" + sku, admin, "{\"onHand\":" + onHand + "}", Map.of());
        require(r.status() == 200, "stock PUT " + r.status());
    }

    static JsonNode stock(String admin, String sku) {
        return call("GET", "https://localhost:8082/admin/v1/stock/" + sku, admin, null, Map.of()).body();
    }

    static JsonNode payment(String admin, UUID orderId) {
        return call("GET", "https://localhost:8083/admin/v1/payments/" + orderId, admin, null, Map.of()).body();
    }

    static UUID placeOrder(String customer, String sku, int quantity, String paymentToken) {
        Response r = call("POST", "https://localhost:8080/api/v1/orders", customer,
                "{\"currency\":\"INR\",\"paymentToken\":\"" + paymentToken + "\",\"items\":[{\"sku\":\"" + sku
                        + "\",\"quantity\":" + quantity + "}]}",
                Map.of("Idempotency-Key", UUID.randomUUID().toString()));
        require(r.status() == 202, "POST /orders returned " + r.status() + ": " + r.raw());
        return UUID.fromString(r.body().get("orderId").asString());
    }

    static String awaitTerminalStatus(String customer, UUID orderId, Duration timeout) {
        return await(timeout, () -> {
            String s = call("GET", "https://localhost:8080/api/v1/orders/" + orderId, customer, null, Map.of())
                    .body().get("status").asString();
            return "PENDING".equals(s) ? null : s;
        }, "order " + orderId + " to leave PENDING");
    }

    static JsonNode saga(String admin, UUID orderId) {
        return call("GET", "https://localhost:8080/admin/v1/sagas/" + orderId, admin, null, Map.of()).body();
    }

    static JsonNode order(String customer, UUID orderId) {
        return call("GET", "https://localhost:8080/api/v1/orders/" + orderId, customer, null, Map.of()).body();
    }

    static String awaitSagaState(String admin, UUID orderId, String state, Duration timeout) {
        return await(timeout, () -> state.equals(saga(admin, orderId).get("state").asString()) ? state : null,
                "saga of " + orderId + " to reach " + state);
    }

    /** Notes from the saga's step log, in order. */
    static List<String> stepNotes(String admin, UUID orderId) {
        List<String> notes = new java.util.ArrayList<>();
        saga(admin, orderId).get("steps").forEach(s -> notes.add(s.path("note").asString()));
        return notes;
    }

    // ---- Databases (read-only users, TLS verified against the dev CA) ---------------------

    static Connection reader(String service) throws java.sql.SQLException {
        String db = Map.of("order", "orders_db", "inventory", "inventory_db", "payment", "payments_db").get(service);
        Properties p = new Properties();
        p.setProperty("user", service + "_reader");
        p.setProperty("password", ENV.get(service.toUpperCase() + "_DB_READER_PASSWORD"));
        p.setProperty("sslmode", "verify-full");
        p.setProperty("sslrootcert", CA.toString());
        return DriverManager.getConnection("jdbc:postgresql://localhost:5432/" + db, p);
    }

    static Map<String, String> env() {
        return ENV;
    }

    // ---- docker compose and stack profiles ---------------------------------------------------

    static final String[] SERVICES = {"order-service", "inventory-service", "payment-service"};

    /** A profile is a set of Compose overlays on top of docker-compose.yml (see deploy/). */
    enum Profile {
        TEST("test", "docker-compose.test.yml"),
        TEST_DUPLICATE("test+duplicate", "docker-compose.test.yml", "docker-compose.duplicate.yml"),
        TEST_RELAY_PAUSED("test+relay-paused", "docker-compose.test.yml", "docker-compose.relay-paused.yml"),
        TEST_CRASH_BEFORE_ACK("test+crash-before-ack", "docker-compose.test.yml", "docker-compose.crash-before-ack.yml"),
        TEST_CHAOS("test+chaos", "docker-compose.test.yml", "docker-compose.chaos.yml");

        final String marker;
        final List<String> overlays;

        Profile(String marker, String... overlays) {
            this.marker = marker;
            this.overlays = List.of(overlays);
        }
    }

    private static Profile active;

    /** Restarts the three services under {@code profile} unless they already run it. */
    static synchronized void ensure(Profile profile) {
        if (active == profile || (active == null && runningProfile().equals(profile.marker))) {
            active = profile;
            return;
        }
        List<String> args = new java.util.ArrayList<>(List.of("up", "-d", "--wait", "--wait-timeout", "300"));
        args.addAll(List.of(SERVICES));
        composeWith(profile, args.toArray(String[]::new));
        active = profile;
    }

    /** Brings one service (back) up under {@code profile}, recreating it if its config differs. */
    static synchronized void restartUnder(Profile profile, String service) {
        composeWith(profile, "up", "-d", "--wait", "--wait-timeout", "300", service);
        active = profile;
    }

    /** Kills a container (SIGKILL: no shutdown hooks, no flushes) and waits for it to be healthy again. */
    static void killAndRestart(String service) {
        composeActive("kill", service);
        composeActive("up", "-d", "--wait", "--wait-timeout", "300", service);
    }

    /** Log lines of the given services since {@code since} (docker compose logs). */
    static String logsSince(Instant since, String... services) {
        List<String> args = new java.util.ArrayList<>(List.of("logs", "--no-color", "--since", since.toString()));
        args.addAll(List.of(services));
        return composeOutput(active == null ? Profile.TEST : active, args.toArray(String[]::new));
    }

    // ---- Toxiproxy between the services and Postgres (test profile) -------------------------

    /** Every connection through postgres-proxy is reset (TCP RST) until the toxic is removed. */
    static void resetDatabaseConnections(String toxicName) {
        composeActive("exec", "-T", "postgres-proxy", "/toxiproxy-cli", "toxic", "add",
                "--type", "reset_peer", "--attribute", "timeout=0", "--toxicName", toxicName, "postgres");
    }

    static void removeToxic(String toxicName) {
        composeActive("exec", "-T", "postgres-proxy", "/toxiproxy-cli", "toxic", "remove",
                "--toxicName", toxicName, "postgres");
    }

    // ---- read-only SQL ------------------------------------------------------------------------

    /** A single number from a query run as the service's read-only user. UUID[] and String[] bind as SQL arrays. */
    static long queryLong(String service, String sql, Object... params) {
        try (Connection c = reader(service); java.sql.PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                Object p = params[i];
                if (p instanceof UUID[] ids) {
                    p = c.createArrayOf("uuid", ids);
                } else if (p instanceof String[] texts) {
                    p = c.createArrayOf("text", texts);
                }
                ps.setObject(i + 1, p);
            }
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (Exception e) {
            throw new IllegalStateException(sql, e);
        }
    }

    /** Runs docker compose with the active profile's overlays (so containers are not recreated). */
    static void composeActive(String... args) {
        composeWith(active == null ? Profile.TEST : active, args);
    }

    private static void composeWith(Profile profile, String... args) {
        composeOutput(profile, args);
    }

    private static String composeOutput(Profile profile, String... args) {
        List<String> all = new java.util.ArrayList<>(List.of("-f", "docker-compose.yml"));
        profile.overlays.forEach(o -> all.addAll(List.of("-f", o)));
        all.addAll(List.of(args));
        return compose(all.toArray(String[]::new));
    }

    private static String runningProfile() {
        try {
            Process p = new ProcessBuilder("docker", "compose", "--env-file", ".env", "exec", "-T", "order-service",
                    "printenv", "SAGA_STACK_PROFILE").directory(DEPLOY.toFile()).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes()).trim();
            return p.waitFor() == 0 ? out : "";
        } catch (Exception e) {
            return "";
        }
    }

    // ---- docker compose -------------------------------------------------------------------

    static String compose(String... args) {
        List<String> cmd = new java.util.ArrayList<>(List.of("docker", "compose", "--env-file", ".env"));
        cmd.addAll(List.of(args));
        try {
            Process p = new ProcessBuilder(cmd).directory(DEPLOY.toFile()).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes());
            if (p.waitFor() != 0) {
                throw new IllegalStateException(String.join(" ", cmd) + " failed:\n" + out);
            }
            return out;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- utilities --------------------------------------------------------------------------

    static <T> T await(Duration timeout, Supplier<T> probe, String what) {
        Instant deadline = Instant.now().plus(timeout);
        RuntimeException last = null;
        while (Instant.now().isBefore(deadline)) {
            try {
                T value = probe.get();
                if (value != null) {
                    return value;
                }
            } catch (RuntimeException e) {
                last = e;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Timed out after " + timeout + " waiting for " + what, last);
    }

    static void require(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }

    private static HttpClient httpClient() {
        try (InputStream in = Files.newInputStream(CA)) {
            KeyStore trust = KeyStore.getInstance("PKCS12");
            trust.load(null, null);
            trust.setCertificateEntry("dev-ca", CertificateFactory.getInstance("X.509").generateCertificate(in));
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trust);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, tmf.getTrustManagers(), null);
            return HttpClient.newBuilder().sslContext(ctx).connectTimeout(Duration.ofSeconds(5)).build();
        } catch (Exception e) {
            throw new IllegalStateException("Cannot read " + CA + ". Run deploy/up.sh first.", e);
        }
    }

    private static Map<String, String> readEnv() {
        Map<String, String> env = new HashMap<>();
        try {
            for (String line : Files.readAllLines(DEPLOY.resolve(".env"))) {
                int eq = line.indexOf('=');
                if (!line.startsWith("#") && eq > 0) {
                    env.put(line.substring(0, eq), line.substring(eq + 1));
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("deploy/.env missing. Run deploy/up.sh first.", e);
        }
        return env;
    }

    private static Path findRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("deploy/certs"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("deploy/certs not found. Run deploy/up.sh first.");
        }
        return dir;
    }
}
