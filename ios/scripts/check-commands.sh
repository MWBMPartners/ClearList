#!/usr/bin/env bash
# Runs the commands understood with no AI (ClearList V2 P3-4) on macOS with `swiftc`, with no simulator: every case in
# ClearlistTests/NativeCommandVectors.json, plus checks over hostile input. Android's NativeCommandVectorsTest reads the
# same JSON. CHECK_OUTPUT_DIR keeps the build products elsewhere.
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check command-check command-logic-check \
  "$ios_root/Clearlist/UtilitiesAppGroup.swift" \
  "$ios_root/Clearlist/UtilitiesTypedAmount.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeMath.swift" \
  "$ios_root/Clearlist/UtilitiesNativeCommand.swift" \
  "$ios_root/scripts/CommandLogicCheck.swift"
"$check" "$ios_root/ClearlistTests/NativeCommandVectors.json"
