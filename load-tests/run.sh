#!/usr/bin/env bash
# Runs the k6 load test against the local stack and records the results (spec section 13, M5).
#   load-tests/run.sh [peak orders per second, default 30]
# The services run with production settings and the rate limit lifted
# (deploy/docker-compose.load.yml), and are put back afterwards. k6 runs in a container on the Compose network, trusting the dev CA; the
# Keycloak passwords reach it as environment variables, never as arguments. Results land in
# load-tests/results/: k6's summary.json plus saga throughput and p95 duration from Prometheus.
set -euo pipefail
cd "$(dirname "$0")/.."
peak=${1:-30}
[[ "$peak" =~ ^[1-9][0-9]*$ ]] || { echo "peak rate must be a positive integer" >&2; exit 2; }
[[ -f deploy/.env ]] || { echo "deploy/.env missing; start the stack with deploy/up.sh first." >&2; exit 2; }
K6_IMAGE=grafana/k6:2.4.0@sha256:d41bb79cd8de5a7ad619b53570e3712633e8bff0937010a5c6c57a4747e7a276
compose() { docker compose --env-file deploy/.env -f deploy/docker-compose.yml "$@"; }

for var in KC_ADMIN1_PASSWORD KC_CUSTOMER1_PASSWORD KC_CUSTOMER2_PASSWORD; do
  export "$var=$(grep -E "^$var=" deploy/.env | cut -d= -f2-)"
done

# All three services on the production configuration (a test profile may be running), with only
# the rate limit lifted; put back to plain production settings afterwards.
services=(order-service inventory-service payment-service)
echo "Starting the services with production settings and the rate limit lifted..."
compose -f deploy/docker-compose.load.yml up -d --wait --wait-timeout 300 "${services[@]}" >/dev/null
trap 'echo "Restoring the services..."; compose up -d --wait --wait-timeout 300 "${services[@]}" >/dev/null' EXIT

mkdir -p load-tests/results
chmod 777 load-tests/results   # k6 runs as its own non-root user
start=$(date +%s)
docker run --rm --network saga_default --read-only --tmpfs /tmp \
  -e KC_ADMIN1_PASSWORD -e KC_CUSTOMER1_PASSWORD -e KC_CUSTOMER2_PASSWORD \
  -e PEAK_RATE="$peak" -e SSL_CERT_FILE=/certs/ca.crt \
  -v "$PWD/deploy/certs/ca.crt:/certs/ca.crt:ro" \
  -v "$PWD/load-tests:/scripts:ro" -v "$PWD/load-tests/results:/results" \
  "$K6_IMAGE" run --quiet /scripts/orders.js || k6_status=$?
end=$(date +%s)
rm -f load-tests/results/sagas.txt

# Let the last sagas finish (default 30 s steps), then read saga throughput from Prometheus.
echo "Waiting for in-flight sagas to finish..."
for _ in $(seq 1 60); do
  n=$(curl -s 'http://localhost:9090/api/v1/query?query=max(saga_in_flight)' | sed -E 's/.*"value":\[[^,]*,"([^"]*)".*/\1/')
  [[ "$n" == "0" ]] && break
  sleep 5
done
window=$(( $(date +%s) - start ))
q() { curl -s --get 'http://localhost:9090/api/v1/query' --data-urlencode "query=$1" | sed -E 's/.*"value":\[[^,]*,"([^"]*)".*/\1/'; }
{
  echo "run_started=$(date -u -r "$start" +%Y-%m-%dT%H:%M:%SZ 2>/dev/null || date -u -d "@$start" +%Y-%m-%dT%H:%M:%SZ)"
  echo "placing_seconds=$((end - start))"
  echo "sagas_confirmed=$(q "sum(increase(saga_completed_total[${window}s]))")"
  echo "sagas_cancelled=$(q "sum(increase(saga_compensated_total[${window}s]))")"
  echo "saga_p95_seconds=$(q "histogram_quantile(0.95, sum by (le) (increase(saga_duration_seconds_bucket[${window}s])))")"
  echo "max_outbox_lag_seconds=$(q "max(max_over_time(outbox_publish_lag_seconds[${window}s]))")"
  echo "dlq_messages=$(q "sum(increase(dlq_messages_total[${window}s])) or vector(0)")"
} | tee load-tests/results/sagas.txt
exit "${k6_status:-0}"
