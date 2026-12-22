import XCTest

/// Recipes and the week's meals (ClearList V2 Phase 6): type a recipe in, scale it, plan it, make its shopping list.
final class RecipeUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    @MainActor
    private func capture(_ name: String, _ app: XCUIApplication) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor
    private func launch(_ extra: [String]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.defaultListType", "grocery",
                               "-clearlist.v2.shell", "YES", "-clearlist.v2.startScreen", "lists"] + extra
        app.launch()
        return app
    }

    @MainActor
    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    @MainActor
    private func tap(_ app: XCUIApplication, _ id: String, file: StaticString = #filePath, line: UInt = #line) {
        let target = element(app, id)
        if !target.waitForExistence(timeout: 5) || !target.isHittable { app.reveal(target, file: file, line: line) }
        target.tap()
    }

    @MainActor
    private func type(_ app: XCUIApplication, _ id: String, _ text: String) {
        tap(app, id)
        app.typeText(text)
    }

    @MainActor
    private func openLibrary(_ app: XCUIApplication) {
        let button = app.buttons["recipes-button"].firstMatch
        XCTAssertTrue(button.waitForExistence(timeout: 20))
        button.tap()
        XCTAssertTrue(element(app, "recipes-add").waitForExistence(timeout: 5))
    }

    /// Types a recipe in; its page is then open.
    @MainActor
    private func makeRecipe(_ app: XCUIApplication, _ name: String) {
        tap(app, "recipes-add")
        tap(app, "recipes-add-hand")
        type(app, "recipe-form-title", name)
        type(app, "recipe-form-servings", "2")
        type(app, "recipe-form-ingredient-1", "200 g spaghetti")
        tap(app, "recipe-form-add-ingredient")
        type(app, "recipe-form-ingredient-2", "2 eggs")
        type(app, "recipe-form-step-1", "Boil the pasta for 10 minutes")
        tap(app, "recipe-form-save")
        XCTAssertTrue(element(app, "recipe-title").waitForExistence(timeout: 10), "The saved recipe opens")
    }

    @MainActor
    private func addToPlan(_ app: XCUIApplication) {
        tap(app, "recipe-add-to-plan")
        let add = app.buttons["meal-add-save"].firstMatch
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        add.tap()
        XCTAssertTrue(add.waitForNonExistence(timeout: 5))
    }

    @MainActor
    private func openPlan(_ app: XCUIApplication) {
        app.navigationBars.buttons.element(boundBy: 0).tap()
        let plan = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "recipes-plan-")).firstMatch
        XCTAssertTrue(plan.waitForExistence(timeout: 5))
        plan.tap()
        XCTAssertTrue(element(app, "plan-week").waitForExistence(timeout: 10))
    }

    /// G3: a recipe planned this week has no price without a receipt, and the week's shopping list still ticks every line.
    @MainActor
    func testNoReceiptMeansNoEstimateAndNoLineIsUnticked() {
        let app = launch([])
        openLibrary(app)
        makeRecipe(app, "Estimate \(UUID().uuidString.prefix(4))")
        XCTAssertFalse(element(app, "kitchen-estimate").exists, "No price is made up")
        addToPlan(app)
        openPlan(app)
        tap(app, "plan-shopping")
        let apply = app.buttons["shopping-apply"].firstMatch
        XCTAssertTrue(apply.waitForExistence(timeout: 10))
        XCTAssertTrue(element(app, "shopping-row-spaghetti").isSelected, "A hint never unticks a line")
        capture("g3-shopping", app)
    }

    @MainActor
    private func createScalePlanAndShop(style: String) {
        let app = launch(["-ClearlistStyle", style])
        openLibrary(app)
        let name = "Carbonara \(UUID().uuidString.prefix(4))"
        makeRecipe(app, name)

        let first = element(app, "recipe-ingredient-1")
        app.reveal(first)
        XCTAssertEqual(first.label, "200 g spaghetti")
        let more = app.buttons["recipe-servings-Increment"].firstMatch
        app.reveal(more, above: true)
        more.tap()
        more.tap()
        app.reveal(first)
        XCTAssertEqual(first.label, "400 g spaghetti", "Twice the servings, twice the spaghetti")
        capture("\(style): scaled recipe", app)

        app.reveal(element(app, "recipe-add-to-plan"), above: true)
        addToPlan(app)
        openPlan(app)
        let meal = element(app, "plan-meal-\(name)")
        app.reveal(meal)
        capture("\(style): week plan", app)

        tap(app, "plan-shopping")
        let apply = app.buttons["shopping-apply"].firstMatch
        XCTAssertTrue(apply.waitForExistence(timeout: 5))
        XCTAssertTrue(element(app, "shopping-list").waitForExistence(timeout: 5))
        capture("\(style): shopping proposal", app)
        XCTAssertTrue(apply.isEnabled)
        apply.tap()
        XCTAssertTrue(apply.waitForNonExistence(timeout: 5))
        let list = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "plan-shopping-list-")).firstMatch
        app.reveal(list)
        XCTAssertTrue(list.exists, "The plan links its shopping list")
        capture("\(style): plan with its list", app)
    }

    @MainActor
    func testCreateScalePlanAndShopInNative() { createScalePlanAndShop(style: "native") }

    @MainActor
    func testCreateScalePlanAndShopInSoft() { createScalePlanAndShop(style: "soft") }

    /// The library, a recipe and the week in every style, in dark mode and at the largest text size, for reading by eye.
    @MainActor
    func testScreenshotsInEveryStyleDarkAndLargestText() {
        let name = "Lentil soup \(UUID().uuidString.prefix(4))"
        let setUp = launch(["-ClearlistStyle", "native"])
        openLibrary(setUp)
        makeRecipe(setUp, name)
        addToPlan(setUp)
        setUp.terminate()

        let largest = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
        let looks: [(String, [String])] = [
            ("native", ["-ClearlistStyle", "native"]), ("ledger", ["-ClearlistStyle", "ledger"]), ("tint", ["-ClearlistStyle", "tint"]),
            ("soft", ["-ClearlistStyle", "soft"]), ("compact", ["-ClearlistStyle", "compact"]),
            ("dark", ["-ClearlistStyle", "tint", "-clearlist.colorScheme", "dark"]),
            ("largest", ["-ClearlistStyle", "soft"] + largest),
        ]
        for (look, arguments) in looks {
            let app = launch(arguments)
            openLibrary(app)
            capture("\(look): library", app)
            let row = element(app, "recipe-row-\(name)")
            app.reveal(row)
            // Near its top: in a long library the last rows reach under the floating search field.
            row.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.15)).tap()
            XCTAssertTrue(element(app, "recipe-title").waitForExistence(timeout: 10), look)
            capture("\(look): recipe", app)
            app.swipeUp()
            capture("\(look): recipe, lower", app)
            app.navigationBars.buttons.element(boundBy: 0).tap()
            let plan = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "recipes-plan-")).firstMatch
            app.reveal(plan, above: true)
            plan.tap()
            XCTAssertTrue(element(app, "plan-week").waitForExistence(timeout: 10), look)
            capture("\(look): week", app)
            app.terminate()
        }
    }
}
