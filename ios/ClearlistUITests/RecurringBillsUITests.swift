import XCTest

/// Recurring bills (holiday plan M8 §7, §9.7; TB1 IOS-T01), without a server: `-ClearlistGallery receiptsplit` makes "Split
/// shop", a shared list the device's user (Alex, an editor) can bill on with Sam and Jo, with the shared bills seeded in
/// memory. Signed out, nothing is sent and no bill is made from the template: the template lives as this phone's own
/// change, and the screen shows it from there.
final class RecurringBillsUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // MARK: Tests

    /// Bills ▸ More ▸ Recurring Bills: a monthly £900.00 rent is listed with its next date; edited to £950.50 and paused it
    /// reads Paused; resumed it has a next date again; deleted, the screen is empty.
    @MainActor
    func testRecurringBillCreatePauseResumeDelete() {
        let app = launch()
        openRecurringBills(in: app)
        XCTAssertTrue(element(app, "recurring-empty").waitForExistence(timeout: 10), "No recurring bills yet")

        // New: Rent, £900.00, monthly from today, split between You, Sam and Jo, You paid.
        element(app, "recurring-add").tap()
        XCTAssertTrue(app.navigationBars["New Recurring Bill"].waitForExistence(timeout: 10))
        let amount = app.textFields["recurring-amount"]
        XCTAssertTrue(amount.waitForExistence(timeout: 5))
        amount.tap()
        amount.typeText("900.00")
        let name = app.textFields["recurring-name"]
        name.tap()
        name.typeText("Rent\n")
        _ = waitUntil { !app.keyboards.firstMatch.exists }   // Return usually closes it; `reveal` scrolls clear if not
        // This seed's account (Alex) is listed beside You, who is the same person (signed out, the editor can't tell):
        // one of them only, or the template would name the account twice.
        setSwitch("recurring-person-Alex", on: false, in: app)
        capture("New recurring bill", app: app)
        save(in: app)
        let row = element(app, "recurring-row-Rent")
        XCTAssertTrue(row.waitForExistence(timeout: 10), "The template is listed")
        XCTAssertTrue(row.label.hasPrefix("Rent, £900.00 · Monthly · Next "), row.label)
        XCTAssertFalse(element(app, "recurring-empty").exists)
        capture("Recurring bills", app: app)

        // Edit: £950.50 (the amount first, while it's at the top of the sheet), then paused.
        row.tap()
        XCTAssertTrue(app.navigationBars["Edit Recurring Bill"].waitForExistence(timeout: 10))
        let edited = app.textFields["recurring-amount"]
        XCTAssertTrue(edited.waitForExistence(timeout: 5) && app.waitUntilSettledInView(edited), "The editor has settled")
        XCTAssertEqual(edited.value as? String, "900.00", "The amount the template has")
        edited.clearAndType("950.50")
        setSwitch("recurring-paused", on: true, in: app)
        save(in: app)
        XCTAssertTrue(waitUntil { row.label == "Rent, £950.50 · Monthly · Paused" }, row.label)

        // Resume: a next date again.
        row.tap()
        XCTAssertTrue(app.navigationBars["Edit Recurring Bill"].waitForExistence(timeout: 10))
        setSwitch("recurring-paused", on: false, in: app)
        save(in: app)
        XCTAssertTrue(waitUntil { row.label.hasPrefix("Rent, £950.50 · Monthly · Next ") }, row.label)

        // Delete: gone, and the screen is empty again.
        row.tap()
        XCTAssertTrue(app.navigationBars["Edit Recurring Bill"].waitForExistence(timeout: 10))
        let delete = element(app, "recurring-delete")
        reveal(delete, in: app)
        delete.tap()
        let confirm = app.alerts["Delete This Recurring Bill?"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        XCTAssertTrue(confirm.staticTexts["Bills it already added stay."].exists)
        confirm.buttons["Delete"].tap()
        XCTAssertTrue(element(app, "recurring-empty").waitForExistence(timeout: 10), "Deleted, none is left")
        XCTAssertFalse(row.exists)
    }

    // MARK: Helpers

    @MainActor
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-clearlist.uiTestTapWindow", "0.2", "-ClearlistGallery", "receiptsplit", "-ClearlistStyle", "native"]
        app.launch()
        return app
    }

    /// The seed opens a receipt's review over Lists: Cancel it, open Split shop, add an expense so the list has a bill (the
    /// Bills entry shows once there's one), then Bills ▸ More ▸ Recurring Bills.
    @MainActor
    private func openRecurringBills(in app: XCUIApplication) {
        let review = app.navigationBars["Review Receipt"]
        XCTAssertTrue(review.waitForExistence(timeout: 30), "The seed's review opens")
        app.barButton("Cancel", in: review).tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !review.exists }, "Cancel closes the review")

        let list = app.buttons["list-Split shop"].firstMatch
        XCTAssertTrue(list.waitForExistence(timeout: 10))
        for _ in 0..<6 where !list.isHittable { app.swipeUp() }
        list.tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 10), "Split shop opens")

        app.buttons["More options"].firstMatch.tap()
        let add = element(app, "list-add-expense")
        scrollMenu(to: add, in: app)
        add.tap()
        let what = app.textFields["expense-name"]
        XCTAssertTrue(what.waitForExistence(timeout: 10))
        what.tap()
        what.typeText("Supper")
        let money = app.textFields["expense-amount"]
        money.tap()
        money.typeText("9.00")
        let saveExpense = element(app, "expense-save")
        XCTAssertTrue(waitUntil { saveExpense.isEnabled })
        saveExpense.tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !what.exists }, "The expense sheet closes")

        app.buttons["More options"].firstMatch.tap()
        let bills = element(app, "list-bills")
        scrollMenu(to: bills, in: app)
        XCTAssertEqual(bills.label, "Bills (1)")
        bills.tap()
        let more = element(app, "bills-more")
        XCTAssertTrue(more.waitForExistence(timeout: 10))
        more.tap()
        let recurring = element(app, "bills-recurring")
        XCTAssertTrue(recurring.waitForExistence(timeout: 5), "A shared list offers Recurring Bills")
        recurring.tap()
        XCTAssertTrue(app.navigationBars["Recurring Bills"].waitForExistence(timeout: 10))
    }

    /// Save in the editor's bar (above the keyboard), then back on the list.
    @MainActor
    private func save(in app: XCUIApplication) {
        let save = element(app, "recurring-save")
        XCTAssertTrue(waitUntil { save.isEnabled }, "Save is on once the template is complete")
        save.tap()
        XCTAssertTrue(app.navigationBars["Recurring Bills"].waitForExistence(timeout: 10), "Saved, the editor closes")
        XCTAssertTrue(waitUntil { !app.navigationBars["New Recurring Bill"].exists && !app.navigationBars["Edit Recurring Bill"].exists })
    }

    /// Flips the toggle `id` to `on` with its switch, scrolled clear of the keyboard first.
    @MainActor
    private func setSwitch(_ id: String, on: Bool, in app: XCUIApplication) {
        let toggle = app.switches[id]
        reveal(toggle, in: app)
        let want = on ? "1" : "0"
        if toggle.value as? String != want { toggle.switches.firstMatch.tap() }
        XCTAssertTrue(waitUntil { toggle.value as? String == want }, "\(id) is \(want)")
    }

    /// Scrolls the form with held drags (`XCUIApplication.reveal`: a swipe from the middle of the closed Duo lands on the
    /// keys, and its fling overshoots a short screen) until `target` is on screen and above any keyboard: XCTest calls an
    /// element under the keyboard hittable.
    @MainActor
    private func reveal(_ target: XCUIElement, in app: XCUIApplication) {
        app.reveal(target)
        XCTAssertTrue(isClear(target, in: app), "\(target) is on screen and above the keyboard")
    }

    @MainActor
    private func isClear(_ target: XCUIElement, in app: XCUIApplication) -> Bool {
        guard target.exists, target.isHittable else { return false }
        let keyboard = app.keyboards.firstMatch
        return !keyboard.exists || target.frame.maxY <= keyboard.frame.minY
    }

    /// The More menu builds its items as they come near; drags a short way inside it until `target` has settled in view.
    @MainActor
    private func scrollMenu(to target: XCUIElement, in app: XCUIApplication) {
        XCTAssertTrue(app.buttons["Sort By"].firstMatch.waitForExistence(timeout: 10), "The More menu opens")
        for _ in 0..<24 {
            if target.waitForExistence(timeout: 1), app.isSettledInView(target) { break }
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.50))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.34))
            from.press(forDuration: 0.01, thenDragTo: to, withVelocity: .default, thenHoldForDuration: 0.3)
        }
        XCTAssertTrue(target.exists, "\(target) is in the menu")
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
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

private extension XCUIElement {
    /// Replaces the field's text.
    func clearAndType(_ text: String) {
        // The cursor goes where the field was tapped: put it at the end first.
        coordinate(withNormalizedOffset: CGVector(dx: 0.98, dy: 0.5)).tap()
        if let current = value as? String, !current.isEmpty {
            typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: current.count))
        }
        typeText(text)
    }
}
