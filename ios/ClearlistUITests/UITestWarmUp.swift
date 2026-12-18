import XCTest

/// The UI-test bundle's principal class (`INFOPLIST_KEY_NSPrincipalClass`): it launches the app once, with the
/// arguments every test passes, before the first test of a session.
///
/// Why: when xcodebuild installs the app and a test launches it straight away, the first launch can open before the
/// install has settled, without the test's launch arguments. `-clearlist.skippedAuth YES` is then missing, and the
/// app shows the sign-in screen (seen in about every other single-test run). Only that first launch is affected, and
/// real users never pass launch arguments, so the app itself is not. This launch takes the hit instead of a test.
@objc(ClearlistUITestWarmUp)
final class UITestWarmUp: NSObject, XCTestObservation {
    override init() {
        super.init()
        XCTestObservationCenter.shared.addTestObserver(self)
    }

    func testBundleWillStart(_ testBundle: Bundle) {
        // `TEST_RUNNER_CLEARLIST_NO_WARMUP=1` turns it off, to show what a run does without it.
        guard ProcessInfo.processInfo.environment["CLEARLIST_NO_WARMUP"] == nil else { return }
        MainActor.assumeIsolated { Self.warmUp() }
    }

    /// Launches until the app has the argument, so a launch that raced the install is thrown away and the next one,
    /// which has settled, stands as the proof. The app's welcome screen is the sign that the argument was lost.
    @MainActor
    static func warmUp(attempts: Int = 3) {
        for _ in 0..<attempts {
            let app = XCUIApplication()
            app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9"]
            app.launch()
            let signedOutScreen = app.buttons["Continue Without Signing In"].waitForExistence(timeout: 3)
            app.terminate()
            if !signedOutScreen { return }
        }
    }
}
