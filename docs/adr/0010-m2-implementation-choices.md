# ADR-0010: M2 implementation choices

- Status: accepted (owner, 2026-12-01)
- Date: 2026-12-01

## Context
M2 (messaging backbone) needed several decisions the spec leaves open or that bend its test
levels (section 12).

## Decision
1. **End-to-end tests run against the stack from `deploy/up.sh`**, not a Testcontainers
   `ComposeContainer`. The stack needs generated secrets and certificates before Compose
   starts, which `up.sh` already does. CI runs `up.sh`, then `mvn -Pe2e -pl chaos-tests verify`,
   then tears down. Locally: `deploy/up.sh` once, then the same Maven command.
2. **Service-level handler tests have no Kafka container.** Every handler is tested with the
   same message delivered twice by calling `InboundProcessor` directly against TLS Postgres.
   The Kafka transport itself (SASL_SSL, SCRAM, ACLs, consumer groups) is exercised end to end
   on the real broker. The spec's service tests mention Kafka with TLS and SCRAM; reproducing
   the broker's TLS/SCRAM/ACL setup in Testcontainers would duplicate `deploy/kafka`.
3. **Trust the dev CA as a PEM SSL bundle (`internal`)** for Keycloak's JWK endpoint and Kafka.
   A Java trust store would need its password on the JVM command line, which the JVM prints at
   startup ("Picked up JAVA_TOOL_OPTIONS"), breaking the no-passwords-in-logs rule.
4. **The orchestrator's state machine covers the happy path only.** Replies that do not fit
   the current state are ignored and logged as `IGNORED_STALE_REPLY`. Compensations and
   timeouts are M3, as the milestones specify.
5. **Participants send no reply when a tombstone refuses a late command** (a `ReserveStock`
   after release, a `ChargePayment` after void). The saga has already moved on and would
   ignore any answer.
6. **One image recipe for all services** (`deploy/service.Dockerfile`), non-root, read-only
   root filesystem, with the OpenTelemetry agent. It works with the classic Docker builder (no
   BuildKit requirement), as used by Colima.
7. **The `inbox.duplicates` counter** counts redeliveries skipped by the inbox, alongside the
   spec's `dlq_messages_total`.

## Consequences
- `mvn verify` stays fast and needs only Docker for Postgres; end-to-end tests need the stack.
- A Kafka misconfiguration (for example consumer group names vs ACLs) is caught by the
  end-to-end job, not by service tests. M2 found one this way: `@KafkaListener(id = …)`
  silently uses its id as the consumer group unless `idIsGroup = false`.
