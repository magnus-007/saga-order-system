#!/usr/bin/env bash
# One command to a healthy local stack: secrets, dev certificates, containers, Kafka ACLs.
set -euo pipefail
cd "$(dirname "$0")"
scripts/init-env.sh
scripts/gen-dev-certs.sh
docker compose --env-file .env up -d --build --wait --wait-timeout 600
# kafka-init is a one-shot job. The services wait for it to complete successfully, so a
# healthy stack implies it exited 0; check explicitly anyway for a clear error message.
# (Reads the container's exit code directly: `docker compose wait` is not reliable for an
# already-exited container across Compose versions.)
init_id=$(docker compose --env-file .env ps -a -q kafka-init)
[[ -n "$init_id" && "$(docker inspect -f '{{.State.Status}} {{.State.ExitCode}}' "$init_id")" == "exited 0" ]] \
  || { docker compose --env-file .env logs kafka-init; echo "kafka-init failed" >&2; exit 1; }
../scripts/check-no-plaintext.sh
cat <<MSG

Stack is up:
  Orders API      https://localhost:8080   (trust deploy/certs/ca.crt)
  Inventory admin https://localhost:8082
  Payment admin   https://localhost:8083
  Keycloak  https://localhost:8443
  Kafka     localhost:9094           (SASL_SSL, SCRAM-SHA-512)
  Postgres  localhost:5432           (TLS required)
  Jaeger    http://localhost:16686
  Grafana   http://localhost:3000
  Prometheus http://localhost:9090
MSG
