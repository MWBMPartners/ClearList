import XCTest

/// Lists beside the open list on wide screens (an unfolded iPhone Duo, an iPad,
/// a large iPhone in landscape), and the open list carrying over as the screen
/// widens and narrows. Each test skips on devices it doesn't describe, so a
/// run on a standard iPhone stays green.
final class WideLayoutUITests: XCTestCase {
    private static let listName = "Groceries"

    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
        addTeardownBlock { @MainActor in XCUIDevice.shared.orientation = .portrait }
    }

    /// Stands in for folding and unfolding: a Pro Max is narrow upright and wide
    /// on its side. The list open upright shows beside Lists on its side, still
    /// open and marked; upright again, it is still the list on screen. Back to
    /// Lists closes it, so widening then shows no list. Skips where turning
    /// doesn't widen the screen to regular width (standard iPhones, the Duo folded).
    @MainActor
    func testRotatingKeepsTheOpenListAcrossNarrowAndWide() throws {
        let app = launch()
        let row = app.buttons["list-\(Self.listName)"]
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        let portraitWidth = app.windows.firstMatch.frame.width
        try XCTSkipIf(portraitWidth >= 700, "An iPad is wide either way up: see testWideScreenShowsListsBesideTheOpenList")
        // Only Plus and Pro Max iPhones (428 pt and up) are regular width on their side.
        try XCTSkipIf(portraitWidth < 428, "This iPhone stays narrow on its side")

        row.tap()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        XCTAssertFalse(row.isHittable, "Upright, the list covers Lists")

        XCUIDevice.shared.orientation = .landscapeLeft
        // Some screens don't turn at all (the iPhone Duo's outer display, folded).
        let turned = waitUntil { app.windows.firstMatch.frame.width > portraitWidth }
        try XCTSkipUnless(turned, "This screen doesn't turn sideways")
        XCTAssertTrue(waitUntil { row.isHittable }, "On its side, Lists shows beside the list")
        XCTAssertTrue(addItem.exists, "The list is still open")
        XCTAssertTrue(row.isSelected, "Its row is marked as the open list")
        XCTAssertFalse(app.staticTexts["Choose a list"].exists)
        capture("Pro Max landscape: Lists beside the open list", app: app)

        XCUIDevice.shared.orientation = .portrait
        XCTAssertTrue(waitUntil { !row.isHittable }, "Upright again, the list fills the screen")
        XCTAssertTrue(addItem.waitForExistence(timeout: 5), "and it is still the open list")
        capture("Pro Max portrait: still in the list", app: app)

        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue(waitUntil { row.isHittable })
        XCUIDevice.shared.orientation = .landscapeLeft
        XCTAssertTrue(app.staticTexts["Choose a list"].waitForExistence(timeout: 5), "Back to Lists closed the list")
        XCTAssertFalse(row.isSelected)
    }

    /// An iPad shows both sides at once: nothing open says so (with New list),
    /// then choosing a list opens it on the right with Lists still beside it.
    @MainActor
    func testWideScreenShowsListsBesideTheOpenList() throws {
        let app = launch()
        let row = app.buttons["list-\(Self.listName)"]
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        try XCTSkipIf(app.windows.firstMatch.frame.width < 700, "Needs a screen wide enough for Lists beside a list")

        let empty = app.otherElements["lists-empty-detail"]
        XCTAssertTrue(empty.waitForExistence(timeout: 5), "With no list open, the right side says where lists open")
        XCTAssertTrue(app.staticTexts["Choose a list"].exists)
        XCTAssertTrue(app.buttons["empty-detail-new-list"].isHittable)
        XCTAssertFalse(row.isSelected)
        capture("iPad: nothing open", app: app)

        row.tap()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5), "Choosing a list opens it")
        XCTAssertTrue(waitUntil { !empty.exists }, "in place of the note")
        XCTAssertTrue(row.isHittable, "with Lists still beside it")
        XCTAssertTrue(row.isSelected, "and its row marked")
        capture("iPad: list open beside Lists", app: app)

        // Choosing another list replaces it, and the mark moves.
        let other = app.buttons["list-\(StyleGalleryNames.loved)"]
        other.tap()
        XCTAssertTrue(waitUntil { other.isSelected && !row.isSelected }, "Opening another list moves the mark")
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))

        // Searching Lists leaves the open list where it is.
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Groc")
        XCTAssertTrue(waitUntil { !other.exists }, "Search narrows Lists")
        XCTAssertTrue(row.exists)
        XCTAssertTrue(addItem.exists, "and the open list stays open")
    }

    // MARK: Helpers

    /// The style gallery's lists (debug builds), with nothing opened over Lists.
    @MainActor
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-ClearlistGallery", "home", "-ClearlistStyle", "native"]
        app.launch()
        return app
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

/// Names the style gallery gives its lists (see StyleGallery in the app).
private enum StyleGalleryNames {
    static let loved = "Things to do with the LOML"
}
