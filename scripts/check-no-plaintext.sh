#!/usr/bin/env bash
# M0 acceptance check: no PLAINTEXT Kafka listener and no non-TLS Postgres access.
# Static part runs anywhere (CI); the live part runs only when the stack is up.
set -euo pipefail
cd "$(dirname "$0")/.."
fail=0

# Static: no PLAINTEXT protocol anywhere in deployment config (comments excluded).
if grep -rInE '^[^#]*\bPLAINTEXT\b' deploy --include='*.sh' --include='*.yml' --include='*.yaml' --include='*.properties'; then
  echo "FAIL: PLAINTEXT found in deploy config" >&2; fail=1
fi
# Static: Postgres must reject every non-TLS host connection.
grep -qE '^host\s+all\s+all\s+all\s+reject' deploy/postgres/pg_hba.conf \
  || { echo "FAIL: pg_hba.conf lacks the final 'host all all all reject' rule" >&2; fail=1; }

if docker compose -f deploy/docker-compose.yml ps --status running --services 2>/dev/null | grep -qx kafka; then
  # Live: the broker's own view of its listeners.
  protos=$(docker compose -f deploy/docker-compose.yml exec -T kafka \
           grep '^listener.security.protocol.map=' /tmp/kafka/server.properties)
  if grep -qw PLAINTEXT <<<"$protos"; then
    echo "FAIL: live broker has a PLAINTEXT listener: $protos" >&2; fail=1
  fi
  # Live: a plaintext TCP client must not get a Kafka API response on any listener.
  for port in 9092 9093 9094; do
    # The client retries forever against a TLS port, so a timeout counts as "refused".
    if docker compose -f deploy/docker-compose.yml exec -T kafka \
         timeout 20 /opt/kafka/bin/kafka-broker-api-versions.sh --bootstrap-server "localhost:$port" \
         >/dev/null 2>&1 </dev/null; then
      echo "FAIL: port $port answered a PLAINTEXT client" >&2; fail=1
    fi
  done
fi
if docker compose -f deploy/docker-compose.yml ps --status running --services 2>/dev/null | grep -qx postgres; then
  # Live: a non-TLS login with valid credentials must be refused by pg_hba.
  if docker compose -f deploy/docker-compose.yml exec -T postgres bash -c \
       'PGPASSWORD="$ORDER_DB_APP_PASSWORD" psql "host=127.0.0.1 dbname=orders_db user=order_app sslmode=disable" -c "select 1"' >/dev/null 2>&1; then
    echo "FAIL: Postgres accepted a non-TLS connection" >&2; fail=1
  fi
  docker compose -f deploy/docker-compose.yml exec -T postgres bash -c \
       'PGPASSWORD="$ORDER_DB_APP_PASSWORD" psql "host=127.0.0.1 dbname=orders_db user=order_app sslmode=require" -tAc "select ssl from pg_stat_ssl where pid = pg_backend_pid()"' \
    | grep -qx t || { echo "FAIL: TLS login to Postgres did not work" >&2; fail=1; }
fi

[[ $fail -eq 0 ]] && echo "OK: no PLAINTEXT listeners; Postgres is TLS-only."
exit $fail
