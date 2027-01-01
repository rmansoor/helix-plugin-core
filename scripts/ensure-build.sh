#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 CrossWalk Data
# SPDX-License-Identifier: Apache-2.0
#
# After a release, makes sure the helix-plugin-core workflow has run on the commit main ended on, and reports its result
# (CWBA-1451). The release pushes over SSH with the release deploy key, and a push made that way starts the workflow by
# itself (the last releases of the sibling repos show it); a push made with GITHUB_TOKEN would not. So this script first
# waits for that run, and only when none appears does it start one with workflow_dispatch, trying 3 times with a wait
# between (as helix-connectors does, CWBA-1438). It never starts a second run when one exists.
#
#   scripts/ensure-build.sh <branch> <commit> <version>
#
# It then waits for the run to finish and exits 1 when the run did not succeed or none could be started. The tag and the
# release exist by then, so the job summary ($GITHUB_STEP_SUMMARY) says so, and that the release must not be run again.
# Settings (the defaults are for the release job; the tests set others):
#   PUSH_RUN_WAIT  seconds to wait for the run the push starts        (default 90)
#   DISPATCH_WAITS seconds to wait after the first and second dispatch (default "15 45")
#   RUN_WAIT       seconds to wait for the run to finish               (default 1500)
#   POLL           seconds between looks                               (default 10)
#   GH             the gh command                                      (default gh)
set -uo pipefail

branch=${1:?usage: ensure-build.sh <branch> <commit> <version>}
sha=${2:?commit}
version=${3:?version}
wf=helix-plugin-core.yml
gh_cmd=${GH:-gh}
poll=${POLL:-10}
read -r -a waits <<< "${DISPATCH_WAITS:-15 45}"
tries=$((${#waits[@]} + 1))

summary() { if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then printf '%s\n' "$@" >> "$GITHUB_STEP_SUMMARY"; fi; }

# The newest run of the workflow on this commit: "<id> <event> <url>", or nothing
find_run() {
  "$gh_cmd" run list --workflow "$wf" --branch "$branch" --commit "$sha" --limit 5 \
    --json databaseId,event,url --jq '.[0] | select(. != null) | "\(.databaseId) \(.event) \(.url)"' 2>/dev/null
}

# Waits up to $1 seconds for a run on the commit
wait_for_run() {
  local limit=$1 waited=0 run
  while :; do
    run=$(find_run)
    if [ -n "$run" ]; then echo "$run"; return 0; fi
    ((waited >= limit)) && return 1
    sleep "$poll"; waited=$((waited + poll))
  done
}

fail() {
  echo "::error::$1"
  summary "### The build on $branch after the $version release needs a look" "" "$1" "" \
    "**$version is released** (the tag and the GitHub release exist). **Do not run this release again.**" \
    "Start the build by hand if none ran: \`gh workflow run $wf --ref $branch\`."
  exit 1
}

run=$(wait_for_run "${PUSH_RUN_WAIT:-90}") || run=""
how="started by the release push"
if [ -z "$run" ]; then
  echo "::notice::No run started by the push of $sha; starting $wf on $branch"
  dispatched=false
  for ((n = 1; n <= tries; n++)); do
    if "$gh_cmd" workflow run "$wf" --ref "$branch"; then dispatched=true; break; fi
    if ((n < tries)); then
      echo "::warning::$wf did not start on $branch (try $n of $tries); trying again in ${waits[n-1]} s"
      sleep "${waits[n-1]}"
    fi
  done
  $dispatched || fail "$wf could not be started on $branch after $tries tries, so the release commits are not tested."
  run=$(wait_for_run 120) || run=""
  [ -n "$run" ] || fail "$wf was started on $branch but no run on $sha appeared (did $branch move on?)."
  how="started by workflow_dispatch"
fi

read -r id _ url <<< "$run"
echo "Build run $id ($how): $url"
waited=0
while :; do
  state=$("$gh_cmd" run view "$id" --json status,conclusion --jq '"\(.status) \(.conclusion)"' 2>/dev/null || echo "unknown ")
  case "$state" in
    "completed success") summary "### Build on $branch after $version: passed" "" "Run [$id]($url), $how, on \`${sha:0:9}\`."; exit 0 ;;
    completed*) fail "The build on $branch after the $version release ended as \"${state#completed }\": $url" ;;
  esac
  ((waited >= ${RUN_WAIT:-1500})) && fail "The build on $branch after the $version release had not finished after ${RUN_WAIT:-1500} s: $url"
  sleep "$poll"; waited=$((waited + poll))
done
