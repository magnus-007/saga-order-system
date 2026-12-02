package dev.sagaorders.chaos;

import dev.sagaorders.invariants.InvariantChecker;
import dev.sagaorders.invariants.Report;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.time.Duration;

/**
 * Spec section 12: the invariant checker runs, as the read-only database users, after every
 * chaos test. It first waits for every saga in the system to reach a terminal state, because
 * invariant 5 (money in equals money for confirmed orders) only holds once nothing is in flight.
 * The whole database is checked, not just the test's orders, so damage done by any earlier
 * scenario is caught too.
 */
public final class InvariantsHold implements AfterAllCallback {

    /** Longest a saga may stay in flight after a test before the check gives up waiting. */
    static final Duration QUIESCENCE = Duration.ofMinutes(5);

    @Override
    public void afterAll(ExtensionContext context) throws Exception {
        Report report = checkWhenQuiet(QUIESCENCE);
        if (!report.ok()) {
            throw new AssertionError("Invariant violations after " + context.getDisplayName() + ":\n" + report.render(50));
        }
    }

    static Report checkWhenQuiet(Duration wait) throws Exception {
        Stack.await(wait, () -> Stack.queryLong("order",
                        "SELECT count(*) FROM saga_instances WHERE state NOT IN ('CONFIRMED', 'CANCELLED')") == 0 ? true : null,
                "every saga to reach a terminal state");
        return check();
    }

    static Report check() throws Exception {
        return new InvariantChecker(db -> Stack.reader(switch (db) {
            case ORDERS -> "order";
            case INVENTORY -> "inventory";
            case PAYMENTS -> "payment";
        }), Duration.ofMinutes(10)).check();
    }
}
