#!/usr/bin/env bash
# Runs the project summary on macOS with `swiftc`, with no simulator: every case in ClearlistTests/ProjectVectors.json (next
# step, progress, who has what, and the budget; docs/clearlist-v2/ARCHITECTURE.md A5). Android reads the same JSON.
# CHECK_OUTPUT_DIR keeps the build products elsewhere.
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check project-check project-logic-check \
  "$ios_root/Clearlist/UtilitiesProjectSummary.swift" \
  "$ios_root/ClearlistTests/ProjectVectorRunner.swift" \
  "$ios_root/scripts/ProjectLogicCheck.swift"
"$check" "$ios_root/ClearlistTests/ProjectVectors.json"
