-- The timeout sweeper re-publishes a saga's pending command by looking it up by order id
-- (message_key) and type (ADR-0011). Without this index each lookup scans the outbox.
CREATE INDEX outbox_message_key ON outbox (message_key, created_at DESC);
