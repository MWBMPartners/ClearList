#!/usr/bin/env bash
# Runs the structured recipe (ClearList V2 Phase 6) on macOS with `swiftc`, with no simulator: the document, reading times
# and JSON-LD, the CookPlan bridge, the week's shopping and the values stored on an item, against every case in ClearlistTests/RecipeDocumentVectors.json
# and MealShoppingVectors.json. Android's RecipeDocumentVectorsTest and MealShoppingVectorsTest read the same JSON.
# CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-recipe-document-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesRecipeMath.swift" \
  "$ios_root/Clearlist/UtilitiesCookPlan.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeDocument.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeReading.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeCooking.swift" \
  "$ios_root/Clearlist/UtilitiesMealShopping.swift" \
  "$ios_root/Clearlist/UtilitiesPlannedMeal.swift" \
  "$ios_root/scripts/RecipeDocumentLogicCheck.swift" \
  -o "$output_dir/recipe-document-check"
"$output_dir/recipe-document-check" "$ios_root/ClearlistTests/RecipeDocumentVectors.json" \
  "$ios_root/ClearlistTests/MealShoppingVectors.json"
