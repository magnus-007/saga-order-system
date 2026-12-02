package dev.sagaorders.invariants;

import java.io.PrintStream;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Properties;
import java.util.function.Function;

/**
 * Command line: {@code scripts/check-invariants.sh [--stuck-after=PT10M] [--max-listed=20]}.
 *
 * <p>Connects as the three read-only users ({@code <svc>_reader}, SELECT only). Passwords come
 * from the environment under the same names as deploy/.env and are never accepted as arguments,
 * which other users of the machine could read from the process list. Exit status: 0 when every
 * invariant holds, 1 on any violation, 2 when the check could not run.
 */
public final class Main {

    static final String USAGE = """
            Usage: check-invariants [--stuck-after=<ISO-8601 duration>] [--max-listed=<n>]
              --stuck-after  a saga non-terminal for longer than this violates invariant 4 (default PT10M)
              --max-listed   problems listed per invariant (default 20)
            Environment:
              ORDER_DB_READER_PASSWORD, INVENTORY_DB_READER_PASSWORD, PAYMENT_DB_READER_PASSWORD (required)
              INVARIANTS_DB_HOST (default localhost:5432), INVARIANTS_CA_CERT (default deploy/certs/ca.crt)
            Exit status: 0 all invariants hold, 1 violations found, 2 could not check""";

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.getenv()::get, System.out, System.err));
    }

    static int run(String[] args, Function<String, String> env, PrintStream out, PrintStream err) {
        Duration stuckAfter = Duration.ofMinutes(10);
        int maxListed = 20;
        try {
            for (String arg : args) {
                if (arg.startsWith("--stuck-after=")) {
                    stuckAfter = Duration.parse(arg.substring("--stuck-after=".length()));
                } else if (arg.startsWith("--max-listed=")) {
                    maxListed = Integer.parseInt(arg.substring("--max-listed=".length()));
                } else if (arg.equals("--help") || arg.equals("-h")) {
                    out.println(USAGE);
                    return 0;
                } else {
                    err.println("Unknown argument: " + arg + "\n" + USAGE);
                    return 2;
                }
            }
        } catch (DateTimeParseException | NumberFormatException e) {
            err.println("Bad argument: " + e.getMessage() + "\n" + USAGE);
            return 2;
        }

        String host = env.apply("INVARIANTS_DB_HOST") == null ? "localhost:5432" : env.apply("INVARIANTS_DB_HOST");
        String ca = env.apply("INVARIANTS_CA_CERT") == null ? "deploy/certs/ca.crt" : env.apply("INVARIANTS_CA_CERT");
        try {
            InvariantChecker.Databases dbs = readOnlyUsers(host, ca, env);
            Report report = new InvariantChecker(dbs, stuckAfter).check();
            out.print(report.render(maxListed));
            return report.ok() ? 0 : 1;
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            return 2;
        } catch (SQLException e) {
            // SQL errors never echo the password; the message names the user and database.
            err.println("Could not check invariants: " + e.getMessage());
            return 2;
        }
    }

    /** TLS with full verification against the dev CA, as every other client of the stack. */
    public static InvariantChecker.Databases readOnlyUsers(String hostPort, String caCert,
                                                          Function<String, String> env) {
        Map<InvariantChecker.Database, String[]> targets = Map.of(
                InvariantChecker.Database.ORDERS, new String[]{"orders_db", "order"},
                InvariantChecker.Database.INVENTORY, new String[]{"inventory_db", "inventory"},
                InvariantChecker.Database.PAYMENTS, new String[]{"payments_db", "payment"});
        for (String svc : new String[]{"order", "inventory", "payment"}) {
            String var = svc.toUpperCase() + "_DB_READER_PASSWORD";
            if (env.apply(var) == null || env.apply(var).isBlank()) {
                throw new IllegalArgumentException(var + " is not set (source deploy/.env, or use scripts/check-invariants.sh)");
            }
        }
        return db -> {
            String[] t = targets.get(db);
            Properties p = new Properties();
            p.setProperty("user", t[1] + "_reader");
            p.setProperty("password", env.apply(t[1].toUpperCase() + "_DB_READER_PASSWORD"));
            p.setProperty("sslmode", "verify-full");
            p.setProperty("sslrootcert", caCert);
            p.setProperty("ApplicationName", "invariant-checker");
            return DriverManager.getConnection("jdbc:postgresql://" + hostPort + "/" + t[0], p);
        };
    }
}
