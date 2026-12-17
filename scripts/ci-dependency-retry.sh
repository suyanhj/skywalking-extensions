#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# CI-only retry for explicit HTTP 429; no dependency versions or repositories changed.
set -euo pipefail
maven=false
if [[ "${1:-}" == --maven ]]; then maven=true; shift; fi
[[ $# -gt 0 ]] || { echo "Usage: bash scripts/ci-dependency-retry.sh [--maven] COMMAND [ARGS...]" >&2; exit 2; }
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3; do
    if "$@" 2>&1 | tee "$log"; then
        exit 0
    else
        status=$?
    fi
    if [[ "$attempt" == 3 ]] || ! grep -Eiq 'status code: 429|status: 429|HTTP[^[:cntrl:]]*429|429 Too Many Requests|reason phrase: Too Many Requests' "$log"; then
        exit "$status"
    fi
    if [[ "$maven" == true && -d "$HOME/.m2/repository" ]]; then
        find "$HOME/.m2/repository" -name '*.lastUpdated' -type f -delete
    fi
    delay=$((attempt * 30))
    echo "::warning::Dependency repository rate limited (429); retry $((attempt + 1))/3 after $delay seconds"
    sleep "$delay"
done
