#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
# Fail before touching caches or downloading any Agent/Maven artifacts.
if ! command -v mvn >/dev/null 2>&1; then
    echo "Maven >= 3.9.0 is required. Install Maven manually and add mvn to PATH." >&2
    exit 1
fi
if ! maven_info="$(mvn -v 2>&1)"; then
    printf '%s\n' "$maven_info" >&2
    echo "Unable to run Maven. Check JAVA_HOME and your Maven installation manually." >&2
    exit 1
fi
# Maven versions are numeric; strip terminal color sequences before parsing.
maven_info="$(printf '%s\n' "$maven_info" | sed -E version="${SW_AGENT_VERSION:-$(sed -n 's/.*<skywalking.version>\(.*\)<\/skywalking.version>.*/\1/p' pom.xml)}"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid agent version: $version" >&2; exit 1; }
if [[ -n "${SW_AGENT_HOME:-}" ]]; then
    agent_jar="$(cd "$SW_AGENT_HOME" && pwd)/skywalking-agent.jar"
    echo "Using explicitly supplied Agent: $agent_jar (caller-verified)"
else
    cache="$PWD/.agent/$version"
    mkdir -p "$cache"
    archive="apache-skywalking-java-agent-$version.tgz"
    # The archive is verified against Apache's SHA512 on download. Store the
    # extracted JAR's digest separately so repeat builds need no network.
    if [[ -f "$cache/.verified" && -f "$cache/.jar.sha512" &&
          -f "$cache/skywalking-agent/skywalking-agent.jar" &&
          -f "$cache/skywalking-agent/config/agent.config" &&
          -d "$cache/skywalking-agent/plugins" &&
          -d "$cache/skywalking-agent/bootstrap-plugins" ]] &&
       (cd "$cache" && sha512sum --status -c .jar.sha512); then
        echo "Using verified local Agent $version: $cache/skywalking-agent"
    else
        echo "Agent $version cache missing or checksum invalid; downloading official distribution."
        rm -f "$cache/.verified" "$cache/.jar.sha512"
        temp="$(mktemp -d)"
        trap 'rm -rf "$temp"' EXIT
        downloaded=false
        for host in https://downloads.apache.org https://archive.apache.org/dist; do
            url="$host/skywalking/java-agent/$version/$archive"
            if curl -fsSL --retry 2 "$url" -o "$temp/$archive" &&
               curl -fsSL --retry 2 "$url.sha512" -o "$temp/checksum"; then
                downloaded=true
                break
            fi
        done
        [[ "$downloaded" == true ]] || { echo "Official agent distribution unavailable" >&2; exit 1; }
        checksum="$(grep -Eo '[[:xdigit:]]{128}' "$temp/checksum" | head -n 1)"
        printf '%s  %s\n' "$checksum" "$temp/$archive" | sha512sum -c -
        tar -xzf "$temp/$archive" -C "$temp"
        test -f "$temp/skywalking-agent/skywalking-agent.jar"
        rm -rf "$cache/skywalking-agent"
        mv "$temp/skywalking-agent" "$cache/"
        (cd "$cache" && sha512sum skywalking-agent/skywalking-agent.jar > .jar.sha512)
        touch "$cache/.verified"
    fi
    agent_jar="$cache/skywalking-agent/skywalking-agent.jar"
fi
test -f "$agent_jar"
# Supply an explicit POM to avoid inheriting the Agent's embedded POM.
pom_dir="$(mktemp -d)"
trap 'rm -rf "$pom_dir"; if [[ -n "${temp:-}" ]]; then rm -rf "$temp"; fi' EXIT
cat > "$pom_dir/pom.xml" <<EOF
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>local.skywalking</groupId>
  <artifactId>agent-distribution</artifactId>
  <version>$version</version>
  <packaging>jar</packaging>
</project>
EOF
# Install under a private coordinate; do not depend on continued upstream Core publishing.
mvn -B -N org.apache.maven.plugins:maven-install-plugin:3.1.3:install-file \
    -Dfile="$agent_jar" -DgroupId=local.skywalking -DartifactId=agent-distribution \
    -Dversion="$version" -Dpackaging=jar -DpomFile="$pom_dir/pom.xml"
mvn -B -Dskywalking.version="$version" clean verify "$@"
s/\033\\[[0-9;]*m//g')"
maven_version="$(printf '%s\n' "$maven_info" | awk '/^Apache Maven / {print $3; exit}')"
if [[ ! "$maven_version" =~ ^([0-9]+)\.([0-9]+)\.([0-9]+)$ ]] ||
   (( 10#${BASH_REMATCH[1]} < 3 || (10#${BASH_REMATCH[1]} == 3 && 10#${BASH_REMATCH[2]} < 9) )); then
    echo "Unsupported Maven version: ${maven_version:-unknown}. Maven >= 3.9.0 (stable) is required." >&2
    echo "Upgrade Maven manually and verify with mvn -v; no downloads were started." >&2
    exit 1
fi
version="${SW_AGENT_VERSION:-$(sed -n 's/.*<skywalking.version>\(.*\)<\/skywalking.version>.*/\1/p' pom.xml)}"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "Invalid agent version: $version" >&2; exit 1; }
if [[ -n "${SW_AGENT_HOME:-}" ]]; then
    agent_jar="$(cd "$SW_AGENT_HOME" && pwd)/skywalking-agent.jar"
    echo "Using explicitly supplied Agent: $agent_jar (caller-verified)"
else
    cache="$PWD/.agent/$version"
    mkdir -p "$cache"
    archive="apache-skywalking-java-agent-$version.tgz"
    # The archive is verified against Apache's SHA512 on download. Store the
    # extracted JAR's digest separately so repeat builds need no network.
    if [[ -f "$cache/.verified" && -f "$cache/.jar.sha512" &&
          -f "$cache/skywalking-agent/skywalking-agent.jar" &&
          -f "$cache/skywalking-agent/config/agent.config" &&
          -d "$cache/skywalking-agent/plugins" &&
          -d "$cache/skywalking-agent/bootstrap-plugins" ]] &&
       (cd "$cache" && sha512sum --status -c .jar.sha512); then
        echo "Using verified local Agent $version: $cache/skywalking-agent"
    else
        echo "Agent $version cache missing or checksum invalid; downloading official distribution."
        rm -f "$cache/.verified" "$cache/.jar.sha512"
        temp="$(mktemp -d)"
        trap 'rm -rf "$temp"' EXIT
        downloaded=false
        for host in https://downloads.apache.org https://archive.apache.org/dist; do
            url="$host/skywalking/java-agent/$version/$archive"
            if curl -fsSL --retry 2 "$url" -o "$temp/$archive" &&
               curl -fsSL --retry 2 "$url.sha512" -o "$temp/checksum"; then
                downloaded=true
                break
            fi
        done
        [[ "$downloaded" == true ]] || { echo "Official agent distribution unavailable" >&2; exit 1; }
        checksum="$(grep -Eo '[[:xdigit:]]{128}' "$temp/checksum" | head -n 1)"
        printf '%s  %s\n' "$checksum" "$temp/$archive" | sha512sum -c -
        tar -xzf "$temp/$archive" -C "$temp"
        test -f "$temp/skywalking-agent/skywalking-agent.jar"
        rm -rf "$cache/skywalking-agent"
        mv "$temp/skywalking-agent" "$cache/"
        (cd "$cache" && sha512sum skywalking-agent/skywalking-agent.jar > .jar.sha512)
        touch "$cache/.verified"
    fi
    agent_jar="$cache/skywalking-agent/skywalking-agent.jar"
fi
test -f "$agent_jar"
# Supply an explicit POM to avoid inheriting the Agent's embedded POM.
pom_dir="$(mktemp -d)"
trap 'rm -rf "$pom_dir"; if [[ -n "${temp:-}" ]]; then rm -rf "$temp"; fi' EXIT
cat > "$pom_dir/pom.xml" <<EOF
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>local.skywalking</groupId>
  <artifactId>agent-distribution</artifactId>
  <version>$version</version>
  <packaging>jar</packaging>
</project>
EOF
# Install under a private coordinate; do not depend on continued upstream Core publishing.
mvn -B -N org.apache.maven.plugins:maven-install-plugin:3.1.3:install-file \
    -Dfile="$agent_jar" -DgroupId=local.skywalking -DartifactId=agent-distribution \
    -Dversion="$version" -Dpackaging=jar -DpomFile="$pom_dir/pom.xml"
mvn -B -Dskywalking.version="$version" clean verify "$@"
