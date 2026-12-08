#!/usr/bin/env bash
# Requires Java 21, Maven, Docker, Node and Playwright Chromium. A local Playwright installation
# can be selected with PASSKEY_PLAYWRIGHT_MODULE and PASSKEY_CHROMIUM.
set -euo pipefail
root_dir="$(cd "$(dirname "$0")/.." && pwd)"
maven="$(command -v mvn || true)"
if [[ -z "$maven" ]]; then
  maven="$(find "$HOME/.m2/wrapper/dists" -path '*/bin/mvn' -type f -print -quit 2>/dev/null || true)"
fi
[[ -n "$maven" ]] || { echo 'Maven is required.' >&2; exit 1; }
pg="paaweb-passkey-audit-$$"
docker run --rm -d --name "$pg" -p 127.0.0.1::5432 \
  -e POSTGRES_USER=passkey_audit -e POSTGRES_DB=passkey_audit -e POSTGRES_PASSWORD=isolated_only postgres:15-alpine >/dev/null
trap 'docker rm -f "$pg" >/dev/null' EXIT
for attempt in $(seq 1 30); do
  if docker exec "$pg" pg_isready -q -U passkey_audit; then break; fi
  sleep 1
done
port="$(docker port "$pg" 5432/tcp | cut -d: -f2)"
cd "$root_dir/backend"
"$maven" -q -Dtest=PasskeyIntegrationTests -Dpasskey.audit=true \
  "-Dpasskey.jdbc=jdbc:postgresql://127.0.0.1:$port/passkey_audit" test
