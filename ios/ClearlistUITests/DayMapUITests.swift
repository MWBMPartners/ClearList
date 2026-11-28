import XCTest

/// The Day map (holiday plan M9a §3.3, §5.2) on the seeded "Spring tour". No network and no map tiles: the sheet's
/// map is swapped for a plain surface with the same numbered badges (`-clearlist.uiTestMapStub YES`), so the
/// tests read the sheet's own stops, card and list, and never touch MapKit's servers. "Open in Maps" is checked to
/// exist and is never tapped.
final class DayMapUITests: XCTestCase {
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
    private func launch(travel: Bool, extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                               "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast",
                               "-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestMapStub", "YES"]
            + (travel ? ["-clearlist.uiTestSeedTravel", "stub"] : []) + extra
        app.launch()
        return app
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    @MainActor
    private func openDay(_ stopName: String, offset: Int, in app: XCUIApplication) {
        let row = app.buttons["list-Spring tour"]
        XCTAssertTrue(row.waitForExistence(timeout: 15))
        app.revealOnLists(row)
        row.tap()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", stopName)).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        card.tap()
        app.showStopDay("\(day(offset))")
        let open = app.buttons["day-open-\(day(offset))"]
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        open.tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
    }

    @MainActor
    private func rows(_ app: XCUIApplication) -> [XCUIElement] {
        let query = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "day-map-row-"))
        return query.allElementsBoundByIndex.sorted { $0.frame.minY < $1.frame.minY }
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// The Map button opens the sheet on the day's stops in order, the first stop selected; a tap on a row moves the
    /// selection and the card.
    @MainActor
    func testDayMapOpensFromTheDayAndSelectsAStop() {
        let app = launch(travel: true)
        openDay("London", offset: 0, in: app)
        let map = app.buttons["day-map"]
        XCTAssertTrue(map.waitForExistence(timeout: 10), "The day has places, so the Map button shows")
        XCTAssertEqual(map.label, "Map")
        map.tap()
        XCTAssertTrue(element(app, "day-map-view").waitForExistence(timeout: 10))
        XCTAssertTrue(app.navigationBars.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Day 1 · ")).firstMatch.exists)

        // The stops in order; the crossed-out Hyde Park picnic is not one of them.
        let list = rows(app)
        XCTAssertEqual(list.count, 3, "Three placed plans: \(list.map(\.label))")
        XCTAssertTrue(list[0].label.hasPrefix("Stop 1, ") && list[0].label.contains("British Museum"), list[0].label)
        XCTAssertTrue(list[1].label.hasPrefix("Stop 2, ") && list[1].label.contains("Lunch at Dishoom"), list[1].label)
        XCTAssertTrue(list[2].label.hasPrefix("Stop 3, ") && list[2].label.contains("Tower of London"), list[2].label)
        XCTAssertFalse(element(app, "day-map-unplaced").exists, "Every plan has a place")

        // The pins carry the same labels (the stubbed surface keeps MapKit's badges).
        let pins = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "day-map-pin-"))
        XCTAssertEqual(pins.count, 3)
        XCTAssertEqual(pins.allElementsBoundByIndex.map(\.label).sorted(), ["Stop 1, British Museum", "Stop 2, Lunch at Dishoom", "Stop 3, Tower of London"])

        // The first stop is selected, its card says so, and "Open in Maps" is there (not tapped).
        XCTAssertTrue(list[0].isSelected)
        XCTAssertFalse(list[1].isSelected)
        let first = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@ AND label CONTAINS %@", "Stop 1 of 3", "British Museum")).firstMatch
        XCTAssertTrue(first.exists, "The card names the selected stop")
        XCTAssertTrue(element(app, "day-map-card").exists)
        XCTAssertTrue(element(app, "day-map-open").exists)
        XCTAssertEqual(element(app, "day-map-open").label, "Open in Maps")
        capture("Day map", app: app)

        list[1].tap()
        let second = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@ AND label CONTAINS %@", "Stop 2 of 3", "Lunch at Dishoom")).firstMatch
        XCTAssertTrue(second.waitForExistence(timeout: 5), "The card follows the tapped row")
        XCTAssertTrue(rows(app)[1].isSelected)
        XCTAssertFalse(rows(app)[0].isSelected)

        // A pin selects too.
        pins.allElementsBoundByIndex.first { $0.label.hasPrefix("Stop 3, ") }?.tap()
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@ AND label CONTAINS %@", "Stop 3 of 3", "Tower of London")).firstMatch
            .waitForExistence(timeout: 5))

        app.buttons["day-map-done"].tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
        XCTAssertFalse(element(app, "day-map-view").exists)
    }

    /// Plans without a place stay off the map and in a footnote, with the count.
    @MainActor
    func testPlansWithoutAPlaceAreCountedNotListed() {
        let app = launch(travel: false)
        openDay("London", offset: 0, in: app)
        XCTAssertTrue(app.buttons["day-map"].waitForExistence(timeout: 10), "One plan has a place")
        app.buttons["day-map"].tap()
        XCTAssertTrue(element(app, "day-map-view").waitForExistence(timeout: 10))
        let list = rows(app)
        XCTAssertEqual(list.count, 1, "\(list.map(\.label))")
        XCTAssertTrue(list[0].label.contains("British Museum"))
        let note = element(app, "day-map-unplaced")
        XCTAssertTrue(note.exists)
        XCTAssertEqual(note.label, "2 plans without a place aren't on the map.")
        let pins = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "day-map-pin-"))
        XCTAssertEqual(pins.count, 1, "An unplaced plan isn't a pin")
        capture("Day map with unplaced plans", app: app)
    }

    /// A day with no places has no Map button.
    @MainActor
    func testMapButtonHiddenWithoutPlaces() {
        let app = launch(travel: false)
        openDay("Paris", offset: 3, in: app)
        XCTAssertTrue(app.buttons["day-previous"].waitForExistence(timeout: 10), "The Paris day is open")
        XCTAssertFalse(app.buttons["day-map"].exists, "Nothing on the day has a place")
    }

    /// At accessibility sizes the card stacks its button under the text and every stop stays reachable.
    @MainActor
    func testDayMapAtAccessibilityTextSize() {
        let app = launch(travel: true, extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXL"])
        openDay("London", offset: 0, in: app)
        XCTAssertTrue(app.buttons["day-map"].waitForExistence(timeout: 10))
        app.buttons["day-map"].tap()
        XCTAssertTrue(element(app, "day-map-view").waitForExistence(timeout: 10))
        XCTAssertTrue(element(app, "day-map-open").exists, "Open in Maps is there")
        XCTAssertTrue(element(app, "day-map-open").isHittable)
        XCTAssertGreaterThanOrEqual(element(app, "day-map-open").frame.height, 44)
        XCTAssertFalse(rows(app).isEmpty)
        capture("Day map at accessibility size", app: app)
    }
}
