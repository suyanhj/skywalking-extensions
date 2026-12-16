#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
selector="$PWD/tools/enhance-generator/target/enhance-generator"
agent="$PWD/.agent/$AGENT_VERSION/skywalking-agent"
jar="$PWD/demo/target/extension-demo.jar"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
export MAVEN_ARGS="-Dskywalking.version=$AGENT_VERSION"
"$selector" plugins --agent "$agent" --pom demo/pom.xml --profile "boot-$DEMO_BOOT" \
    --jar "$jar" --dry-run | tee "$tmp/maven.txt"
grep -Fx 'Dependency source: Maven dependency:tree' "$tmp/maven.txt"
"$selector" plugins --agent "$agent" --no-maven --jar "$jar" --dry-run | tee "$tmp/jar.txt"
for report in "$tmp/maven.txt" "$tmp/jar.txt"; do
    grep -Ei '^KEEP +plugins/[^ ]*httpclient-4\.x-plugin[^ ]*\.jar' "$report"
    grep -Ei '^(KEEP|OPTIONAL) +(plugins|optional-plugins)/[^ ]*springmvc-annotation-[56]\.x-plugin[^ ]*\.jar' "$report"
done
