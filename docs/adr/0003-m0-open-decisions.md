# ADR-0003: Resolve the M0 open decisions

- Status: accepted
- Date: 2026-11-30
- Deciders: owner

## Context
Spec section "Open decisions" lists five questions to settle at the start of M0.

## Decision
1. **Versions:** see ADR-0002.
2. **Repository host and CI:** GitHub and GitHub Actions (as assumed by the spec).
3. **Project name and licence:** `saga-order-system`, Apache-2.0 (explicit patent grant;
   the norm in the Java/Spring ecosystem).
4. **Where it runs:** the laptop only, via Docker Compose (Colima on macOS). A VPS
   deployment, with Caddy/TLS in front of order-service and Keycloak's admin console kept
   off the public internet, would need its own ADR.
5. **Event-driven (choreography) variant:** deferred; decide after M6.

## Consequences
Every published Compose port binds to 127.0.0.1. Nothing is designed for public exposure in v1.
