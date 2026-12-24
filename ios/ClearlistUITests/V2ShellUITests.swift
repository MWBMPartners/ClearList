import XCTest

/// ClearList V2's tabs, start screen, Home and Insights (docs/clearlist-v2/ARCHITECTURE.md A2). V1's shell keeps its own tests.
final class V2ShellUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    @MainActor
    private func launch(start: String, _ extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.defaultListType", "grocery",
                               "-clearlist.v2.shell", "YES", "-clearlist.v2.startScreen", start] + extra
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

    @MainActor
    func testEveryStyleShowsTheThreeTabsAndNoAnalytics() {
        for style in ["native", "ledger", "tint", "soft", "compact"] {
            let app = launch(start: "home", ["-ClearlistStyle", style])
            XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 20), "\(style): opens on Home")
            XCTAssertFalse(app.buttons["Analytics"].exists, "\(style): Analytics is not a tab")
            capture("V2 Home in \(style)", app)
            app.buttons["Folders"].firstMatch.tap()
            XCTAssertTrue(app.navigationBars["Folders"].waitForExistence(timeout: 5), "\(style): Folders")
            capture("V2 Folders in \(style)", app)
            app.buttons["Lists"].firstMatch.tap()
            XCTAssertTrue(app.navigationBars["Lists"].waitForExistence(timeout: 5), "\(style): Lists")
            capture("V2 Lists in \(style)", app)
            app.terminate()
        }
    }

    @MainActor
    func testListsFirstOpensOnListsAndKeepsNewList() {
        let app = launch(start: "lists")
        XCTAssertTrue(app.navigationBars["Lists"].waitForExistence(timeout: 20))
        XCTAssertTrue(app.buttons["new-list"].firstMatch.waitForExistence(timeout: 5))
    }

    @MainActor
    func testQuickAddFromHomeOpensTheListAndBackReturnsHome() {
        let app = launch(start: "home")
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 20))
        field.tap()
        let item = "Figs \(UUID().uuidString.prefix(4))"
        field.typeText(item + "\n")
        let open = app.buttons["Open"].firstMatch
        XCTAssertTrue(open.waitForExistence(timeout: 5), "Home says where the item went")
        open.tap()
        XCTAssertTrue(app.staticTexts[item].waitForExistence(timeout: 10), "The list opens with the item on it")
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 5))
    }

    @MainActor
    func testInsightsIsInSettingsWithReceiptsInside() {
        let app = launch(start: "home")
        let settings = app.buttons["home-settings"].firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 20))
        settings.tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 10), "One tap opens Settings")
        let insights = app.buttons["settings-insights"].firstMatch
        app.reveal(insights)
        insights.tap()
        XCTAssertTrue(app.navigationBars["Insights"].waitForExistence(timeout: 5))
        let receipts = app.buttons["Receipts"].firstMatch
        XCTAssertTrue(receipts.waitForExistence(timeout: 5))
        capture("Insights", app)
        receipts.tap()
        XCTAssertTrue(app.navigationBars["Receipts"].waitForExistence(timeout: 5), "Receipts are still reachable")
    }

    @MainActor
    func testARequestForAListWinsOverTheStartScreen() {
        let app = launch(start: "home", ["-clearlist.openReceiptScanner", "YES"])
        XCTAssertTrue(app.navigationBars["Lists"].waitForExistence(timeout: 20), "A request is answered on Lists, not lost on Home")
    }

    @MainActor
    func testASectionCanBeHiddenAndReset() {
        let app = launch(start: "home")
        let customise = app.buttons["home-customise"].firstMatch
        XCTAssertTrue(customise.waitForExistence(timeout: 20))
        for _ in 0..<4 where !customise.isHittable { app.swipeUp() }
        customise.tap()
        let toggle = app.switches["customise-pinned"].firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.value as? String, "1")
        toggle.flip()
        XCTAssertEqual(toggle.value as? String, "0")
        capture("Customise Home", app)
        app.buttons["home-reset"].firstMatch.tap()
        XCTAssertEqual(toggle.value as? String, "1")
    }

    /// Dark mode, the largest text and right to left: everything is still there and can be tapped.
    @MainActor
    func testDark() { checkEveryStyle("dark", ["-clearlist.colorScheme", "dark"]) }

    @MainActor
    func testLargestText() {
        checkEveryStyle("largest text", ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
    }

    @MainActor
    func testRightToLeft() {
        checkEveryStyle("right to left", ["-AppleTextDirection", "YES", "-NSForceRightToLeftWritingDirection", "YES"])
    }

    @MainActor
    private func checkEveryStyle(_ name: String, _ extra: [String]) {
        for style in ["native", "ledger", "tint", "soft", "compact"] {
            let app = launch(start: "home", ["-ClearlistStyle", style] + extra)
            XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 20), "\(style), \(name)")
            capture("V2 Home \(name) in \(style)", app)
            for tab in ["Folders", "Lists", "Home"] {
                let button = app.buttons[tab].firstMatch
                XCTAssertTrue(button.isHittable, "\(style), \(name): the \(tab) tab can be tapped")
                button.tap()
                XCTAssertTrue(app.navigationBars[tab].waitForExistence(timeout: 5), "\(style), \(name): \(tab)")
                if tab == "Folders" { capture("V2 Folders \(name) in \(style)", app) }
            }
            app.terminate()
        }
    }

    @MainActor
    func testAccessibilityAudit() throws {
        let app = launch(start: "home")
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 20))
        for tab in ["Home", "Folders"] {
            app.buttons[tab].firstMatch.tap()
            try app.performAccessibilityAudit(for: [.sufficientElementDescription, .hitRegion, .trait, .elementDetection])
        }
    }
}
