# ADR-0013: M5 implementation choices

- Status: proposed (owner to review)
- Date: 2026-12-02

## Context
M5 adds the section 11 metrics, the Grafana dashboard and a k6 load test. It started with the
known issue from ADR-0012: under sustained overload saga progress stalled until the services
restarted. Load numbers are meaningless while that can happen, so it was diagnosed first.

## Diagnosis of the overload stall
A run of 5,000 orders at 40/s (about twice what the local stack drains) reproduced it, and a
snapshot (saga states, outbox backlogs, consumer groups, virtual-thread dumps via a JDK sidecar)
showed the chain:

1. Overload starved the four CPUs shared by the whole stack.
2. The single Kafka node, which is its own controller and heartbeats to itself over TLS, missed
   its 9 s broker session and was **fenced**. It dropped leadership of every partition,
   including the consumer-group coordinators (`__consumer_offsets`).
3. Writes during the fenced window failed, so the coordinator came back with stale group state
   (generation 109 after 115). inventory-service's consumer looped on `UNKNOWN_MEMBER_ID`, then
   waited out the 5-minute rebalance timeout with the group **Empty** and 10,787 commands
   waiting. The process ran and polled the whole time; nothing reached it.
4. Every saga waiting on inventory froze. order-service kept working: its relay was publishing
   about 1,800 messages a minute, mostly re-sends for sagas timing out behind the frozen consumer.

It recovered on its own after the rebalance timeout; the 10,000-order run in M4 stayed frozen
far longer, consistent with repeated fencing. Ruled out: the scheduler (with virtual threads the
relay and the sweeper already run on separate threads) and the JDBC socket timeout (no thread
was blocked on a database read). No data was ever at risk; only progress.

## Decision
1. **The dev broker's session is 30 s** (`broker.session.timeout.ms`, heartbeat every 3 s), so a
   CPU spike does not fence the only broker. Production would run three or more brokers with
   separate controllers; this is a single-node development setting.
2. **Consumer watchdog** (`ConsumerWatchdog`, messaging module). If a running listener has held
   no partitions for 60 s it stops and starts the container, which closes the consumer and joins
   with a new one, as a restart did. Safe because offsets are committed only after handling and
   the inbox absorbs redeliveries. Each service runs one instance, so zero partitions means
   stuck; with several instances raise `saga.messaging.consumer-watchdog.unassigned-for` or set
   `saga.messaging.consumer-watchdog.enabled=false`. It also exports
   `kafka_listener_assigned_partitions`.
3. **The outbox relay pipelines each batch.** It hands up to 100 rows to the producer at once,
   then awaits the acknowledgements in order and marks rows published up to the first failure,
   as before. One round trip per batch instead of one per message. Per-order order is unchanged:
   an order's messages share a partition and the idempotent producer keeps a partition's order
   across retries.
4. **Metrics** (spec section 11), Prometheus names:
   - `saga_started_total`, `saga_completed_total`, `saga_compensated_total{reason}`,
     `saga_duration_seconds{outcome}` (histogram, start to terminal state on the database clock,
     returned by the same `UPDATE` that ends the saga), `saga_timeouts_total{step}`. All are
     recorded **after commit**, so a transaction that rolls back and is retried counts once.
   - `outbox_unpublished_rows` and `outbox_publish_lag_seconds` per service: one query on the
     partial index, reused for a second; NaN, not 0, if the database cannot be read.
   - Added beyond the list: `saga_in_flight` and `saga_oldest_in_flight_seconds` (the "saga stuck
     over 10 minutes" alert cannot be built from counters), `kafka_listener_assigned_partitions`, and
     `messaging_handling_delay_seconds{type}` (outbox write to handled; see the throughput finding).
   - Consumer lag comes from the Kafka client (`kafka_consumer_fetch_manager_records_lag`); DLQ
     and inbox counters already existed.
5. **Alerts** are Prometheus rules (`deploy/prometheus/alerts.yml`): `OutboxLagHigh` (over 30 s),
   `DeadLetteredMessage` (any), `SagaStuck` (over 10 minutes). Shown in Prometheus and on the
   dashboard; not wired to a pager, as the spec says for v1.
6. **One dashboard**, "Saga overview", provisioned from `deploy/grafana/dashboards/` and
   read-only in the UI.
7. **JSON logs.** Spring Boot's structured logging (`logstash` format) is switched on for the
   containers by an environment variable in Compose; unit and service tests keep plain text.
   `orderId`, `sagaId` and `messageId` come from the MDC on every saga path (consumer, relay,
   sweeper); the OpenTelemetry agent's `trace_id`/`span_id` are renamed `traceId`/`spanId`.
   Secrets were already kept out of `toString()`, so nothing new can leak.
8. **Load test.** k6 (`load-tests/orders.js`, image pinned by digest) runs in a container on the
   Compose network and ramps the arrival rate of `POST /api/v1/orders` to a peak (default
   30/s). `load-tests/run.sh` lifts the per-customer rate limit for the run
   (`docker-compose.load.yml`, production timeouts otherwise) and puts it back afterwards, then
   reads saga throughput and p95 saga duration from Prometheus. HTTP latency and saga duration
   are reported separately: placing an order only starts its saga.

## Throughput finding (measured, not changed)
The first load run (ramping to 30/s, production timeouts) kept `POST /orders` fast (p95 under
200 ms) but sagas slowed sharply above about 22 orders/s: p95 saga duration 1.5 s at 18/s, 35 s
at 23/s, 44 s at 30/s, with no timeouts and no re-sends. Each service consumes all six
partitions on one listener thread, so its messages are handled one at a time. Kafka's own lag
metric read 0 throughout, because records already fetched but not yet handled do not count;
the new `messaging_handling_delay_seconds` histogram (outbox write to handled, per type) shows
that queue, and the dashboard has a panel for it.

Six listener threads per service (one per partition) were tried and **reverted**: every load
order touches the same few SKUs, so inventory's reservations update the same stock rows and
the threads mostly wait on each other's row locks and on the connection pool; the API slowed
from milliseconds to seconds. Raising throughput needs a different shape, not more threads:
spreading load over many SKUs (as real traffic would), batching reservation updates per SKU, or
partitioning stock. That is outside v1, whose spec asks to measure, not to hit a target.

## Consequences
- The overload stall is fixed at its cause (fencing) and made self-healing within about a
  minute if a consumer is stranded anyway.
- One more scheduled task per service (the watchdog, every 10 s; no I/O).
- Logs in the stack are JSON; `docker compose logs` is less readable by eye, but every line can
  be filtered by order, saga, message or trace.
