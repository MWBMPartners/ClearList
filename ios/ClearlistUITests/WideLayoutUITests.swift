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

        app.backToLists()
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
        // Lists made by other tests can push the gallery's older list below the
        // foot of a short Lists column (the Duo open), so scroll to it.
        let other = app.buttons["list-\(StyleGalleryNames.loved)"]
        scrollLists(in: app, until: other, towards: .down)
        other.tap()
        XCTAssertTrue(waitUntil { other.isSelected }, "Opening another list marks it")
        scrollLists(in: app, until: row, towards: .up)
        XCTAssertFalse(row.isSelected, "and unmarks the one before")
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))

        // Searching Lists leaves the open list where it is.
        // Scrolled, Lists tucks its search field away; pulling down shows it.
        let search = app.searchFields.firstMatch
        for _ in 0..<3 where !search.waitForExistence(timeout: 1) { listsColumn(in: app).swipeDown() }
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

    private enum Direction { case up, down }

    /// Swipes the Lists column until `row` can be tapped.
    @MainActor
    private func scrollLists(in app: XCUIApplication, until row: XCUIElement, towards direction: Direction,
                             file: StaticString = #filePath, line: UInt = #line) {
        for _ in 0..<15 where !(row.exists && row.isHittable) {
            if direction == .down { listsColumn(in: app).swipeUp() } else { listsColumn(in: app).swipeDown() }
        }
        XCTAssertTrue(row.exists && row.isHittable, "\(row) is on Lists", file: file, line: line)
        // Let the swipe come to rest: a tap while Lists still glides only stops it.
        var last = row.frame
        for _ in 0..<20 {
            RunLoop.current.run(until: Date().addingTimeInterval(0.3))
            guard row.exists else { break }
            if row.frame == last { break }
            last = row.frame
        }
    }

    /// The Lists column's scrolling list: the one holding list rows (the
    /// open list beside it holds items).
    @MainActor
    private func listsColumn(in app: XCUIApplication) -> XCUIElement {
        app.collectionViews.containing(NSPredicate(format: "identifier BEGINSWITH %@", "list-")).firstMatch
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
