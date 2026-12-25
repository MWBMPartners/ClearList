#!/usr/bin/env bash
# Runs ClearlistTests/HomeFeedVectors.json (V2's Home feed, stock estimate and tab routing) on macOS with `swiftc`, with
# no simulator. Android's HomeFeedVectorsTest reads the same JSON. CHECK_OUTPUT_DIR keeps the build products elsewhere.
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check homefeed-check homefeed-check \
  "$ios_root/Clearlist/ModelsItemRules.swift" \
  "$ios_root/Clearlist/UtilitiesWidgetModels.swift" \
  "$ios_root/Clearlist/UtilitiesAppGroup.swift" \
  "$ios_root/Clearlist/UtilitiesStyleCore.swift" \
  "$ios_root/Clearlist/UtilitiesShellTab.swift" \
  "$ios_root/Clearlist/UtilitiesTripDays.swift" \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesBookingChange.swift" \
  "$ios_root/Clearlist/UtilitiesBookingPlan.swift" \
  "$ios_root/Clearlist/UtilitiesNamedID.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesStayPlanner.swift" \
  "$ios_root/Clearlist/UtilitiesTravelPoint.swift" \
  "$ios_root/Clearlist/UtilitiesStayDraft.swift" \
  "$ios_root/Clearlist/UtilitiesProjectSummary.swift" \
  "$ios_root/Clearlist/UtilitiesItemFacts.swift" \
  "$ios_root/Clearlist/UtilitiesListPurpose.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationLearning.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationSuggest.swift" \
  "$ios_root/Clearlist/UtilitiesListTidy.swift" \
  "$ios_root/Clearlist/UtilitiesHomeFeed.swift" \
  "$ios_root/ClearlistTests/HomeFeedVectorRunner.swift" \
  "$ios_root/scripts/HomeFeedCheck.swift"
"$check" "$ios_root/ClearlistTests/HomeFeedVectors.json"
