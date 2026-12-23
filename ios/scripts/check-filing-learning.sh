#!/usr/bin/env bash
# How the app learns where a person files things, on macOS with `swiftc` and no simulator: made-up people file things for
# simulated weeks through the app's own learning code and storage (ClearlistTests/FilingLearningRunner.swift over
# FilingLearningScenarios.json), and this prints how often the right list is offered first after 0, 5, 10, 20 and 50
# filings, then checks the single behaviours and the floors. Android's FilingLearningTest reads the same file.
#   bash ios/scripts/check-filing-learning.sh            the table, and whether everything holds
#   bash ios/scripts/check-filing-learning.sh --exact    the table as floors.json's `exact`, after a change to the rules
# CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-filing-learning-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library -swift-version 5 -default-isolation MainActor -O \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesItemFacts.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationSuggest.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationLearning.swift" \
  "$ios_root/Clearlist/UtilitiesListPurpose.swift" \
  "$ios_root/Clearlist/UtilitiesListTypeWords.swift" \
  "$ios_root/Clearlist/UtilitiesListDescription.swift" \
  "$ios_root/Clearlist/UtilitiesListAccess.swift" \
  "$ios_root/Clearlist/UtilitiesFilingMemory.swift" \
  "$ios_root/ClearlistTests/FilingLearningRunner.swift" \
  "$ios_root/scripts/FilingLearningCheck.swift" \
  -o "$output_dir/filing-learning-check"
"$output_dir/filing-learning-check" "$ios_root/ClearlistTests" "$@"
