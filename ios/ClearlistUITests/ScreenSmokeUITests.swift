import XCTest

/// Smoke tests for screens little else exercises: Household, Loyalty Cards, Store Locations, Export, Combined
/// shopping, the list scanner's source sheet and the Currency picker. Each opens the screen the way a person
/// does and does its one main thing. Nothing here asks for a system permission (no camera, location or photos).
final class ScreenSmokeUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // MARK: Household

    @MainActor
    func testHouseholdAddsAndRemovesAMember() {
        let app = launch()
        openSettingsRow("Household", in: app)
        XCTAssertTrue(app.navigationBars["Household"].waitForExistence(timeout: 10))

        let name = "Pat\(UUID().uuidString.prefix(5))"
        app.buttons["Add Member"].tap()
        let field = app.textFields["Member name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        app.buttons["Add"].tapWhenStill()
        let member = app.staticTexts[name]
        XCTAssertTrue(member.waitForExistence(timeout: 5), "The new member is listed")
        XCTAssertTrue(app.staticTexts["You"].exists, "The current user is listed too")

        revealSwipeAction(on: member, in: app)
        // The app saves by itself a few seconds after a change; that used to rebuild the new row and close it.
        XCTAssertFalse(app.buttons["Delete"].firstMatch.waitForNonExistence(timeout: 4), "The row stays open")
        app.buttons["Delete"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["They'll be removed from your household. This can't be undone."].waitForExistence(timeout: 5),
                      "Deleting asks first")
        confirmDelete(in: app)
        XCTAssertTrue(member.waitForNonExistence(timeout: 5), "The member is gone")
    }

    // MARK: Loyalty cards

    @MainActor
    func testLoyaltyCardIsAddedOpenedAndDeleted() {
        let app = launch()
        openSettingsRow("Loyalty Cards", in: app)
        XCTAssertTrue(app.navigationBars["Loyalty Cards"].waitForExistence(timeout: 10))

        let cardName = "Tesco Clubcard"
        app.buttons["Add Card"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Add Loyalty Card"].waitForExistence(timeout: 5))
        let save = app.buttons["Save"]
        XCTAssertFalse(save.isEnabled, "A card needs a name and a store")
        let template = app.buttons.matching(NSPredicate(format: "label ENDSWITH %@", cardName)).firstMatch
        XCTAssertTrue(app.waitUntilSettledInView(template), "The UK templates are offered")
        // On its name: the plain button's empty middle doesn't take a tap.
        template.coordinate(withNormalizedOffset: CGVector(dx: 0.25, dy: 0.5)).tap()
        let filled = NSPredicate(format: "isEnabled == true")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: filled, object: save)], timeout: 5), .completed,
                       "A template fills the name and the store")
        // A name of its own, so a card an earlier run left on this device isn't taken for this one.
        let nameField = app.textFields["Card Name"]
        XCTAssertEqual(nameField.value as? String, cardName, "The template names the card")
        let suffix = " \(UUID().uuidString.prefix(5))"
        nameField.coordinate(withNormalizedOffset: CGVector(dx: 0.95, dy: 0.5)).tap()
        nameField.typeText(suffix)
        XCTAssertEqual(nameField.value as? String, cardName + suffix)
        save.tapWhenStill()

        let card = app.staticTexts[cardName + suffix]
        XCTAssertTrue(card.waitForExistence(timeout: 5), "The card is listed")
        card.tap()
        XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 5), "Tapping a card opens it")
        app.buttons["Done"].tap()
        XCTAssertTrue(card.waitForExistence(timeout: 5))

        revealSwipeAction(on: card, in: app)
        app.buttons["Delete"].firstMatch.tap()
        XCTAssertTrue(app.staticTexts["The card number and points settings will be removed. This can't be undone."]
            .waitForExistence(timeout: 5), "Deleting asks first")
        confirmDelete(in: app)
        XCTAssertTrue(card.waitForNonExistence(timeout: 5), "The card is gone")
    }

    // MARK: Store locations

    @MainActor
    func testStoreLocationsExplainsLocationAndOffersAnAddAlert() {
        let app = launch()
        openSettingsRow("Store Locations", in: app)
        XCTAssertTrue(app.navigationBars["Store Locations"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["No Saved Stores"].waitForExistence(timeout: 5), "No stores are saved yet")
        // Not asking for access: the Enable Location button would raise the system prompt.
        XCTAssertTrue(app.buttons["Enable Location"].exists || app.buttons["Turn On Arrival Alerts"].exists
                      || app.staticTexts["Arrival Alerts Off"].exists || app.staticTexts["Location Access Required"].exists
                      || app.staticTexts["No Saved Stores"].exists)

        let plus = barButton("Add Store", in: "Store Locations", app)
        XCTAssertTrue(plus.waitForExistence(timeout: 5), "The bar has a plus that adds a store")
        plus.tap()
        // Either the add alert (access not refused) or the "Location Unavailable" explanation (refused).
        let alert = app.alerts.firstMatch
        XCTAssertTrue(alert.waitForExistence(timeout: 5), "The plus answers with an alert")
        if alert.label == "Add Store" {
            XCTAssertTrue(alert.textFields["Store name"].exists)
            XCTAssertTrue(alert.buttons["Use Current Location"].exists)
            alert.buttons["Cancel"].tap()
        } else {
            XCTAssertEqual(alert.label, "Location Unavailable")
            alert.buttons["OK"].tap()
        }
        XCTAssertTrue(alert.waitForNonExistence(timeout: 5))
    }

    // MARK: Export

    @MainActor
    func testExportSheetOffersThreeCSVsAndCloses() {
        let app = launch(seedReceipts: true)
        openSettingsRow("Export Spending", in: app)
        let bar = app.navigationBars["Export Spending"]
        XCTAssertTrue(bar.waitForExistence(timeout: 10), "The Export sheet opens")
        XCTAssertTrue(app.staticTexts["Date Range"].exists)
        for title in ["All Receipts", "Monthly Summary", "Item Prices"] {
            XCTAssertTrue(app.buttons.containing(.staticText, identifier: title).firstMatch.exists, title)
        }
        // Done dismisses it.
        barButton("Done", in: "Export Spending", app).tap()
        XCTAssertTrue(bar.waitForNonExistence(timeout: 5), "Done dismisses the sheet")

        // A card prepares the file and hands it to the share sheet.
        openSettingsRow("Export Spending", in: app)
        XCTAssertTrue(bar.waitForExistence(timeout: 10))
        app.buttons.containing(.staticText, identifier: "Monthly Summary").firstMatch.tap()
        XCTAssertFalse(app.alerts["Couldn't Export Spending"].exists)
        let shareSheet = app.otherElements["ActivityListView"]
        XCTAssertTrue(shareSheet.waitForExistence(timeout: 15) || app.buttons["Copy"].waitForExistence(timeout: 5),
                      "The share sheet opens with the file")
    }

    // MARK: Combined shopping

    @MainActor
    func testCombinedShoppingAcrossTwoLists() {
        let app = launch()
        let suffix = UUID().uuidString.prefix(5)
        // Neutral names: a name that suggests a kind ("Party") can change the list's type.
        let first = "Alpha \(suffix)", second = "Bravo \(suffix)"
        createList(first, in: app)
        addItem("Milk", in: app)
        addItem("Eggs", in: app)
        app.closeKeyboard()
        app.backToLists()
        createList(second, in: app)
        addItem("Crisps", in: app)
        app.closeKeyboard()

        let start = app.buttons["Start Shopping"]
        XCTAssertTrue(start.waitForExistence(timeout: 5))
        start.tap()
        XCTAssertTrue(app.staticTexts["Current List"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Combine With"].exists, "The other grocery list is offered")
        // The sheet's row says whether it is selected; the card on Lists behind it doesn't.
        let row = app.buttons.matching(NSPredicate(format: "label CONTAINS %@ AND value == 'Not selected'", first)).firstMatch
        XCTAssertTrue(app.waitUntilSettledInView(row), "The other list is offered, not selected")
        row.coordinate(withNormalizedOffset: CGVector(dx: 0.25, dy: 0.5)).tap()
        let combined = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Start Combined'")).firstMatch
        XCTAssertTrue(combined.waitForExistence(timeout: 5), "Two lists make a combined trip")
        XCTAssertTrue(combined.label.contains("3 items"), combined.label)
        combined.tap()

        let close = app.buttons["Close Shopping Mode"]
        XCTAssertTrue(close.waitForExistence(timeout: 10), "Combined shopping opens")
        for item in ["Milk", "Eggs", "Crisps"] {
            XCTAssertTrue(app.staticTexts[item].waitForExistence(timeout: 5), "\(item) is in the combined trip")
        }
        XCTAssertTrue(app.staticTexts["0 of 3 items"].exists)
        // A shopping row is collected by dragging it right (past 80 pt); a held drag stops where the finger does.
        // A row with an emoji reads as its name twice (the row, and its name inside it): the first is the whole row.
        let milk = app.staticTexts["Milk"].firstMatch
        let from = milk.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
        from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 160, dy: 0)),
                   withVelocity: .slow, thenHoldForDuration: 0.3)
        XCTAssertTrue(app.staticTexts["1 of 3 items"].waitForExistence(timeout: 5), "Checking an item counts across both lists")
        close.tap()
        XCTAssertTrue(close.waitForNonExistence(timeout: 5))
    }

    // MARK: List scanner

    @MainActor
    func testScanSheetOffersACameraAndALibraryAndCancels() {
        let app = launch()
        createList("Scan \(UUID().uuidString.prefix(5))", in: app)
        let camera = app.buttons["Scan text with camera"]
        XCTAssertTrue(camera.waitForExistence(timeout: 5))
        camera.tap()
        XCTAssertTrue(app.navigationBars["Scan List"].waitForExistence(timeout: 5), "The scan sheet opens")
        XCTAssertTrue(app.staticTexts["Scan a List"].exists)
        // "Take a Photo" is left out where there is no camera (the simulator).
        XCTAssertTrue(app.buttons["Choose from Library"].exists)
        app.buttons["Cancel"].tap()
        XCTAssertTrue(app.navigationBars["Scan List"].waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.textFields["add-item"].exists, "Back on the list, nothing added")
    }

    // MARK: Currency

    @MainActor
    func testCurrencyPickerSearchesChoosesAndPutsGBPBack() {
        let app = launch()
        openSettingsRow("Currency", in: app)
        XCTAssertTrue(app.navigationBars["Currency"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.buttons["Euro, EUR"].waitForExistence(timeout: 5), "The common currencies come first")
        let pound = app.buttons["British Pound, GBP"]
        XCTAssertTrue(pound.waitForExistence(timeout: 5))
        XCTAssertTrue(pound.isSelected || (pound.value as? String) != nil)

        let search = app.searchFields["Search currencies"]
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("zzzz")
        XCTAssertTrue(app.staticTexts["No Results for “zzzz”"].waitForExistence(timeout: 5) || app.staticTexts["No Results"].exists)
        app.buttons["Clear text"].tapWhenStill()
        search.typeText("Swiss")
        let franc = app.buttons["Swiss Franc, CHF"]
        XCTAssertTrue(franc.waitForExistence(timeout: 5), "Search finds a currency by name")
        XCTAssertFalse(app.buttons["Euro, EUR"].exists)
        franc.tapWhenStill()

        // Choosing pops back and shows the choice.
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'CHF'")).firstMatch
            .waitForExistence(timeout: 5), "Settings shows the chosen currency")
        // Put pounds back, so later runs start from the default.
        openSettingsRow("Currency", in: app)
        let gbp = app.buttons["British Pound, GBP"]
        XCTAssertTrue(gbp.waitForExistence(timeout: 10))
        gbp.tap()
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 10))
    }

    // MARK: Helpers

    @MainActor
    private func launch(seedReceipts: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-clearlist.defaultListType", "grocery"]
            + (seedReceipts ? ["-clearlist.uiTestSeedReceipts", "YES"] : [])
        app.launch()
        return app
    }

    /// Opens Settings, then the row whose label starts with `title`, brought on screen with held drags.
    /// A navigation bar's button by label. On the closed iPhone Duo the system stands a bar's buttons in a column down the
    /// side of the display, outside the bar, so when the bar has no such button the topmost one on screen is taken (a sheet's
    /// buttons are the last built).
    @MainActor
    private func barButton(_ label: String, in bar: String, _ app: XCUIApplication) -> XCUIElement {
        let inBar = app.navigationBars[bar].buttons[label]
        if inBar.waitForExistence(timeout: 5) { return inBar }
        return app.buttons.matching(NSPredicate(format: "label == %@", label)).allElementsBoundByIndex.last ?? inBar
    }

    @MainActor
    private func openSettingsRow(_ title: String, in app: XCUIApplication) {
        let settings = app.buttons["Settings"]
        if !app.navigationBars["Settings"].exists, settings.waitForExistence(timeout: 10) { settings.tap() }
        XCTAssertTrue(app.navigationBars["Settings"].waitForExistence(timeout: 10), "Settings opens")
        let row = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", title)).firstMatch
        app.reveal(row)
        row.coordinate(withNormalizedOffset: CGVector(dx: 0.25, dy: 0.5)).tap()
    }

    /// Slides a row left with a held drag, which stops where the finger does (a swipe flings past the buttons).
    @MainActor
    private func revealSwipeAction(on row: XCUIElement, in app: XCUIApplication) {
        let delete = app.buttons["Delete"].firstMatch
        for _ in 0..<3 where !delete.exists {
            let from = row.coordinate(withNormalizedOffset: CGVector(dx: 0.85, dy: 0.5))
            from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: -140, dy: 0)),
                       withVelocity: .slow, thenHoldForDuration: 0.4)
            _ = delete.waitForExistence(timeout: 2)
        }
        XCTAssertTrue(delete.exists, "Sliding the row shows Delete")
    }

    /// The destructive button of the confirmation dialog that follows a swipe's Delete.
    @MainActor
    private func confirmDelete(in app: XCUIApplication) {
        let deletes = app.buttons.matching(NSPredicate(format: "label == 'Delete'"))
        XCTAssertTrue(deletes.firstMatch.waitForExistence(timeout: 5))
        deletes.element(boundBy: deletes.count - 1).tap()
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
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "identifier == %@", "item-toggle-\(name)")).firstMatch
            .waitForExistence(timeout: 5), "\(name) was added")
    }
}
