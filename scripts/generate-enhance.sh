#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
jar="$root/tools/enhance-generator/target/enhance-generator.jar"
[[ -f "$jar" ]] || { echo "Build the generator first: bash scripts/build.sh -pl tools/enhance-generator" >&2; exit 1; }
exec java -jar "$jar" "$@"
