#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
root="$PWD"
selector="$root/selector-bin/enhance-generator-linux-amd64"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
mkdir -p agent/plugins app lib missing empty
touch agent/skywalking-agent.jar
for plug in apm-okhttp-3.x-plugin apm-okhttp-4.x-plugin apm-mysql-8.x-plugin jedis-2.x-3.x-plugin; do
    touch "agent/plugins/$plug-9.6.0.jar"
done

# Synthetic local Maven metadata exercises Gradle dependency conflict resolution
# and project transitive dependencies without downloading or building any JAR.
publish_pom() {
    local group="$1" artifact="$2" version="$3" deps="${4:-}"
    local dir="repo/${group//.//}/$artifact/$version"
    mkdir -p "$dir"
    cat > "$dir/$artifact-$version.pom" <<POM
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>$group</groupId><artifactId>$artifact</artifactId><version>$version</version>
  <dependencies>$deps</dependencies>
</project>
POM
    jar --create --file "$dir/$artifact-$version.jar" -C empty .
}
publish_pom com.squareup.okhttp3 okhttp 3.14.9
publish_pom com.squareup.okhttp3 okhttp 4.7.2
publish_pom com.mysql mysql-connector-j 8.0.33
publish_pom redis.clients jedis 3.9.0
publish_pom example transitive 1.0 '<dependency><groupId>com.mysql</groupId><artifactId>mysql-connector-j</artifactId><version>8.0.33</version></dependency>'
cat > settings.gradle <<'GRADLE'
rootProject.name = 'selector-smoke'
include 'app', 'lib', 'missing'
GRADLE
cat > build.gradle <<'GRADLE'
allprojects {
    repositories {
        maven { url = rootProject.file('repo') }
    }
}
GRADLE
cat > lib/build.gradle <<'GRADLE'
plugins { id 'java-library' }
dependencies {
    api 'example:transitive:1.0'
    api 'com.squareup.okhttp3:okhttp:3.14.9'
}
tasks.withType(JavaCompile).configureEach {
    doFirst { throw new GradleException('selector must not compile') }
}
GRADLE
cat > app/build.gradle.kts <<'GRADLE'
plugins { java }
dependencies {
    implementation(project(":lib"))
    implementation("com.squareup.okhttp3:okhttp:4.7.2")
    testImplementation("redis.clients:jedis:3.9.0")
}
tasks.withType<JavaCompile>().configureEach {
    doFirst { error("selector must not compile") }
}
GRADLE
cat > missing/build.gradle <<'GRADLE'
plugins { id 'java' }
dependencies { implementation 'example:absent:1.0' }
GRADLE

# Mixed Groovy/Kotlin DSL, auto-discovery, module, transitive and version evidence.
"$selector" plugins --agent "$tmp/agent" --module :app --output "$tmp/agent/lite" | tee "$root/selector-gradle.txt"
grep -Fx 'Dependency source: Gradle runtimeClasspath' "$root/selector-gradle.txt"
grep -E '^KEEP +plugins/apm-okhttp-4' "$root/selector-gradle.txt"
grep -E '^OMIT +plugins/apm-okhttp-3' "$root/selector-gradle.txt"
grep -E '^KEEP +plugins/apm-mysql-8' "$root/selector-gradle.txt"
grep -E '^OMIT +plugins/jedis' "$root/selector-gradle.txt"
test -f agent/lite/apm-okhttp-4.x-plugin-9.6.0.jar
test ! -e agent/lite/apm-okhttp-3.x-plugin-9.6.0.jar

# Gradle's graph can be incomplete without a nonzero tool exit: reject it.
if "$selector" plugins --agent "$tmp/agent" --gradle "$tmp" --module :missing --output "$tmp/agent/bad"; then
    echo "Unresolved runtime dependency accepted" >&2
    exit 1
fi
test ! -e agent/bad
