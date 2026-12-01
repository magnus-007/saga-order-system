package dev.sagaorders.testsupport;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;

/**
 * One Postgres container per test JVM, set up exactly like the Compose one: TLS on, and the
 * real {@code deploy/postgres/init} script creating a database plus migrator/app/reader users
 * per service. Tests therefore run under the same least-privilege grants as the stack.
 */
public final class ServicePostgres {

    /** Same image and digest as deploy/docker-compose.yml (ADR-0002). */
    private static final DockerImageName IMAGE = DockerImageName
            .parse("postgres:18.7-trixie@sha256:64c8b0d31e4ab6ea665e8426ea406a94bf52de3c05b3a4a8bf713704eefa9328")
            .asCompatibleSubstituteFor("postgres");

    private static final String[] SERVICES = {"order", "inventory", "payment"};
    private static final Map<String, String> DATABASES =
            Map.of("order", "orders_db", "inventory", "inventory_db", "payment", "payments_db");

    private static final Map<String, String> PASSWORDS = new java.util.HashMap<>();
    private static PostgreSQLContainer container;

    private ServicePostgres() {
    }

    public static synchronized PostgreSQLContainer container() {
        if (container == null) {
            for (String svc : SERVICES) {
                for (String role : new String[]{"MIGRATOR", "APP", "READER"}) {
                    PASSWORDS.put(svc.toUpperCase() + "_DB_" + role + "_PASSWORD", randomSecret());
                }
            }
            PostgreSQLContainer pg = new PostgreSQLContainer(IMAGE)
                    .withUsername("postgres")
                    .withPassword(randomSecret())
                    .withDatabaseName("postgres")
                    .withEnv(PASSWORDS)
                    .withCopyFileToContainer(
                            MountableFile.forHostPath(initScript(), 0755),
                            "/docker-entrypoint-initdb.d/01-databases-and-users.sh")
                    // The Debian image ships a snakeoil certificate readable by postgres.
                    .withCommand("postgres",
                            "-c", "ssl=on",
                            "-c", "ssl_cert_file=/etc/ssl/certs/ssl-cert-snakeoil.pem",
                            "-c", "ssl_key_file=/etc/ssl/private/ssl-cert-snakeoil.key",
                            "-c", "fsync=off");
            pg.start();
            container = pg;
        }
        return container;
    }

    /** JDBC URL for a service database; TLS is required (snakeoil cert, so not verified). */
    public static String jdbcUrl(String service) {
        PostgreSQLContainer pg = container();
        return "jdbc:postgresql://" + pg.getHost() + ":" + pg.getMappedPort(5432) + "/"
                + DATABASES.get(service) + "?sslmode=require";
    }

    public static String password(String service, String role) {
        container();
        return PASSWORDS.get(service.toUpperCase() + "_DB_" + role.toUpperCase() + "_PASSWORD");
    }

    /** Registers datasource (app user) and Flyway (migrator user) properties for a service. */
    public static void register(DynamicPropertyRegistry registry, String service) {
        registry.add("spring.datasource.url", () -> jdbcUrl(service));
        registry.add("spring.datasource.username", () -> service + "_app");
        registry.add("spring.datasource.password", () -> password(service, "app"));
        registry.add("spring.flyway.url", () -> jdbcUrl(service));
        registry.add("spring.flyway.user", () -> service + "_migrator");
        registry.add("spring.flyway.password", () -> password(service, "migrator"));
    }

    private static Path initScript() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve("deploy/postgres/init/01-databases-and-users.sh");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("deploy/postgres/init/01-databases-and-users.sh not found above "
                + Path.of("").toAbsolutePath());
    }

    private static String randomSecret() {
        byte[] bytes = new byte[18];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
