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

    /// The stop opens day by day, on its first day (the seed's days are in the future): that day's plans only, no
    /// Ideas and no other day, with the strip's Ideas, day and All chips.
    @MainActor
    func testStopOpensOnItsFirstDayShowingOnlyThatDay() {
        let app = launch(seed: true)
        openLondon(in: app)
        XCTAssertTrue(element(app, "day-header-\(day(0))").waitForExistence(timeout: 10), "Day 1's header")
        XCTAssertTrue(element(app, "day-header-\(day(0))").label.hasPrefix("Day 1, "), element(app, "day-header-\(day(0))").label)
        for offset in 0..<3 {
            XCTAssertTrue(element(app, "day-chip-\(day(offset))").exists, "A chip for day \(offset + 1)")
        }
        XCTAssertTrue(element(app, "day-chip-\(day(0))").isSelected, "Day 1's chip is the selected one")
        XCTAssertFalse(element(app, "day-chip-ideas").isSelected)
        XCTAssertFalse(element(app, "day-chip-all").isSelected)
        XCTAssertEqual(element(app, "day-chip-ideas").label, "Ideas, 2")
        XCTAssertEqual(element(app, "day-chip-all").label, "All Days")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "British Museum")).firstMatch.exists, "Day 1's plans")
        XCTAssertFalse(element(app, "day-header-\(day(1))").exists, "Day 2 is not shown")
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "West End show")).firstMatch.exists, "Day 2's plans are not shown")
        XCTAssertFalse(element(app, "stop-ideas").exists, "The Ideas are not shown")
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Borough Market")).firstMatch.exists, "No idea cards")
        XCTAssertEqual(app.textFields["add-plan"].placeholderValue, addPlaceholder(0), "The add bar targets the day on screen")
        capture("stop-day", app: app)

        element(app, "day-chip-\(day(2))").tap()
        XCTAssertTrue(waitUntil { self.element(app, "day-header-\(self.day(2))").isHittable }, "The chip shows its day")
        XCTAssertFalse(element(app, "day-header-\(day(0))").exists, "and only that day")
        XCTAssertTrue(waitUntil { app.textFields["add-plan"].placeholderValue == self.addPlaceholder(2) },
                      "The add bar targets the tapped day: \(app.textFields["add-plan"].placeholderValue ?? "")")
        XCTAssertTrue(element(app, "day-empty-\(day(2))").exists, "An empty day says so")
        capture("Stop agenda, third day", app: app)
    }

    /// The Ideas chip shows only the ideas, and the add bar adds an idea.
    @MainActor
    func testIdeasChipShowsOnlyTheIdeas() {
        let app = launch(seed: true)
        openLondon(in: app)
        app.showStopIdeas()
        XCTAssertTrue(element(app, "day-chip-ideas").isSelected)
        XCTAssertEqual(element(app, "stop-ideas").label, "Ideas, 2")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Borough Market")).firstMatch.waitForExistence(timeout: 5))
        XCTAssertFalse(element(app, "day-header-\(day(0))").exists, "No day is shown")
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "British Museum")).firstMatch.exists, "No day's plans")
        XCTAssertEqual(app.textFields["add-plan"].placeholderValue, "Add an idea…")
        capture("stop-ideas", app: app)
    }

    /// All is the continuous agenda: Ideas first, then every day, and the add bar follows the scrolling.
    @MainActor
    func testAllChipShowsTheContinuousAgenda() {
        let app = launch(seed: true)
        openLondon(in: app)
        app.showStopAll()
        XCTAssertTrue(element(app, "day-chip-all").isSelected)
        XCTAssertEqual(element(app, "stop-ideas").label, "Ideas, 2", "Ideas come first")
        XCTAssertTrue(element(app, "day-header-\(day(0))").exists)
        XCTAssertEqual(app.textFields["add-plan"].placeholderValue, "Add an idea…", "Ideas are at the top")
        capture("stop-all", app: app)
    }

    /// Pushing a day's timeline and coming back keeps the view (All, then a day other than the opening one), but each
    /// visit to the stop opens day by day again.
    @MainActor
    func testTheViewIsKeptAcrossAPushedDayButNotBetweenVisits() {
        let app = launch(seed: true)
        openLondon(in: app)
        app.showStopAll()
        let openFirst = app.buttons["day-open-\(day(0))"]
        XCTAssertTrue(openFirst.waitForExistence(timeout: 10))
        openFirst.tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(waitUntil { !self.element(app, "trip-day").exists }, "Back on the stop")
        XCTAssertTrue(element(app, "day-chip-all").isSelected, "All is kept under the pushed day")
        XCTAssertTrue(element(app, "stop-ideas").exists, "The continuous agenda is still shown")

        element(app, "day-chip-\(day(2))").tap()
        let openThird = app.buttons["day-open-\(day(2))"]
        XCTAssertTrue(openThird.waitForExistence(timeout: 5))
        openThird.tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(waitUntil { !self.element(app, "trip-day").exists }, "Back on the stop")
        XCTAssertTrue(element(app, "day-chip-\(day(2))").isSelected, "The third day is kept under the pushed day")
        XCTAssertTrue(element(app, "day-header-\(day(2))").exists)
        XCTAssertFalse(element(app, "day-header-\(day(0))").exists)

        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        let london = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(london.waitForExistence(timeout: 5))
        london.tap()
        XCTAssertTrue(element(app, "day-header-\(day(0))").waitForExistence(timeout: 10), "A new visit opens on the first day")
        XCTAssertTrue(element(app, "day-chip-\(day(0))").isSelected)
    }

    /// In All, scrolling by hand moves the add bar to the day under the header, exactly, and All stays selected. The text
    /// is large so the agenda is longer than the screen on every phone.
    @MainActor
    func testScrollingAllMovesTheAddBarButNotTheChip() {
        let app = launch(arguments: ["-clearlist.uiTestSeedWeather", "forecast", "-UIPreferredContentSizeCategoryName",
                                     "UICTContentSizeCategoryAccessibilityL"])
        openLondon(in: app)
        app.showStopAll()
        let field = app.textFields["add-plan"]
        XCTAssertEqual(field.placeholderValue, "Add an idea…", "Ideas are at the top")
        for _ in 0..<10 where field.placeholderValue == "Add an idea…" { app.swipeUp() }
        XCTAssertTrue(field.placeholderValue?.hasPrefix("Add a plan to ") == true, "Scrolled into a day: \(field.placeholderValue ?? "")")
        XCTAssertTrue(element(app, "day-chip-all").isSelected, "Scrolling leaves All selected")
        for _ in 0..<12 where field.placeholderValue != "Add an idea…" { app.swipeDown() }
        XCTAssertTrue(waitUntil { field.placeholderValue == "Add an idea…" }, "Back at the top: \(field.placeholderValue ?? "")")
    }

    /// Back from a stop returns to the trip's overview (it used to close the whole trip and land on Lists); Back from
    /// the trip then returns to Lists.
    @MainActor
    func testBackFromAStopReturnsToTheTrip() {
        let app = launch(seed: true)
        openLondon(in: app)
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10), "Back from a stop shows the trip")
        XCTAssertTrue(waitUntil { self.element(app, "stop-agenda").exists == false }, "The stop is gone")
        XCTAssertFalse(app.buttons["list-Spring tour"].exists, "Still on the trip, not Lists")
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(app.buttons["list-Spring tour"].waitForExistence(timeout: 10), "Back from the trip returns to Lists")
    }

    /// A booking reference is typed a letter at a time and saved as it is typed: none is lost, and it is there when the plan is
    /// opened again.
    @MainActor
    func testABookingReferenceKeepsEveryLetterTyped() {
        let app = launch(seed: true)
        openLondon(in: app)
        let lunch = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Lunch at Dishoom")).firstMatch
        XCTAssertTrue(lunch.waitForExistence(timeout: 10))
        lunch.tap()
        let field = app.textFields["plan-booking-ref"]
        app.reveal(field)
        field.tap()
        let reference = "QX7T4M9KLP2-HR60"
        field.typeText(reference)
        XCTAssertEqual(field.value as? String, reference, "Every letter typed is kept")
        app.barButton("Done", in: app.navigationBars.firstMatch).tapWhenStill()
        XCTAssertTrue(field.waitForNonExistence(timeout: 5))
        lunch.tap()
        app.reveal(field)
        XCTAssertEqual(field.value as? String, reference, "and is there the next time")
    }

    /// A header's open button pushes the Day screen; Next Day and a swipe move between days.
    @MainActor
    func testOpeningADayFromItsHeaderAndSwipingToTheNext() {
        let app = launch(seed: true)
        openLondon(in: app)
        app.showStopDay(day(0))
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
        app.showStopAll()
        XCTAssertEqual(element(app, "stop-ideas").waitForExistence(timeout: 10) ? element(app, "stop-ideas").label : "", "Ideas, 2")
        let idea = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Borough Market")).firstMatch
        XCTAssertTrue(idea.waitForExistence(timeout: 5))
        // Drop on the nearest day header that is on screen with the idea. On the shorter phone day 2's header
        // sits inside the list's bottom edge zone, where the agenda auto-scrolls under the finger and the drop
        // never lands; the first day's header is mid-screen on every size.
        let target = [0, 1, 2].first { element(app, "day-header-\(day($0))").isHittable } ?? 1
        let header = element(app, "day-header-\(day(target))")
        XCTAssertTrue(header.isHittable, "A day header is on screen to drop on: \(header.frame) in \(app.frame)")
        // Both ends are points inside the elements' frames, so the gesture holds on any screen size.
        let from = idea.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        let to = header.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        from.press(forDuration: 0.45, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 1.0)
        // The card's context menu shares the long press and opens at about 0.5 s, so the press lifts at 0.45 s:
        // with a 0.6 s hold the menu won about two runs in five on the iPhone 17 Pro, and while it's open the app
        // never idles, so every later gesture waited out XCUITest's minute-long idle timeout. If nothing moved
        // anyway, dismiss any menu and lift the card once more; what's asserted below is unchanged.
        if !waitUntil(timeout: 3, { self.element(app, "stop-ideas").label == "Ideas, 1" }) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()
            from.press(forDuration: 0.45, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 1.0)
        }
        XCTAssertTrue(waitUntil(timeout: 10) { self.element(app, "stop-ideas").label == "Ideas, 1" },
                      "The card left Ideas (dropped on day \(target + 1) at \(header.frame))")
        capture("After dragging an idea onto a day", app: app)
        // Open that day: it now holds the idea.
        // The app is idle again after the drop: XCUITest waits for idle before a tap, and an open context menu made
        // it wait out a minute-long timeout, so the tap must finish promptly.
        let tapStart = Date()
        app.buttons["day-open-\(day(target))"].tap()
        XCTAssertLessThan(Date().timeIntervalSince(tapStart), 15, "The app went idle after the drag")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Borough Market")).firstMatch
            .waitForExistence(timeout: 5), "The idea is on day \(target + 1)")
    }

    /// An idea lifted from the Ideas view and dropped on a day's chip lands on that day, and the screen stays on Ideas.
    @MainActor
    func testDraggingAnIdeaOntoADayChip() {
        let app = launch(seed: true)
        openLondon(in: app)
        app.showStopIdeas()
        let idea = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Borough Market")).firstMatch
        XCTAssertTrue(idea.waitForExistence(timeout: 5))
        let chip = element(app, "day-chip-\(day(1))")
        let from = idea.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        let to = chip.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        from.press(forDuration: 0.45, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 1.0)
        if !waitUntil(timeout: 3, { self.element(app, "stop-ideas").label == "Ideas, 1" }) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()
            from.press(forDuration: 0.45, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 1.0)
        }
        XCTAssertTrue(waitUntil(timeout: 10) { self.element(app, "stop-ideas").label == "Ideas, 1" }, "The card left Ideas")
        XCTAssertTrue(element(app, "day-chip-ideas").isSelected, "A drop never changes the selection")
        XCTAssertEqual(element(app, "day-chip-ideas").label, "Ideas, 1")
        element(app, "day-chip-\(day(1))").tap()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Borough Market")).firstMatch
            .waitForExistence(timeout: 5), "The idea is on day 2")
    }

    /// A plan lifted from a day and dropped on the Ideas chip becomes an idea, and the day stays on screen.
    @MainActor
    func testDraggingAPlanOntoTheIdeasChip() {
        let app = launch(seed: true)
        openLondon(in: app)
        let museum = NSPredicate(format: "label BEGINSWITH %@", "10:30, 1 h 30 min, British Museum")
        let plan = app.buttons.matching(museum).firstMatch
        XCTAssertTrue(plan.waitForExistence(timeout: 5))
        let chip = element(app, "day-chip-ideas")
        let from = plan.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        let to = chip.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        from.press(forDuration: 0.45, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 1.0)
        if !waitUntil(timeout: 3, { self.element(app, "day-chip-ideas").label == "Ideas, 3" }) {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)).tap()
            from.press(forDuration: 0.45, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 1.0)
        }
        XCTAssertTrue(waitUntil(timeout: 10) { self.element(app, "day-chip-ideas").label == "Ideas, 3" }, "The plan became an idea")
        XCTAssertTrue(element(app, "day-chip-\(day(0))").isSelected, "A drop never changes the selection")
        XCTAssertTrue(element(app, "day-header-\(day(0))").exists, "The day stays on screen")
        XCTAssertTrue(waitUntil { !app.buttons.matching(museum).firstMatch.exists }, "The plan left the day")
        app.showStopIdeas()
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "British Museum")).firstMatch
            .waitForExistence(timeout: 5), "The plan is in Ideas")
    }

    /// Taking the dates off moves every dated plan to Ideas with an Undo toast; Undo puts them back.
    @MainActor
    func testShrinkingTheDatesMovesPlansToIdeasWithUndo() {
        let app = launch(seed: true)
        openLondon(in: app)
        XCTAssertTrue(element(app, "day-header-\(day(0))").waitForExistence(timeout: 10))
        app.buttons["trip-more"].tap()
        app.menuButton("trip-details", title: "Stop Details…").tap()
        let toggle = app.switches["stop-dates-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        // The sheet slides in (slowly under load): tap the switch's trailing edge only once it has stopped moving.
        XCTAssertTrue(app.waitUntilSettledInView(toggle), "The dates toggle has settled in the sheet")
        let tappedAt = toggle.frame
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)).tap()
        if !waitUntil(timeout: 3, { (toggle.value as? String) == "0" }) {
            // Still on: retry once, but only if the switch had moved since that tap (so the tap landed on the
            // old position); a switch that stayed put and ignored the tap is a real failure.
            _ = app.waitUntilSettledInView(toggle)
            if toggle.frame != tappedAt, (toggle.value as? String) != "0" {
                toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.9, dy: 0.5)).tap()
            }
        }
        XCTAssertTrue(waitUntil { (toggle.value as? String) == "0" }, "The dates toggle is off")
        capture("Stop details without dates", app: app)
        app.tapStopSave()
        let message = element(app, "trip-undo-message")
        XCTAssertTrue(message.waitForExistence(timeout: 5), "The toast shows")
        XCTAssertEqual(message.label, "Moved 4 plans to Ideas")
        XCTAssertFalse(element(app, "day-header-\(day(0))").exists, "No dates, no days")
        XCTAssertEqual(element(app, "stop-ideas").label, "Ideas, 6")
        capture("Moved to Ideas toast", app: app)
        app.buttons["trip-undo"].tap()
        XCTAssertTrue(element(app, "day-header-\(day(0))").waitForExistence(timeout: 5), "Undo restores the days")
        XCTAssertEqual(element(app, "day-chip-ideas").label, "Ideas, 2")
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
        // The kinds sit in a lazy horizontal strip inside the sheet's own (vertical) scroll view, and
        // `containing` matches both, so take the shortest one: the strip. Swipe it from the middle of its frame
        // until the kind is built and on screen (bounded), whatever the device width.
        let strips = app.scrollViews.containing(.button, identifier: "kind-todo").allElementsBoundByIndex
        let picker = strips.min { $0.frame.height < $1.frame.height } ?? app.scrollViews.firstMatch
        for _ in 0..<12 where !(kind.exists && kind.isHittable) { picker.swipeLeft(velocity: .slow) }
        XCTAssertTrue(kind.waitForExistence(timeout: 5), "New List offers the Trip kind")
        kind.tap()
        field.tap()
        field.typeText("UI Trip \(UUID().uuidString.prefix(4))")
        XCTAssertTrue(kind.isSelected)
        capture("New list, Trip kind", app: app)
        app.buttons["create-list"].tapWhenStill()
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
        app.buttons["create-list"].tapWhenStill()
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
        // F2 §4.2: Add Stop opens on Find a Place; Back leaves the form to fill by hand.
        app.leavePlaceSearch()
        let name = app.textFields["stop-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Rome")
        capture("Add stop", app: app)
        app.tapStopSave()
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

    // MARK: Zones and offline (holiday plan M9b §3.4-3.6)

    /// The spoken zone note for a Tokyo stop read from a London phone, at noon of the trip's first day (the stop is
    /// viewed before its days): "Times are Tokyo time, 8 hours ahead of you" (9 in winter).
    private func tokyoNote() -> String {
        let tokyo = TimeZone(identifier: "Asia/Tokyo")!, london = TimeZone(identifier: "Europe/London")!
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = tokyo
        let parts = day(0).split(separator: "-").compactMap { Int($0) }
        let noon = calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2], hour: 12))!
        let hours = (tokyo.secondsFromGMT(for: noon) - london.secondsFromGMT(for: noon)) / 3600
        return "Times are Tokyo time, \(hours) hours ahead of you"
    }

    @MainActor
    private func launch(arguments extra: [String], environment: [String: String] = [:]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                               "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedPlaces", "YES"] + extra
        app.launchEnvironment = environment
        app.launch()
        return app
    }

    /// A London phone and a Tokyo stop: the stop's agenda, its Day screen and a plan's details say whose time it is.
    @MainActor
    func testZoneNoteShowsForAFarAwayStop() {
        let app = launch(arguments: ["-clearlist.uiTestSeedWeather", "forecast", "-clearlist.uiTestSeedTripZone", "Asia/Tokyo"],
                         environment: ["TZ": "Europe/London"])
        openLondon(in: app)
        let note = element(app, "trip-zone-note")
        XCTAssertTrue(note.waitForExistence(timeout: 10), "The zone note sits under the day strip")
        XCTAssertEqual(note.label, tokyoNote())
        XCTAssertFalse(element(app, "trip-zone-none").exists)

        app.showStopDay(day(0))
        let open = app.buttons["day-open-\(day(0))"]
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        open.tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
        XCTAssertTrue(element(app, "trip-zone-note").waitForExistence(timeout: 5), "and the Day screen's first row")
        XCTAssertEqual(element(app, "trip-zone-note").label, tokyoNote())

        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@", "plan-", "British Museum")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        card.tap()
        let footer = element(app, "plan-zone-footer")
        XCTAssertTrue(footer.waitForExistence(timeout: 10), "Item Details says the plan's times are Tokyo time")
        XCTAssertTrue(footer.label.hasPrefix("Times are Tokyo time (GMT+9). Starts at "), footer.label)
        XCTAssertTrue(footer.label.hasSuffix(" your time."), footer.label)
    }

    /// The same phone and stop: no note at all.
    @MainActor
    func testNoZoneNoteWhenTheStopIsInThePhonesZone() {
        let app = launch(arguments: ["-clearlist.uiTestSeedWeather", "forecast"], environment: ["TZ": "Europe/London"])
        openLondon(in: app)
        XCTAssertTrue(element(app, "stop-agenda").exists)
        XCTAssertFalse(element(app, "trip-zone-note").waitForExistence(timeout: 2))
        XCTAssertFalse(element(app, "trip-zone-none").exists)
    }

    /// A trip with no place has no zone: it says the times follow the phone, and an editor can add a place.
    @MainActor
    func testZonelessTripSaysTheTimesFollowThisPhone() {
        let app = launch(arguments: ["-clearlist.uiTestSeedWeather", "forecast", "-clearlist.uiTestSeedTripZone", "none"],
                         environment: ["TZ": "Europe/London"])
        openLondon(in: app)
        let none = element(app, "trip-zone-none")
        XCTAssertTrue(none.waitForExistence(timeout: 10))
        XCTAssertEqual(none.label, "Times follow this phone's time zone.")
        XCTAssertFalse(element(app, "trip-zone-note").exists)
        let add = element(app, "trip-zone-add-place")
        XCTAssertTrue(add.exists)
        add.tap()
        XCTAssertTrue(element(app, "stop-details-sheet").waitForExistence(timeout: 5), "Add a Place opens the stop's details")
    }

    /// Offline with last night's forecast and travel times: the plans, "Updated" and a greyed gap all show.
    @MainActor
    func testTripOpensOfflineWithSavedWeatherAndTimes() {
        let app = launch(arguments: ["-clearlist.uiTestSeedWeather", "stale", "-clearlist.uiTestSeedTravel", "stale"])
        openLondon(in: app)
        let plans = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@", "plan-", "British Museum"))
        XCTAssertTrue(plans.firstMatch.waitForExistence(timeout: 10), "The plans come from the device")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "day-chip-")).firstMatch.waitForExistence(timeout: 10),
                      "The saved forecast shows on the day strip")
        let gap = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@", "gap-", "last known")).firstMatch
        XCTAssertTrue(gap.waitForExistence(timeout: 15), "The travel time is the last one, greyed")
        let updated = element(app, "weather-updated")
        var swipes = 0
        while !updated.exists && swipes < 6 {
            app.swipeUp()
            swipes += 1
        }
        XCTAssertTrue(updated.waitForExistence(timeout: 5), "and says when it was fetched")
        XCTAssertTrue(updated.label.hasPrefix("Updated "), updated.label)
    }

    // MARK: Calendar export (holiday plan M9b T7b)

    /// Trip menu: "Export to Calendar" opens the share sheet. The test stops there and never picks another app.
    @MainActor
    func testExportToCalendarFromTheMoreMenuOpensTheShareSheet() {
        let app = launch(seed: true)
        XCTAssertTrue(openTrip(in: app), "The seeded trip opens")
        element(app, "trip-more").tap()
        let item = app.menuButton("trip-export-calendar", title: "Export to Calendar")
        XCTAssertTrue(item.waitForExistence(timeout: 5), "More has Export to Calendar")
        XCTAssertEqual(item.label, "Export to Calendar", "It opens the share sheet, which acts at once, so no ellipsis")
        item.tap()
        XCTAssertTrue(app.otherElements["ActivityListView"].waitForExistence(timeout: 15), "the system share sheet appears")
    }

    /// Day screen: a day that can't be optimised (the first day's plans are all timed) has Export Day to Calendar in the
    /// toolbar itself, not in a More menu of one item, and it opens the share sheet for that day. The test stops there.
    @MainActor
    func testExportDayOpensTheShareSheet() {
        let app = launch(seed: true)
        openLondon(in: app)
        app.showStopDay(day(0))
        let open = app.buttons["day-open-\(day(0))"]
        XCTAssertTrue(open.waitForExistence(timeout: 10))
        open.tap()
        XCTAssertTrue(element(app, "trip-day").waitForExistence(timeout: 5))
        let export = app.buttons["day-export-calendar"]
        XCTAssertTrue(export.waitForExistence(timeout: 5), "the Day toolbar has the export button")
        XCTAssertFalse(app.buttons["day-more"].exists, "no More menu of one item")
        XCTAssertEqual(export.label, "Export Day to Calendar")
        export.tap()
        XCTAssertTrue(app.otherElements["ActivityListView"].waitForExistence(timeout: 15), "the system share sheet appears")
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
        app.listRow("Spring tour").tapToOpen()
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
