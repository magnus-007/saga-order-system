# Final security review (M6)

Against spec section 10, on 2026-12-02, over everything built in M0–M6. Each milestone ran the
same checklist; this pass re-checks the whole system and the M4–M6 additions in particular.

## Checklist

- [x] **No PLAINTEXT listeners, disabled TLS, `permitAll` rules or hard-coded credentials.**
  `scripts/check-no-plaintext.sh` (static and live) passes: Kafka answers no plaintext client on
  any port and Postgres refuses non-TLS logins. A search of all main code, configuration and
  scripts finds no `permitAll`, no `sslmode=disable` and no literal password; secrets come only
  from the untracked `deploy/.env`. The M4 Postgres proxy passes TLS through and clients still
  verify the server (`verify-full`, the certificate carries `postgres-proxy`).
- [x] **Every endpoint has an authorization test, including a wrong-customer test.** No endpoint
  was added after M3. The customer API (`/api/v1/orders`) has 401, 403 and wrong-customer 404
  tests; every admin endpoint requires role `admin` and is tested for it. Actuator stays on the
  internal management port (ADR-0009).
- [x] **Every topic has ACLs and a consumer-side schema check.** No topic was added after M2.
  Each service may write only its own topics and read only its inputs; every consumed message is
  validated against its JSON Schema and poison messages go to the DLQ unexecuted.
- [x] **gitleaks, dependency scan and Trivy pass with no unresolved high or critical findings.**
  Run by CI on every pull request (the M6 PR included). New images are pinned by digest:
  Toxiproxy 2.13.0 (test profile only) and k6 2.4.0 (load tests only).
- [x] **Logs from a full test run contain no tokens, JWTs or passwords.** 63,916 lines from the
  running stack after the chaos and load runs: no JWT, no payment token, no value from
  `deploy/.env`, no `Authorization` header. Logs are JSON since M5 and carry only ids
  (`orderId`, `sagaId`, `messageId`, `traceId`); tokens are kept out of `toString()`.

## What M4–M6 added, and why it is safe

| Addition | Exposure | Control |
|---|---|---|
| Invariant checker | Reads all three databases | `<svc>_reader` users with SELECT only (a test proves they cannot write); `verify-full` TLS; passwords from the environment, never arguments |
| Toxiproxy (`postgres-proxy`) | Sits between services and Postgres | Test profile only; nothing published; its API listens on the container's loopback |
| Fault-injection hooks (relay off, crash before ack, duplicate publish) | Could disrupt processing | Off by default; set only by `chaos-tests` overlays; covered by a binding test |
| Metrics, alerts, dashboard | Operational data | Management port internal to the Compose network; metric labels carry no customer data; Grafana has no anonymous access or sign-up |
| k6 load test | Holds test-user passwords | Passed as environment variables to a read-only, non-root container on the Compose network |
| Consumer watchdog | Restarts listeners | Offsets commit only after handling and the inbox absorbs redeliveries, so a restart cannot lose or double-apply a message |

## Residual risks (accepted for v1)

- Single Kafka node and single Postgres: a development topology, not a production one. Production
  would run three or more brokers with separate controllers (ADR-0013).
- The dev CA and all secrets are generated locally; there is no secret manager or rotation.
- The fake payment provider handles no real card data; a real provider would bring PCI scope.
- Alerts are not wired to a pager, as the spec allows for v1.
