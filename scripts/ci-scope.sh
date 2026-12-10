#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Decide whether CI's macOS job runs, and print macos=true or macos=false (CI appends it to $GITHUB_OUTPUT).
#
#   scripts/ci-scope.sh <event> <ref> <base-sha>
#
# macOS runners are the scarce ones and the merge queue tests the exact commit that lands, so:
#   pull_request  runs unless every changed file is one the macOS job never reads (docs, the changelog, other workflows)
#   push to main  skips when the macOS job already passed on this commit, as it has for one the merge queue landed, and
#                 the cache key's inputs are unchanged; a commit that bypassed the queue runs, and so does one whose
#                 run has a new cache to save
#   anything else (the merge queue, a manual run, another branch) always runs
# A base that cannot be diffed, or a check-run lookup that fails, runs the job. Reads the changed files from git, so
# HEAD must be checked out and <base-sha> fetched. The push rule reads GITHUB_REPOSITORY, GITHUB_SHA, GH_TOKEN and
# CHECK, the macOS job's name.
set -euo pipefail

event="${1:?event}"
ref="${2:?ref}"
base="${3:-}"

# Files the macOS job never reads. The Linux job checks the changelog fragments on every run.
inert='^(docs/|changelog\.d/|\.github/|\.claude/|([^/]+/)*[^/]+\.md$|LICENSE$|\.gitignore$)'
gating='^(\.github/workflows/ci\.yml$|\.github/actions/|scripts/ci-scope\.sh$)'
# Inputs of the cache key in meshtastic/.github's kotlin-toolchain-setup action.
cache_key='(^|/)(kotlin|project\.yaml|module\.yaml|[^/]*\.module-template\.yaml|libs\.versions\.toml|plugin\.yaml)$'

emit() {
  echo "macos=$1"
  echo "macOS job: run=$1 ($2)" >&2
  exit 0
}

case "$event" in
  pull_request) ;;
  push) [ "$ref" = refs/heads/main ] || emit true "push to $ref" ;;
  *) emit true "$event" ;;
esac

if [ -z "$base" ] || [ "$base" = 0000000000000000000000000000000000000000 ] || ! git cat-file -e "$base^{commit}" 2>/dev/null; then
  emit true "no base to diff against"
fi
# --no-renames lists a moved file under both paths, so moving code into docs/ does not read as a docs change.
changed="$(git diff --name-only --no-renames "$base" HEAD)"
[ -n "$changed" ] || emit true "no changed files"

has() { grep -Eq "$1" <<<"$changed"; }

# A passed run of the macOS job on this exact commit. A skipped one does not count, or a push would vouch for itself.
tested() {
  local name passed
  name=$(jq -rn --arg n "${CHECK:?}" '$n | @uri') || return 1
  passed=$(gh api "repos/${GITHUB_REPOSITORY:?}/commits/${GITHUB_SHA:?}/check-runs?check_name=$name&status=completed&per_page=100" \
    --jq '[.check_runs[] | select(.conclusion == "success" and .app.slug == "github-actions")] | length' 2>/dev/null) || return 1
  [ "$passed" -gt 0 ] 2>/dev/null
}

case "$event" in
  pull_request)
    read_by_macos="$(grep -Ev "$inert" <<<"$changed" || true)"
    if [ -n "$read_by_macos" ] || has "$gating"; then
      emit true "the pull request changes files the macOS job reads"
    fi
    emit false "the merge queue runs it"
    ;;
  push)
    if has "$cache_key" || has "$gating"; then
      emit true "the cache key or the workflow changed"
    fi
    if tested; then
      emit false "the macOS job passed on this commit"
    fi
    emit true "no passed macOS job on this commit"
    ;;
esac
