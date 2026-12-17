import XCTest

/// Optimise Day (holiday plan M9a §4.6, §5.3) on the seeded "Spring tour"'s third London day: a timed hotel breakfast,
/// then three untimed plans in a deliberately bad order (`-clearlist.uiTestSeedTravel stub`). The tests are signed out
/// (`-clearlist.skippedAuth`), so the sheet never calls the `places` function: it uses the stubbed gap-row cache where it
/// has a time and straight-line estimates for the rest, and says so. No network, no MapKit routing, no live service.
final class OptimiseUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    /// A day of the seeded trip, `offset` days after its first (the first is three days from today, London).
    private func day(_ offset: Int) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/London")!
        let date = calendar.date(byAdding: .day, value: 3 + offset, to: Date())!
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
    }

    @MainActor
    private func launch(extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                               "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast",
                               "-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestMapStub", "YES",
                               "-clearlist.uiTestSeedTravel", "stub"] + extra
        app.launch()
        return app
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    @MainActor
    private func openOptimiseDay(in app: XCUIApplication) {
        let row = app.buttons["list-Spring tour"]
        app.revealOnLists(row, named: "Spring tour")
        XCTAssertTrue(row.waitForExistence(timeout: 15), "The seeded trip is listed")
        row.tap()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        card.tap()
        app.showStopDay("\(day(2))")
        let open = app.buttons["day-open-\(day(2))"]
        // At accessibility text sizes the third day's chip is off screen: showStopDay slides the strip to it.
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        open.tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
    }

    /// Opens the Day screen's More menu (`day-more`), where Optimise Day sits, and returns its item.
    @MainActor
    private func optimiseItem(in app: XCUIApplication) -> XCUIElement {
        let more = app.buttons["day-more"]
        XCTAssertTrue(more.waitForExistence(timeout: 10), "The Day toolbar has the More menu")
        more.tap()
        return app.buttons["day-optimise"]
    }

    /// Closes an open menu without picking from it: a tap outside it, as TripBillUITests does.
    @MainActor
    private func dismissMenu(in app: XCUIApplication) {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.75)).tap()
        XCTAssertTrue(app.otherElements["PopoverDismissRegion"].waitForNonExistence(timeout: 5), "The menu closed")
    }

    /// The seeded plans of the day, top to bottom, by where each name first appears on the Day screen.
    @MainActor
    private func dayOrder(_ app: XCUIApplication) -> [String] {
        let names = ["Hotel breakfast", "Tate Modern", "Natural History Museum", "St Paul's Cathedral"]
        let found: [(String, CGFloat)] = names.compactMap { name in
            let top = app.staticTexts.matching(NSPredicate(format: "label == %@", name)).allElementsBoundByIndex.map(\.frame.minY).min()
            return top.map { (name, $0) }
        }
        return found.sorted { $0.1 < $1.1 }.map(\.0)
    }

    @MainActor
    private func sheetRows(_ app: XCUIApplication) -> [XCUIElement] {
        let query = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "optimise-row-"))
        return query.allElementsBoundByIndex.sorted { $0.frame.minY < $1.frame.minY }
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// Optimise Day, in the Day screen's More menu, opens a sheet with the quickest order and what it saves; Use This Order
    /// applies it, the toast says so, and Undo puts the old order back.
    @MainActor
    func testOptimiseDayShowsSavingAndUndo() {
        let app = launch()
        openOptimiseDay(in: app)
        let original = ["Hotel breakfast", "Tate Modern", "Natural History Museum", "St Paul's Cathedral"]
        XCTAssertEqual(dayOrder(app), original, "The day starts in the seeded, deliberately bad order")
        XCTAssertTrue(app.buttons["day-map"].exists, "Next to the More menu")
        let button = optimiseItem(in: app)
        XCTAssertTrue(button.waitForExistence(timeout: 10), "Three plans can move, so the menu offers it")
        XCTAssertEqual(button.label, "Optimise Day…", "It opens the sheet's choice, so the menu item ends in an ellipsis")

        button.tap()
        let saving = element(app, "optimise-saving")
        XCTAssertTrue(saving.waitForExistence(timeout: 15), "Signed out: it solves from the cache and estimates, never waiting on a network")
        XCTAssertTrue(saving.label.hasPrefix("Saves about ") && saving.label.hasSuffix(" of travel"), saving.label)
        XCTAssertTrue(app.navigationBars["Optimise Day"].exists)
        XCTAssertFalse(element(app, "optimise-loading").exists)

        // The half-height sheet of a smaller phone shows only the first rows (the list is lazy): a user drags the sheet
        // up to the large detent to see the whole day, so do the same.
        if sheetRows(app).count < 4 {
            let grabber = app.navigationBars["Optimise Day"]
            XCTAssertTrue(app.waitUntilSettledInView(grabber), "The sheet has settled before it is dragged")
            // Drag the sheet's grab handle, just above its navigation bar, to the top of the screen.
            let handle = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: grabber.frame.midX, dy: grabber.frame.minY - 14))
            handle.press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)))
            let all = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in self.sheetRows(app).count >= 4 }, object: nil)
            _ = XCTWaiter().wait(for: [all], timeout: 5)
        }
        // The day in the new order: the timed hotel stays first, the three plans moved.
        let rows = sheetRows(app)
        XCTAssertEqual(rows.count, 4, "\(rows.map(\.label))")
        XCTAssertTrue(rows[0].label.hasPrefix("1, Hotel breakfast, "), rows[0].label)
        XCTAssertFalse(rows[0].label.hasSuffix(", moved"), "A timed plan never moves")
        let proposed = rows.map { row in original.first { row.label.contains($0) } ?? row.label }
        XCTAssertNotEqual(proposed, original, "The saving comes from a different order")
        XCTAssertEqual(Set(proposed), Set(original))
        XCTAssertTrue(rows.dropFirst().contains { $0.label.hasSuffix(", moved") }, "Moved plans say so: \(rows.map(\.label))")
        XCTAssertTrue(rows.dropFirst().allSatisfy { $0.label.contains(", no time") }, "Untimed plans read No time")

        capture("Optimise Day", app: app)

        // The footnotes sit at the end of the list, below the fold of the half-height sheet: swipe up to them.
        for _ in 0..<4 where !element(app, "optimise-estimates").exists { app.swipeUp() }
        // The footnotes: the rule, and the estimates (some or all of the times are straight-line guesses).
        XCTAssertEqual(element(app, "optimise-rules").label,
                       "Only plans without a time move. Plans with a time, done plans and plans without a place stay where they are.")
        let estimates = element(app, "optimise-estimates")
        XCTAssertTrue(estimates.exists, "Signed out, so some times are estimates")
        XCTAssertTrue(["Some travel times are estimates.",
                       "Travel times aren't available right now, so this order uses straight-line estimates."].contains(estimates.label), estimates.label)
        XCTAssertTrue(element(app, "optimise-apply").exists && element(app, "optimise-cancel").exists)

        app.buttons["optimise-apply"].tap()
        XCTAssertTrue(element(app, "trip-undo-message").waitForExistence(timeout: 10), "The toast shows after Apply")
        XCTAssertTrue(element(app, "trip-undo-message").label.hasPrefix("New order saves about "), element(app, "trip-undo-message").label)
        XCTAssertFalse(element(app, "optimise-sheet").exists, "The sheet closes")
        XCTAssertEqual(dayOrder(app), proposed, "The day is in the proposed order")
        capture("Optimise Day applied", app: app)

        app.buttons["trip-undo"].tap()
        let restored = XCTNSPredicateExpectation(predicate: NSPredicate { _, _ in self.dayOrder(app) == original }, object: nil)
        XCTAssertEqual(XCTWaiter().wait(for: [restored], timeout: 10), .completed, "Undo restores the order: \(dayOrder(app))")
        XCTAssertFalse(element(app, "trip-undo-message").exists, "The toast goes")
    }

    /// Keep Current Order, and closing the sheet without a button, change nothing. Cancel shows only while travel times
    /// load (the stubbed run is back at once): with the new order shown, Keep Current Order is the way out, so there is no
    /// Cancel beside it.
    @MainActor
    func testKeepCurrentOrderAndCancelChangeNothing() {
        let app = launch()
        openOptimiseDay(in: app)
        let original = dayOrder(app)
        XCTAssertEqual(original.count, 4)
        let first = optimiseItem(in: app)
        XCTAssertTrue(first.waitForExistence(timeout: 5))
        first.tap()
        XCTAssertTrue(element(app, "optimise-saving").waitForExistence(timeout: 15))
        app.buttons["optimise-cancel"].tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
        XCTAssertFalse(element(app, "optimise-sheet").exists)
        XCTAssertFalse(element(app, "trip-undo-message").exists, "Nothing was applied")
        XCTAssertEqual(dayOrder(app), original)

        let again = optimiseItem(in: app)
        XCTAssertTrue(again.waitForExistence(timeout: 5))
        again.tap()
        XCTAssertTrue(element(app, "optimise-sheet").waitForExistence(timeout: 10))
        XCTAssertTrue(element(app, "optimise-saving").waitForExistence(timeout: 15))
        XCTAssertFalse(app.buttons["optimise-close"].exists, "Keep Current Order is the way out: no Cancel beside it")
        // Swipe the sheet away: drag its grab handle, just above its navigation bar, to the bottom of the screen.
        let bar = app.navigationBars["Optimise Day"]
        XCTAssertTrue(app.waitUntilSettledInView(bar), "The sheet has settled before it is dragged")
        let handle = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: bar.frame.midX, dy: bar.frame.minY - 14))
        handle.press(forDuration: 0.1, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.98)))
        XCTAssertTrue(element(app, "optimise-sheet").waitForNonExistence(timeout: 5), "The sheet closes")
        XCTAssertTrue(app.buttons["day-more"].waitForExistence(timeout: 5))
        XCTAssertFalse(element(app, "trip-undo-message").exists)
        XCTAssertEqual(dayOrder(app), original)
    }

    /// At the largest accessibility text size the two buttons stack full width, stay on screen and keep their size, and
    /// every row still reads as one element with its number, name and time.
    @MainActor
    func testOptimiseSheetAtTheLargestTextSize() {
        let app = launch(extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        openOptimiseDay(in: app)
        let button = optimiseItem(in: app)
        XCTAssertTrue(button.waitForExistence(timeout: 10))
        button.tap()
        XCTAssertTrue(element(app, "optimise-saving").waitForExistence(timeout: 15))
        let apply = app.buttons["optimise-apply"], keep = app.buttons["optimise-cancel"]
        XCTAssertTrue(apply.isHittable && keep.isHittable, "Both buttons are on screen without scrolling")
        XCTAssertLessThan(apply.frame.maxY, keep.frame.minY + 1, "Stacked: Use This Order above Keep Current Order")
        // The sheet floats inside the screen's edges; the buttons fill it inside their 20 pt margins.
        let sheet = element(app, "optimise-sheet").frame
        XCTAssertGreaterThan(apply.frame.width, sheet.width - 2 * 20 - 8, "Full width, inside the 20 pt margins (sheet \(sheet.width))")
        XCTAssertEqual(apply.frame.width, keep.frame.width, accuracy: 1)
        XCTAssertGreaterThanOrEqual(apply.frame.height, 44)
        let rows = sheetRows(app)
        XCTAssertFalse(rows.isEmpty)
        XCTAssertTrue(rows[0].label.hasPrefix("1, Hotel breakfast, "), rows[0].label)
        capture("Optimise Day at the largest text size", app: app)
        keep.tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
    }

    /// Right to left the sheet mirrors: Use This Order sits on the right of Keep Current Order, nothing leaves the screen,
    /// and the rows read the same.
    @MainActor
    func testOptimiseSheetRightToLeft() {
        let app = launch(extra: ["-AppleTextDirection", "YES", "-NSForceRightToLeftWritingDirection", "YES"])
        openOptimiseDay(in: app)
        let button = optimiseItem(in: app)
        XCTAssertTrue(button.waitForExistence(timeout: 10))
        button.tap()
        XCTAssertTrue(element(app, "optimise-saving").waitForExistence(timeout: 15))
        let apply = app.buttons["optimise-apply"], keep = app.buttons["optimise-cancel"]
        XCTAssertTrue(apply.isHittable && keep.isHittable)
        XCTAssertGreaterThan(apply.frame.minX, keep.frame.maxX - 1, "The first button is on the right")
        let window = app.windows.firstMatch.frame
        for row in sheetRows(app) {
            XCTAssertTrue(window.contains(CGPoint(x: row.frame.midX, y: row.frame.midY)), row.label)
            XCTAssertGreaterThanOrEqual(row.frame.minX, window.minX - 1, row.label)
            XCTAssertLessThanOrEqual(row.frame.maxX, window.maxX + 1, row.label)
        }
        XCTAssertTrue(sheetRows(app).first?.label.hasPrefix("1, Hotel breakfast, ") ?? false)
        capture("Optimise Day, right to left", app: app)
    }

    /// A day with fewer than two plans that can move has no Optimise Day, and no More menu of one item either: Export Day
    /// to Calendar is a toolbar button of its own.
    @MainActor
    func testOptimiseButtonIsHiddenWithoutTwoMovablePlans() {
        let app = launch()
        openOptimiseDay(in: app) // the third day has the item
        XCTAssertTrue(optimiseItem(in: app).waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["day-export-calendar"].waitForExistence(timeout: 5), "The menu holds Export Day too")
        XCTAssertEqual(app.buttons["day-export-calendar"].label, "Export Day to Calendar")
        dismissMenu(in: app)
        // The first day's plans are all timed.
        let previous = app.buttons["day-previous"]
        previous.tap()
        previous.tap()
        XCTAssertTrue(element(app, "day-page-\(day(0))").waitForExistence(timeout: 10))
        let export = app.buttons["day-export-calendar"]
        XCTAssertTrue(export.waitForExistence(timeout: 5), "Export Day to Calendar is in the toolbar, one tap")
        XCTAssertEqual(export.label, "Export Day to Calendar")
        XCTAssertFalse(app.buttons["day-more"].exists, "No More menu of one item")
        XCTAssertFalse(app.buttons["day-optimise"].waitForExistence(timeout: 2), "Timed plans don't move, so there is nothing to optimise")
    }
}
