import XCTest

/// The five styles, list kinds and item emoji, driven as a person would.
final class StylesAndKindsUITests: ItemListUITestCase {
    override var waitPoll: TimeInterval { 0.2 }

    // MARK: Flip clock

    /// The flip-clock countdown on a list header, in each style and at the largest text sizes.
    @MainActor
    func testFlipClockCountdownShowsInEveryStyleAndAtLargeText() {
        for style in ["native", "ledger", "tint", "soft", "compact"] {
            let app = launch(["-ClearlistStyle", style, "-ClearlistGallery", "countdown"])
            let clock = app.descendants(matching: .any)["event-countdown"].firstMatch
            XCTAssertTrue(clock.waitForExistence(timeout: 15), "\(style): the list header has a countdown")
            XCTAssertTrue(clock.label.hasPrefix("Countdown: "), "\(style): \(clock.label)")
            XCTAssertTrue(clock.label.range(of: #"^Countdown: 5 hours, 1[12] minutes, \d+ seconds?$"#, options: .regularExpression) != nil,
                          "\(style): the final day is spelled out with seconds: \(clock.label)")
            capture("Flip clock in \(style)", app: app)
            app.terminate()
        }
        for (name, size) in [("xxxLarge", "UICTContentSizeCategoryXXXL"), ("AX5", "UICTContentSizeCategoryAccessibilityXXXL")] {
            let app = launch(["-ClearlistGallery", "countdown", "-UIPreferredContentSizeCategoryName", size])
            let clock = app.descendants(matching: .any)["event-countdown"].firstMatch
            XCTAssertTrue(clock.waitForExistence(timeout: 15), "\(name): the countdown shows")
            XCTAssertTrue(clock.label.contains("seconds") || clock.label.contains("second"), "\(name): seconds show at every size: \(clock.label)")
            capture("Flip clock at \(name)", app: app)
            app.terminate()
        }
    }

    /// Dark mode and a right-to-left language: the digits keep their order and stay readable.
    @MainActor
    func testFlipClockCountdownInDarkModeAndRightToLeft() {
        for (name, extra) in [("dark", ["-clearlist.colorScheme", "dark"]),
                              ("rtl", ["-AppleLanguages", "(ar)", "-AppleLocale", "ar_SA"])] {
            let app = launch(["-ClearlistGallery", "countdown"] + extra)
            let clock = app.descendants(matching: .any)["event-countdown"].firstMatch
            XCTAssertTrue(clock.waitForExistence(timeout: 15), "\(name): the countdown shows")
            capture("Flip clock \(name)", app: app)
            app.terminate()
        }
    }

    // MARK: Newer screens in every style

    /// The Smart Inbox, its rules and capture help, the range calendar and the trip AI sheet, each captured in all five
    /// styles (docs/STYLE_COVERAGE.md). The screens open through `-ClearlistGallery`; the inbox and trip AI use their seeds.
    /// A test for each style: the app is opened once a screen, and all five styles in one test outran its time allowance.
    @MainActor func testNewerScreensShowInNative() { newerScreensShow(in: "native") }
    @MainActor func testNewerScreensShowInLedger() { newerScreensShow(in: "ledger") }
    @MainActor func testNewerScreensShowInTint() { newerScreensShow(in: "tint") }
    @MainActor func testNewerScreensShowInSoft() { newerScreensShow(in: "soft") }
    @MainActor func testNewerScreensShowInCompact() { newerScreensShow(in: "compact") }

    @MainActor
    private func newerScreensShow(in style: String) {
        let screens: [(gallery: String, extra: [String], marker: String)] = [
            ("inbox", ["-clearlist.uiTestSeedInbox", "YES"], "inbox-sheet"),
            ("inboxrules", ["-clearlist.uiTestSeedInbox", "YES"], "inbox-rules-list"),
            ("inboxhelp", ["-clearlist.uiTestSeedInbox", "YES"], "inbox-settings-shortcuts-help"),
            ("rangecalendar", [], "range-calendar"),
            ("tripai", ["-clearlist.uiTestSeedTripAI", "YES"], "trip-ai-cancel"),
            ("tripaiedit", [], "trip-ai-edit-name"),
            // List groups, item rules and List Rules (docs/groups/DESIGN.md §5.5; STYLE_COVERAGE rows 17-27).
            ("grouppage", [], "group-page"),
            ("newgroup", [], "new-group-name"),
            ("movetogroup", [], "move-confirm"),
            ("sharegroup", [], "share-choice"),
            ("grouppeople", [], "share-stop-sharing"),
            ("listrules", [], "list-rules-form"),
            ("pendingticks", [], "pending-banner"),
            ("pendingreview", [], "pending-sheet"),
            ("history", [], "item-history-list"),
            ("cleartoast", [], "clear-undo-toast"),
            // GI-02: the Archive under its group, and the People sheet of a list in a group (rows 28-29).
            ("archivegroup", [], "archive-group-Birthday weekend"),
            ("grouppeoplelist", [], "share-open-group"),
        ]
        for screen in screens {
            let app = launch(["-ClearlistStyle", style, "-ClearlistGallery", screen.gallery] + screen.extra)
            let shown = app.descendants(matching: .any)[screen.marker].firstMatch
            XCTAssertTrue(shown.waitForExistence(timeout: 20), "\(style): \(screen.gallery) opens")
            capture("\(screen.gallery) in \(style)", app: app)
            app.terminate()
        }
    }

    // MARK: Styles

    /// Settings ▸ Appearance ▸ Style restyles the app at once; every style keeps
    /// its own tab bar working. Restores Native for the other tests.
    @MainActor
    func testStylePickerRestylesTheWholeApp() {
        let app = launch(["-clearlist.appStyle", "native"])
        addTeardownBlock { @MainActor in self.restoreNativeStyle() }

        // Along the bottom, or standing down the side in Apple's strip (iPhone Duo).
        let systemFolders = app.systemTab("Folders", symbol: "folder.fill")
        XCTAssertTrue(systemFolders.waitForExistence(timeout: 10), "Native uses the system tab bar")
        for style in ["ledger", "tint", "soft", "compact"] {
            openSettings(in: app)
            let swatch = app.buttons["style-\(style)"]
            XCTAssertTrue(swatch.waitForExistence(timeout: 5))
            swatch.tap()
            XCTAssertTrue(swatch.waitForExistence(timeout: 5), "Settings stays open while the style changes")
            XCTAssertTrue(swatch.isSelected, "\(style) is chosen")
            capture("Settings in \(style)", app: app)
            app.buttons["Done"].firstMatch.tap()

            // The style's own bar replaces the system one, and switches tabs.
            XCTAssertTrue(waitUntil { !app.tabBars.firstMatch.isHittable && !systemFolders.exists },
                          "\(style) hides the system tab bar")
            let folders = app.buttons["Folders"].firstMatch
            XCTAssertTrue(folders.waitForExistence(timeout: 5), "\(style) has its own Folders tab")
            folders.tap()
            XCTAssertTrue(app.navigationBars["Folders"].waitForExistence(timeout: 5))
            capture("Folders in \(style)", app: app)
            app.buttons["Lists"].tap()
            XCTAssertTrue(app.buttons["Settings"].waitForExistence(timeout: 5))
            capture("Lists in \(style)", app: app)
        }
    }

    /// Making a list, adding, ticking and Shopping mode work in each style.
    @MainActor
    func testEveryStyleRunsTheCoreListFlow() {
        for style in ["native", "ledger", "tint", "soft", "compact"] {
            let app = launch(["-ClearlistStyle", style, "-clearlist.defaultListType", "grocery"])
            let name = "\(style.capitalized) \(UUID().uuidString.prefix(5))"
            createList(name, in: app, within: 60)
            addItem("Milk", in: app)
            addItem("Bread", in: app)
            app.closeKeyboard()
            let milk = checkbox(for: "Milk", in: app)
            XCTAssertTrue(milk.waitForExistence(timeout: 5), "\(style): Milk was added")
            milk.tap()
            // Ticked items fold away into Collected (below the keyboard in the
            // roomier styles); Bread stays to get.
            XCTAssertTrue(waitUntil { !milk.exists }, "\(style): Milk ticks off")
            XCTAssertEqual(checkbox(for: "Bread", in: app).value as? String, "Not collected")
            capture("List in \(style)", app: app)

            app.startSoloShopping()
            capture("Shopping mode in \(style)", app: app)
            app.buttons["Close Shopping Mode"].tap()

            app.backToLists()
            XCTAssertTrue(app.buttons["list-\(name)"].waitForExistence(timeout: 5), "\(style): the list is on Lists")
            app.terminate()
        }
    }

    /// Compact's quick-add field adds to whichever list is picked.
    @MainActor
    func testCompactQuickAddAddsToThePickedList() {
        let app = launch(["-ClearlistStyle", "compact", "-clearlist.defaultListType", "grocery"])
        let name = "Quick \(UUID().uuidString.prefix(5))"
        createList(name, in: app, within: 60)
        app.backToLists()

        let picker = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Add to ")).firstMatch
        XCTAssertTrue(picker.waitForExistence(timeout: 5))
        picker.tap()
        let choice = app.buttons[name].firstMatch
        XCTAssertTrue(choice.waitForExistence(timeout: 5))
        choice.tap()
        XCTAssertEqual(picker.label, "Add to \(name)")

        let field = app.textFields.matching(NSPredicate(format: "label BEGINSWITH %@", "Quick add")).firstMatch
        field.tap()
        field.typeText("Bananas\n")
        capture("Compact quick add", app: app)
        app.listRow(name).tapToOpen()
        XCTAssertTrue(checkbox(for: "Bananas", in: app).waitForExistence(timeout: 5), "Quick add put Bananas on \(name)")
    }

    // MARK: List kinds

    /// The name suggests a kind until one is picked; the pick then sticks.
    @MainActor
    func testNewListSuggestsAKindFromItsName() {
        let app = launch(["-clearlist.appStyle", "native", "-clearlist.defaultListType", "grocery"])
        let newList = app.buttons["new-list"]
        XCTAssertTrue(newList.waitForExistence(timeout: 60))
        newList.tap()
        let nameField = app.textFields["new-list-name"]
        XCTAssertTrue(nameField.waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["kind-groceries"].isSelected, "A grocery default starts as Groceries")

        nameField.tap()
        nameField.typeText("Sam's wedding")
        XCTAssertTrue(app.buttons["kind-wedding"].isSelected, "\"wedding\" picks Wedding")
        capture("Wedding suggested", app: app)

        app.buttons["kind-funeral"].tapWhenStill()
        XCTAssertTrue(app.buttons["kind-funeral"].isSelected)
        nameField.tap()
        nameField.typeText(" party")
        XCTAssertTrue(app.buttons["kind-funeral"].isSelected, "A picked kind isn't replaced by the name")

        app.buttons["create-list"].tapWhenStill()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
    }

    /// Icon & Colour changes an existing list's icon.
    @MainActor
    func testIconAndColourChangesAListsIcon() {
        let app = launch(["-clearlist.appStyle", "native", "-clearlist.defaultListType", "grocery"])
        createList("Look \(UUID().uuidString.prefix(5))", in: app, within: 60)
        openIconAndColour(in: app)
        let party = app.buttons["kind-party"]
        XCTAssertTrue(party.waitForExistence(timeout: 5))
        party.tap()
        XCTAssertTrue(party.isSelected)
        capture("Icon and colour", app: app)
        app.buttons["Done"].firstMatch.tap()

        openIconAndColour(in: app)
        XCTAssertTrue(app.buttons["kind-party"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["kind-party"].isSelected, "The new icon was kept")
        app.buttons["Done"].firstMatch.tap()
    }

    // MARK: Item emoji

    /// Items start without an emoji; one picked from the emoji keyboard is
    /// remembered for the name; removing it forgets it.
    @MainActor
    func testItemEmojiIsPickedRememberedAndForgotten() {
        let app = launch(["-clearlist.appStyle", "native", "-clearlist.defaultListType", "grocery"])
        createList("Emoji \(UUID().uuidString.prefix(5))", in: app, within: 60)
        let item = "Cake \(UUID().uuidString.prefix(4))"
        addItem(item, in: app)

        openDetails(item, in: app)
        let emoji = app.buttons["item-emoji"]
        XCTAssertTrue(emoji.waitForExistence(timeout: 5))
        XCTAssertEqual(emoji.label, "Add Emoji", "New items have no emoji")
        XCTAssertEqual(emoji.value as? String, "None")
        emoji.tap()
        XCTAssertTrue(app.navigationBars["Emoji"].waitForExistence(timeout: 5))
        capture("Emoji keyboard", app: app)
        app.typeText("🎂")
        XCTAssertTrue(emoji.waitForExistence(timeout: 5))
        XCTAssertEqual(emoji.value as? String, "🎂", "The picked emoji is on the item")
        closeDetails(in: app)

        // The same item again (any case) gets it.
        let again = item.lowercased()
        addItem(again, in: app)
        openDetails(again, in: app)
        XCTAssertEqual(app.buttons["item-emoji"].value as? String, "🎂", "Remembered for the name")

        app.buttons["item-emoji"].tap()
        let remove = app.buttons["Remove Emoji"]
        XCTAssertTrue(remove.waitForExistence(timeout: 5))
        remove.tap()
        XCTAssertEqual(app.buttons["item-emoji"].value as? String, "None")
        closeDetails(in: app)

        let third = item.uppercased()
        addItem(third, in: app)
        openDetails(third, in: app)
        XCTAssertEqual(app.buttons["item-emoji"].value as? String, "None", "Removing it forgot it")
        closeDetails(in: app)
    }

    /// Settings ▸ Appearance ▸ Pictures Next to Items: every item has a picture until it's switched off, then none has one.
    @MainActor
    func testPicturesNextToItemsCanBeTurnedOff() {
        let app = launch(["-clearlist.appStyle", "native", "-clearlist.defaultListType", "grocery"])
        addTeardownBlock { @MainActor in
            let app = self.launch([])
            self.setPictures(true, in: app)
            app.terminate()
        }
        let list = "Pictures \(UUID().uuidString.prefix(5))"
        createList(list, in: app, within: 60)
        for item in ["Milk", "Zorbles"] { addItem(item, in: app) }

        /// Whether both items have a picture, seen in their details: the rows' own are for the eye only.
        func pictured(_ expected: Bool) {
            for item in ["Milk", "Zorbles"] {
                openDetails(item, in: app)
                let picture = app.buttons["item-emoji"]
                XCTAssertEqual(expected ? picture.waitForExistence(timeout: 5) : picture.exists, expected, "\(item)'s picture")
                closeDetails(in: app)
            }
        }
        pictured(true)
        capture("Pictures on", app: app)

        for on in [false, true] {
            app.backToLists()
            setPictures(on, in: app)
            let row = app.buttons["list-\(list)"]
            app.revealOnLists(row)
            row.tap()
            pictured(on)
            capture("Pictures \(on ? "on again" : "off")", app: app)
        }
    }

    @MainActor
    private func setPictures(_ on: Bool, in app: XCUIApplication) {
        openSettings(in: app)
        let toggle = app.switches["item-pictures"].firstMatch
        app.revealInSheet(toggle)
        if (toggle.value as? String == "1") != on { toggle.flip() }
        XCTAssertTrue(waitUntil { (toggle.value as? String == "1") == on }, "The switch is \(on ? "on" : "off")")
        capture("Settings, pictures \(on ? "on" : "off")", app: app)
        app.buttons["Done"].firstMatch.tap()
    }

    // MARK: Item notes

    /// The notes field grows as lines are typed and the sheet scrolls with it,
    /// so the end of the text is never hidden behind the keyboard.
    @MainActor
    func testItemNotesStayAboveKeyboard() {
        let app = launch(["-clearlist.appStyle", "native", "-clearlist.defaultListType", "grocery"])
        createList("Notes \(UUID().uuidString.prefix(5))", in: app, within: 60)
        let item = "Soup \(UUID().uuidString.prefix(4))"
        addItem(item, in: app)
        openDetails(item, in: app)

        let notes = app.descendants(matching: .any).matching(identifier: "item-notes").firstMatch
        XCTAssertTrue(notes.waitForExistence(timeout: 5))
        notes.tap()
        let keyboard = app.keyboards.firstMatch
        XCTAssertTrue(keyboard.waitForExistence(timeout: 5))
        let heightAtFocus = notes.frame.height

        for line in 1...15 { notes.typeText("Line \(line)\n") }
        XCTAssertEqual(notes.value as? String, (1...15).map { "Line \($0)\n" }.joined(), "Every letter typed is kept")

        // The keyboard's Done bar sits above the keyboard; the field must clear whichever is higher.
        XCTAssertTrue(waitUntil { notes.frame.maxY <= self.keyboardCeiling(app) },
                      "The notes field (bottom \(notes.frame.maxY)) stays above the keyboard and its Done bar (top \(keyboardCeiling(app)))")
        XCTAssertGreaterThan(notes.frame.height, heightAtFocus * 2.5,
                             "The notes field grows past three lines (\(heightAtFocus) -> \(notes.frame.height))")
        capture("Long notes above the keyboard", app: app)
    }

    /// Editing the middle of a long note must not drag the view to the end of the text.
    @MainActor
    func testItemNotesEditingTheMiddleKeepsPosition() {
        let app = launch(["-clearlist.appStyle", "native", "-clearlist.defaultListType", "grocery"])
        createList("Notes \(UUID().uuidString.prefix(5))", in: app, within: 60)
        let item = "Soup \(UUID().uuidString.prefix(4))"
        addItem(item, in: app)
        openDetails(item, in: app)

        let notes = app.descendants(matching: .any).matching(identifier: "item-notes").firstMatch
        XCTAssertTrue(notes.waitForExistence(timeout: 5))
        notes.tap()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        for line in 1...30 { notes.typeText("Line \(line)\n") }
        XCTAssertTrue(waitUntil { notes.frame.maxY <= self.keyboardCeiling(app) })

        // Scroll the sheet back until the Notes header (above the field) is on screen under the nav bar.
        // (The field's own frame is clipped to the visible part, so a stable landmark is used instead.)
        let header = app.scrollViews.staticTexts["Notes"].firstMatch
        // On iOS 27 the keyboard slides away after typing and comes back, and the sheet drops to half height while it is away:
        // measured then, the bar's foot is halfway down the screen and the room above the keyboard is the whole screen, and
        // the tap below lands where the keyboard returns. Everything is measured once the keyboard is back and still.
        app.waitForKeyboardToSettle()
        XCTAssertTrue(app.keyboards.firstMatch.waitForExistence(timeout: 5))
        let navBottom = app.navigationBars["Item Details"].frame.maxY
        let ceiling = keyboardCeiling(app)
        XCTAssertGreaterThan(ceiling - navBottom, 260, "The sheet is at full height with the keyboard up (bar's foot \(navBottom), keyboard's top \(ceiling))")
        // Short, slow drags that end held still, until the header is where the assertion below wants it. A quick drag coasts:
        // on iOS 27 it carried the sheet past the header to its top, where the next press opened the emoji picker.
        let bar = app.navigationBars["Item Details"]
        let inPlace = { header.exists && header.frame.minY > navBottom + 8 && header.frame.maxY + 60 < ceiling }
        for _ in 0..<14 where !inPlace() {
            // The top of the sheet: nothing further up, and a press there is on a button.
            if app.buttons["Add Photo"].exists && app.buttons["Add Photo"].isHittable { break }
            let from = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 200, dy: navBottom + 40))
            let to = app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 200, dy: navBottom + 130))
            from.press(forDuration: 0.1, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.3)
            RunLoop.current.run(until: Date().addingTimeInterval(0.4))
        }
        app.waitForKeyboardToSettle()
        XCTAssertTrue(header.exists && header.frame.minY > navBottom + 8 && header.frame.maxY + 60 < keyboardCeiling(app),
                      "The Notes header is back on screen, with the field's first lines above the keyboard")
        // Where the header stands under the sheet's own bar: the sheet itself moves when the keyboard comes or goes (the
        // simulator hides it while a test types), and that is no jump of what is in it.
        let headerBefore = header.frame.minY - bar.frame.maxY

        // Tap the second line of the field (just under its header), then type.
        let tapY = header.frame.maxY + 40
        app.coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 200, dy: tapY)).tap()
        RunLoop.current.run(until: Date().addingTimeInterval(0.8))
        app.typeText("x")
        RunLoop.current.run(until: Date().addingTimeInterval(0.8))
        app.waitForKeyboardToSettle()

        let headerAfter = header.frame.minY - bar.frame.maxY
        XCTAssertEqual(headerAfter, headerBefore, accuracy: 2,
                       "Editing near the top left the sheet's contents where they were (\(headerBefore) -> \(headerAfter) under the bar)")
    }

    /// The top edge of the keyboard or of its Done accessory bar, whichever is higher.
    @MainActor
    private func keyboardCeiling(_ app: XCUIApplication) -> CGFloat {
        var ceiling = app.keyboards.firstMatch.frame.minY
        let halfway = app.frame.height / 2
        for button in app.buttons.matching(identifier: "Done").allElementsBoundByIndex
        where button.frame.minY > halfway {
            ceiling = min(ceiling, button.frame.minY)
        }
        return ceiling
    }

    // MARK: Helpers

    @MainActor
    private func launch(_ arguments: [String]) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9"] + arguments
        app.launch()
        return app
    }

    @MainActor
    private func openSettings(in app: XCUIApplication) {
        let settings = app.buttons["Settings"], closeSearch = app.navigationBars["Lists"].buttons["Close"]
        XCTAssertTrue(waitUntil { settings.exists || closeSearch.exists })
        // The search that found a list is still open when it closes, and takes Settings' place.
        if !settings.exists { closeSearch.tap() }
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.tap()
    }

    @MainActor
    private func restoreNativeStyle() {
        let app = launch([])
        openSettings(in: app)
        let native = app.buttons["style-native"]
        if native.waitForExistence(timeout: 5) { native.tap() }
        app.terminate()
    }

    /// Typing done, the item's row is clear of the keyboard (on the Duo open,
    /// only a row or two show above it).
    @MainActor
    private func openDetails(_ name: String, in app: XCUIApplication) {
        let row = app.buttons["\(name), details"]
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        app.closeKeyboard()
        row.tap()
        XCTAssertTrue(app.navigationBars["Item Details"].waitForExistence(timeout: 5))
    }

    @MainActor
    private func openIconAndColour(in app: XCUIApplication) {
        app.buttons["More options"].tap()
        let item = app.buttons["Icon & Colour…"]
        XCTAssertTrue(item.waitForExistence(timeout: 5))
        item.tap()
        XCTAssertTrue(app.navigationBars["Icon & Colour"].waitForExistence(timeout: 5))
    }
}
