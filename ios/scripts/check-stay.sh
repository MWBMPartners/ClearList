#!/usr/bin/env bash
# Runs the stay planner and the booking shape rules on macOS with `swiftc`, with no simulator: every case in
# ClearlistTests/StayVectors.json and BookingShapeVectors.json. Android's StayVectorsTest and BookingShapeVectorsTest
# read the same JSON, and supabase/tests/booking-shape.test.mjs the second. CHECK_OUTPUT_DIR keeps the build products
# elsewhere.
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check stay-check stay-logic-check -swift-version 5 -default-isolation MainActor -O \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesStayPlanner.swift" \
  "$ios_root/ClearlistTests/VectorCompare.swift" \
  "$ios_root/scripts/StayLogicCheck.swift"
"$check" "$ios_root/ClearlistTests/StayVectors.json" "$ios_root/ClearlistTests/BookingShapeVectors.json"
