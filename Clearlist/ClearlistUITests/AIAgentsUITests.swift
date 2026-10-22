import XCTest

/// Bring-your-own AI agents, driven as a person would. `-ClearlistAIPreview`
/// stands in for the server (debug builds only), so these run signed out.
final class AIAgentsUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    /// ⋯ → AI Agent Access: the first switch-on explains what happens and asks
    /// first; then mode, brief and "only my items" save and the menu shows it on.
    @MainActor
    func testTurningAIOnForAListExplainsItFirst() {
        let app = launch([])
        let name = "Party plans \(Int.random(in: 100...999))"
        createList(name, in: app)

        openAIAccess(in: app, enabled: false)
        let toggle = app.switches["ai-access-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.value as? String, "0")
        flip(toggle)
        let agree = app.buttons["ai-consent-continue"]
        XCTAssertTrue(agree.waitForExistence(timeout: 5), "The first time, the explanation comes first")
        XCTAssertTrue(app.staticTexts["Where your data goes"].exists)
        agree.tap()
        XCTAssertTrue(waitUntil { (toggle.value as? String) == "1" }, "Agreeing switches it on")

        let tickOff = app.buttons["Can tick off"]
        XCTAssertTrue(tickOff.waitForExistence(timeout: 5))
        tickOff.tap()
        let brief = app.descendants(matching: .any)["ai-brief"]
        brief.tap()
        brief.typeText("Two lines each")
        app.buttons["ai-save"].tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5), "Saving closes the sheet")

        // On now, and the explanation isn't asked again.
        openAIAccess(in: app, enabled: true)
        XCTAssertTrue(waitUntil { (app.switches["ai-access-toggle"].value as? String) == "1" })
        XCTAssertEqual(app.descendants(matching: .any)["ai-brief"].value as? String, "Two lines each")
        flip(app.switches["ai-access-toggle"])
        flip(app.switches["ai-access-toggle"])
        XCTAssertFalse(app.buttons["ai-consent-continue"].waitForExistence(timeout: 1))
        app.buttons["Cancel"].tap()
    }

    /// An agent's question on an item: answer it in the item's details and the
    /// item goes back in the queue with the answer kept.
    @MainActor
    func testAnsweringAnAgentsQuestionQueuesTheItemAgain() {
        let app = launch(["-ClearlistGallery", "aiitem"])
        XCTAssertTrue(app.navigationBars["Item Details"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Claude has a question"].waitForExistence(timeout: 5))
        let field = app.descendants(matching: .any)["ai-answer-field"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["ai-send-answer"].isEnabled, "Nothing to send yet")
        field.tap()
        field.typeText("Saturday")
        app.buttons["ai-send-answer"].tap()
        XCTAssertTrue(app.staticTexts["Waiting for your AI"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["You answered: Saturday"].exists)
        app.navigationBars["Item Details"].buttons["Done"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["ai-status-queued"].firstMatch.waitForExistence(timeout: 5))
    }

    /// A failed item offers Retry, which queues it again.
    @MainActor
    func testRetryingAFailedItem() {
        let app = launch(["-ClearlistGallery", "ailist"])
        let failed = app.buttons["Order invitations, details"]
        XCTAssertTrue(failed.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Couldn't finish · tap to retry"].waitForExistence(timeout: 5))
        failed.tap()
        let retry = app.buttons["ai-retry"]
        XCTAssertTrue(retry.waitForExistence(timeout: 5))
        retry.tap()
        XCTAssertTrue(app.staticTexts["Waiting for your AI"].waitForExistence(timeout: 5))
    }

    /// Settings: the connector URL to copy, connected apps (revocable) and
    /// the activity log in plain English.
    @MainActor
    func testSettingsConnectRevokeAndActivity() {
        let app = launch([])
        let settings = app.buttons["Settings"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.tap()

        open("Connect your AI", in: app)
        XCTAssertTrue(app.staticTexts["ai-connect-url"].waitForExistence(timeout: 5))
        XCTAssertTrue((app.staticTexts["ai-connect-url"].label).hasSuffix("/functions/v1/mcp"))
        app.buttons["ai-copy-url"].tap()
        XCTAssertTrue(app.buttons["Copied"].waitForExistence(timeout: 2))
        app.navigationBars.buttons.element(boundBy: 0).tap()

        open("Connected AI apps", in: app)
        XCTAssertTrue(app.staticTexts["Claude"].waitForExistence(timeout: 5))
        app.buttons["ai-revoke-Claude"].tap()
        let confirm = app.sheets.buttons["Revoke"].firstMatch.exists ? app.sheets.buttons["Revoke"].firstMatch
            : app.buttons.matching(identifier: "Revoke").element(boundBy: app.buttons.matching(identifier: "Revoke").count - 1)
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()
        XCTAssertTrue(waitUntil { !app.staticTexts["Claude"].exists }, "Revoked apps disappear")
        app.navigationBars.buttons.element(boundBy: 0).tap()

        open("AI activity", in: app)
        XCTAssertTrue(app.staticTexts["Claude ticked off ‘Find a plumber’"].waitForExistence(timeout: 5))
    }

    // MARK: Helpers

    @MainActor
    private func launch(_ arguments: [String]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-ClearlistAIPreview"] + arguments
        app.launch()
        return app
    }

    @MainActor
    private func waitUntil(timeout: TimeInterval = 5, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.2))
        }
        return condition()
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

    @MainActor
    private func openAIAccess(in app: XCUIApplication, enabled: Bool) {
        app.buttons["More options"].tap()
        let item = app.buttons[enabled ? "AI Agent Access ✓" : "AI Agent Access"]
        XCTAssertTrue(item.waitForExistence(timeout: 5), "The list's menu offers AI agent access")
        item.tap()
    }

    /// Taps a Form switch itself rather than its label.
    @MainActor
    private func flip(_ toggle: XCUIElement) {
        toggle.coordinate(withNormalizedOffset: CGVector(dx: 0.93, dy: 0.5)).tap()
    }

    /// Scrolls Settings to a row and opens it.
    @MainActor
    private func open(_ row: String, in app: XCUIApplication) {
        let button = app.buttons[row].firstMatch
        for _ in 0..<12 where !button.isHittable { app.swipeUp(velocity: .slow) }
        XCTAssertTrue(button.waitForExistence(timeout: 5), "\(row) is in Settings")
        button.tap()
    }
}
