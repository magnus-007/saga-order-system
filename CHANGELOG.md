# Changelog

All notable changes are recorded here. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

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
