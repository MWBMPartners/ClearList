#!/usr/bin/env bash
# Runs the choice of what goes with a question to Ask ClearList (V2 P5-1) on macOS with `swiftc`, with no simulator: every case in
# ClearlistTests/AskContextVectors.json, plus checks over any question. Android's AskContextVectorsTest reads the
# same JSON. CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-ask-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesAppGroup.swift" \
  "$ios_root/Clearlist/UtilitiesTypedAmount.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeMath.swift" \
  "$ios_root/Clearlist/UtilitiesNativeCommand.swift" \
  "$ios_root/Clearlist/UtilitiesAskContext.swift" \
  "$ios_root/scripts/AskContextCheck.swift" \
  -o "$output_dir/ask-context-check"
"$output_dir/ask-context-check" "$ios_root/ClearlistTests/AskContextVectors.json"
