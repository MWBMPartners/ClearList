import XCTest

/// Bring-your-own AI agents, driven as a person would. `-ClearlistAIPreview`
/// stands in for the server (debug builds only), so these run signed out.
final class AIAgentsUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    /// ⋯ → "AI Can See This List": the first switch-on explains what happens and
    /// asks first; then the robot marks the list (toolbar and Lists) and the
    /// settings sheet saves mode and brief. Switching off removes the robot.
    @MainActor
    func testLettingAISeeAListMarksItWithTheRobot() {
        let app = launch([])
        let name = "Party plans \(Int.random(in: 100...999))"
        createList(name, in: app)
        XCTAssertFalse(app.buttons["ai-toolbar"].exists)

        tapMenuItem("AI Can See This List", in: app)
        let agree = app.buttons["ai-consent-continue"]
        XCTAssertTrue(agree.waitForExistence(timeout: 5), "The first time, the explanation comes first")
        XCTAssertTrue(app.staticTexts["Where your data goes"].exists)
        agree.tap()
        XCTAssertTrue(app.buttons["ai-toolbar"].waitForExistence(timeout: 5), "The robot marks the list")

        tapMenuItem("AI Settings…", in: app)
        let toggle = app.switches["ai-access-toggle"]
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        XCTAssertEqual(toggle.value as? String, "1")
        app.buttons["Can tick off"].tap()
        let brief = app.descendants(matching: .any)["ai-brief"]
        brief.tap()
        brief.typeText("Two lines each")
        app.buttons["ai-save"].tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5), "Saving closes the sheet")

        // On Lists, the row carries the robot.
        app.navigationBars.buttons.element(boundBy: 0).tap()
        let marks = app.descendants(matching: .any)["list-access-\(name)"]
        XCTAssertTrue(marks.waitForExistence(timeout: 5))
        XCTAssertTrue(marks.label.contains("Your AI can see it"))

        // Off again from the menu: no explanation this time, and no robot.
        app.buttons["list-\(name)"].firstMatch.tap()
        tapMenuItem("AI Can See This List", in: app)
        XCTAssertFalse(app.buttons["ai-consent-continue"].waitForExistence(timeout: 1))
        XCTAssertTrue(waitUntil { !app.buttons["ai-toolbar"].exists }, "The robot goes")
    }

    /// Items the AI finished leave the list for a collapsed "Done by AI"
    /// section; one can be sent back with feedback.
    @MainActor
    func testFinishedItemsLeaveTheListAndCanBeRedone() {
        let app = launch(["-ClearlistGallery", "ailist"])
        XCTAssertTrue(app.buttons["Book the venue, details"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.buttons["Find a florist, details"].exists, "Done items aren't on the list")
        let section = app.buttons["Show items done by AI"]
        XCTAssertTrue(section.waitForExistence(timeout: 5))
        section.tap()
        let florist = app.buttons["Find a florist, details"]
        XCTAssertTrue(florist.waitForExistence(timeout: 5))
        florist.tap()
        app.buttons["ai-redo"].tap()
        let note = app.descendants(matching: .any)["ai-redo-field"]
        XCTAssertTrue(note.waitForExistence(timeout: 5))
        note.tap()
        note.typeText("Cheaper please")
        app.buttons["ai-redo-send"].tap()
        XCTAssertTrue(app.staticTexts["Waiting for your AI"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["You said: Cheaper please"].exists)
    }

    /// ⋯ → Pause AI keeps the list visible to the AI but stops its queue; the
    /// banner's Resume starts it again.
    @MainActor
    func testPausingAndResumingTheQueue() {
        let app = launch(["-ClearlistGallery", "ailist"])
        XCTAssertTrue(app.buttons["ai-toolbar"].waitForExistence(timeout: 10))
        tapMenuItem("Pause AI", in: app)
        XCTAssertTrue(app.staticTexts["Your AI is paused on this list."].waitForExistence(timeout: 5))
        app.buttons["ai-resume"].tap()
        XCTAssertTrue(waitUntil { !app.staticTexts["Your AI is paused on this list."].exists })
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
        XCTAssertTrue(app.staticTexts["You said: Saturday"].exists)
        app.navigationBars["Item Details"].buttons["Done"].tap()
        XCTAssertTrue(app.descendants(matching: .any)["ai-status-queued"].firstMatch.waitForExistence(timeout: 5))
    }

    /// A failed item offers Retry, which queues it again.
    @MainActor
    func testRetryingAFailedItem() {
        let app = launch(["-ClearlistGallery", "ailist"])
        let failed = app.buttons["Order invitations, details"]
        XCTAssertTrue(failed.waitForExistence(timeout: 10))
        let explanation = app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Couldn't do it: The printer's site")).firstMatch
        XCTAssertTrue(explanation.waitForExistence(timeout: 5), "The agent's explanation shows under the item")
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

    /// Opens the list's ⋯ menu and taps an item (a toggle shows as a button or a switch).
    @MainActor
    private func tapMenuItem(_ title: String, in app: XCUIApplication) {
        app.buttons["More options"].tap()
        let button = app.buttons[title].firstMatch
        let item = button.waitForExistence(timeout: 5) ? button : app.switches[title].firstMatch
        XCTAssertTrue(item.waitForExistence(timeout: 5), "The menu offers \(title)")
        item.tap()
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
