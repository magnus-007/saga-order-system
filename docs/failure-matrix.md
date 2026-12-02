# Failure matrix

Each row is one automated test in `chaos-tests`, run with `mvn -Pe2e -pl chaos-tests verify`
against the stack. The tests use the test profile (`deploy/docker-compose.test.yml`: short
timeouts, Postgres behind Toxiproxy; ADR-0011, ADR-0012). After every test class the
[invariant checker](../invariant-checker) waits for all sagas to end and checks the five
invariants over the whole database as read-only users; any violation fails the build.

The [chaos run](../chaos-tests/src/test/java/dev/sagaorders/chaos/ChaosRunE2ETest.java)
(`mvn -Pchaos -pl chaos-tests verify`) combines rows 3, 6–10 at random points in a stream of
10,000 orders and requires zero violations at the end ([M4 results](results/m4-chaos-run-10k.md)).

| # | Failure | How it is injected | Expected outcome | Test | Status |
|---|---|---|---|---|---|
| 1 | Payment declined | `tok_decline` | Stock released, order CANCELLED, no charge | [Row01PaymentDeclinedE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row01PaymentDeclinedE2ETest.java) | passing (M3) |
| 2 | Out of stock | On-hand set to 0 | Order CANCELLED, payment never called | [Row02OutOfStockE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row02OutOfStockE2ETest.java) | passing (M3) |
| 3 | Payment service down 2 min | Stop the container | Timeout, refund or void, stock released, CANCELLED; late charge rejected | [Row03PaymentServiceDownE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row03PaymentServiceDownE2ETest.java) | passing (M3) |
| 4 | Charge succeeds after timeout | `tok_slow` (40 s, past the step's 24 s; ADR-0011) | Refund issued; CANCELLED, payment REFUNDED | [Row04LateChargeE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row04LateChargeE2ETest.java) | passing (M3) |
| 5 | Duplicate delivery | Test hook publishes every message twice | No double reservation, charge or state change | [Row05DuplicateDeliveryE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row05DuplicateDeliveryE2ETest.java) | passing (M2) |
| 6 | Crash after commit, before publish | order-service's relay paused, then SIGKILL and restart with it on | Published after restart; saga completes | [Row06CrashBeforePublishE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row06CrashBeforePublishE2ETest.java) | passing (M4) |
| 7 | Crash after handling, before offset commit | Test hook halts inventory-service after committing CommitStock, before the ack | Redelivered and deduplicated | [Row07CrashBeforeOffsetCommitE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row07CrashBeforeOffsetCommitE2ETest.java) | passing (M4) |
| 8 | Broker down 60 s | Stop Kafka | Outboxes fill, then drain; nothing lost | [Row08BrokerDownE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row08BrokerDownE2ETest.java) | passing (M4) |
| 9 | Database connection reset | Toxiproxy `reset_peer` on every service's Postgres connections for 5 s | Rollback and retry, never dead-lettered; no partial state | [Row09DatabaseConnectionResetE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row09DatabaseConnectionResetE2ETest.java) | passing (M4) |
| 10 | Orchestrator crash mid-saga | Kill order-service | Saga resumes; timeouts still fire | [Row10OrchestratorCrashE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row10OrchestratorCrashE2ETest.java) | passing (M3) |
| 11 | Race for the last unit | 50 parallel orders, stock 1 | Exactly one CONFIRMED | [Row11LastUnitRaceE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row11LastUnitRaceE2ETest.java) | passing (M3) |
| 12 | Same idempotency key twice | Repeat POST /orders | One order; repeat returns same orderId | [Row12IdempotencyKeyE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row12IdempotencyKeyE2ETest.java) | passing (M3) |
