import XCTest

/// Back from a screen opened inside a list, from Lists: it returns to the list, once, and Back from there to Lists. On a phone the
/// split view says Lists shows for both kinds of Back (`OpenListColumn`), so the list was once closed by the first, and later
/// now and then opened a second time over itself.
final class BackFromInsideUITests: PortraitUITestCase {
    @MainActor
    private func launch(start: String = "lists", trip: Bool = false, more: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.defaultListType", "grocery",
                               "-clearlist.v2.shell", "YES", "-clearlist.v2.startScreen", start] + more
        if trip {
            app.launchArguments += ["-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedTripHub", "YES", "-clearlist.uiTestSeedPlaces", "YES",
                                    "-clearlist.uiTestSeedWeather", "stub", "-clearlist.uiTestSeedTravel", "stub", "-clearlist.uiTestMapStub", "YES"]
        }
        app.launch()
        return app
    }

    @MainActor
    private func back(_ app: XCUIApplication) { app.buttons["BackButton"].firstMatch.tap() }

    /// Lists shows, and nothing is left over it.
    @MainActor
    private func assertOnLists(_ app: XCUIApplication, _ note: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(app.navigationBars["Lists"].waitForExistence(timeout: 10), note, file: file, line: line)
        XCTAssertFalse(app.buttons["BackButton"].exists, note, file: file, line: line)
    }

    @MainActor
    private func openLondon(_ app: XCUIApplication, file: StaticString = #filePath, line: UInt = #line) {
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        app.reveal(card, file: file, line: line)
        card.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10), "The stop opens", file: file, line: line)
    }

    /// The report and the end of Back's animation race, so once isn't enough.
    @MainActor
    func testAStopAndBackManyTimesLeavesOneTrip() {
        let app = launch(trip: true)
        for round in 1...6 {
            app.listRow("Spring tour").tapToOpen()
            XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10), "Round \(round)")
            for _ in 1...2 {
                openLondon(app)
                back(app)
                XCTAssertTrue(element(app, "stop-agenda").waitForNonExistence(timeout: 10), "Round \(round): the stop is gone")
                XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10), "Round \(round): the trip shows")
            }
            back(app)
            assertOnLists(app, "Round \(round): the trip was open once")
        }
    }

    /// A widget, a notification and Siri open a list as a link does. Some were once left unseen behind Lists, with the tab bar
    /// gone: the first after a launch, or the next one after Back.
    @MainActor
    func testALinkOpensItsListInAnOpenAppAndFromClosed() throws {
        let id = UUID().uuidString, link = try XCTUnwrap(URL(string: "clearlist://list?id=\(id)"))
        let seed = ["-clearlist.uiTestSeedLists", "YES", "-clearlist.uiTestLinkedList", id]
        let app = launch(more: seed)
        XCTAssertTrue(app.listRow("Garden Jobs").waitForExistence(timeout: 10))
        for round in 1...3 {
            XCUIDevice.shared.system.open(link)
            // iOS may ask first.
            let allow = XCUIApplication(bundleIdentifier: "com.apple.springboard").buttons["Open"].firstMatch
            if allow.waitForExistence(timeout: 3) { allow.tap() }
            XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 10), "Link \(round) opens the list")
            XCTAssertTrue(app.navigationBars["Bike Repairs"].exists, "Link \(round)")
            back(app)
            assertOnLists(app, "Link \(round): the list was open once")
            XCTAssertTrue(app.buttons["Folders"].firstMatch.waitForExistence(timeout: 5), "The tab bar is back")
        }
        // Started by the link, on the lists that are there.
        app.launchArguments.removeLast(seed.count)
        app.open(link)
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 20), "The link opens the app on the list")
        back(app)
        assertOnLists(app, "The list was open once")
    }

    /// The Back button's menu goes from a stop straight to Lists, and the trip can be opened again.
    @MainActor
    func testTheBackMenuGoesFromAStopToLists() {
        let app = launch(trip: true)
        app.listRow("Spring tour").tapToOpen()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        openLondon(app)
        // Let go as soon as the menu is up: held longer, the finger is on its first row and picks it.
        app.buttons["BackButton"].firstMatch.press(forDuration: 0.7)
        // The menu's row, told from the Lists tab by the tab's symbol.
        let lists = app.buttons.matching(NSPredicate(format: "label == %@ AND identifier != %@", "Lists", "list.bullet")).firstMatch
        XCTAssertTrue(lists.waitForExistence(timeout: 5), "Back's menu names Lists")
        lists.tap()
        assertOnLists(app, "Back's menu reaches Lists")
        app.listRow("Spring tour").tapToOpen()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10), "The trip opens again")
        back(app)
        assertOnLists(app, "and closes")
    }

    /// A Back swipe let go before halfway leaves the trip, and then the stop, where they were.
    @MainActor
    func testABackSwipeLetGoKeepsTheScreen() {
        let app = launch(trip: true)
        app.listRow("Spring tour").tapToOpen()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        let nudge = {
            let edge = app.coordinate(withNormalizedOffset: CGVector(dx: 0.002, dy: 0.5))
            edge.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.2, dy: 0.5)), withVelocity: .slow,
                       thenHoldForDuration: 0.4)
        }
        nudge()
        XCTAssertTrue(element(app, "trip-overview").isHittable, "Still on the trip")
        openLondon(app)
        nudge()
        XCTAssertTrue(element(app, "stop-agenda").exists, "Still on the stop")
        app.buttons["Home"].firstMatch.tap()
        app.buttons["Lists"].firstMatch.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 10), "and after another tab")
        back(app)
        XCTAssertTrue(element(app, "stop-agenda").waitForNonExistence(timeout: 10))
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        back(app)
        assertOnLists(app, "The trip was open once")
    }

    @MainActor
    func testBackFromATripsPackingListReturnsToTheTrip() {
        let app = launch(trip: true)
        app.listRow("Spring tour").tapToOpen()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10))
        let add = element(app, "trip-hub-add-packing")
        app.reveal(add)
        add.tap()
        let packing = element(app, "trip-hub-packing-Packing")
        XCTAssertTrue(packing.waitForExistence(timeout: 5))
        app.reveal(packing)
        packing.tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 10), "The packing list opens")
        back(app)
        XCTAssertTrue(app.textFields["add-item"].waitForNonExistence(timeout: 10))
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 10), "Back to the trip, not to Lists")
        back(app)
        assertOnLists(app, "The trip was open once")
    }

    @MainActor
    func testBackFromAProjectsListReturnsToTheProject() {
        let app = launch(start: "home")
        app.buttons["Folders"].firstMatch.tap()
        let new = app.buttons.matching(NSPredicate(format: "label == %@", "New Project")).firstMatch
        XCTAssertTrue(new.waitForExistence(timeout: 10))
        new.tap()
        let name = "Shed \(UUID().uuidString.prefix(4))"
        let field = app.textFields["project-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        app.buttons["project-save"].firstMatch.tapWhenStill()
        XCTAssertTrue(element(app, "project-progress").waitForExistence(timeout: 10))
        app.terminate()

        let lists = launch()
        lists.listRow(name).tapToOpen()
        XCTAssertTrue(element(lists, "project-progress").waitForExistence(timeout: 10))
        lists.buttons["project-more"].firstMatch.tap()
        let asList = lists.menuButton("project-open-list", title: "Open as List")
        XCTAssertTrue(asList.waitForExistence(timeout: 5))
        asList.tap()
        XCTAssertTrue(lists.textFields["add-item"].waitForExistence(timeout: 10), "The project opens as a list")
        back(lists)
        XCTAssertTrue(lists.textFields["add-item"].waitForNonExistence(timeout: 10))
        XCTAssertTrue(element(lists, "project-progress").waitForExistence(timeout: 10), "Back to the project, not to Lists")
        back(lists)
        XCTAssertTrue(element(lists, "project-progress").waitForNonExistence(timeout: 10), "The project was open once")
    }

    @MainActor
    func testBackFromAFoldersRulesReturnsToTheFolder() {
        let app = launch(start: "home")
        app.buttons["Folders"].firstMatch.tap()
        app.buttons["groups-new"].firstMatch.tap()
        let name = "Flat \(UUID().uuidString.prefix(4))"
        let field = app.textFields.firstMatch
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        app.buttons["Create"].firstMatch.tapWhenStill()
        XCTAssertTrue(element(app, "group-rules").waitForExistence(timeout: 10))
        app.terminate()

        let lists = launch()
        XCTAssertTrue(lists.navigationBars["Lists"].waitForExistence(timeout: 20))
        lists.buttons["Folders"].firstMatch.tap()
        let row = lists.buttons["groups-row-\(name)"].firstMatch
        lists.reveal(row)
        row.tap()
        let rules = element(lists, "group-rules")
        XCTAssertTrue(rules.waitForExistence(timeout: 10), "The folder opens")
        lists.reveal(rules)
        rules.tap()
        XCTAssertTrue(rules.waitForNonExistence(timeout: 10), "Its rules open")
        back(lists)
        XCTAssertTrue(rules.waitForExistence(timeout: 10), "Back to the folder, not to the Folders tab")
        back(lists)
        XCTAssertTrue(rules.waitForNonExistence(timeout: 10), "The folder was open once")
    }
}
