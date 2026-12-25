import XCTest

/// Choosing where a Smart Inbox item is saved (ClearList V2), with no server: `-clearlist.uiTestSeedDestinations YES`
/// gives the inbox a concert and a two-night stay, and a list "Days Out" (`UtilitiesInboxUITestSeed.swift`).
final class InboxDestinationUITests: UITestCase {
    private let concert = "11111111-0000-4000-8000-0000000000a3"
    private let stay = "11111111-0000-4000-8000-0000000000a4"
    private let daysOut = "33333333-0000-4000-8000-000000000001"

    @MainActor
    private func launch(style: String = "native", text: String? = nil, calendar: Bool = false, newThing: Bool = false, shopping: Int = 0) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-ClearlistStyle", style,
                               "-clearlist.v2.shell", "YES", "-clearlist.uiTestSeedInbox", "YES",
                               "-clearlist.uiTestSeedDestinations", "YES"]
        if let text { app.launchArguments += ["-UIPreferredContentSizeCategoryName", text] }
        if newThing { app.launchArguments += ["-clearlist.uiTestSeedNewThing", "YES"] }
        if shopping > 0 { app.launchArguments += ["-clearlist.uiTestSeedShopping", "\(shopping)"] }
        if calendar { app.launchArguments += ["-clearlist.uiTestSeedCalendar", "YES"] }
        app.launch()
        return app
    }

    @MainActor
    private func openSheet(_ app: XCUIApplication, showing action: String? = nil) {
        let button = element(app, "inbox-button")
        XCTAssertTrue(button.waitForExistence(timeout: 40))
        button.tap()
        // What else is on the device can push the card below a half-height sheet.
        XCTAssertTrue(element(app, "inbox-done").waitForExistence(timeout: 30))
        let card = element(app, "inbox-suggestion-\(action ?? concert)")
        XCTAssertTrue(card.waitForExistence(timeout: 10) || app.swipeUpUntil(card))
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
        app.revealInSheet(change)
        change.tap()
        let place = element(app, "inbox-picker-place-\(daysOut)")
        XCTAssertTrue(element(app, "inbox-picker-calendar").waitForExistence(timeout: 20))
        keep(app, "picker")
        app.revealInSheet(place)
        place.tap()
        // The calendar off: the list alone.
        let calendar = app.switches["inbox-picker-calendar"].firstMatch
        for _ in 0..<4 where !calendar.isHittable { app.swipeDown() }
        calendar.flip()
        // Scrolling the page once made it anew, with the calendar back on and the list unpicked.
        app.swipeUp()
        app.swipeDown()
        XCTAssertEqual(calendar.value as? String, "0", "Off stays off")
        element(app, "inbox-picker-save").tap()
        XCTAssertTrue(element(app, "inbox-filed").waitForExistence(timeout: 30), "Where it went, with Undo")
        XCTAssertTrue(element(app, "inbox-filed-undo").exists)
        keep(app, "filed-notice")
        element(app, "inbox-filed-close").tap()
        let saved = element(app, "inbox-saved-to-\(concert)")
        XCTAssertTrue(saved.waitForExistence(timeout: 30) || app.swipeUpUntil(saved))
        app.revealInSheet(saved)
        XCTAssertEqual(saved.label, "Saved to: Days Out")
        keep(app, "saved")
    }

    /// Nothing on the device fits the telescope, so a list named by the reading is suggested: one tap makes it and
    /// saves the telescope to it.
    @MainActor
    func testANewListIsSuggestedWhereNoneFits() {
        let telescope = "11111111-0000-4000-8000-0000000000a5"
        let app = launch(newThing: true)
        openSheet(app, showing: telescope)
        let make = element(app, "inbox-save-to-\(telescope)")
        app.revealInSheet(make)
        XCTAssertTrue(element(app, "inbox-suggestion-\(telescope)").label.contains("New list \u{201C}Stargazing\u{201D}"))
        keep(app, "new-list")
        // Another name, from the picker.
        element(app, "inbox-change-\(telescope)").tap()
        XCTAssertTrue(element(app, "inbox-picker-new-list").waitForExistence(timeout: 20))
        XCTAssertEqual(element(app, "inbox-picker-list-name").value as? String, "Stargazing")
        keep(app, "new-list-picker")
        element(app, "inbox-picker-cancel").tap()
        app.revealInSheet(make)
        make.tap()
        XCTAssertTrue(element(app, "inbox-filed").waitForExistence(timeout: 30), "Where it went, with Undo")
        keep(app, "new-list-filed")
        element(app, "inbox-filed-close").tap()
        let saved = element(app, "inbox-saved-to-\(telescope)")
        XCTAssertTrue(saved.waitForExistence(timeout: 30) || app.swipeUpUntil(saved))
        XCTAssertEqual(saved.label, "Saved to: Stargazing")
    }

    /// Four T-shirts from one shop went to Days Out. The fifth is suggested there; after it ClearList offers to file them, and
    /// after a yes the one still waiting goes by itself. Learned Rules says so and stops it.
    @MainActor
    func testFiveInARowAreOfferedAndAYesFilesTheNext() {
        let fifth = "11111111-0000-4000-8000-000000000104", sixth = "11111111-0000-4000-8000-000000000105"
        let app = launch(shopping: 4)
        openSheet(app, showing: fifth)
        let save = element(app, "inbox-save-to-\(fifth)")
        app.revealInSheet(save)
        XCTAssertTrue(element(app, "inbox-suggestion-\(fifth)").label.contains("The last 4 like it went here"))
        XCTAssertFalse(element(app, "filing-offer").exists)
        keep(app, "pattern-suggested")
        save.tap()
        XCTAssertTrue(element(app, "inbox-filed").waitForExistence(timeout: 30))
        element(app, "inbox-filed-close").tap()
        let yes = element(app, "filing-offer-yes")
        app.scrollToTop(until: yes)
        XCTAssertTrue(element(app, "filing-offer").label.contains("The last 5 went to Days Out"))
        keep(app, "filing-offer")
        yes.tap()
        XCTAssertTrue(waitUntil { !yes.exists }, "One yes is enough")
        let saved = element(app, "inbox-saved-to-\(sixth)")
        XCTAssertTrue(saved.waitForExistence(timeout: 20) || app.swipeUpUntil(saved), "The one that waited is filed too")
        keep(app, "filed-by-itself")
        app.revealInSheet(element(app, "inbox-save-to-\(concert)"))   // a concert isn't one of them, so it still asks
    }

    @MainActor
    func testAcceptingTheCalendarOpensTheSystemEditorAndCancelAsksAgain() {
        let app = launch()
        openSheet(app)
        let save = element(app, "inbox-save-to-\(concert)")
        app.revealInSheet(save)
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

    /// ARCHITECTURE A9, on a fake calendar that holds "Swimming" at the concert's time: the tap asks, the line shows,
    /// the entry is added and Undo removes it.
    @MainActor
    func testAClashIsShownTheEntryAddedAndUndone() {
        let app = launch(calendar: true)
        openSheet(app)
        let save = element(app, "inbox-save-to-\(concert)")
        app.revealInSheet(save)
        save.tap()
        let question = app.alerts["Add to your calendar?"]
        XCTAssertTrue(question.waitForExistence(timeout: 30), "The clash wasn't on screen before the tap")
        XCTAssertTrue(question.staticTexts.containing(NSPredicate(format: "label CONTAINS 'At the same time: Swimming'")).firstMatch.exists)
        keep(app, "clash-question")
        question.buttons["Don\u{2019}t Add"].tap()
        let card = element(app, "inbox-suggestion-\(concert)")
        XCTAssertTrue(card.waitForExistence(timeout: 30) || app.swipeUpUntil(card))
        XCTAssertTrue(card.wait(for: NSPredicate(format: "label CONTAINS 'At the same time: Swimming'")), card.label)
        app.revealInSheet(save)
        keep(app, "clash-line")
        save.tap()
        // Seen now, so no question.
        let add = element(app, "uitest-calendar-add")
        XCTAssertTrue(add.waitForExistence(timeout: 30))
        add.tap()
        let undo = element(app, "inbox-undo-\(concert)")
        XCTAssertTrue(undo.waitForExistence(timeout: 30) || app.swipeUpUntil(undo))
        // Filed now, so its row is further down, under Organised.
        for _ in 0..<6 where !app.canTap(undo) { app.swipeUp() }
        app.revealInSheet(undo)
        keep(app, "added")
        undo.tap()
        // The row leaves with the Undo; the notice says what became of the entry.
        XCTAssertTrue(app.staticTexts["Undone. Removed from your calendar."].firstMatch.waitForExistence(timeout: 30))
        keep(app, "undone")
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

private extension XCUIElement {
    func wait(for predicate: NSPredicate) -> Bool {
        XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: predicate, object: self)], timeout: 20) == .completed
    }
}

private extension XCUIApplication {
    /// Back up a half-height sheet's list, in drags that start below its title: from there up they close the sheet.
    @MainActor
    func scrollToTop(until element: XCUIElement) {
        // A row under the title still counts as hittable; a tap there lands on the title.
        let title = navigationBars["Inbox"]
        for _ in 0..<16 where !canTap(element) || element.frame.minY < title.frame.maxY {
            coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.65))
                .press(forDuration: 0.05, thenDragTo: coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.9)),
                       withVelocity: .default, thenHoldForDuration: 0.2)
        }
    }

    /// Swipes up a few times until `element` exists.
    @MainActor
    func swipeUpUntil(_ element: XCUIElement) -> Bool {
        for _ in 0..<6 {
            if element.exists { return true }
            swipeUp()
        }
        return element.exists
    }
}
