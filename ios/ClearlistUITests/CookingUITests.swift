import XCTest

/// Start Cooking on a made-up two-step recipe (`-ClearlistCooking`, ClearList V2 P6-4, P6-5).
final class CookingUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    @MainActor
    private func launch(_ mode: String, _ extra: [String]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.v2.shell", "YES",
                               "-ClearlistCooking", mode] + extra
        app.launch()
        return app
    }

    @MainActor
    private func capture(_ name: String, _ app: XCUIApplication) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    /// The system's question, the first time a timer starts.
    @MainActor
    private func allowAlerts() {
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.buttons["Allow"]
        if allow.waitForExistence(timeout: 3) { allow.tap() }
    }

    /// Plan, timer, kill, carry on, both steps done, end.
    @MainActor
    private func cook(_ style: String) {
        var app = launch("fresh", ["-ClearlistStyle", style])
        let start = app.buttons["cooking-start"]
        XCTAssertTrue(start.waitForExistence(timeout: 30), "the plan is reviewed first")
        capture("Cooking plan \(style)", app)
        start.tap()
        let primary = app.buttons["cooking-primary"]
        XCTAssertTrue(primary.waitForExistence(timeout: 10))
        XCTAssertEqual(primary.label, "Start Timer")
        primary.tap()
        allowAlerts()
        let timer = app.staticTexts["cooking-timer"].firstMatch
        XCTAssertTrue(timer.waitForExistence(timeout: 10))
        capture("Cooking timer \(style)", app)
        app.terminate()

        app = launch("demo", ["-ClearlistStyle", style])
        XCTAssertTrue(app.staticTexts["cooking-timer"].firstMatch.waitForExistence(timeout: 30), "the timer is still running")
        XCTAssertEqual(app.buttons["cooking-primary"].label, "Done")
        app.buttons["cooking-secondary"].tap()
        XCTAssertEqual(app.buttons["cooking-primary"].label, "Resume")
        capture("Cooking paused \(style)", app)
        app.buttons["cooking-primary"].tap()
        app.buttons["cooking-primary"].tap()
        XCTAssertTrue(app.buttons["cooking-undo"].waitForExistence(timeout: 5))
        XCTAssertEqual(app.buttons["cooking-primary"].label, "Start Timer")
        capture("Cooking second step \(style)", app)
        app.buttons["cooking-secondary"].tap()
        XCTAssertTrue(app.staticTexts["Every step is marked done."].waitForExistence(timeout: 5))
        capture("Cooking all done \(style)", app)
        app.buttons["cooking-close"].tap()
        XCTAssertTrue(app.buttons["cooking-bar"].waitForExistence(timeout: 5), "the way back")
        if style == "native" {
            // The bar pushes the page down; it once lay over the Back button and toolbar.
            app.tabBars.buttons["Lists"].tap()
            let navigation = app.navigationBars.firstMatch
            XCTAssertTrue(navigation.waitForExistence(timeout: 5))
            XCTAssertGreaterThanOrEqual(navigation.frame.minY, app.buttons["cooking-bar"].frame.maxY - 1)
        }
        app.buttons["cooking-bar"].tap()
        app.buttons["cooking-more"].tap()
        app.buttons["cooking-end"].tap()
        // The menu's button has the same words as the question's: once it has gone, only the question's is left.
        XCTAssertTrue(app.buttons["cooking-end"].waitForNonExistence(timeout: 5))
        app.buttons["End Cooking"].firstMatch.tap()
        XCTAssertTrue(app.buttons["cooking-bar"].waitForNonExistence(timeout: 5))
    }

    @MainActor func testCookingAloneInNative() { cook("native") }
    @MainActor func testCookingAloneInSoft() { cook("soft") }

    @MainActor
    func testScreensInEveryStyleDarkAndLargestText() {
        var runs: [(String, [String])] = ["native", "ledger", "tint", "soft", "compact"].map { ($0, ["-ClearlistStyle", $0]) }
        runs.append(("dark", ["-ClearlistStyle", "tint", "-clearlist.colorScheme", "dark"]))
        runs.append(("largest", ["-ClearlistStyle", "native", "-UIPreferredContentSizeCategoryName",
                                 "UICTContentSizeCategoryAccessibilityXXXL"]))
        runs.append(("right to left", ["-ClearlistStyle", "soft", "-AppleTextDirection", "YES",
                                       "-NSForceRightToLeftWritingDirection", "YES"]))
        for (name, arguments) in runs {
            let app = launch("shared", arguments)
            let primary = app.buttons["cooking-primary"]
            XCTAssertTrue(primary.waitForExistence(timeout: 30), "\(name): the shared session opens")
            XCTAssertTrue(primary.isHittable, "\(name): the main button is in reach")
            XCTAssertTrue(app.staticTexts["cooking-current"].firstMatch.exists, "\(name): the current step")
            capture("Cooking together \(name)", app)
            app.swipeUp()
            capture("Cooking together \(name), lower", app)
            app.terminate()
        }
    }
}
