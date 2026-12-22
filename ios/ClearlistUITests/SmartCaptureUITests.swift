import XCTest

/// V2's one capture button (docs/clearlist-v2/ARCHITECTURE.md A12, UNI-01): on Home with no type to choose first, and
/// honest when Smart filing is off.
final class SmartCaptureUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    @MainActor
    func testHomeOffersTheSourcesAndSaysSoWhenSmartFilingIsOff() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.defaultListType", "grocery",
                               "-clearlist.v2.shell", "YES", "-clearlist.v2.startScreen", "home"]
        app.launch()
        let add = app.buttons["capture-add"].firstMatch
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        add.tap()
        let files = app.buttons["capture-files"].firstMatch
        XCTAssertTrue(files.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["capture-library"].exists)
        XCTAssertTrue(app.buttons["capture-paste"].exists)
        files.tap()
        XCTAssertTrue(app.alerts.firstMatch.waitForExistence(timeout: 5))
        app.alerts.buttons["Not Now"].tap()
        XCTAssertTrue(app.navigationBars["Home"].exists)
    }
}
