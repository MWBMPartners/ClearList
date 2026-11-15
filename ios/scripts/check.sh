#!/usr/bin/env bash
# Local and CI verification. Override SIMULATOR_UDID to choose an available
# iPhone running iOS 26.2+, and CHECK_OUTPUT_DIR to retain logs elsewhere.
# XCODE_JOBS defaults to 2 to keep compiler memory use predictable.
set -euo pipefail

ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ios_root"
check_output="${CHECK_OUTPUT_DIR:-$ios_root/build/check-$(date +%Y%m%d-%H%M%S)-$$}"
mkdir -p "$check_output"
check_output="$(cd "$check_output" && pwd)"
xcodebuild -version > "$check_output/xcode-version.log"
xcrun simctl list devices available --json > "$check_output/simulators.json"

selected_simulator="$(python3 - "$check_output/simulators.json" "${SIMULATOR_UDID:-}" <<'PY'
import json
import re
import sys

with open(sys.argv[1], encoding="utf-8") as source:
    devices = json.load(source)["devices"]
requested = sys.argv[2]
candidates = []
for runtime, entries in devices.items():
    match = re.fullmatch(r"com\.apple\.CoreSimulator\.SimRuntime\.iOS-(\d+)-(\d+)(?:-(\d+))?", runtime)
    if not match:
        continue
    version = tuple(int(part or 0) for part in match.groups())
    if version < (26, 2, 0):
        continue
    for device in entries:
        if not device.get("isAvailable", False) or not device["name"].startswith("iPhone"):
            continue
        if requested and device["udid"].lower() != requested.lower():
            continue
        candidates.append((version, device["state"] == "Booted", device["name"], device["udid"]))
if not candidates:
    detail = f" matching SIMULATOR_UDID={requested}" if requested else ""
    sys.exit(f"No available iPhone simulator with iOS 26.2 or newer{detail}. Install a compatible runtime in Xcode Settings > Components.")
version, _, name, udid = max(candidates)
print(f"Using {name} (iOS {'.'.join(map(str, version))}, {udid})", file=sys.stderr)
print(udid)
PY
)"

check_failed=0
run_check() {
    local check_name="$1"
    shift
    printf '\nRunning %s\n' "$check_name"
    if "$@" 2>&1 | tee "$check_output/$check_name.log"; then
        printf '%s passed\n' "$check_name"
    else
        check_failed=1
        printf '%s failed; see %s\n' "$check_name" "$check_output/$check_name.log" >&2
    fi
}

run_check ios-tests xcodebuild \
    -jobs "${XCODE_JOBS:-2}" -project Clearlist.xcodeproj -scheme Clearlist \
    -destination "platform=iOS Simulator,id=$selected_simulator" \
    -destination-timeout 120 -parallel-testing-enabled NO \
    -test-timeouts-enabled YES -default-test-execution-time-allowance 180 \
    -maximum-test-execution-time-allowance 180 \
    -only-testing:ClearlistTests -only-testing:ClearlistUITests/ClearlistUITests \
    -only-testing:ClearlistUITests/CrossOutUITests -only-testing:ClearlistUITests/WeatherUITests \
    -only-testing:ClearlistUITests/TripUITests -only-testing:ClearlistUITests/BillUITests \
    -only-testing:ClearlistUITests/BookingUITests \
    -only-testing:ClearlistUITests/TripBillUITests -only-testing:ClearlistUITests/BalancesUITests \
    -only-testing:ClearlistUITests/TripVotesUITests -only-testing:ClearlistUITests/NowNextUITests \
    -only-testing:ClearlistUITests/DayMapUITests -only-testing:ClearlistUITests/OptimiseUITests \
    -only-testing:ClearlistUITests/GrocerySplitUITests \
    -only-testing:ClearlistUITests/RecurringBillsUITests -only-testing:ClearlistUITests/AnalyticsUITests \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testFlipClockCountdownShowsInEveryStyleAndAtLargeText \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testFlipClockCountdownInDarkModeAndRightToLeft \
    -derivedDataPath "$check_output/DerivedData" \
    -resultBundlePath "$check_output/ios-tests.xcresult" \
    test CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES

run_check ios-release xcodebuild \
    -jobs "${XCODE_JOBS:-2}" -project Clearlist.xcodeproj -scheme Clearlist \
    -configuration Release -destination 'generic/platform=iOS' \
    -derivedDataPath "$check_output/DerivedData" \
    -resultBundlePath "$check_output/ios-release.xcresult" \
    build CODE_SIGNING_ALLOWED=NO

run_check watch-build xcodebuild \
    -jobs "${XCODE_JOBS:-2}" -project Clearlist.xcodeproj -scheme 'ClearlistWatch Watch App' \
    -destination 'generic/platform=watchOS Simulator' \
    -derivedDataPath "$check_output/DerivedData" \
    -resultBundlePath "$check_output/watch-build.xcresult" \
    build CODE_SIGNING_ALLOWED=NO

printf '\nVerification artifacts: %s\n' "$check_output"
exit "$check_failed"
