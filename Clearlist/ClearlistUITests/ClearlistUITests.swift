import XCTest

final class ClearlistUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    @MainActor
    func testWelcomeScreenShowsLocalUseOption() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "NO"]
        app.launch()
        let skip = app.buttons["Continue without signing in"]
        XCTAssertTrue(skip.waitForExistence(timeout: 10))
        capture("Welcome", app: app)
        XCTAssertTrue(skip.isHittable)
    }

    @MainActor
    func testCreateCollectAndPersistShoppingList() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
        app.launch()
        let listName = "UI Shopping \(UUID().uuidString.prefix(8))"
        let newList = app.buttons["new-list"]
        XCTAssertTrue(newList.waitForExistence(timeout: 10))
        let photosPrompt = XCUIApplication(bundleIdentifier: "com.apple.springboard")
            .alerts.matching(NSPredicate(format: "label CONTAINS[c] %@", "Photo Library")).firstMatch
        XCTAssertFalse(photosPrompt.waitForExistence(timeout: 2), "Photo access should require an explicit opt-in")
        newList.tap()
        let nameField = app.textFields["new-list-name"]
        XCTAssertTrue(nameField.waitForExistence(timeout: 5))
        nameField.tap()
        nameField.typeText(listName)
        app.buttons["create-list"].tap()

        // Creating a list opens it.
        let card = app.buttons["list-\(listName)"]
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        capture("Created list opens", app: app)
        addItem.tap()
        addItem.typeText("Milk\n")
        addItem.tap()
        addItem.typeText("Bread\n")
        let milk = checkbox(for: "Milk", in: app)
        XCTAssertTrue(milk.waitForExistence(timeout: 5))
        milk.tap()

        let collected = app.buttons["Show collected items"]
        XCTAssertTrue(collected.waitForExistence(timeout: 5))
        XCTAssertEqual(collected.value as? String, "1 collected")
        let bread = checkbox(for: "Bread", in: app)
        XCTAssertTrue(bread.exists)
        XCTAssertEqual(bread.value as? String, "Not collected")
        capture("List with one collected item", app: app)

        app.buttons["Start Shopping"].tap()
        let startSolo = app.buttons["start-shopping-solo"]
        XCTAssertTrue(startSolo.waitForExistence(timeout: 5))
        startSolo.tap()
        let closeShopping = app.buttons["Close Shopping Mode"]
        XCTAssertTrue(closeShopping.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["1 of 2 items"].exists)
        capture("Shopping mode", app: app)
        closeShopping.tap()
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(card.waitForExistence(timeout: 5))

        // Background first, then relaunch the same persistent store.
        XCUIDevice.shared.press(.home)
        app.terminate()
        app.launch()
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        card.tap()
        XCTAssertTrue(collected.waitForExistence(timeout: 5))
        XCTAssertEqual(collected.value as? String, "1 collected")
        collected.tap()
        XCTAssertTrue(milk.waitForExistence(timeout: 5))
        XCTAssertEqual(milk.value as? String, "Collected")
        XCTAssertEqual(bread.value as? String, "Not collected")
        capture("Persisted list after relaunch", app: app)
    }

    @MainActor
    func testRepeatedListOpeningSharingPromptAndItemEditing() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let listName = "Repeated Open \(UUID().uuidString.prefix(8))"
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText(listName)
        app.buttons["create-list"].tap()
        let card = app.buttons["list-\(listName)"]
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()

        for index in 1...3 {
            XCTAssertTrue(card.waitForExistence(timeout: 5))
            card.tap()
            let addItem = app.textFields["add-item"]
            XCTAssertTrue(addItem.waitForExistence(timeout: 5))
            let itemName = "Cycle \(index)"
            addItem.tap()
            addItem.typeText(itemName + "\n")

            app.buttons["Share list"].tap()
            XCTAssertTrue(app.staticTexts["Sign in to share lists"].waitForExistence(timeout: 5))
            app.navigationBars["Share List"].buttons["Done"].tap()
            XCTAssertTrue(addItem.waitForExistence(timeout: 5))

            let rowName = app.staticTexts[itemName].firstMatch
            XCTAssertTrue(rowName.waitForExistence(timeout: 5))
            rowName.tap()
            let itemField = app.textFields["Item name"]
            XCTAssertTrue(itemField.waitForExistence(timeout: 5))
            itemField.tap()
            itemField.press(forDuration: 1.1)
            // A tap can place the caret inside the name. Select the entire
            // field through the system editing menu before replacing it.
            let selectAll = app.descendants(matching: .any).matching(NSPredicate(
                format: "label == %@ AND (elementType == %d OR elementType == %d)",
                "Select All", XCUIElement.ElementType.button.rawValue, XCUIElement.ElementType.menuItem.rawValue
            )).firstMatch
            XCTAssertTrue(selectAll.waitForExistence(timeout: 5))
            selectAll.tap()
            itemField.typeText(itemName + " updated")
            XCTAssertEqual(itemField.value as? String, itemName + " updated")
            itemField.typeText("\n")
            app.navigationBars["Item Details"].buttons["Done"].tap()
            XCTAssertTrue(app.staticTexts[itemName + " updated"].firstMatch.waitForExistence(timeout: 5))
            app.navigationBars.buttons.element(boundBy: 0).tap()
        }
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        XCUIDevice.shared.press(.home)
        app.terminate()
        app.launch()
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        card.tap()
        for index in 1...3 {
            XCTAssertTrue(app.staticTexts["Cycle \(index) updated"].firstMatch.waitForExistence(timeout: 5))
        }
    }

    /// Runs unchanged on iPhone and iPad destinations. Accessibility text and
    /// dark appearance must leave the primary sheet actions reachable.
    @MainActor
    func testLargeTextDarkModeCreationAndSettingsRemainUsable() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.colorScheme", "dark",
                               "-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        app.launch()
        let newList = app.buttons["new-list"]
        XCTAssertTrue(newList.waitForExistence(timeout: 10))
        XCTAssertTrue(newList.isHittable)
        newList.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        XCTAssertTrue(name.isHittable)
        let title = "Large Text \(UUID().uuidString.prefix(6))"
        name.tap()
        name.typeText(title)
        let create = app.buttons["create-list"]
        XCTAssertTrue(create.exists)
        XCTAssertTrue(create.isHittable, "Create must remain reachable with the keyboard and accessibility text")
        capture("Dark mode accessibility text create sheet", app: app)
        create.tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()
        let created = app.buttons["list-\(title)"]
        XCTAssertTrue(created.waitForExistence(timeout: 5))
        XCTAssertTrue(created.isHittable)
        let settings = app.buttons["Settings"]
        XCTAssertTrue(settings.isHittable)
        settings.tap()
        let done = app.buttons["Done"]
        XCTAssertTrue(done.waitForExistence(timeout: 5))
        XCTAssertTrue(done.isHittable)
        // Confirm the opt-in row remains accessible after scrolling at the
        // largest text size; do not enable it or trigger system photo access.
        let photoOptIn = app.switches["auto-detect-receipts"]
        for _ in 0..<8 where !photoOptIn.isHittable { app.swipeUp() }
        XCTAssertTrue(photoOptIn.exists)
        XCTAssertTrue(photoOptIn.isHittable)
        XCTAssertEqual(photoOptIn.value as? String, "0")
        capture("Dark mode accessibility text settings", app: app)
        done.tap()
        XCTAssertTrue(created.waitForExistence(timeout: 5))
    }

    @MainActor
    func testArchivedListOpensReadOnlyThenRestoresAndDeletes() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let listName = "Archived \(UUID().uuidString.prefix(8))"
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText(listName)
        app.buttons["create-list"].tap()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        addItem.typeText("Milk\n")
        XCTAssertTrue(checkbox(for: "Milk", in: app).waitForExistence(timeout: 5))
        app.navigationBars.buttons.element(boundBy: 0).tap()

        let card = app.buttons["list-\(listName)"]
        let row = app.buttons["archived-\(listName)"]
        let milk = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Milk")).firstMatch
        // Restore first, then archive again and delete; both return to the archive.
        for action in ["Restore", "Delete"] {
            XCTAssertTrue(card.waitForExistence(timeout: 5))
            card.press(forDuration: 1.2)
            let archive = app.buttons["Archive"].firstMatch
            XCTAssertTrue(archive.waitForExistence(timeout: 5))
            archive.tap()
            let reason = app.buttons["Seasonal"].firstMatch
            XCTAssertTrue(reason.waitForExistence(timeout: 5))
            reason.tap()
            XCTAssertTrue(card.waitForNonExistence(timeout: 5))

            let archiveButton = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Archived lists")).firstMatch
            XCTAssertTrue(archiveButton.waitForExistence(timeout: 5))
            archiveButton.tap()
            XCTAssertTrue(row.waitForExistence(timeout: 5))
            row.tap()

            // Read-only: the item is listed with its state, with no way to edit it.
            XCTAssertTrue(milk.waitForExistence(timeout: 5))
            XCTAssertEqual(milk.value as? String, "Not collected")
            XCTAssertFalse(app.textFields["add-item"].exists)
            XCTAssertFalse(checkbox(for: "Milk", in: app).exists)
            capture("Archived list read-only before \(action)", app: app)

            app.navigationBars.buttons[action].tap()
            if action == "Delete" {
                let confirm = app.buttons["Delete Permanently"]
                XCTAssertTrue(confirm.waitForExistence(timeout: 5))
                confirm.tap()
            }
            XCTAssertTrue(app.navigationBars["Archive"].waitForExistence(timeout: 5))
            XCTAssertTrue(row.waitForNonExistence(timeout: 5))
            app.buttons["Done"].tap()
        }
        XCTAssertFalse(card.waitForExistence(timeout: 2))
    }

    @MainActor
    private func checkbox(for itemName: String, in app: XCUIApplication) -> XCUIElement {
        // SwiftUI also exposes the containing detail button with the child's
        // identifier. Match the checkbox's own label (the item name alone),
        // which stays distinct from the row's combined name/category/timestamp label.
        app.buttons.matching(NSPredicate(
            format: "identifier == %@ AND label == %@",
            "item-toggle-\(itemName)", itemName
        )).element
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
