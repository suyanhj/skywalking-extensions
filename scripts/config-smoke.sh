#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
config="$temp/agent.config"
# Existing disabled switch is preserved; comments are not active properties.
printf '%s\n' 'agent.service_name=demo' '  plugin.springevent.active = false' '# plugin.springthreadpool.active=false' 'plugin.springthreadpool.max_pools=5' > "$config"
bash scripts/append-config.sh "$config"
grep -qx '  plugin.springevent.active = false' "$config"
! grep -q '^plugin.springevent.trace_publish=' "$config" || exit 1
grep -qx 'plugin.springthreadpool.max_pools=5' "$config"
[[ $(grep -c '^plugin.springthreadpool.max_pools=' "$config") == 1 ]]
[[ $(grep -c '^plugin.springthreadpool.active=' "$config") == 1 ]]
grep -q '^plugin.springthreadpool.include_names=' "$config"
cp "$config" "$temp/first"
bash scripts/append-config.sh "$config"
cmp "$config" "$temp/first"
# Empty configuration must receive both groups, exactly once.
: > "$config"
bash scripts/append-config.sh "$config"
grep -q '^plugin.springevent.active=' "$config"
grep -q '^plugin.springevent.trace_transactional_dispatch=' "$config"
grep -q '^plugin.springevent.trace_only_active=' "$config"
grep -q '^plugin.springthreadpool.active=' "$config"
cp "$config" "$temp/first"
bash scripts/append-config.sh "$config"
cmp "$config" "$temp/first"
echo "Configuration append checks passed"
