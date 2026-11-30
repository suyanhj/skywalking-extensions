#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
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
cp -a "$source_agent" "$temp/agent"
agent="$temp/agent"
cat config/agent.config >> "$agent/config/agent.config"
# Use the actual version-aligned plugin and the official context propagation plugin.
rm -f "$agent/plugins/"spring-event-plugin-*.jar
cp "$module/target/spring-event-plugin-0.1.0-SNAPSHOT-agent-$version.jar" "$agent/plugins/"
cp "$agent/bootstrap-plugins/"apm-jdk-threadpool-plugin-*.jar "$agent/plugins/"
mvn -B -P"$profile" "${framework_args[@]}" -pl plugins/spring-event -Dskywalking.version="$version" \
    org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath \
    -Dmdep.includeScope=test -Dmdep.outputFile="$temp/classpath"
cp "$PWD/plugins/threadpool-monitor/target/threadpool-monitor-plugin-0.1.0-SNAPSHOT-agent-$version.jar" "$agent/plugins/"
export SW_AGENT_SAMPLE=-1
export SW_AGENT_KEEP_TRACING=true
export SW_AGENT_NAME=extension-smoke
export SW_AGENT_COLLECTOR_BACKEND_SERVICES=127.0.0.1:1
classpath="$(tr ':' '\n' < "$temp/classpath" | grep -v '/local/skywalking/agent-distribution/' | paste -sd: -)"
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

# Boot matrix only: exercise the exact HTTP endpoints used for manual OAP acceptance.
# Framework-only jobs intentionally do not build the demo.
if [[ -z "${SPRING_VERSION:-}" ]]; then
    bash scripts/demo-smoke.sh "$agent"
fi
