#!/usr/bin/env bash
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d /tmp/clearlist-inbox-check.XXXXXX)}"
mkdir -p "$output_dir"
xcrun swiftc -parse-as-library \
  -module-cache-path "$output_dir/ModuleCache" \
  "$ios_root/Clearlist/UtilitiesAppGroup.swift" \
  "$ios_root/scripts/InboxConcurrencyCheck.swift" \
  -o "$output_dir/inbox-concurrency-check"
"$output_dir/inbox-concurrency-check"
