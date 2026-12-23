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

# The widget logic on macOS, with no simulator (docs/widgets/DESIGN.md W43): every case in ClearlistTests/WidgetVectors.json.
run_check widget-logic bash "$ios_root/scripts/check-widgets.sh"

# V2's Home feed on macOS (docs/clearlist-v2/ARCHITECTURE.md A3): every case in ClearlistTests/HomeFeedVectors.json.
run_check home-feed-logic bash "$ios_root/scripts/check-homefeed.sh"

# Recipe scaling and the cooking schedule on macOS: ClearlistTests/RecipeVectors.json and CookPlanVectors.json.
run_check recipe-logic bash "$ios_root/scripts/check-recipes.sh"

# The structured recipe, JSON-LD, the CookPlan bridge and the week's shopping: RecipeDocumentVectors.json and
# MealShoppingVectors.json.
run_check recipe-document-logic bash "$ios_root/scripts/check-recipe-document.sh"

# Where to stay, and what kind of thing a booking is: StayVectors.json and BookingShapeVectors.json.
run_check stay-logic bash "$ios_root/scripts/check-stay.sh"

# Where a captured item could be saved, what is learned, and its calendar entry: DestinationVectors.json.
run_check destination-logic bash "$ios_root/scripts/check-destinations.sh"

# Things of any kind: their details, dates and reminders, what a list is for, places and the item's page:
# ItemFactsVectors.json, ItemDatesVectors.json, ListPurposeVectors.json, PlaceMatchVectors.json, ItemDetailsVectors.json,
# TextBlocksVectors.json.
run_check item-facts-logic bash "$ios_root/scripts/check-item-facts.sh"

# V2's trip copy, trip hub and booking changes: TripCopyVectors.json, TripHubVectors.json and BookingChangeVectors.json.
run_check trips-v2-logic bash "$ios_root/scripts/check-trips-v2.sh"

# The project summary on macOS, with no simulator: every case in ClearlistTests/ProjectVectors.json.
run_check project-logic bash "$ios_root/scripts/check-projects.sh"

# The commands understood with no AI (ClearList V2 P3-4): NativeCommandVectors.json.
run_check command-logic bash "$ios_root/scripts/check-commands.sh"

# What goes with a question to Ask ClearList (V2 P5-1): AskContextVectors.json.
run_check ask-context bash "$ios_root/scripts/check-ask-context.sh"
run_check list-matter bash "$ios_root/scripts/check-list-matter.sh"

# Every widget and Live Activity #Preview, and the in-app gallery, compile; no simulator is booted.
run_check widget-debug-build xcodebuild \
    -jobs "${XCODE_JOBS:-2}" -project Clearlist.xcodeproj -scheme Clearlist \
    -configuration Debug -destination 'generic/platform=iOS Simulator' \
    -derivedDataPath "$check_output/DerivedData" \
    -resultBundlePath "$check_output/widget-debug-build.xcresult" \
    build CODE_SIGNING_ALLOWED=NO

# The tests run with a phone's stack, not the simulator's: a screen too big for a phone fails here (scripts/phone-stack.sh).
run_check ios-test-build xcodebuild \
    -jobs "${XCODE_JOBS:-2}" -project Clearlist.xcodeproj -scheme Clearlist \
    -destination "platform=iOS Simulator,id=$selected_simulator" -destination-timeout 120 \
    -derivedDataPath "$check_output/DerivedData" \
    build-for-testing CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES
run_check phone-stack bash "$ios_root/scripts/phone-stack.sh" \
    "$check_output/DerivedData/Build/Products/Debug-iphonesimulator/Clearlist.app"

run_check ios-tests xcodebuild \
    -jobs "${XCODE_JOBS:-2}" -project Clearlist.xcodeproj -scheme Clearlist \
    -destination "platform=iOS Simulator,id=$selected_simulator" \
    -destination-timeout 120 -parallel-testing-enabled NO \
    -test-timeouts-enabled YES -default-test-execution-time-allowance 300 \
    -maximum-test-execution-time-allowance 300 \
    -only-testing:ClearlistTests -only-testing:ClearlistUITests/ClearlistUITests \
    -only-testing:ClearlistUITests/CrossOutUITests -only-testing:ClearlistUITests/WeatherUITests \
    -only-testing:ClearlistUITests/TripUITests -only-testing:ClearlistUITests/BillUITests \
    -only-testing:ClearlistUITests/BookingUITests \
    -only-testing:ClearlistUITests/TripBillUITests -only-testing:ClearlistUITests/BalancesUITests \
    -only-testing:ClearlistUITests/TripVotesUITests -only-testing:ClearlistUITests/NowNextUITests \
    -only-testing:ClearlistUITests/DayMapUITests -only-testing:ClearlistUITests/OptimiseUITests \
    -only-testing:ClearlistUITests/GrocerySplitUITests \
    -only-testing:ClearlistUITests/RecurringBillsUITests -only-testing:ClearlistUITests/AnalyticsUITests \
    -only-testing:ClearlistUITests/FoldLayoutUITests -only-testing:ClearlistUITests/WideLayoutUITests \
    -only-testing:ClearlistUITests/DuoBarsUITests -only-testing:ClearlistUITests/TravelUITests \
    -only-testing:ClearlistUITests/ScreenSmokeUITests \
    -only-testing:ClearlistUITests/FewerTapsUITests \
    -only-testing:ClearlistUITests/ItineraryFirstUITests \
    -only-testing:ClearlistUITests/TripSetupUITests \
    -only-testing:ClearlistUITests/TripAIUITests -only-testing:ClearlistUITests/TripAISheetUITests \
    -only-testing:ClearlistUITests/MembershipUITests \
    -only-testing:ClearlistUITests/InboxUITests \
    -only-testing:ClearlistUITests/WidgetGalleryUITests \
    -only-testing:ClearlistUITests/V2ShellUITests -only-testing:ClearlistUITests/ProjectUITests \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testFlipClockCountdownShowsInEveryStyleAndAtLargeText \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testFlipClockCountdownInDarkModeAndRightToLeft \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testEveryStyleRunsTheCoreListFlow \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testIconAndColourChangesAListsIcon \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testItemEmojiIsPickedRememberedAndForgotten \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testItemNotesStayAboveKeyboard \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testItemNotesEditingTheMiddleKeepsPosition \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testCompactQuickAddAddsToThePickedList \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testNewListSuggestsAKindFromItsName \
    -only-testing:ClearlistUITests/StylesAndKindsUITests/testStylePickerRestylesTheWholeApp \
    -derivedDataPath "$check_output/DerivedData" \
    -resultBundlePath "$check_output/ios-tests.xcresult" \
    test-without-building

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

# The complications (docs/widgets/DESIGN.md §8.3) are built and embedded through the Watch scheme above: check that the
# extension is inside the Watch app. (Its previews compile with it.)
run_check watch-complications-embedded bash -c '
    app="$1/DerivedData/Build/Products/Debug-watchsimulator/ClearlistWatch Watch App.app"
    test -d "$app/PlugIns/ClearlistWatchWidgets.appex" || { echo "ClearlistWatchWidgets.appex is not embedded in the Watch app"; exit 1; }
    echo "ClearlistWatchWidgets.appex is embedded in the Watch app"
' _ "$check_output"

# Standalone Watch mode is built but off (DESIGN §13). Build it switched on too, so it can't rot while it waits.
run_check watch-standalone-build xcodebuild \
    -jobs "${XCODE_JOBS:-2}" -project Clearlist.xcodeproj -scheme 'ClearlistWatch Watch App' \
    -destination 'generic/platform=watchOS Simulator' \
    -derivedDataPath "$check_output/DerivedDataStandalone" \
    -resultBundlePath "$check_output/watch-standalone-build.xcresult" \
    build CODE_SIGNING_ALLOWED=NO SWIFT_ACTIVE_COMPILATION_CONDITIONS='$(inherited) CLEARLIST_WATCH_STANDALONE'

# The Watch's unit tests need a watchOS simulator; WATCH_SIMULATOR_UDID picks one, else the first available.
watch_simulator="${WATCH_SIMULATOR_UDID:-$(xcrun simctl list devices available --json | python3 -c '
import json, sys
for runtime, entries in sorted(json.load(sys.stdin)["devices"].items()):
    if "watchOS" not in runtime:
        continue
    for device in entries:
        if device.get("isAvailable", False) and device["name"].startswith("Apple Watch"):
            print(device["udid"]); sys.exit()
')}"
run_check watch-tests xcodebuild \
    -jobs "${XCODE_JOBS:-2}" -project Clearlist.xcodeproj -scheme 'ClearlistWatch Watch App' \
    -destination "platform=watchOS Simulator,id=$watch_simulator" \
    -destination-timeout 120 -parallel-testing-enabled NO \
    -only-testing:'ClearlistWatch Watch AppTests' \
    -derivedDataPath "$check_output/DerivedData" \
    -resultBundlePath "$check_output/watch-tests.xcresult" \
    test CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES

printf '\nVerification artifacts: %s\n' "$check_output"
exit "$check_failed"
