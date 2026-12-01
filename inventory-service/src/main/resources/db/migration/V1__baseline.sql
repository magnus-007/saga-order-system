-- inventory_db baseline: spec section 5. Runs as inventory_migrator; inventory_app gets DML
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

CREATE TABLE stock (
  sku       TEXT PRIMARY KEY,
  on_hand   INT NOT NULL CHECK (on_hand >= 0),
  reserved  INT NOT NULL DEFAULT 0 CHECK (reserved >= 0 AND reserved <= on_hand),
  version   BIGINT NOT NULL DEFAULT 0
);
-- available = on_hand - reserved

CREATE TABLE reservations (
  id          UUID PRIMARY KEY,
  order_id    UUID NOT NULL UNIQUE,
  status      TEXT NOT NULL CHECK (status IN ('HELD','RELEASED','COMMITTED')),
  created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE reservation_lines (
  reservation_id  UUID NOT NULL REFERENCES reservations(id),
  sku             TEXT NOT NULL REFERENCES stock(sku),
  quantity        INT NOT NULL CHECK (quantity > 0),
  PRIMARY KEY (reservation_id, sku)
);
