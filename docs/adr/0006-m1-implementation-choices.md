# ADR-0006: M1 implementation choices

- Status: accepted (owner, 2026-12-01); point 8 resolved by ADR-0009
- Date: 2026-12-01

## Context
M1 (domains and APIs) needed several decisions the spec leaves open. None changes a contract
in sections 5–9.

## Decision
1. **`common/web-security` module.** Keycloak JWT validation (issuer, audience, expiry,
   signature), role/scope mapping and problem+json 401/403 responses live in one module used
   by all three services, so the security rules cannot drift between them. No new libraries.
2. **HTTPS everywhere, tests included.** Each service serves HTTPS only, from a PEM "edge"
   SSL bundle (`EDGE_TLS_CERT`/`EDGE_TLS_KEY`). Tests generate a throwaway certificate with
   OpenSSL and call the real port over TLS.
3. **Test Postgres mirrors the stack.** Tests run the pinned Postgres image with TLS on and
   the real `deploy/postgres/init` script, connecting as the `_app` user (Flyway as
   `_migrator`). Least-privilege grants are therefore exercised, not assumed. Test
   connections use `sslmode=require` (the image's snakeoil certificate); the stack uses
   `verify-full`.
4. **API tests use locally signed JWTs, not a Keycloak container.** Tests sign tokens with
   their own RSA key; the services verify them with the production validators and only a
   different key source. This makes forged, expired, wrong-issuer and wrong-audience tokens
   easy to test. Keycloak itself enters the end-to-end tests in M2.
5. **Explicit SQL where locking is the point.** inventory-service and payment-service use
   Spring's `JdbcClient` (`SELECT … FOR UPDATE` in SKU order, `INSERT … ON CONFLICT`).
   order-service uses JPA entities with `@Version`, which the orchestrator needs in M3.
6. **Body over 16 KB returns 400**, matching the spec's error table (validation failure),
   not 413.
7. **Duplicate SKUs in one order are rejected (400).** `order_items` has primary key
   `(order_id, sku)`; inventory additionally sums duplicates defensively.
8. **Actuator is deferred to M2.** *Resolved in M2 by [ADR-0009](0009-management-port.md).* Health and Prometheus endpoints on a management port need
   unauthenticated scraping, which conflicts with "never use `permitAll`". M2 will propose a
   rule (for example, management port reachable only on the Compose network, no API routes)
   for owner approval.

## Consequences
- Services need a TLS certificate at startup. M2 extends `gen-dev-certs.sh` with
  `order-service`, `inventory-service` and `payment-service` certificates.
- The rate limiter and fake provider keep state in memory; both are correct for the single
  instance per service of v1.
