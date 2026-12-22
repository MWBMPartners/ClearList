#!/usr/bin/env bash
# Runs the stay planner and the booking shape rules on macOS with `swiftc`, with no simulator: every case in
# ClearlistTests/StayVectors.json and BookingShapeVectors.json. Android's StayVectorsTest and BookingShapeVectorsTest
# read the same JSON, and supabase/tests/booking-shape.test.mjs the second. CHECK_OUTPUT_DIR keeps the build products
# elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-stay-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library -swift-version 5 -default-isolation MainActor -O \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesStayPlanner.swift" \
  "$ios_root/scripts/StayLogicCheck.swift" \
  -o "$output_dir/stay-logic-check"
"$output_dir/stay-logic-check" "$ios_root/ClearlistTests/StayVectors.json" "$ios_root/ClearlistTests/BookingShapeVectors.json"
