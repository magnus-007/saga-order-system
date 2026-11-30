#!/usr/bin/env bash
# Postgres refuses a private key that other users can read, and the bind-mounted key is
# owned by the host user. Copy it into place with the ownership Postgres expects, then
# hand over to the image's normal entrypoint.
set -euo pipefail
install -d -o postgres -g postgres -m 700 /run/postgres-tls
install -o postgres -g postgres -m 600 /certs/postgres.key /run/postgres-tls/server.key
install -o postgres -g postgres -m 644 /certs/postgres.crt /run/postgres-tls/server.crt
install -o postgres -g postgres -m 644 /certs/ca.crt       /run/postgres-tls/ca.crt

exec docker-entrypoint.sh postgres \
  -c ssl=on \
  -c ssl_min_protocol_version=TLSv1.3 \
  -c ssl_cert_file=/run/postgres-tls/server.crt \
  -c ssl_key_file=/run/postgres-tls/server.key \
  -c ssl_ca_file=/run/postgres-tls/ca.crt \
  -c password_encryption=scram-sha-256 \
  -c hba_file=/etc/postgresql/pg_hba.conf \
  -c log_connections=on
