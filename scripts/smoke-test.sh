#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
smoke_level=basic
if [[ $# -gt 1 || (${1:-} != "" && ${1:-} != --full) ]]; then
    echo "Usage: bash scripts/smoke-test.sh [--full]" >&2
    exit 2
fi
if [[ ${1:-} == --full ]]; then smoke_level=full; fi
echo "Agent smoke level: $smoke_level"
cd "$(dirname "$0")/.."
version="${SW_AGENT_VERSION:-$(sed -n 's/.*<skywalking.version>\(.*\)<\/skywalking.version>.*/\1/p' pom.xml)}"
profile="boot-${DEMO_BOOT:-2.3}"
framework_args=()
if [[ -n "${SPRING_VERSION:-}" ]]; then framework_args+=("-Dspring.version=$SPRING_VERSION"); fi
module="$PWD/plugins/spring-event"
source_agent="${SW_AGENT_HOME:-$PWD/.agent/$version/skywalking-agent}"
test -f "$source_agent/skywalking-agent.jar"
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
agent="$temp/agent"
# Smoke tests and the launcher use the exact same version-aligned artifact selection.
source scripts/prepare-demo-agent.sh
prepare_demo_agent "$agent"
mvn -B -P"$profile" "${framework_args[@]}" -pl plugins/spring-event -Dskywalking.version="$version" \
    org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath \
    -Dmdep.includeScope=test -Dmdep.outputFile="$temp/classpath"
export SW_AGENT_SAMPLE=-1
export SW_AGENT_KEEP_TRACING=true
export SW_AGENT_NAME=extension-smoke
export SW_AGENT_COLLECTOR_BACKEND_SERVICES=127.0.0.1:1
classpath="$(tr ':' '\n' < "$temp/classpath" | grep -v '/local/skywalking/agent-distribution/' | paste -sd: -)"
event_classpath="$agent/skywalking-agent.jar:$module/target/test-classes:$classpath"
# No OAP: assert the actual active span and propagated trace ID in-process.
timeout 60s java "-javaagent:$agent/skywalking-agent.jar" \
    -cp "$agent/skywalking-agent.jar:$module/target/test-classes:$classpath" \
    io.github.suyanhj.skywalking.event.AgentSmoke || {
    if [[ -d "$agent/logs" ]]; then tail -n 100 "$agent/logs/"*.log || true; fi
    exit 1
}

module="$PWD/plugins/threadpool-monitor"
mvn -B -P"$profile" "${framework_args[@]}" -pl plugins/threadpool-monitor -Dskywalking.version="$version" \
    org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath \
    -Dmdep.includeScope=test -Dmdep.outputFile="$temp/pool-classpath"
classpath="$(tr ':' '\n' < "$temp/pool-classpath" | grep -v '/local/skywalking/agent-distribution/' | paste -sd: -)"
timeout 60s java "-javaagent:$agent/skywalking-agent.jar" \
    -cp "$agent/skywalking-agent.jar:$module/target/test-classes:$classpath" \
    io.github.suyanhj.skywalking.threadpool.PoolSmoke || {
    if [[ -d "$agent/logs" ]]; then tail -n 100 "$agent/logs/"*.log || true; fi
    exit 1
}

# Exercise the active-only fast path on every Spring version in the compatibility matrix.
event_smoke=io.github.suyanhj.skywalking.event.EventConfigSmoke
SW_PLUGIN_SPRINGEVENT_TRACE_ONLY_ACTIVE=true timeout 60s java \
    "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" active-only
SW_PLUGIN_SPRINGEVENT_TRACE_ONLY_ACTIVE=true SW_PLUGIN_SPRINGEVENT_TRACE_LISTENER=false \
    SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL_DISPATCH=true timeout 60s java \
    "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" transaction-dispatch

# Boot matrix only: exercise the exact HTTP endpoints used for manual OAP acceptance.
# Framework-only jobs intentionally do not build the demo.
if [[ -z "${SPRING_VERSION:-}" ]]; then
    # Full configuration regressions run on the production Boot targets only.
    if [[ "$smoke_level" == full && "${SW_TEST_CONFIG:-true}" == true ]]; then
        # Check the shipped config, native env placeholders, empty lists, and JVM precedence.
        event_smoke=io.github.suyanhj.skywalking.event.EventConfigSmoke
        pool_smoke=io.github.suyanhj.skywalking.threadpool.PoolConfigSmoke
        for detail in false true; do
            mode=errors-safe
            if [[ "$detail" == true ]]; then mode=errors-details; fi
            SW_PLUGIN_SPRINGEVENT_LOG_EXCEPTION_DETAILS="$detail" timeout 60s java \
                -Dskywalking.statuscheck.ignored_exceptions=java.lang.IllegalArgumentException \
                "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" "$mode"
        done
        pool_classpath="$agent/skywalking-agent.jar:$module/target/test-classes:$classpath"
        SW_PLUGIN_SPRINGEVENT_ACTIVE=false timeout 60s java "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" disabled
        SW_PLUGIN_SPRINGEVENT_ACTIVE=false SW_PLUGIN_SPRINGEVENT_TRACE_PUBLISH=false \
            SW_PLUGIN_SPRINGEVENT_INCLUDE_PACKAGES='io.github.suyanhj.skywalking.event.EventConfigSmoke$AllowedEvent,org.springframework.' \
            SW_PLUGIN_SPRINGEVENT_EXCLUDE_PACKAGES='' \
            timeout 60s java -Dskywalking.plugin.springevent.active=true "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" filters
        SW_PLUGIN_SPRINGEVENT_LISTENER_INCLUDE_PACKAGES='io.github.suyanhj.skywalking.event.EventConfigSmoke$Selected' \
            SW_PLUGIN_SPRINGEVENT_LISTENER_EXCLUDE_PACKAGES='io.github.suyanhj.skywalking.event.EventConfigSmoke$SelectedExcluded' \
            timeout 60s java "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" listener-filters
        SW_PLUGIN_SPRINGEVENT_TRACE_LISTENER=false timeout 60s java "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" publish
        SW_PLUGIN_SPRINGEVENT_TRACE_LISTENER=false SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL=false \
            timeout 60s java "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" publish-only
        SW_PLUGIN_SPRINGEVENT_TRACE_ONLY_ACTIVE=false timeout 60s java "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" standalone
        SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL_DISPATCH=false timeout 60s java "-javaagent:$agent/skywalking-agent.jar" -cp "$event_classpath" "$event_smoke" transaction-no-dispatch
        SW_PLUGIN_SPRINGTHREADPOOL_ACTIVE=false timeout 60s java "-javaagent:$agent/skywalking-agent.jar" -cp "$pool_classpath" "$pool_smoke" disabled
        SW_PLUGIN_SPRINGTHREADPOOL_COLLECT_WORKER_COUNTS=false timeout 60s java "-javaagent:$agent/skywalking-agent.jar" -cp "$pool_classpath" "$pool_smoke" lightweight
        SW_PLUGIN_SPRINGTHREADPOOL_MAX_POOLS=1 SW_PLUGIN_SPRINGTHREADPOOL_INCLUDE_NAMES='Selected-' \
            SW_PLUGIN_SPRINGTHREADPOOL_EXCLUDE_NAMES='Selected-Skip-' \
            timeout 60s java "-javaagent:$agent/skywalking-agent.jar" -cp "$pool_classpath" "$pool_smoke" filters
    fi
    if [[ "$smoke_level" == full ]]; then
        bash scripts/demo-smoke.sh "$agent" --full
    else
        bash scripts/demo-smoke.sh "$agent"
    fi
fi
