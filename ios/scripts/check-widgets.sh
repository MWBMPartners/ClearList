#!/usr/bin/env bash
# Runs the widget logic on macOS with `swiftc`, with no simulator (docs/widgets/DESIGN.md W43, §11.1): every case in
# ClearlistTests/WidgetVectors.json (rules to capabilities, the List, Today, Group, Chores and Inbox models, timelines,
# relevance, the style resolver, Live Activity fallback rows and the colour tokens) and the snapshot v2 round trip.
# Android's WidgetVectorsTest reads the same JSON. CHECK_OUTPUT_DIR keeps the build products elsewhere.
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check widget-check widget-logic-check \
  "$ios_root/Clearlist/ModelsItemRules.swift" \
  "$ios_root/Clearlist/UtilitiesWidgetModels.swift" \
  "$ios_root/Clearlist/UtilitiesAppGroup.swift" \
  "$ios_root/Clearlist/UtilitiesStyleCore.swift" \
  "$ios_root/ClearlistTests/WidgetVectorRunner.swift" \
  "$ios_root/scripts/WidgetLogicCheck.swift"
"$check" "$ios_root/ClearlistTests/WidgetVectors.json"
