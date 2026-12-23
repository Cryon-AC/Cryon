#!/usr/bin/env bash
# Prints the run id of the newest build of main that passed the daily checks (daily.yml), or nothing if none has.
# Reads only daily.yml's own runs on main: an artifact with the same name from any other run doesn't count.
set -euo pipefail
api="repos/$GITHUB_REPOSITORY/actions"
runs=$(gh api "$api/workflows/daily.yml/runs?branch=main&status=success&per_page=30" \
  --jq '.workflow_runs[] | select(.event == "schedule" or .event == "workflow_dispatch") | .id')
for run in $runs; do
  build=$(gh api "$api/runs/$run/artifacts?per_page=100" \
    --jq '[.artifacts[].name | select(test("^tested-[0-9]+$"))][0] // empty | ltrimstr("tested-")')
  if [ -n "$build" ]; then
    echo "$build"
    exit 0
  fi
done
