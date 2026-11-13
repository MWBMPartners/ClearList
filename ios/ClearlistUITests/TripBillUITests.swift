import XCTest

/// Bills on trips and stops (the trips × bills seams review, S1), signed out, so every bill is personal and nothing
/// reaches a server: a bill typed in (Enter Bill Manually) from a stop's More menu shows under the stop and under the
/// trip, and a list's bill is still there once the list is made a trip. Each test uses its own names, because the
/// app's store outlives a test.
final class TripBillUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // MARK: Tests

    /// New List ▸ Trip, Add Stop, then the stop's More ▸ Scan Bill ▸ Enter Bill Manually: the stop's Bills (1) lists it,
    /// and so does the trip's, under the stop's name.
    @MainActor
    func testABillAddedOnAStopShowsUnderTheTrip() {
        let app = launch()
        let place = unique("Trattoria")
        let stop = unique("Rome")
        let trip = unique("UI Trip")
        createTrip(trip, in: app)
        element(app, "trip-add-stop").tap()
        let name = app.textFields["stop-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText(stop)
        app.buttons["stop-save"].tap()
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", stop)).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 10), "The stop appears on the trip's timeline")

        // The trip's own menu: Scan Bill, and no Bills entry while the trip has none.
        openMore(in: app)
        XCTAssertTrue(element(app, "list-scan-bill").waitForExistence(timeout: 5), "A personal trip can start a bill")
        XCTAssertFalse(element(app, "list-bills").exists, "No Bills entry while the trip has none")
        capture("Trip menu, no bills yet", app: app)
        dismissMenu(in: app)

        // The stop's menu scans onto the stop.
        card.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10))
        openMore(in: app)
        let scan = element(app, "list-scan-bill")
        XCTAssertTrue(scan.waitForExistence(timeout: 5), "A stop's menu offers Scan Bill")
        capture("Stop menu, Scan Bill", app: app)
        scan.tap()
        let manual = element(app, "scanner-bill-manual")
        XCTAssertTrue(manual.waitForExistence(timeout: 10))
        XCTAssertTrue(app.navigationBars["Scan Bill"].exists)
        manual.tap()
        fillBill(place, lines: [("Suppli", 2, "9.00")], in: app)
        save(in: app)
        XCTAssertTrue(element(app, "bill-line-Suppli").waitForExistence(timeout: 10), "The claim screen opens on the saved bill")
        element(app, "bill-done").tap()

        // The stop's Bills (1).
        openMore(in: app)
        let stopBills = element(app, "list-bills")
        XCTAssertTrue(stopBills.waitForExistence(timeout: 5))
        XCTAssertEqual(stopBills.label, "Bills (1)")
        capture("Stop menu, Bills (1)", app: app)
        stopBills.tap()
        XCTAssertTrue(app.navigationBars["Bills"].waitForExistence(timeout: 5))
        XCTAssertTrue(element(app, "bill-row-\(place)").waitForExistence(timeout: 5))
        element(app, "bills-done").tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 5))

        // On the trip (opened afresh from Lists: Back from a stop closes the trip, an M5 navigation bug reported
        // separately), its Bills (1) lists the stop's bill under the stop's name.
        app.terminate()
        app.launch()
        let row0 = app.buttons["list-\(trip)"]
        XCTAssertTrue(row0.waitForExistence(timeout: 15), "The trip is on Lists")
        row0.tap()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        openMore(in: app)
        let tripBills = element(app, "list-bills")
        XCTAssertTrue(tripBills.waitForExistence(timeout: 5), "The trip's menu lists its stops' bills")
        XCTAssertEqual(tripBills.label, "Bills (1)")
        capture("Trip menu, Bills (1)", app: app)
        tripBills.tap()
        XCTAssertTrue(app.navigationBars["Bills"].waitForExistence(timeout: 5))
        let row = element(app, "bill-row-\(place)")
        XCTAssertTrue(row.waitForExistence(timeout: 5), "The trip's bills include the stop's")
        XCTAssertTrue(app.staticTexts[stop].exists, "Under the stop's name")
        capture("Trip bills, by stop", app: app)
        row.tap()
        XCTAssertTrue(element(app, "bill-line-Suppli").waitForExistence(timeout: 5), "A row opens the bill")
    }

    /// A list with a bill, made a trip: the trip's More menu still has Bills (1), which lists the bill.
    @MainActor
    func testMakeThisATripKeepsTheListsBill() {
        let app = launch()
        let place = unique("Dishoom")
        createList(unique("UI Dinner"), in: app)
        app.buttons["More options"].firstMatch.tap()
        let scan = element(app, "list-scan-bill")
        XCTAssertTrue(scan.waitForExistence(timeout: 5))
        scan.tap()
        let manual = element(app, "scanner-bill-manual")
        XCTAssertTrue(manual.waitForExistence(timeout: 10))
        manual.tap()
        fillBill(place, lines: [("Dal", 1, "8.95")], in: app)
        save(in: app)
        XCTAssertTrue(element(app, "bill-line-Dal").waitForExistence(timeout: 10))
        element(app, "bill-done").tap()

        app.buttons["More options"].firstMatch.tap()
        let make = app.buttons["list-make-trip"]
        XCTAssertTrue(make.waitForExistence(timeout: 5))
        make.tap()
        XCTAssertTrue(element(app, "trip-empty").waitForExistence(timeout: 10), "It opens as a trip")

        openMore(in: app)
        let bills = element(app, "list-bills")
        XCTAssertTrue(bills.waitForExistence(timeout: 5), "Making it a trip doesn't hide its bill")
        XCTAssertEqual(bills.label, "Bills (1)")
        capture("Made a trip, Bills (1)", app: app)
        bills.tap()
        XCTAssertTrue(element(app, "bill-row-\(place)").waitForExistence(timeout: 5))
        capture("Made a trip, its bills", app: app)
    }

    // MARK: Helpers

    private func unique(_ word: String) -> String { "\(word) \(UUID().uuidString.prefix(4))" }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    @MainActor
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2"]
        app.launch()
        return app
    }

    @MainActor
    private func openMore(in app: XCUIApplication) {
        let more = app.buttons["trip-more"].firstMatch
        XCTAssertTrue(more.waitForExistence(timeout: 10))
        more.tap()
    }

    /// Closes an open menu without choosing anything: a tap on the empty canvas below it (the menu hangs from the
    /// top trailing corner, so a tap near the top lands on the menu).
    @MainActor
    private func dismissMenu(in app: XCUIApplication) {
        app.coordinate(withNormalizedOffset: CGVector(dx: 0.15, dy: 0.75)).tap()
        XCTAssertTrue(app.otherElements["PopoverDismissRegion"].waitForNonExistence(timeout: 5), "The menu closed")
        XCTAssertTrue(element(app, "list-scan-bill").waitForNonExistence(timeout: 5))
    }

    /// New List ▸ Trip.
    @MainActor
    private func createTrip(_ name: String, in app: XCUIApplication) {
        let newList = app.buttons["new-list"].firstMatch
        XCTAssertTrue(newList.waitForExistence(timeout: 10))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        let kind = app.buttons["kind-trip"]
        // The kinds sit in a lazy horizontal strip inside the sheet's scroll view (TripUITests): swipe the shortest.
        let strips = app.scrollViews.containing(.button, identifier: "kind-todo").allElementsBoundByIndex
        let picker = strips.min { $0.frame.height < $1.frame.height } ?? app.scrollViews.firstMatch
        for _ in 0..<12 where !(kind.exists && kind.isHittable) { picker.swipeLeft(velocity: .slow) }
        XCTAssertTrue(kind.waitForExistence(timeout: 5))
        kind.tap()
        field.tap()
        field.typeText(name)
        app.buttons["create-list"].tap()
        XCTAssertTrue(element(app, "trip-empty").waitForExistence(timeout: 10), "The new trip opens")
    }

    @MainActor
    private func createList(_ name: String, in app: XCUIApplication) {
        let newList = app.buttons["new-list"].firstMatch
        XCTAssertTrue(newList.waitForExistence(timeout: 10))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        app.buttons["create-list"].tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5), "Creating \(name) opens it")
    }

    /// The editor, filled in: the restaurant and the lines (name, quantity, price).
    @MainActor
    private func fillBill(_ place: String, lines: [(String, Int, String)], in app: XCUIApplication) {
        let merchant = app.textFields["bill-merchant"]
        XCTAssertTrue(merchant.waitForExistence(timeout: 10), "The editor opens")
        merchant.tap()
        merchant.typeText(place)
        for (index, entry) in lines.enumerated() {
            let add = element(app, "bill-add-line")
            reveal(add, in: app)
            add.tap()
            let name = app.textFields["bill-line-name-\(index)"]
            reveal(name, in: app)
            name.tap()
            name.typeText(entry.0)
            if entry.1 > 1 {
                let quantity = app.textFields["bill-line-quantity-\(index)"]
                reveal(quantity, in: app)
                quantity.doubleTap()
                quantity.typeText(String(entry.1))
            }
            let price = app.textFields["bill-line-total-\(index)"]
            reveal(price, in: app)
            price.tap()
            price.typeText(entry.2)
        }
    }

    @MainActor
    private func save(in app: XCUIApplication) {
        let save = element(app, "bill-save")
        XCTAssertTrue(save.waitForExistence(timeout: 5))
        XCTAssertTrue(waitUntil { save.isEnabled }, "Save Bill is on once there is a line")
        save.tap()
    }

    /// Scrolls the screen up until `target` is on it (a lazily built row isn't there until it is near).
    @MainActor
    private func reveal(_ target: XCUIElement, in app: XCUIApplication) {
        let height = app.windows.firstMatch.frame.height
        for attempt in 0..<16 {
            if target.exists, target.isHittable {
                if target.frame.midY < 170 { app.swipeDown() } else if target.frame.midY > height * 0.8 { app.swipeUp() } else { return }
            } else if attempt < 8 {
                app.swipeUp()
            } else {
                app.swipeDown()
            }
        }
        XCTAssertTrue(target.exists, "\(target) can be reached")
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
