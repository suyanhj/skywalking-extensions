#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
tag="${1:?usage: validate-release-tag.sh TAG}"
number='(0|[1-9][0-9]*)'
if [[ ! "$tag" =~ ^(generator-)?v$number\.$number\.$number$ ]]; then
    echo "Invalid release tag: $tag (expected vX.Y.Z or generator-vX.Y.Z)" >&2
    exit 1
fi
if [[ "$tag" == v* ]]; then
    version="$(sed -n 's/.*<extension.artifact.version>\(.*\)<\/extension.artifact.version>.*/\1/p' pom.xml)"
    [[ "$tag" == "v$version" ]] || { echo "Tag $tag does not match extension.artifact.version=$version" >&2; exit 1; }
fi
git fetch origin main
git merge-base --is-ancestor HEAD origin/main || { echo "Release commit is not on main" >&2; exit 1; }
