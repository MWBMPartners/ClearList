import XCTest

/// Helpers more than one UI test class uses.
extension XCTestCase {
    func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    /// A day of the seeded trip, `offset` days after its first, with the first at `firstOffset` days from today
    /// (London). `ServicesTripSeed.swift` starts its trips three days from today.
    func day(_ offset: Int, firstOffset: Int = 3) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/London")!
        let date = calendar.date(byAdding: .day, value: firstOffset + offset, to: Date())!
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
    }

    /// `within` is how long the New List button may take to appear.
    @MainActor
    func createList(_ name: String, in app: XCUIApplication, within: TimeInterval = 10) {
        let newList = app.buttons["new-list"].firstMatch
        XCTAssertTrue(newList.waitForExistence(timeout: within))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        app.buttons["create-list"].tapWhenStill()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5), "Creating \(name) opens it")
    }
}

/// Stops at the first failure. The screenshots and waiting of most classes; `capture` is here and not on
/// `XCTestCase`, where it would clash with the class `android/tools/capture_ios_analytics.sh` adds to this target.
/// A class whose `waitUntil` waits longer, or looks less often, says so here.
class UITestCase: XCTestCase {
    var waitTimeout: TimeInterval { 5 }
    var waitPoll: TimeInterval { 0.1 }

    override func setUpWithError() throws { continueAfterFailure = false }

    /// Keeps a screenshot of the app with the test's results.
    @MainActor
    func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    @MainActor
    func capture(_ name: String, _ app: XCUIApplication) { capture(name, app: app) }

    @MainActor
    func waitUntil(timeout: TimeInterval? = nil, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout ?? waitTimeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(waitPoll))
        }
        return condition()
    }
}

/// Starts each test with the phone upright: a simulator left in landscape puts the keyboard over the fields tests type into.
class PortraitUITestCase: UITestCase {
    override func setUpWithError() throws {
        try super.setUpWithError()
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }
}

/// A list's items, for the classes that add and tick them.
class ItemListUITestCase: PortraitUITestCase {
    @MainActor
    func addItem(_ name: String, in app: XCUIApplication) {
        let field = app.textFields["add-item"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("\(name)\n")
        XCTAssertTrue(checkbox(for: name, in: app).waitForExistence(timeout: 5), "\(name) was added")
    }

    @MainActor
    func checkbox(for itemName: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "identifier == %@ AND label == %@",
                                         "item-toggle-\(itemName)", itemName)).element
    }

    @MainActor
    func closeDetails(in app: XCUIApplication) {
        app.barButton("Done", in: app.navigationBars["Item Details"]).tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
    }
}

extension XCUIElement {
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
