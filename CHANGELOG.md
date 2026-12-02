# Changelog

All notable changes are recorded here. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added — M6 Write-up and polish
- One-command demo: `scripts/demo.sh` brings the stack up, runs three sagas that end three ways
  and finishes with the invariant check.
- README: architecture diagram, what is proven, results, links to the failure matrix and ADRs.
- Write-up: [Sagas and CICS units of work](docs/writeup-sagas-and-cics.md).
- Final security review against spec section 10: [docs/security-review.md](docs/security-review.md).

### Added — M5 Observability and load
- Metrics (spec section 11): `saga_started_total`, `saga_completed_total`,
  `saga_compensated_total{reason}`, `saga_duration_seconds` (histogram), recorded after commit;
  `outbox_unpublished_rows`, `outbox_publish_lag_seconds`; plus `saga_in_flight`,
  `saga_oldest_in_flight_seconds`, `kafka_listener_assigned_partitions` and
  `messaging_handling_delay_seconds` (outbox write to handled, which Kafka's lag metric misses).
- Grafana dashboard "Saga overview", provisioned from `deploy/grafana/dashboards/`.
- Prometheus alert rules for the documented alerts: outbox lag over 30 s, any DLQ message, a
  saga in flight over 10 minutes.
- JSON logs in the stack with `orderId`, `sagaId`, `messageId`, `traceId` and `spanId`.
- k6 load test (`load-tests/run.sh`) and its results in the README.
- Consumer watchdog: restarts a listener left without partitions for 60 s.
- ADR-0013.

### Fixed
- Saga progress stalled under sustained overload (ADR-0012's known issue): the single Kafka node
  fenced itself under CPU starvation and a consumer group was stranded for minutes. The dev
  broker's session is now 30 s and the watchdog recovers a stranded consumer (ADR-0013).

### Changed
- The outbox relay sends each batch at once and awaits acknowledgements in order, instead of one
  message per round trip.
- ADR-0012 accepted by the owner.

### Added — M4 Failure testing and invariants
- `invariant-checker`: CLI (`scripts/check-invariants.sh`) that checks the five invariants of
  spec section 12 as the read-only database users, over TLS with full verification; exit 0/1/2.
  `chaos-tests` runs it after every scenario once all sagas have ended.
- Failure-matrix rows 6–9 end to end: crash before publish, crash before offset commit, Kafka
  down for 60 s, database connections reset. All 12 rows are now automated.
- Toxiproxy (`postgres-proxy`) between the services and Postgres in the test profile; TLS
  passes through and is still verified.
- Chaos run (`mvn -Pchaos -pl chaos-tests verify`): 10,000 orders while services are killed,
  database connections reset and Kafka stopped; requires zero invariant violations and nothing
  dead-lettered. CI runs 1,000 orders on every push and the full run on demand (`chaos.yml`).
- Test hook `saga.messaging.test.crash-before-ack` (row 7); inbox log lines carry the message id.
- ADR-0012.

### Changed
- Transient database errors in consumers are retried with backoff (capped at 30 s) until they
  succeed instead of going to the DLQ after 3 attempts, which could strand a saga after the
  pivot (ADR-0012, approved by the owner; changes spec section 9).
- `gen-dev-certs.sh` reissues a certificate whose names changed; the Postgres certificate adds
  `postgres-proxy`. Existing stacks: rerun `deploy/up.sh`, then `docker compose restart postgres`.
- ADR-0011 accepted by the owner.

### Known issues
- *(Fixed in M5.)* Under sustained overload (orders placed at about twice the drain rate) saga progress slows
  and can stall until the services restart; no invariant is violated. Tracked for M5's load
  work (ADR-0012, "Known issue").

### Added — M3 Orchestrator and compensations
- Full saga state machine (spec section 8) with an exhaustive state × input test; the charge is
  the pivot.
- Compensations: release stock, refund or void payment; cancel reasons recorded on the order.
- Timeout sweeper (every second, database clock, `FOR UPDATE SKIP LOCKED`): two re-sends then
  compensate before the pivot; after it, backoff capped at 5 minutes, never giving up, alert
  from the 10th re-send. Re-sends republish the original message. `saga_timeouts_total` metric.
- `GET /admin/v1/sagas/{orderId}`: saga state and full step log (role `admin`).
- End-to-end tests for failure-matrix rows 1–4 and 10–12, with a test profile for short
  timeouts (`deploy/docker-compose.test.yml`).
- ADR-0011.

### Changed
- ADR-0006 (M1 choices) and ADR-0010 (M2 choices) accepted by the owner.

### Added — M2 Messaging backbone
- `common/messaging`: envelope, JSON Schemas for all 14 message types (validated on produce
  and consume), transactional outbox writer and relay (200 ms, `FOR UPDATE SKIP LOCKED`,
  publish order kept, nightly cleanup), inbox deduplication, error handler with 3 attempts and
  `<topic>.dlq`, `dlq_messages_total` and `inbox_duplicates_total` metrics.
- Happy path wired end to end: `ReserveStock` → `StockReserved` → `ChargePayment` →
  `PaymentCharged` → `CommitStock` → `StockCommitted` → `OrderConfirmed`.
- Pure saga state machine (happy path; stale replies logged as `IGNORED_STALE_REPLY`).
- Trace context through Kafka: the outbox stores the `traceparent` (ADR-0008); OpenTelemetry
  agent in every service; collector drops polling and health-check spans.
- Services in Compose: one hardened image recipe (non-root, read-only root filesystem, pinned
  base images), HTTPS on API and management ports, service certificates from
  `gen-dev-certs.sh`, Kafka over SASL_SSL with a PEM CA bundle (no trust-store passwords).
- Health and Prometheus on an internal HTTPS management port (ADR-0009); Prometheus scrapes it.
- `chaos-tests` (`-Pe2e`): happy-path end-to-end test with a single Jaeger trace across all
  three services, and failure-matrix row 5 (duplicate delivery). CI `e2e` job also gates the
  service images with Trivy.
- lz4-java 1.11.4 and snappy-java 1.1.10.9 override kafka-clients' vulnerable versions.
- ADR-0008, ADR-0009, ADR-0010; ADR-0004 accepted.

### Fixed
- Kafka listeners now join their service's consumer group (`idIsGroup = false`); the broker's
  ACLs had rejected the listener-id groups.

### Added — M1 Domains and APIs
- Flyway baselines for orders_db, inventory_db and payments_db (spec section 5); the runtime
  user cannot update or delete `saga_step_log`.
- order-service: `POST`/`GET /api/v1/orders` (JWT, scope `orders:write`, idempotency keys,
  validation, 16 KB body limit, 10 orders/minute per customer) and `PUT /admin/v1/catalog/{sku}`.
  Placing an order stores a `PENDING` order and its saga row.
- inventory-service: `PUT`/`GET /admin/v1/stock/{sku}`; reservation rules (all-or-nothing
  reserve, release, commit, tombstones) with row locks in SKU order.
- payment-service: fake provider (`tok_ok`, `tok_decline`, `tok_slow`); charge, refund and
  void rules; `GET /admin/v1/payments/{orderId}`.
- `common/web-security` (shared JWT validation, problem+json errors) and test support (TLS
  Postgres with the real init script, HTTPS, signed test JWTs).
- ADR-0005 (`RefundPayment` carries `amountMinor` and `currency`), ADR-0006 (M1 choices),
  ADR-0007 (test-only `test-support` module excluded from the OWASP scan).

### Fixed
- CI: gitleaks needs `pull-requests: read` to scan pull-request commits.

### Added — M0 Foundations
- Maven multi-module skeleton (Java 21, Spring Boot 4.2.0) with ArchUnit layer rules per service.
- Local stack in Docker Compose: Postgres 18 (TLS only, one database and three users per
  service), Kafka 4.4 KRaft (SASL_SSL/SCRAM, mTLS controller, ACLs, saga topics and DLQs),
  Keycloak 26.8 (HTTPS only, realm `saga` with test users), OTel Collector, Jaeger,
  Prometheus and Grafana.
- `deploy/up.sh`: one-command start (secrets, dev certificates, health wait, plaintext check).
- `scripts/check-no-plaintext.sh`, `scripts/pin-image-digests.sh`.
- CI: build and tests, gitleaks, OWASP dependency-check, Trivy.
- ADR-0000 to ADR-0004; Apache-2.0 licence.
