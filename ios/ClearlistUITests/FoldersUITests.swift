import XCTest

/// Folders and how Lists keeps itself tidy (docs/groups/DESIGN.md D45–D49). `-clearlist.uiTestSeedLists YES` starts each
/// launch from the same eleven lists (`ServicesListSeed.swift`).
final class FoldersUITests: UITestCase {
    private let styles = ["native", "ledger", "tint", "soft", "compact"]

    @MainActor
    private func launch(_ extra: [String] = [], v2: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.defaultListType", "grocery",
                               "-clearlist.v2.shell", v2 ? "YES" : "NO", "-clearlist.v2.startScreen", "lists"] + extra
        app.launch()
        return app
    }

    private let seeded = ["-clearlist.uiTestSeedLists", "YES"]

    @MainActor
    private func type(_ name: String, into id: String, _ app: XCUIApplication) {
        let field = app.textFields[id].firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 10), id)
        field.tap()
        field.typeText(name)
    }

    /// Folders ▸ New Folder: ends on the folder's page.
    @MainActor
    private func makeFolder(_ name: String, _ app: XCUIApplication) {
        let tab = app.buttons["Folders"].firstMatch
        XCTAssertTrue(tab.waitForExistence(timeout: 30))
        tab.tap()
        app.buttons["groups-new"].firstMatch.tapWhenStill()
        type(name, into: "new-group-name", app)
        app.buttons["new-group-create"].firstMatch.tapWhenStill()
        XCTAssertTrue(element(app, "group-page").waitForExistence(timeout: 10), "The new folder opens")
    }

    /// The long-press menu's `title` on `row`.
    @MainActor
    private func choose(_ id: String, _ title: String, on row: XCUIElement, _ app: XCUIApplication) {
        XCTAssertTrue(row.waitForExistence(timeout: 10))
        app.waitForKeyboardToSettle()
        row.press(forDuration: 1.2)
        let button = app.menuButton(id, title: title)
        XCTAssertTrue(button.waitForExistence(timeout: 5), "\(title) is in the row's menu")
        button.tapWhenStill()
    }

    @MainActor
    private func openFolder(_ name: String, _ app: XCUIApplication) {
        app.buttons["Folders"].firstMatch.tap()
        let row = app.buttons["groups-row-\(name)"].firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 10), "\(name) is in Folders")
        app.reveal(row)
        row.tap()
        XCTAssertTrue(element(app, "group-page").waitForExistence(timeout: 10))
    }

    // MARK: Making and moving

    @MainActor
    func testAListMadeInAFolderIsOnlyInTheFolder() {
        let app = launch(seeded)
        makeFolder("House", app)
        app.buttons["group-new-list"].firstMatch.tap()
        type("Paint Shades", into: "new-list-name", app)
        app.buttons["create-list"].tapWhenStill()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 10), "The new list opens")
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(app.buttons["group-page-list-Paint Shades"].waitForExistence(timeout: 10), "The folder has it")
        capture("A folder with its list", app)

        app.buttons["Lists"].firstMatch.tap()
        XCTAssertTrue(app.buttons["list-Groceries"].firstMatch.waitForExistence(timeout: 10), "Lists has the other lists")
        XCTAssertFalse(app.buttons["list-Paint Shades"].exists, "but not one in a folder")
        XCTAssertFalse(app.staticTexts["House"].exists, "nor the folder")
        // Search looks everywhere.
        app.listRow("Paint Shades").tapToOpen()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 10), "Found by searching")
    }

    @MainActor
    func testAListMovesIntoANewFolderAndOutAgain() {
        let app = launch(seeded)
        let row = app.listRow("Groceries")
        choose("row-move", "Move to Folder…", on: row, app)
        app.buttons["move-new-folder"].firstMatch.tapWhenStill()
        type("Errands", into: "new-group-name", app)
        app.buttons["new-group-create"].firstMatch.tapWhenStill()
        XCTAssertTrue(app.navigationBars["Move to Folder"].waitForNonExistence(timeout: 10), "Both sheets close")
        XCTAssertTrue(row.waitForNonExistence(timeout: 10), "The list leaves Lists")

        // Another one, into the folder there is now.
        choose("row-move", "Move to Folder…", on: app.listRow("Garden Jobs"), app)
        app.buttons["move-to-group-Errands"].firstMatch.tapWhenStill()
        app.buttons["move-confirm"].firstMatch.tapWhenStill()
        XCTAssertTrue(app.buttons["list-Garden Jobs"].waitForNonExistence(timeout: 10))

        openFolder("Errands", app)
        let inside = app.buttons["group-page-list-Garden Jobs"].firstMatch
        XCTAssertTrue(app.buttons["group-page-list-Groceries"].waitForExistence(timeout: 5))
        choose("row-remove", "Remove from Folder", on: inside, app)
        XCTAssertTrue(inside.waitForNonExistence(timeout: 10), "It leaves the folder")
        app.buttons["Lists"].firstMatch.tap()
        XCTAssertTrue(app.buttons["list-Garden Jobs"].firstMatch.waitForExistence(timeout: 10), "and is back on Lists")
        XCTAssertFalse(app.buttons["list-Groceries"].exists)

        // The folder, still open on its tab, goes by its page's own menu, and its list stays.
        app.buttons["Folders"].firstMatch.tap()
        app.buttons["group-more"].firstMatch.tapWhenStill()
        app.menuButton("group-action-delete", title: "Delete…").tapWhenStill()
        app.buttons["group-delete-keep"].firstMatch.tapWhenStill()
        XCTAssertTrue(app.staticTexts["No Folders Yet"].waitForExistence(timeout: 10), "The page closes with its folder")
        app.buttons["Lists"].firstMatch.tap()
        XCTAssertTrue(app.buttons["list-Groceries"].firstMatch.waitForExistence(timeout: 10), "The list is back on Lists")
    }

    @MainActor
    func testATripMovesIntoAFolderAndOpensFromIt() {
        let app = launch(["-clearlist.uiTestSeedTrip", "YES"])
        choose("row-move", "Move to Folder…", on: app.listRow("Spring tour"), app)
        app.buttons["move-new-folder"].firstMatch.tapWhenStill()
        let name = "Travel \(UUID().uuidString.prefix(4))"
        type(name, into: "new-group-name", app)
        app.buttons["new-group-create"].firstMatch.tapWhenStill()
        XCTAssertTrue(app.navigationBars["Move to Folder"].waitForNonExistence(timeout: 10))
        openFolder(name, app)
        app.buttons["group-page-list-Spring tour"].firstMatch.tapToOpen()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10), "The trip opens from its folder")
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(element(app, "group-page").waitForExistence(timeout: 10), "and Back returns to the folder")
    }

    // MARK: Lists keeps itself tidy

    @MainActor
    func testListsIsTidyInEveryStyle() {
        for style in styles {
            let app = launch(seeded + ["-ClearlistStyle", style, "-clearlist.uiTestSeedReceipts", "YES"])
            let buyAgain = app.staticTexts["Buy Again"].firstMatch
            XCTAssertTrue(buyAgain.waitForExistence(timeout: 30), "\(style): the card above the lists")
            let groceries = app.buttons["list-filter-grocery"].firstMatch
            XCTAssertTrue(groceries.waitForExistence(timeout: 30), "\(style): the filters")
            XCTAssertTrue(element(app, "folder-suggestion").exists, "\(style): a folder is suggested")
            XCTAssertFalse(app.buttons["list-Old Paint Colours"].exists, "\(style): a list not used lately is folded away")
            capture("Lists tidy in \(style)", app)

            groceries.tap()
            XCTAssertTrue(app.buttons["list-Garden Jobs"].waitForNonExistence(timeout: 5), "\(style): only groceries")
            XCTAssertTrue(app.buttons["list-Groceries"].firstMatch.exists, style)
            app.buttons["list-filter-all"].firstMatch.tap()

            // At the foot of the list iOS 27.2 gives a row on screen no point to tap, so the finger goes to its middle.
            let quiet = app.buttons["lists-quiet"].firstMatch, bar = app.buttons["Folders"].firstMatch
            for _ in 0..<6 where !(quiet.exists && quiet.frame.maxY < bar.frame.minY) { app.swipeUp(velocity: .slow) }
            quiet.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            let old = app.buttons["list-Old Paint Colours"].firstMatch
            for _ in 0..<6 where !(old.exists && old.frame.maxY < bar.frame.minY) { app.swipeUp(velocity: .slow) }
            XCTAssertTrue(old.exists, "\(style): one tap opens the lists not used lately")
            XCTAssertFalse(buyAgain.exists && buyAgain.isHittable, "\(style): the card scrolls away with the lists")
            capture("Lists not used lately in \(style)", app)
            app.terminate()
        }
    }

    @MainActor
    func testASuggestedFolderIsMadeUndoneAndTurnedDown() {
        let app = launch(seeded)
        let card = element(app, "folder-suggestion"), accept = app.buttons["folder-suggestion-accept"].firstMatch
        XCTAssertTrue(accept.waitForExistence(timeout: 30))
        accept.tap()
        XCTAssertTrue(app.buttons["list-Japan Gifts"].waitForNonExistence(timeout: 10), "One tap files the lists")
        let undo = app.buttons["folder-undo"].firstMatch
        XCTAssertTrue(undo.waitForExistence(timeout: 5))
        capture("A suggested folder accepted", app)
        undo.tap()
        XCTAssertTrue(app.buttons["list-Japan Gifts"].firstMatch.waitForExistence(timeout: 10), "Undo puts them back")
        app.buttons["Folders"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars["Folders"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["groups-row-Japan"].exists, "and takes the folder it made away")

        app.buttons["Lists"].firstMatch.tap()
        XCTAssertTrue(accept.waitForExistence(timeout: 10))
        app.buttons["folder-suggestion-dismiss"].firstMatch.tap()
        XCTAssertTrue(card.waitForNonExistence(timeout: 5), "Not Now")
        app.buttons["Folders"].firstMatch.tap()
        app.buttons["Lists"].firstMatch.tap()
        XCTAssertTrue(app.buttons["list-Japan Gifts"].firstMatch.waitForExistence(timeout: 10))
        XCTAssertFalse(card.exists, "It isn't suggested again")
    }

    // MARK: The layout with the smart features off (D48)

    @MainActor
    func testTheTabsAreTheSameWithSmartFeaturesOff() {
        for style in styles {
            let app = launch(["-ClearlistStyle", style, "-clearlist.v2.startScreen", "home"])
            XCTAssertTrue(app.navigationBars["Home"].waitForExistence(timeout: 30), "\(style): opens on Home")
            XCTAssertTrue(app.textFields.matching(NSPredicate(format: "placeholderValue BEGINSWITH %@", "Quick add")).firstMatch.exists,
                          "\(style): the box adds, and doesn't ask")
            XCTAssertFalse(app.buttons["capture-add"].exists, "\(style): nothing to capture with")
            capture("Home without smart features in \(style)", app)
            app.buttons["Folders"].firstMatch.tap()
            XCTAssertTrue(app.navigationBars["Folders"].waitForExistence(timeout: 5), style)
            XCTAssertFalse(app.buttons["New Project"].exists, "\(style): projects come with the smart features")
            capture("Folders without smart features in \(style)", app)
            app.terminate()
        }
    }
}
