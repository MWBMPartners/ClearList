import XCTest

/// Grocery splits (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7), without a camera or a
/// server: `-ClearlistGallery receiptsplit` opens a read receipt (milk, eggs, bread) for review on a shared list the device's
/// user, Alex, can bill on ("Split shop": Milk is Sam's, Eggs were added by Jo, Rice is unrelated), with the shared bills
/// and the list's members seeded in memory. Signed out, nothing is sent: the bill lives as this phone's own change.
final class GrocerySplitUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // MARK: Tests

    /// Save Receipt ▸ Skip check-off ▸ "Split this shop?" ▸ Split Receipt: the editor lists who had what (Milk Sam's, Eggs
    /// Jo's, Bread nobody's, 2 of 3 matched), Save Bill opens the claim screen, Done closes everything; then Receipt
    /// details ▸ Split This Receipt says it is already split, and Open Split shows that bill rather than making a second.
    @MainActor
    func testASplitReceiptBecomesABillAndASecondSplitOpensIt() {
        let app = launch()
        saveReceiptAndSplit(in: app)

        // The editor, with Who Had What from the matching.
        XCTAssertTrue(element(app, "bill-save").waitForExistence(timeout: 15), "The split sheet shows the editor")
        XCTAssertTrue(app.navigationBars["Split Receipt"].exists)
        let milk = element(app, "bill-assign-0")
        reveal(milk, in: app)
        XCTAssertEqual(milk.label, "Milk")
        XCTAssertEqual(milk.value as? String, "Sam")
        XCTAssertEqual(milk.elementType, .button, "One element a screen reader can open: the row is the menu's button")
        let eggs = element(app, "bill-assign-1")
        reveal(eggs, in: app)
        XCTAssertEqual(eggs.value as? String, "Jo")
        let bread = element(app, "bill-assign-2")
        reveal(bread, in: app)
        XCTAssertEqual(bread.value as? String, "Unclaimed")
        let note = element(app, "bill-split-matched")
        reveal(note, in: app)
        XCTAssertTrue(note.label.contains("2 of 3 lines matched to the list."), note.label)
        reveal(element(app, "bill-split-offline"), in: app)
        XCTAssertTrue(element(app, "bill-split-offline").exists, "The adders couldn't be asked, so names were used")
        capture("Split receipt, Who Had What", app: app)

        // Choosing for Bread: Everyone.
        reveal(bread, in: app)
        bread.tap()
        let everyone = app.buttons["Everyone"].firstMatch
        XCTAssertTrue(menuItemIsInView(everyone, in: app), "The menu opens with Everyone in view")
        everyone.tap()
        XCTAssertTrue(waitUntil { (bread.value as? String) == "Shared by 3" }, "\(String(describing: bread.value))")

        // Save: the claim screen of the new bill, with Done.
        let save = element(app, "bill-save")
        XCTAssertTrue(waitUntil { save.isEnabled })
        save.tap()
        XCTAssertTrue(element(app, "bill-line-Milk").waitForExistence(timeout: 10), "The saved bill's claim screen opens")
        XCTAssertTrue(element(app, "bill-line-Bread").exists)
        capture("Saved split, claim screen", app: app)
        let done = element(app, "bill-done")
        XCTAssertTrue(done.exists)
        done.tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !self.element(app, "bill-line-Milk").exists }, "Done closes the sheet")
        XCTAssertTrue(waitUntil(timeout: 10) { !app.buttons["Save Receipt"].exists }, "...and then the review")

        // Receipt details: Split This Receipt finds the bill already there.
        openReceiptDetails("Split Shop Tesco", in: app)
        let again = element(app, "receipt-detail-split")
        XCTAssertTrue(again.waitForExistence(timeout: 10), "Receipt details offers Split This Receipt")
        reveal(again, in: app)
        again.tap()
        let alert = app.alerts["This receipt is already split."]
        XCTAssertTrue(alert.waitForExistence(timeout: 10), "It isn't split a second time")
        capture("Receipt already split", app: app)
        alert.buttons["Open Split"].firstMatch.tap()
        XCTAssertTrue(element(app, "bill-line-Milk").waitForExistence(timeout: 10), "Open Split shows the bill already there")
        XCTAssertFalse(element(app, "bill-split-matching").exists)
        XCTAssertFalse(app.navigationBars["Split Receipt"].exists, "No second editor")
    }

    /// "Not Now" leaves the saved receipt as it was: the review closes and the receipt is in Receipts.
    @MainActor
    func testNotNowClosesTheReviewWithTheReceiptSaved() {
        let app = launch()
        let save = app.buttons["Save Receipt"]
        XCTAssertTrue(save.waitForExistence(timeout: 20), "The review of the read receipt opens")
        save.tap()
        skipCheckOff(in: app)
        let offer = app.alerts["Split this shop?"]
        XCTAssertTrue(offer.waitForExistence(timeout: 10), "A shared list you can bill gets the offer")
        XCTAssertTrue(offer.staticTexts["Items go to whoever they're assigned to, or whoever added them. You can check before saving."].exists)
        offer.buttons["Not Now"].firstMatch.tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !save.exists }, "Not Now closes the review")
        openReceiptDetails("Split Shop Tesco", in: app)
        XCTAssertTrue(element(app, "receipt-detail-split").waitForExistence(timeout: 10),
                      "The receipt can still be split from its details")
    }

    /// At the largest text size the rows stack their menu label under the name and the menu is a scrolling popover on
    /// the smaller phone: choosing Everyone for a line still works from where the row is scrolled to.
    @MainActor
    func testWhoHadWhatWorksAtTheLargestTextSize() {
        let app = launch(extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        saveReceiptAndSplit(in: app)
        XCTAssertTrue(element(app, "bill-save").waitForExistence(timeout: 15), "The split sheet shows the editor")
        let bread = element(app, "bill-assign-2")
        reveal(bread, in: app)
        XCTAssertEqual(bread.value as? String, "Unclaimed")
        capture("Who Had What at the largest text size", app: app)
        bread.tap()
        let everyone = app.buttons["Everyone"].firstMatch
        XCTAssertTrue(menuItemIsInView(everyone, in: app), "Everyone is in view in the menu")
        everyone.tap()
        XCTAssertTrue(waitUntil { (bread.value as? String) == "Shared by 3" }, "\(String(describing: bread.value))")
        capture("Who Had What, Bread shared, at the largest text size", app: app)
    }

    // MARK: Helpers

    @MainActor
    private func launch(extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-clearlist.uiTestTapWindow", "0.2", "-ClearlistGallery", "receiptsplit", "-ClearlistStyle", "native"] + extra
        app.launch()
        return app
    }

    /// The review ▸ Save Receipt ▸ Skip ▸ Split Receipt.
    @MainActor
    private func saveReceiptAndSplit(in app: XCUIApplication) {
        let save = app.buttons["Save Receipt"]
        XCTAssertTrue(save.waitForExistence(timeout: 20), "The review of the read receipt opens")
        save.tap()
        skipCheckOff(in: app)
        let offer = app.alerts["Split this shop?"]
        XCTAssertTrue(offer.waitForExistence(timeout: 10), "A shared list you can bill gets the offer")
        capture("Split this shop", app: app)
        offer.buttons["Split Receipt"].firstMatch.tap()
    }

    /// Milk and Eggs match the list, so check-off asks first; the split follows its answer.
    @MainActor
    private func skipCheckOff(in app: XCUIApplication) {
        let checkOff = app.alerts["Check off grocery items?"]
        XCTAssertTrue(checkOff.waitForExistence(timeout: 10), "The matching items are offered for check-off first")
        checkOff.buttons["Skip"].firstMatch.tap()
    }

    /// Analytics ▸ Receipts ▸ the receipt of `store`.
    @MainActor
    private func openReceiptDetails(_ store: String, in app: XCUIApplication) {
        let analytics = app.analyticsTab
        XCTAssertTrue(analytics.waitForExistence(timeout: 15))
        analytics.tap()
        let receipts = app.buttons["Receipts"].firstMatch
        XCTAssertTrue(receipts.waitForExistence(timeout: 10))
        receipts.tap()
        let card = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", store)).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 10), "The saved receipt is in Receipts")
        card.tap()
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    /// A menu's item once the menu has opened and settled: on screen and tappable (on the smaller phone at the largest text
    /// size a menu is a scrolling popover).
    @MainActor
    private func menuItemIsInView(_ item: XCUIElement, in app: XCUIApplication) -> Bool {
        guard item.waitForExistence(timeout: 10) else { return false }
        return waitUntil(timeout: 5) { item.isHittable }
    }

    /// Scrolls the screen up until `target` is on it.
    @MainActor
    private func reveal(_ target: XCUIElement, in app: XCUIApplication) {
        let height = app.windows.firstMatch.frame.height
        for attempt in 0..<16 {
            if target.exists, target.isHittable {
                if target.frame.midY < 170 { app.swipeDown() } else if target.frame.midY > height * 0.8 { app.swipeUp() } else { return }
            } else if attempt < 8 {
                app.swipeUp()
            } else {
                app.swipeDown()
            }
        }
        XCTAssertTrue(target.exists, "\(target) can be reached")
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
