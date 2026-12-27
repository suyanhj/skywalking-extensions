#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
git init -q --bare "$tmp/origin"
git init -q -b main "$tmp/work"
cd "$tmp/work"
git config user.name CI
git config user.email ci@example.invalid
printf '<project><version>0.1.0-SNAPSHOT</version></project>\n' > pom.xml
git add pom.xml
git commit -qm initial
git remote add origin "$tmp/origin"
git push -q origin main
bash "$here/validate-release-tag.sh" v0.1.0
bash "$here/validate-release-tag.sh" v0.1.1
bash "$here/validate-release-tag.sh" v0.2.0
bash "$here/validate-release-tag.sh" generator-v1.2.3
for tag in v01.1.0 v0.1 v0.1.0-rc1 generator-v01.2.3 main-123; do
    if bash "$here/validate-release-tag.sh" "$tag"; then exit 1; fi
done
git commit -qm unmerged --allow-empty
if bash "$here/validate-release-tag.sh" v0.1.0; then exit 1; fi
git reset -q --hard HEAD^

# No real release or network requests: check the two gh CLI branches.
mkdir "$tmp/bin"
cat > "$tmp/bin/gh" <<'EOF'
#!/usr/bin/env bash
set -eu
printf '%s\n' "$*" >> "$GH_TEST_LOG"
if [[ "$1 $2" == 'release view' ]]; then
    [[ "$GH_TEST_EXISTS" == true ]]
fi
EOF
chmod +x "$tmp/bin/gh"
export PATH="$tmp/bin:$PATH" GH_TEST_LOG="$tmp/gh.log"
touch example.jar SHA256SUMS
export GH_TEST_EXISTS=false
bash "$here/publish-release.sh" v0.1.0 example.jar SHA256SUMS
grep -Fxq 'release create v0.1.0 example.jar SHA256SUMS --verify-tag --generate-notes --title v0.1.0' "$GH_TEST_LOG"
: > "$GH_TEST_LOG"
export GH_TEST_EXISTS=true
bash "$here/publish-release.sh" v0.1.0 example.jar SHA256SUMS
grep -Fxq 'release upload v0.1.0 example.jar SHA256SUMS --clobber' "$GH_TEST_LOG"
if grep -q 'release create' "$GH_TEST_LOG"; then exit 1; fi
# Verify image tags without contacting a registry.
cat > "$tmp/bin/docker" <<'EOF'
#!/usr/bin/env bash
set -eu
printf '%s\n' "$*" >> "$DOCKER_TEST_LOG"
EOF
chmod +x "$tmp/bin/docker"
export DOCKER_TEST_LOG="$tmp/docker.log" GITHUB_REPOSITORY_OWNER=TestOwner
export GITHUB_SHA="$(git rev-parse HEAD)"
export GITHUB_REF=refs/tags/v0.1.1 GITHUB_REF_NAME=v0.1.1
for spec in skywalking-java-agent:9.6.0 skywalking-horizon-ui:1.1.0; do
    module="${spec%:*}"
    upstream="${spec#*:}"
    image="ghcr.io/testowner/$module"
    : > "$DOCKER_TEST_LOG"
    bash "$here/publish-image.sh" "$module" "$upstream"
    grep -Fxq "buildx imagetools create -t $image:sha-$GITHUB_SHA -t $image:$upstream-0.1.1 -t $image:$upstream -t $image:latest $image:sha-$GITHUB_SHA-amd64 $image:sha-$GITHUB_SHA-arm64" "$DOCKER_TEST_LOG"
done
export GITHUB_REF=refs/heads/main GITHUB_REF_NAME=main
: > "$DOCKER_TEST_LOG"
bash "$here/publish-image.sh" skywalking-java-agent 9.6.0
grep -Fxq "buildx imagetools create -t ghcr.io/testowner/skywalking-java-agent:sha-$GITHUB_SHA -t ghcr.io/testowner/skywalking-java-agent:9.6.0-main ghcr.io/testowner/skywalking-java-agent:sha-$GITHUB_SHA-amd64 ghcr.io/testowner/skywalking-java-agent:sha-$GITHUB_SHA-arm64" "$DOCKER_TEST_LOG"
echo 'Release validation, image tags and create/reuse paths passed.'

# Test validation/publishing scope without Maven, Gradle or network.
export GITHUB_OUTPUT="$tmp/scope.txt" RUNNER_TEMP="$tmp"
scope() {
    : > "$GITHUB_OUTPUT"
    EVENT="$1" TEST_SCOPE="${2:-basic}" FULL_MATRIX="${3:-false}" SELECTOR_INTEGRATION="${4:-false}" \
        bash "$here/ci-agent-scope.sh"
}
scope push
grep -Fxq 'package=true' "$GITHUB_OUTPUT"
grep -Fxq 'validate=false' "$GITHUB_OUTPUT"
grep -Fxq 'test_java=false' "$GITHUB_OUTPUT"
export GITHUB_REF=refs/tags/v0.1.0
scope create
grep -Fxq 'package=true' "$GITHUB_OUTPUT"
grep -Fxq 'full=false' "$GITHUB_OUTPUT"
grep -Fxq 'integration=false' "$GITHUB_OUTPUT"
export GITHUB_REF=refs/tags/generator-v0.1.0
scope create
grep -Fxq 'package=false' "$GITHUB_OUTPUT"
grep -Fxq 'validate=false' "$GITHUB_OUTPUT"
scope workflow_dispatch full-matrix
grep -Fxq 'test_java=true' "$GITHUB_OUTPUT"
grep -Fxq 'full=true' "$GITHUB_OUTPUT"
grep -Fxq 'integration=false' "$GITHUB_OUTPUT"
grep -Fxq 'package=false' "$GITHUB_OUTPUT"
scope workflow_dispatch selector-integration
grep -Fxq 'test_java=false' "$GITHUB_OUTPUT"
grep -Fxq 'integration=true' "$GITHUB_OUTPUT"
scope workflow_dispatch all
grep -Fxq 'test_java=true' "$GITHUB_OUTPUT"
grep -Fxq 'full=true' "$GITHUB_OUTPUT"
grep -Fxq 'integration=true' "$GITHUB_OUTPUT"
export BASE_SHA="$(git rev-parse HEAD)"
mkdir -p docs
echo docs > docs/test.md
git add docs/test.md
git commit -qm docs
export HEAD_SHA="$(git rev-parse HEAD)"
scope pull_request
grep -Fxq 'agent=false' "$GITHUB_OUTPUT"
scope pull_request basic true
grep -Fxq 'agent=true' "$GITHUB_OUTPUT"
grep -Fxq 'full=true' "$GITHUB_OUTPUT"
scope pull_request basic false true
grep -Fxq 'agent=true' "$GITHUB_OUTPUT"
grep -Fxq 'integration=true' "$GITHUB_OUTPUT"
echo agent > pom.xml
git add pom.xml
git commit -qm agent
export HEAD_SHA="$(git rev-parse HEAD)"
scope pull_request
grep -Fxq 'agent=true' "$GITHUB_OUTPUT"
grep -Fxq 'test_java=true' "$GITHUB_OUTPUT"
grep -Fxq 'package=false' "$GITHUB_OUTPUT"

# Verify stage/reuse using a known set of fixture JARs, exact main SHA and
# a mocked GitHub CLI. Missing artifacts permit one packaging fallback;
# mismatched commits or damaged downloaded artifacts must not be promoted.
for plugin in spring-event spring-event-5.0-5.2 spring-event-5.3-plus threadpool-monitor; do
    mkdir -p "plugins/$plugin/target"
    printf '%s
' "$plugin" > "plugins/$plugin/target/$plugin-plugin-9.6.0.jar"
done
bash "$here/ci-plugin-artifact.sh" stage 9.6.0 "$tmp/canonical"
export GITHUB_REPOSITORY=TestOwner/TestRepo
export FIXTURE_ARTIFACT="$tmp/canonical"
export FIXTURE_SHA="$(git rev-parse HEAD)"
cat > "$tmp/bin/gh" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
case "$1" in
  api)
    case "$4" in
      */workflows/agent-plugins.yml/runs)
        sha="$FIXTURE_SHA"
        if [[ "$CASE" == wrong-commit ]]; then sha=not-the-tagged-commit; fi
        jq -n --arg sha "$sha" --arg repo "$GITHUB_REPOSITORY" '{workflow_runs:[{id:123,head_sha:$sha,head_branch:"main",event:"push",conclusion:"success",head_repository:{full_name:$repo}}]}'
        ;;
      */runs/123/artifacts)
        expired=false
        if [[ "$CASE" == expired ]]; then expired=true; fi
        jq -n --argjson expired "$expired" '{artifacts:[{name:"extension-plugins-agent-9.6.0-packaged",expired:$expired}]}'
        ;;
      *) exit 1 ;;
    esac
    ;;
  run)
    [[ "$2 $3" == "download 123" ]]
    while [[ $# -gt 0 ]]; do
      if [[ "$1" == --dir ]]; then dest="$2"; shift; fi
      shift
    done
    cp "$FIXTURE_ARTIFACT"/* "$dest/"
    if [[ "$CASE" == corrupt ]]; then echo corrupt >> "$dest/spring-event-plugin-9.6.0.jar"; fi
    ;;
  *) exit 1 ;;
esac
MOCK
chmod +x "$tmp/bin/gh"
: > "$GITHUB_OUTPUT"
CASE=valid bash "$here/ci-plugin-artifact.sh" reuse 9.6.0 "$tmp/reused"
diff -ru "$tmp/canonical" "$tmp/reused"
grep -Fxq 'reused=true' "$GITHUB_OUTPUT"
for scenario in wrong-commit expired; do
    : > "$GITHUB_OUTPUT"
    CASE="$scenario" bash "$here/ci-plugin-artifact.sh" reuse 9.6.0 "$tmp/$scenario"
    grep -Fxq 'reused=false' "$GITHUB_OUTPUT"
    [[ ! -e "$tmp/$scenario" ]]
done
: > "$GITHUB_OUTPUT"
if CASE=corrupt bash "$here/ci-plugin-artifact.sh" reuse 9.6.0 "$tmp/corrupt"; then
    echo "Corrupt artifact was accepted" >&2
    exit 1
fi
[[ ! -e "$tmp/corrupt" ]]
echo 'CI scope and exact-commit plugin artifact reuse passed.'
