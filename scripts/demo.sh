#!/usr/bin/env bash
# One-command demo (spec section 13, M6): bring the stack up, place three orders that end three
# different ways, show each saga's steps, then prove nothing leaked with the invariant checker.
#   scripts/demo.sh
# Needs Java 21, Maven, Docker with Compose v2, OpenSSL 3 and curl (see the README).
set -euo pipefail
cd "$(dirname "$0")/.."

bold() { printf '\n\033[1m%s\033[0m\n' "$*"; }
field() { sed -nE "s/.*\"$1\":\"?([^\",}]*)\"?.*/\1/p" <<<"$2" | head -1 | grep -vx null || true; }
secret() { grep -E "^$1=" deploy/.env | cut -d= -f2-; }
CA=deploy/certs/ca.crt

bold "1/5  Starting the stack (secrets, certificates, images, Kafka ACLs) ..."
deploy/up.sh >/tmp/saga-demo-up.log 2>&1 || { tail -40 /tmp/saga-demo-up.log; exit 1; }
echo "Stack is up (log: /tmp/saga-demo-up.log)."

token() { # user password-variable [scope]
  local res
  res=$(curl -sS --cacert "$CA" https://localhost:8443/realms/saga/protocol/openid-connect/token \
    -d grant_type=password -d client_id=demo-cli -d "username=$1" \
    --data-urlencode "password=$(secret "$2")" ${3:+-d "scope=$3"})
  field access_token "$res"
}
api() { # method url token [json] [extra curl args...]
  local m=$1 u=$2 t=$3 body=${4:-}; shift 4 2>/dev/null || shift $#
  curl -sS --cacert "$CA" -X "$m" "$u" -H "Authorization: Bearer $t" \
    ${body:+-H "Content-Type: application/json" --data "$body"} "$@"
}

bold "2/5  Setting up the catalog and stock as admin1 ..."
ADMIN=$(token admin1 KC_ADMIN1_PASSWORD)
CUSTOMER=$(token customer1 KC_CUSTOMER1_PASSWORD orders:write)
run=$(date +%s)
BOOK="DEMO-BOOK-$run"; PEN="DEMO-PEN-$run"
api PUT "https://localhost:8080/admin/v1/catalog/$BOOK" "$ADMIN" '{"unitPriceMinor":49900,"currency":"INR","active":true}' >/dev/null
api PUT "https://localhost:8080/admin/v1/catalog/$PEN" "$ADMIN" '{"unitPriceMinor":1500,"currency":"INR","active":true}' >/dev/null
api PUT "https://localhost:8082/admin/v1/stock/$BOOK" "$ADMIN" '{"onHand":5}' >/dev/null
api PUT "https://localhost:8082/admin/v1/stock/$PEN" "$ADMIN" '{"onHand":0}' >/dev/null
echo "$BOOK: price 499.00 INR, 5 in stock.   $PEN: price 15.00 INR, out of stock."

place() { # label sku quantity token
  local res id
  res=$(api POST https://localhost:8080/api/v1/orders "$CUSTOMER" \
    "{\"currency\":\"INR\",\"paymentToken\":\"$4\",\"items\":[{\"sku\":\"$2\",\"quantity\":$3}]}" \
    -H "Idempotency-Key: $(uuidgen 2>/dev/null || cat /proc/sys/kernel/random/uuid)")
  id=$(field orderId "$res")
  [[ -n "$id" ]] || { echo "Placing '$1' failed: $res" >&2; exit 1; }
  echo "$id"
}

bold "3/5  Placing three orders as customer1 (each starts a saga) ..."
OK=$(place "happy path" "$BOOK" 2 tok_ok)
DECLINED=$(place "card declined" "$BOOK" 1 tok_decline)
NO_STOCK=$(place "out of stock" "$PEN" 1 tok_ok)
printf '  %-30s %s\n' "2 x $BOOK, card ok" "$OK" "1 x $BOOK, card declined" "$DECLINED" "1 x $PEN, card ok" "$NO_STOCK"

bold "4/5  Following the sagas ..."
for id in "$OK" "$DECLINED" "$NO_STOCK"; do
  for _ in $(seq 1 180); do  # a busy stack can take a while; an idle one answers in about a second
    order=$(api GET "https://localhost:8080/api/v1/orders/$id" "$CUSTOMER")
    [[ "$(field status "$order")" != PENDING ]] && break
    sleep 1
  done
  saga=$(api GET "https://localhost:8080/admin/v1/sagas/$id" "$ADMIN")
  reason=$(field cancelReason "$order")
  printf '\n  Order %s: %s%s\n' "$id" "$(field status "$order")" "${reason:+ ($reason)}"
  grep -oE '"toState":"[A-Z_]+"|"note":"[^"]*"' <<<"$saga" | sed -E 's/"toState":"([A-Z_]+)"/    -> \1/; s/"note":"([^"]*)"/       (\1)/'
done
stock=$(api GET "https://localhost:8082/admin/v1/stock/$BOOK" "$ADMIN")
echo
echo "  $BOOK stock now: on hand $(field onHand "$stock"), reserved $(field reserved "$stock") (2 sold, the declined order's unit released)"
pay=$(api GET "https://localhost:8083/admin/v1/payments/$DECLINED" "$ADMIN")
echo "  Payment for the declined order: $(field status "$pay")"

bold "5/5  Checking the cross-service invariants as read-only database users ..."
scripts/check-invariants.sh

bold "Explore"
cat <<MSG
  Traces (one per saga, across all three services)  http://localhost:16686
  Dashboard "Saga overview" (user admin, password GRAFANA_ADMIN_PASSWORD in deploy/.env)  http://localhost:3000
  Failure scenarios       mvn -q -DskipTests install && mvn -Pe2e -pl chaos-tests verify
  10,000-order chaos run  mvn -Pchaos -pl chaos-tests verify
  Load test               load-tests/run.sh 30
  Stop                    docker compose -f deploy/docker-compose.yml down -v
MSG
