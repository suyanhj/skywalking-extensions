#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
source "$here/versions.env"

usage() {
  cat <<'EOF'
Usage: bash ui/horizon/build.sh [--docker | --prepare-only | --prepare-docker | --help]
  --docker          Build a runnable image (default), without unit tests, with persistent caches.
  --prepare-only    Prepare source for native development; do not build an image.
  --prepare-docker  Prepare separate upstream/extension contexts for CI; do not build.
Environment:
  HORIZON_IMAGE    Override the Docker image name/tag.
  HORIZON_WORKDIR  Use a new explicit work directory (kept after build).
EOF
}
mode="${1:---docker}"
if (( $# > 1 )); then usage >&2; exit 2; fi
case "$mode" in
  --help|-h) usage; exit 0 ;;
  --docker|--prepare-only|--prepare-docker) ;;
  *) usage >&2; exit 2 ;;
esac
command -v git >/dev/null || { echo "Git is required" >&2; exit 1; }
if [[ "$mode" == --docker ]]; then
  command -v docker >/dev/null || { echo "Docker is required (host npm/pnpm is not required)" >&2; exit 1; }
  docker info >/dev/null || { echo "Docker daemon is unavailable" >&2; exit 1; }
  docker buildx version >/dev/null || { echo "Docker Buildx is required for cached builds" >&2; exit 1; }
fi

# Keep the pinned, pristine upstream checkout. Never fetch on a cache hit.
cache_root="$here/target/cache/upstream"
cache="$cache_root/$HORIZON_COMMIT"
mkdir -p "$cache_root"
verify_cache() {
  [[ "$(git -C "$1" rev-parse HEAD)" == "$HORIZON_COMMIT" ]] &&
    [[ -z "$(git -C "$1" status --porcelain --untracked-files=all --ignored)" ]]
}
if [[ ! -e "$cache" ]]; then
  (
    staging="$(mktemp -d "$cache_root/.download.XXXXXXXX")"
    trap 'rm -rf -- "$staging"' EXIT
    git clone --depth=1 --branch "$HORIZON_VERSION" https://github.com/apache/skywalking-horizon-ui.git "$staging/source"
    verify_cache "$staging/source" || { echo "Upstream tag differs from pinned commit or source is not pristine" >&2; exit 1; }
    # Atomic publication; another concurrent successful download may win.
    if ! mv -T -- "$staging/source" "$cache"; then
      verify_cache "$cache" || exit 1
    fi
  )
else
  echo "Using cached Horizon source: $HORIZON_VERSION ($HORIZON_COMMIT)"
fi
verify_cache "$cache" || { echo "Invalid or modified upstream cache: $cache (remove only this directory to redownload)" >&2; exit 1; }

if [[ -n "${HORIZON_WORKDIR:-}" ]]; then
  work="$HORIZON_WORKDIR"
elif [[ "$mode" == --prepare-only ]]; then
  work="$here/target/horizon"
elif [[ "$mode" == --prepare-docker ]]; then
  work="$here/target/docker-context"
else
  mkdir -p "$here/target"
  temporary="$(mktemp -d "$here/target/docker-build.XXXXXXXX")"
  trap 'rm -rf -- "$temporary"' EXIT
  work="$temporary/context"
fi
[[ ! -e "$work" && ! -L "$work" ]] || { echo "Use a fresh HORIZON_WORKDIR: $work already exists" >&2; exit 1; }
mkdir -p "$(dirname "$work")"
if [[ "$mode" == --prepare-only ]]; then
  git clone --quiet --local "$cache" "$work"
  bash "$here/install.sh" "$work"
  echo "Prepared source: $work"
  exit 0
fi

# Independent contexts: the official build stage must never see extension
# edits, otherwise even a one-line Vue change invalidates pnpm + BFF.
mkdir -p "$work/extension"
git clone --quiet --local "$cache" "$work/source"
bash "$here/install.sh" "$work/source"
targets=("${HORIZON_UI_TARGETS[@]}")
dest=apps/ui/src/features/http-traces
for path in "${targets[@]}"; do
  mkdir -p "$work/extension/$(dirname "$path")"
  cp "$work/source/$path" "$work/extension/$path"
done
mkdir -p "$work/extension/$dest"
cp -a "$work/source/$dest/." "$work/extension/$dest/"
# Tests belong to the native integration/CI checkout, not the Docker overlay.
find "$work/extension/$dest" -type f \( -name '*.test.*' -o -name '*.spec.*' \) -delete
# Only restore the disposable local checkout, never a developer workspace.
git -C "$work/source" restore -- "${targets[@]}"
rm -rf -- "$work/source/$dest"
# Apply at the disposable checkout's actual Git root: git apply from a
# nested directory of the extension repo can silently skip Dockerfile.
git -C "$work/source" apply --check "$here/patches/$HORIZON_VERSION.docker.patch"
git -C "$work/source" apply "$here/patches/$HORIZON_VERSION.docker.patch"
cp "$work/source/Dockerfile" "$work/Dockerfile"
git -C "$work/source" restore -- Dockerfile
verify_cache "$work/source" || { echo "Unexpected change outside the UI overlay" >&2; exit 1; }
grep -Fxq 'COPY --from=horizon_extension / /src/' "$work/Dockerfile" || { echo "Docker cache patch missing" >&2; exit 1; }
if [[ "$mode" == --prepare-docker ]]; then
  echo "Prepared Docker contexts: $work"
  exit 0
fi
revision="$(git -C "$here" rev-parse HEAD)"
image="${HORIZON_IMAGE:-skywalking-horizon-http:$HORIZON_VERSION-${revision:0:12}}"
docker buildx build --load --file "$work/Dockerfile" \
  --build-context "horizon_extension=$work/extension" \
  --label "org.opencontainers.image.revision=$revision" \
  --label "io.github.suyanhj.horizon.upstream=$HORIZON_COMMIT" \
  -t "$image" "$work/source"
echo "Built Docker image: $image"
