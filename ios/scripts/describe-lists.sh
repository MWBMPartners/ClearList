#!/usr/bin/env bash
# Builds the on-device reading of a list for this Mac (macOS 26 or later) and runs it on the lists given on stdin, one JSON a line
# (scripts/DescribeLists.swift). `--state` says whether the model can run: it needs Apple Intelligence turned on. Nothing is sent.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-describe-lists.XXXXXX)}"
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
  "$ios_root/Clearlist/ServicesListDescriber.swift" \
  "$ios_root/scripts/DescribeLists.swift" \
  -o "$output_dir/describe-lists" >&2
"$output_dir/describe-lists" "$@"
