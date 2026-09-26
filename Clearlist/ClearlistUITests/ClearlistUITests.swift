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

        let card = app.buttons["list-\(listName)"]
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        capture("Created list on home", app: app)
        card.tap()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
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
    private func checkbox(for itemName: String, in app: XCUIApplication) -> XCUIElement {
        // SwiftUI also exposes the containing detail button with the child's
        // identifier. Match the checkbox's own semantic label, which stays
        // distinct from the row's combined name/category/timestamp label.
        app.buttons.matching(NSPredicate(
            format: "identifier == %@ AND (label == %@ OR label == %@)",
            "item-toggle-\(itemName)", "Collected", "Not collected"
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
