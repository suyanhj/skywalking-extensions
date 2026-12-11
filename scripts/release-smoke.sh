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
