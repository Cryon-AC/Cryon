#!/usr/bin/env bash
# Picks the build that .github/workflows/testbuild.yml posts: RUN_ID, or the newest build of main that
# passed the daily checks (daily.yml; the newest green build as long as no build has).
# AUTOMATIC=1 (after the dev log) skips a build that was already posted and any post within 12 hours of the last one.
# The last post is the newest artifact testbuild-posted, whose file holds the build's run id. An API error fails the job
# instead of risking a second post.
set -euo pipefail
api="repos/$GITHUB_REPOSITORY/actions"

if [ -z "${RUN_ID:-}" ]; then
  RUN_ID=$(bash "$(dirname "$0")/last-tested.sh")
fi
if [ -z "$RUN_ID" ]; then
  echo "::warning::No build has passed the daily checks yet: posting the newest green build."
  RUN_ID=$(gh api "$api/workflows/build.yml/runs?branch=main&event=push&status=success&per_page=1" \
    --jq '.workflow_runs[0].id // empty')
fi
if ! [[ "$RUN_ID" =~ ^[0-9]+$ ]]; then
  echo "::error::No green build of main found (run id '$RUN_ID')."
  exit 1
fi

last=$(gh api "$api/artifacts?name=testbuild-posted&per_page=100" \
  --jq '[.artifacts[] | select(.expired | not)] | max_by(.created_at) // empty | "\(.workflow_run.id) \(.created_at)"')
recent="" posted=""
if [ -n "$last" ]; then
  if [ $(( $(date +%s) - $(date -d "${last#* }" +%s) )) -lt $(( 12 * 3600 )) ]; then
    recent=1
  fi
  dir=$(mktemp -d)
  gh run download "${last%% *}" -R "$GITHUB_REPOSITORY" -n testbuild-posted -D "$dir"
  posted=$(tr -dc '0-9' < "$dir/testbuild-posted.txt")
fi

post=1
if [ -n "${AUTOMATIC:-}" ] && { [ -n "$recent" ] || [ "$posted" = "$RUN_ID" ]; }; then
  echo "::notice::Nothing posted: build run $RUN_ID, last posted run ${posted:-none} (${last#* })."
  post=""
fi

gh api "$api/runs/$RUN_ID" > run.json
if ! jq -e '.event == "push" and .head_branch == "main" and .conclusion == "success"' run.json > /dev/null; then
  echo "::error::Run $RUN_ID is not a green build of main."
  exit 1
fi
{
  echo "post=$post"
  echo "recent=$recent"
  echo "id=$RUN_ID"
  jq -r '"number=\(.run_number)", "sha=\(.head_sha)", "url=\(.html_url)",
         "artifact=Cryon-build\(.run_number)-\(.head_sha[:7])"' run.json
} >> "$GITHUB_OUTPUT"
