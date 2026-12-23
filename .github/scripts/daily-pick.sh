#!/usr/bin/env bash
# Picks what .github/workflows/daily.yml tests. On main: the newest green build, against the last one that passed,
# or the commit before it (run=0 when a scheduled run finds nothing new). On a branch: its head, against the commit where it left main.
set -euo pipefail
api="repos/$GITHUB_REPOSITORY/actions"

run=1 build=""
if [ "$GITHUB_REF" = refs/heads/main ]; then
  read -r build sha < <(gh api "$api/workflows/build.yml/runs?branch=main&event=push&status=success&per_page=1" \
    --jq '.workflow_runs[0] | "\(.id) \(.head_sha)"')
  if ! [[ "$build" =~ ^[0-9]+$ ]]; then
    echo "::error::No green build of main found."
    exit 1
  fi
  tested=$(bash "$(dirname "$0")/last-tested.sh")
  base=$(git rev-parse "$sha^1")
  if [ -n "$tested" ]; then
    base=$(gh api "$api/runs/$tested" --jq .head_sha)
  fi
  if [ "$tested" = "$build" ] && [ "$GITHUB_EVENT_NAME" = schedule ]; then
    run=0
    echo "::notice::Build run $build already passed."
  fi
else
  sha=$GITHUB_SHA
  base=$(git merge-base origin/main "$sha")
fi
[ "$base" != "$sha" ] || base=""
{
  echo "run=$run"
  echo "build=$build"
  echo "sha=$sha"
  echo "base=$base"
} | tee -a "$GITHUB_OUTPUT"
