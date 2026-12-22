import XCTest

/// An item's details on its page (V2 A12), over the style tour's made-up item.
final class ItemDetailsUITests: XCTestCase {
    @MainActor
    func testADetailIsAddedAndUndone() {
        let app = XCUIApplication()
        app.launchArguments = ["-ClearlistTour", "YES", "-ClearlistTourPage", "item-details", "-ClearlistGallery", "tour",
                               "-clearlist.v2.shell", "YES", "-clearlist.skippedAuth", "YES"]
        app.launch()

        let add = app.buttons["detail-add"]
        XCTAssertTrue(add.waitForExistence(timeout: 20))
        add.tap()
        let name = app.textFields["detail-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 10))
        name.tap()
        name.typeText("Seat")
        app.textFields["detail-value"].tap()
        app.textFields["detail-value"].typeText("12A")
        app.buttons["detail-save"].tap()

        XCTAssertTrue(app.staticTexts["12A"].waitForExistence(timeout: 10) || app.buttons["detail-undo"].exists)
        app.buttons["detail-undo"].tap()
        XCTAssertFalse(app.staticTexts["12A"].waitForExistence(timeout: 2))
    }
}
