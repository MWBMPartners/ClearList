import XCTest

final class ClearlistUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        // A simulator left in landscape puts the keyboard over the fields tests type into.
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    @MainActor
    func testWelcomeScreenShowsLocalUseOption() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "NO"]
        app.launch()
        let skip = app.buttons["Continue Without Signing In"]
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
        app.buttons["create-list"].tapWhenStill()

        // Creating a list opens it.
        let card = app.buttons["list-\(listName)"]
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        capture("Created list opens", app: app)
        addItem.tap()
        addItem.typeText("Milk\n")
        addItem.tap()
        addItem.typeText("Bread\n")
        // Done typing: on a short screen (the Duo open) the keyboard and the
        // add bar would cover Milk's row.
        app.closeKeyboard()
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

        app.startSoloShopping()
        let closeShopping = app.buttons["Close Shopping Mode"]
        XCTAssertTrue(closeShopping.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["1 of 2 items"].exists)
        capture("Shopping mode", app: app)
        closeShopping.tap()
        app.backToLists()
        XCTAssertTrue(card.waitForExistence(timeout: 5))

        // Background first, then relaunch the same persistent store.
        app.sendToBackground()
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
        app.buttons["create-list"].tapWhenStill()
        let card = app.buttons["list-\(listName)"]
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
        app.backToLists()

        for index in 1...3 {
            XCTAssertTrue(card.waitForExistence(timeout: 5))
            card.tap()
            let addItem = app.textFields["add-item"]
            XCTAssertTrue(addItem.waitForExistence(timeout: 5))
            let itemName = "Cycle \(index)"
            addItem.tap()
            addItem.typeText(itemName + "\n")

            app.buttons["Share list"].tap()
            XCTAssertTrue(app.staticTexts["Sign In to Share Lists"].waitForExistence(timeout: 5))
            app.barButton("Done", in: app.navigationBars["Share List"]).tap()
            XCTAssertTrue(addItem.waitForExistence(timeout: 5))

            let rowName = app.staticTexts[itemName].firstMatch
            XCTAssertTrue(rowName.waitForExistence(timeout: 5))
            app.closeKeyboard()
            rowName.tap()
            let itemField = app.itemNameField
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
            app.barButton("Done", in: app.navigationBars["Item Details"]).tap()
            XCTAssertTrue(app.staticTexts[itemName + " updated"].firstMatch.waitForExistence(timeout: 5))
            app.backToLists()
        }
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        app.sendToBackground()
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
        app.backToLists()
        let created = app.buttons["list-\(title)"]
        // Lists keeps every list the earlier tests made, and at this text size the banners leave room for a row or two.
        app.revealOnLists(created, named: title)
        XCTAssertTrue(created.waitForExistence(timeout: 5))
        XCTAssertTrue(created.isHittable)
        let settings = app.buttons["Settings"]
        // The search that found the row hides the bar's buttons until it ends.
        // iOS 26 draws its end-search button as a round X ("Close"; "Cancel" on older systems) at the top, beside the field.
        let endSearch = app.buttons.matching(NSPredicate(format: "label IN {'Close','Cancel'}")).allElementsBoundByIndex
            .first { $0.frame.minY < 200 && $0.isHittable }
        endSearch?.tap()
        let back = NSPredicate(format: "isHittable == true")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: back, object: settings)], timeout: 5), .completed)
        XCTAssertTrue(settings.isHittable)
        settings.tap()
        let done = app.buttons["Done"]
        XCTAssertTrue(done.waitForExistence(timeout: 5))
        XCTAssertTrue(done.isHittable)
        // Confirm the opt-in row remains accessible after scrolling at the
        // largest text size; do not enable it or trigger system photo access.
        let photoOptIn = app.switches["auto-detect-receipts"]
        // In Receipt AI, below Account, Appearance, Lists, Shopping, Travel and Features: at this text size that is
        // a long way down, and each drag moves about half a screen.
        for _ in 0..<50 where !photoOptIn.isHittable {
            app.dragContent(below: app.navigationBars["Settings"], by: -0.5)
        }
        XCTAssertTrue(photoOptIn.exists)
        XCTAssertTrue(photoOptIn.isHittable)
        XCTAssertEqual(photoOptIn.value as? String, "0")
        capture("Dark mode accessibility text settings", app: app)
        done.tap()
        // Back on Lists, which has every list the earlier tests made (the new one may be a few rows down).
        app.revealOnLists(created, named: title)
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
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        addItem.typeText("Milk\n")
        XCTAssertTrue(checkbox(for: "Milk", in: app).waitForExistence(timeout: 5))
        app.backToLists()

        let card = app.buttons["list-\(listName)"]
        let row = app.buttons["archived-\(listName)"]
        let milk = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Milk")).firstMatch
        // Restore first (the list opens), then archive again and delete (back to the archive).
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

            let archiveButton = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Archive (")).firstMatch
            XCTAssertTrue(archiveButton.waitForExistence(timeout: 5))
            archiveButton.tap()
            XCTAssertTrue(row.waitForExistence(timeout: 5))
            // FL2-L1: the row's Restore names its list, so a swipe through the Archive isn't "Restore" every time.
            XCTAssertTrue(app.buttons["Restore \(listName)"].exists)
            row.tap()

            // Read-only: the item is listed with its state, with no way to edit it.
            XCTAssertTrue(milk.waitForExistence(timeout: 5))
            XCTAssertEqual(milk.value as? String, "Not collected")
            XCTAssertFalse(app.textFields["add-item"].exists)
            XCTAssertFalse(checkbox(for: "Milk", in: app).exists)
            capture("Archived list read-only before \(action)", app: app)

            app.barButton(action, in: app.navigationBars[listName]).tap()
            if action == "Restore" {
                // F3 §17: restored from its read-only view, the list opens, editable again, and Archive closes.
                XCTAssertTrue(app.navigationBars["Archive"].waitForNonExistence(timeout: 5))
                XCTAssertTrue(row.waitForNonExistence(timeout: 5))
                XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
                XCTAssertTrue(checkbox(for: "Milk", in: app).waitForExistence(timeout: 5))
                app.backToLists()
                continue
            }
            XCTAssertTrue(app.navigationBars["Archive"].waitForExistence(timeout: 5))
            XCTAssertTrue(row.waitForNonExistence(timeout: 5))
            // Deleting asks nothing: it goes at once and offers Undo.
            if action == "Delete" { XCTAssertTrue(app.buttons["undo-delete"].waitForExistence(timeout: 5)) }
            app.buttons["Done"].tap()
        }
        XCTAssertFalse(card.waitForExistence(timeout: 2))
    }

    /// Swiping a list left deletes it with no question asked; Undo brings it
    /// back, and once the Undo bar goes the list stays gone.
    @MainActor
    func testSwipeDeletesAListWithUndo() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let listName = "Swipe \(UUID().uuidString.prefix(8))"
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText(listName)
        app.buttons["create-list"].tapWhenStill()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
        app.backToLists()

        let card = app.buttons["list-\(listName)"]
        let undo = app.buttons["undo-delete"]
        for pass in ["undo", "delete"] {
            XCTAssertTrue(card.waitForExistence(timeout: 5), pass)
            swipeToDelete(card, undo: undo, in: app)
            XCTAssertTrue(undo.waitForExistence(timeout: 5), pass)
            XCTAssertTrue(card.waitForNonExistence(timeout: 5), pass)
            capture("Deleted list with Undo (\(pass))", app: app)
            if pass == "undo" {
                undo.tap()
                XCTAssertTrue(undo.waitForNonExistence(timeout: 5), "Undo puts the list back and goes")
            }
        }
        XCTAssertTrue(undo.waitForNonExistence(timeout: 10))
        XCTAssertFalse(card.exists)
    }

    /// Swipes `card` left as a person would: a full swipe deletes at once,
    /// a shorter one shows the buttons and Delete is tapped. XCTest's swipe
    /// comes out either way, and on the Duo's outer display its fast swipe
    /// sometimes doesn't move the row, so it swipes again at the usual speed
    /// while neither has happened. Callers check the list went.
    @MainActor
    private func swipeToDelete(_ card: XCUIElement, undo: XCUIElement, in app: XCUIApplication, towardsRight: Bool = false) {
        let delete = app.buttons["Delete"].firstMatch
        for attempt in 0..<3 where !undo.exists && card.exists {
            if towardsRight {
                if attempt == 0 { card.swipeRight(velocity: .fast) } else { card.swipeRight() }
            } else {
                if attempt == 0 { card.swipeLeft(velocity: .fast) } else { card.swipeLeft() }
            }
            let deadline = Date().addingTimeInterval(3)
            while Date() < deadline && !undo.exists {
                // Tapped where it is the moment it shows: shown buttons can
                // close again, and asking XCTest whether one is hittable
                // while it slides fails the test. So does asking for the
                // frame of one that has just closed; a snapshot only throws.
                if let target = (try? delete.snapshot())?.frame, let row = (try? card.snapshot())?.frame {
                    if target.width > 20, app.windows.firstMatch.frame.contains(CGPoint(x: target.midX, y: target.midY)) {
                        card.coordinate(withNormalizedOffset: .zero)
                            .withOffset(CGVector(dx: target.midX - row.minX, dy: target.midY - row.minY)).tap()
                        break
                    }
                }
                RunLoop.current.run(until: Date().addingTimeInterval(0.2))
            }
            if undo.waitForExistence(timeout: 2) { return }
        }
    }

    /// Share Out gives a list's items to people (adding someone without the
    /// app on the way), each row can then be claimed, and the people bar shows
    /// just one person's items.
    @MainActor
    func testSharingOutAndClaimingItems() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Party \(UUID().uuidString.prefix(6))")
        // Create moves with the keyboard, which comes back after the typing.
        app.waitForKeyboardToSettle()
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        for item in ["Cake", "Crisps", "Lemonade"] { addItem.typeText("\(item)\n") }
        XCTAssertTrue(checkbox(for: "Lemonade", in: app).waitForExistence(timeout: 5))

        app.buttons["More options"].tap()
        let shareOut = app.buttons["Share Out Items…"]
        XCTAssertTrue(shareOut.waitForExistence(timeout: 5))
        shareOut.tap()
        let addSomeone = app.buttons["Add Someone"]
        XCTAssertTrue(addSomeone.waitForExistence(timeout: 5))
        addSomeone.tap()
        let personName = app.alerts.textFields.firstMatch
        XCTAssertTrue(personName.waitForExistence(timeout: 5))
        personName.typeText("Lily")
        app.tapInAlert("Add")
        XCTAssertTrue(app.buttons["Lily"].waitForExistence(timeout: 5))
        capture("Share Out sheet", app: app)
        let confirm = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Share Out ")).firstMatch
        XCTAssertTrue(confirm.waitForExistence(timeout: 5))
        confirm.tap()

        // The people bar appears; every item now belongs to someone.
        let lilyChip = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Lily,")).firstMatch
        XCTAssertTrue(lilyChip.waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@", "Up for Grabs")).firstMatch.exists)
        capture("Shared out list", app: app)

        // Give Lemonade to Lily from its row; her chip shows only her items.
        let assign = app.buttons["assign-Lemonade"]
        XCTAssertTrue(assign.waitForExistence(timeout: 5))
        // The last of three rows, under the people bar: below the keyboard on the Duo open.
        app.closeKeyboard()
        assign.tap()
        let giveToLily = app.buttons["Lily"].firstMatch
        XCTAssertTrue(giveToLily.waitForExistence(timeout: 3))
        giveToLily.tap()
        lilyChip.tap()
        XCTAssertTrue(checkbox(for: "Lemonade", in: app).waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["Yours"].exists)
        capture("Lily's items", app: app)
        lilyChip.tap()

        // Claiming it back makes it "Yours".
        XCTAssertTrue(assign.waitForExistence(timeout: 5))
        assign.tap()
        let claim = app.buttons["I'll Get It"]
        XCTAssertTrue(claim.waitForExistence(timeout: 3))
        claim.tap()
        XCTAssertTrue(app.staticTexts["Yours"].firstMatch.waitForExistence(timeout: 5))
    }

    /// Event details show as a card on the list, and a due date on an item's row.
    @MainActor
    func testEventDetailsAndDueDates() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Picnic \(UUID().uuidString.prefix(6))")
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        addItem.typeText("Cake\n")
        XCTAssertTrue(checkbox(for: "Cake", in: app).waitForExistence(timeout: 5))

        app.buttons["More options"].tap()
        let addEvent = app.buttons["Add Event Details…"]
        XCTAssertTrue(addEvent.waitForExistence(timeout: 5))
        addEvent.tap()
        let dateToggle = app.switches["Date & Time"]
        XCTAssertTrue(dateToggle.waitForExistence(timeout: 5))
        dateToggle.switches.firstMatch.tap()
        let place = app.textFields["event-place-field"]
        place.tap()
        place.typeText("Victoria Park")
        capture("Event sheet", app: app)
        app.barButton("Done", in: app.navigationBars["Event"]).tap()
        let card = app.buttons["event-card"]
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        XCTAssertTrue(card.label.contains("Victoria Park"))

        // Above the keyboard, the Duo open has room for the card but not Cake.
        app.closeKeyboard()
        app.staticTexts["Cake"].firstMatch.tap()
        let due = app.switches["item-due-toggle"]
        XCTAssertTrue(due.waitForExistence(timeout: 5))
        // The sheet opens at half height with Due at its lower edge, so the tap first scrolls the sheet; while the
        // sheet is still rising that scroll reads as a swipe down and dismisses it. Wait for the bar to stop moving.
        XCTAssertTrue(app.waitUntilSettledInView(app.navigationBars["Item Details"]),
                      "The item sheet has settled before its Due switch is tapped")
        due.switches.firstMatch.tap()
        capture("Item due date", app: app)
        app.navigationBars["Item Details"].swipeDown(velocity: .fast)
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label BEGINSWITH %@", "Due ")).firstMatch.waitForExistence(timeout: 5))
        capture("List with event and due date", app: app)
    }

    /// Opens the event sheet on a fresh list and turns on its date.
    @MainActor
    private func openEventSheet(_ app: XCUIApplication) {
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Trip \(UUID().uuidString.prefix(6))")
        app.buttons["create-list"].tapWhenStill()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5))
        app.buttons["More options"].tap()
        let addEvent = app.buttons["Add Event Details…"]
        XCTAssertTrue(addEvent.waitForExistence(timeout: 5))
        addEvent.tap()
        let dateToggle = app.switches["Date & Time"]
        XCTAssertTrue(dateToggle.waitForExistence(timeout: 5))
        // The sheet slides up (slowly under load): a tap on the toggle while it still moves lands on empty space.
        XCTAssertTrue(app.waitUntilSettledInView(dateToggle), "The event sheet has settled before its toggle is tapped")
        dateToggle.switches.firstMatch.tap()
    }

    /// An event can span several days: the End Date toggle shows an Ends picker, and the card reads the range.
    @MainActor
    func testEventSheetSavesADateRange() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
        app.launch()
        openEventSheet(app)
        let endToggle = app.switches["event-end-toggle"]
        XCTAssertTrue(endToggle.waitForExistence(timeout: 5))
        XCTAssertFalse(app.descendants(matching: .any)["event-ends"].exists, "Ends shows only with End Date on")
        endToggle.switches.firstMatch.tap()
        XCTAssertTrue(app.descendants(matching: .any)["event-ends"].waitForExistence(timeout: 5))
        capture("Event sheet with a date range", app: app)
        app.barButton("Done", in: app.navigationBars["Event"]).tap()
        let card = app.buttons["event-card"]
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        XCTAssertTrue(card.label.contains("–"), "The card reads the range: \(card.label)")
        capture("List with a date range", app: app)
    }

    /// Find on Map: a suggestion (canned, no network) becomes the structured place, shown with its address,
    /// kept by Done, and removable.
    @MainActor
    func testEventSheetPicksASeededPlaceAndRemovesIt() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery",
                               "-clearlist.uiTestSeedPlaces", "YES"]
        app.launch()
        openEventSheet(app)
        let find = app.buttons["event-place-search"]
        XCTAssertTrue(find.waitForExistence(timeout: 5))
        find.tap()
        XCTAssertTrue(app.navigationBars["Find a Place"].waitForExistence(timeout: 5))
        let search = app.searchFields.firstMatch
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("Sagr")
        let first = app.buttons["place-result-0"]
        XCTAssertTrue(first.waitForExistence(timeout: 5))
        XCTAssertTrue(first.label.contains("Sagrada Família"), first.label)
        capture("Place search results", app: app)
        first.tap()

        let row = app.buttons["event-place"]
        XCTAssertTrue(row.waitForExistence(timeout: 5), "Picking a place returns to the sheet")
        XCTAssertTrue(row.label.contains("Sagrada Família") && row.label.contains("Barcelona"), row.label)
        XCTAssertFalse(app.textFields["event-place-field"].exists)
        capture("Event sheet with a place", app: app)
        app.barButton("Done", in: app.navigationBars["Event"]).tap()
        let card = app.buttons["event-card"]
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        XCTAssertTrue(card.label.contains("Sagrada Família"), card.label)

        // Reopen: the place is still structured; Remove Place brings back the text field.
        card.tap()
        XCTAssertTrue(app.buttons["event-place"].waitForExistence(timeout: 5))
        let remove = app.buttons["event-place-remove"]
        XCTAssertTrue(remove.waitForExistence(timeout: 5))
        remove.tap()
        XCTAssertTrue(app.textFields["event-place-field"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["event-place-search"].exists)
    }

    /// Signed out, so no preview is asked for and the item is named after the host.
    @MainActor
    func testTypedLinkMakesAnItemNamedAfterItsHostWithALinkChip() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Links \(UUID().uuidString.prefix(6))")
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        addItem.typeText("https://www.example.com/kettle\n")
        XCTAssertTrue(checkbox(for: "example.com", in: app).waitForExistence(timeout: 8))
        let chip = app.buttons["item-link-example.com"]
        XCTAssertTrue(chip.waitForExistence(timeout: 5))
        XCTAssertEqual(chip.label, "Open example.com")
        capture("List with a link chip", app: app)

        app.closeKeyboard()
        app.staticTexts["example.com"].firstMatch.tap()
        XCTAssertTrue(app.buttons["item-link-open"].waitForExistence(timeout: 5))
        capture("Item details with a link", app: app)
        app.buttons["item-link-menu"].tap()
        let remove = app.buttons["Remove Link"]
        XCTAssertTrue(remove.waitForExistence(timeout: 5))
        remove.tap()
        XCTAssertTrue(app.buttons["item-link-add"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.buttons["item-link-open"].exists)
    }

    /// Opens a fresh grocery list and pastes a link into it (signed out: the item is named after the host).
    @MainActor
    private func listWithAddedLink(_ app: XCUIApplication, undoWindow: Int? = nil) {
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery"]
            + (undoWindow.map { ["-clearlist.uiTestUndoWindow", "\($0)"] } ?? [])
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Rename \(UUID().uuidString.prefix(6))")
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        addItem.typeText("https://www.example.com/kettle\n")
        XCTAssertTrue(checkbox(for: "example.com", in: app).waitForExistence(timeout: 8))
    }

    /// With the name field focused and its text selected, typing replaces the name; Done keeps the link chip.
    @MainActor
    private func replaceNameAndFinish(with newName: String, in app: XCUIApplication) {
        let field = app.itemNameField
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        let focused = NSPredicate(format: "hasKeyboardFocus == true")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: focused, object: field)], timeout: 5),
                       .completed, "the name field is focused")
        Thread.sleep(forTimeInterval: 0.6)   // the selection lands just after the focus
        field.typeText(newName)
        XCTAssertEqual(field.value as? String, newName, "every letter typed is kept")
        app.barButton("Done", in: app.navigationBars.firstMatch).tap()
        XCTAssertTrue(checkbox(for: newName, in: app).waitForExistence(timeout: 5))
        XCTAssertFalse(checkbox(for: "example.com", in: app).exists)
        let chip = app.buttons.matching(NSPredicate(format: "label == %@", "Open example.com")).firstMatch
        XCTAssertTrue(chip.waitForExistence(timeout: 5), "the link chip is kept")
    }

    @MainActor
    func testAddingALinkOffersToRenameItAndRenameSelectsTheName() {
        let app = XCUIApplication()
        listWithAddedLink(app)
        let toast = app.staticTexts["Named from the link"]
        XCTAssertTrue(toast.waitForExistence(timeout: 5))
        capture("link-toast", app: app)
        let rename = app.buttons["link-toast-rename"]
        XCTAssertTrue(rename.waitForExistence(timeout: 5))
        rename.tap()
        XCTAssertTrue(app.buttons["item-name-edit"].waitForExistence(timeout: 5))
        capture("item-name-pencil", app: app)
        replaceNameAndFinish(with: "Kettle", in: app)
        XCTAssertFalse(toast.exists, "Rename hides the toast")
    }

    @MainActor
    func testTheLinkToastHidesAfterSixSeconds() {
        let app = XCUIApplication()
        listWithAddedLink(app)
        let toast = app.staticTexts["Named from the link"]
        XCTAssertTrue(toast.waitForExistence(timeout: 5))
        let gone = NSPredicate(format: "exists == false")
        XCTAssertEqual(XCTWaiter().wait(for: [XCTNSPredicateExpectation(predicate: gone, object: toast)], timeout: 12),
                       .completed, "the toast hides by itself")
    }

    @MainActor
    func testLongPressRenameOpensItemDetailsWithTheNameSelected() {
        let app = XCUIApplication()
        listWithAddedLink(app)
        app.closeKeyboard()
        app.staticTexts["example.com"].firstMatch.press(forDuration: 1.2)
        let rename = app.buttons["Rename…"]
        XCTAssertTrue(rename.waitForExistence(timeout: 5))
        rename.tap()
        replaceNameAndFinish(with: "Kettle", in: app)
    }

    /// FL2-L4: Delete Item in Item Details deletes at once and the list offers its Undo, as a swipe does.
    @MainActor
    func testDeletingFromItemDetailsOffersTheListsUndo() {
        let app = XCUIApplication()
        // The item's Undo toast closes after 4 s, and a loaded simulator spends that between the steps below: widen the window.
        listWithAddedLink(app, undoWindow: 60)
        app.closeKeyboard()
        app.staticTexts["example.com"].firstMatch.tap()
        let delete = app.buttons["Delete Item"]
        app.reveal(delete)
        // FL2-L3: the price field has a spoken label, not "0.00".
        XCTAssertTrue(app.textFields["Estimated Price"].exists)
        delete.tap()
        XCTAssertTrue(app.alerts.firstMatch.waitForNonExistence(timeout: 2), "no question first")
        XCTAssertTrue(app.staticTexts["Deleted \u{201C}example.com\u{201D}"].waitForExistence(timeout: 5))
        let undo = app.buttons["Undo"]
        XCTAssertTrue(undo.waitForExistence(timeout: 5))
        undo.tap()
        XCTAssertTrue(checkbox(for: "example.com", in: app).waitForExistence(timeout: 5))
    }

    @MainActor
    func testThePencilBesideTheNameFocusesAndSelectsIt() {
        let app = XCUIApplication()
        listWithAddedLink(app)
        app.closeKeyboard()
        app.staticTexts["example.com"].firstMatch.tap()
        let pencil = app.buttons["item-name-edit"]
        XCTAssertTrue(pencil.waitForExistence(timeout: 5))
        XCTAssertEqual(pencil.label, "Rename")
        pencil.tap()
        replaceNameAndFinish(with: "Kettle", in: app)
    }

    /// A seeded preview (title, price and a picture already in memory) shows its picture on the
    /// card in Item Details: the card is much taller than its title alone, and it shows the
    /// price again (M9e, the owner's choice of 14 November), in its text and VoiceOver label.
    @MainActor
    func testLinkPreviewCardShowsItsPicture() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery",
                               "-clearlist.uiTestSeedLinkPreview", "YES"]
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Picture \(UUID().uuidString.prefix(6))")
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        addItem.typeText("https://www.example.com/kettle\n")
        XCTAssertTrue(checkbox(for: "Kettle 1.7L", in: app).waitForExistence(timeout: 8))
        app.closeKeyboard()
        app.staticTexts["Kettle 1.7L"].firstMatch.tap()
        let card = app.buttons["item-link-preview"]
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        let deadline = Date().addingTimeInterval(8)
        while card.frame.height <= 150, Date() < deadline { Thread.sleep(forTimeInterval: 0.25) }
        XCTAssertGreaterThan(card.frame.height, 150, "the picture never appeared")
        XCTAssertTrue(card.label.contains("Kettle 1.7L"))
        XCTAssertTrue(card.label.contains("24.99"), "the preview's price is read out")
        XCTAssertTrue(app.staticTexts["£24.99"].exists, "the preview's price is shown")
        // Signed out (no stubbed replies), nothing can be checked: the starting price shows without the button (§5.4).
        let baseline = app.staticTexts["item-link-price-baseline"]
        XCTAssertTrue(baseline.waitForExistence(timeout: 5))
        XCTAssertTrue(baseline.label.hasPrefix("Price when added: £24.99 on "), baseline.label)
        XCTAssertFalse(app.buttons["item-link-check-price"].exists, "signed out, the price can't be checked")
        nudgeOnScreen(baseline, in: app)
        capture("link-card-price", app: app)
    }

    /// Opens a fresh grocery list, signed out, and adds the stub link (`-clearlist.uiTestLinkPriceReplies`), whose
    /// first reply names the item `Kettle 1.7L` and may price it; then opens its Item Details.
    @MainActor
    private func openItemDetailsOfStubbedLink(_ app: XCUIApplication, replies: String) {
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery",
                               "-clearlist.uiTestLinkPriceReplies", replies]
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        create.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("Price \(UUID().uuidString.prefix(6))")
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        addItem.typeText("https://www.example.com/kettle\n")
        XCTAssertTrue(checkbox(for: "Kettle 1.7L", in: app).waitForExistence(timeout: 8))
        app.closeKeyboard()
        openKettleDetails(app)
    }

    @MainActor
    private func openKettleDetails(_ app: XCUIApplication) {
        app.staticTexts["Kettle 1.7L"].firstMatch.tap()
        XCTAssertTrue(app.buttons["item-link-preview"].waitForExistence(timeout: 5))
    }

    /// Scrolls Item Details until `element` can be tapped (bounded).
    @MainActor
    private func scrollToVisible(_ element: XCUIElement, in app: XCUIApplication) {
        var swipes = 0
        while !element.isHittable, swipes < 4 { app.swipeUp(); swipes += 1 }
    }

    /// Brings `element` wholly above the bottom edge, so a capture shows it with what is above it (a result pushes the
    /// button down when it appears): a half-height Item Details first goes to full height, dragged by its title bar so
    /// its content doesn't scroll (a short drag of the content only stretches the sheet, which snaps back), then the
    /// content is dragged up a little at a time (no fling, bounded).
    @MainActor
    private func nudgeOnScreen(_ element: XCUIElement, in app: XCUIApplication) {
        let bottom = app.windows.firstMatch.frame.maxY - 50
        guard element.exists, element.frame.maxY > bottom else { return }
        let bar = app.navigationBars["Item Details"]
        if bar.exists {
            bar.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.5))
                .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.3, dy: 0.05)),
                       withVelocity: .default, thenHoldForDuration: 0.3)
        }
        var drags = 0
        while element.exists, element.frame.maxY > bottom, drags < 6 {
            app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.75))
                .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.6)),
                       withVelocity: .slow, thenHoldForDuration: 0.2)
            drags += 1
        }
    }

    private func priceResult(_ app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any)["item-link-price-result"].firstMatch
    }

    /// The link's page was £24.99 when it was added; Check Price Now finds £19.99 and says so, and the
    /// check changes neither the name nor the starting price.
    @MainActor
    func testCheckPriceNowShowsTheDropSinceTheLinkWasAdded() {
        let app = XCUIApplication()
        openItemDetailsOfStubbedLink(app, replies: "2499,1999")
        XCTAssertTrue(app.buttons["item-link-preview"].label.contains("24.99"))
        let baseline = app.staticTexts["item-link-price-baseline"]
        XCTAssertTrue(baseline.waitForExistence(timeout: 5))
        XCTAssertTrue(baseline.label.hasPrefix("Price when added: £24.99 on "), baseline.label)
        let check = app.buttons["item-link-check-price"]
        scrollToVisible(check, in: app)
        check.tap()
        let result = priceResult(app)
        XCTAssertTrue(result.waitForExistence(timeout: 10))
        XCTAssertTrue(result.label.contains("Now £19.99"), result.label)
        XCTAssertTrue(result.label.contains("£5.00 less than when added"), result.label)
        XCTAssertTrue(result.label.contains("Checked at "), result.label)
        XCTAssertFalse(app.buttons["item-link-check-price"].isEnabled, "the button waits out the cooldown")
        XCTAssertEqual(app.itemNameField.value as? String, "Kettle 1.7L", "a check never renames the item")
        nudgeOnScreen(app.buttons["item-link-check-price"], in: app)
        capture("price-check-down", app: app)
    }

    /// An item whose page had no price when it was added gets the first checked price as its starting
    /// price; reopened, the same result compares as the same.
    @MainActor
    func testCheckPriceNowSavesTheFirstPriceWhenNoneWasSaved() {
        let app = XCUIApplication()
        openItemDetailsOfStubbedLink(app, replies: "none,2499")
        XCTAssertFalse(app.staticTexts["item-link-price-baseline"].exists, "no starting price was saved")
        let check = app.buttons["item-link-check-price"]
        scrollToVisible(check, in: app)
        check.tap()
        let result = priceResult(app)
        XCTAssertTrue(result.waitForExistence(timeout: 10))
        XCTAssertTrue(result.label.contains("Now £24.99"), result.label)
        XCTAssertTrue(result.label.contains("Saved as the starting price."), result.label)
        nudgeOnScreen(app.buttons["item-link-check-price"], in: app)
        capture("price-check-first", app: app)
        app.barButton("Done", in: app.navigationBars["Item Details"]).tap()
        openKettleDetails(app)
        let reopened = priceResult(app)
        XCTAssertTrue(reopened.waitForExistence(timeout: 5), "the last check outlives the sheet")
        XCTAssertTrue(reopened.label.contains("Same as when added"), reopened.label)
    }

    /// Seeded receipts mirror real scans: a negative saving, a free line, long names, an
    /// emoji, multi-buys, a line iCloud mirrored twice, nutrition, an empty receipt and the
    /// photo older builds stored. Every receipt must open on the first tap, every time.
    @MainActor
    func testBrowsingReceiptHistoryDetailAndBuyAgain() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.uiTestSeedReceipts", "YES"]
        app.launch()
        let analytics = app.analyticsTab
        XCTAssertTrue(analytics.waitForExistence(timeout: 10))
        analytics.tap()
        for section in ["Overview", "Spending", "Categories", "Stores", "Items", "Nutrition", "Points", "Household"] {
            let tab = app.buttons[section].firstMatch
            if tab.waitForExistence(timeout: 3), tab.isHittable { tab.tap() }
        }
        app.buttons["Overview"].firstMatch.tap()

        for pass in 1...2 {
            openReceipts(in: app)
            let superstore = receiptCard("UI Test Superstore", in: app)
            XCTAssertTrue(superstore.waitForExistence(timeout: 10))
            XCTAssertTrue(superstore.label.contains("16 items"), "A line iCloud mirrored twice counts once")
            capture("Receipts history \(pass)", app: app)
            openDetail(superstore, store: "UI Test Superstore", in: app)
            XCTAssertTrue(app.staticTexts["Clubcard Price Saving"].exists)
            capture("Receipt detail \(pass)", app: app)
            let buyAgain = app.buttons["Buy Again…"]
            for _ in 0..<10 where !(buyAgain.exists && buyAgain.isHittable) {
                scrollDetail(of: "UI Test Superstore", in: app)
            }
            XCTAssertTrue(buyAgain.waitForExistence(timeout: 5))
            buyAgain.tap()
            let sheetBar = app.navigationBars["Buy Again"]
            let noList = app.staticTexts["No List to Add To"]
            XCTAssertTrue(sheetBar.waitForExistence(timeout: 5) || noList.exists)
            capture("Buy Again from receipt \(pass)", app: app)
            if sheetBar.exists { app.barButton("Cancel", in: sheetBar).tap() } else { app.buttons["Done"].tap() }
            goBack(to: "Receipts", in: app)

            for store in ["UI Test Empty Receipt", "UI Test Corner Shop"] {
                let card = receiptCard(store, in: app)
                XCTAssertTrue(card.waitForExistence(timeout: 5))
                openDetail(card, store: store, in: app)
                scrollDetail(of: store, in: app)
                goBack(to: "Receipts", in: app)
            }

            app.buttons["Sort Receipts"].firstMatch.tap()
            app.buttons["Highest Total"].firstMatch.tap()

            // Deleting from the detail returns to a history that no longer shows it.
            let corner = receiptCard("UI Test Corner Shop", in: app)
            XCTAssertTrue(corner.waitForExistence(timeout: 5))
            openDetail(corner, store: "UI Test Corner Shop", in: app)
            let deleteReceipt = app.buttons["Delete Receipt"]
            for _ in 0..<8 where !(deleteReceipt.exists && deleteReceipt.isHittable) {
                scrollDetail(of: "UI Test Corner Shop", in: app)
            }
            deleteReceipt.tap()
            app.alerts.buttons["Delete"].tap()
            XCTAssertTrue(app.navigationBars["Receipts"].waitForExistence(timeout: 5))
            XCTAssertTrue(corner.waitForNonExistence(timeout: 5))
            XCTAssertTrue(superstore.exists)

            let search = app.searchFields.firstMatch
            if !search.exists { app.dragContent(below: app.navigationBars["Receipts"], by: 0.4) }
            XCTAssertTrue(search.waitForExistence(timeout: 5))
            search.tap()
            search.typeText("bananas")
            XCTAssertTrue(superstore.waitForExistence(timeout: 5))
            openDetail(superstore, store: "UI Test Superstore", in: app)
            goBack(to: "Receipts", in: app)
            XCTAssertEqual(app.state, .runningForeground)

            // Relaunch the same store: the seed restores the deleted receipt.
            app.sendToBackground()
            app.terminate()
            app.launch()
            XCTAssertTrue(analytics.waitForExistence(timeout: 10))
            analytics.tap()
        }
    }

    /// FL2-S6, FL2-S7: a search nothing matches says so, and a receipt card reads as one line.
    @MainActor
    func testReceiptSearchWithNoMatchSaysSoAndCardsReadAsOneLine() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.uiTestSeedReceipts", "YES"]
        app.launch()
        let analytics = app.analyticsTab
        XCTAssertTrue(analytics.waitForExistence(timeout: 10))
        analytics.tap()
        openReceipts(in: app)
        let superstore = receiptCard("UI Test Superstore", in: app)
        XCTAssertTrue(superstore.waitForExistence(timeout: 10))
        XCTAssertTrue(superstore.label.hasPrefix("UI Test Superstore, "), superstore.label)
        XCTAssertFalse(superstore.label.contains("·"))
        let search = app.searchFields.firstMatch
        if !search.exists { app.dragContent(below: app.navigationBars["Receipts"], by: 0.4) }
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText("zzzqqq")
        XCTAssertTrue(app.staticTexts["No Results for \u{201C}zzzqqq\u{201D}"].waitForExistence(timeout: 5))
        XCTAssertTrue(superstore.waitForNonExistence(timeout: 5))
    }

    /// One tap opens the detail, and back returns to the history it came from.
    @MainActor
    private func openDetail(_ card: XCUIElement, store: String, in app: XCUIApplication) {
        card.tap()
        // The detail's bar reads "Receipt"; the store's name is in the header card, and "Items" heads the lines.
        let detail = app.navigationBars["Receipt"]
        XCTAssertTrue(detail.waitForExistence(timeout: 5), "\(store) didn't open on the first tap")
        let header = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", store)).firstMatch
        XCTAssertTrue(header.waitForExistence(timeout: 5), "\(store)'s header card")
        // `.textCase(.uppercase)` may reach accessibility as "ITEMS", so match either case.
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label ==[c] %@", "Items")).firstMatch.waitForExistence(timeout: 5))
    }

    /// Scrolls a receipt's detail a screen further down.
    @MainActor
    private func scrollDetail(of store: String, in app: XCUIApplication) {
        app.dragContent(below: app.navigationBars["Receipt"], by: -0.5)
    }

    @MainActor
    private func goBack(to title: String, in app: XCUIApplication) {
        app.buttons["BackButton"].firstMatch.tap()
        XCTAssertTrue(app.navigationBars[title].waitForExistence(timeout: 5))
    }

    @MainActor
    private func openReceipts(in app: XCUIApplication) {
        let receipts = app.buttons["Receipts"].firstMatch
        XCTAssertTrue(receipts.waitForExistence(timeout: 5))
        receipts.tap()
    }

    @MainActor
    private func receiptCard(_ store: String, in app: XCUIApplication) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label CONTAINS %@", store)).firstMatch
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

    // MARK: Accessibility (simplify run TB7, IOS-T40, IOS-T41)

    private static let largestText = ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]
    private static let rightToLeft = ["-AppleTextDirection", "YES", "-NSForceRightToLeftWritingDirection", "YES"]

    /// Right to left, the list rows mirror: a list is deleted by swiping it right (the trailing edge is now the left), a
    /// swipe left does nothing, and an item's checkbox sits on the right with its name to the left of it.
    @MainActor
    func testListRowsAndSwipeRightToLeft() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery",
                               "-clearlist.tipShownCount", "9"] + Self.rightToLeft
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 30))
        create.tap()
        let listName = "RTL \(UUID().uuidString.prefix(8))"
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText(listName)
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        addItem.typeText("Milk\n")
        app.closeKeyboard()
        let milk = checkbox(for: "Milk", in: app)
        XCTAssertTrue(milk.waitForExistence(timeout: 5))
        let milkName = app.staticTexts["Milk"].firstMatch
        XCTAssertTrue(milkName.exists)
        let width = app.windows.firstMatch.frame.width
        XCTAssertGreaterThan(milk.frame.midX, width / 2, "The checkbox leads, on the right")
        XCTAssertLessThan(milkName.frame.midX, milk.frame.midX, "The name follows it to the left")
        capture("List with an item, right to left", app: app)
        milk.tap()
        XCTAssertTrue(app.buttons["Show collected items"].waitForExistence(timeout: 5), "Checking the item still works")
        app.backToLists()

        let card = app.buttons["list-\(listName)"]
        let undo = app.buttons["undo-delete"]
        XCTAssertTrue(card.waitForExistence(timeout: 5))
        capture("Lists, right to left", app: app)
        card.swipeLeft()
        XCTAssertFalse(undo.waitForExistence(timeout: 2), "A swipe left isn't the delete swipe right to left")
        XCTAssertTrue(card.exists)
        swipeToDelete(card, undo: undo, in: app, towardsRight: true)
        XCTAssertTrue(undo.waitForExistence(timeout: 5), "Swiping right deletes")
        XCTAssertTrue(card.waitForNonExistence(timeout: 5))
        capture("Deleted list with Undo, right to left", app: app)
        undo.tap()
        XCTAssertTrue(card.waitForExistence(timeout: 5), "Undo puts the list back")
    }

    /// Shopping mode at the largest text size: the first row, the count and both buttons stay on screen and
    /// reachable, and Done Shopping still asks before it ends.
    @MainActor
    func testShoppingModeAtAXXXL() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery",
                               "-clearlist.tipShownCount", "9"] + Self.largestText
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 30))
        create.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("AX Shop \(UUID().uuidString.prefix(6))")
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        for item in ["Semi-skimmed organic milk", "Bread"] {
            addItem.tap()
            addItem.typeText(item + "\n")
        }
        app.closeKeyboard()
        app.startSoloShopping()
        let close = app.buttons["Close Shopping Mode"]
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        XCTAssertTrue(close.isHittable, "Close stays reachable")
        let window = app.windows.firstMatch.frame
        let milk = app.staticTexts["Semi-skimmed organic milk"].firstMatch
        XCTAssertTrue(milk.waitForExistence(timeout: 5), "The whole name is read")
        XCTAssertTrue(window.contains(CGPoint(x: milk.frame.midX, y: milk.frame.midY)), "The first row is on screen")
        XCTAssertGreaterThanOrEqual(milk.frame.minX, window.minX - 1)
        XCTAssertLessThanOrEqual(milk.frame.maxX, window.maxX + 1)
        XCTAssertTrue(app.staticTexts["0 of 2 items"].exists, "The count shows")
        capture("Shopping mode, largest text", app: app)
        let done = app.buttons["Done Shopping"]
        app.reveal(done)
        XCTAssertTrue(done.isHittable, "Done Shopping can be reached")
        done.tap()
        let keep = app.buttons["Keep Shopping"].firstMatch
        XCTAssertTrue(keep.waitForExistence(timeout: 5), "Done Shopping asks before ending")
        XCTAssertTrue(keep.isHittable)
        // FL2-S1: the dim behind the summary is no second "Keep Shopping" for a screen reader.
        XCTAssertEqual(app.buttons.matching(identifier: "Keep Shopping").count, 1)
        capture("Done Shopping, largest text", app: app)
        keep.tap()
        XCTAssertTrue(close.waitForExistence(timeout: 5))
        close.tap()
        XCTAssertTrue(addItem.waitForExistence(timeout: 5), "Closing returns to the list")
    }

    /// Item Details at the largest text size: the name field, the quantity steppers, the notes and Done are all
    /// reachable after scrolling, and the stepper still changes the quantity.
    @MainActor
    func testItemDetailAtAXXXL() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.defaultListType", "grocery",
                               "-clearlist.tipShownCount", "9"] + Self.largestText
        app.launch()
        let create = app.buttons["new-list"]
        XCTAssertTrue(create.waitForExistence(timeout: 30))
        create.tap()
        let name = app.textFields["new-list-name"]
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText("AX Item \(UUID().uuidString.prefix(6))")
        app.buttons["create-list"].tapWhenStill()
        let addItem = app.textFields["add-item"]
        XCTAssertTrue(addItem.waitForExistence(timeout: 5))
        addItem.tap()
        addItem.typeText("Wholemeal bread\n")
        app.closeKeyboard()
        let row = app.staticTexts["Wholemeal bread"].firstMatch
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        row.tap()
        let bar = app.navigationBars["Item Details"]
        XCTAssertTrue(bar.waitForExistence(timeout: 5))
        let field = app.itemNameField
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        XCTAssertEqual(field.value as? String, "Wholemeal bread")
        let done = app.barButton("Done", in: bar)
        XCTAssertTrue(done.isHittable, "Done stays reachable")
        capture("Item Details, largest text", app: app)
        let increase = app.buttons["Increase Quantity"]
        app.reveal(increase)
        XCTAssertTrue(increase.isHittable)
        XCTAssertTrue(app.staticTexts["1"].exists, "A new item's quantity is 1")
        increase.tap()
        XCTAssertTrue(app.staticTexts["2"].waitForExistence(timeout: 5), "The stepper raises it to 2")
        let notes = app.descendants(matching: .any)["item-notes"].firstMatch
        app.reveal(notes)
        XCTAssertTrue(notes.isHittable, "The notes can be reached")
        capture("Item Details, notes, largest text", app: app)
        XCTAssertTrue(done.waitForExistence(timeout: 5))
        done.tap()
        XCTAssertTrue(addItem.waitForExistence(timeout: 5), "Done closes the sheet")
    }

    /// The share sheet at the largest text size (`-ClearlistGallery sharesheet`): both links and the members can be reached
    /// by scrolling, keep their whole text, and Manage still opens.
    @MainActor
    func testShareSheetAtAXXXL() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-ClearlistGallery", "sharesheet", "-ClearlistStyle", "native"] + Self.largestText
        app.launch()
        XCTAssertTrue(app.navigationBars["Shared List"].waitForExistence(timeout: 30), "The seeded list's share sheet opens")
        let editorLink = labelled("Editor invite link", in: app)
        XCTAssertTrue(editorLink.waitForExistence(timeout: 10))
        XCTAssertTrue((editorLink.value as? String)?.hasPrefix("Single use · expires") == true, "\(String(describing: editorLink.value))")
        capture("Share sheet, largest text", app: app)
        let send = app.buttons["Send editor invite link"]
        app.reveal(send)
        XCTAssertTrue(send.isHittable, "The link can be sent")
        let jo = labelled("Jo, Viewer", in: app)
        app.reveal(jo)
        XCTAssertTrue(labelled("Alex (You), Owner", in: app).exists)
        XCTAssertTrue(labelled("Sam, Editor", in: app).exists)
        let manage = app.buttons["Manage Jo"]
        app.reveal(manage)
        XCTAssertTrue(manage.isHittable)
        capture("Share sheet, members, largest text", app: app)
        manage.tap()
        // Manage's menu: the two roles and Remove from List, each reachable at this size.
        let remove = app.buttons["Remove from List"].firstMatch
        XCTAssertTrue(remove.waitForExistence(timeout: 5), "Manage Jo opens its menu")
        for choice in ["Can add & check items", "View only", "Remove from List"] {
            // At this size the menu is taller than the screen and scrolls: a choice below its edge is reached by
            // scrolling the menu, as a person would, and only a choice that scrolling can't bring in fails.
            var scrolls = 0
            while !app.buttons[choice].firstMatch.isHittable, scrolls < 4 {
                app.buttons["View only"].firstMatch.swipeUp()
                scrolls += 1
            }
            XCTAssertTrue(app.buttons[choice].firstMatch.isHittable, "\(choice) can be reached")
        }
    }

    /// Receipt review at the largest text size (`-ClearlistGallery receiptsplit`): the lines, Save Receipt and Cancel can be
    /// reached by scrolling, and Save Receipt still goes on to the check-off question.
    @MainActor
    func testReceiptReviewAtAXXXL() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-clearlist.uiTestTapWindow", "0.2", "-ClearlistGallery", "receiptsplit",
                               "-ClearlistStyle", "native"] + Self.largestText
        app.launch()
        let save = app.buttons["Save Receipt"]
        XCTAssertTrue(save.waitForExistence(timeout: 20), "The review of the read receipt opens")
        capture("Receipt review, largest text", app: app)
        let milk = app.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS %@", "Milk")).firstMatch
        app.reveal(milk)
        XCTAssertTrue(milk.isHittable, "A line can be reached")
        app.reveal(save)
        XCTAssertTrue(save.isHittable, "Save Receipt can be reached")
        capture("Receipt review, Save, largest text", app: app)
        save.tap()
        XCTAssertTrue(app.alerts["Check Off Grocery Items?"].waitForExistence(timeout: 10), "Saving goes on to check-off")
    }

    // MARK: The share sheet (simplify run TB4, IOS-T29)

    /// The share sheet of a shared list this account owns, with no server (`-ClearlistGallery sharesheet`: "Team shop"
    /// seeded in memory; the device's account is Alex, the owner; Sam is an editor and Jo a viewer; an editor link made
    /// on this phone and a view-only one made on another device). Both links are listed, and only the one made here
    /// can be sent. Swiping the editor link and tapping Revoke removes it, and the other link stays. The members are
    /// listed with their roles, and only the others can be managed.
    @MainActor
    func testShareSheetListsMembersAndRevokesInvite() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-ClearlistGallery", "sharesheet", "-ClearlistStyle", "native"]
        app.launch()
        XCTAssertTrue(app.navigationBars["Shared List"].waitForExistence(timeout: 30), "The seeded list's share sheet opens")
        XCTAssertFalse(app.staticTexts["Sign In to Share Lists"].exists, "It opens as the seeded account, signed in")

        let editorLink = labelled("Editor invite link", in: app)
        let viewerLink = labelled("View-only invite link", in: app)
        XCTAssertTrue(editorLink.waitForExistence(timeout: 10), "The editor link is listed")
        XCTAssertTrue((editorLink.value as? String)?.hasPrefix("Single use · expires") == true, "\(String(describing: editorLink.value))")
        XCTAssertTrue(app.buttons["Send editor invite link"].exists, "The link made here can be sent")
        XCTAssertTrue(viewerLink.exists, "The view-only link is listed")
        XCTAssertEqual(viewerLink.value as? String, "Created on another device · revoke and make a new one here")
        XCTAssertFalse(app.buttons["Send view-only invite link"].exists, "A link made elsewhere can't be sent from here")
        capture("Share sheet: two links", app: app)

        XCTAssertTrue(app.waitUntilSettledInView(editorLink), "The editor link is on screen")
        editorLink.swipeLeft()
        let revoke = app.buttons["Revoke"].firstMatch
        XCTAssertTrue(revoke.waitForExistence(timeout: 5), "Swiping a link offers Revoke")
        revoke.tap()
        XCTAssertTrue(waitForShareSheet(timeout: 10) { !editorLink.exists }, "The revoked link is gone")
        XCTAssertTrue(viewerLink.exists, "The other link stays")
        XCTAssertFalse(app.buttons["Send editor invite link"].exists)
        XCTAssertFalse(app.alerts["Couldn't Revoke Link"].exists, "Revoking didn't fail")
        capture("Share sheet: the editor link revoked", app: app)

        let jo = labelled("Jo, Viewer", in: app)
        revealShareRow(jo, in: app)
        XCTAssertTrue(labelled("Alex (You), Owner", in: app).exists, "The owner is this account")
        XCTAssertTrue(labelled("Sam, Editor", in: app).exists)
        XCTAssertTrue(app.buttons["Manage Sam"].exists && app.buttons["Manage Jo"].exists, "The other members can be managed")
        XCTAssertEqual(app.buttons["Manage Sam"].value as? String, "Editor")
        XCTAssertEqual(app.buttons["Manage Jo"].value as? String, "Viewer")
        XCTAssertFalse(app.buttons["Manage Alex"].exists, "The owner doesn't manage themselves")
        capture("Share sheet: members", app: app)
    }

    /// The element whose accessibility label is `label` (each share sheet row reads as one element).
    @MainActor
    private func labelled(_ label: String, in app: XCUIApplication) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", label)).firstMatch
    }

    /// Swipes up (opening the sheet to its large height, then scrolling) until `target` is on screen. Never down: at
    /// the top of a sheet's content that would close it.
    @MainActor
    private func revealShareRow(_ target: XCUIElement, in app: XCUIApplication) {
        let height = app.windows.firstMatch.frame.height
        for _ in 0..<6 {
            if target.exists, target.isHittable, target.frame.midY < height * 0.8 { return }
            app.swipeUp()
        }
        XCTAssertTrue(target.exists && target.isHittable, "\(target) can be reached")
    }

    @MainActor
    private func waitForShareSheet(timeout: TimeInterval, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.1))
        }
        return condition()
    }
}
