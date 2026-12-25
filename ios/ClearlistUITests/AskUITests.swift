import XCTest

/// Ask ClearList on V2's Home, against the DEBUG stand-in for the server (`-clearlist.uiTestAsk`): nothing is sent.
final class AskUITests: UITestCase {
    @MainActor
    private func launch(_ extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.defaultListType", "grocery",
                               "-clearlist.v2.shell", "YES", "-clearlist.v2.startScreen", "home", "-clearlist.uiTestAsk", "YES"] + extra
        app.launch()
        return app
    }

    @MainActor
    private func type(_ text: String, _ app: XCUIApplication) {
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 20))
        field.tap()
        field.typeText(text + "\n")
    }

    @MainActor
    private func press(_ identifier: String, _ app: XCUIApplication) {
        let button = app.buttons[identifier].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 10), identifier)
        for _ in 0..<4 where !button.isHittable { app.swipeUp() }
        button.tap()
    }

    /// The simulator may hold two lists of one name from earlier runs; then the sheet asks which first.
    @MainActor
    private func pickIfAsked(_ app: XCUIApplication) {
        let send = app.buttons["ask-send"], option = app.buttons["ask-option-0"]
        for _ in 0..<20 where !send.exists && !option.exists { _ = send.waitForExistence(timeout: 0.5) }
        if !send.exists, option.exists {
            capture("Which one", app)
            option.tap()
        }
    }

    /// The person's receipts are found and answered from the bar, on the device; Lists has their section.
    @MainActor
    func testReceiptsAreFoundFromTheBarAndHaveTheirOwnSection() {
        let app = launch(["-clearlist.uiTestSeedReceipts", "YES"])
        type("superstore receipt", app)
        XCTAssertTrue(app.buttons["ask-card-Open Receipt"].waitForExistence(timeout: 10), "One receipt, with all it says")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@", "Basmati Rice")).firstMatch.exists)
        XCTAssertFalse(app.keyboards.firstMatch.exists, "The keyboard doesn't cover the answer")
        capture("One receipt", app)
        press("ask-card-Open Receipt", app)
        XCTAssertTrue(app.navigationBars["Receipt"].waitForExistence(timeout: 10))
        press("receipts-done", app)

        type("how much did I spend on milk?", app)
        XCTAssertTrue(app.buttons["ask-card-Open Receipts"].waitForExistence(timeout: 10), "Answered from the receipts, not by the AI")
        XCTAssertFalse(app.buttons["ask-continue"].exists)
        capture("Spent on milk", app)
        press("ask-card-Open Receipts", app)
        XCTAssertTrue(app.descendants(matching: .any)["receipt-row-UI Test Superstore"].firstMatch.waitForExistence(timeout: 10))
        capture("Receipts, searched", app)
        press("receipts-done", app)

        app.buttons["Lists"].firstMatch.tap()
        press("receipts-button", app)
        XCTAssertTrue(app.descendants(matching: .any)["receipt-row-UI Test Superstore"].firstMatch.waitForExistence(timeout: 10))
        capture("Receipts, from Lists", app)
    }

    @MainActor
    func testACommandThenAQuestionApprovedAndUndone() {
        let app = launch()
        let item = "Figs \(UUID().uuidString.prefix(4))"
        type(item, app)
        XCTAssertTrue(app.buttons["ask-card-Undo"].waitForExistence(timeout: 10), "Plain words are an item, with Undo")
        capture("Added, with Undo", app)
        press("ask-card-Undo", app)
        XCTAssertTrue(app.staticTexts["Undone."].waitForExistence(timeout: 5))

        type("share my groceries", app)
        XCTAssertTrue(app.buttons["ask-card-Add as Item"].waitForExistence(timeout: 10), "A refusal still offers the item")
        capture("A refusal", app)

        type("what should I cook with my groceries?", app)
        XCTAssertTrue(app.buttons["ask-continue"].waitForExistence(timeout: 10), "The agreement comes first")
        capture("Agreement", app)
        press("ask-continue", app)
        pickIfAsked(app)
        XCTAssertTrue(app.buttons["ask-send"].waitForExistence(timeout: 10), "What goes is shown before it goes")
        capture("What will be sent", app)
        press("ask-send", app)
        XCTAssertTrue(app.buttons["ask-approve-0"].waitForExistence(timeout: 10))
        capture("A proposal", app)
        press("ask-approve-0", app)
        XCTAssertTrue(app.buttons["ask-undo-0"].waitForExistence(timeout: 10))
        capture("Approved", app)
        press("ask-undo-0", app)
        XCTAssertTrue(app.staticTexts["Undone."].waitForExistence(timeout: 5))
        capture("Undone", app)

        app.buttons["Done"].firstMatch.tap()
        press("home-settings", app)
        let withdraw = app.buttons["ask-withdraw"]
        for _ in 0..<12 where !(withdraw.exists && withdraw.isHittable) { app.swipeUp() }
        XCTAssertTrue(withdraw.exists, "The agreement can be withdrawn in Settings")
        capture("Withdraw in Settings", app)
    }

    @MainActor
    func testTheLargestTextInTheDark() {
        let app = launch(["-ClearlistStyle", "ledger", "-clearlist.colorScheme", "dark",
                          "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        type("share my groceries", app)
        XCTAssertTrue(app.buttons["ask-card-Add as Item"].waitForExistence(timeout: 10))
        capture("Largest text, a refusal", app)
        type("what should I cook with my groceries?", app)
        press("ask-continue", app)
        pickIfAsked(app)
        XCTAssertTrue(app.buttons["ask-send"].waitForExistence(timeout: 10))
        capture("Largest text, what will be sent", app)
        press("ask-send", app)
        XCTAssertTrue(app.buttons["ask-approve-0"].waitForExistence(timeout: 10))
        for _ in 0..<2 { app.swipeUp() }
        capture("Largest text, a proposal", app)
    }
}
