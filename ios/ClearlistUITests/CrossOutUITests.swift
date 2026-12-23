import XCTest

/// Crossing out an item (holiday plan M2): the row's double tap (Settings ▸ Lists ▸ Cross Out With),
/// the long-press menu, and what the cross-out does to counts and the Collected section.
final class CrossOutUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    @MainActor
    func testDoubleTapCrossesOutAndRestoresAnItem() {
        let app = launch(gesture: "doubleTap")
        createList("UI Cross Out \(UUID().uuidString.prefix(6))", in: app)
        addItem("Milk", in: app)
        addItem("Bread", in: app)
        app.closeKeyboard()

        let milk = app.buttons["Milk, details"]
        XCTAssertTrue(milk.waitForExistence(timeout: 5))
        milk.tap()
        milk.tap()
        XCTAssertFalse(app.navigationBars["Item Details"].exists, "A double tap doesn't open the item")
        XCTAssertTrue(waitUntil { (milk.value as? String) == "Crossed out" }, "A double tap crosses Milk out")
        XCTAssertFalse(app.buttons["Show collected items"].exists, "A crossed-out item isn't collected")

        milk.press(forDuration: 1.0)
        let restore = app.buttons["Restore"]
        XCTAssertTrue(restore.waitForExistence(timeout: 5), "The context menu offers Restore")
        restore.tap()
        XCTAssertTrue(waitUntil { ((milk.value as? String) ?? "") == "" }, "Restore clears the cross-out")

        // A single tap still opens the item, after the double-tap window.
        openDetails("Bread", in: app)
        closeDetails(in: app)

        // The checkbox is a child control: instant, and unaffected by the gesture.
        let box = checkbox(for: "Milk", in: app)
        box.tap()
        XCTAssertTrue(app.buttons["Show collected items"].waitForExistence(timeout: 5), "The checkbox still collects")
        XCTAssertTrue(waitUntil { !box.exists }, "Milk moves into Collected")
    }

    @MainActor
    func testLongPressMenuCrossesOutWithInstantTaps() {
        let app = launch(gesture: "longPress")
        createList("UI Cross Out \(UUID().uuidString.prefix(6))", in: app)
        addItem("Milk", in: app)
        addItem("Bread", in: app)
        app.closeKeyboard()

        let milk = app.buttons["Milk, details"]
        XCTAssertTrue(milk.waitForExistence(timeout: 5))
        milk.press(forDuration: 1.0)
        let crossOut = app.buttons["Cross Out"]
        XCTAssertTrue(crossOut.waitForExistence(timeout: 5), "The context menu offers Cross Out")
        crossOut.tap()
        XCTAssertTrue(waitUntil { (milk.value as? String) == "Crossed out" })

        // The gate is widened to 2.5 s in this suite, so opening inside 1 s proves the tap isn't deferred.
        let bread = app.buttons["Bread, details"]
        bread.tap()
        XCTAssertTrue(app.navigationBars["Item Details"].waitForExistence(timeout: 1), "One tap opens the item at once")
        closeDetails(in: app)
        // Two separate taps open twice and never cross out.
        bread.tap()
        XCTAssertTrue(app.navigationBars["Item Details"].waitForExistence(timeout: 1))
        closeDetails(in: app)
        bread.tap()
        XCTAssertTrue(app.navigationBars["Item Details"].waitForExistence(timeout: 1))
        closeDetails(in: app)
        XCTAssertNotEqual(bread.value as? String, "Crossed out", "Taps never cross out in Long-Press Menu mode")
    }

    @MainActor
    func testSettingsOffersTheCrossOutGesture() {
        let app = launch(gesture: "doubleTap")
        let settings = app.buttons["Settings"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.tap()
        let picker = app.descendants(matching: .any)["cross-out-gesture"]
        var tries = 0
        while !picker.exists && tries < 8 { app.swipeUp(); tries += 1 }
        XCTAssertTrue(picker.exists, "Settings ▸ Lists has the Cross Out With picker")
        XCTAssertTrue(app.staticTexts["Cross Out With"].exists)
    }

    // MARK: Helpers

    @MainActor
    private func launch(gesture: String) -> XCUIApplication {
        let app = XCUIApplication()
        // XCUITest can't land two taps inside the real 300 ms window, so the gate waits 2.5 s here.
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-clearlist.defaultListType", "grocery", "-clearlist.crossOutGesture", gesture,
                               "-clearlist.uiTestTapWindow", "2.5"]
        app.launch()
        return app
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
    private func createList(_ name: String, in app: XCUIApplication) {
        let newList = app.buttons["new-list"].firstMatch
        XCTAssertTrue(newList.waitForExistence(timeout: 10))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        app.buttons["create-list"].tapWhenStill()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5), "Creating \(name) opens it")
    }

    @MainActor
    private func addItem(_ name: String, in app: XCUIApplication) {
        let field = app.textFields["add-item"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText("\(name)\n")
        XCTAssertTrue(checkbox(for: name, in: app).waitForExistence(timeout: 5), "\(name) was added")
    }

    @MainActor
    private func openDetails(_ name: String, in app: XCUIApplication) {
        let row = app.buttons["\(name), details"]
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        row.tap()
        XCTAssertTrue(app.navigationBars["Item Details"].waitForExistence(timeout: 5), "A single tap opens \(name)")
    }

    @MainActor
    private func closeDetails(in app: XCUIApplication) {
        app.barButton("Done", in: app.navigationBars["Item Details"]).tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
    }

    @MainActor
    private func checkbox(for itemName: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "identifier == %@ AND label == %@",
                                         "item-toggle-\(itemName)", itemName)).element
    }
}
