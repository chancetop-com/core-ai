#!/usr/bin/env bash
# Reruns the failed jobs of RUN_ID when every one of them only failed because no runner picked it up.
#
# RUN_ID              workflow run to inspect (required)
# RUN_ATTEMPT         attempt to inspect, defaults to the latest one
# MAX_RERUNS          give up after this many reruns, defaults to 3
# DRY_RUN             "true" prints the decision without rerunning anything
# GITHUB_REPOSITORY   owner/name
set -euo pipefail

repo="${GITHUB_REPOSITORY:?}"
run_id="${RUN_ID:?}"
max_reruns="${MAX_RERUNS:-3}"
dry_run="${DRY_RUN:-false}"

read -r workflow_id run_number latest_attempt < <(
  gh api "repos/$repo/actions/runs/$run_id" --jq '"\(.workflow_id) \(.run_number) \(.run_attempt)"')
attempt="${RUN_ATTEMPT:-$latest_attempt}"

leave() {
  echo "decision=leave run=$run_id attempt=$attempt reason=$1"
  exit 0
}

if [ "$dry_run" != "true" ] && [ "$latest_attempt" -gt "$attempt" ]; then leave "already rerun by someone"; fi

# a matrix value can put line breaks into the job name, so keep its first line only
failed_jobs=$(gh api --paginate "repos/$repo/actions/runs/$run_id/attempts/$attempt/jobs?per_page=100" \
  --jq '.jobs[] | select(.conclusion != "success" and .conclusion != "skipped") | "\(.id) \(.name | split("\n")[0])"')
[ -n "$failed_jobs" ] || leave "no failed job"

while read -r job_id job_name; do
  messages=$(gh api "repos/$repo/check-runs/$job_id/annotations" --jq '.[].message')
  case "$messages" in
    *"was not acquired by Runner"*) echo "no runner: $job_name" ;;
    *) leave "real failure in $job_name" ;;
  esac
done <<< "$failed_jobs"

[ "$attempt" -le "$max_reruns" ] || leave "already rerun $max_reruns times"

if [ "$dry_run" = "true" ]; then
  echo "decision=rerun run=$run_id attempt=$attempt (dry run)"
  exit 0
fi

# Finishing an old release after a newer one would publish it as the latest version.
newer=$(gh api "repos/$repo/actions/workflows/$workflow_id/runs?per_page=30" \
  --jq "[.workflow_runs[] | select(.run_number > $run_number and .conclusion != \"skipped\")] | length")
[ "$newer" -eq 0 ] || leave "a newer run of the same workflow exists"

gh api --method POST "repos/$repo/actions/runs/$run_id/rerun-failed-jobs" --silent
echo "decision=rerun run=$run_id attempt=$attempt"
