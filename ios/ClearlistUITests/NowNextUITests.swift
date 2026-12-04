import XCTest

/// Now and next, the app side (holiday plan M9a §2.6, §2.8) on the seeded "Spring tour": the "Know when to leave" card
/// on today's Day screen and a day link opening the day it names. No network and no system permission alert: the card
/// is forced to "not asked yet" with `-clearlist.uiTestLeavePrompt show` (its clock is 08:00 London today), and the
/// link is the key a tap writes (`-clearlist.uiTestOpenTripDay London:1`).
final class NowNextUITests: XCTestCase {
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
                               "-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestSeedTravel", "stub"] + extra
        app.launch()
        return app
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    /// Opens London's `day`. During the trip the trip opens on today's stop, London, by itself (F2 §2.2); before it,
    /// the overview's London card is tapped.
    @MainActor
    private func openLondonDay(_ day: String, in app: XCUIApplication, duringTrip: Bool) {
        let row = app.buttons["list-Spring tour"]
        XCTAssertTrue(row.waitForExistence(timeout: 15))
        app.revealOnLists(row)
        row.tap()
        if duringTrip {
            XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10), "A trip under way opens on today's stop")
        } else {
            XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
            let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
            XCTAssertTrue(card.waitForExistence(timeout: 5))
            card.tap()
        }
        app.showStopDay("\(day)")
        let open = app.buttons["day-open-\(day)"]
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        open.tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// Today's Day screen asks; "Not Now" puts the card away.
    @MainActor
    func testTodaysDayAsksToKnowWhenToLeaveAndNotNowPutsItAway() {
        let app = launch(["-clearlist.uiTestSeedTripToday", "YES", "-clearlist.uiTestLeavePrompt", "show"])
        openLondonDay(day(0, firstOffset: 0), in: app, duringTrip: true)
        XCTAssertTrue(element(app, "leave-prompt").waitForExistence(timeout: 10), "Today's page asks")
        XCTAssertTrue(app.staticTexts["Know when to leave"].exists)
        XCTAssertTrue(app.staticTexts["Get a reminder 10 minutes before you need to set off for your next plan."].exists)
        XCTAssertEqual(app.buttons["leave-prompt-on"].label, "Turn On")
        XCTAssertEqual(app.buttons["leave-prompt-dismiss"].label, "Not Now")
        XCTAssertTrue(app.buttons["leave-prompt-on"].isHittable)
        XCTAssertGreaterThanOrEqual(app.buttons["leave-prompt-on"].frame.height, 44)
        capture("Know when to leave card", app: app)

        app.buttons["leave-prompt-dismiss"].tap()
        let gone = NSPredicate(format: "exists == false")
        expectation(for: gone, evaluatedWith: element(app, "leave-prompt"))
        waitForExpectations(timeout: 5)
        XCTAssertTrue(element(app, "trip-day").exists)
    }

    /// Only today's page asks: a day later in the trip does not.
    @MainActor
    func testAnotherDayDoesNotAsk() {
        let app = launch(["-clearlist.uiTestSeedTripToday", "YES", "-clearlist.uiTestLeavePrompt", "show"])
        openLondonDay(day(1, firstOffset: 0), in: app, duringTrip: true)
        XCTAssertTrue(app.staticTexts["West End show"].waitForExistence(timeout: 10) || element(app, "day-page-\(day(1, firstOffset: 0))").exists)
        XCTAssertFalse(element(app, "leave-prompt").exists, "Tomorrow's page doesn't ask")
    }

    /// A trip that hasn't started doesn't ask either.
    @MainActor
    func testATripThatHasNotStartedDoesNotAsk() {
        let app = launch(["-clearlist.uiTestLeavePrompt", "show"])
        openLondonDay(day(0, firstOffset: 3), in: app, duringTrip: false)
        XCTAssertTrue(element(app, "day-page-\(day(0, firstOffset: 3))").waitForExistence(timeout: 5))
        XCTAssertFalse(element(app, "leave-prompt").exists)
    }

    /// The key a link or a reminder tap writes opens the trip and pushes the named day once.
    @MainActor
    func testADayLinkOpensTheDayItNames() {
        let app = launch(["-clearlist.uiTestOpenTripDay", "London:1"])
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 20),
                      "The link opens the Day screen (trip overview shown: \(element(app, "trip-overview").exists))")
        XCTAssertTrue(app.navigationBars.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Day 2 · ")).firstMatch
            .waitForExistence(timeout: 5), "It is the day the link names")
        capture("Day link opened", app: app)
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10), "Back is the trip, and the day is not pushed again")
        XCTAssertFalse(element(app, "trip-day").exists)
    }
}
