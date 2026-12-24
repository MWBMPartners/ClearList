import XCTest

/// F3 batch A on a fresh list (docs/plans/designs/F3-fewer-taps-everywhere.md §1, §3, §4, §17): Return in New List creates
/// the list with no tap on Create and opens it with the keyboard in its add bar, an amount typed with the name becomes
/// the item's quantity, and More ▸ Rename renames the list where it is.
final class FewerTapsUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    @MainActor
    func testReturnCreatesTheListATypedAmountIsTheQuantityAndMoreRenamesTheList() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
        app.launch()
        let newList = app.buttons["new-list"].firstMatch
        // The first launch after an install can sit on the welcome screen for a minute under load.
        XCTAssertTrue(newList.waitForExistence(timeout: 60))
        newList.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        let listName = "Return \(UUID().uuidString.prefix(6))"
        name.typeText(listName + "\n")
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5), "Return created the list and opened it")
        // §17: the new list's add bar has the keyboard, and stands above it and its suggestions, even with the empty
        // list's message above it on a short screen (the Duo closed).
        let focused = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hasKeyboardFocus == true"), object: addItem)
        XCTAssertEqual(XCTWaiter().wait(for: [focused], timeout: 5), .completed, "The new list's add bar has the keyboard")
        let clear = XCTNSPredicateExpectation(predicate: NSPredicate(format: "hittable == true"), object: addItem)
        XCTAssertEqual(XCTWaiter().wait(for: [clear], timeout: 5), .completed, "The add bar is above the keyboard (frame \(addItem.frame))")

        addItem.tap()
        addItem.typeText("2 milk\n")
        let milk = app.buttons.matching(NSPredicate(format: "identifier == %@", "item-toggle-milk")).firstMatch
        XCTAssertTrue(milk.waitForExistence(timeout: 8), "the item is named without its amount")
        XCTAssertTrue(app.staticTexts["2 each"].waitForExistence(timeout: 5), "the amount is the item's quantity")
        addItem.typeText("500g mince\n")
        XCTAssertTrue(app.buttons.matching(NSPredicate(format: "identifier == %@", "item-toggle-mince")).firstMatch
            .waitForExistence(timeout: 8))
        XCTAssertTrue(app.staticTexts["500 g"].waitForExistence(timeout: 5))
        app.closeKeyboard()

        let more = app.buttons["More options"].firstMatch
        XCTAssertTrue(app.waitUntilSettledInView(more), "The list's More button is on screen")
        more.tap()
        let rename = app.buttons["list-rename"].firstMatch
        XCTAssertTrue(rename.waitForExistence(timeout: 5), "More offers Rename")
        rename.tap()
        let alert = app.alerts["Rename List"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        let field = alert.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, listName, "the prompt starts from the list's name")
        field.tap()
        field.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: listName.count + 2))
        let renamed = "Renamed \(UUID().uuidString.prefix(6))"
        field.typeText(renamed)
        alert.buttons["Save"].tapWhenStill()
        // iOS 27: the first tap on a keyboard alert's button can be spent while the alert resettles; tap again if it stays.
        if alert.waitForNonExistence(timeout: 2) == false { alert.buttons["Save"].tap() }
        XCTAssertTrue(app.staticTexts[renamed].firstMatch.waitForExistence(timeout: 5), "the list took its new name")
    }
}
