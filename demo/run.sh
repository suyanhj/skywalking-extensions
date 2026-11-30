#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/.."
boot="${DEMO_BOOT:-2.3}"
if [[ "${1:-}" == --boot=* ]]; then
    boot="${1#--boot=}"
    shift
fi
case "$boot" in
    2.3|2.7|3.5) ;;
    *) echo "Supported --boot values: 2.3, 2.7, 3.5" >&2; exit 1 ;;
esac
bash scripts/build.sh -P"boot-$boot"
exec bash scripts/start.sh "$@"
