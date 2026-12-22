#!/usr/bin/env bash
# Runs the destination suggestion, learning and calendar draft rules on macOS with `swiftc`, with no simulator: every
# case in ClearlistTests/DestinationVectors.json. Android's DestinationVectorsTest reads the same JSON.
# CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-destination-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library -swift-version 5 -default-isolation MainActor -O \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationSuggest.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationLearning.swift" \
  "$ios_root/Clearlist/UtilitiesListPurpose.swift" \
  "$ios_root/Clearlist/UtilitiesItemFacts.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesCalendarDraft.swift" \
  "$ios_root/scripts/DestinationLogicCheck.swift" \
  -o "$output_dir/destination-logic-check"
"$output_dir/destination-logic-check" "$ios_root/ClearlistTests/DestinationVectors.json"
