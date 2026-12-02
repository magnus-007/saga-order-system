#!/usr/bin/env bash
# Generates a throwaway development CA plus server certificates for Kafka, Postgres,
# Keycloak and the three services into deploy/certs (gitignored). Rerunning issues only the
# certificates that are missing or whose names (SANs) changed; --force replaces everything,
# including the CA.
set -euo pipefail
# LibreSSL (macOS /usr/bin/openssl) lacks -jdktrust; OpenSSL 3 or newer is required.
openssl version | grep -qE "^OpenSSL ([3-9]|[1-9][0-9])\." || { echo "Needs OpenSSL 3+ on PATH (brew install openssl)." >&2; exit 1; }
cd "$(dirname "$0")/.."

OUT=certs
DAYS=825
[[ -f .env ]] || { echo "deploy/.env missing; run deploy/scripts/init-env.sh first." >&2; exit 1; }
STORE_PASS=$(grep -E '^TLS_STORE_PASSWORD=' .env | cut -d= -f2-)
[[ -n "$STORE_PASS" ]] || { echo "TLS_STORE_PASSWORD is empty in deploy/.env" >&2; exit 1; }

if [[ "${1:-}" == "--force" ]]; then rm -rf "$OUT"; fi
mkdir -p "$OUT" && cd "$OUT"

if [[ ! -f ca.crt ]]; then
  openssl req -x509 -new -nodes -newkey rsa:4096 -sha256 -days "$DAYS" \
    -keyout ca.key -out ca.crt -subj "/CN=saga-order-system dev CA" 2>/dev/null
fi

# Subject is CN only so the Kafka SSL principal is exactly "User:CN=<name>".
issue() {
  local name=$1 sans=$2
  if [[ -f "$name.crt" ]]; then
    local want have
    want=$(tr ',' '\n' <<<"$sans" | sed 's/^IP:/IPAddress:/' | sort | paste -sd, -)
    have=$(openssl x509 -in "$name.crt" -noout -ext subjectAltName | tail -n +2 | tr -d ' ' | tr ',' '\n' | sort | paste -sd, -)
    [[ "$want" == "$have" ]] && return 0
    echo "Reissuing $name.crt: names changed to $sans (restart its container to load it)." >&2
  fi
  openssl req -new -nodes -newkey rsa:2048 -keyout "$name.key" -out "$name.csr" -subj "/CN=$name" 2>/dev/null
  cat > "$name.ext" <<EXT
basicConstraints=CA:FALSE
keyUsage=digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth,clientAuth
subjectAltName=$sans
EXT
  openssl x509 -req -in "$name.csr" -CA ca.crt -CAkey ca.key -CAcreateserial \
    -out "$name.crt" -days "$DAYS" -sha256 -extfile "$name.ext" 2>/dev/null
  rm -f "$name.csr" "$name.ext"
}

issue kafka    "DNS:kafka,DNS:localhost,IP:127.0.0.1"
# postgres-proxy is Toxiproxy in the end-to-end test profile (failure-matrix row 9). TLS
# passes through it untouched, so clients verify Postgres's own certificate under that name.
issue postgres "DNS:postgres,DNS:postgres-proxy,DNS:localhost,IP:127.0.0.1"
issue keycloak "DNS:keycloak,DNS:localhost,IP:127.0.0.1"
# Services serve HTTPS on their API and management ports (ADR-0006, ADR-0009).
for svc in order-service inventory-service payment-service; do
  issue "$svc" "DNS:$svc,DNS:localhost,IP:127.0.0.1"
done

# Kafka and the JVM services read PKCS12 stores.
[[ -f kafka.p12 ]] || openssl pkcs12 -export -name kafka -in kafka.crt -inkey kafka.key -certfile ca.crt \
  -out kafka.p12 -passout "pass:$STORE_PASS"
# -jdktrust marks the CA as a trusted entry for Java, so no JDK keytool is needed (OpenSSL 3+).
[[ -f truststore.p12 ]] || openssl pkcs12 -export -nokeys -name dev-ca -in ca.crt -jdktrust anyExtendedKeyUsage \
  -out truststore.p12 -passout "pass:$STORE_PASS"

# Containers run as non-root users that differ from the host user; the CA key never leaves here.
chmod 644 ./*.key kafka.p12 truststore.p12 ./*.crt
chmod 600 ca.key
echo "Dev certificates written to deploy/certs (trust deploy/certs/ca.crt in clients)."
