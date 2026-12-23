#!/usr/bin/env bash
# Runs the structured recipe (ClearList V2 Phase 6) on macOS with `swiftc`, with no simulator: the document, reading times
# and JSON-LD, the CookPlan bridge, the week's shopping and the values stored on an item, against every case in ClearlistTests/RecipeDocumentVectors.json
# and MealShoppingVectors.json. Android's RecipeDocumentVectorsTest and MealShoppingVectorsTest read the same JSON.
# CHECK_OUTPUT_DIR keeps the build products elsewhere.
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check recipe-document-check recipe-document-check \
  "$ios_root/Clearlist/UtilitiesRecipeMath.swift" \
  "$ios_root/Clearlist/UtilitiesCookPlan.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeDocument.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeReading.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeCooking.swift" \
  "$ios_root/Clearlist/UtilitiesMealShopping.swift" \
  "$ios_root/Clearlist/UtilitiesPlannedMeal.swift" \
  "$ios_root/scripts/RecipeDocumentLogicCheck.swift"
"$check" "$ios_root/ClearlistTests/RecipeDocumentVectors.json" \
  "$ios_root/ClearlistTests/MealShoppingVectors.json"
