# saga-order-system

Three Java services (order, inventory and payment) that keep data consistent without a shared
transaction. They use an orchestrated saga, a transactional outbox and idempotent consumers.
The point of the project is to **prove correctness under failure**, so the failure tests are
a deliverable.

> Status: **v1 complete** (milestones M0–M6). Write-up:
> [Sagas and CICS units of work](docs/writeup-sagas-and-cics.md).

## One-command demo

```bash
scripts/demo.sh
```

It brings the whole stack up (generating secrets and dev certificates on first run), places
three orders that end three ways (confirmed, card declined, out of stock), prints each saga's
steps and the stock, and finishes with the invariant checker proving no stock or money leaked.
Prerequisites are below.

## Architecture

```mermaid
flowchart LR
  client([Client]) -- "HTTPS + JWT" --> order
  keycloak[Keycloak] -. "JWKS over HTTPS" .- order
  subgraph order[order-service]
    api[Orders API] --> orch[Saga orchestrator]
  end
  order -- "TLS" --> odb[(orders_db)]
  inventory[inventory-service] -- "TLS" --> idb[(inventory_db)]
  payment[payment-service] -- "TLS" --> pdb[(payments_db)]
  order -- "outbox relay" --> kafka{{"Kafka (SASL_SSL, ACLs)"}}
  kafka -- "inventory.commands" --> inventory
  kafka -- "payment.commands" --> payment
  inventory -- "outbox relay" --> kafka
  payment -- "outbox relay" --> kafka
  kafka -- "order.saga-replies" --> order
```

Each service owns its database and talks to the others only through Kafka. Every change and the
message it produces commit together in one local transaction (transactional outbox); a relay
publishes afterwards. Consumers record each message id in the same transaction as their change
(inbox), so redeliveries are harmless. The orchestrator drives each order through a state
machine ([SagaStateMachine](order-service/src/main/java/dev/sagaorders/order/domain/SagaStateMachine.java)): reserve stock, charge (the pivot), commit
stock; any failure before the pivot releases and refunds instead.

## What is proven

- **All 12 failure scenarios** have an automated end-to-end test: payment declined, out of stock,
  payment down, late charge, duplicate delivery, crash before publish, crash before offset
  commit, Kafka down, database connections reset, orchestrator crash, race for the last unit,
  repeated idempotency key. See the [failure matrix](docs/failure-matrix.md).
- **An independent invariant checker** audits all three databases as read-only users after every
  scenario: reserved stock matches held reservations, confirmed orders are charged exactly their
  total and their stock committed, cancelled orders keep neither, money taken equals confirmed
  value.
- **10,000 orders under continuous faults** (services killed, connections reset, Kafka stopped):
  zero violations, at 20 and at 40 orders/s
  ([M4](docs/results/m4-chaos-run-10k.md), [M5](docs/results/m5-chaos-run-10k-40ps.md)).
- **Measured performance** ([load test](docs/results/m5-load-test.md)) and a
  [security review](docs/security-review.md).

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
load-tests            k6 load test (load-tests/run.sh)
deploy/               Compose stack, Kafka/Postgres/Keycloak/OTel config, scripts
docs/adr              architecture decision records
docs/learning         concept notes per milestone
docs/results          chaos-run and load-test results
scripts/demo.sh       the one-command demo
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
| M5 | Observability and load | done |
| M6 | Write-up and polish | in review |

Concept notes for each milestone are in [docs/learning](docs/learning).

## Licence

[Apache-2.0](LICENSE)
