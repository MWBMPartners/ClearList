import XCTest

/// Balances, Settle Up and Add Expense (holiday plan M8, docs/plans/designs/M8-balances.md §11.2), signed out: a
/// personal list never waits for anyone, so a payment counts at once. The two-sided flow (Waiting to Be Confirmed,
/// the recipient's prompt) needs two accounts and is covered by the unit tests. Each test uses its own list name,
/// because the app's store outlives a test.
final class BalancesUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // MARK: Tests

    /// New list ▸ More ▸ Add Expense: "Taxi" £30.00 with Sam and Alex; Balances says Sam owes you £10.00; Settle Up
    /// records it and the row becomes a payment.
    @MainActor
    func testQuickExpenseShowsWhoOwesWhomAndSettles() {
        let app = launch()
        addTaxi(in: app)
        openBalances(in: app)
        let summary = element(app, "balances-summary")
        XCTAssertTrue(summary.waitForExistence(timeout: 10))
        XCTAssertTrue(summary.label.contains("You're owed £20.00"), summary.label)
        let transfer = element(app, "balances-transfer-Sam-You-GBP")
        XCTAssertTrue(transfer.exists)
        XCTAssertEqual(transfer.label, "Sam owes you £10.00")
        XCTAssertTrue(element(app, "balances-compliance").exists)
        capture("Balances", app: app)

        element(app, "balances-settle-Sam-You-GBP").tap()
        let mark = element(app, "settle-mark-paid")
        XCTAssertTrue(mark.waitForExistence(timeout: 5))
        XCTAssertEqual(mark.label, "Mark as Paid", "Receiving money counts at once")
        XCTAssertTrue(element(app, "settle-title").label.contains("Sam owes you"), element(app, "settle-title").label)
        capture("Settle Up", app: app)
        mark.tap()

        XCTAssertTrue(waitUntil { !self.element(app, "balances-transfer-Sam-You-GBP").exists }, "Sam's row is gone")
        let payment = element(app, "balances-payment-0")
        XCTAssertTrue(payment.waitForExistence(timeout: 5))
        XCTAssertTrue(payment.label.hasPrefix("Sam paid you £10.00"), payment.label)
        XCTAssertTrue(element(app, "balances-transfer-Alex-You-GBP").exists, "Alex still owes")
        XCTAssertFalse(element(app, "balances-pending").exists, "Nothing waits on a personal list")
    }

    /// A smaller payment leaves the rest owed.
    @MainActor
    func testAPartPaymentLeavesTheRestOwed() {
        let app = launch()
        addTaxi(in: app)
        openBalances(in: app)
        element(app, "balances-settle-Sam-You-GBP").tap()
        let amount = app.textFields["settle-amount"]
        XCTAssertTrue(amount.waitForExistence(timeout: 5))
        amount.clearAndType("4.00")
        element(app, "settle-mark-paid").tap()
        let transfer = element(app, "balances-transfer-Sam-You-GBP")
        XCTAssertTrue(transfer.waitForExistence(timeout: 5))
        XCTAssertTrue(waitUntil { transfer.label == "Sam owes you £6.00" }, transfer.label)
        XCTAssertTrue(element(app, "balances-payment-0").label.hasPrefix("Sam paid you £4.00"))
    }

    /// An amount above what's owed is refused in words and Mark as Paid stays off.
    @MainActor
    func testAnAmountAboveWhatIsOwedIsRefused() {
        let app = launch()
        addTaxi(in: app)
        openBalances(in: app)
        element(app, "balances-settle-Sam-You-GBP").tap()
        let amount = app.textFields["settle-amount"]
        XCTAssertTrue(amount.waitForExistence(timeout: 5))
        amount.clearAndType("11.00")
        XCTAssertTrue(app.staticTexts["Enter an amount up to £10.00."].waitForExistence(timeout: 5))
        XCTAssertFalse(element(app, "settle-mark-paid").isEnabled)
    }

    /// The Bills screen's More menu holds Add Expense and Balances.
    @MainActor
    func testBillsMoreMenuOffersExpenseAndBalances() {
        let app = launch()
        addTaxi(in: app)
        app.buttons["More options"].firstMatch.tap()
        let bills = element(app, "list-bills")
        XCTAssertTrue(bills.waitForExistence(timeout: 5))
        bills.tap()
        let more = element(app, "bills-more")
        XCTAssertTrue(more.waitForExistence(timeout: 5))
        more.tap()
        XCTAssertTrue(element(app, "bills-add-expense").waitForExistence(timeout: 5))
        XCTAssertTrue(element(app, "bills-balances").exists)
        XCTAssertFalse(element(app, "bills-recurring").exists, "Recurring bills are for shared lists")
    }

    /// The Balances screen at the largest accessibility text size: the summary and the first row stay usable.
    @MainActor
    func testBalancesAtLargestTextSize() {
        let app = launch(extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        addTaxi(in: app)
        openBalances(in: app)
        let summary = element(app, "balances-summary")
        XCTAssertTrue(summary.waitForExistence(timeout: 10))
        XCTAssertTrue(summary.isHittable, "The summary is on screen")
        let transfer = element(app, "balances-transfer-Sam-You-GBP")
        // On the closed Duo the summary fills the screen at this size, so the first row is one scroll below it (a lazy row isn't built yet).
        reveal(transfer, in: app)
        XCTAssertTrue(transfer.waitForExistence(timeout: 5))
        XCTAssertTrue(transfer.isHittable, "The first row is on screen")
        capture("Balances at the largest text size", app: app)
    }

    /// Right to left, Balances and Settle Up mirror: the row's words sit on the right with Settle Up on its left, the amounts
    /// read the same, nothing leaves the screen, and settling still works.
    @MainActor
    func testBalancesSettleUpRightToLeft() {
        let app = launch(extra: ["-AppleTextDirection", "YES", "-NSForceRightToLeftWritingDirection", "YES"])
        addTaxi(in: app)
        openBalances(in: app)
        let transfer = element(app, "balances-transfer-Sam-You-GBP")
        XCTAssertTrue(transfer.waitForExistence(timeout: 10))
        XCTAssertEqual(transfer.label, "Sam owes you £10.00", "The amounts read the same")
        let settle = element(app, "balances-settle-Sam-You-GBP")
        XCTAssertTrue(settle.isHittable)
        XCTAssertLessThan(settle.frame.midX, transfer.frame.midX, "Settle Up moves to the left of the words")
        let window = app.windows.firstMatch.frame
        for row in [transfer, settle] {
            XCTAssertGreaterThanOrEqual(row.frame.minX, window.minX - 1, "\(row)")
            XCTAssertLessThanOrEqual(row.frame.maxX, window.maxX + 1, "\(row)")
        }
        capture("Balances, right to left", app: app)
        settle.tap()
        let mark = element(app, "settle-mark-paid")
        XCTAssertTrue(mark.waitForExistence(timeout: 5))
        XCTAssertTrue(mark.isHittable)
        XCTAssertTrue(element(app, "settle-title").label.contains("Sam owes you"), element(app, "settle-title").label)
        capture("Settle Up, right to left", app: app)
        mark.tap()
        XCTAssertTrue(waitUntil { !self.element(app, "balances-transfer-Sam-You-GBP").exists }, "Sam's row is gone")
        XCTAssertTrue(element(app, "balances-payment-0").waitForExistence(timeout: 5))
    }

    // MARK: Helpers

    @MainActor
    private func launch(extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-clearlist.uiTestTapWindow", "0.2"] + extra
        app.launch()
        return app
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    /// A new personal list with its Add Expense sheet open.
    @MainActor
    private func openAddExpense(in app: XCUIApplication) {
        let name = "UI Balances \(UUID().uuidString.prefix(6))"
        let newList = app.buttons["new-list"].firstMatch
        XCTAssertTrue(newList.waitForExistence(timeout: 30))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        let create = app.buttons["create-list"]
        create.tap()
        // The sheet can still be settling on the narrow Duo and swallow the tap, leaving Create List on screen: tap it once more.
        if !app.textFields["add-item"].waitForExistence(timeout: 5), create.exists { create.tap() }
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5), "Creating \(name) opens it")
        app.buttons["More options"].firstMatch.tap()
        let add = element(app, "list-add-expense")
        scrollMenu(to: add, in: app)
        XCTAssertTrue(add.waitForExistence(timeout: 5), "A personal list can add an expense")
        tapMenuItem(add, opening: app.textFields["expense-name"])
    }

    /// A dimmed Save says why, once the field has been visited: an amount of 0 names what is allowed. (An amount past the
    /// bound is cut to it, as the editor cuts, so it isn't a problem.)
    @MainActor
    func testQuickExpenseSaysWhySaveIsOff() {
        let app = launch()
        openAddExpense(in: app)
        let what = app.textFields["expense-name"]
        XCTAssertTrue(what.waitForExistence(timeout: 10))
        XCTAssertFalse(element(app, "expense-amount-hint").exists, "A fresh form isn't red")
        what.tap()
        what.typeText("Taxi")
        let amount = app.textFields["expense-amount"]
        amount.tap()
        amount.typeText("0")
        let hint = element(app, "expense-amount-hint")
        XCTAssertTrue(hint.waitForExistence(timeout: 5), "An amount of 0 says what is allowed")
        XCTAssertTrue(hint.label.hasPrefix("Enter an amount above 0 and up to "), hint.label)
        let save = app.buttons["expense-save"]
        XCTAssertTrue(save.waitForExistence(timeout: 5))
        XCTAssertFalse(save.isEnabled, "Save is off while the hint is up")
        capture("Quick expense, amount hint", app: app)
    }

    /// A new personal list with "Taxi" £30.00 shared with guests Sam and Alex (three ways is exact, so the test
    /// doesn't depend on random ids).
    @MainActor
    private func addTaxi(in app: XCUIApplication) {
        let name = "UI Balances \(UUID().uuidString.prefix(6))"
        let newList = app.buttons["new-list"].firstMatch
        XCTAssertTrue(newList.waitForExistence(timeout: 30))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        let create = app.buttons["create-list"]
        create.tap()
        // The sheet can still be settling on the narrow Duo and swallow the tap, leaving Create List on screen: tap it once more.
        if !app.textFields["add-item"].waitForExistence(timeout: 5), create.exists { create.tap() }
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5), "Creating \(name) opens it")

        app.buttons["More options"].firstMatch.tap()
        let add = element(app, "list-add-expense")
        scrollMenu(to: add, in: app)
        XCTAssertTrue(add.waitForExistence(timeout: 5), "A personal list can add an expense")
        tapMenuItem(add, opening: app.textFields["expense-name"])
        let what = app.textFields["expense-name"]
        XCTAssertTrue(what.waitForExistence(timeout: 10))
        what.tap()
        what.typeText("Taxi")
        let amount = app.textFields["expense-amount"]
        amount.tap()
        amount.typeText("30.00")
        for guest in ["Sam", "Alex"] {
            let button = element(app, "expense-add-guest")
            reveal(button, in: app)
            button.tap()
            let input = app.alerts.textFields.firstMatch
            XCTAssertTrue(input.waitForExistence(timeout: 5))
            input.typeText(guest)
            // The alert can still be settling on the narrow Duo and swallow the tap, leaving it open: tap Add once more.
            let alert = app.alerts.firstMatch
            app.alerts.buttons["Add"].tap()
            if !alert.waitForNonExistence(timeout: 3), alert.exists { app.alerts.buttons["Add"].tap() }
        }
        let save = element(app, "expense-save")
        // The closed Duo's cover-screen toolbar drops Save while the keyboard is up, so the form is dragged down first.
        if !save.waitForExistence(timeout: 2) { app.dismissKeyboardByDragging() }
        XCTAssertTrue(waitUntil { save.exists && save.isEnabled }, "Save is on once there's a name, an amount and people")
        capture("Add Expense", app: app)
        save.tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 10), "The sheet closes")
    }

    /// Taps a More menu row. A popover menu on the narrow Duo can swallow the first tap while it settles and stays open, so the
    /// row is tapped once more if what it opens hasn't appeared.
    @MainActor
    private func tapMenuItem(_ item: XCUIElement, opening opened: XCUIElement) {
        item.tap()
        if !opened.waitForExistence(timeout: 4), item.exists { item.tap() }
    }

    @MainActor
    private func openBalances(in app: XCUIApplication) {
        app.buttons["More options"].firstMatch.tap()
        let balances = element(app, "list-balances")
        scrollMenu(to: balances, in: app)
        XCTAssertTrue(balances.exists, "Balances is in the menu once there's a bill")
        balances.tap()
    }

    /// At the largest text size the More menu scrolls and builds its items only as they come near (on the 6.3-inch
    /// Pro, Add Expense is below the fold), so a user reaches an item by scrolling the menu. A full swipe can jump
    /// over an item that isn't built yet (and the menu doesn't scroll back), so this drags a short way each time, inside
    /// the popover (at that size it is only the top ~60% of the screen; a drag below it dismisses the menu).
    /// Bounded; a no-op when the item is already there.
    @MainActor
    private func scrollMenu(to target: XCUIElement, in app: XCUIApplication) {
        // The menu animates open: wait for its first entry before judging where anything is.
        XCTAssertTrue(app.buttons["Sort By"].firstMatch.waitForExistence(timeout: 10), "The More menu opens")
        // `isHittable` throws while the popover is still scrolling or a lazy row is mid-layout, so judge by frame
        // instead: the target is reached once it exists, its frame has stopped moving, and it lies inside the window.
        for _ in 0..<24 {
            if target.waitForExistence(timeout: 1), app.isSettledInView(target) { break }
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.50))
            let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.34))
            from.press(forDuration: 0.01, thenDragTo: to, withVelocity: .default, thenHoldForDuration: 0.3)
        }
    }

    @MainActor
    private func reveal(_ target: XCUIElement, in app: XCUIApplication) {
        // Held drags that start clear of the keyboard (see `XCUIApplication.reveal`); a flinging swipe overshoots a row.
        app.reveal(target)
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
