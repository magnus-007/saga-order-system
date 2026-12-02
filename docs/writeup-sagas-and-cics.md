# Sagas and CICS units of work

How this project keeps three services consistent without a shared transaction, explained
against what a CICS programmer gets for free: the unit of work and `EXEC CICS SYNCPOINT`.

## The problem both solve

Placing an order changes three things: the order, the stock and the money. Either all three
happen or, in effect, none do. On the mainframe, a transaction that updates a DB2 table, a VSAM
file and an MQ queue gets that guarantee from CICS: everything since the last syncpoint is one
**unit of work (UOW)**. `EXEC CICS SYNCPOINT` commits it everywhere; `SYNCPOINT ROLLBACK`, or an
abend, backs it all out. Behind the scenes CICS acts as coordinator and runs **two-phase commit**
with each resource manager (DB2, VSAM through its recovery log, MQ), and RRS extends it across
subsystems.

Here there is no coordinator. The three services own three separate PostgreSQL databases and
talk only through Kafka. A distributed transaction (XA, two-phase commit) could span them, but
it would lock rows in all three databases while a slow participant decides, tie every
service's availability to the others', and needs a transaction manager that the broker would
have to join. The saga gives up atomic commit and earns the same end result step by step.

## The same ideas, two implementations

| Concern | CICS | This project |
|---|---|---|
| All-or-nothing | One UOW; `SYNCPOINT` commits all resources, two-phase | A saga: a chain of local transactions; failure runs compensations (spec section 8) |
| Undo | Automatic backout from the log (dynamic transaction backout) | Explicit compensating commands: `ReleaseStock`, `RefundPayment` (void if the charge never happened) |
| Point of no return | Phase 1 "prepared": every resource voted yes | The pivot: once `PaymentCharged` arrives, the saga only moves forward; `CommitStock` is retried, never undone |
| Isolation | Locks held until syncpoint; others wait | None across services: the order is visibly `PENDING`, stock is visibly `reserved` until the saga ends |
| Atomic "update + send" | `MQPUT` under syncpoint: the message exists only if the UOW commits | Transactional outbox: the change and its outgoing message are one local commit; a relay publishes afterwards |
| Exactly-once handling | `MQGET` under syncpoint: a rollback puts the message back | At-least-once delivery plus an inbox (`processed_messages`) in the same local transaction: duplicates are skipped |
| Poison messages | Backout count, `BOTHRESH` and `BOQNAME` move a repeatedly failing message aside | Dead-letter topic after 3 attempts for real errors; database outages are retried until they pass (ADR-0012) |
| Timeouts | `DTIMOUT`/`RTIMOUT`, then abend and backout | Deadline per saga step on the database clock; re-send twice, then compensate before the pivot, retry forever after it |
| In-doubt resolution | CICS keeps in-doubt UOWs and resynchronises with the resource manager after a failure | The saga's state and deadline are rows in `saga_instances`; after a crash the sweeper carries on (failure-matrix row 10) |
| Concurrency control | `ENQ`, record locks | Optimistic locking (`version` column) on the saga row; row locks only inside one local transaction |
| Proof it worked | Trust the transaction manager | An invariant checker that audits all three databases afterwards (spec section 12) |

## What the saga costs you

- **No isolation.** Between the first step and the last, other readers see a half-done order:
  stock reserved but not sold, an order `PENDING`. CICS hides that behind locks. The design makes
  it explicit with states (`PENDING`, `HELD`) and never shows a customer a confirmed order early.
- **Undo is your code.** Backout in CICS is free and complete. Here every step needs a
  compensating command, written and tested, and it must work even when you do not know whether
  the step happened (a timed-out charge is refunded if it went through, voided if it did not,
  and a `VOIDED` tombstone makes a late charge fail).
- **Every message can arrive twice, late, or out of order with a timeout.** Each handler is
  idempotent, each command carries its original id when re-sent, and stale replies are ignored
  and logged (`IGNORED_STALE_REPLY`). In CICS, the UOW boundary removes most of these cases.
- **Testing is the price of admission.** The failure matrix (12 scenarios), the invariant checker
  and a 10,000-order chaos run exist because nothing else would show that the compensations and
  deduplication actually hold. CICS's guarantees are tested by IBM; the saga's by you.

## What you get for it

- **Independence.** A slow or down payment service does not hold locks in the order or
  inventory databases. Each service can be deployed, scaled and restarted on its own.
- **Availability during failure.** Orders are accepted while Kafka is down (they wait in the
  outbox) and while payment is down (the saga times out and compensates cleanly). Failure-matrix
  rows 3 and 8 prove both.
- **A visible, auditable process.** Every step is a row in `saga_step_log`, a message with a
  trace id, and a metric. Where CICS backs out invisibly, the saga leaves a record of what was
  tried and undone.

## Choosing between them

Keep a single unit of work when the data can live in one place, or when the resources already
share a transaction manager (CICS with DB2, VSAM and MQ under one region): atomic commit is
simpler and stronger, and nothing here beats it. Reach for a saga when the steps belong to
separately owned systems that cannot share a transaction, when one step can be slow or
unavailable, or when steps must stay available independently. Then pay for it deliberately:
an outbox for every write that must be announced, idempotent consumers, explicit compensations
with a clear pivot, timeouts on the database clock, and an independent check that the end state
is consistent.

## Where to look in the code

- State machine (the "transaction table" of this saga): `order-service/.../domain/SagaStateMachine.java`
- Outbox writer and relay: `common/messaging/.../OutboxWriter.java`, `OutboxRelay.java`
- Inbox and idempotent handling: `common/messaging/.../InboundProcessor.java`
- Timeouts: `order-service/.../infrastructure/saga/SagaSweeper.java`
- The audit: `invariant-checker/`
- The failure matrix: [docs/failure-matrix.md](failure-matrix.md)
