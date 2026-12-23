#!/usr/bin/env bash
# Holds the phone's check of list names to the server's cases (supabase/tests/list-matter-vectors.json), on this Mac.
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check list-matter list-matter -swift-version 5 -default-isolation MainActor -enable-upcoming-feature NonisolatedNonsendingByDefault -O \
  -target "$(uname -m)-apple-macos26.0" \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesItemFacts.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationSuggest.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationLearning.swift" \
  "$ios_root/Clearlist/UtilitiesListPurpose.swift" \
  "$ios_root/Clearlist/UtilitiesListDescription.swift" \
  "$ios_root/Clearlist/UtilitiesListMatter.swift" \
  "$ios_root/scripts/ListMatterCheck.swift" >&2
"$check" "$ios_root/../supabase/tests/list-matter-vectors.json"
