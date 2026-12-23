#!/usr/bin/env bash
# Runs the recipe and cooking logic (ClearList V2 Phase 6) on macOS with `swiftc`, with no simulator: every case in
# ClearlistTests/RecipeVectors.json and CookPlanVectors.json, plus checks over many generated plans and lines. Android's
# RecipeVectorsTest and CookPlanVectorsTest read the same JSON. CHECK_OUTPUT_DIR keeps the build products elsewhere.
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check recipe-check recipe-logic-check \
  "$ios_root/Clearlist/UtilitiesRecipeMath.swift" \
  "$ios_root/Clearlist/UtilitiesCookPlan.swift" \
  "$ios_root/scripts/RecipeLogicCheck.swift"
"$check" "$ios_root/ClearlistTests/RecipeVectors.json" "$ios_root/ClearlistTests/CookPlanVectors.json"
