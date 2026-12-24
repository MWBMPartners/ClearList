import XCTest

/// V2's trip screens (P7-1 to P7-4) on the seeded "Spring tour": the hub, copying a finished trip and where to stay.
/// No network: the seed is local, and the place search and weather are canned.
final class TripHubUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    override func tearDownWithError() throws {
        MainActor.assumeIsolated { XCUIDevice.shared.appearance = .light }
    }

    @MainActor
    private func capture(_ name: String, _ app: XCUIApplication) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor
    private func launch(v2: Bool = true, _ extra: [String] = [], tallRow: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-clearlist.v2.shell", v2 ? "YES" : "NO", "-clearlist.v2.startScreen", "lists",
                               "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedTripHub", "YES",
                               "-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestSeedWeather", "stub",
                               "-clearlist.uiTestSeedTravel", "stub", "-ClearlistCooking", "none",
                               "-clearlist.uiTestMapStub", "YES"] + extra
        app.launch()
        if tallRow {
            // At the largest text the row is taller than the band `listRow` asks for: search and tap it. iOS 27 keeps the search
            // field out of sight at this size until Lists is pulled down, and the row is then in plain sight: tap it as it is.
            let search = app.searchFields["Search lists and items"]
            let row = app.buttons["list-Spring tour"].firstMatch
            let deadline = Date().addingTimeInterval(60)
            while !search.exists && !app.canTap(row) && Date() < deadline { RunLoop.current.run(until: Date().addingTimeInterval(0.2)) }
            if search.exists {
                search.tap()
                search.typeText("Spring tour\n")
            }
            XCTAssertTrue(row.waitForExistence(timeout: 20))
            row.tap()
        } else {
            app.listRow("Spring tour").tapToOpen()
        }
        return app
    }

    @MainActor
    private func element(_ app: XCUIApplication, _ identifier: String) -> XCUIElement {
        app.descendants(matching: .any)[identifier].firstMatch
    }

    @MainActor
    private func reveal(_ app: XCUIApplication, _ identifier: String, file: StaticString = #filePath, line: UInt = #line) -> XCUIElement {
        let found = element(app, identifier)
        app.reveal(found, file: file, line: line)
        return found
    }

    /// The page could stand still for a minute or two (iOS 26.5, 23 December 2026) while a sheet opened over it or in the
    /// middle of a scroll: the lazy stack it was laid out in never settled. Each step is timed; none may take long.
    @MainActor
    func testTheTripsPageNeverStandsStill() {
        let app = launch()
        XCTAssertTrue(element(app, "trip-hub").waitForExistence(timeout: 20))
        var slowest: (step: String, seconds: TimeInterval) = ("", 0)
        func timed(_ step: String, _ body: () -> Void) {
            let start = Date()
            body()
            let seconds = Date().timeIntervalSince(start)
            if seconds > slowest.seconds { slowest = (step, seconds) }
        }
        for _ in 0..<3 {
            timed("down") { app.swipeUp(velocity: .fast) }
            timed("up") { app.swipeDown(velocity: .fast) }
            let more = app.buttons["trip-more"].firstMatch
            XCTAssertTrue(app.waitUntilSettledInView(more), "The trip's More button is on screen")
            more.tap()
            let item = app.menuButton("trip-add-stay", title: "Add Stay…")
            XCTAssertTrue(item.waitForExistence(timeout: 5))
            timed("open Add Stay") { item.tap() }
            XCTAssertTrue(app.navigationBars["Find a Place"].waitForExistence(timeout: 10))
            // Back from the search to the sheet it is in, then the sheet itself.
            app.navigationBars["Find a Place"].buttons.firstMatch.tap()
            let cancel = app.navigationBars["Add Stay"].buttons["Cancel"].firstMatch
            XCTAssertTrue(cancel.waitForExistence(timeout: 10))
            timed("close Add Stay") { cancel.tap() }
            XCTAssertTrue(cancel.waitForNonExistence(timeout: 10))
        }
        XCTAssertLessThan(slowest.seconds, 15, "The page stood still at \"\(slowest.step)\"")
    }

    @MainActor
    func testACancelByDateIsClearedAndAddedAgainOnThePlan() {
        let app = launch()
        reveal(app, "trip-hub-booking-British Museum").tap()
        reveal(app, "plan-cancel-by-edit").tap()
        let clear = element(app, "cancel-by-clear")
        XCTAssertTrue(clear.waitForExistence(timeout: 5))
        clear.tap()
        XCTAssertTrue(element(app, "plan-cancel-by").waitForNonExistence(timeout: 5), "Cleared")
        reveal(app, "plan-cancel-by-edit").tap()
        element(app, "cancel-by-save").tap()
        XCTAssertTrue(element(app, "plan-cancel-by").waitForExistence(timeout: 5), "Set again")
        capture("Cancel-by date", app)
    }

    @MainActor
    func testHubShowsBookingsBudgetAndPackingAndComparesAConfirmation() throws {
        let app = launch()
        XCTAssertTrue(element(app, "trip-hub").waitForExistence(timeout: 20), "The hub is on the trip's overview")
        XCTAssertTrue(element(app, "trip-hub-next").exists, "A next step")
        let facts = element(app, "trip-hub-facts")
        XCTAssertTrue(facts.label.contains("2 travellers"), facts.label)
        XCTAssertTrue(facts.label.contains("Budget"), facts.label)
        capture("Trip hub", app)
        try app.performAccessibilityAudit(for: [.sufficientElementDescription, .hitRegion, .trait, .elementDetection])

        reveal(app, "trip-hub-edit-facts").tap()
        let travellers = app.textFields["trip-travellers"]
        XCTAssertTrue(travellers.waitForExistence(timeout: 5))
        travellers.tap()
        travellers.typeText(XCUIKeyboardKey.delete.rawValue + "3")
        element(app, "trip-facts-save").tapWhenStill()
        let three = expectation(for: NSPredicate(format: "label CONTAINS %@", "3 travellers"), evaluatedWith: facts)
        wait(for: [three], timeout: 5)

        let booking = reveal(app, "trip-hub-booking-British Museum")
        XCTAssertTrue(booking.label.contains("Cancel by"), booking.label)
        booking.tap()
        let compare = reveal(app, "plan-compare-booking")
        XCTAssertTrue(element(app, "plan-cancel-by").exists)
        compare.tap()
        let accept = element(app, "booking-accept-cost")
        XCTAssertTrue(accept.waitForExistence(timeout: 5), "The other cost is offered")
        let change = element(app, "booking-change-cost")
        XCTAssertTrue(change.label.contains("24.00") && change.label.contains("26.00"), change.label)
        capture("Booking changes", app)
        try app.performAccessibilityAudit(for: [.sufficientElementDescription, .hitRegion, .trait, .elementDetection])
        accept.tap()
        XCTAssertTrue(app.staticTexts["Updated"].firstMatch.waitForExistence(timeout: 5))
        element(app, "booking-done").tap()
        XCTAssertTrue(element(app, "plan-compare-booking").waitForNonExistence(timeout: 5), "Nothing left to compare")
        app.terminate()

        let packing = launch()
        XCTAssertTrue(element(packing, "trip-hub").waitForExistence(timeout: 20))
        reveal(packing, "trip-hub-add-packing").tap()
        XCTAssertTrue(element(packing, "trip-hub-packing-Packing").waitForExistence(timeout: 5), "The packing list is on the hub")
        capture("Trip hub with a packing list", packing)
    }

    @MainActor
    func testHubInEveryStyle() {
        for style in ["native", "ledger", "tint", "soft", "compact"] {
            captureHub(style, launch(["-ClearlistStyle", style]))
        }
    }

    @MainActor
    func testHubInDarkAtTheLargestTextAndRightToLeft() {
        XCUIDevice.shared.appearance = .dark
        captureHub("dark", launch())
        XCUIDevice.shared.appearance = .light
        captureHub("largest text", launch(["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"],
                                          tallRow: true))
        captureHub("right to left", launch(["-AppleTextDirection", "YES", "-NSForceRightToLeftWritingDirection", "YES"]))
    }

    /// The top of the hub, then its end; then the app is closed.
    @MainActor
    private func captureHub(_ name: String, _ app: XCUIApplication) {
        XCTAssertTrue(element(app, "trip-hub").waitForExistence(timeout: 20), name)
        capture("Trip hub, \(name)", app)
        app.swipeUp()
        app.reveal(element(app, "trip-hub-stay"))
        capture("Trip hub end, \(name)", app)
        app.terminate()
    }

    @MainActor
    func testV2OffHasNoHub() {
        let app = launch(v2: false)
        XCTAssertTrue(element(app, "trip-header").waitForExistence(timeout: 20))
        XCTAssertFalse(element(app, "trip-hub").exists)
    }

    @MainActor
    func testCopyAFinishedTrip() throws {
        let app = launch(["-clearlist.uiTestSeedTripOver", "YES"])
        XCTAssertTrue(element(app, "trip-hub").waitForExistence(timeout: 20))
        reveal(app, "trip-hub-copy").tap()
        let preview = element(app, "trip-copy-preview")
        XCTAssertTrue(preview.waitForExistence(timeout: 5))
        XCTAssertTrue(preview.label.contains("plans"), preview.label)
        capture("Copy a trip", app)
        try app.performAccessibilityAudit(for: [.sufficientElementDescription, .hitRegion, .trait, .elementDetection])
        let left = reveal(app, "trip-copy-left-out")
        XCTAssertTrue(left.label.contains("booking reference"), left.label)
        reveal(app, "trip-copy-go").tap()
        XCTAssertTrue(element(app, "trip-copy-open").waitForExistence(timeout: 10), "The copy was made")
        capture("Trip copied", app)
    }

    @MainActor
    func testChooseWhereToStay() throws {
        let app = launch()
        XCTAssertTrue(element(app, "trip-hub").waitForExistence(timeout: 20))
        reveal(app, "trip-hub-stay").tap()
        let add = element(app, "stay-add-place")
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        XCTAssertFalse(reveal(app, "stay-compare").isEnabled, "Nothing to compare without a place to stay")
        app.reveal(add, above: true)
        add.tap()
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Plaza")
        let result = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", "Plaza")).firstMatch
        XCTAssertTrue(result.waitForExistence(timeout: 5))
        result.tapWhenStill()
        XCTAssertTrue(element(app, "stay-remove-Hôtel Plaza Athénée").waitForExistence(timeout: 5))
        capture("Where to stay", app)
        try app.performAccessibilityAudit(for: [.sufficientElementDescription, .hitRegion, .trait, .elementDetection])
        let checkIn = reveal(app, "stay-checkin-Hôtel Plaza Athénée")
        checkIn.tap()
        checkIn.typeText("15:00\n")
        _ = reveal(app, "stay-map")
        capture("Where to stay map", app)
        _ = reveal(app, "stay-longest")
        capture("Where to stay getting around", app)

        reveal(app, "stay-compare").tap()
        let option = reveal(app, "stay-option-1")
        XCTAssertTrue(option.label.contains("estimated"), option.label)
        capture("Where to stay options", app)
        reveal(app, "stay-choose-1").tap()
        reveal(app, "stay-review").tap()
        let what = reveal(app, "stay-preview")
        XCTAssertTrue(what.label.contains("Check in: Hôtel Plaza Athénée"), what.label)
        XCTAssertTrue(what.label.contains("Nothing is booked"), what.label)
        capture("Where to stay preview", app)
        reveal(app, "stay-add-to-trip").tap()
        XCTAssertTrue(app.staticTexts["Added to the trip. Nothing has been booked."].waitForExistence(timeout: 5))
    }
}
