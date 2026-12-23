#!/usr/bin/env bash
source "$(dirname "${BASH_SOURCE[0]}")/check-lib.sh"
build_check inbox-check inbox-concurrency-check \
  "$ios_root/Clearlist/UtilitiesAppGroup.swift" \
  "$ios_root/scripts/InboxConcurrencyCheck.swift"
"$check"
