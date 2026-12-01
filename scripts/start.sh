#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
version="${SW_AGENT_VERSION:-$(sed -n 's/.*<skywalking.version>\(.*\)<\/skywalking.version>.*/\1/p' pom.xml)}"
config="${DEMO_AGENT_CONFIG:-demo/agent.yml}"
# This file intentionally supports only flat, single-line scalar values.
scalar() {
    local value
    value="$(awk -v key="$1" '$0 ~ "^"key":[[:space:]]*" {sub("^[^:]+:[[:space:]]*", ""); print}' "$config")"
    if [[ "$value" == \"*\" ]]; then value="${value:1:${#value}-2}"; fi
    if [[ -z "$value" && $# -eq 2 ]]; then value="$2"; fi
    [[ -n "$value" && "$value" != *$'\n'* ]] || { echo "Invalid or missing $1 in $config" >&2; return 1; }
    printf '%s' "$value"
}
export SW_AGENT_COLLECTOR_BACKEND_SERVICES="${SW_AGENT_COLLECTOR_BACKEND_SERVICES:-$(scalar oap)}"
export SW_AGENT_NAME="${SW_AGENT_NAME:-$(scalar service)}"
export SW_AGENT_SPAN_LIMIT="${SW_AGENT_SPAN_LIMIT:-$(scalar span-limit)}"
export SW_AGENT_SAMPLE="${SW_AGENT_SAMPLE:-$(scalar sample)}"
[[ "$SW_AGENT_SPAN_LIMIT" =~ ^[1-9][0-9]*$ && "$SW_AGENT_SAMPLE" =~ ^(-1|[0-9]+)$ ]] || { echo "Invalid sampling settings" >&2; exit 1; }
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid Agent version: $version" >&2; exit 1; }
fail() { echo "$*" >&2; exit 1; }
log_report="${DEMO_LOG_REPORT:-$(scalar log-report true)}"
case "$log_report" in
    true) export LOGGING_CONFIG="${LOGGING_CONFIG:-classpath:logback-oap.xml}" ;;
    false) ;;
    *) fail "Invalid log-report: $log_report (expected true or false)" ;;
esac
demo_jar="$PWD/demo/target/extension-demo.jar"
[[ -f "$demo_jar" ]] || fail "Demo JAR not found. Run bash scripts/build.sh first."
agent="$PWD/demo/target/agent"
source scripts/prepare-demo-agent.sh
prepare_demo_agent "$agent"
enhance_args=()
enhance="${DEMO_ENHANCE:-$(scalar enhance false)}"
case "$enhance" in
    true)
        generated="$PWD/demo/target/enhance"
        bash scripts/generate-enhance.sh --jar "$demo_jar" --config "${DEMO_ENHANCE_CONFIG:-config/enhance.yml}" --output "$generated" --agent-home "$agent"
        bash scripts/enable-enhance.sh "$agent" "$generated"
        while IFS= read -r property; do
            [[ -n "$property" ]] || continue
            property="${property//\\\\/\\}"
            enhance_args+=("-Dskywalking.$property")
        done < "$generated/agent.properties"
        ;;
    false) ;;
    *) fail "Invalid enhance: $enhance (expected true or false)" ;;
esac
echo "Demo: $SW_AGENT_NAME -> $SW_AGENT_COLLECTOR_BACKEND_SERVICES (Agent $version, prebuilt Demo, log-report=$log_report)"
exec java "${enhance_args[@]}" "-javaagent:$agent/skywalking-agent.jar" -jar "$demo_jar" "$@"
