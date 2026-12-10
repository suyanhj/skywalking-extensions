#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
module="${1:?usage: publish-image.sh MODULE UPSTREAM_VERSION}"
upstream="${2:?missing upstream version}"
version="$(sed -n 's/.*<extension.artifact.version>\(.*\)<\/extension.artifact.version>.*/\1/p' pom.xml)"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
[[ "$upstream" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
image="ghcr.io/${GITHUB_REPOSITORY_OWNER,,}/$module"
case "$GITHUB_REF" in
  refs/heads/main)
    tags=("sha-$GITHUB_SHA" "$upstream-main")
    ;;
  refs/tags/v*)
    [[ "$GITHUB_REF_NAME" == "v$version" ]]
    git fetch origin main
    git merge-base --is-ancestor "$GITHUB_SHA" origin/main
    tags=("sha-$GITHUB_SHA" "$upstream-$version" "$upstream" latest)
    ;;
  *) echo "Not a publication ref: $GITHUB_REF" >&2; exit 1 ;;
esac
args=()
for tag in "${tags[@]}"; do args+=(-t "$image:$tag"); done
docker buildx imagetools create "${args[@]}" \
  "$image:sha-$GITHUB_SHA-amd64" "$image:sha-$GITHUB_SHA-arm64"
docker buildx imagetools inspect "$image:${tags[0]}"
