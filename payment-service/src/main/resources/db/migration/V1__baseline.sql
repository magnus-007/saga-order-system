-- payments_db baseline: spec section 5. Runs as payment_migrator; payment_app gets DML
-- through the default privileges set in deploy/postgres/init (ADR-0004).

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

CREATE TABLE payments (
  id            UUID PRIMARY KEY,
  order_id      UUID NOT NULL UNIQUE,
  amount_minor  BIGINT NOT NULL CHECK (amount_minor > 0),
  currency      CHAR(3) NOT NULL,
  status        TEXT NOT NULL CHECK (status IN ('CHARGED','DECLINED','REFUNDED','VOIDED')),
  provider_ref  TEXT,
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  version       BIGINT NOT NULL DEFAULT 0
);
