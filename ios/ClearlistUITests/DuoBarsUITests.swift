import XCTest
import Darwin

/// Bars down the side on iPhone Duo. These fold and unfold the simulator with
/// the duo_fold helper (it posts the hinge event Device Hub's slider posts), so
/// they run only on an iPhone Duo simulator given the helper's path:
///
///     xcodebuild test … TEST_RUNNER_DUO_FOLD=/path/to/duo_fold
///
/// and skip everywhere else, so a run on any other device stays green.
final class DuoBarsUITests: XCTestCase {
    private var helper: String?

    override func setUpWithError() throws {
        continueAfterFailure = false
        let environment = ProcessInfo.processInfo.environment
        let isDuo = environment["SIMULATOR_MODEL_IDENTIFIER"] == "iPhone19,4"
            || (environment["SIMULATOR_DEVICE_NAME"] ?? "").contains("Duo")
        try XCTSkipUnless(isDuo, "Only an iPhone Duo stands its bars down the side")
        helper = environment["DUO_FOLD"]
        try XCTSkipIf(helper == nil, "Pass TEST_RUNNER_DUO_FOLD=<path to duo_fold> to fold the simulator")
        unfold()
        addTeardownBlock { [weak self] in self?.unfold() }
    }

    /// A custom style (Soft) stands its bar in a rail on the edge Apple's bars
    /// take. Open, the rail beside the list carries the list's buttons and the
    /// Lists/Analytics switch; closed, the list fills the outer display and its
    /// rail just its buttons, and back on Lists the rail has the switch again.
    @MainActor
    func testCustomStyleRailFollowsTheFold() throws {
        let app = launch(style: "soft", screen: "list")
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 10))

        let rail = app.otherElements["style-rail"]
        XCTAssertTrue(rail.waitForExistence(timeout: 5), "Open flat, the list has a rail")
        XCTAssertTrue(rail.buttons["Share list"].exists, "with the list's buttons")
        XCTAssertTrue(rail.buttons["Analytics"].exists, "and the tab switch, Lists being beside it")
        let width = app.windows.firstMatch.frame.width
        XCTAssertGreaterThan(rail.frame.minX, width * 0.75, "down the trailing side")
        capture("Open: the rail beside the list", app: app)

        fold("set", "0")
        XCTAssertTrue(waitUntil(timeout: 10) { app.windows.firstMatch.frame.width < width * 0.7 },
                      "Closed, the app moves to the outer display")
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5), "The list stays open")
        XCTAssertTrue(waitUntil { rail.buttons["Share list"].exists }, "and keeps its rail")
        XCTAssertFalse(rail.buttons["Analytics"].exists, "without the tab switch, which belongs to Lists here")
        capture("Closed: the list's rail", app: app)
    }

    /// Native's buttons are the bar's own items, so the system stands them in
    /// its strip down the side of the outer display, after Back.
    @MainActor
    func testNativeButtonsStandInTheSystemsStrip() throws {
        fold("set", "0")
        let app = launch(style: "native", screen: "list")
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 10))
        let share = app.buttons["Share list"]
        let more = app.buttons["More options"]
        XCTAssertTrue(share.waitForExistence(timeout: 5))
        XCTAssertTrue(more.exists)
        let window = app.windows.firstMatch.frame
        XCTAssertGreaterThan(share.frame.minX, window.maxX - 100, "Share stands in the strip on the trailing edge")
        XCTAssertGreaterThan(more.frame.minY, share.frame.minY, "More below it")
        XCTAssertFalse(app.otherElements["style-rail"].exists, "Native draws no rail of its own")
        capture("Closed, Native: Share and More in the system's strip", app: app)
    }

    // MARK: Helpers

    @MainActor
    private func launch(style: String, screen: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-ClearlistGallery", screen, "-ClearlistStyle", style]
        app.launch()
        return app
    }

    /// Flat open with the crease running down, the pose the tests start from.
    private func unfold() {
        fold("set", "180")
        Thread.sleep(forTimeInterval: 1)
        // An orientation posted while the hinge moves can be dropped: post it twice.
        fold("orient", "portrait")
        Thread.sleep(forTimeInterval: 1)
        fold("orient", "portrait")
        Thread.sleep(forTimeInterval: 1)
    }

    /// Runs the duo_fold helper inside the simulator, as `simctl spawn` would.
    @discardableResult
    private func fold(_ arguments: String...) -> Int32 {
        guard let helper else { return -1 }
        var pid: pid_t = 0
        let argv: [UnsafeMutablePointer<CChar>?] = ([helper] + arguments).map { strdup($0) } + [nil]
        defer { argv.forEach { free($0) } }
        guard posix_spawn(&pid, helper, nil, nil, argv, environ) == 0 else { return -1 }
        var status: Int32 = 0
        waitpid(pid, &status, 0)
        Thread.sleep(forTimeInterval: 1.5)
        return status
    }

    @MainActor
    private func waitUntil(timeout: TimeInterval = 5, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.2))
        }
        return condition()
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
