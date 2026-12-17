import XCTest

/// Travel time between plans (holiday plan M6) on the seeded "Spring tour" with `-clearlist.uiTestSeedTravel stub`:
/// plans get places, travel times come from a stub (walk 1.34 m/s, drive 6.7 m/s + 2 min) and the trip's clock stands
/// at 08:00 on its first day. No MapKit, no network.
final class TravelUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    private func day(_ offset: Int) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/London")!
        let date = calendar.date(byAdding: .day, value: 3 + offset, to: Date())!
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
    }

    /// A gap row's menu button whose spoken label contains `text`.
    @MainActor
    private func gap(_ app: XCUIApplication, _ text: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@", "gap-", text)).firstMatch
    }

    @MainActor
    private func openDay(_ offset: Int, in app: XCUIApplication) {
        XCTAssertTrue(app.buttons["list-Spring tour"].waitForExistence(timeout: 15))
        app.revealOnLists(app.buttons["list-Spring tour"])
        app.buttons["list-Spring tour"].tap()
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        card.tap()
        app.showStopDay("\(day(offset))")
        let open = app.buttons["day-open-\(day(offset))"]
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        open.tap()
        XCTAssertTrue(app.descendants(matching: .any)["trip-day"].waitForExistence(timeout: 5))
    }

    @MainActor
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                               "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast",
                               "-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestSeedTravel", "stub"]
        app.launch()
        return app
    }

    @MainActor
    private func launch(travel: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                               "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast",
                               "-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestSeedTravel", travel]
        app.launch()
        return app
    }

    /// A plan whose next-step word is "none" (the trip continues elsewhere) has no gap after it: lunch ends elsewhere,
    /// so the museum-to-lunch gap stays and the lunch-to-Tower gap is gone.
    @MainActor
    func testAPlanThatEndsElsewhereHasNoGapAfterIt() {
        let app = launch(travel: "none")
        openDay(0, in: app)
        XCTAssertTrue(gap(app, "walking to Lunch at Dishoom").waitForExistence(timeout: 10), "The gap before lunch stays")
        XCTAssertFalse(gap(app, "to Tower of London").waitForExistence(timeout: 3), "No gap after the plan that ends elsewhere")
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "gap-")).count, 1)
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    /// Between two plans with places: the time and "leave by"; the menu changes the mode and the time follows.
    @MainActor
    func testGapRowShowsTravelTimeAndLeaveByAndChangesMode() {
        let app = launch()
        openDay(0, in: app)
        let toLunch = gap(app, "walking to Lunch at Dishoom")
        XCTAssertTrue(toLunch.waitForExistence(timeout: 10), "A gap row between the museum and lunch")
        XCTAssertEqual(toLunch.label, "10 minutes walking to Lunch at Dishoom; leave by 12:50")
        let toTower = gap(app, "walking to Tower of London")
        XCTAssertTrue(toTower.waitForExistence(timeout: 5))
        XCTAssertEqual(toTower.label, "45 minutes walking to Tower of London; leave by 14:15")
        capture("Day screen, travel gaps", app: app)

        toTower.tap()
        let id = String(toTower.identifier.dropFirst("gap-".count))
        XCTAssertTrue(app.buttons["gap-apple-\(id)"].waitForExistence(timeout: 5), "Directions are in the menu")
        XCTAssertTrue(app.buttons["gap-google-\(id)"].exists)
        capture("Gap menu", app: app)
        app.buttons["gap-mode-\(id)-drive"].tap()
        XCTAssertTrue(gap(app, "driving to Tower of London").waitForExistence(timeout: 10), "The gap now drives")
        XCTAssertEqual(gap(app, "driving to Tower of London").label, "11 minutes driving to Tower of London; leave by 14:49")
        XCTAssertTrue(gap(app, "walking to Lunch at Dishoom").exists, "The other gap keeps its mode")
        capture("Gap changed to drive", app: app)
    }

    /// The Day screen and the agenda skip a crossed-out plan: lunch to the Tower is still one gap, across the
    /// crossed-out picnic, and nothing is drawn to or from the picnic itself.
    @MainActor
    func testGapJoinsTheTwoPlansAroundACrossedOutOne() {
        let app = launch()
        openDay(0, in: app)
        XCTAssertTrue(gap(app, "walking to Tower of London").waitForExistence(timeout: 10), "Lunch to the Tower, across the picnic")
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@", "gap-", "Hyde Park picnic")).firstMatch.exists)
        XCTAssertTrue(gap(app, "walking to Lunch at Dishoom").exists)
    }

    /// Too little time: an amber "late"; a faster mode makes it fit.
    @MainActor
    func testLateWarningAndAFasterMode() {
        let app = launch()
        openDay(1, in: app)
        let late = gap(app, "walking to West End show")
        XCTAssertTrue(late.waitForExistence(timeout: 10))
        XCTAssertEqual(late.label, "37 minutes walking to West End show; 7 minutes late")
        capture("Late warning", app: app)
        late.tap()
        let id = String(late.identifier.dropFirst("gap-".count))
        app.buttons["gap-mode-\(id)-drive"].tap()
        XCTAssertTrue(gap(app, "driving to West End show").waitForExistence(timeout: 10))
        XCTAssertEqual(gap(app, "driving to West End show").label, "10 minutes driving to West End show; leave by 19:20")
        capture("Late warning cleared by driving", app: app)
    }

    /// The stop agenda has the same rows, and a row on screen asks for its time (the agenda builds every row at once, so a
    /// row asks only while it's on screen: docs/IOS_RECOMMENDED_CHANGES.md 1.47).
    @MainActor
    func testStopAgendaShowsGapRows() {
        let app = launch()
        XCTAssertTrue(app.buttons["list-Spring tour"].waitForExistence(timeout: 15))
        app.revealOnLists(app.buttons["list-Spring tour"])
        app.buttons["list-Spring tour"].tap()
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        card.tap()
        XCTAssertTrue(gap(app, "walking to Lunch at Dishoom").waitForExistence(timeout: 10))
        XCTAssertTrue(gap(app, "walking to Tower of London").exists, "Across the crossed-out picnic, as on the Day screen")
        XCTAssertTrue(gap(app, "10 minutes walking to Lunch at Dishoom").waitForExistence(timeout: 10),
                      "The row on screen has its travel time: \(gap(app, "walking to Lunch at Dishoom").label)")
        capture("Stop agenda, travel gaps", app: app)
    }
}
