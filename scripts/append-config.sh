#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
set -euo pipefail
if [[ $# -ne 1 || ! -f "$1" ]]; then
    echo "Usage: bash scripts/append-config.sh /path/to/agent.config" >&2
    exit 1
fi
target="$1"
template="$(dirname "$0")/../config/agent.config"
# Match active properties by exact key, not by comments or substring.
# An existing plugin switch means its configuration is managed by the user.
missing="$(awk '
function key(line) {
    sub(/^[[:space:]]+/, "", line)
    if (line ~ /^[#!]/ || line == "") return ""
    sub(/[[:space:]=:].*$/, "", line)
    return line
}
FILENAME == ARGV[1] { if (key($0) != "") existing[key($0)] = 1; next }
{
    k = key($0)
    if (k !~ /^plugin\.(springevent|springthreadpool)\./) next
    group = k
    sub(/\.[^.]+$/, "", group)
    if (!(group ".active" in existing) && !(k in existing)) print
}
' "$target" "$template")"
if [[ -n "$missing" ]]; then
    printf '\n# SkyWalking Extensions\n%s\n' "$missing" >> "$target"
fi
