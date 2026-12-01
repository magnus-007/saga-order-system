-- orders_db baseline: spec section 5. Runs as order_migrator; order_app gets DML through the
-- default privileges set in deploy/postgres/init (ADR-0004).

CREATE TABLE outbox (
  id            UUID PRIMARY KEY,
  topic         TEXT NOT NULL,
  message_key   TEXT NOT NULL,
  payload       JSONB NOT NULL,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  published_at  TIMESTAMPTZ,
  attempts      INT NOT NULL DEFAULT 0
);
CREATE INDEX outbox_unpublished ON outbox (created_at) WHERE published_at IS NULL;

CREATE TABLE processed_messages (
  message_id    UUID PRIMARY KEY,
  processed_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE catalog (
  sku               TEXT PRIMARY KEY,
  unit_price_minor  BIGINT NOT NULL CHECK (unit_price_minor > 0),
  currency          CHAR(3) NOT NULL,
  active            BOOLEAN NOT NULL DEFAULT true
);

CREATE TABLE orders (
  id             UUID PRIMARY KEY,
  customer_id    TEXT NOT NULL,
  status         TEXT NOT NULL CHECK (status IN ('PENDING','CONFIRMED','CANCELLED')),
  currency       CHAR(3) NOT NULL,
  total_minor    BIGINT NOT NULL CHECK (total_minor > 0),
  payment_token  TEXT NOT NULL,
  cancel_reason  TEXT,
  created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
  version        BIGINT NOT NULL DEFAULT 0
);
-- Serves GET /api/v1/orders: a customer's orders newest first (UUIDv7 ids are time-ordered).
CREATE INDEX orders_customer_id ON orders (customer_id, id DESC);

CREATE TABLE order_items (
  order_id          UUID NOT NULL REFERENCES orders(id),
  sku               TEXT NOT NULL,
  quantity          INT NOT NULL CHECK (quantity BETWEEN 1 AND 100),
  unit_price_minor  BIGINT NOT NULL,
  PRIMARY KEY (order_id, sku)
);

CREATE TABLE saga_instances (
  id           UUID PRIMARY KEY,
  order_id     UUID NOT NULL UNIQUE REFERENCES orders(id),
  state        TEXT NOT NULL,
  deadline_at  TIMESTAMPTZ,
  attempt      INT NOT NULL DEFAULT 0,
  created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
  version      BIGINT NOT NULL DEFAULT 0
);
CREATE INDEX saga_due ON saga_instances (deadline_at)
  WHERE state NOT IN ('CONFIRMED','CANCELLED');

CREATE TABLE saga_step_log (
  id                  BIGSERIAL PRIMARY KEY,
  saga_id             UUID NOT NULL,
  from_state          TEXT,
  to_state            TEXT NOT NULL,
  trigger_message_id  UUID,
  note                TEXT,
  at                  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX saga_step_log_saga ON saga_step_log (saga_id, id);

CREATE TABLE idempotency_keys (
  customer_id   TEXT NOT NULL,
  key           UUID NOT NULL,
  request_hash  TEXT NOT NULL,
  order_id      UUID NOT NULL,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (customer_id, key)
);

-- The step log is an audit trail: the runtime user may only append to it.
REVOKE UPDATE, DELETE, TRUNCATE ON saga_step_log FROM ${appRole};
