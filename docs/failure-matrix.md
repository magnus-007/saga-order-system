# Failure matrix

Each row becomes one automated test in `chaos-tests` (M3–M4), run with `mvn -Pe2e -pl chaos-tests verify`
against the stack. Timeout rows use the test profile (`deploy/docker-compose.test.yml`, ADR-0011).

| # | Failure | How it is injected | Expected outcome | Test | Status |
|---|---|---|---|---|---|
| 1 | Payment declined | `tok_decline` | Stock released, order CANCELLED, no charge | [Row01PaymentDeclinedE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row01PaymentDeclinedE2ETest.java) | passing (M3) |
| 2 | Out of stock | On-hand set to 0 | Order CANCELLED, payment never called | [Row02OutOfStockE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row02OutOfStockE2ETest.java) | passing (M3) |
| 3 | Payment service down 2 min | Stop the container | Timeout, refund or void, stock released, CANCELLED; late charge rejected | [Row03PaymentServiceDownE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row03PaymentServiceDownE2ETest.java) | passing (M3) |
| 4 | Charge succeeds after timeout | `tok_slow` (40 s, past the step's 24 s); Toxiproxy in M4 | Refund issued; CANCELLED, payment REFUNDED | [Row04LateChargeE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row04LateChargeE2ETest.java) | passing (M3) |
| 5 | Duplicate delivery | Test hook publishes every message twice | No double reservation, charge or state change | [Row05DuplicateDeliveryE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row05DuplicateDeliveryE2ETest.java) | passing (M2) |
| 6 | Crash after commit, before publish | Kill a service in the relay window | Published after restart; saga completes | | M4 |
| 7 | Crash after handling, before offset commit | Kill a consumer | Redelivered and deduplicated | | M4 |
| 8 | Broker down 60 s | Stop Kafka | Outboxes fill, then drain; nothing lost | | M4 |
| 9 | Database connection reset | Toxiproxy reset | Rollback and retry; no partial state | | M4 |
| 10 | Orchestrator crash mid-saga | Kill order-service | Saga resumes; timeouts still fire | [Row10OrchestratorCrashE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row10OrchestratorCrashE2ETest.java) | passing (M3) |
| 11 | Race for the last unit | 50 parallel orders, stock 1 | Exactly one CONFIRMED | [Row11LastUnitRaceE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row11LastUnitRaceE2ETest.java) | passing (M3) |
| 12 | Same idempotency key twice | Repeat POST /orders | One order; repeat returns same orderId | [Row12IdempotencyKeyE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row12IdempotencyKeyE2ETest.java) | passing (M3) |
