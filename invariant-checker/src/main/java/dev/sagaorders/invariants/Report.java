package dev.sagaorders.invariants;

import java.util.List;
import java.util.Map;

/** The outcome of one {@link InvariantChecker#check()}: one entry per invariant. */
public record Report(List<Check> checks, Map<String, Long> ordersByStatus) {

    public enum Outcome { PASS, FAIL, SKIP }

    /**
     * @param problems one line per violation; empty when the invariant holds
     * @param context  what was checked, e.g. "412 SKUs", or why it was skipped
     */
    public record Check(int number, String title, Outcome outcome, List<String> problems, String context) {

        Check(int number, String title, List<String> problems, String context) {
            this(number, title, problems.isEmpty() ? Outcome.PASS : Outcome.FAIL, List.copyOf(problems), context);
        }

        static Check skipped(int number, String title, String why) {
            return new Check(number, title, Outcome.SKIP, List.of(), why);
        }
    }

    public Report {
        checks = List.copyOf(checks);
        ordersByStatus = Map.copyOf(ordersByStatus);
    }

    public int violations() {
        return checks.stream().mapToInt(c -> c.problems().size()).sum();
    }

    public boolean ok() {
        return violations() == 0;
    }

    /** Human-readable report; at most {@code maxListed} problems are listed per invariant. */
    public String render(int maxListed) {
        StringBuilder out = new StringBuilder();
        out.append("Orders by status: ").append(ordersByStatus.isEmpty() ? "none" : new java.util.TreeMap<>(ordersByStatus))
                .append('\n');
        for (Check c : checks) {
            out.append(String.format("[%s] %d. %s (%s)%n", c.outcome(), c.number(), c.title(), c.context()));
            c.problems().stream().limit(maxListed).forEach(p -> out.append("       - ").append(p).append('\n'));
            if (c.problems().size() > maxListed) {
                out.append("       ... and ").append(c.problems().size() - maxListed).append(" more\n");
            }
        }
        out.append(ok() ? "Result: all invariants hold" : "Result: " + violations() + " violation(s)").append('\n');
        return out.toString();
    }
}
