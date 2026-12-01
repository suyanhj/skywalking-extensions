#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
cd "$(dirname "$0")/../tools/enhance-generator"
command -v go >/dev/null 2>&1 || { echo "Go >= 1.23 is required to build the generator, not to run the binary." >&2; exit 1; }
export CGO_ENABLED=0
go test -mod=readonly ./...
mkdir -p target
name=enhance-generator
if [[ "$(go env GOOS)" == windows ]]; then name="$name.exe"; fi
go build -mod=readonly -trimpath -ldflags="-s -w" -o "target/$name" .
echo "Built: $PWD/target/$name"
