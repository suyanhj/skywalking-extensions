#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
# Both revisions must already be built with the same Agent and Spring profile.
old="$(cd "${1:?baseline worktree required}" && pwd)"
profile="${DEMO_BOOT:-3.5}"
version="${SW_AGENT_VERSION:-$(sed -n 's/.*<skywalking.version>\(.*\)<\/skywalking.version>.*/\1/p' pom.xml)}"
source_agent="${SW_AGENT_HOME:-$PWD/.agent/$version/skywalking-agent}"
source_agent="$(cd "$source_agent" && pwd)"
out="$PWD/benchmark-results"
mkdir -p "$out"
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
{
    echo "Before: $(git -C "$old" rev-parse HEAD)"
    echo "After: $(git rev-parse HEAD)"
    echo "Agent: $version"
    echo "Boot profile: $profile"
    echo "Warmup/measurement ms: ${BENCH_WARMUP_MS:-1500}/${BENCH_MEASURE_MS:-2000}"
    echo "Forks: ${BENCH_FORKS:-3}"
    java -version 2>&1
    uname -a
    lscpu
    sha256sum "$source_agent/skywalking-agent.jar"
} > "$out/environment.txt"
mvn -B -P"boot-$profile" -pl plugins/spring-event -Dskywalking.version="$version" \
    org.apache.maven.plugins:maven-dependency-plugin:3.8.1:build-classpath \
    -Dmdep.includeScope=test -Dmdep.outputFile="$temp/classpath"
classpath="$(tr ':' '\n' < "$temp/classpath" | grep -v '/local/skywalking/agent-distribution/' | paste -sd: -)"
mkdir "$temp/classes"
javac -cp "$source_agent/skywalking-agent.jar:$classpath" -d "$temp/classes" benchmarks/EventBenchmark.java
shopt -s nullglob
for revision in baseline before after; do
    agent="$temp/$revision"
    cp -a "$source_agent" "$agent"
    bash scripts/append-config.sh "$agent/config/agent.config"
    rm -f "$agent/plugins/"spring-event*-plugin-*.jar "$agent/plugins/"threadpool-monitor-plugin-*.jar
    cp "$agent/bootstrap-plugins/"apm-jdk-threadpool-plugin-*.jar "$agent/plugins/"
    case "$revision" in
        before) jars=("$old/plugins/spring-event/target/"spring-event-plugin-"$version".jar)
            if [[ ${#jars[@]} -eq 0 ]]; then jars=("$old/plugins/spring-event/target/"spring-event-plugin-*-agent-"$version".jar); fi
            [[ ${#jars[@]} -eq 1 ]]; cp "${jars[@]}" "$agent/plugins/" ;;
        after) jars=(plugins/spring-event*/target/spring-event*-plugin-"$version".jar)
            [[ ${#jars[@]} -eq 3 ]]; cp "${jars[@]}" "$agent/plugins/" ;;
    esac
    (cd "$agent/plugins" && sha256sum *.jar) > "$out/$revision-plugins.sha256"
done
export SW_AGENT_SAMPLE=-1 SW_AGENT_KEEP_TRACING=true SW_AGENT_NAME=extension-benchmark
export SW_AGENT_COLLECTOR_BACKEND_SERVICES=127.0.0.1:1 SW_LOGGING_LEVEL=ERROR
export SW_PLUGIN_SPRINGTHREADPOOL_ACTIVE=false
echo 'fork,revision,mode,scenario,events,events_s,p50_us,p95_us,p99_us,alloc_B,overflow' > "$out/results.csv"
run_case() {
    local fork="$1" revision="$2" mode="$3" agent="$temp/$2"
    local active=true publish=true listener=true tx=true only=false
    case "$mode" in
        baseline|disabled) active=false ;;
        publish) listener=false; tx=false ;;
        listener) publish=false; tx=false ;;
        active-only) only=true ;;
        full) ;;
    esac
    echo "Benchmark fork=$fork revision=$revision mode=$mode"
    local log="$out/$fork-$revision-$mode.log"
    SW_PLUGIN_SPRINGEVENT_ACTIVE="$active" SW_PLUGIN_SPRINGEVENT_TRACE_PUBLISH="$publish" \
    SW_PLUGIN_SPRINGEVENT_TRACE_LISTENER="$listener" SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL="$tx" \
    SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL_DISPATCH=false SW_PLUGIN_SPRINGEVENT_TRACE_ONLY_ACTIVE="$only" \
    SW_PLUGIN_SPRINGEVENT_LOG_EXCEPTION_DETAILS=false \
    timeout 180s java -Xms384m -Xmx384m -XX:ActiveProcessorCount=4 -Xbatch -XX:-TieredCompilation \
        "-javaagent:$agent/skywalking-agent.jar" -cp "$agent/skywalking-agent.jar:$temp/classes:$classpath" EventBenchmark "$mode" \
        "${BENCH_WARMUP_MS:-1500}" "${BENCH_MEASURE_MS:-2000}" > "$log" 2>&1 || { cat "$log"; exit 1; }
    [[ $(grep -c '^BENCH,' "$log") -eq 7 ]]
    sed -n "s/^BENCH,/$fork,$revision,$mode,/p" "$log" | tee -a "$out/results.csv"
}
for ((fork=1; fork<=${BENCH_FORKS:-3}; fork++)); do
    run_case "$fork" baseline baseline
    for mode in disabled publish full listener active-only; do
        if ((fork % 2)); then order=(before after); else order=(after before); fi
        for revision in "${order[@]}"; do run_case "$fork" "$revision" "$mode"; done
    done
done
python3 benchmarks/summarize.py "$out/results.csv" > "$out/summary.md"
cat "$out/summary.md"
if [[ -n "${GITHUB_STEP_SUMMARY:-}" ]]; then cat "$out/summary.md" >> "$GITHUB_STEP_SUMMARY"; fi
