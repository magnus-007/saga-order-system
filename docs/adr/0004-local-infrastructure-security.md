# ADR-0004: How the local infrastructure meets the security rules

- Status: proposed — needs owner review (points 5 and 6 interpret the spec)
- Date: 2026-11-30

## Context
Spec section 10 and the agent rules forbid PLAINTEXT listeners, disabled TLS and
hard-coded credentials, "not even for dev". Several off-the-shelf defaults break those rules.

## Decision
1. **Secrets:** `deploy/scripts/init-env.sh` generates every secret at random into the
   gitignored `deploy/.env` (mode 600). The repo holds only `.env.example` with empty values.
   The Keycloak realm file uses `${ENV}` placeholders for test-user passwords.
2. **Certificates:** `deploy/scripts/gen-dev-certs.sh` creates a throwaway dev CA plus
   server certificates (gitignored). Needs OpenSSL 3+ (Java truststore built with `-jdktrust`).
3. **Kafka:** single-node KRaft. Listeners are INTERNAL and EXTERNAL `SASL_SSL` (SCRAM-SHA-512,
   TLS 1.3) and CONTROLLER `SSL` with required client certificates. `StandardAuthorizer`,
   `allow.everyone.if.no.acl.found=false`, no topic auto-creation. The admin SCRAM user is
   created at storage format; service users and ACLs come from the one-shot `kafka-init`.
4. **Postgres:** one instance, three databases. `pg_hba.conf` allows only `hostssl` with
   SCRAM, and only for each service's own users on its own database; everything else is
   rejected. The superuser is reachable only via the in-container socket. Per service:
   `_migrator` (owner, Flyway), `_app` (DML through default privileges), `_reader` (SELECT).
   M1 migrations must add `REVOKE UPDATE, DELETE ON saga_step_log FROM order_app`.
5. **Keycloak:** production mode (`start`), HTTPS only. `start-dev` always opens plain
   HTTP, so it is not used. Its health endpoint is plain HTTP on management port 9000, which
   is not published outside the container (the same pattern as the services' actuator port).
6. **Telemetry:** the OTel Collector → Jaeger hop and the Prometheus/Grafana scrapes are
   plain HTTP/gRPC on the internal Compose network; their UIs bind to 127.0.0.1. The spec's
   "every hop encrypted" lists the edge, Kafka and Postgres, and is silent on telemetry.
   **Owner to confirm** this is acceptable, or ask for TLS on these hops too.

## Consequences
`scripts/check-no-plaintext.sh` enforces points 3 and 4 statically in CI and live after
`deploy/up.sh`.
