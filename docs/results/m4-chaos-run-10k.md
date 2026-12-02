<!-- Output of mvn -Pchaos -pl chaos-tests verify on 2026-12-02 (local, Colima 4 CPU / 8 GB), the M4 acceptance run. -->
# Chaos run 3F929E

- Orders: 10000 at 20/s target, seed 13514492585583
- Placing took 8m 57s (18.6 orders/s); 3169 POST retries (same Idempotency-Key)
- Last saga ended 3m 26s after the last order was placed
- Dead-lettered messages: 0

## Outcomes

| Status | Orders |
|---|---|
| CANCELLED OUT_OF_STOCK | 300 |
| CANCELLED PAYMENT_DECLINED | 893 |
| CANCELLED TIMEOUT_RESERVING_STOCK | 729 |
| CONFIRMED | 8078 |

## Faults injected

- 2026-12-02T08:58:21.418921Z  kill -9 inventory-service (back after 1m 6s)
- 2026-12-02T08:59:42.571568Z  reset every database connection for 5 s (back after 0m 5s)
- 2026-12-02T09:00:03.294357Z  kill -9 payment-service (back after 1m 41s)
- 2026-12-02T09:01:59.567981Z  stop Kafka for 30 s (back after 0m 53s)
- 2026-12-02T09:03:07.683800Z  kill -9 order-service (back after 2m 25s)
- 2026-12-02T09:05:48.060916Z  kill -9 inventory-service (back after 2m 42s)

## Invariants (whole database)

```
Orders by status: {CANCELLED=6827, CONFIRMED=23376}
[PASS] 1. stock.reserved equals the HELD reservation quantities, per SKU (86 SKUs)
[PASS] 2. every CONFIRMED order has a CHARGED payment (for its total) and a COMMITTED reservation (23376 confirmed orders)
[PASS] 3. every CANCELLED order has no CHARGED payment and no HELD reservation (6827 cancelled orders)
[PASS] 4. every order has exactly one saga, none non-terminal for over PT10M (0 sagas still running)
[PASS] 5. CHARGED payment total equals CONFIRMED order total, per currency (confirmed totals {INR=269964146})
Result: all invariants hold
```
