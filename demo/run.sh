#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
version="${SW_AGENT_VERSION:-$(sed -n 's/.*<skywalking.version>\(.*\)<\/skywalking.version>.*/\1/p' pom.xml)}"
boot="${DEMO_BOOT:-2.3}"
if [[ "${1:-}" == --boot=* ]]; then
    boot="${1#--boot=}"
    shift
fi
case "$boot" in
    2.3|2.7|3.5) ;;
    *) echo "Supported --boot values: 2.3, 2.7, 3.5" >&2; exit 1 ;;
esac
config="${DEMO_AGENT_CONFIG:-demo/agent.yml}"
# This file intentionally supports only flat, single-line scalar values.
scalar() {
    local value
    value="$(awk -v key="$1" '$0 ~ "^"key":[[:space:]]*" {sub("^[^:]+:[[:space:]]*", ""); print}' "$config")"
    if [[ "$value" == \"*\" ]]; then value="${value:1:${#value}-2}"; fi
    [[ -n "$value" && "$value" != *$'\n'* ]] || { echo "Invalid or missing $1 in $config" >&2; return 1; }
    printf '%s' "$value"
}
export SW_AGENT_COLLECTOR_BACKEND_SERVICES="${SW_AGENT_COLLECTOR_BACKEND_SERVICES:-$(scalar oap)}"
export SW_AGENT_NAME="${SW_AGENT_NAME:-$(scalar service)}"
export SW_AGENT_SPAN_LIMIT="${SW_AGENT_SPAN_LIMIT:-$(scalar span-limit)}"
export SW_AGENT_SAMPLE="${SW_AGENT_SAMPLE:-$(scalar sample)}"
[[ "$SW_AGENT_SPAN_LIMIT" =~ ^[1-9][0-9]*$ && "$SW_AGENT_SAMPLE" =~ ^(-1|[0-9]+)$ ]] || { echo "Invalid sampling settings" >&2; exit 1; }
bash scripts/build.sh -P"boot-$boot"
source_agent="${SW_AGENT_HOME:-$PWD/.agent/$version/skywalking-agent}"
# Disposable copy: never modify the official Agent installation.
agent="$PWD/demo/target/agent"
mkdir -p "$agent"
cp -a "$source_agent/." "$agent/"
cat config/agent.config >> "$agent/config/agent.config"
cp "$agent/bootstrap-plugins/"apm-jdk-threadpool-plugin-*.jar "$agent/plugins/"
for module in spring-event threadpool-monitor; do
    if [[ -d "plugins/$module/target" ]]; then
        for jar in plugins/"$module"/target/"$module"-plugin-*-agent-"$version".jar; do
            [[ -f "$jar" ]] && cp "$jar" "$agent/plugins/" || true
        done
    fi
done
echo "Demo: $SW_AGENT_NAME -> $SW_AGENT_COLLECTOR_BACKEND_SERVICES (Agent $version, Boot $boot)"
exec java "-javaagent:$agent/skywalking-agent.jar" -jar demo/target/extension-demo.jar "$@"
