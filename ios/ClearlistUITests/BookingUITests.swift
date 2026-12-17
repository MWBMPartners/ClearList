import XCTest

/// Import bookings with AI (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §6.2) on the seeded
/// "Spring tour" (`-clearlist.uiTestSeedTrip YES`). The reply is canned (`-clearlist.uiTestSeedBooking <fixture>`,
/// `UtilitiesBookingUITestSeed.swift`), so no test reaches parse-receipt, Anthropic or any server. The "spring-tour"
/// fixture is a hotel stay in London (check-in and check-out), a dinner in London and an event in Paris.
final class BookingUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    private static let pastedText = "Booking confirmation: The Zetter Townhouse, London. Check-in 15:00, check-out 11:00, reference ZT4821."

    // MARK: Tests

    /// Trip ▸ More ▸ Import Booking…: paste, Read, the review shows four rows with their targets; one is left out and Add
    /// puts the other three in the stops the review named.
    @MainActor
    func testImportPastedBookingAddsReviewedPlans() {
        let app = launch(fixture: "spring-tour")
        openImport(in: app)
        read(Self.pastedText, in: app)

        XCTAssertTrue(element(app, "booking-note").exists)
        XCTAssertTrue(element(app, "booking-review").exists)
        let labels = (0..<4).map { element(app, "booking-row-\($0)").label }
        XCTAssertTrue(labels[0].hasPrefix("Check in: The Zetter Townhouse, ") && labels[0].hasSuffix("goes to London · Day 1"), labels[0])
        XCTAssertTrue(labels[1].hasPrefix("Dinner at Brat, ") && labels[1].hasSuffix("goes to London · Day 2"), labels[1])
        XCTAssertTrue(labels[2].hasPrefix("Check out: The Zetter Townhouse, ") && labels[2].hasSuffix("goes to London · Day 3"), labels[2])
        XCTAssertTrue(labels[3].hasPrefix("Louvre Museum, ") && labels[3].hasSuffix("goes to Paris · Day 4"), labels[3])
        XCTAssertEqual(element(app, "booking-add").label, "Add 4 Plans")
        capture("Review Booking", app: app)

        element(app, "booking-row-toggle-1").tap()
        XCTAssertTrue(waitUntil { self.element(app, "booking-add").label == "Add 3 Plans" }, element(app, "booking-add").label)
        XCTAssertEqual(element(app, "booking-row-1").value as? String, "not included")

        element(app, "booking-add").tap()
        XCTAssertTrue(element(app, "booking-added").waitForExistence(timeout: 10))
        XCTAssertEqual(element(app, "booking-added").label, "Added 3 plans to Spring tour")
        XCTAssertFalse(element(app, "booking-import").exists, "Add closes the sheet")

        open(stop: "London", in: app)
        app.showStopAll()
        XCTAssertTrue(plan("15:00, Check in: The Zetter Townhouse", in: app).waitForExistence(timeout: 10), "Check-in is on day 1")
        XCTAssertTrue(plan("11:00, Check out: The Zetter Townhouse", in: app).exists, "Check-out is on day 3")
        XCTAssertFalse(plan("20:00, Dinner at Brat", in: app).exists, "The row left out was not added")
        capture("London after the import", app: app)
    }

    /// Add is guarded: a double tap writes the import once, never twice.
    @MainActor
    func testDoubleTappingAddImportsOnce() {
        let app = launch(fixture: "spring-tour")
        openImport(in: app)
        read(Self.pastedText, in: app)
        app.buttons["booking-add"].doubleTap()
        XCTAssertTrue(element(app, "booking-added").waitForExistence(timeout: 10))
        XCTAssertEqual(element(app, "booking-added").label, "Added 4 plans to Spring tour")
        open(stop: "London", in: app)
        app.showStopAll()
        XCTAssertTrue(plan("15:00, Check in: The Zetter Townhouse", in: app).waitForExistence(timeout: 10))
        let checkIns = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "plan-", "15:00, Check in: The Zetter Townhouse"))
        XCTAssertEqual(checkIns.count, 1, "One check-in, not two: \(checkIns.allElementsBoundByIndex.map { $0.identifier + "|" + $0.label })")
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@", "plan-", "Dinner at Brat")).count, 1, "One dinner, not two")
    }

    /// Reading the same email again flags every row "Already in the trip" and starts them excluded, so Add is off.
    @MainActor
    func testDuplicateRowsStartExcluded() {
        let app = launch(fixture: "spring-tour")
        openImport(in: app)
        read(Self.pastedText, in: app)
        element(app, "booking-add").tap()
        XCTAssertTrue(element(app, "booking-added").waitForExistence(timeout: 10))

        openImport(in: app)
        read(Self.pastedText, in: app)
        for index in 0..<4 {
            XCTAssertTrue(element(app, "booking-duplicate-\(index)").exists, "Row \(index) is already in the trip")
            XCTAssertEqual(element(app, "booking-row-\(index)").value as? String, "not included")
        }
        app.reveal(element(app, "booking-add"))
        XCTAssertEqual(element(app, "booking-add").label, "Add Plans")
        XCTAssertFalse(app.buttons["booking-add"].isEnabled, "Nothing to add")
        capture("Review Booking, duplicates", app: app)
    }

    /// A reply the server refused (and gave the scan back for) shows its words in the error alert; nothing is reviewed.
    @MainActor
    func testAFailedReplyShowsTheServersWordsAndTheRefund() {
        let app = launch(fixture: "failed")
        openImport(in: app)
        type(Self.pastedText, in: app)
        scrollTo("booking-read", in: app)
        element(app, "booking-read").tap()
        let alert = app.alerts["Couldn't Read the Booking"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        XCTAssertTrue(alert.staticTexts["Couldn't read this booking.\n\nThis didn't use one of your free AI scans."].exists
                      || alert.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Couldn't read this booking.")).firstMatch.exists)
        XCTAssertTrue(alert.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "This didn't use one of your free AI scans.")).firstMatch.exists)
        alert.buttons["OK"].tap()
        XCTAssertFalse(element(app, "booking-review").exists)
        XCTAssertTrue(element(app, "booking-read").isEnabled, "Back to the source, kept")
        XCTAssertEqual((element(app, "booking-text").value as? String)?.hasPrefix("Booking confirmation"), true, "The text is kept")
    }

    /// A reply with nothing in it says so, and doesn't claim the scan came back.
    @MainActor
    func testAnEmptyReplyIsAnError() {
        let app = launch(fixture: "empty")
        openImport(in: app)
        type(Self.pastedText, in: app)
        scrollTo("booking-read", in: app)
        element(app, "booking-read").tap()
        let alert = app.alerts["Couldn't Read the Booking"]
        XCTAssertTrue(alert.waitForExistence(timeout: 10))
        XCTAssertTrue(alert.staticTexts["Couldn't find a booking in this."].exists, alert.debugDescription)
        XCTAssertFalse(alert.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "free AI scans")).firstMatch.exists)
        alert.buttons["OK"].tap()
        XCTAssertFalse(element(app, "booking-review").exists)
    }

    /// Words from the booking are plain text: markdown stays as typed, hidden characters are gone, and a link or phone
    /// number never reaches the review.
    @MainActor
    func testHostileWordsAreShownAsPlainText() {
        let app = launch(fixture: "hostile")
        openImport(in: app)
        read(Self.pastedText, in: app)
        let row = element(app, "booking-row-0")
        XCTAssertTrue(row.label.hasPrefix("**Ritz** _London_, "), row.label)
        XCTAssertFalse(row.label.unicodeScalars.contains { [0x200B, 0x202E, 0xE0041].contains($0.value) }, "Hidden characters are removed")
        XCTAssertFalse(row.label.contains("evil") || row.label.contains("+44"), row.label)
        capture("Review Booking, hostile words", app: app)
    }

    /// The share extension's hand-off: a booking queued in the app group opens the import sheet with its text, goes to the
    /// trip whose days hold its dates, and is acknowledged by Add, so the next launch doesn't show it again.
    @MainActor
    func testASharedBookingOpensForReviewAndIsAcknowledgedByAdd() {
        var app = launch(fixture: "spring-tour", inbox: "YES")
        XCTAssertTrue(element(app, "booking-import").waitForExistence(timeout: 20), "The queued booking opens the import sheet")
        XCTAssertEqual((element(app, "booking-text").value as? String)?.hasPrefix("Booking confirmation"), true)

        // Read sits below the fold of a short screen (the closed Duo), where a lazy form hasn't built it yet.
        scrollTo("booking-read", in: app)
        element(app, "booking-read").tap()
        XCTAssertTrue(element(app, "booking-review").waitForExistence(timeout: 15))
        XCTAssertTrue(element(app, "booking-target").exists, "A shared booking asks which trip")
        let target = element(app, "booking-target")
        XCTAssertTrue("\(target.label) \(target.value as? String ?? "")".contains("Spring tour")
                      || app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Spring tour")).count > 0,
                      "The default trip is Spring tour: \(target.debugDescription)")
        app.reveal(element(app, "booking-add"))
        element(app, "booking-add").tap()
        XCTAssertTrue(element(app, "booking-added").waitForExistence(timeout: 10))
        XCTAssertEqual(element(app, "booking-added").label, "Added 4 plans to Spring tour")

        app.terminate()
        app = launch(fixture: "spring-tour", inbox: nil)
        XCTAssertTrue(app.buttons["list-Spring tour"].waitForExistence(timeout: 15))
        XCTAssertFalse(element(app, "booking-import").waitForExistence(timeout: 3), "An added booking is not offered again")
    }

    /// Keep for Later leaves the shared booking queued: it comes back on the next launch.
    @MainActor
    func testKeepForLaterBringsTheSharedBookingBack() {
        var app = launch(fixture: "spring-tour", inbox: "YES")
        XCTAssertTrue(element(app, "booking-import").waitForExistence(timeout: 20))
        element(app, "booking-cancel").tap()
        XCTAssertTrue(app.buttons["Keep for Later"].waitForExistence(timeout: 5))
        app.buttons["Keep for Later"].tap()
        XCTAssertTrue(waitUntil { !self.element(app, "booking-import").exists })

        app.terminate()
        app = launch(fixture: "spring-tour", inbox: nil)
        XCTAssertTrue(element(app, "booking-import").waitForExistence(timeout: 20), "A booking kept for later is offered again")

        // Discard removes it for good.
        element(app, "booking-cancel").tap()
        XCTAssertTrue(app.buttons["Discard"].waitForExistence(timeout: 5))
        app.buttons["Discard"].tap()
        app.terminate()
        app = launch(fixture: "spring-tour", inbox: nil)
        XCTAssertTrue(app.buttons["list-Spring tour"].waitForExistence(timeout: 15))
        XCTAssertFalse(element(app, "booking-import").waitForExistence(timeout: 3), "A discarded booking is gone")
    }

    @MainActor
    func testReviewAtLargestTextSize() {
        let app = launch(fixture: "spring-tour", extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        openImport(in: app)
        read(Self.pastedText, in: app)
        XCTAssertTrue(element(app, "booking-row-0").exists)
        XCTAssertTrue(element(app, "booking-add").isHittable, "Add stays reachable")
        XCTAssertTrue(element(app, "booking-row-0").label.contains("Check in: The Zetter Townhouse"))
        capture("Review Booking, largest text", app: app)
    }

    @MainActor
    func testReviewRightToLeft() {
        let app = launch(fixture: "spring-tour", extra: ["-AppleLanguages", "(ar)", "-AppleLocale", "ar_SA"])
        openImport(in: app)
        read(Self.pastedText, in: app)
        XCTAssertTrue(element(app, "booking-row-0").exists)
        app.reveal(element(app, "booking-add"))
        XCTAssertTrue(element(app, "booking-add").exists)
        capture("Review Booking, right to left", app: app)
    }

    // MARK: Helpers

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    private func plan(_ prefix: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", prefix)).firstMatch
    }

    @MainActor
    private func launch(fixture: String, inbox: String? = "RESET", extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        var arguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                         "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "unconfigured",
                         "-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestSeedBooking", fixture]
        // YES queues a shared booking; RESET empties the queue (it outlives a test); nil leaves it as it is.
        if let inbox { arguments += ["-clearlist.uiTestSeedBookingInbox", inbox] }
        app.launchArguments = arguments + extra
        app.launch()
        return app
    }

    /// Opens the seeded trip and its More ▸ Import Booking…
    @MainActor
    private func openImport(in app: XCUIApplication) {
        if !element(app, "trip-overview").exists {
            let row = app.buttons["list-Spring tour"]
            XCTAssertTrue(row.waitForExistence(timeout: 45), "The seeded trip is listed")
            app.revealOnLists(row)
            row.tap()
            XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        }
        element(app, "trip-more").tap()
        // A menu item inside a Section can lose its identifier when the menu is a popover (the wide Duo), so it is found by title too.
        let item = app.descendants(matching: .any).matching(NSPredicate(
            format: "identifier == 'trip-import-booking' OR (elementType == %d AND label == 'Import Booking…')",
            XCUIElement.ElementType.button.rawValue)).firstMatch
        XCTAssertTrue(item.waitForExistence(timeout: 5), "The More menu offers Import Booking")
        item.tap()
        // A popover menu on the narrow Duo can swallow the first tap while it settles, and stays open: tap its row once more.
        let sheet = element(app, "booking-import")
        if !sheet.waitForExistence(timeout: 4), item.exists { item.tap() }
        XCTAssertTrue(sheet.waitForExistence(timeout: 10), "The import sheet opens")
    }

    @MainActor
    private func type(_ text: String, in app: XCUIApplication) {
        let field = element(app, "booking-text")
        // At the largest text size the field starts below the fold of a short screen, where a lazy form hasn't built it.
        app.reveal(field)
        field.tap()
        field.typeText(text)
    }

    /// Types the text, taps Read and waits for the review.
    @MainActor
    private func read(_ text: String, in app: XCUIApplication) {
        type(text, in: app)
        scrollTo("booking-read", in: app)
        XCTAssertTrue(waitUntil { self.element(app, "booking-read").isEnabled }, "Read is on once there is enough text")
        element(app, "booking-read").tap()
        XCTAssertTrue(element(app, "booking-review").waitForExistence(timeout: 15), "The review opens")
        XCTAssertTrue(element(app, "booking-row-0").waitForExistence(timeout: 5))
    }

    /// Scrolls the form until the element is on screen and clear of the keyboard (at the largest text size Read is
    /// below the fold). The drags are held ones that start above the keyboard (see `XCUIApplication.reveal`: a swipe from the
    /// middle of the closed Duo lands on the keys); and XCUITest calls an element under the keyboard hittable, so a tap
    /// there lands on a key (the gate of 15 November failed that way).
    @MainActor
    private func scrollTo(_ id: String, in app: XCUIApplication) {
        app.reveal(element(app, id))
        XCTAssertTrue(isClear(element(app, id), in: app), "\(id) is on screen and above the keyboard")
    }

    /// Hittable, and not under the keyboard when one is up.
    @MainActor
    private func isClear(_ target: XCUIElement, in app: XCUIApplication) -> Bool {
        guard target.isHittable else { return false }
        let keyboard = app.keyboards.firstMatch
        return !keyboard.exists || target.frame.maxY <= keyboard.frame.minY
    }

    @MainActor
    private func open(stop name: String, in app: XCUIApplication) {
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", name)).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 10), "\(name) has a card")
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
