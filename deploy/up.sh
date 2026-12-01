#!/usr/bin/env bash
# One command to a healthy local stack: secrets, dev certificates, containers, Kafka ACLs.
set -euo pipefail
cd "$(dirname "$0")"
scripts/init-env.sh
scripts/gen-dev-certs.sh
docker compose --env-file .env up -d --build --wait --wait-timeout 600
# kafka-init is a one-shot job; --wait does not cover containers that exit, so check it.
docker compose --env-file .env wait kafka-init >/dev/null
[[ "$(docker inspect -f '{{.State.ExitCode}}' saga-kafka-init-1)" == "0" ]] \
  || { docker compose logs kafka-init; echo "kafka-init failed" >&2; exit 1; }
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
