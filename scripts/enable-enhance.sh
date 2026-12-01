#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Apply generated rules only to a disposable Agent copy. Refuse conflicts.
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
cp "${jars[@]}" "$agent/plugins/"
