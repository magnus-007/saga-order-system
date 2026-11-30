#!/usr/bin/env bash
# Creates deploy/.env with a fresh random value for every secret in .env.example.
# Refuses to overwrite an existing .env so real values are never lost.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ -f .env ]]; then
  echo "deploy/.env already exists; leaving it unchanged." >&2
  exit 0
fi

umask 077
while IFS= read -r line; do
  if [[ "$line" =~ ^([A-Z0-9_]+)=$ ]]; then
    # 24 random bytes, base64url without padding: safe in URLs, JAAS strings and SQL literals.
    printf '%s=%s\n' "${BASH_REMATCH[1]}" "$(openssl rand -base64 24 | tr '+/' '-_' | tr -d '=')"
  else
    printf '%s\n' "$line"
  fi
done < .env.example > .env
echo "Wrote deploy/.env (mode 600)."
