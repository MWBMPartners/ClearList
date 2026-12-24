import XCTest

/// Setting a trip up (docs/plans/designs/F5-trip-setup.md §6): several places in New List make a stop each, Add Stay
/// writes a hotel's check-in and check-out, and the add bar keeps the keyboard for the next plan. A stay finds its leg
/// from the hotel (docs/plans/designs/F6-stay-finds-its-leg.md §5). No network: the trip seed is local and the place
/// search is canned ("Sagrada Família", "Sagrada Família Metro" and "Hôtel Plaza Athénée", in Paris).
final class TripSetupUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    /// A day of the seeded London stop: three days from today (London), as `ServicesTripSeed.swift` lays it out.
    private func londonDay(_ offset: Int) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/London")!
        let date = calendar.date(byAdding: .day, value: 3 + offset, to: Date())!
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
    }

    /// A day `offset` days from today on the phone's calendar, as New List's range calendar names its cells.
    private func localDay(_ offset: Int) -> String {
        let date = Calendar.current.date(byAdding: .day, value: offset, to: Date())!
        let parts = Calendar.current.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
    }

    @MainActor
    private func launch(seedTrip: Bool, extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        var arguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                         "-clearlist.uiTestSeedPlaces", "YES"]
        if seedTrip { arguments += ["-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast"] }
        app.launchArguments = arguments + extra
        app.launch()
        return app
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    private func plan(_ app: XCUIApplication, containing text: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label CONTAINS %@", text)).firstMatch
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

    /// Whether `field` has the keyboard's focus: read from the element, so it holds with the simulator's hardware keyboard too.
    private func hasFocus(_ field: XCUIElement) -> Bool {
        (field.value(forKey: "hasKeyboardFocus") as? Bool) == true
    }

    /// On Find a Place: types `fragment` and taps the first canned result.
    @MainActor
    private func pickPlace(_ fragment: String, in app: XCUIApplication) {
        XCTAssertTrue(app.navigationBars["Find a Place"].waitForExistence(timeout: 5), "Find a Place opens")
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        // Find a Place opens on the trip's typed name for its first place: clear it first.
        let clear = app.buttons["Clear text"]
        if clear.exists { clear.tap() }
        search.typeText(fragment)
        let first = app.buttons["place-result-0"]
        XCTAssertTrue(first.waitForExistence(timeout: 5), "The canned search finds \(fragment)")
        first.tapWhenStill()
    }

    /// Taps a day on the range calendar, moving on a month (at most two) when the day is in a later one.
    @MainActor
    private func tapCalendarDay(_ day: String, in app: XCUIApplication) {
        let cell = element(app, "range-day-\(day)")
        for _ in 0..<2 where !cell.exists { element(app, "range-next-month").tap() }
        XCTAssertTrue(cell.waitForExistence(timeout: 5), "The calendar shows \(day)")
        cell.tap()
    }

    /// The seeded trip's overview.
    @MainActor
    private func openTrip(in app: XCUIApplication) {
        app.listRow("Spring tour").tapToOpen()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
    }

    @MainActor
    private func openLondon(in app: XCUIApplication) {
        openTrip(in: app)
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        card.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10))
    }

    /// F5 §1: two places and a week in New List make a trip with a stop for each, sharing the days. F7 §1: the shares
    /// are a suggestion, grey; a tap on one opens its calendar, a tap on a later day sets that place's own days, and the
    /// other place shares the rest.
    @MainActor
    func testSeveralPlacesMakeAStopEach() {
        let app = launch(seedTrip: false)
        let newList = app.buttons["new-list"].firstMatch
        XCTAssertTrue(newList.waitForExistence(timeout: 10))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        let kind = app.buttons["kind-trip"]
        // The kinds' strip is the shortest scroll view holding them (as TripUITests finds it).
        let strips = app.scrollViews.containing(.button, identifier: "kind-todo").allElementsBoundByIndex
        let picker = strips.min { $0.frame.height < $1.frame.height } ?? app.scrollViews.firstMatch
        for _ in 0..<12 where !(kind.exists && kind.isHittable) { picker.swipeLeft(velocity: .slow) }
        XCTAssertTrue(kind.waitForExistence(timeout: 5), "New List offers the Trip kind")
        kind.tap()
        field.tap()
        let name = "UI Tour \(UUID().uuidString.prefix(4))"
        field.typeText(name)

        app.buttons["new-trip-place"].tapWhenStill()
        pickPlace("Sagr", in: app)
        XCTAssertTrue(app.buttons["new-trip-place"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["new-trip-place"].label.contains("Sagrada Família"), app.buttons["new-trip-place"].label)
        XCTAssertTrue(element(app, "range-calendar").waitForExistence(timeout: 5), "The calendar opens by itself after the first place")
        XCTAssertFalse(element(app, "new-trip-places-note").exists, "One place is the trip's own")

        app.buttons["new-trip-place-add"].tap()
        pickPlace("Metro", in: app)
        let second = app.buttons["new-trip-place-2"]
        XCTAssertTrue(second.waitForExistence(timeout: 5), "The second place has its own row")
        XCTAssertTrue(second.label.contains("Sagrada Família Metro"), second.label)
        XCTAssertTrue(app.buttons["new-trip-place-remove-2"].exists)
        XCTAssertTrue(element(app, "new-trip-places-note").exists, "Two places: each becomes a stop")

        // A week from three days ahead: 4 days each, sharing the middle (travel) day.
        tapCalendarDay(localDay(3), in: app)
        tapCalendarDay(localDay(9), in: app)
        let days = app.buttons["new-trip-place-days"]
        let secondDays = app.buttons["new-trip-place-days-2"]
        XCTAssertTrue(waitUntil { days.exists && days.label.contains("–") }, "Each place shows its share of the days")
        XCTAssertTrue(secondDays.label.contains("–"), secondDays.label)
        XCTAssertEqual(days.value as? String, "Suggested", "Not by grey alone: the shares are a suggestion")
        XCTAssertTrue(element(app, "new-trip-days-note").exists, "The note says how to change them")
        capture("New List, two places", app: app)

        // The first place's own days: its calendar, then one tap on a later day than its first.
        let shared = secondDays.label
        days.tap()
        tapCalendarDay(localDay(4), in: app)
        XCTAssertTrue(waitUntil { (days.value as? String ?? "").isEmpty }, "The first place's days are the user's now")
        XCTAssertNotEqual(secondDays.label, shared, "The second place shares the rest")
        XCTAssertEqual(secondDays.value as? String, "Suggested", "And is still a suggestion")
        XCTAssertFalse(element(app, "range-calendar").exists, "The calendar closes on a whole range")
        capture("New List, a place's own days", app: app)

        app.buttons["create-list"].tapWhenStill()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10), "The trip opens on its overview")
        for stop in ["Sagrada Família,", "Sagrada Família Metro,"] {
            let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", stop)).firstMatch
            XCTAssertTrue(card.waitForExistence(timeout: 5), "A stop for \(stop)")
        }
        XCTAssertFalse(element(app, "trip-empty").exists, "The trip has its stops, so it doesn't ask where and when")
        capture("A trip with two stops", app: app)
    }

    /// F5 §3: Add Stay on London proposes the stop's nights; Add writes a check-in on its first day and a check-out on
    /// its last, named as booking import names them.
    @MainActor
    func testAddStayWritesACheckInAndACheckOut() {
        let app = launch(seedTrip: true)
        openLondon(in: app)
        element(app, "trip-more").tap()
        let item = app.menuButton("trip-add-stay", title: "Add Stay…")
        XCTAssertTrue(item.waitForExistence(timeout: 5), "A stop's More menu offers Add Stay")
        item.tap()
        pickPlace("Sagr", in: app)
        XCTAssertTrue(app.navigationBars["Add Stay"].waitForExistence(timeout: 5), "The stay's form follows the result")
        XCTAssertEqual(app.textFields["stop-name"].value as? String, "Sagrada Família", "The result names the stay")
        // The sheet opens at half height: the footer is under the calendar.
        app.reveal(element(app, "stay-note"))
        XCTAssertTrue(element(app, "stay-note").exists, "The footer says what Add writes")
        XCTAssertFalse(element(app, "stay-outside").exists, "The proposed nights are London's own")
        // F6 §2: Barcelona is far from London and from Paris. The stay stays where it was opened, and the footer says so.
        XCTAssertTrue(element(app, "stay-far").exists, "A hotel far from every stop is pointed out")
        XCTAssertFalse(element(app, "stay-stop-suggested").exists, "London was chosen by opening Add Stay on it: nothing to confirm")
        let add = app.buttons["stop-save"]
        XCTAssertTrue(add.isEnabled, "London's three days are proposed: Add is one tap")
        capture("Add Stay", app: app)
        add.tap()

        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10))
        app.showStopDay(londonDay(0))
        XCTAssertTrue(plan(app, containing: "Check in: Sagrada Família").waitForExistence(timeout: 5), "The check-in is on the first day")
        app.showStopDay(londonDay(2))
        XCTAssertTrue(plan(app, containing: "Check out: Sagrada Família").waitForExistence(timeout: 5), "The check-out is on the last")
        capture("The stay's check-out", app: app)
    }

    /// F7 §4: after a stay fills London's nights, a toast offers Add Next Stay. It opens Add Stay on the trip, which
    /// suggests the next stop with nights left (Paris), greyed as any suggestion. The second hotel is in Barcelona, in
    /// no stop, so Paris can only be the opening suggestion (a Paris hotel would suggest Paris by itself).
    @MainActor
    func testAddNextStaySuggestsTheNextStop() {
        let app = launch(seedTrip: true)
        openLondon(in: app)
        element(app, "trip-more").tap()
        let item = app.menuButton("trip-add-stay", title: "Add Stay…")
        XCTAssertTrue(item.waitForExistence(timeout: 5))
        item.tap()
        pickPlace("Sagr", in: app)
        let add = app.buttons["stop-save"]
        XCTAssertTrue(add.waitForExistence(timeout: 5) && add.isEnabled, "London's nights are proposed")
        add.tap()

        let next = element(app, "trip-next-stay")
        XCTAssertTrue(next.waitForExistence(timeout: 5), "Add Next Stay is offered after the stay")
        let message = element(app, "trip-undo-message").label
        XCTAssertTrue(message.contains("Next: Paris"), "It says where the next stay would go: \(message)")
        capture("Add Next Stay", app: app)
        next.tap()
        pickPlace("Sagr", in: app)
        XCTAssertTrue(app.navigationBars["Add Stay"].waitForExistence(timeout: 5), "Add Stay opens again")
        let rows = app.descendants(matching: .any).matching(identifier: "stay-stop")
        app.reveal(rows.firstMatch)
        let shown = rows.allElementsBoundByIndex.map { "\($0.label) \($0.value as? String ?? "")" }.joined(separator: " ")
        XCTAssertTrue(shown.contains("Paris") && shown.contains("Suggested"), "Paris, the next stop, is suggested: \(shown)")
        XCTAssertFalse(app.buttons["stop-save"].isEnabled, "A suggestion still waits for a tap")
    }

    /// F6 §2: Add Stay from the trip's own More menu suggests its first leg with nights left (London). A Paris hotel
    /// suggests Paris instead, greyed, with Paris's nights; Add waits until a tap on the suggestion confirms it, then
    /// writes the check-in on Paris's first day.
    @MainActor
    func testAHotelSuggestsItsStopAndATapConfirmsIt() {
        let app = launch(seedTrip: true)
        openTrip(in: app)
        element(app, "trip-more").tap()
        let item = app.menuButton("trip-add-stay", title: "Add Stay…")
        XCTAssertTrue(item.waitForExistence(timeout: 5), "A trip with stops offers Add Stay too")
        item.tap()
        pickPlace("Plaza", in: app)
        XCTAssertTrue(app.navigationBars["Add Stay"].waitForExistence(timeout: 5), "The stay's form follows the result")
        XCTAssertEqual(app.textFields["stop-name"].value as? String, "Hôtel Plaza Athénée", "The result names the stay")
        let rows = app.descendants(matching: .any).matching(identifier: "stay-stop")
        app.reveal(rows.firstMatch)
        XCTAssertTrue(rows.firstMatch.exists, "With two stops, the Stop row shows the stay's")
        let shown = rows.allElementsBoundByIndex.map { "\($0.label) \($0.value as? String ?? "")" }.joined(separator: " ")
        XCTAssertTrue(shown.contains("Paris"), "The hotel suggests Paris: \(shown)")
        XCTAssertTrue(shown.contains("Suggested"), "Not by grey alone: VoiceOver says it's a suggestion: \(shown)")
        // The sheet opens at half height: the footer is under the calendar.
        app.reveal(element(app, "stay-note"))
        let why = element(app, "stay-stop-suggested")
        XCTAssertTrue(why.exists, "The footer says the stop is a suggestion, and how to confirm it")
        // F7 §2: and why: the Plaza Athénée is 3.6 km from the seeded Paris (`UtilitiesUITestSeeds.swift`).
        XCTAssertTrue(why.label.contains("from Paris") && (why.label.contains("4 km") || why.label.contains("2 mi")),
                      "The suggestion says how far the hotel is from Paris: \(why.label)")
        XCTAssertTrue(element(app, "stay-stop-other").exists, "Another stop is one tap away, in plain sight")
        XCTAssertFalse(element(app, "stay-far").exists, "The hotel is in Paris")
        XCTAssertFalse(element(app, "stay-outside").exists, "The proposed nights are Paris's own")
        let add = app.buttons["stop-save"]
        XCTAssertFalse(add.isEnabled, "The app only suggests: Add waits for the user to confirm the stop")
        capture("A stop the hotel suggests", app: app)

        app.reveal(rows.firstMatch)
        rows.firstMatch.tap()
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isEnabled == true"), object: add)
        XCTAssertEqual(XCTWaiter().wait(for: [enabled], timeout: 5), .completed, "A tap on the suggestion confirms it")
        let confirmed = rows.allElementsBoundByIndex.map { "\($0.label) \($0.value as? String ?? "")" }.joined(separator: " ")
        XCTAssertTrue(confirmed.contains("Paris"), "The confirmed stop is Paris: \(confirmed)")
        XCTAssertFalse(confirmed.contains("Suggested"), "VoiceOver no longer calls it a suggestion: \(confirmed)")
        // The footer is under the calendar: scroll to it before saying it's gone.
        app.reveal(element(app, "stay-note"))
        XCTAssertTrue(element(app, "stay-note").exists)
        XCTAssertFalse(element(app, "stay-stop-suggested").exists, "Confirmed: nothing left to confirm")
        XCTAssertFalse(element(app, "stay-stop-other").exists, "Confirmed: the Stop row is a plain menu again")
        capture("The suggested stop confirmed", app: app)
        add.tap()

        // Paris's days follow London's three (`ServicesTripSeed.swift`).
        let paris = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "Paris")).firstMatch
        XCTAssertTrue(paris.waitForExistence(timeout: 10), "Back on the trip")
        paris.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10))
        app.showStopDay(londonDay(3))
        XCTAssertTrue(plan(app, containing: "Check in: Hôtel Plaza Athénée").waitForExistence(timeout: 5),
                      "The check-in is on Paris's first day")
        app.showStopDay(londonDay(4))
        XCTAssertTrue(plan(app, containing: "Check out: Hôtel Plaza Athénée").waitForExistence(timeout: 5),
                      "The check-out is on its last")
        capture("The stay in Paris", app: app)
    }

    /// F8 §4 (docs/plans/designs/F8-suggestions-you-can-trust.md): a confirmed suggestion can be taken back for 5 s:
    /// "Paris confirmed." with Undo, which brings the greyed suggestion back, and Add waits again. The steps between the
    /// confirmation and the Undo tap (a wait, a scroll, a screenshot) can outlast 5 s on a slow runner, and outlasted 12, so the window is 30 s
    /// here (`StopDetailsSheet.undoSeconds`).
    @MainActor
    func testAConfirmedStopCanBeUndone() {
        let app = launch(seedTrip: true, extra: ["-clearlist.uiTestUndoWindow", "30"])
        openTrip(in: app)
        element(app, "trip-more").tap()
        let item = app.menuButton("trip-add-stay", title: "Add Stay…")
        XCTAssertTrue(item.waitForExistence(timeout: 5))
        item.tap()
        pickPlace("Plaza", in: app)
        XCTAssertTrue(app.navigationBars["Add Stay"].waitForExistence(timeout: 5))
        let row = app.descendants(matching: .any).matching(identifier: "stay-stop").firstMatch
        app.reveal(row)
        row.tap()
        let add = app.buttons["stop-save"]
        let enabled = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isEnabled == true"), object: add)
        XCTAssertEqual(XCTWaiter().wait(for: [enabled], timeout: 5), .completed, "Confirmed")
        app.reveal(element(app, "stay-note"))
        let undo = element(app, "stay-stop-undo")
        XCTAssertTrue(undo.exists, "Undo is offered under the confirmation")
        XCTAssertTrue(element(app, "stay-stop-confirmed").label.contains("Paris"), element(app, "stay-stop-confirmed").label)
        capture("A confirmed stop, with Undo", app: app)
        undo.tap()
        // The footer sits under the calendar, and a list builds only the rows on screen: scroll to it first.
        app.reveal(element(app, "stay-note"))
        XCTAssertTrue(element(app, "stay-stop-suggested").waitForExistence(timeout: 5), "The suggestion is back")
        XCTAssertFalse(add.isEnabled, "And waits for a tap again")
        XCTAssertFalse(element(app, "stay-stop-undo").exists)
        // Confirmed again, Undo goes by itself when its window ends.
        app.reveal(row)
        row.tap()
        let again = XCTNSPredicateExpectation(predicate: NSPredicate(format: "isEnabled == true"), object: add)
        XCTAssertEqual(XCTWaiter().wait(for: [again], timeout: 5), .completed)
        let gone = XCTNSPredicateExpectation(predicate: NSPredicate(format: "exists == false"), object: element(app, "stay-stop-undo"))
        XCTAssertEqual(XCTWaiter().wait(for: [gone], timeout: 45), .completed, "Undo goes by itself")
        XCTAssertTrue(add.isEnabled, "The confirmation stays")
    }

    /// F6 §2: the suggestion is never forced. Touch and hold on it lists the trip's stops; picking London puts the
    /// Paris hotel in London with London's nights.
    @MainActor
    func testHoldingTheSuggestedStopPicksAnother() {
        let app = launch(seedTrip: true)
        openTrip(in: app)
        element(app, "trip-more").tap()
        let item = app.menuButton("trip-add-stay", title: "Add Stay…")
        XCTAssertTrue(item.waitForExistence(timeout: 5))
        item.tap()
        pickPlace("Plaza", in: app)
        XCTAssertTrue(app.navigationBars["Add Stay"].waitForExistence(timeout: 5))
        let row = app.descendants(matching: .any).matching(identifier: "stay-stop").firstMatch
        app.reveal(row)
        row.press(forDuration: 1.0)
        let london = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "London ·")).firstMatch
        XCTAssertTrue(london.waitForExistence(timeout: 5), "Touch and hold lists the trip's stops")
        capture("The trip's stops behind the suggestion", app: app)
        london.tap()
        app.reveal(element(app, "stay-note"))
        XCTAssertFalse(element(app, "stay-stop-suggested").exists, "Picked: nothing left to confirm")
        let add = app.buttons["stop-save"]
        XCTAssertTrue(add.isEnabled, "London's own nights are proposed")
        add.tap()

        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 10), "Back on the trip")
        card.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10))
        app.showStopDay(londonDay(0))
        XCTAssertTrue(plan(app, containing: "Check in: Hôtel Plaza Athénée").waitForExistence(timeout: 5),
                      "The user's pick wins over the hotel's suggestion")
    }

    /// F7 §2: another stop is in plain sight too: Pick Another Stop… under the suggestion lists the others, and picking
    /// London chooses it with London's nights.
    @MainActor
    func testPickAnotherStopIsInPlainSight() {
        let app = launch(seedTrip: true)
        openTrip(in: app)
        element(app, "trip-more").tap()
        let item = app.menuButton("trip-add-stay", title: "Add Stay…")
        XCTAssertTrue(item.waitForExistence(timeout: 5))
        item.tap()
        pickPlace("Plaza", in: app)
        XCTAssertTrue(app.navigationBars["Add Stay"].waitForExistence(timeout: 5))
        let other = element(app, "stay-stop-other")
        app.reveal(other)
        XCTAssertTrue(other.exists, "Under the suggestion, a row picks another stop")
        other.tap()
        let london = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "London ·")).firstMatch
        XCTAssertTrue(london.waitForExistence(timeout: 5), "It lists the other stops")
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Paris ·")).firstMatch.exists,
                       "Not the suggested one: a tap on the suggestion confirms that")
        capture("Pick Another Stop…", app: app)
        london.tap()
        app.reveal(element(app, "stay-note"))
        XCTAssertFalse(element(app, "stay-stop-suggested").exists, "Picked: nothing left to confirm")
        XCTAssertFalse(element(app, "stay-stop-other").exists)
        XCTAssertTrue(app.buttons["stop-save"].isEnabled, "London's own nights are proposed")
    }

    /// F5 §4: after a plan is added the field keeps the keyboard, so the next is typed straight away; a time at the end
    /// is read as the plan's time. Return on an empty bar still closes the keyboard.
    @MainActor
    func testTheAddBarKeepsTheKeyboardForTheNextPlan() {
        let app = launch(seedTrip: true)
        openLondon(in: app)
        app.showStopDay(londonDay(2))
        let bar = app.textFields["add-plan"]
        XCTAssertTrue(bar.waitForExistence(timeout: 5))
        bar.tap()
        bar.typeText("Supper 19:30\n")
        XCTAssertTrue(plan(app, containing: "Supper").waitForExistence(timeout: 5), "The plan is added")
        XCTAssertFalse(plan(app, containing: "Supper 19:30").exists, "The time at the end is the plan's time, not its name")
        XCTAssertTrue(waitUntil { self.hasFocus(bar) }, "The field keeps the keyboard for the next plan")
        app.typeText("Night walk 21:00\n")
        XCTAssertTrue(plan(app, containing: "Night walk").waitForExistence(timeout: 5), "The next plan is typed without a tap")
        capture("Two plans typed in a row", app: app)
        app.typeText("\n")
        XCTAssertTrue(waitUntil { !self.hasFocus(bar) }, "Return on an empty bar closes the keyboard")
    }
}
