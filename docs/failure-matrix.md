# Failure matrix

Each row becomes one automated test in `chaos-tests` (M3–M4). Status is updated as tests land.

| # | Failure | How it is injected | Expected outcome | Test | Status |
|---|---|---|---|---|---|
| 1 | Payment declined | `tok_decline` | Stock released, order CANCELLED, no charge | | M3 |
| 2 | Out of stock | On-hand set to 0 | Order CANCELLED, payment never called | | M3 |
| 3 | Payment service down 2 min | Stop the container | Timeout, refund or void, stock released, CANCELLED; late charge rejected | | M3 |
| 4 | Charge succeeds after timeout | `tok_slow` + Toxiproxy latency | Refund issued; CANCELLED, payment REFUNDED | | M3 |
| 5 | Duplicate delivery | Test hook publishes every message twice | No double reservation, charge or state change | [Row05DuplicateDeliveryE2ETest](../chaos-tests/src/test/java/dev/sagaorders/chaos/Row05DuplicateDeliveryE2ETest.java) | passing (M2) |
| 6 | Crash after commit, before publish | Kill a service in the relay window | Published after restart; saga completes | | M4 |
| 7 | Crash after handling, before offset commit | Kill a consumer | Redelivered and deduplicated | | M4 |
| 8 | Broker down 60 s | Stop Kafka | Outboxes fill, then drain; nothing lost | | M4 |
| 9 | Database connection reset | Toxiproxy reset | Rollback and retry; no partial state | | M4 |
| 10 | Orchestrator crash mid-saga | Kill order-service | Saga resumes; timeouts still fire | | M3 |
| 11 | Race for the last unit | 50 parallel orders, stock 1 | Exactly one CONFIRMED | | M3 |
| 12 | Same idempotency key twice | Repeat POST /orders | One order; repeat returns same orderId | | M3 |
