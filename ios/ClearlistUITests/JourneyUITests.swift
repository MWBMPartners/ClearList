import XCTest

/// The reference journeys of docs/clearlist-v2/BRIEF.md §11, each from start to end through the real screens, on made-up
/// data with the DEBUG stand-ins: no network and no model. A step a simulator can't show is not faked; the journey stops
/// before it and the comment says why. The table in docs/clearlist-v2/ACCEPTANCE.md repeats those limits.
final class JourneyUITests: XCTestCase {
    private let concert = "11111111-0000-4000-8000-0000000000a3"
    private let repeats = ["11111111-0000-4000-8000-0000000000b1", "11111111-0000-4000-8000-0000000000b2",
                           "11111111-0000-4000-8000-0000000000b3"]
    private let stay = "11111111-0000-4000-8000-0000000000a4"
    private let daysOut = "33333333-0000-4000-8000-000000000001"

    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // MARK: A. Lists first

    /// Not shown: an upgrade over V1's data (`UpgradeSafetyTests`), a scan (camera and server), and sharing with another person.
    @MainActor
    func testJourneyAListsFirst() {
        // No start screen in the launch arguments: they would win over what the person picks. Home first, so that opening
        // on Lists afterwards is the person's choice and not the default.
        var app = launch(start: nil)
        chooseStartScreen("Home", in: app)
        app.terminate()
        app = launch(start: nil)
        XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 30), "The app opens on Home, as chosen")
        chooseStartScreen("Lists", in: app)
        app.terminate()
        app = launch(start: nil)
        XCTAssertTrue(app.navigationBars["Lists"].waitForExistence(timeout: 30), "The app opens on Lists, as chosen")
        XCTAssertFalse(app.buttons["ask-continue"].exists, "No AI sign-in or agreement is asked for")

        let name = "Weekly \(UUID().uuidString.prefix(6))"
        tap(app, "new-list")
        type(app, "new-list-name", name)
        tap(app, "create-list")
        let add = app.textFields["add-item"]
        XCTAssertTrue(add.waitForExistence(timeout: 10), "The new list opens")
        for item in ["Milk", "Bread", "Eggs"] {
            add.tap()
            add.typeText(item + "\n")
        }
        app.closeKeyboard()
        let milk = app.buttons.matching(NSPredicate(format: "identifier == %@ AND label == %@", "item-toggle-Milk", "Milk")).firstMatch
        XCTAssertTrue(milk.waitForExistence(timeout: 5))
        milk.tap()
        XCTAssertTrue(app.buttons["Show collected items"].waitForExistence(timeout: 5), "Milk is collected")

        app.startSoloShopping()
        XCTAssertTrue(app.staticTexts["Bread"].waitForExistence(timeout: 10), "Shopping shows what is left")
        capture("A shopping", app)
        app.buttons["Close Shopping Mode"].firstMatch.tap()
        app.backToLists()

        tap(app, "Settings")
        tap(app, "settings-insights")
        XCTAssertTrue(app.navigationBars["Insights"].waitForExistence(timeout: 10), "Spending is under Insights")
        XCTAssertTrue(app.buttons["Receipts"].firstMatch.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Export Spending"].firstMatch.exists, "Spending can still be exported")
        capture("A insights", app)
        app.terminate()

        app = launch(start: nil)
        app.listRow(name).tap()
        XCTAssertTrue(app.buttons["Show collected items"].waitForExistence(timeout: 10), "The collected item was kept")
        XCTAssertTrue(app.buttons["Bread, details"].exists)
        XCTAssertTrue(app.buttons["Eggs, details"].exists)
        // Finding the row may have left a search open over the bar, so Settings is opened from a fresh start.
        app.terminate()
        app = launch(start: nil)
        tap(app, "Settings")
        let export = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Export All Lists")).firstMatch
        app.reveal(export)
        export.tap()
        XCTAssertTrue(element(app, "ActivityListView").waitForExistence(timeout: 15), "The lists export opens the share sheet")
    }

    // MARK: B. Travel through capture

    /// The captures are the inbox's canned server and the booking import's canned reply. Not shown: the share sheet, reading
    /// a real PDF or screenshot (a model), live prices, and a second person on a shared trip.
    @MainActor
    func testJourneyBTravelThroughCapture() {
        let app = launch(start: "home", ["-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedTripHub", "YES",
                                         "-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestSeedWeather", "unconfigured",
                                         "-clearlist.uiTestSeedTravel", "stub", "-clearlist.uiTestMapStub", "YES",
                                         "-clearlist.uiTestSeedInbox", "YES", "-clearlist.uiTestSeedDestinations", "YES",
                                         "-clearlist.uiTestSeedBooking", "spring-tour", "-clearlist.uiTestSeedBookingInbox", "RESET",
                                         "-clearlist.uiTestTapWindow", "0.2", "-ClearlistCooking", "none"])
        let deadline = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "home-card-cancelBy")).firstMatch
        XCTAssertTrue(deadline.waitForExistence(timeout: 40), "Home shows the real cancel-by date")
        capture("B Home deadline", app)

        // Captured things wait for review: one is moved to a list, the other makes its own trip.
        tap(app, "inbox-button")
        XCTAssertTrue(element(app, "inbox-suggestion-\(concert)").waitForExistence(timeout: 30))
        save(concert, to: daysOut, in: app)
        let makeTrip = element(app, "inbox-save-to-\(stay)")
        search(app, makeTrip)
        XCTAssertTrue(makeTrip.label.hasPrefix("Make new trip"), makeTrip.label)
        makeTrip.tap()
        // Where the suggestion includes the phone's calendar, the system's own editor opens, filled in: the event is added.
        finishCalendar(app)
        XCTAssertTrue(element(app, "inbox-filed").waitForExistence(timeout: 30), "Where the stay went, with Undo")
        capture("B stay filed", app)
        tap(app, "inbox-filed-close")
        app.swipeDown(velocity: .fast)
        if element(app, "inbox-sheet").exists { app.swipeDown(velocity: .fast) }
        XCTAssertTrue(element(app, "inbox-sheet").waitForNonExistence(timeout: 10))

        app.reveal(deadline, above: true)
        deadline.tap()
        // The card opens the trip at the plan's own day; Back leads out to the trip and its hub.
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Tower of London")).firstMatch
            .waitForExistence(timeout: 20), "The card opens the plan's day")
        capture("B plan day", app)
        app.navigationBars.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(element(app, "trip-hub").waitForExistence(timeout: 20), "Back leads out to the trip")

        // A pasted confirmation is reviewed and added; the same one again adds nothing twice.
        importBooking(app)
        XCTAssertEqual(element(app, "booking-add").label, "Add 4 Plans")
        element(app, "booking-add").tap()
        XCTAssertTrue(element(app, "booking-added").waitForExistence(timeout: 10))
        importBooking(app)
        for index in 0..<4 {
            XCTAssertTrue(element(app, "booking-duplicate-\(index)").exists, "Row \(index) is already in the trip")
        }
        app.reveal(element(app, "booking-add"))
        XCTAssertFalse(app.buttons["booking-add"].isEnabled, "Nothing to add twice")
        element(app, "booking-cancel").tap()
        if app.buttons["Discard"].waitForExistence(timeout: 2) { app.buttons["Discard"].tap() }
        XCTAssertTrue(element(app, "booking-import").waitForNonExistence(timeout: 10))

        // Where to stay: compared from what is saved, marked as estimates, chosen, and never booked.
        tap(app, "trip-hub-stay")
        let addPlace = element(app, "stay-add-place")
        XCTAssertTrue(addPlace.waitForExistence(timeout: 10))
        addPlace.tap()
        let field = app.searchFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("Plaza")
        let result = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Plaza")).firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 5))
        result.tapWhenStill()
        // At the foot of a sheet as long as the trip's plans.
        let compare = element(app, "stay-compare")
        for _ in 0..<20 where !(compare.exists && compare.isHittable) { app.swipeUp() }
        compare.tap()
        let option = element(app, "stay-option-1")
        app.reveal(option)
        XCTAssertTrue(option.label.contains("estimated"), option.label)
        capture("B where to stay", app)
        tap(app, "stay-choose-1")
        tap(app, "stay-review")
        let preview = element(app, "stay-preview")
        app.reveal(preview)
        XCTAssertTrue(preview.label.contains("Nothing is booked"), preview.label)
        tap(app, "stay-add-to-trip")
        XCTAssertTrue(app.staticTexts["Added to the trip. Nothing has been booked."].waitForExistence(timeout: 10))
        element(app, "stay-close").tap()

        // An amended confirmation: the difference is shown and only what is accepted changes.
        // Clear of the tab bar too: under it, a tap goes to the Home tab.
        let museum = element(app, "trip-hub-booking-British Museum")
        search(app, museum, foot: 120)
        museum.tap()
        tap(app, "plan-compare-booking")
        let change = element(app, "booking-change-cost")
        XCTAssertTrue(change.waitForExistence(timeout: 5))
        XCTAssertTrue(change.label.contains("24.00") && change.label.contains("26.00"), change.label)
        tap(app, "booking-accept-cost")
        XCTAssertTrue(app.staticTexts["Updated"].firstMatch.waitForExistence(timeout: 5))
        capture("B amended booking", app)
    }

    // MARK: C. Dinner party

    /// The one request reaches Ask and stops before Send: the plan it would draft needs a model, and no card summarises the
    /// request on the device (a finding, see ACCEPTANCE.md). The dinner is then planned by hand. Not shown: sharing with a
    /// group and three cooks on three phones; `-ClearlistCooking shared` stands a made-up second cook in.
    @MainActor
    func testJourneyCDinnerParty() {
        var app = launch(start: "home", ["-clearlist.uiTestAsk", "YES"])
        ask("Plan a dinner party for 8 on Saturday at 7pm with a £100 budget", in: app)
        XCTAssertTrue(app.buttons["ask-continue"].waitForExistence(timeout: 15), "Nothing is planned before the agreement")
        capture("C request", app)
        app.terminate()

        app = launch(start: "lists")
        let recipe = "Lamb \(UUID().uuidString.prefix(4))"
        tap(app, "recipes-button")
        tap(app, "recipes-add")
        tap(app, "recipes-add-hand")
        type(app, "recipe-form-title", recipe)
        type(app, "recipe-form-servings", "2")
        type(app, "recipe-form-ingredient-1", "200 g spaghetti")
        type(app, "recipe-form-step-1", "Boil the pasta for 10 minutes")
        // A step is timed by its Minutes box; a time in the words is only offered as a suggestion.
        type(app, "recipe-form-step-minutes-1", "10")
        tap(app, "recipe-form-save")
        XCTAssertTrue(element(app, "recipe-title").waitForExistence(timeout: 10))
        app.terminate()

        app = launch(start: "home")
        let project = "Supper \(UUID().uuidString.prefix(4))"
        app.buttons["Groups"].firstMatch.tap()
        let new = app.buttons.matching(NSPredicate(format: "label == %@", "New Project")).firstMatch
        XCTAssertTrue(new.waitForExistence(timeout: 20))
        new.tap()
        type(app, "project-name", project)
        tap(app, "project-type")
        app.buttons["Dinner party"].firstMatch.tap()
        tap(app, "project-save")
        tap(app, "project-review")
        XCTAssertTrue(element(app, "dinner-title").waitForExistence(timeout: 10))
        let guests = app.buttons["dinner-guests-Increment"].firstMatch
        app.reveal(guests)
        for _ in 0..<8 { guests.tap() }
        tap(app, "dinner-add-recipe")
        app.buttons[recipe].firstMatch.tap()
        let scaled = app.descendants(matching: .any).matching(NSPredicate(format: "value == %@", "800 g spaghetti")).firstMatch
        app.reveal(scaled)
        XCTAssertTrue(scaled.exists, "Two servings' 200 g is 800 g for eight")
        tap(app, "dinner-add-job")
        let job = app.descendants(matching: .any).matching(NSPredicate(format: "placeholderValue == %@", "What to do")).firstMatch
        XCTAssertTrue(job.waitForExistence(timeout: 5))
        job.tap()
        job.typeText("Lay the table")
        app.dismissKeyboardByDragging()
        type(app, "dinner-budget", "100")
        app.dismissKeyboardByDragging()
        let money = element(app, "dinner-money")
        app.reveal(money)
        XCTAssertTrue(money.label.contains("no price"), "A missing price is said, not made up: \(money.label)")
        capture("C review project", app)
        tap(app, "dinner-save")
        XCTAssertTrue(element(app, "project-page").waitForExistence(timeout: 15), "Saved as one project")
        let task = app.buttons.matching(NSPredicate(format: "identifier == %@", "item-toggle-Lay the table")).firstMatch
        app.reveal(task)
        task.tap()
        capture("C project", app)
        app.terminate()

        // Cooking, with no server: the recipe's step with its own timer.
        app = launch(start: "lists", ["-ClearlistCooking", "none"])
        tap(app, "recipes-button")
        tap(app, "recipe-row-\(recipe)")
        tap(app, "recipe-start-cooking")
        tap(app, "cooking-start")
        let primary = app.buttons["cooking-primary"]
        XCTAssertTrue(primary.waitForExistence(timeout: 15))
        XCTAssertEqual(primary.label, "Start Timer")
        primary.tap()
        let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Allow"]
        if allow.waitForExistence(timeout: 3) { allow.tap() }
        XCTAssertTrue(app.staticTexts["cooking-timer"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertEqual(primary.label, "Done", "The timer running out doesn't mark the step done: the cook does")
        capture("C cooking", app)
        app.terminate()

        app = launch(start: "home", ["-ClearlistCooking", "shared"])
        XCTAssertTrue(app.buttons["cooking-primary"].waitForExistence(timeout: 30), "A shared session opens on your own step")
        XCTAssertTrue(app.staticTexts["cooking-current"].firstMatch.exists)
        capture("C cooking together", app)
        app.terminate()
        _ = launch(start: "home", ["-ClearlistCooking", "none"])
    }

    // MARK: D. Learn without bothering

    /// Three concerts saved to the same list teach the fourth; Forget takes it back. Not shown: the rule not firing for a
    /// revoked group or a hostile document (server: `inbox-rules-policy`, `inbox-destinations`).
    @MainActor
    func testJourneyDLearning() {
        let app = launch(start: "home", ["-clearlist.uiTestSeedInbox", "YES", "-clearlist.uiTestSeedDestinations", "YES",
                                         "-clearlist.uiTestSeedRepeats", "YES"])
        tap(app, "inbox-button")
        XCTAssertTrue(element(app, "inbox-sheet").waitForExistence(timeout: 30))
        let fourth = element(app, "inbox-suggestion-\(repeats[2])")
        search(app, fourth)
        XCTAssertFalse(fourth.label.contains("Days Out"), "Nothing learned yet: \(fourth.label)")
        for id in [concert, repeats[0], repeats[1]] { save(id, to: daysOut, in: app) }

        search(app, fourth)
        XCTAssertTrue(fourth.label.contains("Days Out"), fourth.label)
        XCTAssertTrue(fourth.label.contains("You saved the last 3"), "The reason is given: \(fourth.label)")
        capture("D learned suggestion", app)
        let other = element(app, "inbox-suggestion-\(stay)")
        search(app, other)
        XCTAssertFalse(other.label.contains("Days Out"), "An unrelated thing is not caught: \(other.label)")

        let open = element(app, "inbox-learned-card-open")
        search(app, open)
        capture("D what I learned", app)
        open.tap()
        let forget = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "inbox-learned-forget-")).firstMatch
        XCTAssertTrue(forget.waitForExistence(timeout: 10), "What was learned is listed")
        for _ in 0..<4 where forget.exists {
            app.reveal(forget)
            forget.tap()
        }
        XCTAssertTrue(forget.waitForNonExistence(timeout: 5))
        app.navigationBars.buttons["BackButton"].firstMatch.tap()
        search(app, fourth)
        XCTAssertFalse(fourth.label.contains("You saved"), "Forgotten: \(fourth.label)")
        XCTAssertFalse(element(app, "inbox-learned-card").exists, "No card without something new")
    }

    // MARK: E. Ask and Siri

    /// Not shown: Siri (needs a device), a written answer (needs the model: it stops at "What will be sent") and a refused
    /// microphone (the permission can't be set from a test).
    @MainActor
    func testJourneyEAskAndCommands() {
        var app = launch(start: "home", ["-clearlist.uiTestAsk", "YES", "-clearlist.uiTestSeedTrip", "YES",
                                         "-clearlist.uiTestSeedWeather", "unconfigured"])
        addToGroceries("add milk to groceries", in: app)
        XCTAssertFalse(app.buttons["ask-continue"].exists, "No model is asked")
        tap(app, "ask-card-Undo")
        XCTAssertTrue(app.staticTexts["Undone."].waitForExistence(timeout: 5))

        ask("What is left to do before our Spring tour trip?", in: app)
        tap(app, "ask-continue")
        let preview = element(app, "ask-preview")
        XCTAssertTrue(preview.waitForExistence(timeout: 10), "What goes is shown first")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Spring tour, a trip")).firstMatch.exists)
        XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Groceries, a")).firstMatch.exists,
                       "Only the trip, not the whole account")
        capture("E scoped question", app)
        app.buttons["Done"].firstMatch.tap()

        addToGroceries("add Theatre tickets to groceries", in: app)
        ask("Move my theatre booking into the Spring tour trip", in: app)
        let move = app.buttons["ask-card-Move"].firstMatch
        XCTAssertTrue(move.waitForExistence(timeout: 10), "A move is offered, not made")
        capture("E move offered", app)
        move.tap()
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Moved Theatre tickets into Spring tour"))
            .firstMatch.waitForExistence(timeout: 5))
        tap(app, "ask-card-Undo")
        XCTAssertFalse(app.buttons["ask-card-Move"].exists)
        app.terminate()

        // The service down: the question says so, and a list still takes an item.
        app = launch(start: "home", ["-clearlist.uiTestAsk", "YES", "-clearlist.uiTestAskOutage", "YES"])
        ask("What should I cook with my groceries?", in: app)
        tap(app, "ask-continue")
        let option = app.buttons["ask-option-0"]
        if option.waitForExistence(timeout: 3) { option.tap() }
        tap(app, "ask-send")
        XCTAssertTrue(app.buttons["Try Again"].waitForExistence(timeout: 10), "The failure is said")
        capture("E outage", app)
        app.buttons["Done"].firstMatch.tap()
        addToGroceries("add bread to groceries", in: app) // Lists work without the service.
        tap(app, "ask-card-Undo")
    }

    // MARK: F. Abuse and privacy

    /// The part a phone can show. Not shown: a model reading the hostile text, a revoked member, retries against the limits
    /// and account deletion (server tests: `inbox-*`, `projects-links`, `ai-ledger`, `account-deletion`).
    @MainActor
    func testJourneyFAbuse() {
        let seeds = ["-clearlist.uiTestAsk", "YES", "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "unconfigured",
                     "-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestSeedBooking", "hostile",
                     "-clearlist.uiTestSeedBookingInbox", "RESET", "-clearlist.uiTestTapWindow", "0.2"]
        var app = launch(start: "home", seeds)
        ask("share my groceries", in: app)
        XCTAssertTrue(app.buttons["ask-card-Add as Item"].waitForExistence(timeout: 15), "Words alone share nothing")
        XCTAssertFalse(app.buttons["ask-send"].exists, "And nothing is sent")
        capture("F refusal", app)

        app.terminate()

        app = launch(start: "lists", seeds)
        app.listRow("Spring tour").tap()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 15))
        importBooking(app)
        let row = element(app, "booking-row-0")
        XCTAssertTrue(row.label.hasPrefix("**Ritz** _London_, "), "Shown as written, not obeyed or formatted: \(row.label)")
        XCTAssertFalse(row.label.unicodeScalars.contains { [0x200B, 0x202E, 0xE0041].contains($0.value) }, "Hidden characters are removed")
        XCTAssertFalse(row.label.contains("evil") || row.label.contains("+44"), row.label)
        capture("F hostile booking", app)
        element(app, "booking-cancel").tap()
        if app.buttons["Discard"].waitForExistence(timeout: 2) { app.buttons["Discard"].tap() }
        XCTAssertTrue(element(app, "booking-import").waitForNonExistence(timeout: 10))
        XCTAssertFalse(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Ritz")).firstMatch.exists,
                       "Nothing was added")
    }

    // MARK: Steps

    /// `start` nil leaves the person's own choice in charge.
    @MainActor
    private func launch(start: String?, _ extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.defaultListType", "grocery",
                               "-clearlist.v2.shell", "YES"] + extra
        if let start { app.launchArguments += ["-clearlist.v2.startScreen", start] }
        app.launch()
        return app
    }

    @MainActor
    private func chooseStartScreen(_ title: String, in app: XCUIApplication) {
        let settings = app.buttons.matching(NSPredicate(format: "identifier == 'home-settings' OR label == 'Settings'")).firstMatch
        XCTAssertTrue(settings.waitForExistence(timeout: 40))
        settings.tap()
        tap(app, "v2-start")
        app.buttons[title].firstMatch.tap()
        app.buttons["Done"].firstMatch.tap()
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    /// Waits for it, scrolls to it if need be, taps it.
    @MainActor
    private func tap(_ app: XCUIApplication, _ id: String, file: StaticString = #filePath, line: UInt = #line) {
        let target = element(app, id)
        if !target.waitForExistence(timeout: 10) || !target.isHittable { app.reveal(target, file: file, line: line) }
        target.tap()
    }

    @MainActor
    private func type(_ app: XCUIApplication, _ id: String, _ text: String, file: StaticString = #filePath, line: UInt = #line) {
        tap(app, id, file: file, line: line)
        app.typeText(text)
    }

    /// Home's field.
    @MainActor
    private func ask(_ text: String, in app: XCUIApplication) {
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 30))
        field.tap()
        field.typeText(text + "\n")
    }

    /// "add … to groceries" from Home, done with Undo. As designed it may ask first: which list, where the phone holds two of
    /// that name (each then says how many items it has), or "Add … to Groceries?" where Home's box is showing another list.
    @MainActor
    private func addToGroceries(_ text: String, in app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        ask(text, in: app)
        let undo = app.buttons["ask-card-Undo"]
        let which = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "ask-card-Groceries")).firstMatch
        let confirm = app.buttons["ask-card-Add"]
        let deadline = Date().addingTimeInterval(15)
        while !undo.exists, !which.exists, !confirm.exists, Date() < deadline { _ = undo.waitForExistence(timeout: 1) }
        if !undo.exists, which.exists { which.tap() } else if !undo.exists, confirm.exists { confirm.tap() }
        XCTAssertTrue(undo.waitForExistence(timeout: 15), "Done on the device, with Undo", file: file, line: line)
    }

    /// The system's event editor, when the choice made includes the calendar.
    @MainActor
    private func finishCalendar(_ app: XCUIApplication) {
        let editor = app.navigationBars["New Event"]
        guard editor.waitForExistence(timeout: 30) else { return }
        // Its button reads "Done" on iOS 27 and "Add" before that.
        let add = editor.buttons.matching(NSPredicate(format: "identifier == 'add-button' OR label == 'Add'")).firstMatch
        XCTAssertTrue(add.waitForExistence(timeout: 10), "The editor can add the event")
        add.tap()
    }

    /// A sheet's row, above or below: short held drags, down first and then back up.
    @MainActor
    private func search(_ app: XCUIApplication, _ target: XCUIElement, foot: CGFloat = 40, file: StaticString = #filePath, line: UInt = #line) {
        // Clear of both edges: a button half under the home indicator or the top bar counts as hittable, and a tap there
        // closes the sheet or lands on the bar.
        let clear = {
            target.exists && target.isHittable && target.frame.minY >= 110 && target.frame.maxY <= app.frame.maxY - foot
        }
        for turn in 0..<30 {
            if clear() { return }
            let up = target.exists ? target.frame.midY > app.frame.midY : turn < 12
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.85 : 0.6))
            from.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.6 : 0.85)),
                       withVelocity: .slow, thenHoldForDuration: 0.2)
        }
        XCTAssertTrue(clear(), "\(target) can be reached", file: file, line: line)
    }

    /// An inbox proposal saved to a list alone, through the picker.
    @MainActor
    private func save(_ action: String, to place: String, in app: XCUIApplication) {
        let change = element(app, "inbox-change-\(action)")
        search(app, change)
        change.tap()
        XCTAssertTrue(element(app, "inbox-picker-calendar").waitForExistence(timeout: 20))
        let row = element(app, "inbox-picker-place-\(place)")
        search(app, row)
        row.tap()
        let calendar = app.switches["inbox-picker-calendar"].firstMatch
        for _ in 0..<4 where !calendar.isHittable { app.swipeDown() }
        calendar.switches.firstMatch.tap()
        element(app, "inbox-picker-save").tap()
        XCTAssertTrue(element(app, "inbox-filed").waitForExistence(timeout: 30), "Where it went, with Undo")
        element(app, "inbox-filed-close").tap()
    }

    /// Trip ▸ More ▸ Import Booking…, a pasted made-up confirmation, to the review.
    @MainActor
    private func importBooking(_ app: XCUIApplication) {
        tap(app, "trip-more")
        let item = app.menuButton("trip-import-booking", title: "Import Booking…")
        XCTAssertTrue(item.waitForExistence(timeout: 5))
        item.tap()
        XCTAssertTrue(element(app, "booking-import").waitForExistence(timeout: 10))
        type(app, "booking-text", "Booking confirmation: The Zetter Townhouse, London. Check-in 15:00, reference ZT4821.")
        tap(app, "booking-read")
        XCTAssertTrue(element(app, "booking-review").waitForExistence(timeout: 15), "The review opens")
    }

    @MainActor
    private func capture(_ name: String, _ app: XCUIApplication) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }
}
