import XCTest

/// Ask's field and Review Project (ClearList V2 G4, G5), against the DEBUG stand-in for the server: nothing is sent.
final class DinnerReviewUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    @MainActor
    private func launch() -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.v2.shell", "YES",
                               "-clearlist.v2.startScreen", "home", "-clearlist.uiTestAsk", "YES"]
        app.launch()
        return app
    }

    @MainActor
    private func capture(_ name: String, _ app: XCUIApplication) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor
    private func press(_ identifier: String, _ app: XCUIApplication) {
        let button = app.buttons[identifier].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 10), identifier)
        for _ in 0..<6 where !button.isHittable { app.swipeUp() }
        button.tap()
    }

    @MainActor
    func testADinnerPartyIsReviewedByHandAndAskOpensWithItChosen() {
        let app = launch()
        let name = "Supper \(UUID().uuidString.prefix(4))"
        let groups = app.buttons["Folders"].firstMatch
        XCTAssertTrue(groups.waitForExistence(timeout: 20))
        groups.tap()
        let new = app.buttons.matching(NSPredicate(format: "label == %@", "New Project")).firstMatch
        XCTAssertTrue(new.waitForExistence(timeout: 5))
        new.tap()
        let field = app.textFields["project-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 10))
        field.tap()
        field.typeText(name)
        press("project-type", app)
        app.buttons["Dinner party"].firstMatch.tapWhenStill()
        press("project-save", app)

        press("project-review", app)
        XCTAssertTrue(app.textFields["dinner-title"].waitForExistence(timeout: 10))
        capture("Review project, empty", app)
        press("dinner-add-dish", app)
        let dish = app.descendants(matching: .any).matching(NSPredicate(format: "placeholderValue == %@", "Dish")).firstMatch
        XCTAssertTrue(dish.waitForExistence(timeout: 5))
        dish.tap()
        dish.typeText("Soup")
        capture("Review project, a dish", app)
        press("dinner-save", app)

        XCTAssertTrue(app.buttons["project-more"].waitForExistence(timeout: 10))
        press("project-more", app)
        press("project-ask", app)
        XCTAssertTrue(app.buttons["ask-continue"].waitForExistence(timeout: 10), "The agreement comes first")
        XCTAssertFalse(app.buttons["ask-suggestion-0"].exists)
        press("ask-continue", app)
        XCTAssertTrue(app.buttons["ask-suggestion-0"].waitForExistence(timeout: 10))
        capture("Ask, opened on the dinner", app)
        press("ask-suggestion-0", app)
        press("ask-compose-continue", app)
        XCTAssertTrue(app.buttons["ask-send"].waitForExistence(timeout: 10), "What would go is shown before it goes")
        capture("Ask, what will be sent", app)
    }
}
