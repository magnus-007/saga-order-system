# ADR-0001: Record architecture decisions

- Status: accepted
- Date: 2026-11-30

## Context
Spec sections 5–9 are the contract for this project. Any change to them, any new library
beyond spec section 4, and every open decision needs a durable record the owner can review.

## Decision
We keep lightweight Architecture Decision Records in `docs/adr/`, numbered sequentially,
using `0000-template.md`. An ADR that changes the contract is merged only after the owner
approves it. Superseded ADRs stay in place with their status updated.

## Consequences
Every non-obvious choice has a written reason. The README links to the ADR index.
