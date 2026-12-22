#!/usr/bin/env bash
# Runs the project summary on macOS with `swiftc`, with no simulator: every case in ClearlistTests/ProjectVectors.json (next
# step, progress, who has what, and the budget; docs/clearlist-v2/ARCHITECTURE.md A5). Android reads the same JSON.
# CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-project-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesProjectSummary.swift" \
  "$ios_root/ClearlistTests/ProjectVectorRunner.swift" \
  "$ios_root/scripts/ProjectLogicCheck.swift" \
  -o "$output_dir/project-logic-check"
"$output_dir/project-logic-check" "$ios_root/ClearlistTests/ProjectVectors.json"
