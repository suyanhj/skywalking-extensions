#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Apply generated rules and properties only to a disposable Agent copy. Refuse plugin conflicts.
set -euo pipefail
[[ $# -eq 2 ]] || { echo "Usage: enable-enhance.sh AGENT_DIR GENERATED_DIR" >&2; exit 1; }
agent="$1"
generated="$2"
[[ -f "$agent/config/agent.config" && -f "$generated/plugins.list" && -f "$generated/agent.properties" ]]
[[ -s "$generated/plugins.list" ]] || exit 0
shopt -s nullglob
# Unmanaged installed plugins can match the same classes. Never overwrite them.
for name in apm-spring-annotation-plugin apm-customize-enhance-plugin; do
    for dir in plugins activations; do
        installed=("$agent/$dir/$name"*.jar)
        [[ ${#installed[@]} -eq 0 ]] || { echo "Existing $name in $dir; use a clean Agent copy." >&2; exit 1; }
    done
done
jars=()
while IFS= read -r name; do
    case "$name" in apm-spring-annotation-plugin|apm-customize-enhance-plugin) ;; *) exit 1 ;; esac
    matches=("$agent/optional-plugins/$name"*.jar)
    [[ ${#matches[@]} -eq 1 ]] || { echo "Expected one official optional plugin: $name" >&2; exit 1; }
    jars+=("${matches[0]}")
done < "$generated/plugins.list"
# The official config may already contain a default Spring Annotation property.
# Replace only generated keys, append missing keys, and preserve Java Properties escaping.
config="$agent/config/agent.config"
temp="$(mktemp)"
trap 'rm -f "$temp"' EXIT
awk '
function key(line) {
    sub(/^[[:space:]]+/, "", line)
    if (line ~ /^[#!]/ || line == "") return ""
    sub(/[[:space:]=:].*$/, "", line)
    return line
}
FILENAME == ARGV[1] {
    k = key($0)
    if (k == "") next
    if (k != "plugin.springannotation.classname_match_regex" &&
        k != "plugin.customize.enhance_file") exit 1
    if (!(k in properties)) order[++count] = k
    properties[k] = $0
    next
}
{
    k = key($0)
    if (k in properties) {
        if (!(k in written)) print properties[k]
        written[k] = 1
    } else print
}
END {
    for (i = 1; i <= count; i++) {
        k = order[i]
        if (!(k in written)) print properties[k]
    }
}
' "$generated/agent.properties" "$config" > "$temp"
cp "${jars[@]}" "$agent/plugins/"
cat "$temp" > "$config"
