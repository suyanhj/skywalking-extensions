#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
source "$here/versions.env"
work="${HORIZON_WORKDIR:-$here/target/horizon}"
[[ ! -e "$work" ]] || { echo "Use a fresh HORIZON_WORKDIR: $work already exists" >&2; exit 1; }
mkdir -p "$(dirname "$work")"
git clone --depth=1 --branch "$HORIZON_VERSION" https://github.com/apache/skywalking-horizon-ui.git "$work"
[[ "$(git -C "$work" rev-parse HEAD)" == "$HORIZON_COMMIT" ]] || { echo "Upstream tag differs from pinned commit" >&2; exit 1; }
bash "$here/install.sh" "$work"
if [[ "${1:-}" == "--prepare-only" ]]; then exit 0; fi
revision="$(git -C "$here" rev-parse HEAD)"
docker build --label "org.opencontainers.image.revision=$revision" \
  --label "io.github.suyanhj.horizon.upstream=$HORIZON_COMMIT" \
  -t "${HORIZON_IMAGE:-skywalking-horizon-http:$HORIZON_VERSION-${revision:0:12}}" "$work"
