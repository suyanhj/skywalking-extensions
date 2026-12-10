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
printf '<extension.artifact.version>0.1.0</extension.artifact.version>\n' > pom.xml
git add pom.xml
git commit -qm initial
git remote add origin "$tmp/origin"
git push -q origin main
bash "$here/validate-release-tag.sh" v0.1.0
bash "$here/validate-release-tag.sh" generator-v1.2.3
for tag in v0.2.0 v01.1.0 v0.1 v0.1.0-rc1 generator-v01.2.3 main-123; do
    if bash "$here/validate-release-tag.sh" "$tag"; then exit 1; fi
done
git commit -qm unmerged --allow-empty
if bash "$here/validate-release-tag.sh" v0.1.0; then exit 1; fi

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
echo 'Release validation and create/reuse paths passed.'
