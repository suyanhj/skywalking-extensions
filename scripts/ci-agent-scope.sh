#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
# Separate validation from publication. Only PR/manual runs execute tests.
set -euo pipefail
agent=true
validate=false
test_java=false
full=false
integration=false
package=false
case "$EVENT" in
  pull_request)
    validate=true
    test_java=true
    full="${FULL_MATRIX:-false}"
    integration="${SELECTOR_INTEGRATION:-false}"
    if [[ "$full" != true && "$integration" != true ]]; then
      agent=false
      git diff --name-only --no-renames -z "$BASE_SHA...$HEAD_SHA" > "$RUNNER_TEMP/agent-changes"
      while IFS= read -r -d '' path; do
        case "$path" in
          tools/enhance-generator/*|plugins/*|docker/agent/*|demo/*|scripts/*|config/*|pom.xml|.github/workflows/agent-plugins.yml)
            agent=true
            break
            ;;
        esac
      done < "$RUNNER_TEMP/agent-changes"
    fi
    ;;
  workflow_dispatch)
    validate=true
    case "${TEST_SCOPE:-basic}" in
      basic) test_java=true ;;
      full-matrix) test_java=true; full=true ;;
      selector-integration) integration=true ;;
      all) test_java=true; full=true; integration=true ;;
      *) echo "Unknown test scope: $TEST_SCOPE" >&2; exit 1 ;;
    esac
    ;;
  push) package=true ;;
  create)
    case "$GITHUB_REF" in
      refs/tags/v*) package=true ;;
      refs/tags/generator-v*) ;;
      *) echo "Not a release tag: $GITHUB_REF" >&2; exit 1 ;;
    esac
    ;;
  *) echo "Unknown workflow event: $EVENT" >&2; exit 1 ;;
esac
for key in agent validate test_java full integration package; do
  printf '%s=%s\n' "$key" "${!key}" >> "$GITHUB_OUTPUT"
done
