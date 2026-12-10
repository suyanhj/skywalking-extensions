#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
image="${1:?usage: smoke-image.sh IMAGE}"
here="$(cd "$(dirname "$0")" && pwd)"
source "$here/versions.env"
revision="$(git -C "$here" rev-parse HEAD)"
[[ "$(docker inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image")" == "$revision" ]]
[[ "$(docker inspect --format '{{index .Config.Labels "io.github.suyanhj.horizon.upstream"}}' "$image")" == "$HORIZON_COMMIT" ]]
# Test the real packaged runtime, with no OAP and no configured account.
# Readonly is also required for Horizon against OAP 10.x.
cid="$(docker run -d -p 127.0.0.1::8081 -e HORIZON_TEMPLATES_MODE=readonly -e HORIZON_OAP_QUERY_URL=http://127.0.0.1:1 "$image")"
cleanup() { docker logs --tail 100 "$cid" || true; docker rm -fv "$cid" >/dev/null || true; }
trap cleanup EXIT
port="$(docker port "$cid" 8081/tcp | head -n1 | awk -F: '{print $NF}')"
base="http://127.0.0.1:$port"
ready=false
for ((i=0;i<45;i++)); do
  if curl -fsS --max-time 2 "$base/api/health" | grep -q '"status":"ok"'; then ready=true; break; fi
  [[ "$(docker inspect -f '{{.State.Running}}' "$cid")" == true ]] || break
  sleep 2
done
$ready
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"; cleanup' EXIT
curl -fsS "$base/" > "$tmp/root"
curl -fsS "$base/layer/general/http-traces?trace=fixture" > "$tmp/http-traces"
curl -fsS "$base/layer/general/outbound-traces" > "$tmp/outbound-traces"
curl -fsS "$base/operate/trace-inspect" > "$tmp/original-traces"
cmp "$tmp/root" "$tmp/http-traces"
cmp "$tmp/root" "$tmp/original-traces"
cmp "$tmp/root" "$tmp/outbound-traces"
# Verify the extension is in the packaged JS, not just the source worktree.
docker exec "$cid" sh -c "grep -rl 'HTTP 慢请求' /app/static/assets | grep -q ."
docker exec "$cid" sh -c "grep -rl '出站请求分析' /app/static/assets | grep -q ."
code="$(curl -sS -o "$tmp/denied" -w '%{http_code}' -H 'Content-Type: application/json' -d '{"layer":"GENERAL","service":"fixture"}' "$base/api/events")"
[[ "$code" == 401 || "$code" == 403 ]]
echo "Packaged runtime, SPA fallback and unauthenticated event denial passed (no OAP)."
