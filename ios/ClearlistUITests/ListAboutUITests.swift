import XCTest

/// "Learn What My Lists Are For" (V2 A12), over the style tour's page and a stand-in for the server: nothing is sent.
final class ListAboutUITests: XCTestCase {
    @MainActor
    func testTheNoticeComesFirstAndTheWordsCanBeRemovedAndTurnedOff() {
        let app = XCUIApplication()
        app.launchArguments = ["-ClearlistTour", "YES", "-ClearlistTourPage", "lists-about", "-ClearlistGallery", "tour",
                               "-clearlist.v2.shell", "YES", "-clearlist.skippedAuth", "YES"]
        app.launch()

        let toggle = app.switches["lists-about"].firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 20))
        toggle.switches.firstMatch.tap()
        XCTAssertTrue(app.buttons["Continue"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["lists-about-remove-all"].exists)
        app.buttons["Continue"].tap()

        let all = app.buttons["lists-about-remove-all"]
        XCTAssertTrue(all.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Learned what 1 list is for."].exists)
        all.tap()
        XCTAssertTrue(all.waitForNonExistence(timeout: 5))
        toggle.switches.firstMatch.tap()
        XCTAssertTrue(app.staticTexts["lists-about-note"].label.hasPrefix("Off by default"))
    }
}
