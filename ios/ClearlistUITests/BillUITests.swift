import XCTest

/// Scan and split bills (holiday plan M7, docs/plans/designs/M7-bills.md §8.2), without the camera: a bill is typed
/// in (Enter Bill Manually) as a personal bill, so nothing reaches a server. Each test uses its own restaurant
/// name, because the app's store outlives a test.
final class BillUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // MARK: Tests

    /// Cancel on a bill with a line in it asks first (Keep Editing stays); a blank bill closes at once.
    @MainActor
    func testCancellingABillWithLinesAsksBeforeDiscarding() {
        let app = launch()
        let place = restaurant("Discard")
        newBillFromReceipts(in: app)
        fillBill(place, lines: [("Pasta", 1, "12.00")], guest: nil, in: app)
        element(app, "bill-cancel").tap()
        let discard = app.buttons["Discard Bill"]
        XCTAssertTrue(discard.waitForExistence(timeout: 5), "Cancel asks before throwing the bill away")
        XCTAssertTrue(app.staticTexts["Discard This Bill?"].exists)
        // As a popover over the toolbar button the dialog has no Cancel row: tapping away is Keep Editing.
        let keep = app.buttons["Keep Editing"]
        if keep.exists { keep.tap() } else { app.otherElements["PopoverDismissRegion"].firstMatch.tap() }
        XCTAssertTrue(waitUntil { !discard.exists }, "Keep Editing closes the question")
        // The form can have scrolled the restaurant field off the top (a lazy row then doesn't exist), so it is scrolled back first.
        app.reveal(app.textFields["bill-merchant"], above: true)
        XCTAssertTrue(app.textFields["bill-merchant"].waitForExistence(timeout: 5), "Keep Editing stays in the editor")
        element(app, "bill-cancel").tap()
        XCTAssertTrue(discard.waitForExistence(timeout: 5))
        discard.tap()
        XCTAssertTrue(waitUntil { !app.textFields["bill-merchant"].exists }, "Discard Bill closes the editor")
    }

    /// Receipts ▸ Split a Bill ▸ Enter Bill Manually: two lines and a guest, claimed by tapping, for You and then for Sam.
    @MainActor
    func testManualBillSplitsBetweenYouAndAGuest() {
        let app = launch()
        let place = restaurant("Pasta")
        newBillFromReceipts(in: app)
        fillBill(place, lines: [("Pasta", 1, "12.00"), ("Wine", 2, "30.00")], guest: "Sam", in: app)
        capture("Editor", app: app)
        save(in: app)

        XCTAssertTrue(element(app, "bill-compliance").waitForExistence(timeout: 10), "The claim screen opens on the saved bill")
        XCTAssertEqual(element(app, "bill-compliance").label, "Calculated from the lines you entered; check before paying.",
                       "A typed bill has no receipt to quote")
        capture("Claim screen, nothing claimed", app: app)
        XCTAssertTrue(element(app, "bill-progress").label.contains("0.00 of"), element(app, "bill-progress").label)

        line("Pasta", in: app).tap()
        XCTAssertTrue(waitUntil { self.element(app, "bill-your-total").label.hasPrefix("Your total ") &&
            self.element(app, "bill-your-total").label.contains("12.00") }, element(app, "bill-your-total").label)
        XCTAssertEqual(line("Pasta", in: app).value as? String, "You have 1 of 1")

        // A manager claims for a guest: Claiming For ▸ Sam, then two taps take both glasses.
        element(app, "bill-claiming-for-Sam").tap()
        line("Wine", in: app).tap()
        line("Wine", in: app).tap()
        XCTAssertTrue(waitUntil { self.line("Wine", in: app).value as? String == "Sam has 2 of 2" },
                      line("Wine", in: app).value as? String ?? "")
        XCTAssertTrue(element(app, "bill-your-total").label.hasPrefix("Sam's total "), element(app, "bill-your-total").label)
        XCTAssertTrue(element(app, "bill-your-total").label.contains("30.00"), element(app, "bill-your-total").label)
        let progress = element(app, "bill-progress").label
        XCTAssertTrue(progress.contains("42.00 of") && progress.hasSuffix("42.00 claimed"), progress)
        capture("Claim screen, everything claimed", app: app)
    }

    /// Long-press ▸ Share Among splits a line evenly between the people chosen.
    @MainActor
    func testShareAmongSplitsALineBetweenThePeopleChosen() {
        let app = launch()
        let place = restaurant("Share")
        newBillFromReceipts(in: app)
        fillBill(place, lines: [("Cake", 1, "10.00")], guest: "Sam", in: app)
        save(in: app)
        XCTAssertTrue(line("Cake", in: app).waitForExistence(timeout: 10))

        line("Cake", in: app).press(forDuration: 1.0)
        let share = app.buttons["Share Among…"]
        XCTAssertTrue(share.waitForExistence(timeout: 5), "The long-press menu offers Share Among")
        share.tap()
        XCTAssertTrue(element(app, "bill-share-confirm").waitForExistence(timeout: 5))
        element(app, "bill-share-among-Sam").tap()
        capture("Share Among sheet", app: app)
        element(app, "bill-share-confirm").tap()
        XCTAssertTrue(waitUntil { self.line("Cake", in: app).value as? String == "You have ½ of 1" },
                      line("Cake", in: app).value as? String ?? "")

        // Everyone's Totals lists the two halves.
        element(app, "bill-menu").tap()
        element(app, "bill-people").tap()
        XCTAssertTrue(app.navigationBars["Everyone's Totals"].waitForExistence(timeout: 5))
        XCTAssertTrue(element(app, "bill-people-You").exists)
        XCTAssertTrue(element(app, "bill-people-Sam").exists)
        XCTAssertTrue(element(app, "bill-people-Sam").label.contains("5.00"), element(app, "bill-people-Sam").label)
        capture("Everyone's Totals", app: app)
        app.barButton("Done", in: app.navigationBars["Everyone's Totals"]).tap()
        XCTAssertTrue(line("Cake", in: app).waitForExistence(timeout: 5))
    }

    /// "I didn't have any" (M9.10): Sam says he had none of the Wine, so Split the Rest Evenly gives You the Wine
    /// and shares the Pasta. Claiming For ▸ Sam, the None capsule, then Options ▸ Split the Rest Evenly.
    @MainActor
    func testHadNoneLeavesYouOutOfSplitTheRest() {
        let app = launch()
        let place = restaurant("None")
        newBillFromReceipts(in: app)
        fillBill(place, lines: [("Wine", 1, "30.00"), ("Pasta", 1, "12.00")], guest: "Sam", in: app)
        save(in: app)
        XCTAssertTrue(element(app, "bill-compliance").waitForExistence(timeout: 10), "The claim screen opens on the saved bill")

        element(app, "bill-claiming-for-Sam").tap()
        let none = element(app, "bill-had-none-Wine")
        XCTAssertTrue(none.waitForExistence(timeout: 5), "A line with parts left offers None for the person claiming")
        none.tap()
        XCTAssertTrue(waitUntil { self.line("Wine", in: app).value as? String == "Sam didn't have any, 1 unclaimed" },
                      line("Wine", in: app).value as? String ?? "")
        XCTAssertTrue(element(app, "bill-had-none-Wine").isSelected, "The capsule shows the mark")
        capture("Sam had none of the wine", app: app)

        element(app, "bill-menu").tap()
        let splitRest = element(app, "bill-split-rest")
        XCTAssertTrue(splitRest.waitForExistence(timeout: 5), "Split the Rest Evenly is offered")
        XCTAssertTrue(waitUntil { splitRest.isHittable }, "The menu has settled")
        splitRest.tap()
        let alert = app.alerts["Split the Rest Evenly?"]
        XCTAssertTrue(alert.waitForExistence(timeout: 5))
        XCTAssertTrue(alert.staticTexts.allElementsBoundByIndex.contains {
            $0.label.contains("leaving out anyone who didn't have a line.")
        }, "The message says people who had none are left out")
        alert.buttons["Split Evenly"].tap()

        element(app, "bill-claiming-for-You").tap()
        XCTAssertTrue(waitUntil { self.element(app, "bill-your-total").label == "Your total £36.00" ||
            self.element(app, "bill-your-total").label.contains("36.00") }, element(app, "bill-your-total").label)
        let progress = element(app, "bill-progress").label
        XCTAssertTrue(progress.contains("42.00 of") && progress.hasSuffix("42.00 claimed"), progress)
        XCTAssertEqual(line("Wine", in: app).value as? String, "You have 1 of 1", "You took the wine Sam had none of")
    }

    /// Closing a bill makes it read-only (taps change nothing) until it is reopened; the bills list shows it closed.
    @MainActor
    func testClosedBillIsReadOnlyAndShowsInTheBillsList() {
        let app = launch()
        let place = restaurant("Close")
        newBillFromReceipts(in: app)
        fillBill(place, lines: [("Soup", 1, "8.00"), ("Bread", 1, "3.00")], guest: nil, in: app)
        save(in: app)
        XCTAssertTrue(line("Soup", in: app).waitForExistence(timeout: 10))
        line("Soup", in: app).tap()
        XCTAssertTrue(waitUntil { self.line("Soup", in: app).value as? String == "You have 1 of 1" })

        element(app, "bill-menu").tap()
        XCTAssertTrue(element(app, "bill-split-rest").waitForExistence(timeout: 5), "Bread is unclaimed, so the rest can be split")
        element(app, "bill-close").tap()
        let confirm = app.alerts.buttons["Close Bill"]
        XCTAssertTrue(confirm.waitForExistence(timeout: 5), "Closing with something unclaimed asks first")
        confirm.tap()
        XCTAssertTrue(element(app, "bill-closed").waitForExistence(timeout: 5))
        capture("Claim screen, closed", app: app)
        line("Soup", in: app).tap()
        line("Bread", in: app).tap()
        XCTAssertEqual(line("Soup", in: app).value as? String, "You have 1 of 1", "A closed bill doesn't change")
        XCTAssertEqual(line("Bread", in: app).value as? String, "You have 0 of 1, 1 unclaimed")

        // Done, then Receipts ▸ Bills: the row says Closed.
        element(app, "bill-done").tap()
        let bills = element(app, "receipts-bills")
        XCTAssertTrue(bills.waitForExistence(timeout: 10), "Receipts shows a Bills row once there are bills")
        bills.tap()
        let row = element(app, "bill-row-\(place)")
        XCTAssertTrue(row.waitForExistence(timeout: 5))
        XCTAssertTrue(row.label.contains("Closed"), row.label)
        capture("Bills list", app: app)

        // Open it from the list, reopen it, and delete it.
        row.tap()
        XCTAssertTrue(element(app, "bill-closed").waitForExistence(timeout: 5))
        element(app, "bill-menu").tap()
        element(app, "bill-reopen").tap()
        XCTAssertTrue(element(app, "bill-closed").waitForNonExistence(timeout: 5), "Reopened")
        line("Bread", in: app).tap()
        XCTAssertTrue(waitUntil { self.line("Bread", in: app).value as? String == "You have 1 of 1" }, "Claims work again")
        element(app, "bill-menu").tap()
        // The destructive row can lose its identifier when the menu is a popover (the wide Duo), so it is found by its title too.
        let deleteRow = element(app, "bill-delete")
        if deleteRow.waitForExistence(timeout: 3) { deleteRow.tap() } else { app.buttons["Delete Bill"].firstMatch.tap() }
        let delete = app.alerts.buttons["Delete Bill"]
        XCTAssertTrue(delete.waitForExistence(timeout: 5))
        delete.tap()
        XCTAssertTrue(element(app, "bill-row-\(place)").waitForNonExistence(timeout: 10), "The deleted bill leaves the list")
    }

    /// A bill is edited from the claim screen: the restaurant's name changes the title.
    @MainActor
    func testEditingABillChangesItsDetails() {
        let app = launch()
        let place = restaurant("Edit")
        newBillFromReceipts(in: app)
        fillBill(place, lines: [("Tea", 1, "3.00")], guest: nil, in: app)
        save(in: app)
        XCTAssertTrue(line("Tea", in: app).waitForExistence(timeout: 10))
        XCTAssertTrue(app.navigationBars[place].exists, "The title is the restaurant")

        element(app, "bill-menu").tap()
        element(app, "bill-edit").tap()
        let merchant = app.textFields["bill-merchant"]
        XCTAssertTrue(merchant.waitForExistence(timeout: 5))
        XCTAssertEqual(merchant.value as? String, place)
        merchant.tap()
        merchant.typeText(" 2")
        reveal(element(app, "bill-line-total-0"), in: app)
        let price = app.textFields["bill-line-total-0"]
        price.coordinate(withNormalizedOffset: CGVector(dx: 0.97, dy: 0.5)).tap()
        price.typeText(String(repeating: XCUIKeyboardKey.delete.rawValue, count: 8) + "5.50")
        capture("Editor, editing a saved bill", app: app)
        save(in: app)
        XCTAssertTrue(app.navigationBars["\(place) 2"].waitForExistence(timeout: 10), "The new name is the title")
        XCTAssertTrue(waitUntil { self.line("Tea", in: app).label.contains("5.50") }, line("Tea", in: app).label)
    }

    /// From a list's More menu: Scan Bill opens the same scanner, and Bills (n) lists what was saved there.
    @MainActor
    func testListMenuScansAndListsItsBills() {
        let app = launch()
        let place = restaurant("List")
        let list = "UI Bills \(UUID().uuidString.prefix(6))"
        createList(list, in: app)
        openListMenu(in: app)
        XCTAssertFalse(element(app, "list-bills").exists, "No Bills entry while the list has none")
        let scan = element(app, "list-scan-bill")
        XCTAssertTrue(scan.waitForExistence(timeout: 5), "A personal list can always start a bill")
        scan.tap()
        let manual = element(app, "scanner-bill-manual")
        XCTAssertTrue(manual.waitForExistence(timeout: 5))
        XCTAssertTrue(app.navigationBars["Scan Bill"].exists)
        manual.tap()
        fillBill(place, lines: [("Fries", 1, "4.00")], guest: nil, in: app)
        save(in: app)
        XCTAssertTrue(line("Fries", in: app).waitForExistence(timeout: 10), "The claim screen opens after the scanner closes")
        element(app, "bill-done").tap()

        openListMenu(in: app)
        let bills = element(app, "list-bills")
        XCTAssertTrue(bills.waitForExistence(timeout: 5))
        XCTAssertEqual(bills.label, "Bills (1)")
        bills.tap()
        XCTAssertTrue(app.navigationBars["Bills"].waitForExistence(timeout: 5))
        XCTAssertTrue(element(app, "bill-row-\(place)").waitForExistence(timeout: 5))
        XCTAssertTrue(element(app, "bills-scan").exists)
        XCTAssertTrue(element(app, "bills-add").exists)
    }

    /// The claim screen at the largest accessibility text size: the total card and the first row stay usable.
    @MainActor
    func testClaimScreenAtLargestTextSize() {
        let app = launch(extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        let place = restaurant("Large")
        newBillFromReceipts(in: app)
        fillBill(place, lines: [("Pasta", 1, "12.00"), ("Wine", 2, "30.00")], guest: "Sam", in: app)
        capture("Editor at the largest text size", app: app)
        save(in: app)
        XCTAssertTrue(line("Pasta", in: app).waitForExistence(timeout: 10))
        reveal(line("Pasta", in: app), in: app)
        XCTAssertTrue(line("Pasta", in: app).isHittable, "The first row is hittable once scrolled to")
        capture("Claim screen at the largest text size, before claiming", app: app)
        // "I didn't have any" (M9.10) at this size: the None capsule sits inside its row (under the total, which the
        // stacked layout puts under the name), keeps its 44-point target, and marks and unmarks.
        let row = line("Pasta", in: app)
        let none = element(app, "bill-had-none-Pasta")
        XCTAssertTrue(none.waitForExistence(timeout: 5), "None is offered on a line with parts left")
        reveal(none, in: app)
        XCTAssertTrue(none.isHittable, "The capsule can be tapped")
        XCTAssertTrue(row.frame.contains(none.frame), "The capsule sits inside its row: \(none.frame) in \(row.frame)")
        XCTAssertGreaterThanOrEqual(none.frame.width, 44, "\(none.frame)")
        XCTAssertGreaterThanOrEqual(none.frame.height, 44, "\(none.frame)")
        none.tap()
        XCTAssertTrue(waitUntil { row.value as? String == "You didn't have any, 1 unclaimed" }, row.value as? String ?? "")
        XCTAssertTrue(none.isSelected, "The capsule shows the mark")
        XCTAssertTrue(row.frame.contains(none.frame), "Marked, it still sits inside its row: \(none.frame) in \(row.frame)")
        capture("Claim screen at the largest text size, None marked", app: app)
        none.tap()
        XCTAssertTrue(waitUntil { row.value as? String == "You have 0 of 1, 1 unclaimed" }, row.value as? String ?? "")
        XCTAssertFalse(none.isSelected, "Undone")
        reveal(row, in: app)
        line("Pasta", in: app).tap()
        let total = element(app, "bill-your-total")
        XCTAssertTrue(waitUntil { total.label.contains("12.00") }, total.label)
        XCTAssertTrue(total.isHittable, "The total card is on screen")
        capture("Claim screen at the largest text size", app: app)
    }

    /// The claim screen laid out right to left (a pseudo-language): nothing is clipped or overlaps.
    @MainActor
    func testClaimScreenRightToLeft() {
        let app = launch(extra: ["-AppleTextDirection", "YES", "-NSForceRightToLeftWritingDirection", "YES"])
        let place = restaurant("RTL")
        newBillFromReceipts(in: app)
        fillBill(place, lines: [("Pasta", 1, "12.00"), ("Wine", 2, "30.00")], guest: "Sam", in: app)
        capture("Editor, right to left", app: app)
        save(in: app)
        XCTAssertTrue(line("Pasta", in: app).waitForExistence(timeout: 10))
        line("Pasta", in: app).tap()
        XCTAssertTrue(waitUntil { self.element(app, "bill-your-total").label.contains("12.00") })
        capture("Claim screen, right to left", app: app)
    }

    // MARK: Helpers

    /// A restaurant name no other test (or earlier run) used.
    private func restaurant(_ word: String) -> String { "\(word)\(UUID().uuidString.prefix(4))" }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    /// A line's row on the claim screen, by the line's name.
    private func line(_ name: String, in app: XCUIApplication) -> XCUIElement { element(app, "bill-line-\(name)") }

    @MainActor
    private func launch(extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-clearlist.uiTestTapWindow", "0.2"] + extra
        app.launch()
        return app
    }

    /// Analytics ▸ Receipts ▸ Split a Bill ▸ Enter Bill Manually.
    @MainActor
    private func newBillFromReceipts(in app: XCUIApplication) {
        let analytics = app.analyticsTab
        // The first launch after an install can sit on the welcome screen; go past it, then wait as long as it takes.
        if !analytics.waitForExistence(timeout: 15) {
            let skip = app.buttons["Continue Without Signing In"]
            if skip.exists { skip.tap() }
        }
        XCTAssertTrue(analytics.waitForExistence(timeout: 60))
        analytics.tap()
        let receipts = app.buttons["Receipts"].firstMatch
        XCTAssertTrue(receipts.waitForExistence(timeout: 10))
        receipts.tap()
        let split = element(app, "receipts-split-bill")
        XCTAssertTrue(split.waitForExistence(timeout: 10), "Receipts has a Split a Bill button")
        split.tap()
        let manual = element(app, "scanner-bill-manual")
        XCTAssertTrue(manual.waitForExistence(timeout: 10), "The picker offers Enter Bill Manually")
        manual.tap()
    }

    /// The editor, filled in: the restaurant, the lines (name, quantity, price), and a guest.
    @MainActor
    private func fillBill(_ place: String, lines: [(String, Int, String)], guest: String?, in app: XCUIApplication) {
        let merchant = app.textFields["bill-merchant"]
        XCTAssertTrue(merchant.waitForExistence(timeout: 10), "The editor opens")
        merchant.tap()
        merchant.typeText(place)
        for (index, entry) in lines.enumerated() {
            let add = element(app, "bill-add-line")
            reveal(add, in: app)
            add.tap()
            let name = app.textFields["bill-line-name-\(index)"]
            reveal(name, in: app)
            name.tap()
            name.typeText(entry.0)
            if entry.1 > 1 {
                let quantity = app.textFields["bill-line-quantity-\(index)"]
                reveal(quantity, in: app)
                quantity.doubleTap()
                quantity.typeText(String(entry.1))
            }
            let price = app.textFields["bill-line-total-\(index)"]
            reveal(price, in: app)
            price.tap()
            price.typeText(entry.2)
        }
        if let guest {
            let add = element(app, "bill-add-guest")
            reveal(add, in: app)
            add.tap()
            let field = app.alerts.textFields.firstMatch
            XCTAssertTrue(field.waitForExistence(timeout: 5))
            field.typeText(guest)
            // The alert can still be settling on the narrow Duo and swallow the tap, leaving it open: tap Add once more.
            let alert = app.alerts.firstMatch
            app.alerts.buttons["Add"].tap()
            if !alert.waitForNonExistence(timeout: 3), alert.exists { app.alerts.buttons["Add"].tap() }
        }
    }

    @MainActor
    private func save(in app: XCUIApplication) {
        let save = element(app, "bill-save")
        if !save.waitForExistence(timeout: 2) { app.dismissKeyboardByDragging() }
        XCTAssertTrue(save.waitForExistence(timeout: 5), "Save Bill is in the toolbar (the keyboard is away)")
        XCTAssertTrue(waitUntil { save.isEnabled }, "Save Bill is on once there is a line")
        save.tap()
    }

    /// Brings `target` on screen with held drags (see `XCUIApplication.reveal`).
    @MainActor
    private func reveal(_ target: XCUIElement, in app: XCUIApplication) {
        app.reveal(target)
    }

    /// Opens the list's More menu once its button has stopped moving: after Done the claim screen pops, and under
    /// machine load the pop is still animating when the next tap would land.
    @MainActor
    private func openListMenu(in app: XCUIApplication) {
        let more = app.buttons["More options"].firstMatch
        XCTAssertTrue(app.waitUntilSettledInView(more), "The list's More button is on screen")
        more.tap()
    }

    @MainActor
    private func createList(_ name: String, in app: XCUIApplication) {
        let newList = app.buttons["new-list"].firstMatch
        // The first launch after an install can sit on the welcome screen for a minute under load; this only waits
        // longer, it doesn't check less.
        XCTAssertTrue(newList.waitForExistence(timeout: 60))
        newList.tap()
        let field = app.textFields["new-list-name"]
        XCTAssertTrue(field.waitForExistence(timeout: 5))
        field.tap()
        field.typeText(name)
        app.buttons["create-list"].tap()
        XCTAssertTrue(app.textFields["add-item"].waitForExistence(timeout: 5), "Creating \(name) opens it")
    }

    @MainActor
    private func waitUntil(timeout: TimeInterval = 5, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.1))
        }
        return condition()
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
