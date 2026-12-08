#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
source "$here/versions.env"

usage() {
  cat <<'EOF'
Usage: bash ui/horizon/build.sh [--docker | --prepare-only | --help]
  --docker        Build a runnable image (default). No host Node.js/npm/pnpm.
  --prepare-only  Prepare source for native development; do not build an image.
Environment:
  HORIZON_IMAGE    Override the Docker image name/tag.
  HORIZON_WORKDIR  Use a new explicit source directory (kept after build).
EOF
}
mode="${1:---docker}"
if (( $# > 1 )); then usage >&2; exit 2; fi
case "$mode" in
  --help|-h) usage; exit 0 ;;
  --docker|--prepare-only) ;;
  *) usage >&2; exit 2 ;;
esac
command -v git >/dev/null || { echo "Git is required" >&2; exit 1; }
if [[ "$mode" == --docker ]]; then
  command -v docker >/dev/null || { echo "Docker is required for --docker (host npm/pnpm is not required)" >&2; exit 1; }
  docker info >/dev/null || { echo "Docker daemon is unavailable" >&2; exit 1; }
fi
# Keep explicitly requested workspaces and native-development source. A normal
# Docker build uses its own fresh temporary checkout so repeated builds never
# overwrite a developer's working tree or require manual directory removal.
if [[ -n "${HORIZON_WORKDIR:-}" ]]; then
  work="$HORIZON_WORKDIR"
elif [[ "$mode" == --prepare-only ]]; then
  work="$here/target/horizon"
else
  mkdir -p "$here/target"
  temporary="$(mktemp -d "$here/target/docker-build.XXXXXXXX")"
  trap 'rm -rf -- "$temporary"' EXIT
  work="$temporary/horizon"
fi
[[ ! -e "$work" && ! -L "$work" ]] || { echo "Use a fresh HORIZON_WORKDIR: $work already exists" >&2; exit 1; }
mkdir -p "$(dirname "$work")"
git clone --depth=1 --branch "$HORIZON_VERSION" https://github.com/apache/skywalking-horizon-ui.git "$work"
[[ "$(git -C "$work" rev-parse HEAD)" == "$HORIZON_COMMIT" ]] || { echo "Upstream tag differs from pinned commit" >&2; exit 1; }
bash "$here/install.sh" "$work"
if [[ "$mode" == --prepare-only ]]; then
  echo "Prepared source: $work"
  exit 0
fi
revision="$(git -C "$here" rev-parse HEAD)"
image="${HORIZON_IMAGE:-skywalking-horizon-http:$HORIZON_VERSION-${revision:0:12}}"
docker build --label "org.opencontainers.image.revision=$revision" \
  --label "io.github.suyanhj.horizon.upstream=$HORIZON_COMMIT" \
  -t "$image" "$work"
echo "Built Docker image: $image"
