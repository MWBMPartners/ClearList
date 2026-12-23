#!/usr/bin/env bash
# Holds the phone's check of list names to the server's cases (supabase/tests/list-matter-vectors.json), on this Mac.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-list-matter.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library -swift-version 5 -default-isolation MainActor -enable-upcoming-feature NonisolatedNonsendingByDefault -O \
  -target "$(uname -m)-apple-macos26.0" -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesBookingShape.swift" \
  "$ios_root/Clearlist/UtilitiesRecipeJSON.swift" \
  "$ios_root/Clearlist/UtilitiesItemFacts.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationSuggest.swift" \
  "$ios_root/Clearlist/UtilitiesDestinationLearning.swift" \
  "$ios_root/Clearlist/UtilitiesListPurpose.swift" \
  "$ios_root/Clearlist/UtilitiesListDescription.swift" \
  "$ios_root/Clearlist/UtilitiesListMatter.swift" \
  "$ios_root/scripts/ListMatterCheck.swift" \
  -o "$output_dir/list-matter" >&2
"$output_dir/list-matter" "$ios_root/../supabase/tests/list-matter-vectors.json"
