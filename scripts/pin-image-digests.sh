#!/usr/bin/env bash
# Rewrites each "image: name:tag" in deploy/docker-compose.yml to "name:tag@sha256:..."
# using the digest of the image as pulled. Rerun after bumping a tag (ADR-0002).
set -euo pipefail
cd "$(dirname "$0")/../deploy"
for ref in $(grep -E '^\s+image:' docker-compose.yml | awk '{print $2}' | sed 's/@.*//' | sort -u); do
  docker pull -q "$ref" >/dev/null
  digest=$(docker image inspect -f '{{index .RepoDigests 0}}' "$ref" | sed 's/.*@//')
  # Replace "ref" or "ref@old" with "ref@digest"; ref contains / and : but no |.
  sed -i.bak -E "s|image: ${ref}(@sha256:[0-9a-f]+)?$|image: ${ref}@${digest}|" docker-compose.yml
  echo "$ref@$digest"
done
rm -f docker-compose.yml.bak
