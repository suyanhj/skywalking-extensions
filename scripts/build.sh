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
# Strip ANSI colors before reading the version.
maven_version="$(printf '%s\n' "$maven_info" | sed -E $'s/\033\\[[0-9;]*m//g' | awk '/^Apache Maven / && !found {print $3; found=1}')"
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
    source="${SW_AGENT_SOURCE:-auto}"
    case "$source" in auto|docker|archive) ;; *) echo "Invalid SW_AGENT_SOURCE: $source (auto/docker/archive)" >&2; exit 1 ;; esac
    complete_agent() {
        [[ -f "$1/skywalking-agent.jar" && -f "$1/config/agent.config" &&
           -d "$1/plugins" && -d "$1/bootstrap-plugins" && -d "$1/optional-plugins" ]]
    }
    # Empty .verified markers from older builds represent Apache archives.
    cached_source=""
    if [[ -f "$cache/.verified" ]]; then cached_source="$(cat "$cache/.verified")"; fi
    if [[ -f "$cache/.verified" && -f "$cache/.jar.sha512" ]] &&
       { [[ "$source" == auto ]] ||
         [[ "$source" == archive && ( -z "$cached_source" || "$cached_source" == archive ) ]] ||
         [[ "$source" == docker && "$cached_source" == docker\ * ]]; } &&
       complete_agent "$cache/skywalking-agent" &&
       (cd "$cache" && sha512sum --status -c .jar.sha512); then
        echo "Using verified local Agent $version (${cached_source:-archive}): $cache/skywalking-agent"
    else
        echo "Agent $version cache unavailable for source=$source; preparing distribution."
        temp="$(mktemp -d)"
        trap 'rm -rf "$temp"' EXIT

        from_docker() (
            command -v docker >/dev/null 2>&1 || return 1
            local image id container=""
            local default_image="apache/skywalking-java-agent:$version-alpine"
            local candidate
            image="${SW_AGENT_IMAGE:-$default_image}"
            # Prefer any already available version-matched official image; otherwise pull Alpine.
            if [[ -z "${SW_AGENT_IMAGE:-}" ]]; then
                for candidate in alpine java8 java11 java17 java21 java25; do
                    if docker image inspect "apache/skywalking-java-agent:$version-$candidate" >/dev/null 2>&1; then
                        image="apache/skywalking-java-agent:$version-$candidate"
                        break
                    fi
                done
            fi
            if ! id="$(docker image inspect --format '{{.Id}}' "$image" 2>/dev/null)"; then
                echo "Pulling Agent image: $image" >&2
                if command -v timeout >/dev/null 2>&1; then
                    timeout 120s docker pull "$image" >&2 || return 1
                else
                    docker pull "$image" >&2 || return 1
                fi
                id="$(docker image inspect --format '{{.Id}}' "$image")" || return 1
            else
                echo "Using local Agent image: $image" >&2
            fi
            # No container is started. Extract the entire distribution, not just the core JAR.
            container="$(docker create --entrypoint /bin/true "$id")" || return 1
            trap 'docker rm "$container" >/dev/null 2>&1 || true' EXIT
            mkdir -p "$temp/skywalking-agent" || return 1
            docker cp "$container:/skywalking/agent/." "$temp/skywalking-agent/" >&2 || return 1
            complete_agent "$temp/skywalking-agent" || return 1
            printf 'docker %s %s\n' "$image" "$id"
        )
        from_archive() {
            local archive="apache-skywalking-java-agent-$version.tgz"
            local host url checksum
            for host in https://downloads.apache.org https://archive.apache.org/dist; do
                url="$host/skywalking/java-agent/$version/$archive"
                echo "Downloading Agent: $url"
                # Check availability of the small checksum first; show archive download progress.
                if curl -fsSL --connect-timeout 10 --max-time 30 --retry 1 "$url.sha512" -o "$temp/checksum" &&
                   checksum="$(grep -Eo '[[:xdigit:]]{128}' "$temp/checksum" | head -n 1)" &&
                   [[ -n "$checksum" ]] &&
                   curl -fL --connect-timeout 10 --max-time 300 --speed-limit 1024 --speed-time 30 --retry 1 "$url" -o "$temp/$archive" &&
                   printf '%s  %s\n' "$checksum" "$temp/$archive" | sha512sum -c - &&
                   tar -xzf "$temp/$archive" -C "$temp" &&
                   complete_agent "$temp/skywalking-agent"; then
                    return 0
                fi
                rm -rf "$temp/skywalking-agent"
            done
            return 1
        }
        if [[ "$source" != archive ]] && provenance="$(from_docker)"; then
            echo "Extracted Agent from $provenance"
        else
            rm -rf "$temp/skywalking-agent"
            if [[ "$source" == docker ]]; then
                echo "Unable to obtain Agent $version from Docker." >&2; exit 1
            fi
            if [[ "$source" == auto ]]; then echo "Docker unavailable or extraction failed; falling back to Apache archive."; fi
            from_archive || { echo "Official agent distribution unavailable" >&2; exit 1; }
            provenance=archive
        fi
        # Preserve the previous cache until the replacement has been acquired successfully.
        rm -f "$cache/.verified" "$cache/.jar.sha512"
        rm -rf "$cache/skywalking-agent"
        mv "$temp/skywalking-agent" "$cache/"
        (cd "$cache" && sha512sum skywalking-agent/skywalking-agent.jar > .jar.sha512)
        printf '%s\n' "$provenance" > "$cache/.verified"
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
