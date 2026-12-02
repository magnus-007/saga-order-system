<!-- mvn -Pchaos -pl chaos-tests verify -Dchaos.orders=10000 -Dchaos.rate=40 on 2026-12-02 (local, Colima 4 CPU / 8 GB), after the M5 fixes (ADR-0013). The same run froze in M4. -->
# Chaos run 9AF417

- Orders: 10000 at 40/s target, seed 19628629020041
- Placing took 4m 19s (38.5 orders/s); 4 POST retries (same Idempotency-Key)
- Last saga ended 4m 30s after the last order was placed
- Dead-lettered messages: 0

## Outcomes

| Status | Orders |
|---|---|
| CANCELLED OUT_OF_STOCK | 320 |
| CANCELLED PAYMENT_DECLINED | 919 |
| CANCELLED TIMEOUT_RESERVING_STOCK | 755 |
| CONFIRMED | 8006 |

## Faults injected

- 2026-12-02T10:41:15.666945Z  kill -9 inventory-service (back after 2m 55s)
- 2026-12-02T10:44:26.581051Z  reset every database connection for 5 s (back after 0m 6s)
- 2026-12-02T10:44:47.969736Z  kill -9 payment-service (back after 3m 14s)

## Invariants (whole database)

```
Orders by status: {CANCELLED=13143, CONFIRMED=37060}
[PASS] 1. stock.reserved equals the HELD reservation quantities, per SKU (116 SKUs)
[PASS] 2. every CONFIRMED order has a CHARGED payment (for its total) and a COMMITTED reservation (37060 confirmed orders)
[PASS] 3. every CANCELLED order has no CHARGED payment and no HELD reservation (13143 cancelled orders)
[PASS] 4. every order has exactly one saga, none non-terminal for over PT10M (0 sagas still running)
[PASS] 5. CHARGED payment total equals CONFIRMED order total, per currency (confirmed totals {INR=383050158})
Result: all invariants hold
```
