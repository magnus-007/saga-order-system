# saga-order-system

Three Java services (order, inventory and payment) that keep data consistent without a shared
transaction. They use an orchestrated saga, a transactional outbox and idempotent consumers.
The point of the project is to **prove correctness under failure**, so the failure tests are
a deliverable.

> Status: **M1 · Domains and APIs** (order, stock and payment APIs and rules; no messaging yet). See
> [the milestones](#milestones).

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

One command brings the stack up healthy. It generates secrets and dev certificates on first
run, then runs the no-PLAINTEXT check:

```bash
deploy/up.sh
```

Build and test:

```bash
mvn verify
```

Tear down (`-v` also deletes the data volumes):

```bash
docker compose -f deploy/docker-compose.yml down -v
```

| Component | Where | Notes |
|---|---|---|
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
common/messaging      envelope, JSON schemas, outbox, relay, inbox, DLQ     (M2)
common/test-support   TLS Postgres, HTTPS and signed-JWT test fixtures
common/web-security   shared Keycloak JWT validation and problem+json errors
order-service         public API, order domain, saga orchestrator
inventory-service     stock and reservations
payment-service       payments, fake provider
invariant-checker     cross-service invariant CLI                          (M4)
chaos-tests           failure-matrix scenarios                             (M4)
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
- [ADR-0004](docs/adr/0004-local-infrastructure-security.md): how the local stack meets the security rules (*proposed*)
- [ADR-0005](docs/adr/0005-refund-payment-carries-amount.md): `RefundPayment` carries the order amount
- [ADR-0006](docs/adr/0006-m1-implementation-choices.md): M1 implementation choices (*proposed*)
- [ADR-0007](docs/adr/0007-exclude-test-support-from-dependency-scan.md): test-support excluded from the OWASP dependency scan

## Milestones

| | Milestone | State |
|---|---|---|
| M0 | Foundations | done |
| M1 | Domains and APIs, no messaging | in review |
| M2 | Messaging backbone | |
| M3 | Orchestrator and compensations | |
| M4 | Failure testing and invariants | |
| M5 | Observability and load | |
| M6 | Write-up and polish | |

The failure matrix, the results and the one-command demo arrive with M3–M6.

## Licence

[Apache-2.0](LICENSE)
