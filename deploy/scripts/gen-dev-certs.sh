#!/usr/bin/env bash
# Generates a throwaway development CA plus server certificates for Kafka, Postgres and
# Keycloak into deploy/certs (gitignored). Rerun with --force to replace them.
set -euo pipefail
# LibreSSL (macOS /usr/bin/openssl) lacks -jdktrust; OpenSSL 3 or newer is required.
openssl version | grep -qE "^OpenSSL ([3-9]|[1-9][0-9])\." || { echo "Needs OpenSSL 3+ on PATH (brew install openssl)." >&2; exit 1; }
cd "$(dirname "$0")/.."

OUT=certs
DAYS=825
if [[ -f "$OUT/ca.crt" && "${1:-}" != "--force" ]]; then
  echo "deploy/certs already exists; pass --force to regenerate." >&2
  exit 0
fi
[[ -f .env ]] || { echo "deploy/.env missing; run deploy/scripts/init-env.sh first." >&2; exit 1; }
STORE_PASS=$(grep -E '^TLS_STORE_PASSWORD=' .env | cut -d= -f2-)
[[ -n "$STORE_PASS" ]] || { echo "TLS_STORE_PASSWORD is empty in deploy/.env" >&2; exit 1; }

rm -rf "$OUT" && mkdir -p "$OUT" && cd "$OUT"

openssl req -x509 -new -nodes -newkey rsa:4096 -sha256 -days "$DAYS" \
  -keyout ca.key -out ca.crt -subj "/CN=saga-order-system dev CA" 2>/dev/null

# Subject is CN only so the Kafka SSL principal is exactly "User:CN=<name>".
issue() {
  local name=$1 sans=$2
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
issue postgres "DNS:postgres,DNS:localhost,IP:127.0.0.1"
issue keycloak "DNS:keycloak,DNS:localhost,IP:127.0.0.1"

# Kafka and the JVM services read PKCS12 stores.
openssl pkcs12 -export -name kafka -in kafka.crt -inkey kafka.key -certfile ca.crt \
  -out kafka.p12 -passout "pass:$STORE_PASS"
# -jdktrust marks the CA as a trusted entry for Java, so no JDK keytool is needed (OpenSSL 3+).
openssl pkcs12 -export -nokeys -name dev-ca -in ca.crt -jdktrust anyExtendedKeyUsage \
  -out truststore.p12 -passout "pass:$STORE_PASS"

# Containers run as non-root users that differ from the host user; the CA key never leaves here.
chmod 600 ca.key
chmod 644 kafka.key postgres.key keycloak.key kafka.p12 truststore.p12 ./*.crt
echo "Dev certificates written to deploy/certs (trust deploy/certs/ca.crt in clients)."
