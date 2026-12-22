#!/usr/bin/env bash
# Runs V2's trip copy, trip hub, booking change, booking plan and stay draft rules on macOS with `swiftc`, with no simulator: every case in
# ClearlistTests/TripCopyVectors.json, TripHubVectors.json, BookingChangeVectors.json, BookingPlanVectors.json and
# StayDraftVectors.json. Android's TripToolsVectorsTest
# reads the same JSON. CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-trips-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library -swift-version 5 -default-isolation MainActor -O \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesTripDays.swift" \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesBookingChange.swift" \
  "$ios_root/Clearlist/UtilitiesBookingPlan.swift" \
  "$ios_root/Clearlist/UtilitiesNamedID.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesStayPlanner.swift" \
  "$ios_root/Clearlist/UtilitiesTravelPoint.swift" \
  "$ios_root/Clearlist/UtilitiesStayDraft.swift" \
  "$ios_root/Clearlist/UtilitiesTripCopy.swift" \
  "$ios_root/Clearlist/UtilitiesTripHub.swift" \
  "$ios_root/scripts/TripsLogicCheck.swift" \
  -o "$output_dir/trips-logic-check"
"$output_dir/trips-logic-check" "$ios_root/ClearlistTests/TripCopyVectors.json" \
  "$ios_root/ClearlistTests/TripHubVectors.json" "$ios_root/ClearlistTests/BookingChangeVectors.json" \
  "$ios_root/ClearlistTests/BookingPlanVectors.json" "$ios_root/ClearlistTests/StayDraftVectors.json"
