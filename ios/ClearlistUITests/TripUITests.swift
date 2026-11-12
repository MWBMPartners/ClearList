import XCTest

/// Trips and itineraries (holiday plan M5, docs/plans/designs/M5-trips.md §9.1) on the seeded "Spring tour"
/// (`-clearlist.uiTestSeedTrip YES`): a London stop of three days with plans and two ideas, and a Paris stop.
/// No network: the seed is local and the weather and place search are canned.
final class TripUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    /// The seed's first London day: three days from today (London), as `ServicesTripSeed.swift` lays it out.
    private func day(_ offset: Int) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/London")!
        let date = calendar.date(byAdding: .day, value: 3 + offset, to: Date())!
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
    }

    /// Ideas first, then a sticky header per day; a chip scrolls to its day and points the add bar at it.
    @MainActor
    func testStopAgendaShowsIdeasThenDays() {
        let app = launch(seed: true)
        openLondon(in: app)
        XCTAssertTrue(element(app, "stop-ideas").waitForExistence(timeout: 10), "Ideas come first")
        XCTAssertEqual(element(app, "stop-ideas").label, "Ideas, 2")
        for offset in 0..<3 {
            XCTAssertTrue(element(app, "day-chip-\(day(offset))").exists, "A chip for day \(offset + 1)")
        }
        XCTAssertTrue(element(app, "day-header-\(day(0))").exists)
        XCTAssertTrue(element(app, "day-header-\(day(0))").label.hasPrefix("Day 1, "), element(app, "day-header-\(day(0))").label)
        XCTAssertEqual(app.textFields["add-plan"].placeholderValue, "Add an idea…", "Ideas are at the top")
        capture("Stop agenda, Ideas at the top", app: app)

        element(app, "day-chip-\(day(2))").tap()
        XCTAssertTrue(waitUntil { self.element(app, "day-header-\(self.day(2))").isHittable }, "The chip scrolls to its day")
        XCTAssertTrue(waitUntil { app.textFields["add-plan"].placeholderValue == self.addPlaceholder(2) },
                      "The add bar targets the tapped day: \(app.textFields["add-plan"].placeholderValue ?? "")")
        XCTAssertTrue(element(app, "day-empty-\(day(2))").exists, "An empty day says so")
        capture("Stop agenda, third day", app: app)

        // Scrolling the agenda by hand moves the selection and the add bar with it, exactly: back to the top, Ideas.
        let agenda = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "13:00, 1 h, Lunch at Dishoom")).firstMatch
        XCTAssertTrue(agenda.waitForExistence(timeout: 5))
        let field = app.textFields["add-plan"]
        for _ in 0..<6 where field.placeholderValue != "Add an idea…" { agenda.swipeDown() }
        XCTAssertTrue(waitUntil { field.placeholderValue == "Add an idea…" }, "Scrolled to the top: \(field.placeholderValue ?? "")")
        element(app, "day-chip-\(day(1))").tap()
        XCTAssertTrue(waitUntil { field.placeholderValue == self.addPlaceholder(1) }, field.placeholderValue ?? "")
    }

    /// A header's open button pushes the Day screen; Next Day and a swipe move between days.
    @MainActor
    func testOpeningADayFromItsHeaderAndSwipingToTheNext() {
        let app = launch(seed: true)
        openLondon(in: app)
        let open = app.buttons["day-open-\(day(0))"]
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        XCTAssertEqual(open.label, "Open Day 1")
        open.tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
        XCTAssertTrue(app.navigationBars.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Day 1 · ")).firstMatch
            .waitForExistence(timeout: 5))
        let museum = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "10:30, 1 h 30 min, British Museum")).firstMatch
        XCTAssertTrue(museum.waitForExistence(timeout: 5), "The first plan reads its time")
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label ENDSWITH %@", " free")).firstMatch.exists, "Free time between plans")
        XCTAssertFalse(app.buttons["day-previous"].isEnabled, "Day 1 has no previous day")
        capture("Day screen", app: app)

        app.buttons["day-next"].tap()
        XCTAssertTrue(app.navigationBars.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Day 2 · ")).firstMatch
            .waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "West End show")).firstMatch.waitForExistence(timeout: 5))
        capture("Day screen, second day", app: app)

        // Swiping the page moves between days too (from the empty area under the rows).
        let page = element(app, "trip-day")
        page.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.75)).press(forDuration: 0.05,
            thenDragTo: page.coordinate(withNormalizedOffset: CGVector(dx: 0.05, dy: 0.75)))
        XCTAssertTrue(app.navigationBars.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Day 3 · ")).firstMatch
            .waitForExistence(timeout: 5), "A swipe moves to the next day")
    }

    /// Lifting an idea and dropping it on a day's header schedules it there.
    @MainActor
    func testDraggingAnIdeaOntoADayHeader() {
        let app = launch(seed: true)
        openLondon(in: app)
        XCTAssertEqual(element(app, "stop-ideas").waitForExistence(timeout: 10) ? element(app, "stop-ideas").label : "", "Ideas, 2")
        let idea = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Borough Market")).firstMatch
        XCTAssertTrue(idea.waitForExistence(timeout: 5))
        let header = element(app, "day-header-\(day(1))")
        XCTAssertTrue(header.exists)
        idea.press(forDuration: 0.6, thenDragTo: header, withVelocity: .slow, thenHoldForDuration: 0.5)
        XCTAssertTrue(waitUntil(timeout: 8) { self.element(app, "stop-ideas").label == "Ideas, 1" }, "The card left Ideas")
        capture("After dragging an idea onto a day", app: app)
        // Open that day: it now holds the idea.
        app.buttons["day-open-\(day(1))"].tap()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Borough Market")).firstMatch
            .waitForExistence(timeout: 5), "The idea is on day 2")
    }

    /// Taking the dates off moves every dated plan to Ideas with an Undo toast; Undo puts them back.
    @MainActor
    func testShrinkingTheDatesMovesPlansToIdeasWithUndo() {
        let app = launch(seed: true)
        openLondon(in: app)
        XCTAssertTrue(element(app, "day-header-\(day(0))").waitForExistence(timeout: 10))
        app.buttons["trip-more"].tap()
        app.buttons["trip-details"].tap()
        let toggle = app.switches["stop-dates-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)).tap()
        XCTAssertTrue(waitUntil { (toggle.value as? String) == "0" }, "The dates toggle is off")
        capture("Stop details without dates", app: app)
        app.buttons["stop-save"].tap()
        let message = element(app, "trip-undo-message")
        XCTAssertTrue(message.waitForExistence(timeout: 5), "The toast shows")
        XCTAssertEqual(message.label, "Moved 4 plans to Ideas")
        XCTAssertFalse(element(app, "day-header-\(day(0))").exists, "No dates, no days")
        XCTAssertEqual(element(app, "stop-ideas").label, "Ideas, 6")
        capture("Moved to Ideas toast", app: app)
        app.buttons["trip-undo"].tap()
        XCTAssertTrue(element(app, "day-header-\(day(0))").waitForExistence(timeout: 5), "Undo restores the days")
        XCTAssertEqual(element(app, "stop-ideas").label, "Ideas, 2")
    }

    /// New List ▸ Trip makes an itinerary (the empty-trip card, not an item list); Make This a Trip does the same.
    @MainActor
    func testCreatingATripFromNewList() {
        let app = launch(seed: false)
        let newList = app.buttons["new-list"].firstMatch
        XCTAssertTrue(newList.waitForExistence(timeout: 10))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        let kind = app.buttons["kind-trip"]
        let picker = app.scrollViews.containing(.button, identifier: "kind-todo").firstMatch
        for _ in 0..<8 where !kind.isHittable { picker.swipeLeft() }
        XCTAssertTrue(kind.waitForExistence(timeout: 5), "New List offers the Trip kind")
        kind.tap()
        field.tap()
        field.typeText("UI Trip \(UUID().uuidString.prefix(4))")
        XCTAssertTrue(kind.isSelected)
        capture("New list, Trip kind", app: app)
        app.buttons["create-list"].tap()
        XCTAssertTrue(element(app, "trip-empty").waitForExistence(timeout: 10), "A new trip asks where and when")
        XCTAssertFalse(app.textFields["add-item"].exists, "A trip has plans, not items")
        XCTAssertTrue(app.buttons["trip-add-details"].exists)
        capture("Empty trip", app: app)
    }

    @MainActor
    func testMakeThisATripTurnsAListIntoOne() {
        let app = launch(seed: false)
        let newList = app.buttons["new-list"].firstMatch
        XCTAssertTrue(newList.waitForExistence(timeout: 10))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("UI Plain \(UUID().uuidString.prefix(4))")
        app.buttons["create-list"].tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
        app.buttons["More options"].firstMatch.tap()
        let make = app.buttons["list-make-trip"]
        XCTAssertTrue(make.waitForExistence(timeout: 5), "More offers Make This a Trip")
        make.tap()
        XCTAssertTrue(element(app, "trip-empty").waitForExistence(timeout: 10))
    }

    /// Add Stop from the overview: the new stop gets a card.
    @MainActor
    func testAddingAStop() {
        let app = launch(seed: true)
        XCTAssertTrue(openTrip(in: app))
        let add = app.buttons["trip-add-stop"]
        XCTAssertTrue(add.waitForExistence(timeout: 10))
        XCTAssertTrue(element(app, "trip-countdown").exists, "The countdown shows before the trip")
        capture("Trip overview", app: app)
        add.tap()
        let name = app.textFields["stop-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Rome")
        capture("Add stop", app: app)
        app.buttons["stop-save"].tap()
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "Rome")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5), "The stop appears on the timeline")
        XCTAssertTrue(card.label.contains("No plans yet"), card.label)
    }

    // MARK: Helpers

    /// The add bar's placeholder when day `offset` is selected ("Add a plan to 17 Nov…").
    private func addPlaceholder(_ offset: Int) -> String {
        let parts = day(offset).split(separator: "-").compactMap { Int($0) }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/London")!
        let date = calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2], hour: 12))!
        let formatter = DateFormatter()
        formatter.timeZone = calendar.timeZone
        formatter.setLocalizedDateFormatFromTemplate("dMMM")
        return "Add a plan to \(formatter.string(from: date))…"
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    @MainActor
    private func launch(seed: Bool) -> XCUIApplication {
        let app = XCUIApplication()
        var arguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2"]
        if seed { arguments += ["-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast",
                                "-clearlist.uiTestSeedPlaces", "YES"] }
        app.launchArguments = arguments
        app.launch()
        return app
    }

    @MainActor
    private func openTrip(in app: XCUIApplication) -> Bool {
        let row = app.buttons["list-Spring tour"]
        guard row.waitForExistence(timeout: 15) else { return false }
        row.tap()
        return element(app, "trip-overview").waitForExistence(timeout: 10)
    }

    @MainActor
    private func openLondon(in app: XCUIApplication) {
        XCTAssertTrue(openTrip(in: app), "The seeded trip opens")
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        card.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10))
    }

    @MainActor
    private func waitUntil(timeout: TimeInterval = 5, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.1))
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
