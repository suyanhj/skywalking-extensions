#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
agent="$(cd "${1:?usage: demo-smoke.sh AGENT [--full]}" && pwd)"
if [[ $# -gt 2 || (${2:-} != "" && ${2:-} != --full) ]]; then
    echo "Usage: bash scripts/demo-smoke.sh AGENT [--full]" >&2
    exit 2
fi
full=false
if [[ ${2:-} == --full ]]; then full=true; fi
echo "Demo smoke full: $full"
temp="$(mktemp -d)"
pid=""
cleanup() {
    if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
    rm -rf "$temp"
}
trap cleanup EXIT
export SW_AGENT_KEEP_TRACING=true
export SW_AGENT_SAMPLE=-1
export SW_AGENT_COLLECTOR_BACKEND_SERVICES=127.0.0.1:1
export SW_AGENT_NAME=extension-demo-smoke
# Exercise official gRPC appender initialization on each Boot/JDK target, without OAP.
export LOGGING_CONFIG=classpath:logback-oap.xml
generated="$temp/enhance"
bash scripts/generate-enhance.sh --jar demo/target/extension-demo.jar --config config/enhance.yml \
    --output "$temp/preview" --dry-run > "$temp/preview.log"
test ! -e "$temp/preview"
grep -q 'customize-enhance .*DemoBusinessService#execute(int.class)' "$temp/preview.log"
grep -q 'customize-enhance .*DemoBusinessProbe#describe(' "$temp/preview.log"
bash scripts/generate-enhance.sh --jar demo/target/extension-demo.jar --config config/enhance.yml --output "$generated"
grep -Fq 'execute(int.class)' "$generated/customize_enhance.xml"
grep -q 'calculate(int.class)' "$generated/customize_enhance.xml"
grep -q 'calculate(long.class)' "$generated/customize_enhance.xml"
grep -q 'format(java.lang.String)' "$generated/customize_enhance.xml"
grep -Fq 'describe(java.lang.Long,java.lang.String,java.util.List,boolean.class,[I)' "$generated/customize_enhance.xml"
[[ $(cat "$generated/plugins.list") == apm-customize-enhance-plugin ]]
if grep -q '^plugin\.springannotation\.' "$generated/agent.properties"; then
    echo 'Unexpected Spring Annotation property in default Demo' >&2
    exit 1
fi
bash scripts/enable-enhance.sh "$agent" "$generated"
if compgen -G "$agent/plugins/apm-spring-annotation-plugin*.jar" > /dev/null; then
    echo 'Unexpected Spring Annotation plugin in default Demo' >&2
    exit 1
fi
while IFS= read -r property; do
    grep -Fxq "$property" "$agent/config/agent.config"
    [[ $(awk -F= -v key="${property%%=*}" '$1 == key { count++ } END { print count+0 }' "$agent/config/agent.config") == 1 ]]
done < "$generated/agent.properties"
timeout 60s java "-javaagent:$agent/skywalking-agent.jar" \
    -cp "$agent/skywalking-agent.jar:demo/target/classes:demo/target/test-classes" \
    io.github.suyanhj.skywalking.demo.EnhanceSmoke
java "-javaagent:$agent/skywalking-agent.jar" -jar demo/target/extension-demo.jar --server.port=18081 >"$temp/demo.log" 2>&1 &
pid=$!
if ! python3 - "$full" <<'PY'
import json
import sys
import time
import urllib.request
base = "http://127.0.0.1:18081"
def get(path, post=False):
    req = urllib.request.Request(base + path, data=b"" if post else None,
                                 method="POST" if post else "GET")
    with urllib.request.urlopen(req, timeout=15) as response:
        return json.load(response)
for _ in range(60):
    try:
        get("/demo")
        break
    except (OSError, ValueError):
        time.sleep(1)
else:
    raise AssertionError("Demo failed to start")
def callbacks(path, count):
    result = get(path, True)
    assert len(result["callbacks"]) == count, (path, result)
    assert result.get("completed", True), (path, result)
    assert result["traceId"] not in (None, "", "N/A", "Ignored_Trace"), (path, result)
    assert result["traceMatched"] is (True if count else None), (path, result)
    for callback in result["callbacks"]:
        assert callback["eventType"] and callback["listener"] and callback["thread"], callback
    print(path, "passed")
    return result
full = sys.argv[1] == "true"
event_cases = [("sync", 2), ("async", 2)]
if full:
    event_cases += [("nested", 3), ("error", 2), ("empty", 0)]
for mode, count in event_cases:
    callbacks("/demo/events/" + mode, count)
for commit, count in (("true",3),("false",2)):
    callbacks("/demo/events/transactional?commit=" + commit, count)
if full:
    for async_mode in ("true","false"):
        callbacks("/demo/events/payload?async=" + async_mode + "&condition=true", 1)
        callbacks("/demo/events/payload?async=" + async_mode + "&condition=false", 0)
pool = get("/demo/threadpool/status")
assert pool["poolName"] == "spring:DemoWorker-", pool
assert pool["core_pool_size"] == pool["max_pool_size"] == 2 and pool["queue_capacity"] == 4, pool
business = get("/demo/business")
assert business["value"] == 18, business
assert business["description"] == "synthetic:3:2:true:2", business
ids = [business[key] for key in ("entrySpanId", "serviceSpanId", "intSpanId", "longSpanId")]
assert min(ids) >= 0 and len(set(ids)) == 4, business
order = business["order"]
assert order["total"] == 270 and order["available"] == 97, business
assert order["remoteTraceId"] == business["traceId"], business
settlement = order["settlement"]
assert settlement["payable"] == 270 and settlement["reference"] == "DEMO-270", business
assert settlement["thread"].startswith("DemoWorker-"), business
assert settlement["traceId"] == business["traceId"] and settlement["spanId"] >= 0, business
print("Demo HTTP smoke test passed")
PY
then
    tail -n 100 "$temp/demo.log"
    exit 1
fi

# The same event message must still reach the local console with reporting enabled.
grep -q "Synthetic event listener: async" "$temp/demo.log"
