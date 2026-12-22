#!/usr/bin/env bash
# Runs the commands understood with no AI (ClearList V2 P3-4) on macOS with `swiftc`, with no simulator: every case in
# ClearlistTests/NativeCommandVectors.json, plus checks over hostile input. Android's NativeCommandVectorsTest reads the
# same JSON. CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-command-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesAppGroup.swift" \
  "$ios_root/Clearlist/UtilitiesTypedAmount.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeMath.swift" \
  "$ios_root/Clearlist/UtilitiesNativeCommand.swift" \
  "$ios_root/scripts/CommandLogicCheck.swift" \
  -o "$output_dir/command-logic-check"
"$output_dir/command-logic-check" "$ios_root/ClearlistTests/NativeCommandVectors.json"
