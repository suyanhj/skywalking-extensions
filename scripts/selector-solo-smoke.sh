#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
root="$PWD"
selector="$root/selector-bin/enhance-generator-linux-amd64"
version="$(sed -n 's/.*<skywalking.version>\(.*\)<\/skywalking.version>.*/\1/p' pom.xml)"
version="${SW_AGENT_VERSION:-$version}"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
image="apache/skywalking-java-agent:$version-alpine"
solo="$root/third-party/solo"
[[ "$(git -C "$solo" rev-parse HEAD)" == f382dd973e78e324b60bfb903bd3a5dfae1e6d54 ]]
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cd "$solo"

# Exercise real auto resolution rather than accepting a raw-POM fallback.
"$selector" plugins --agent-image "$image" --profile ci \
    --output "$tmp/maven-plugins" | tee selector-maven.txt
grep -Fx 'Dependency source: Maven dependency:tree' selector-maven.txt

# Resolve actual runtime JARs without compiling or executing the third-party app.
mvn -B -Pci org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies \
    -DincludeScope=runtime -DoutputDirectory="$tmp/lib"
"$selector" plugins --agent-image "$image" --no-maven --lib-dir "$tmp/lib" \
    --output "$tmp/lib-plugins" | tee selector-lib.txt
grep -F 'Dependency source: runtime lib directory fallback' selector-lib.txt

# The Solo POM declares Latke's MySQL and H2 repositories rather than the
# drivers directly; both ways must discover the transitive drivers.
for report in selector-maven.txt selector-lib.txt; do
    grep -E '^KEEP +plugins/([^ ]*mysql-[0-9][^ ]*plugin[^ ]*\.jar)' "$report"
    grep -E '^KEEP +plugins/([^ ]*h2-[0-9][^ ]*plugin[^ ]*\.jar)' "$report"
    # Solo excludes Jedis from latke-core. If another dependency supplies it,
    # the actual resolved classpath is authoritative, not that single edge.
    if ! find "$tmp/lib" -maxdepth 1 -type f -name 'jedis-*.jar' | grep -q .; then
        if grep -E '^KEEP +plugins/[^ ]*jedis-[^ ]*plugin[^ ]*\.jar' "$report"; then
            echo "Unexpected Jedis plugin without a runtime Jedis dependency" >&2
            exit 1
        fi
    fi
done
# Maven version pruning may intentionally differ from classpath-only selection.
# Verify component coverage above, report the complete difference for review.
diff -u <(find "$tmp/maven-plugins" -maxdepth 1 -type f -printf '%f\n' | sort) \
    <(find "$tmp/lib-plugins" -maxdepth 1 -type f -printf '%f\n' | sort) \
    > selector-difference.txt || [[ $? == 1 ]]
echo "Solo real dependency selection verified (no application build or startup)."
