# ADR-0008: The outbox stores the W3C traceparent

- Status: accepted
- Date: 2026-12-01
- Deciders: owner

## Context
M2 must show one trace in Jaeger spanning all three services, with `traceparent` travelling
as a Kafka header (spec sections 7 and 11). The transactional outbox breaks the trace: a
message is written inside the request's (or consumer's) transaction, but the relay thread sends
it later with no memory of that trace. The OpenTelemetry agent would then start a new trace at
every hop. The spec's `outbox` table (section 5) had nowhere to keep the trace context.

## Decision
Every service's `outbox` gains one nullable column (Flyway `V2__outbox_trace_parent.sql`):

```sql
ALTER TABLE outbox ADD COLUMN trace_parent TEXT;
```

`OutboxWriter` saves the current W3C `traceparent` with the row. `OutboxRelay` restores that
context while sending, so the agent's producer span becomes a child of the original trace and
the agent writes the `traceparent` header. Without the agent the column is null and nothing
changes. The envelope and topic contracts are untouched.

## Consequences
- One trace runs from `POST /api/v1/orders` through every Kafka hop to `order.events`
  (verified by `HappyPathE2ETest`, 84 spans across the three services).
- Spans that do not belong to a saga (relay polling, health checks, scrapes) are dropped at
  the collector (`filter/background` in `deploy/otel/collector.yaml`) and by disabling the
  agent's `@Scheduled` instrumentation.

## Alternatives considered
- Optional `traceparent` field in the JSON envelope: no table change, but it mixes transport
  metadata into the business payload. Not chosen.
- Accept a new trace per hop: fails the M2 acceptance criterion.
