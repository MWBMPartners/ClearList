import XCTest

/// Projects (ClearList V2 A5): create one from Groups, add a task, see progress change, link a list.
final class ProjectUITests: XCTestCase {
    override func setUpWithError() throws { continueAfterFailure = false }

    @MainActor
    private func capture(_ name: String, _ app: XCUIApplication) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    @MainActor
    private func launch(_ extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.defaultListType", "grocery",
                               "-clearlist.v2.shell", "YES", "-clearlist.v2.startScreen", "home"] + extra
        app.launch()
        return app
    }

    @MainActor
    func testCreateAProjectAddATaskSeeProgressAndLinkAList() {
        let app = launch()
        let groups = app.buttons["Folders"].firstMatch
        XCTAssertTrue(groups.waitForExistence(timeout: 20))
        groups.tap()
        let new = app.buttons.matching(NSPredicate(format: "label == %@", "New Project")).firstMatch
        XCTAssertTrue(new.waitForExistence(timeout: 5))
        new.tap()

        let name = "Supper \(UUID().uuidString.prefix(4))"
        let field = app.textFields["project-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        app.buttons["project-save"].firstMatch.tapWhenStill()

        let progress = app.descendants(matching: .any)["project-progress"].firstMatch
        XCTAssertTrue(progress.waitForExistence(timeout: 10), "The new project opens on its page")
        XCTAssertEqual(progress.label, "Progress, 0 of 0 done")

        let quickAdd = app.textFields.matching(NSPredicate(format: "label == %@", "Quick add to \(name)")).firstMatch
        app.reveal(quickAdd)
        quickAdd.tap()
        quickAdd.typeText("Buy flowers\n")
        // The row is a button too ("Buy flowers, details"); the checkbox inside it reads the name alone.
        let toggle = app.buttons.matching(NSPredicate(format: "identifier == %@ AND label == %@", "item-toggle-Buy flowers", "Buy flowers")).firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 5))
        XCTAssertEqual(progress.label, "Progress, 0 of 1 done")
        capture("Project with a task", app)

        app.reveal(toggle)
        toggle.tap()
        let done = expectation(for: NSPredicate(format: "label == %@", "Progress, 1 of 1 done"), evaluatedWith: progress)
        wait(for: [done], timeout: 5)

        let link = app.buttons["project-add-link"].firstMatch
        app.reveal(link)
        link.tap()
        let groceries = app.buttons["project-link-list-Groceries"].firstMatch
        XCTAssertTrue(groceries.waitForExistence(timeout: 5))
        groceries.tap()
        let linked = app.buttons["project-link-Groceries"].firstMatch
        XCTAssertTrue(linked.waitForExistence(timeout: 5), "The linked list shows on the project")
        app.reveal(linked)
        capture("Project with a link", app)
        app.terminate()

        for style in ["native", "ledger", "tint", "soft", "compact"] {
            let styled = launch(["-ClearlistStyle", style])
            let tab = styled.buttons["Folders"].firstMatch
            XCTAssertTrue(tab.waitForExistence(timeout: 20), style)
            tab.tap()
            let row = styled.descendants(matching: .any)["groups-project-\(name)"].firstMatch
            XCTAssertTrue(row.waitForExistence(timeout: 5), "\(style): the project is on Folders")
            XCTAssertTrue(styled.buttons["New Project"].firstMatch.exists, "\(style): a project can be made from Folders")
            styled.reveal(row)
            row.tap()
            XCTAssertTrue(styled.descendants(matching: .any)["project-progress"].firstMatch.waitForExistence(timeout: 10), style)
            capture("Project in \(style)", styled)
            styled.terminate()
        }
    }
}
