#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Package or reuse the four canonical Java 8 plugin JARs from a trusted main build.
set -euo pipefail
mode="${1:?usage: ci-plugin-artifact.sh stage|reuse VERSION DIRECTORY}"
version="${2:?missing Agent version}"
dest="${3:?missing artifact directory}"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
commit="$(git rev-parse HEAD)"
plugins=(spring-event spring-event-5.0-5.2 spring-event-5.3-plus threadpool-monitor)
jars=()
for plugin in "${plugins[@]}"; do jars+=("$plugin-plugin-$version.jar"); done
artifact="extension-plugins-agent-$version-packaged"

verify() (
  cd "$1"
  [[ "$(cat COMMIT)" == "$commit" ]]
  # Hash a fixed allowlist, rather than interpreting filenames from an artifact.
  diff -u SHA256SUMS <(sha256sum "${jars[@]}")
  for jar in "${jars[@]}"; do [[ -s "$jar" && -f "$jar" && ! -L "$jar" ]]; done
  [[ "$(find . -mindepth 1 -maxdepth 1 | wc -l)" -eq 6 ]]
)

case "$mode" in
  stage)
    mkdir "$dest"
    for i in "${!plugins[@]}"; do
      cp "plugins/${plugins[$i]}/target/${jars[$i]}" "$dest/"
    done
    printf '%s\n' "$commit" > "$dest/COMMIT"
    (cd "$dest" && sha256sum "${jars[@]}" > SHA256SUMS)
    verify "$dest"
    ;;
  reuse)
    # Only successful main push runs of this repository and workflow, at the
    # exact tagged commit. Never promote arbitrary PR artifacts, caches or tags.
    repo="${GITHUB_REPOSITORY:?missing repository}"
    runs="$(gh api --method GET "repos/$repo/actions/workflows/agent-plugins.yml/runs" \
      -f branch=main -f event=push -f status=success -f head_sha="$commit" -f per_page=100)"
    ids="$(jq -r --arg sha "$commit" --arg repo "$repo" '
      .workflow_runs[] | select(.head_sha == $sha and .head_branch == "main" and
        .event == "push" and .conclusion == "success" and .head_repository.full_name == $repo) | .id' <<< "$runs")"
    while IFS= read -r id; do
      [[ -n "$id" ]] || continue
      artifacts="$(gh api --method GET "repos/$repo/actions/runs/$id/artifacts" -f per_page=100)"
      if ! jq -e --arg name "$artifact" 'any(.artifacts[]; .name == $name and .expired == false)' <<< "$artifacts" >/dev/null; then
        continue
      fi
      temp="$(mktemp -d)"
      trap 'rm -rf "$temp"' EXIT
      gh run download "$id" --repo "$repo" --name "$artifact" --dir "$temp"
      verify "$temp"
      [[ ! -e "$dest" ]]
      mv "$temp" "$dest"
      echo "Reused verified main plugin artifact from run $id at $commit"
      echo "reused=true" >> "$GITHUB_OUTPUT"
      exit 0
    done <<< "$ids"
    echo "No available exact-commit main plugin artifact; package once without tests."
    echo "reused=false" >> "$GITHUB_OUTPUT"
    ;;
  *) echo "Unknown artifact mode: $mode" >&2; exit 1 ;;
esac
