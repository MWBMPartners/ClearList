#!/usr/bin/env bash
# Captures the iOS Analytics tab (all eight sections) and the Receipts screens in every style into
# docs/ios-reference/analytics/, as the reference for Android's Analytics and Receipts screenshots. Needs Xcode,
# an iPhone simulator, python3 with Pillow.
#
# Unlike tools/capture_ios_components.sh this drives the app with a UI test (the section picker, the Item Lookup
# field and the receipt cards need taps and swipes), so it builds a scratch copy of the committed ios/ folder
# (`git archive HEAD ios`) with one extra UI test file written into it below. The real ios/ folder is never
# built in or touched. Every launch uses the debug launch arguments `-clearlist.skippedAuth YES -ClearlistGallery
# analytics` (opens the Analytics tab: ios/Clearlist/UtilitiesStyleGallery.swift, ContentView.swift),
# `-ClearlistStyle <style> -clearlist.colorScheme <mode> -AppleLanguages (en-GB) -AppleLocale en_GB`.
#   empty   a fresh install (the app is uninstalled first), no receipts, light only:
#           analytics-empty-<section>-<style>-light, receipts-empty-<style>-light
#   seeded  adds `-clearlist.uiTestSeedReceipts YES` (UITestReceiptSeed in ServicesReceiptMaintenance.swift:
#           "UI Test Superstore" yesterday, "UI Test Corner Shop 🛒" 40 days ago, "UI Test Empty Receipt" 3 days
#           ago, dated from the moment of the first seeded launch on this install), light and dark:
#           analytics-<section>-<style>-<mode>, analytics-<section>-scrolled-… (spending, categories, items,
#           nutrition: one swipe up), analytics-lookup-… ("milk" typed into Item Lookup, keyboard up),
#           analytics-lookup-results-… (keyboard put away), receipts-…, receipt-… (UI Test Superstore),
#           receipt-scrolled-…, receipt-bottom-…, receipt-end-… (one, two, three swipes up)
# <section> is the iOS raw value: overview spending categories stores items nutrition loyaltyPoints household.
# capture-log.txt records when each image was taken: the seed's dates are relative to that clock, so the Android
# screenshots must use the same date (AnalyticsSamples.now). The references in git were taken on 28 October 2026
# between 22:25 and 23:54 London time. Tint has no receipt-end: scrolled to the foot of UI Test Superstore's
# receipt, the app stops responding in Tint, light and dark alike (its main thread busy in SwiftUI's attribute graph,
# sampled), so each test has a time allowance and a hung one ends there.
#
# Usage: tools/capture_ios_analytics.sh [simulator UDID] [pass …]   (default: an iPhone 17 Pro simulator of its own,
#   made for the run and deleted after it; empty then seeded)
#   CAPTURE_STYLES=native,tint CAPTURE_MODES=dark narrow the styles and modes (to recapture a few images on a
#   simulator you pass; running only `seeded` keeps the installed app, so its seeded receipts keep their dates).
set -euo pipefail

android="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
repo="$(git -C "$android" rev-parse --show-toplevel)"
work="$(mktemp -d)"
own_simulator=false
if [ $# -gt 0 ] && [ "$1" != empty ] && [ "$1" != seeded ]; then
  udid="$1"
  shift
else
  # Never a shared simulator: one made for this run.
  runtime="$(xcrun simctl list runtimes available | sed -n 's/^iOS .* - \(com\.apple\.CoreSimulator\.SimRuntime\.iOS-[0-9-]*\)$/\1/p' | tail -1)"
  udid="$(xcrun simctl create clearlist-analytics "iPhone 17 Pro" "$runtime")"
  own_simulator=true
fi
passes=("$@")
[ ${#passes[@]} -gt 0 ] || passes=(empty seeded)
out="$android/docs/ios-reference/analytics"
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
cat > "$work/ios/ClearlistUITests/AnalyticsReferenceCaptureTests.swift" <<'SWIFT'
import XCTest

/// Reference screenshots of Analytics and Receipts for the Android port (android/tools/capture_ios_analytics.sh
/// writes this file into a scratch copy of ios/; it is not part of the app's own tests).
/// The runner reads CAPTURE_DIR (where the full-size PNGs and capture-log.txt go), and optionally
/// CAPTURE_STYLES / CAPTURE_MODES (comma-separated) and CAPTURE_DUMP=1 (writes the accessibility tree once per
/// launch). xcodebuild passes them on from TEST_RUNNER_CAPTURE_DIR and so on.
final class AnalyticsReferenceCaptureTests: XCTestCase {
    private static let sections: [(raw: String, label: String)] = [
        ("overview", "Overview"), ("spending", "Spending"), ("categories", "Categories"), ("stores", "Stores"),
        ("items", "Items"), ("nutrition", "Nutrition"), ("loyaltyPoints", "Points"), ("household", "Household"),
    ]
    /// Sections captured again after one swipe up (Categories for the end of its legend).
    private static let scrolledSections: Set<String> = ["spending", "categories", "items", "nutrition"]
    private static let lookupPlaceholder = "Search for an item..."
    private let settle: TimeInterval = 1.5
    /// Where the section picker sits with the page at the top (read after each launch).
    private var pickerTop: CGFloat = 0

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

    // MARK: Passes

    /// A fresh install with no receipts (the script uninstalls the app first): light only.
    @MainActor
    func testCaptureEmptyAnalytics() {
        for style in styles {
            let app = launch(style: style, mode: "light", seeded: false)
            for section in Self.sections {
                select(section.label, in: app)
                capture("analytics-empty-\(section.raw)-\(style)-light", app: app)
            }
            openReceipts(in: app)
            capture("receipts-empty-\(style)-light", app: app)
            app.terminate()
        }
    }

    // The UITestReceiptSeed receipts, light and dark: one test per style and mode, so an app that stops
    // responding costs only that one.
    @MainActor func testSeededNativeLight() throws { try seeded("native", "light") }
    @MainActor func testSeededNativeDark() throws { try seeded("native", "dark") }
    @MainActor func testSeededLedgerLight() throws { try seeded("ledger", "light") }
    @MainActor func testSeededLedgerDark() throws { try seeded("ledger", "dark") }
    @MainActor func testSeededTintLight() throws { try seeded("tint", "light") }
    @MainActor func testSeededTintDark() throws { try seeded("tint", "dark") }
    @MainActor func testSeededSoftLight() throws { try seeded("soft", "light") }
    @MainActor func testSeededSoftDark() throws { try seeded("soft", "dark") }
    @MainActor func testSeededCompactLight() throws { try seeded("compact", "light") }
    @MainActor func testSeededCompactDark() throws { try seeded("compact", "dark") }

    @MainActor
    private func seeded(_ style: String, _ mode: String) throws {
        guard styles.contains(style), modes.contains(mode) else { throw XCTSkip("\(style)-\(mode) not asked for") }
        let app = launch(style: style, mode: mode, seeded: true)
        let suffix = "\(style)-\(mode)"
        for section in Self.sections {
            scrollToTop(in: app)
            select(section.label, in: app)
            capture("analytics-\(section.raw)-\(suffix)", app: app)
            if Self.scrolledSections.contains(section.raw) {
                app.swipeUp()
                pause()
                capture("analytics-\(section.raw)-scrolled-\(suffix)", app: app)
            }
            if section.raw == "items" { captureLookup(suffix, in: app) }
        }
        scrollToTop(in: app)
        openReceipts(in: app)
        capture("receipts-\(suffix)", app: app)
        let card = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "UI Test Superstore")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 10), "\(suffix): the seeded Superstore receipt is listed")
        card.tap()
        let detail = app.navigationBars.matching(NSPredicate(format: "identifier BEGINSWITH %@", "UI Test Superstore")).firstMatch
        XCTAssertTrue(detail.waitForExistence(timeout: 10), "\(suffix): the receipt opens")
        pause()
        capture("receipt-\(suffix)", app: app)
        for name in ["receipt-scrolled", "receipt-bottom", "receipt-end"] {
            app.swipeUp()
            pause()
            capture("\(name)-\(suffix)", app: app)
        }
        app.terminate()
    }

    // MARK: Steps

    @MainActor
    private func launch(style: String, mode: String, seeded: Bool) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = [
            "-clearlist.skippedAuth", "YES", "-ClearlistGallery", "analytics", "-ClearlistStyle", style,
            "-clearlist.colorScheme", mode, "-AppleLanguages", "(en-GB)", "-AppleLocale", "en_GB",
        ] + (seeded ? ["-clearlist.uiTestSeedReceipts", "YES"] : [])
        app.launch()
        XCTAssertTrue(app.navigationBars["Analytics"].waitForExistence(timeout: 20), "\(style)-\(mode): Analytics opens")
        XCTAssertTrue(sectionButton("Overview", in: app).waitForExistence(timeout: 10))
        Thread.sleep(forTimeInterval: 2.5)
        pickerTop = sectionButton("Overview", in: app).frame.minY
        if environment["CAPTURE_DUMP"] == "1" {
            try? app.debugDescription.write(to: outputDirectory.appendingPathComponent("tree-\(style)-\(mode).txt"),
                                            atomically: true, encoding: .utf8)
        }
        return app
    }

    /// A section picker button (matched by its title, or by a label ending in it).
    @MainActor
    private func sectionButton(_ label: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label == %@ OR label ENDSWITH %@", label, ", \(label)")).firstMatch
    }

    /// Drags the horizontal section picker until `label` is fully on screen, then taps it and lets it settle.
    @MainActor
    private func select(_ label: String, in app: XCUIApplication) {
        let button = sectionButton(label, in: app)
        XCTAssertTrue(button.waitForExistence(timeout: 5), "\(label) is in the section picker")
        let screen = app.frame
        for _ in 0..<6 {
            let frame = button.frame
            guard !button.isHittable || frame.maxX > screen.maxX - 4 || frame.minX < screen.minX + 4 else { break }
            let leftward = frame.midX > screen.midX   // off to the right: drag the row left
            let origin = app.coordinate(withNormalizedOffset: .zero)
            let start = origin.withOffset(CGVector(dx: screen.width * (leftward ? 0.8 : 0.2), dy: frame.midY))
            let end = origin.withOffset(CGVector(dx: screen.width * (leftward ? 0.35 : 0.65), dy: frame.midY))
            start.press(forDuration: 0.05, thenDragTo: end)
            Thread.sleep(forTimeInterval: 0.8)
        }
        XCTAssertTrue(button.isHittable, "\(label) scrolled into view")
        button.tap()
        pause()
    }

    /// Swipes down until the section picker is back where it was at launch (the top of the page).
    @MainActor
    private func scrollToTop(in app: XCUIApplication) {
        let overview = sectionButton("Overview", in: app)
        var swiped = false
        for _ in 0..<6 {
            guard !overview.exists || overview.frame.minY < pickerTop - 2 else { break }
            app.swipeDown()
            swiped = true
            Thread.sleep(forTimeInterval: 0.8)
        }
        if swiped { pause() }
    }

    /// Items' Item Lookup with "milk" typed (keyboard up), then with the keyboard put away and the results on screen.
    @MainActor
    private func captureLookup(_ suffix: String, in app: XCUIApplication) {
        let field = app.textFields.matching(NSPredicate(format: "placeholderValue == %@ OR label == %@",
                                                        Self.lookupPlaceholder, Self.lookupPlaceholder)).firstMatch
        for _ in 0..<4 {
            if field.exists && field.isHittable { break }
            app.swipeUp()
            Thread.sleep(forTimeInterval: 0.8)
        }
        XCTAssertTrue(field.isHittable, "\(suffix): the lookup field is on screen")
        field.tap()
        field.typeText("milk")
        pause()
        capture("analytics-lookup-\(suffix)", app: app)

        let keyReturn = app.keyboards.buttons.matching(NSPredicate(format: "label IN %@", ["return", "Return", "done", "Done"])).firstMatch
        if keyReturn.exists { keyReturn.tap() }
        Thread.sleep(forTimeInterval: 1)
        // Bring the card's top (the title above the field) up under the navigation bar.
        let bar = app.navigationBars["Analytics"]
        let target = (bar.exists ? bar.frame.maxY : 120) + 70
        if field.exists, field.frame.minY > target + 20 {
            let origin = app.coordinate(withNormalizedOffset: .zero)
            let start = origin.withOffset(CGVector(dx: app.frame.width * 0.5, dy: field.frame.minY - 40))
            let end = origin.withOffset(CGVector(dx: app.frame.width * 0.5, dy: target - 40))
            start.press(forDuration: 0.1, thenDragTo: end, withVelocity: .slow, thenHoldForDuration: 0.3)
        }
        pause()
        capture("analytics-lookup-results-\(suffix)", app: app)
    }

    @MainActor
    private func openReceipts(in app: XCUIApplication) {
        let inBar = app.navigationBars["Analytics"].buttons["Receipts"].firstMatch
        let button = inBar.exists ? inBar : app.buttons["Receipts"].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 5))
        button.tap()
        XCTAssertTrue(app.navigationBars["Receipts"].waitForExistence(timeout: 10))
        pause()
    }

    private func pause() { Thread.sleep(forTimeInterval: settle) }

    // MARK: Output

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let screenshot = XCUIScreen.main.screenshot()
        let file = outputDirectory.appendingPathComponent("\(name).png")
        do {
            try screenshot.pngRepresentation.write(to: file, options: .atomic)
        } catch {
            XCTFail("\(name): couldn't write \(file.path): \(error)")
            let attachment = XCTAttachment(screenshot: screenshot)
            attachment.name = name
            attachment.lifetime = .keepAlways
            add(attachment)
        }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd HH:mm:ss zzz"
        let line = "\(formatter.string(from: Date())) \(name).png\n"
        let log = outputDirectory.appendingPathComponent("capture-log.txt")
        if let handle = try? FileHandle(forWritingTo: log) {
            handle.seekToEndOfFile()
            handle.write(Data(line.utf8))
            try? handle.close()
        } else {
            try? line.write(to: log, atomically: true, encoding: .utf8)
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
for pass in "${passes[@]}"; do
  tests=ClearlistUITests/AnalyticsReferenceCaptureTests
  case "$pass" in
    empty) select=(-only-testing:"$tests/testCaptureEmptyAnalytics")
      xcrun simctl uninstall "$udid" com.mwbm.Clearlist ;;
    # testSeeded<Style><Mode>, one per style and mode (those CAPTURE_STYLES/CAPTURE_MODES leave out skip).
    seeded) select=(-only-testing:"$tests" -skip-testing:"$tests/testCaptureEmptyAnalytics") ;;
    *) echo "unknown pass: $pass (empty, seeded)" >&2; exit 2 ;;
  esac
  echo "$pass: started $(date '+%Y-%m-%d %H:%M:%S %Z')"
  # TEST_RUNNER_X reaches the UI test runner as X.
  TEST_RUNNER_CAPTURE_DIR="$shots" TEST_RUNNER_CAPTURE_STYLES="${CAPTURE_STYLES:-}" \
    TEST_RUNNER_CAPTURE_MODES="${CAPTURE_MODES:-}" \
    xcodebuild "${build[@]}" test-without-building -parallel-testing-enabled NO "${select[@]}" \
    -test-timeouts-enabled YES -default-test-execution-time-allowance 240 -maximum-test-execution-time-allowance 300 \
    -resultBundlePath "$work/$pass.xcresult" > "$work/$pass.log" 2>&1 || {
    status=1
    echo "$pass: some steps failed (the images they reached are still kept):" >&2
    grep -E ": error: |Test Case .* failed" "$work/$pass.log" | head -20 >&2 || true
  }
  echo "$pass: finished $(date '+%Y-%m-%d %H:%M:%S %Z')"
done

# 1000 px tall, 256 colours: small enough to keep in git. The log keeps each image's newest capture time.
python3 - "$shots" "$out" <<'PY'
import pathlib, sys
from PIL import Image
shots, out = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
for source in sorted(shots.glob("*.png")):
    image = Image.open(source).convert("RGB")
    image.thumbnail((1000, 1000))
    image.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE).save(out / source.name, optimize=True)
log, new = out / "capture-log.txt", shots / "capture-log.txt"
if new.exists():
    times = {}
    for path in (log, new):
        for line in path.read_text().splitlines() if path.exists() else []:
            stamp, name = line.rsplit(" ", 1)
            times[name] = stamp
    log.write_text("".join(f"{times[name]} {name}\n" for name in sorted(times, key=lambda n: (times[n], n))))
print(f"{len(list(shots.glob('*.png')))} images into {out}")
PY
exit $status
