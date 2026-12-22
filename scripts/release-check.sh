#!/usr/bin/env bash
# Every check a release needs, on this Mac: GitHub's own checks aren't used (docs/clearlist-v2/BLOCKERS.md B11).
# Usage: bash scripts/release-check.sh [output dir outside the repository]
# ONLY="backend web" runs some of: repo backend edge web parity ios android codeql.
# It deploys nothing, calls no live service and reads no secret. A step that can't run counts as failed, never as passed.
set -uo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"
out="${1:-${TMPDIR:-/tmp}/clearlist-release-$(date +%Y%m%d-%H%M%S)}"
mkdir -p "$out" && out="$(cd "$out" && pwd)"
case "$out/" in "$root/"*) echo "The output dir must be outside the repository" >&2; exit 2 ;; esac
only=" ${ONLY:-repo backend edge web parity ios android codeql} "
summary="$out/summary.txt"
printf 'commit %s\nstarted %s\n' "$(git rev-parse HEAD)" "$(date -u +%Y-%m-%dT%H:%MZ)" > "$summary"

# run <group> <name> <command…>
run() {
  local group="$1" name="$2" began=$SECONDS; shift 2
  [[ "$only" == *" $group "* ]] || return 0
  printf 'Running %s\n' "$name"
  if "$@" > "$out/$name.log" 2>&1; then
    printf 'pass  %-14s %ss\n' "$name" $((SECONDS - began)) | tee -a "$summary"
  else
    printf 'FAIL  %-14s %ss  %s\n' "$name" $((SECONDS - began)) "$out/$name.log" | tee -a "$summary"
  fi
}

run repo clean-tree bash -c 'test -z "$(git status --porcelain)" || { git status --short; exit 1; }'
# These three don't depend on each other, so they run side by side.
{
  run backend backend-install npm ci --prefix supabase/tests --ignore-scripts
  # One file at a time: each starts its own Postgres.
  run backend backend node --test --test-concurrency=1 proxy/*.test.mjs supabase/tests/*.test.mjs
} &
run edge edge-types deno check --frozen --config supabase/functions/deno.json supabase/functions/*/index.ts &
{
  run web web-install npm ci --prefix web --ignore-scripts
  run web web-tests npm test --prefix web
  run web web-build npm run build --prefix web
} &
wait
# The heavy builds go one at a time: two at once run this Mac out of memory.
# The Swift and Kotlin rules give the same answers to random questions; a new seed each day.
run parity parity bash ios/scripts/parity/run.sh "$out/parity" "$(date +%Y%m%d)" 1
run ios ios env CHECK_OUTPUT_DIR="$out/ios" bash ios/scripts/check.sh
# The style check runs on its own first, from scratch: a Gradle process shared between worktrees was seen reporting another
# worktree's result.
run android android bash -c 'cd android && ./gradlew --no-daemon --no-build-cache --rerun-tasks ktlintCheck --continue && ./gradlew check --continue'
run codeql codeql bash -c '"${CODEQL_SCAN:?set CODEQL_SCAN to the CodeQL script}" "$1" "$2"' _ "$root" "$out/codeql"

[[ "$only" == " repo backend edge web parity ios android codeql " ]] || echo "PARTIAL: only$only" | tee -a "$summary"
grep -q '^FAIL' "$summary"; failed=$((! $?))
if ((failed)); then echo "NOT READY" | tee -a "$summary"; else echo "All of the above passed" | tee -a "$summary"; fi
echo "Results: $summary"
exit "$failed"
