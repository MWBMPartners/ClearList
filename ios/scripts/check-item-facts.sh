#!/usr/bin/env bash
# Runs the rules for things of any kind on macOS with `swiftc`, with no simulator: every case in
# ClearlistTests/ItemFactsVectors.json, ItemDatesVectors.json, ListPurposeVectors.json, PlaceMatchVectors.json,
# ItemDetailsVectors.json, TextBlocksVectors.json and AmountSignVectors.json (iPhone only), and the filing rules at 2,000 lists and 20,000 items. Android's tests
# of the same names (ItemFactsVectorsTest and so on) read the same JSON. CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-item-facts-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library -swift-version 5 -default-isolation MainActor -O \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesItemFacts.swift" \
  "$ios_root/Clearlist/UtilitiesItemDates.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationSuggest.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationLearning.swift" \
  "$ios_root/Clearlist/UtilitiesListPurpose.swift" \
  "$ios_root/Clearlist/UtilitiesListTypeWords.swift" \
  "$ios_root/Clearlist/UtilitiesListDescription.swift" \
  "$ios_root/Clearlist/UtilitiesTravelPoint.swift" \
  "$ios_root/Clearlist/UtilitiesPlaceMatch.swift" \
  "$ios_root/Clearlist/UtilitiesItemDetailsLayout.swift" \
  "$ios_root/Clearlist/UtilitiesTextBlocks.swift" \
  "$ios_root/Clearlist/UtilitiesAmountSigns.swift" \
  "$ios_root/scripts/UniversalAnswers.swift" \
  "$ios_root/scripts/ItemFactsLogicCheck.swift" \
  -o "$output_dir/item-facts-logic-check"
"$output_dir/item-facts-logic-check" "$ios_root/ClearlistTests"
