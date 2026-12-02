#!/usr/bin/env bash
# Checks the five cross-service invariants (spec section 12) against the running stack, as the
# read-only database users. Passwords are read from deploy/.env into the environment, never
# passed as arguments. Exit status: 0 all hold, 1 violations, 2 could not check.
#   scripts/check-invariants.sh [--stuck-after=PT10M] [--max-listed=20]
set -euo pipefail
cd "$(dirname "$0")/.."
[[ -f deploy/.env ]] || { echo "deploy/.env missing; start the stack with deploy/up.sh first." >&2; exit 2; }

jar=$(ls invariant-checker/target/invariant-checker-*-exec.jar 2>/dev/null | head -1 || true)
if [[ -z "$jar" ]]; then
  mvn -B -q -pl invariant-checker -am package -DskipTests >&2
  jar=$(ls invariant-checker/target/invariant-checker-*-exec.jar | head -1)
fi

java_bin=java
[[ -n "${JAVA_HOME:-}" ]] && java_bin="$JAVA_HOME/bin/java"

# Only the three read-only passwords reach the checker, not every secret in .env.
for var in ORDER_DB_READER_PASSWORD INVENTORY_DB_READER_PASSWORD PAYMENT_DB_READER_PASSWORD; do
  export "$var=$(grep -E "^$var=" deploy/.env | cut -d= -f2-)"
done
INVARIANTS_CA_CERT="$PWD/deploy/certs/ca.crt" exec "$java_bin" -jar "$jar" "$@"
