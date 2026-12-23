#!/usr/bin/env bash
# Runs the destination suggestion, learning and calendar draft rules on macOS with `swiftc`, with no simulator: every
# case in ClearlistTests/DestinationVectors.json. Android's DestinationVectorsTest reads the same JSON.
# CHECK_OUTPUT_DIR keeps the build products elsewhere.
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check destination-check destination-logic-check -swift-version 5 -default-isolation MainActor -O \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationSuggest.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationLearning.swift" \
  "$ios_root/Clearlist/UtilitiesListPurpose.swift" \
  "$ios_root/Clearlist/UtilitiesItemFacts.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesCalendarDraft.swift" \
  "$ios_root/ClearlistTests/VectorCompare.swift" \
  "$ios_root/scripts/DestinationLogicCheck.swift"
"$check" "$ios_root/ClearlistTests/DestinationVectors.json"
