# ADR-0012: M4 implementation choices

- Status: accepted (owner, 2026-12-02)
- Date: 2026-12-02

## Context
M4 adds the invariant checker, the remaining failure-matrix rows (6–9) and a 10,000-order chaos
run. Building row 9 exposed a liveness gap in spec section 9, and the other rows needed ways to
inject faults at exact moments.

## Decision
1. **Transient errors are retried until they succeed, never dead-lettered (changes spec
   section 9).** The spec said transient errors retry 3 times with backoff; the code then sent
   the message to the DLQ after about 1.5 s. If that message is a reply the orchestrator receives
   after the pivot (`StockCommitted`, `StockReleased`, `PaymentRefunded`), the saga is stranded:
   the sweeper re-sends the command with its original `messageId`, the other service's inbox
   skips it as a duplicate, and no reply ever comes again. Now an error is transient when its
   cause chain has a Spring `TransientDataAccessException` (including optimistic-lock
   conflicts), `DataAccessResourceFailureException`, `RecoverableDataAccessException`,
   `CannotCreateTransactionException`, a JDBC `SQLTransientException`/`SQLRecoverableException`,
   or SQLSTATE class 08, 40, 53, 57P or 55P03 (`TransientErrors`). Those retry with backoff from
   0.5 s doubling to a 30 s cap, without limit, holding their partition. Poison messages still go
   to the DLQ at once; any other error still gets 3 attempts and then the DLQ. A failed COMMIT
   (connection reset mid-commit) is retried too; if it had committed, the inbox turns the retry
   into a duplicate.
2. **Fault-injection hooks.** Row 6 needs a crash between commit and publish, a 200 ms window.
   order-service starts with its existing relay switch off (`saga.messaging.relay.enabled`,
   overlay `docker-compose.relay-paused.yml`), is killed, and comes back with it on. Row 7 needs a
   crash between the database commit and the offset commit. A test-only property,
   `saga.messaging.test.crash-before-ack` (message types), makes the consumer call
   `Runtime.halt` right after the first handling of a listed type commits; Docker restarts the
   container. Both overlays are only ever applied by `chaos-tests`, like row 5's
   duplicate-publish hook.
3. **Toxiproxy runs in the Compose test profile, in front of Postgres only.** The spec lists the
   Testcontainers Toxiproxy module, but the end-to-end tests drive the Compose stack, so the
   proxy is a Compose service (`postgres-proxy`, image pinned by digest) in
   `docker-compose.test.yml`, and the services' database URLs point at it in that profile. TLS
   passes through untouched; the Postgres certificate gains the `postgres-proxy` name so
   `verify-full` still holds (`gen-dev-certs.sh` now reissues a certificate whose names changed).
   The control API listens on the proxy container's loopback only and tests use
   `docker compose exec postgres-proxy /toxiproxy-cli`, so nothing new is published. Kafka is
   not proxied: row 8 stops the broker, which is the fault the spec names, and proxying Kafka
   would need its advertised listeners rewritten. No new library is added.
4. **The invariant checker.** A plain Java CLI with only the PostgreSQL driver
   (`scripts/check-invariants.sh`; exit 0 all hold, 1 violations, 2 could not check). It connects
   as the three `<svc>_reader` users with `verify-full` TLS; passwords come from the environment,
   never from arguments. Each database is read in one REPEATABLE READ read-only transaction,
   orders_db first: a terminal order's inventory and payment effects were committed before it
   became terminal and never change afterwards, so they are visible in the later snapshots.
   Invariant 2 also checks the charged amount equals the order total. Invariant 4 also checks
   that each order's status matches its saga's state, and measures "non-terminal too long" from
   the saga's start with the database clock (default 10 minutes, `--stuck-after`). Invariant 5
   is skipped, not failed, while any saga is running. `chaos-tests` runs the same checker
   in-process after every scenario class, once every saga in the system has ended, over the
   whole database.
5. **The chaos run** (`ChaosRunE2ETest`, `mvn -Pchaos -pl chaos-tests verify`) places orders at
   a steady rate (default 20/s, about what the local stack drains) from two customers, mixing plentiful and scarce SKUs and
   `tok_ok`/`tok_decline`, while a loop injects faults: SIGKILL of each service in turn, a 5 s
   reset of every database connection, a 30 s Kafka outage. Each request keeps its
   `Idempotency-Key` across retries. It then waits for every saga to end and requires zero
   violations and nothing dead-lettered. It uses the test profile's 8 s step timeout, so faults
   drive many sagas through compensation, plus an overlay that lifts the per-customer rate
   limit. CI runs 1,000 orders on every push; the full 10,000 run on demand (`chaos.yml`).

## Consequences
- A database outage now stalls the affected partitions instead of filling the DLQ; the DLQ is
  left for messages that are wrong, not for infrastructure that is down. Consumer lag (M5's
  dashboard) is where a long outage shows.
- Existing local stacks need their Postgres certificate reissued: rerun `deploy/up.sh` (it calls
  `gen-dev-certs.sh`), then `docker compose restart postgres`.
- The CI `e2e` job takes about 10 minutes longer.

## Known issue (for M5): progress stalls under sustained overload

*Resolved in M5: diagnosed and fixed in [ADR-0013](0013-m5-implementation-choices.md). The leads below
turned out to be wrong; the cause was the single Kafka node fencing itself.*
A first 10,000-order run placed orders at 40/s, about twice what the local stack drains. About
9,000 sagas queued; with the test profile's 8 s step timeouts the backlog turned into a stream of
timeouts and re-sends, progress fell to about 1.5 orders/s, and after about 20 minutes it stopped
until the services were restarted. **No invariant was violated**: after the restart every saga
finished and the checker passed over all 10,203 orders. The same faults at 20/s finish cleanly: 2,000 and
3,000 orders, and the acceptance run of 10,000 ([results](../results/m4-chaos-run-10k.md)). A
second overloaded run (5,000 at 40/s, stopped early) left about 4,500 sagas in flight; once the
services were recreated they drained in 40 seconds, which again points at something in the
running processes rather than at the data. The cause was not pinned down (the containers' logs were lost
when they were recreated). Leads: the sweeper (100 expired sagas per tick) and the outbox relay
share Spring's single scheduler thread, so each starves the other under a backlog, and the JDBC
driver has no socket timeout, so a read on a dead connection can block that one thread for good.
M5's load test is where throughput limits are measured, so this is tracked there, with the
diagnosis script approach (saga states, outbox backlog, `pg_stat_activity`, thread dumps) as the
starting point.
