#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
binary="$root/tools/enhance-generator/target/enhance-generator"
if [[ ! -x "$binary" && -x "$binary.exe" ]]; then binary="$binary.exe"; fi

has_input=false
has_config=false
has_output=false
dry_run=false
expect_value=false
for arg in "$@"; do
    if $expect_value; then
        [[ "$arg" != --* ]] || { echo "Missing value before $arg" >&2; exit 1; }
        expect_value=false
        continue
    fi
    case "$arg" in
        --jar|--classes) has_input=true; expect_value=true ;;
        --config) has_config=true; expect_value=true ;;
        --output) has_output=true; expect_value=true ;;
        --dry-run) dry_run=true ;;
        --help|-h)
            cat <<'EOF'
Usage: generate-enhance.sh [--jar APP.jar | --classes DIR] [--config RULES.yml] [--output DIR] [--dry-run]
Defaults (relative to repository root):
  --jar     demo/target/extension-demo.jar
  --config  config/enhance.yml
  --output  demo/target/enhance
Repeat --jar/--classes to scan multiple inputs. --dry-run does not write generated files.
No Agent installation is needed to generate rules.
Explicit paths are relative to the current working directory.
EOF
            exit 0 ;;
        *) echo "Unknown option: $arg" >&2; exit 1 ;;
    esac
done
if $expect_value; then echo "Missing option value" >&2; exit 1; fi
if ! $has_input; then set -- "$@" --jar "$root/demo/target/extension-demo.jar"; fi
if ! $has_config; then set -- "$@" --config "$root/config/enhance.yml"; fi
if ! $has_output && ! $dry_run; then set -- "$@" --output "$root/demo/target/enhance"; fi
if [[ ! -x "$binary" ]]; then
    binary="$(command -v enhance-generator || true)"
    [[ -n "$binary" ]] || { echo "Build the generator: bash scripts/build-generator.sh, or install a GitHub Actions binary on PATH." >&2; exit 1; }
fi
exec "$binary" "$@"
