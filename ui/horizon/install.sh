#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
source "$here/versions.env"
root="$(cd "${1:?usage: install.sh HORIZON_SOURCE}" && pwd)"
[[ "$(git -C "$root" rev-parse HEAD)" == "$HORIZON_COMMIT" ]] || { echo "Unsupported Horizon commit (expected $HORIZON_COMMIT)" >&2; exit 1; }
patch="$here/patches/$HORIZON_VERSION.patch"
dest="apps/ui/src/features/http-traces"
targets=(apps/ui/src/shell/router/index.ts apps/ui/src/shell/SidebarLayerChildren.vue)
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
# Construct expected output from the pinned commit in an isolated directory.
for path in "${targets[@]}"; do
  mkdir -p "$tmp/$(dirname "$path")"
  git -C "$root" show "HEAD:$path" > "$tmp/$path"
done
(cd "$tmp" && git apply --check "$patch" && git apply "$patch")
pristine=true; installed=true
for path in "${targets[@]}"; do
  git -C "$root" show "HEAD:$path" | cmp -s - "$root/$path" || pristine=false
  cmp -s "$tmp/$path" "$root/$path" || installed=false
done
if [[ -e "$root/$dest" ]]; then
  diff -qr "$here/frontend/http-traces" "$root/$dest" || { echo "Extension directory contains local changes" >&2; exit 1; }
  $installed || { echo "Partially installed or locally modified integration" >&2; exit 1; }
  echo "Already installed"; exit 0
fi
$pristine || { echo "Integration targets contain local changes" >&2; exit 1; }
git -C "$root" apply --check "$patch"
# Copy first, and remove only the directory we created if patch application fails.
mkdir "$root/$dest"
if ! cp -a "$here/frontend/http-traces/." "$root/$dest/" || ! git -C "$root" apply "$patch"; then
  rm -rf "$root/$dest"
  echo "Install failed; extension copy rolled back" >&2
  exit 1
fi
echo "Installed $HORIZON_VERSION HTTP requests"
