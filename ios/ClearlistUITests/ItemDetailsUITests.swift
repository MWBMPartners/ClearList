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
        app.textFields["detail-value"].tapWhenStill()
        app.textFields["detail-value"].typeText("12A")
        app.buttons["detail-save"].tapWhenStill()

        XCTAssertTrue(app.staticTexts["12A"].waitForExistence(timeout: 10) || app.buttons["detail-undo"].exists)
        app.buttons["detail-undo"].tap()
        XCTAssertFalse(app.staticTexts["12A"].waitForExistence(timeout: 2))
    }

    /// The switches' own look is set for the whole app; in a menu a toggle must stay a menu item with a tick.
    @MainActor
    func testADetailShownOnRowsIsTickedInTheMenu() {
        let app = XCUIApplication()
        app.launchArguments = ["-ClearlistTour", "YES", "-ClearlistTourPage", "running-low", "-ClearlistGallery", "tour",
                               "-clearlist.v2.shell", "YES", "-clearlist.skippedAuth", "YES"]
        app.launch()

        func openRows() -> XCUIElement {
            let more = app.buttons.matching(NSPredicate(format: "label IN %@", ["More", "More options"])).firstMatch
            XCTAssertTrue(more.waitForExistence(timeout: 20))
            more.tap()
            for name in ["Details", "Show on Rows"] {
                let menu = app.buttons[name].firstMatch
                XCTAssertTrue(menu.waitForExistence(timeout: 5), "\(name) is in the menu")
                menu.tap()
            }
            let colour = app.buttons["Colour"].firstMatch
            XCTAssertTrue(colour.waitForExistence(timeout: 5), "The detail is a menu item, not a switch")
            return colour
        }

        let colour = openRows()
        XCTAssertFalse(colour.isSelected)
        colour.tap()
        XCTAssertTrue(openRows().isSelected, "What the rows show is ticked")
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = "A ticked menu item"
        shot.lifetime = .keepAlways
        add(shot)
    }
}
