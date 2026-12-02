# saga-order-system

Three Java services (order, inventory and payment) that keep data consistent without a shared
transaction. They use an orchestrated saga, a transactional outbox and idempotent consumers.
The point of the project is to **prove correctness under failure**, so the failure tests are
a deliverable.

> Status: **M5 · Observability and load** (saga and outbox metrics, a Grafana dashboard,
> alerts, JSON logs, a k6 load test). See [the milestones](#milestones).

## Quick start

Prerequisites: Java 21, Maven 3.9+, Docker with Compose v2, and OpenSSL 3+. On macOS:

```bash
brew install openjdk@21 maven colima docker docker-compose openssl
```

```bash
colima start --cpu 4 --memory 8
```

The project must live outside `~/Downloads`, `~/Documents` and `~/Desktop`. macOS blocks the
Docker VM from reading those folders.

One command brings the stack up healthy: it generates secrets and dev certificates on first
run, builds the three service images, starts everything and runs the no-PLAINTEXT check.

```bash
deploy/up.sh
```

Build and test (unit and service tests; needs Docker for Postgres):

```bash
mvn verify
```

End-to-end tests and failure-matrix scenarios run against the running stack:

```bash
mvn -q -DskipTests install && mvn -Pe2e -pl chaos-tests verify
```

After each scenario the [invariant checker](invariant-checker) verifies, as read-only database
users, that no stock or money leaked. Run it yourself at any time (exit status 0 means every
invariant holds):

```bash
scripts/check-invariants.sh
```

The chaos run places 10,000 orders while services are killed, database connections reset and
Kafka stopped, then requires zero invariant violations (a summary lands in
`chaos-tests/target/chaos-run.md`; `-Dchaos.orders=1000` for a shorter run). The M4 acceptance
run's results are in [docs/results](docs/results/m4-chaos-run-10k.md):

```bash
mvn -Pchaos -pl chaos-tests verify
```

Load test (k6 in a container; results in `load-tests/results/`) and the dashboard to watch it
on (http://localhost:3000, "Saga overview"; the Grafana password is in `deploy/.env`):

```bash
load-tests/run.sh 30   # peak orders per second
```

| Measured locally (4 CPU) | Result |
|---|---|
| `POST /api/v1/orders` at up to 30/s | p50 13.6 ms, p95 189 ms, p99 578 ms, 0 errors |
| Saga duration up to 18 orders/s | p50 0.8 s, p95 1.5 s |
| Saga throughput ceiling | about 22 orders/s |
| 10,000 orders at 40/s with faults | 0 invariant violations, 0 dead letters |

Details: [docs/results/m5-load-test.md](docs/results/m5-load-test.md).

Tear down (`-v` also deletes the data volumes):

```bash
docker compose -f deploy/docker-compose.yml down -v
```

| Component | Where | Notes |
|---|---|---|
| Orders API | https://localhost:8080 | public API and catalog admin; trust `deploy/certs/ca.crt` |
| Inventory admin | https://localhost:8082 | `PUT/GET /admin/v1/stock/{sku}` (role `admin`) |
| Payment admin | https://localhost:8083 | `GET /admin/v1/payments/{orderId}` (role `admin`) |
| Keycloak | https://localhost:8443 | realm `saga`, client `demo-cli`; trust `deploy/certs/ca.crt` |
| Kafka | localhost:9094 | SASL_SSL with SCRAM-SHA-512 only |
| Postgres | localhost:5432 | TLS only; `orders_db`, `inventory_db`, `payments_db` |
| Jaeger | http://localhost:16686 | traces |
| Grafana | http://localhost:3000 | user `admin`; the password is in `deploy/.env` |
| Prometheus | http://localhost:9090 | |

Test users `customer1`, `customer2` (role `customer`) and `admin1` (role `admin`) have their
passwords in `deploy/.env`. To get a token:

```bash
curl --cacert deploy/certs/ca.crt https://localhost:8443/realms/saga/protocol/openid-connect/token \
  -d grant_type=password -d client_id=demo-cli -d username=customer1 \
  --data-urlencode "password=$(grep ^KC_CUSTOMER1_PASSWORD= deploy/.env | cut -d= -f2-)" \
  -d scope=orders:write
```

## Repository layout

```
pom.xml               parent: versions and plugins (ADR-0002)
common/messaging      envelope, JSON Schemas, outbox writer and relay, inbox, DLQ
common/test-support   TLS Postgres, HTTPS and signed-JWT test fixtures
common/web-security   shared Keycloak JWT validation and problem+json errors
order-service         public API, order domain, saga orchestrator
inventory-service     stock and reservations
payment-service       payments, fake provider
invariant-checker     cross-service invariant CLI (read-only DB users)
chaos-tests           end-to-end tests, failure matrix (-Pe2e), chaos run (-Pchaos)
load-tests            k6 scripts                                           (M5)
deploy/               Compose stack, Kafka/Postgres/Keycloak/OTel config, scripts
docs/adr              architecture decision records
docs/learning         concept notes per milestone
```

Each service uses `api → application → domain ← infrastructure`. `domain` depends on
nothing else, and ArchUnit tests enforce this.

## Architecture decisions

- [ADR-0000](docs/adr/0000-template.md): template
- [ADR-0001](docs/adr/0001-record-architecture-decisions.md): record architecture decisions
- [ADR-0002](docs/adr/0002-pin-versions.md): pinned versions
- [ADR-0003](docs/adr/0003-m0-open-decisions.md): M0 open decisions (licence, hosting, stretch goal)
- [ADR-0004](docs/adr/0004-local-infrastructure-security.md): how the local stack meets the security rules
- [ADR-0005](docs/adr/0005-refund-payment-carries-amount.md): `RefundPayment` carries the order amount
- [ADR-0006](docs/adr/0006-m1-implementation-choices.md): M1 implementation choices
- [ADR-0007](docs/adr/0007-exclude-test-support-from-dependency-scan.md): test-support excluded from the OWASP dependency scan
- [ADR-0008](docs/adr/0008-outbox-trace-parent.md): the outbox stores the W3C traceparent
- [ADR-0009](docs/adr/0009-management-port.md): health and metrics on an internal management port
- [ADR-0010](docs/adr/0010-m2-implementation-choices.md): M2 implementation choices
- [ADR-0011](docs/adr/0011-m3-implementation-choices.md): M3 implementation choices
- [ADR-0012](docs/adr/0012-m4-implementation-choices.md): M4 implementation choices; transient errors retried, never dead-lettered
- [ADR-0013](docs/adr/0013-m5-implementation-choices.md): M5 implementation choices; the overload stall diagnosed and fixed (*proposed*)

## Milestones

| | Milestone | State |
|---|---|---|
| M0 | Foundations | done |
| M1 | Domains and APIs, no messaging | done |
| M2 | Messaging backbone | done |
| M3 | Orchestrator and compensations | done |
| M4 | Failure testing and invariants | done |
| M5 | Observability and load | in review |
| M6 | Write-up and polish | |

The failure matrix, the results and the one-command demo arrive with M3–M6.

## Licence

[Apache-2.0](LICENSE)
