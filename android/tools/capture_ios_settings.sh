#!/usr/bin/env bash
# Captures the iOS Settings sheet (ios/Clearlist/ViewsSettingsView.swift) and the Currency picker it pushes
# (ViewsCurrencyPickerView.swift) in every style, light and dark, into docs/ios-reference/settings/, as the reference
# for Android's Settings screenshots. Needs Xcode, an iPhone simulator, python3 with Pillow.
#
# Like tools/capture_ios_analytics.sh it drives the app with a UI test (the form has to be scrolled, the AI switch and
# the list-type menu tapped), so it builds a scratch copy of the committed ios/ folder (`git archive HEAD ios`) with
# one extra UI test file written into it below. The real ios/ folder is never built in or touched. Every launch uses
# the debug launch arguments `-clearlist.skippedAuth YES -ClearlistGallery settings` (Home opens the Settings sheet:
# ios/Clearlist/UtilitiesStyleGallery.swift, ViewsHomeView.swift:197-202) with `-ClearlistStyle <style>
# -clearlist.colorScheme <mode> -AppleLanguages (en-GB) -AppleLocale en_GB`. Nobody is signed in (the gallery has no
# account), so the Account section is the signed-out one. Per style and mode:
#   settings-<n>    the sheet at the top (0), then after each swipe up (1, 2, …) to the foot of the form
#   settings-ai     AI & Automation switched on (its five switches and AI Shortcuts Pack), then switched off again
#   settings-type   the Default List Type menu open (closed again by choosing Grocery, the default)
#   currency        Appearance ▸ Currency pushed: the common currencies and the footer
#   currency-all    the same after a swipe up: All Currencies
#   currency-search "yen" typed into the search field
#
# Shared List Alerts shows only signed in, which this capture's gallery never is: tools/ios_gallery_alerts.patch forces
# it on in a copy of `git archive HEAD ios` (its preferences the gallery's: "Items given to me" on, "Items others
# collect" off; notifications not asked for yet, so "Turn On Notifications" shows), and `-ClearlistGallery
# settings-alerts` opens Settings as `settings` does. Captured as the components' screens are (tools/
# capture_ios_components.sh's loop, launch arguments only), into docs/ios-reference/settings/settings-alerts-*.
#
# Usage: tools/capture_ios_settings.sh [simulator UDID]   (default: an iPhone 17 Pro simulator of its own, made for
#   the run and deleted after it). CAPTURE_STYLES=native,tint CAPTURE_MODES=dark narrow the styles and modes.
set -euo pipefail

android="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
repo="$(git -C "$android" rev-parse --show-toplevel)"
work="$(mktemp -d)"
own_simulator=false
if [ $# -gt 0 ]; then
  udid="$1"
else
  # Never a shared simulator: one made for this run.
  runtime="$(xcrun simctl list runtimes available | sed -n 's/^iOS .* - \(com\.apple\.CoreSimulator\.SimRuntime\.iOS-[0-9-]*\)$/\1/p' | tail -1)"
  udid="$(xcrun simctl create clearlist-settings "iPhone 17 Pro" "$runtime")"
  own_simulator=true
fi
out="$android/docs/ios-reference/settings"
shots="$work/shots"
mkdir -p "$out" "$shots"
cleanup() {
  xcrun simctl status_bar "$udid" clear 2> /dev/null || true
  xcrun simctl shutdown "$udid" 2> /dev/null || true
  if $own_simulator; then xcrun simctl delete "$udid" 2> /dev/null || true; fi
  rm -rf "$work"
}
trap cleanup EXIT

# The committed iOS code, plus the capture test (ClearlistUITests is a synchronized group: the file joins the
# UI test target as it is).
git -C "$repo" archive HEAD ios | tar -x -C "$work"
cat > "$work/ios/ClearlistUITests/SettingsReferenceCaptureTests.swift" <<'SWIFT'
import XCTest

/// Reference screenshots of Settings for the Android port (android/tools/capture_ios_settings.sh writes this file
/// into a scratch copy of ios/; it is not part of the app's own tests). The runner reads CAPTURE_DIR, and optionally
/// CAPTURE_STYLES / CAPTURE_MODES (comma-separated); xcodebuild passes them on from TEST_RUNNER_CAPTURE_DIR and so on.
final class SettingsReferenceCaptureTests: XCTestCase {
    private let settle: TimeInterval = 1.5
    /// Swipes from the top of the form to its foot, at most (the last captures repeat once it stops moving).
    private let maxSwipes = 8

    private var environment: [String: String] { ProcessInfo.processInfo.environment }
    private var outputDirectory: URL {
        URL(fileURLWithPath: environment["CAPTURE_DIR"] ?? NSTemporaryDirectory(), isDirectory: true)
    }
    private func list(_ key: String, _ fallback: [String]) -> [String] {
        guard let value = environment[key], !value.isEmpty else { return fallback }
        return value.split(separator: ",").map { String($0).trimmingCharacters(in: .whitespaces) }
    }
    private var styles: [String] { list("CAPTURE_STYLES", ["native", "ledger", "tint", "soft", "compact"]) }
    private var modes: [String] { list("CAPTURE_MODES", ["light", "dark"]) }

    override func setUpWithError() throws {
        continueAfterFailure = true
        try FileManager.default.createDirectory(at: outputDirectory, withIntermediateDirectories: true)
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // One test per style and mode, so an app that stops responding costs only that one.
    @MainActor func testNativeLight() throws { try capture("native", "light") }
    @MainActor func testNativeDark() throws { try capture("native", "dark") }
    @MainActor func testLedgerLight() throws { try capture("ledger", "light") }
    @MainActor func testLedgerDark() throws { try capture("ledger", "dark") }
    @MainActor func testTintLight() throws { try capture("tint", "light") }
    @MainActor func testTintDark() throws { try capture("tint", "dark") }
    @MainActor func testSoftLight() throws { try capture("soft", "light") }
    @MainActor func testSoftDark() throws { try capture("soft", "dark") }
    @MainActor func testCompactLight() throws { try capture("compact", "light") }
    @MainActor func testCompactDark() throws { try capture("compact", "dark") }

    @MainActor
    private func capture(_ style: String, _ mode: String) throws {
        guard styles.contains(style), modes.contains(mode) else { throw XCTSkip("\(style)-\(mode) not asked for") }
        let suffix = "\(style)-\(mode)"
        let app = launch(style: style, mode: mode)

        shot("settings-0-\(suffix)")
        for page in 1...maxSwipes {
            app.swipeUp()
            pause()
            shot("settings-\(page)-\(suffix)")
        }

        scrollToTop(in: app)
        let ai = app.switches.matching(NSPredicate(format: "label BEGINSWITH %@", "Enable AI & Automation")).firstMatch
        if reveal(ai, in: app) {
            ai.switches.firstMatch.exists ? ai.switches.firstMatch.tap() : ai.tap()
            pause()
            // The five switches open below it: bring the section's top near the top of the sheet.
            drag(ai, toY: 180, in: app)
            pause()
            shot("settings-ai-\(suffix)")
            ai.switches.firstMatch.exists ? ai.switches.firstMatch.tap() : ai.tap()
            pause()
        }

        let type = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Default List Type")).firstMatch
        if reveal(type, in: app) {
            drag(type, toY: 420, in: app)
            pause()
            type.tap()
            pause()
            shot("settings-type-\(suffix)")
            let grocery = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Grocery")).firstMatch
            if grocery.waitForExistence(timeout: 3) { grocery.tap() } else { app.tap() }
            pause()
        }

        scrollToTop(in: app)
        let currency = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Currency")).firstMatch
        if reveal(currency, in: app) {
            currency.tap()
            XCTAssertTrue(app.navigationBars["Currency"].waitForExistence(timeout: 10), "\(suffix): Currency opens")
            pause()
            shot("currency-\(suffix)")
            app.swipeUp()
            pause()
            shot("currency-all-\(suffix)")
            // iOS 26 floats the picker's search field at the foot (Home's own field is still in the tree).
            let search = app.searchFields["Search currencies"]
            if search.waitForExistence(timeout: 3) {
                search.tap()
                search.typeText("yen")
                pause()
                shot("currency-search-\(suffix)")
            }
        }
        app.terminate()
    }

    // MARK: Steps

    @MainActor
    private func launch(style: String, mode: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = [
            "-clearlist.skippedAuth", "YES", "-ClearlistGallery", "settings", "-ClearlistStyle", style,
            "-clearlist.colorScheme", mode, "-AppleLanguages", "(en-GB)", "-AppleLocale", "en_GB",
        ]
        app.launch()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 20), "\(style)-\(mode): Settings opens")
        Thread.sleep(forTimeInterval: 2.5)
        return app
    }

    /// Drags the form up a third of the screen at a time (a fling can carry a row past the bar) until [element] is on
    /// screen, then back down if it went by; false when it never shows.
    @MainActor
    private func reveal(_ element: XCUIElement, in app: XCUIApplication) -> Bool {
        let origin = app.coordinate(withNormalizedOffset: .zero)
        let x = app.frame.width * 0.5
        func onScreen() -> Bool { element.exists && element.isHittable && element.frame.minY > 140 }
        func drag(by distance: CGFloat) {
            let start = origin.withOffset(CGVector(dx: x, dy: app.frame.height * 0.6))
            let end = origin.withOffset(CGVector(dx: x, dy: app.frame.height * 0.6 - distance))
            start.press(forDuration: 0.1, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.3)
            Thread.sleep(forTimeInterval: 0.6)
        }
        for _ in 0..<(maxSwipes * 3) {
            if onScreen() { return true }
            drag(by: app.frame.height / 3)
        }
        for _ in 0..<(maxSwipes * 3) {
            if onScreen() { return true }
            drag(by: -app.frame.height / 4)
        }
        let shown = onScreen()
        XCTAssertTrue(shown, "\(element) is on screen")
        return shown
    }

    /// Drags the form so that [element]'s top sits at [y] points from the top of the screen.
    @MainActor
    private func drag(_ element: XCUIElement, toY y: CGFloat, in app: XCUIApplication) {
        guard element.exists else { return }
        let from = element.frame.minY
        guard abs(from - y) > 20 else { return }
        let origin = app.coordinate(withNormalizedOffset: .zero)
        let x = app.frame.width * 0.5
        let start = origin.withOffset(CGVector(dx: x, dy: from))
        let end = origin.withOffset(CGVector(dx: x, dy: y))
        start.press(forDuration: 0.1, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.3)
    }

    @MainActor
    private func scrollToTop(in app: XCUIApplication) {
        for _ in 0..<(maxSwipes + 2) {
            app.swipeDown()
            Thread.sleep(forTimeInterval: 0.5)
        }
        pause()
    }

    private func pause() { Thread.sleep(forTimeInterval: settle) }

    // MARK: Output

    @MainActor
    private func shot(_ name: String) {
        let screenshot = XCUIScreen.main.screenshot()
        let file = outputDirectory.appendingPathComponent("\(name).png")
        do {
            try screenshot.pngRepresentation.write(to: file, options: .atomic)
        } catch {
            XCTFail("\(name): couldn't write \(file.path): \(error)")
        }
    }
}
SWIFT

build=(-project "$work/ios/Clearlist.xcodeproj" -scheme Clearlist -configuration Debug
  -destination "platform=iOS Simulator,id=$udid" -derivedDataPath "$work/dd")
xcodebuild -jobs 2 "${build[@]}" build-for-testing CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES \
  > "$work/build.log" 2>&1 || { tail -40 "$work/build.log"; exit 1; }

xcrun simctl boot "$udid" 2> /dev/null || true
xcrun simctl bootstatus "$udid" -b > /dev/null
xcrun simctl status_bar "$udid" override --time 9:41 --dataNetwork wifi --wifiBars 3 --cellularBars 4 \
  --batteryState charged --batteryLevel 100

status=0
echo "started $(date '+%Y-%m-%d %H:%M:%S %Z')"
# TEST_RUNNER_X reaches the UI test runner as X.
TEST_RUNNER_CAPTURE_DIR="$shots" TEST_RUNNER_CAPTURE_STYLES="${CAPTURE_STYLES:-}" \
  TEST_RUNNER_CAPTURE_MODES="${CAPTURE_MODES:-}" \
  xcodebuild "${build[@]}" test-without-building -parallel-testing-enabled NO \
  -only-testing:ClearlistUITests/SettingsReferenceCaptureTests \
  -test-timeouts-enabled YES -default-test-execution-time-allowance 300 -maximum-test-execution-time-allowance 400 \
  -resultBundlePath "$work/settings.xcresult" > "$work/settings.log" 2>&1 || {
  status=1
  echo "some steps failed (the images they reached are still kept):" >&2
  grep -E ": error: |Test Case .* failed" "$work/settings.log" | head -20 >&2 || true
}
echo "finished $(date '+%Y-%m-%d %H:%M:%S %Z')"

# 1000 px tall, 256 colours: small enough to keep in git. A scrolled capture identical to the one before it (the
# form had already reached its foot) is dropped, so settings-<n> ends at the foot.
python3 - "$shots" "$out" <<'PY'
import hashlib, pathlib, re, sys
from PIL import Image
shots, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
kept = 0
previous = {}
def page(path):
    match = re.match(r"settings-(\d+)-(.*)\.png$", path.name)
    return (match.group(2), int(match.group(1))) if match else None
for source in sorted(shots.glob("*.png"), key=lambda p: page(p) or (p.name, -1)):
    image = Image.open(source).convert("RGB")
    key = page(source)
    if key is not None:
        digest = hashlib.sha256(image.tobytes()).hexdigest()
        if key[1] > 0 and previous.get(key[0]) == digest:
            continue
        previous[key[0]] = digest
    image.thumbnail((1000, 1000))
    image.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE).save(out / source.name, optimize=True)
    kept += 1
print(f"{kept} images into {out}")
PY
exit $status
