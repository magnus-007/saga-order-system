# ADR-0011: M3 implementation choices

- Status: accepted (owner, 2026-12-02)
- Date: 2026-12-01

## Context
M3 (orchestrator and compensations) needed decisions the spec leaves open. None changes a
message or a table column; one adds an index.

## Decision
1. **A re-send republishes the original outbox row.** The spec says a re-sent command keeps
   its original `messageId`, and the outbox key is that `messageId`, so a second row is
   impossible. The sweeper sets `published_at = NULL` on the pending command's row and the
   relay sends it again. If the row was already deleted by the 7-day cleanup, a fresh copy
   (new `messageId`) is sent and a warning is logged.
2. **Index `outbox (message_key, created_at DESC)` in orders_db** (`V3`), for that lookup.
   An index only; no change to the section 5 columns.
3. **Saga persistence uses explicit SQL** (`JdbcSagaRepository`) instead of JPA entities, so
   deadlines come from the database clock (`now() + interval`) and every write is
   version-checked (`WHERE version = :read`). A lost race throws and the message is retried.
4. **Cancel reasons.** When compensation starts, the order records why
   (`STOCK_UNAVAILABLE`/`OUT_OF_STOCK`/`UNKNOWN_SKU`, `PAYMENT_DECLINED`,
   `TIMEOUT_RESERVING_STOCK`, `TIMEOUT_CHARGING_PAYMENT`); it stays `PENDING` until
   compensation finishes, then becomes `CANCELLED` with that reason. The reason also fills the
   `reason` field of `ReleaseStock`, `RefundPayment` and `OrderCancelled`.
5. **Backoff after the pivot** doubles from the step timeout (60 s, 120 s, 240 s, …) and is
   capped at 5 minutes; the 10th and later re-sends log an `ALERT` line and mark the step log.
6. **An end-to-end test profile** (`deploy/docker-compose.test.yml`) shortens the step timeout
   to 8 s, sets `tok_slow` to 40 s and raises the order rate limit to 600/min, so timeout
   scenarios take seconds and row 11 can place 50 orders at once. Defaults stay as specified
   (30 s, 10/min). `chaos-tests` switches profiles itself.
7. **Row 4 uses `tok_slow` without Toxiproxy.** A 40 s charge already outlasts the 24 s the
   charging step waits in total. Toxiproxy arrives with M4's network faults (rows 6–9).

## Consequences
- The sweeper only needs the saga row and the outbox, so timeouts survive any restart
  (row 10 kills order-service mid-saga).
- Running the timeout rows end to end adds about 6 minutes to the CI `e2e` job.
