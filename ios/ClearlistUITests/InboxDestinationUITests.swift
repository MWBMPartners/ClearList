import XCTest

/// Choosing where a Smart Inbox item is saved (ClearList V2), with no server: `-clearlist.uiTestSeedDestinations YES`
/// gives the inbox a concert and a two-night stay, and a list "Days Out" (`UtilitiesInboxUITestSeed.swift`).
final class InboxDestinationUITests: XCTestCase {
    private let concert = "11111111-0000-4000-8000-0000000000a3"
    private let stay = "11111111-0000-4000-8000-0000000000a4"
    private let daysOut = "33333333-0000-4000-8000-000000000001"

    override func setUpWithError() throws { continueAfterFailure = false }

    @MainActor
    private func launch(style: String = "native", text: String? = nil) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-ClearlistStyle", style,
                               "-clearlist.v2.shell", "YES", "-clearlist.uiTestSeedInbox", "YES",
                               "-clearlist.uiTestSeedDestinations", "YES"]
        if let text { app.launchArguments += ["-UIPreferredContentSizeCategoryName", text] }
        app.launch()
        return app
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    /// Short, held drags, either way: a swipe flings the sheet past the button, and only swiping up never came back.
    @MainActor
    private func reveal(_ target: XCUIElement, in app: XCUIApplication) {
        for _ in 0..<12 {
            if target.exists, target.isHittable { return }
            let up = !target.exists || target.frame.midY > app.frame.midY
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.85 : 0.65))
            from.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.65 : 0.85)),
                       withVelocity: .slow, thenHoldForDuration: 0.2)
        }
        XCTAssertTrue(target.exists && target.isHittable, "\(target) can be reached")
    }

    @MainActor
    private func openSheet(_ app: XCUIApplication) {
        let button = element(app, "inbox-button")
        XCTAssertTrue(button.waitForExistence(timeout: 40))
        button.tap()
        XCTAssertTrue(element(app, "inbox-suggestion-\(concert)").waitForExistence(timeout: 30))
    }

    @MainActor
    private func keep(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor
    func testTheSuggestionIsShownAndThePickerChangesItToAList() {
        let app = launch()
        openSheet(app)
        keep(app, "review")
        XCTAssertTrue(element(app, "inbox-suggestion-\(concert)").label.contains("Suggested"))
        XCTAssertTrue(element(app, "inbox-provider-\(concert)").label.hasPrefix("Says it is from Ticketmaster"))
        let change = element(app, "inbox-change-\(concert)")
        reveal(change, in: app)
        change.tap()
        let place = element(app, "inbox-picker-place-\(daysOut)")
        XCTAssertTrue(element(app, "inbox-picker-calendar").waitForExistence(timeout: 20))
        keep(app, "picker")
        reveal(place, in: app)
        place.tap()
        // The calendar off: the list alone.
        let calendar = app.switches["inbox-picker-calendar"].firstMatch
        for _ in 0..<4 where !calendar.isHittable { app.swipeDown() }
        calendar.switches.firstMatch.tap()
        element(app, "inbox-picker-save").tap()
        XCTAssertTrue(element(app, "inbox-filed").waitForExistence(timeout: 30), "Where it went, with Undo")
        XCTAssertTrue(element(app, "inbox-filed-undo").exists)
        keep(app, "filed-notice")
        element(app, "inbox-filed-close").tap()
        let saved = element(app, "inbox-saved-to-\(concert)")
        XCTAssertTrue(saved.waitForExistence(timeout: 30) || app.swipeUpUntil(saved))
        reveal(saved, in: app)
        XCTAssertEqual(saved.label, "Saved to: Days Out")
        keep(app, "saved")
    }

    @MainActor
    func testAcceptingTheCalendarOpensTheSystemEditorAndCancelAsksAgain() {
        let app = launch()
        openSheet(app)
        let save = element(app, "inbox-save-to-\(concert)")
        reveal(save, in: app)
        save.tap()
        // The system's editor, filled in.
        let cancel = app.buttons["Cancel"].firstMatch
        XCTAssertTrue(app.navigationBars["New Event"].waitForExistence(timeout: 30) || app.staticTexts["New Event"].waitForExistence(timeout: 5))
        keep(app, "editor")
        cancel.tap()
        if app.buttons["Discard Changes"].waitForExistence(timeout: 3) { app.buttons["Discard Changes"].tap() }
        let again = element(app, "inbox-asked-again-\(concert)")
        XCTAssertTrue(again.waitForExistence(timeout: 30) || app.swipeUpUntil(again))
        keep(app, "asked-again")
    }

    @MainActor
    func testAStayOfTwoNightsSuggestsANewTripAtTheLargestText() {
        let app = launch(style: "ledger", text: "UICTContentSizeCategoryAccessibilityXXXL")
        let button = element(app, "inbox-button")
        XCTAssertTrue(button.waitForExistence(timeout: 40))
        button.tap()
        let save = element(app, "inbox-save-to-\(stay)")
        for _ in 0..<30 where !(save.exists && save.isHittable) { app.swipeUp() }
        XCTAssertTrue(save.exists && save.isHittable)
        XCTAssertTrue(save.label.hasPrefix("Make new trip"), save.label)
        keep(app, "largest-text")
    }
}

private extension XCUIApplication {
    /// Swipes up a few times until `element` exists.
    func swipeUpUntil(_ element: XCUIElement) -> Bool {
        for _ in 0..<6 {
            if element.exists { return true }
            swipeUp()
        }
        return element.exists
    }
}
