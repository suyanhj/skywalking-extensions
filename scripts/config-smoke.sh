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
# Generated properties override only their own keys in the disposable copy.
agent="$temp/agent"
generated="$temp/generated"
mkdir -p "$agent/config" "$agent/plugins" "$agent/optional-plugins" "$generated"
printf '%s\n' 'agent.service_name=demo' '# plugin.springannotation.classname_match_regex=comment' \
    '  plugin.springannotation.classname_match_regex = old' \
    'plugin.springannotation.classname_match_regex=duplicate' > "$agent/config/agent.config"
printf '%s\n' 'apm-spring-annotation-plugin' 'apm-customize-enhance-plugin' > "$generated/plugins.list"
touch "$agent/optional-plugins/apm-spring-annotation-plugin-test.jar" "$agent/optional-plugins/apm-customize-enhance-plugin-test.jar"
printf '%s\n' 'plugin.springannotation.classname_match_regex=^(?:\\Qexample.Service\\E)$' \
    'plugin.customize.enhance_file=/tmp/example/customize_enhance.xml' > "$generated/agent.properties"
bash scripts/enable-enhance.sh "$agent" "$generated"
grep -Fxq 'agent.service_name=demo' "$agent/config/agent.config"
grep -Fxq '# plugin.springannotation.classname_match_regex=comment' "$agent/config/agent.config"
[[ $(grep -c '^plugin.springannotation.classname_match_regex=' "$agent/config/agent.config") == 1 ]]
! grep -qE ' = old|=duplicate' "$agent/config/agent.config" || exit 1
while IFS= read -r property; do grep -Fxq "$property" "$agent/config/agent.config"; done < "$generated/agent.properties"
test -f "$agent/plugins/apm-customize-enhance-plugin-test.jar"
test -f "$agent/plugins/apm-spring-annotation-plugin-test.jar"
echo "Configuration append checks passed"
