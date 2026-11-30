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
    [[ -n "$value" && "$value" != * || { echo "Invalid or missing $1 in $config" >&2; return 1; }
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
source_agent="${SW_AGENT_HOME:-$PWD/.agent/$version/skywalking-agent}"
[[ -d "$source_agent" ]] || fail "Agent not found: $source_agent. Build first or set SW_AGENT_HOME."
source_agent="$(cd "$source_agent" && pwd -P)"
[[ -f "$source_agent/skywalking-agent.jar" && -f "$source_agent/config/agent.config" && -d "$source_agent/plugins" ]] || fail "Incomplete Agent distribution: $source_agent"
shopt -s nullglob
threadpool=("$source_agent/bootstrap-plugins/"apm-jdk-threadpool-plugin-*.jar)
[[ ${#threadpool[@]} -eq 1 ]] || fail "Expected one official JDK threadpool plugin in $source_agent/bootstrap-plugins"
jars=()
for module in spring-event threadpool-monitor; do
    matches=(plugins/"$module"/target/"$module"-plugin-*-agent-"$version".jar)
    [[ ${#matches[@]} -eq 1 && -f "${matches[0]}" ]] || fail "Expected one $module plugin for Agent $version. Run bash scripts/build.sh with the matching SW_AGENT_VERSION."
    jars+=("${matches[0]}")
done
# Refresh the disposable copy on every launch; never modify the source Agent.
agent="$PWD/demo/target/agent"
case "$source_agent/" in "$agent/"*) fail "SW_AGENT_HOME must not point to the disposable Demo Agent." ;; esac
rm -rf -- "$agent"
mkdir -p "$agent"
cp -a "$source_agent/." "$agent/"
bash scripts/append-config.sh "$agent/config/agent.config"
cp "${threadpool[0]}" "$agent/plugins/"
rm -f "$agent/plugins/"spring-event-plugin-*-agent-*.jar "$agent/plugins/"threadpool-monitor-plugin-*-agent-*.jar
cp "${jars[@]}" "$agent/plugins/"
echo "Demo: $SW_AGENT_NAME -> $SW_AGENT_COLLECTOR_BACKEND_SERVICES (Agent $version, prebuilt Demo, log-report=$log_report)"
exec java "-javaagent:$agent/skywalking-agent.jar" -jar "$demo_jar" "$@"
\n'* ]] || { echo "Invalid or missing $1 in $config" >&2; return 1; }
    printf '%s' "$value"
}
export SW_AGENT_COLLECTOR_BACKEND_SERVICES="${SW_AGENT_COLLECTOR_BACKEND_SERVICES:-$(scalar oap)}"
export SW_AGENT_NAME="${SW_AGENT_NAME:-$(scalar service)}"
export SW_AGENT_SPAN_LIMIT="${SW_AGENT_SPAN_LIMIT:-$(scalar span-limit)}"
export SW_AGENT_SAMPLE="${SW_AGENT_SAMPLE:-$(scalar sample)}"
[[ "$SW_AGENT_SPAN_LIMIT" =~ ^[1-9][0-9]*$ && "$SW_AGENT_SAMPLE" =~ ^(-1|[0-9]+)$ ]] || { echo "Invalid sampling settings" >&2; exit 1; }
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid Agent version: $version" >&2; exit 1; }
fail() { echo "$*" >&2; exit 1; }
demo_jar="$PWD/demo/target/extension-demo.jar"
[[ -f "$demo_jar" ]] || fail "Demo JAR not found. Run bash scripts/build.sh first."
source_agent="${SW_AGENT_HOME:-$PWD/.agent/$version/skywalking-agent}"
[[ -d "$source_agent" ]] || fail "Agent not found: $source_agent. Build first or set SW_AGENT_HOME."
source_agent="$(cd "$source_agent" && pwd -P)"
[[ -f "$source_agent/skywalking-agent.jar" && -f "$source_agent/config/agent.config" && -d "$source_agent/plugins" ]] || fail "Incomplete Agent distribution: $source_agent"
shopt -s nullglob
threadpool=("$source_agent/bootstrap-plugins/"apm-jdk-threadpool-plugin-*.jar)
[[ ${#threadpool[@]} -eq 1 ]] || fail "Expected one official JDK threadpool plugin in $source_agent/bootstrap-plugins"
jars=()
for module in spring-event threadpool-monitor; do
    matches=(plugins/"$module"/target/"$module"-plugin-*-agent-"$version".jar)
    [[ ${#matches[@]} -eq 1 && -f "${matches[0]}" ]] || fail "Expected one $module plugin for Agent $version. Run bash scripts/build.sh with the matching SW_AGENT_VERSION."
    jars+=("${matches[0]}")
done
# Refresh the disposable copy on every launch; never modify the source Agent.
agent="$PWD/demo/target/agent"
case "$source_agent/" in "$agent/"*) fail "SW_AGENT_HOME must not point to the disposable Demo Agent." ;; esac
rm -rf -- "$agent"
mkdir -p "$agent"
cp -a "$source_agent/." "$agent/"
bash scripts/append-config.sh "$agent/config/agent.config"
cp "${threadpool[0]}" "$agent/plugins/"
rm -f "$agent/plugins/"spring-event-plugin-*-agent-*.jar "$agent/plugins/"threadpool-monitor-plugin-*-agent-*.jar
cp "${jars[@]}" "$agent/plugins/"
echo "Demo: $SW_AGENT_NAME -> $SW_AGENT_COLLECTOR_BACKEND_SERVICES (Agent $version, prebuilt Demo)"
exec java "-javaagent:$agent/skywalking-agent.jar" -jar "$demo_jar" "$@"
