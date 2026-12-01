#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
jar="$root/tools/enhance-generator/target/enhance-generator.jar"

has_input=false
has_config=false
has_output=false
has_agent=false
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
        --agent-home) has_agent=true; expect_value=true ;;
        --agent-options) expect_value=true ;;
        --dry-run) dry_run=true ;;
        --help|-h)
            cat <<'EOF'
Usage: generate-enhance.sh [--jar APP.jar | --classes DIR] [--config RULES.yml] [--output DIR] [--agent-home AGENT_DIR] [--agent-options OPTIONS] [--dry-run]
Defaults (relative to repository root):
  --jar     demo/target/extension-demo.jar
  --config  config/enhance.yml
  --output  demo/target/enhance
Repeat --jar/--classes to scan multiple inputs. --dry-run does not write generated files.
Default Demo inputs prepare a temporary Agent with the same settings as start.sh.
For explicit application inputs, pass the actual target --agent-home.
If the application uses -javaagent:...=OPTIONS, pass the same string via --agent-options.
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
[[ -f "$jar" ]] || { echo "Build the generator first: bash scripts/build.sh -pl tools/enhance-generator" >&2; exit 1; }
if ! $has_agent; then
    if $has_input; then
        echo "Explicit application inputs require --agent-home with the actual target Agent directory." >&2
        exit 1
    fi
    temp="$(mktemp -d)"
    trap 'rm -rf "$temp"' EXIT
    source "$root/scripts/prepare-demo-agent.sh"
    prepare_demo_agent "$temp/agent"
    set -- "$@" --agent-home "$temp/agent"
    java -jar "$jar" "$@"
else
    exec java -jar "$jar" "$@"
fi
