import XCTest

/// Itinerary first (docs/plans/designs/F4-itinerary-first.md §5) on the seeded "Spring tour": Now and next with
/// Directions on the stop a trip under way opens on, and an empty day's ideas one tap from it. No network: the seed is
/// local, the weather and place search are canned, and Directions is only checked, never tapped (it would leave the app).
final class ItineraryFirstUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    /// A day of the seeded trip, `offset` days after its first, with the first at `firstOffset` days from today (London).
    private func day(_ offset: Int, firstOffset: Int) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/London")!
        let date = calendar.date(byAdding: .day, value: firstOffset + offset, to: Date())!
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
    }

    @MainActor
    private func launch(_ extra: [String]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                               "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast",
                               "-clearlist.uiTestSeedPlaces", "YES"] + extra
        app.launch()
        return app
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    @MainActor
    private func openTrip(in app: XCUIApplication) {
        let row = app.buttons["list-Spring tour"]
        XCTAssertTrue(row.waitForExistence(timeout: 15))
        app.revealOnLists(row)
        row.tap()
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// F4 §1-2: a trip under way opens on today's stop (F2 §2.2), whose today starts with Now and next. With the card's
    /// clock at 08:00 London, the British Museum (10:30, with a place) is next, so Directions goes there.
    @MainActor
    func testATripUnderWayShowsNowNextAndDirectionsOnItsStop() {
        let app = launch(["-clearlist.uiTestSeedTripToday", "YES", "-clearlist.uiTestNowNextClock", "480"])
        openTrip(in: app)
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10), "A trip under way opens on today's stop")
        app.showStopDay(day(0, firstOffset: 0))
        XCTAssertTrue(element(app, "day-now-next").waitForExistence(timeout: 10), "Today starts with Now and next")
        let next = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", "Next · British Museum")).firstMatch
        XCTAssertTrue(next.exists, "The museum is next")
        let directions = app.buttons["now-next-directions"]
        XCTAssertTrue(directions.exists, "The next plan has a place, so the card offers Directions")
        XCTAssertEqual(directions.label, "Directions to British Museum")
        XCTAssertTrue(directions.isHittable)
        XCTAssertGreaterThanOrEqual(directions.frame.height, 44)
        capture("Now and next on today's stop", app: app)

        // Another day has no card. The day switch fades (0.15 s), so wait for today's card to go rather than read at once.
        app.showStopDay(day(1, firstOffset: 0))
        expectation(for: NSPredicate(format: "exists == false"), evaluatedWith: element(app, "day-now-next"))
        waitForExpectations(timeout: 5)
        XCTAssertFalse(element(app, "day-now-next").exists, "Only today shows Now and next")
    }

    /// F4 §3: London's third day is empty (no travel seed), so it offers the stop's two ideas; one tap plans one there.
    @MainActor
    func testAnEmptyDayOffersItsIdeasInOneTap() {
        let app = launch([])
        openTrip(in: app)
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        card.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10))
        let empty = day(2, firstOffset: 3)
        app.showStopDay(empty)
        XCTAssertTrue(element(app, "day-empty-\(empty)").waitForExistence(timeout: 10), "The day is empty")
        XCTAssertTrue(element(app, "day-ideas-\(empty)").exists, "and offers the stop's ideas")
        let chips = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "day-idea-\(empty)-"))
        XCTAssertEqual(chips.count, 2, "Borough Market and Thames walk")
        let thames = chips.matching(NSPredicate(format: "label BEGINSWITH %@", "Plan Thames walk on ")).firstMatch
        XCTAssertTrue(thames.exists)
        XCTAssertGreaterThanOrEqual(thames.frame.height, 44)
        capture("An empty day offers its ideas", app: app)

        thames.tap()
        let gone = NSPredicate(format: "exists == false")
        expectation(for: gone, evaluatedWith: element(app, "day-empty-\(empty)"))
        waitForExpectations(timeout: 5)
        XCTAssertFalse(element(app, "day-ideas-\(empty)").exists, "A day with a plan offers no chips")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@", "plan-", "Thames walk"))
            .firstMatch.exists, "Thames walk is on the day")
        XCTAssertEqual(element(app, "day-chip-ideas").label, "Ideas, 1", "and no longer an idea")
    }
}
