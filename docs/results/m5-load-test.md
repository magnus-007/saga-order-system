# M5 load test

`load-tests/run.sh 30` on 2026-12-02: local stack on Colima (4 CPU, 8 GB), production settings
(30 s step timeouts) with the per-customer rate limit lifted. k6 ramps the arrival rate of
`POST /api/v1/orders` to 30/s over 7 minutes; 95% `tok_ok`, 5% `tok_decline`, 8 SKUs.

## HTTP (`POST /api/v1/orders`)

| Orders | Rejected | Throughput | p50 | p95 | p99 |
|---|---|---|---|---|---|
| 8,850 | 0 | 21/s average, 30/s peak | 13.6 ms | 189 ms | 578 ms |

## Sagas (start to CONFIRMED or CANCELLED)

| Arrival rate | p50 | p95 |
|---|---|---|
| 8–18/s | 0.8 s | 1.1–1.5 s |
| ~23/s | 14 s | 35 s |
| 30/s | 30 s | 44 s |

Every saga finished; no step timed out; outbox lag never exceeded 0.6 s; nothing was
dead-lettered. **Saga throughput levels off at about 22 orders/s**: each service handles its
messages on one listener thread, and every order updates the same few stock rows. One thread
per partition was tried and made it worse (row-lock and pool contention); see ADR-0013,
"Throughput finding".

## Chaos at overload, after the M5 fixes

10,000 orders at 40/s with services killed and database connections reset: zero invariant
violations, nothing dead-lettered, last saga finished 4½ minutes after the last order
([results](m5-chaos-run-10k-40ps.md)). The same run froze in M4.

## Seeing it live

Grafana (http://localhost:3000, dashboard "Saga overview") shows saga outcomes, p95 duration,
outbox lag and rows, consumer lag, message delay and the firing alerts while `run.sh` runs.
