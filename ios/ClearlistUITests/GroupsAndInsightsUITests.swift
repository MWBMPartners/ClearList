import XCTest

/// ClearList V2 G7: a folder's actions on the Folders tab, Insights from Lists' search, and the microphone on Home.
final class GroupsAndInsightsUITests: XCTestCase {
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
    func testAFolderIsRenamedAndArchivedFromFolders() {
        for style in ["native", "ledger", "tint", "soft", "compact"] {
            let app = launch(start: "home", ["-ClearlistStyle", style])
            app.buttons["Folders"].firstMatch.tap()
            app.buttons["groups-new"].firstMatch.tap()
            let name = "House \(UUID().uuidString.prefix(4))"
            let field = app.textFields.firstMatch
            XCTAssertTrue(field.waitForExistence(timeout: 5), style)
            field.tap()
            field.typeText(name)
            app.buttons["Create"].firstMatch.tapWhenStill()
            app.buttons["BackButton"].firstMatch.tap()
            let menu = app.buttons["groups-menu-\(name)"].firstMatch
            XCTAssertTrue(menu.waitForExistence(timeout: 10), style)
            menu.tap()
            for action in ["colour", "rename", "people", "archive", "delete"] {
                XCTAssertTrue(app.buttons["group-action-\(action)"].waitForExistence(timeout: 5), "\(style): \(action)")
            }
            app.buttons["group-action-archive"].tap()
            app.buttons["group-archive-confirm"].firstMatch.tap()
            XCTAssertTrue(app.buttons["groups-row-\(name)"].waitForNonExistence(timeout: 5), style)
            app.terminate()
        }
    }

    @MainActor
    func testListsSearchFindsInsightsAndHomeHasAMicrophone() {
        let app = launch(start: "home")
        XCTAssertTrue(app.buttons["quick-add-mic"].waitForExistence(timeout: 20))
        app.buttons["Lists"].firstMatch.tap()
        let search = app.searchFields.firstMatch
        if !search.waitForExistence(timeout: 3) { app.swipeDown() }
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("insights")
        app.buttons["search-insights"].firstMatch.tapWhenStill()
        XCTAssertTrue(app.navigationBars["Insights"].waitForExistence(timeout: 5))
    }
}
