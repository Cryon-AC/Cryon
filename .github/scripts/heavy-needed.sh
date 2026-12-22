#!/usr/bin/env bash
# Whether build.yml's heavy jobs (Red team, JMH-budget) must run: writes run=true|false to $GITHUB_OUTPUT.
# Both run only geometry, core and replay. A PR skips them when every file it changes is on the list below, so a new
# folder, the build files and this workflow run them. Everything but a PR (main, by hand) always runs them, and so does
# any doubt (no merge commit, no diff). HEAD is the PR merged into its base: HEAD^1..HEAD is what the PR changes.
set -u
unrelated='^(docs|live-test|platform-spigot18|platform-proxy|proxy-protocol)/|^[^/]+\.md$|^LICENSE$'

run=true
reason="ikke en PR"
if [ "${GITHUB_EVENT_NAME:-}" = pull_request ]; then
  if git rev-parse -q --verify 'HEAD^2' > /dev/null && files=$(git diff --name-only --no-renames 'HEAD^1' HEAD) \
      && [ -n "$files" ]; then
    first=$(grep -vE -m1 "$unrelated" <<< "$files" || true)
    if [ -z "$first" ]; then
      run=false
      reason="PR'en rører hverken geometry, core, replay eller byggefiler"
    else
      reason="PR'en rører $first"
    fi
  else
    reason="PR'ens filer kunne ikke læses"
  fi
fi
echo "run=$run" >> "${GITHUB_OUTPUT:-/dev/stdout}"
echo "Kører: $run ($reason)"
[ "$run" = true ] || echo "Sprunget over: $reason. Kører altid på main." >> "${GITHUB_STEP_SUMMARY:-/dev/stdout}"
