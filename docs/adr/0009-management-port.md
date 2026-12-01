# ADR-0009: Health and metrics on an internal management port

- Status: accepted
- Date: 2026-12-01
- Deciders: owner

## Context
From M2 the services run in Compose and need health checks; Prometheus (M5) scrapes metrics.
Neither caller can present a Keycloak JWT, and the agent rules forbid `permitAll`.

## Decision
- Actuator runs on a separate management port (8081) that is **never published** outside the
  Compose network. It exposes only `health` (with readiness/liveness probes) and `prometheus`.
- The port inherits the service's TLS configuration, so it is **HTTPS** like the API. Compose
  health checks and Prometheus verify it against the dev CA.
- `ManagementSecurity` (common/web-security) adds a filter chain that matches only requests
  that actually arrived on the management port, and grants exactly those three paths through
  an explicit port check; everything else on the port is denied. The API chain on 8080 keeps
  `denyAll` for anything not listed, including `/actuator`.

## Consequences
- No token is needed for health and metrics; reachability is the control, as for Keycloak's
  management port (ADR-0004).
- `ManagementEndpointsTest` proves health and Prometheus answer on the management port,
  other actuator paths are refused, and the API port does not serve actuator.

## Alternatives considered
- A static scrape token from `deploy/.env`: stricter, but more secret wiring for little gain
  on a network-internal port.
- No actuator, TCP-only health checks: readiness would not cover the database.
