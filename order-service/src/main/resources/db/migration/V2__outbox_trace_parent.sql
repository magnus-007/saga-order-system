-- ADR-0008: keep the W3C traceparent of the transaction that wrote the message, so the relay
-- can continue the same trace when it publishes later.
ALTER TABLE outbox ADD COLUMN trace_parent TEXT;
