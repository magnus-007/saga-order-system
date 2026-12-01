# ADR-0005: RefundPayment carries the order amount

- Status: accepted
- Date: 2026-12-01
- Deciders: owner

## Context
When `RefundPayment` reaches payment-service for an order that was never charged, the spec
says to write a `VOIDED` tombstone (sections 5 and 7). But `payments.amount_minor` is
`NOT NULL CHECK (amount_minor > 0)` and `currency` is `NOT NULL`, while the `RefundPayment`
payload carried only `reason`. Payment-service had no amount to write, so the spec
contradicted itself.

## Decision
`RefundPayment` gains two required fields, filled by the orchestrator from the order record,
exactly as for `ChargePayment`:

| Message | Payload |
|---|---|
| `RefundPayment` | `amountMinor`, `currency`, `reason` |

Payment-service uses them to write a valid `VOIDED` tombstone. When a charge exists, it
checks that the refund matches the charge, and rejects a mismatch (`AmountMismatchException`)
instead of refunding a different amount.

This is a contract change (section 7). `RefundPayment` has no producer or consumer yet
(messaging arrives in M2), so `schemaVersion` stays at 1 and its first JSON Schema includes
the new fields.

## Consequences
- The `payments` table stays strict; no nullable money columns.
- A refund carries enough to be verified against the charge, which catches orchestrator bugs.

## Alternatives considered
- Make `amount_minor`/`currency` nullable for `VOIDED` rows, with a conditional CHECK.
  Rejected by the owner: it weakens the table for one edge case, and refunds could not be
  verified.
