import XCTest

/// Ways round the app that hold whatever the layout: a phone with its bars
/// across the top and bottom, or an iPhone Duo or iPad, where Lists can sit
/// beside the open list and the system's bars can stand down the side.
extension XCUIApplication {
    /// Back from the open list to Lists. Pushed over Lists (a phone, the Duo
    /// closed) that is Back, wherever the system puts it; beside Lists (the Duo
    /// open, an iPad) nothing covers Lists, so there is no Back to press and
    /// Lists must already be on screen.
    @MainActor
    func backToLists(file: StaticString = #filePath, line: UInt = #line) {
        let back = buttons["BackButton"].firstMatch
        if back.exists {
            back.tap()
        } else {
            XCTAssertTrue(navigationBars["Lists"].isHittable,
                          "No Back, so Lists must be beside the list", file: file, line: line)
        }
    }

    /// Item Details' name field: a multi-line `TextField(axis: .vertical)`, which XCUI exposes as a text
    /// view on some systems and a text field on others, so it is looked up as either.
    @MainActor
    var itemNameField: XCUIElement {
        let named = NSPredicate(format: "identifier == %@", "item-name-field")
        return descendants(matching: .any).matching(named)
            .matching(NSPredicate(format: "elementType == %d OR elementType == %d",
                                  XCUIElement.ElementType.textField.rawValue, XCUIElement.ElementType.textView.rawValue))
            .firstMatch
    }

    /// A button of the screen whose navigation bar is `bar`: in the bar where
    /// it runs across the top, or in Apple's strip where the bars stand down
    /// the side (the Duo closed), which isn't inside the bar. Matched by its
    /// exact title, so the keyboard's "done" key never stands in for Done.
    @MainActor
    func barButton(_ title: String, in bar: XCUIElement) -> XCUIElement {
        let inBar = bar.buttons[title]
        return inBar.exists ? inBar : buttons.matching(NSPredicate(format: "label == %@", title)).firstMatch
    }

    /// A tab of the system's tab bar (Native): along the bottom, or standing
    /// down the side in Apple's strip, where it isn't a tab bar any more. Told
    /// from a style's own tabs by its symbol (the styles draw other ones).
    @MainActor
    func systemTab(_ title: String, symbol: String) -> XCUIElement {
        buttons.matching(NSPredicate(format: "label == %@", title))
            .containing(.image, identifier: symbol).firstMatch
    }

    /// Opens Insights the way a person does: Settings ▸ Insights (no tab leads there).
    @MainActor
    func openInsights(file: StaticString = #filePath, line: UInt = #line) {
        let settings = buttons["Settings"].firstMatch
        // The first launch after an install can sit on the welcome screen; go past it, then wait as long as it takes.
        if !settings.waitForExistence(timeout: 15) {
            let skip = buttons["Continue Without Signing In"]
            if skip.exists { skip.tap() }
        }
        XCTAssertTrue(settings.waitForExistence(timeout: 60), "Settings can be opened", file: file, line: line)
        settings.tap()
        XCTAssertTrue(navigationBars["Settings"].waitForExistence(timeout: 10), "Settings opens", file: file, line: line)
        let insights = buttons["settings-insights"].firstMatch
        reveal(insights, file: file, line: line)
        insights.tap()
        XCTAssertTrue(navigationBars["Insights"].waitForExistence(timeout: 10), "Insights opens", file: file, line: line)
    }

    /// Sends the app to the background, as leaving it would, so it saves on
    /// the way out. Home does that on a phone; on the iPhone Duo simulator it
    /// leaves the app in front, so another app (Settings) comes forward instead.
    @MainActor
    func sendToBackground(file: StaticString = #filePath, line: UInt = #line) {
        XCUIDevice.shared.press(.home)
        if !wait(for: .runningBackground, timeout: 3) && !wait(for: .runningBackgroundSuspended, timeout: 1) {
            XCUIApplication(bundleIdentifier: "com.apple.Preferences").activate()
        }
        let left = wait(for: .runningBackground, timeout: 5) || wait(for: .runningBackgroundSuspended, timeout: 5)
        XCTAssertTrue(left, "The app went to the background", file: file, line: line)
    }

    /// Scrolls the screen or sheet under `bar` (its navigation bar) by a drag
    /// down the middle of its content: up (negative `fraction`) to see further
    /// down, down to come back. Not `app.swipeUp()`: on the iPhone Duo open,
    /// XCTest's whole-app gestures never reach the content, so the drag starts
    /// from a point on the screen itself.
    @MainActor
    func dragContent(below bar: XCUIElement, by fraction: CGFloat) {
        let window = windows.firstMatch.frame
        let room = window.maxY - bar.frame.maxY
        let start = bar.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 1))
            .withOffset(CGVector(dx: 0, dy: room * (fraction < 0 ? 0.75 : 0.2)))
        start.press(forDuration: 0.05, thenDragTo: start.withOffset(CGVector(dx: 0, dy: room * fraction)),
                    withVelocity: .default, thenHoldForDuration: 0.1)
    }

    /// Ends typing in the open list with Return on the empty add field, as a
    /// person would, so the keyboard no longer covers the items. On a short
    /// screen (the Duo open, a phone on its side) the keyboard and the add bar
    /// above it leave room for only a row or two.
    @MainActor
    func closeKeyboard(file: StaticString = #filePath, line: UInt = #line) {
        if keyboards.firstMatch.exists { textFields["add-item"].typeText("\n") }
        let gone = NSPredicate(format: "exists == false")
        let result = XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: gone, object: keyboards.firstMatch)],
                                      timeout: 5)
        XCTAssertEqual(result, .completed, "The keyboard closes", file: file, line: line)
    }
}
