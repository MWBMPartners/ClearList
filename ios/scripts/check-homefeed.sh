#!/usr/bin/env bash
# Runs ClearlistTests/HomeFeedVectors.json (V2's Home feed, stock estimate and tab routing) on macOS with `swiftc`, with
# no simulator. Android's HomeFeedVectorsTest reads the same JSON. CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-homefeed-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library \
  -module-cache-path "$output_dir/ModuleCache" \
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
  "$ios_root/Clearlist/UtilitiesHomeFeed.swift" \
  "$ios_root/ClearlistTests/HomeFeedVectorRunner.swift" \
  "$ios_root/scripts/HomeFeedCheck.swift" \
  -o "$output_dir/homefeed-check"
"$output_dir/homefeed-check" "$ios_root/ClearlistTests/HomeFeedVectors.json"
