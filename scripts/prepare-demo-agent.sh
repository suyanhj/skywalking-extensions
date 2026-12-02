#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Prepare an isolated Agent for the Demo launcher. Call with a disposable directory.
prepare_demo_agent() (
    set -euo pipefail
    cd "$(dirname "${BASH_SOURCE[0]}")/.."
    agent="$1"
    version="${SW_AGENT_VERSION:-$(sed -n 's/.*<skywalking.version>\(.*\)<\/skywalking.version>.*/\1/p' pom.xml)}"
    fail() { echo "$*" >&2; exit 1; }
    [[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || fail "Invalid Agent version: $version"
    source_agent="${SW_AGENT_HOME:-$PWD/.agent/$version/skywalking-agent}"
    [[ -d "$source_agent" ]] || fail "Agent not found: $source_agent. Build first or set SW_AGENT_HOME."
    source_agent="$(cd "$source_agent" && pwd -P)"
    [[ -f "$source_agent/skywalking-agent.jar" && -f "$source_agent/config/agent.config" && -d "$source_agent/plugins" ]] || fail "Incomplete Agent distribution: $source_agent"
    shopt -s nullglob
    threadpool=("$source_agent/bootstrap-plugins/"apm-jdk-threadpool-plugin-*.jar)
    [[ ${#threadpool[@]} -eq 1 ]] || fail "Expected one official JDK threadpool plugin in $source_agent/bootstrap-plugins"
    jars=()
    for module in spring-event spring-event-5.0-5.2 spring-event-5.3-plus threadpool-monitor; do
        matches=(plugins/"$module"/target/"$module"-plugin-*-agent-"$version".jar)
        [[ ${#matches[@]} -eq 1 && -f "${matches[0]}" ]] || fail "Expected one $module plugin for Agent $version. Run bash scripts/build.sh with the matching SW_AGENT_VERSION."
        jars+=("${matches[0]}")
    done
    # Refresh the disposable copy on every launch; never modify the source Agent.
    case "$source_agent/" in "$agent/"*) fail "SW_AGENT_HOME must not point to the disposable Demo Agent." ;; esac
    rm -rf -- "$agent"
    mkdir -p "$agent"
    cp -a "$source_agent/." "$agent/"
    bash scripts/append-config.sh "$agent/config/agent.config"
    cp "${threadpool[0]}" "$agent/plugins/"
    rm -f "$agent/plugins/"spring-event*-plugin-*-agent-*.jar "$agent/plugins/"threadpool-monitor-plugin-*-agent-*.jar
    cp "${jars[@]}" "$agent/plugins/"
)
