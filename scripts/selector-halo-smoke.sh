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
halo="$root/third-party/halo"
[[ "$(git -C "$halo" rev-parse HEAD)" == 5a63f78a726e0ebe127edc32ea88d31e7adbc8d2 ]]
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cd "$halo"

# Analyze the deployed Java module only; do not build Halo, UI or presets.
"$selector" plugins --agent-image "$image" --gradle . --module :application \
    --output "$tmp/gradle-plugins" | tee selector-gradle.txt
grep -Fx 'Dependency source: Gradle runtimeClasspath' selector-gradle.txt
grep -E '^(KEEP|OPTIONAL) +(plugins|optional-plugins)/[^ ]*spring-webflux-[^ ]*\.jar' selector-gradle.txt
grep -E '^KEEP +plugins/[^ ]*postgresql-[^ ]*\.jar' selector-gradle.txt

# Compare against the same official release binary without executing it.
# The release is a separate input (no application or plugin binaries committed).
archive="$HOME/.cache/sw-selector/halo-2.27.4.jar"
digest=ee0f1284c3db27d09b7977035fb0a8b5c878aba46e1f901727c7ddcfd80a03dc
if ! echo "$digest  $archive" | sha256sum --check --status; then
    mkdir -p "$(dirname "$archive")"
    curl --fail --location --retry 3 --retry-delay 20 --max-time 180 \
        --output "$tmp/halo.jar" https://github.com/halo-dev/halo/releases/download/v2.27.4/halo-2.27.4.jar
    echo "$digest  $tmp/halo.jar" | sha256sum --check
    mv "$tmp/halo.jar" "$archive"
fi
"$selector" plugins --agent-image "$image" --no-resolve --jar "$archive" \
    --output "$tmp/jar-plugins" | tee selector-jar.txt
grep -F 'Dependency source: JAR/WAR fallback' selector-jar.txt
grep -E '^(KEEP|OPTIONAL) +(plugins|optional-plugins)/[^ ]*spring-webflux-[^ ]*\.jar' selector-jar.txt
grep -E '^KEEP +plugins/[^ ]*postgresql-[^ ]*\.jar' selector-jar.txt
diff -u <(find "$tmp/gradle-plugins" -maxdepth 1 -type f -printf '%f\n' | sort) \
    <(find "$tmp/jar-plugins" -maxdepth 1 -type f -printf '%f\n' | sort) \
    > selector-difference.txt || [[ $? == 1 ]]
