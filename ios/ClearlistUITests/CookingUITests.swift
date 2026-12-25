import XCTest

/// Start Cooking on a made-up two-step recipe (`-ClearlistCooking`, ClearList V2 P6-4, P6-5).
final class CookingUITests: UITestCase {
    @MainActor
    private func launch(_ mode: String, _ extra: [String]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.v2.shell", "YES",
                               "-ClearlistCooking", mode] + extra
        app.launch()
        return app
    }

    /// The system's question, the first time a timer starts.
    @MainActor
    private func allowAlerts() {
        let springboard = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        let allow = springboard.buttons["Allow"]
        if allow.waitForExistence(timeout: 3) { allow.tap() }
    }

    /// Straight to the first step with its timer ready; the timer goes on through a kill and behind the next step.
    @MainActor
    private func cook(_ style: String) {
        var app = launch("fresh", ["-ClearlistStyle", style])
        let button = app.buttons["cooking-timer-button"]
        XCTAssertTrue(button.waitForExistence(timeout: 30), "no form first")
        XCTAssertEqual(button.label, "Start 10 Min Timer", "the recipe's own time")
        capture("Cooking first step \(style)", app)
        button.tap()
        allowAlerts()
        XCTAssertTrue(button.wait(for: \.label, toEqual: "Pause", timeout: 10))
        app.terminate()

        app = launch("demo", ["-ClearlistStyle", style])
        XCTAssertTrue(button.waitForExistence(timeout: 30))
        XCTAssertEqual(button.label, "Pause", "the timer is still running")
        button.tap()
        XCTAssertTrue(button.wait(for: \.label, toEqual: "Resume", timeout: 5))
        capture("Cooking paused \(style)", app)
        button.tap()
        XCTAssertTrue(button.wait(for: \.label, toEqual: "Pause", timeout: 5))

        app.buttons["cooking-forward"].tap()
        XCTAssertTrue(button.wait(for: \.label, toEqual: "Start 12 Min Timer", timeout: 5))
        let sauce = app.buttons["cooking-strip-0"]
        XCTAssertTrue(sauce.waitForExistence(timeout: 5), "the first timer goes on")
        XCTAssertTrue(sauce.label.hasPrefix("Simmer the tomato sauce"), "and says what it is for: \(sauce.label)")
        app.buttons["cooking-plus"].tap()
        XCTAssertTrue(button.wait(for: \.label, toEqual: "Start 13 Min Timer", timeout: 5))
        button.tap()
        capture("Cooking second step \(style)", app)
        sauce.tap()
        XCTAssertTrue(app.buttons["cooking-strip-1"].waitForExistence(timeout: 5), "back at the first step, the second goes on")
        app.buttons["cooking-forward"].tap()
        XCTAssertTrue(sauce.waitForExistence(timeout: 5))
        app.buttons["cooking-forward"].tap()
        app.buttons["Keep Cooking"].firstMatch.tap()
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
