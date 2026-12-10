#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
tag="${1:?usage: publish-release.sh TAG ASSETS...}"
shift
[[ $# -gt 0 ]]
# A manual web release or an earlier successful upload may already exist.
# Preserve the user's title, notes, and draft/prerelease status.
if gh release view "$tag" >/dev/null 2>&1; then
    gh release upload "$tag" "$@" --clobber
else
    gh release create "$tag" "$@" --verify-tag --generate-notes --title "$tag"
fi
