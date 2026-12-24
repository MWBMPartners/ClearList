import XCTest

/// Analytics ▸ Basket Tracker (TB1 IOS-T06), a smoke test over the receipts `-clearlist.uiTestSeedReceipts` seeds (the
/// "UI Test Superstore" shop: basmati rice £2.10, paracetamol 39p), opened straight away by `-ClearlistGallery basket`.
/// The seeded receipts never have the same product twice, so the price change itself (the chart's first-to-last figure
/// and the highlights) is covered by the unit tests of `BasketCost` (`TrackedBasketPriceTests`), not here. Each run's
/// basket has its own name and is deleted at the end, because the app's store outlives a test.
final class AnalyticsUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    /// Create Basket ▸ search the receipts' items ▸ Save: the card adds up the items' latest prices (£2.10 + 39p = £2.49);
    /// the basket's screen shows each price with its shop, and one receipt is too few for a trend. Then it's deleted.
    @MainActor
    func testBasketTrackerShowsLatestPrices() {
        let app = XCUIApplication()
        // The seed writes its lines' keys as older builds did (the name lowercased) and the launch's maintenance rebuilds
        // them with `ProductName.canonical`, but only once per `productKeysVersion`: on a simulator whose store was seeded
        // after that ran, the keys stay old-style and no basket key matches them. Asking for the rebuild again (the key's
        // version read as 0 for this launch) gives the store a real user's has after maintenance.
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestSeedReceipts", "YES",
                               "-clearlist.receiptProductKeysVersion", "0", "-ClearlistGallery", "basket", "-ClearlistStyle", "native"]
        app.launch()
        let tracker = app.navigationBars["Basket Tracker"]
        XCTAssertTrue(tracker.waitForExistence(timeout: 30), "The gallery opens the Basket Tracker")
        let create = app.buttons["Create Basket"].firstMatch
        XCTAssertTrue(create.waitForExistence(timeout: 10))
        XCTAssertTrue(app.waitUntilSettledInView(create), "The sheet has settled")
        create.tap()

        let sheet = app.navigationBars["Create Basket"]
        XCTAssertTrue(sheet.waitForExistence(timeout: 10))
        let basket = "UI Basket \(UUID().uuidString.prefix(6))"
        let name = field("Basket Name", in: app)
        XCTAssertTrue(name.waitForExistence(timeout: 5))
        name.tap()
        name.typeText(basket)
        choose("basmati", in: app)
        choose("paracetamol", in: app)
        capture("Create basket", app: app)
        let save = app.barButton("Save", in: sheet)
        XCTAssertTrue(save.isEnabled)
        save.tapWhenStill()
        XCTAssertTrue(waitUntil(timeout: 10) { !sheet.exists }, "Saved, the sheet closes")

        // The card: two items, their latest prices summed.
        let card = app.buttons.matching(NSPredicate(format: "label CONTAINS %@", basket)).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 10), "The basket is listed")
        XCTAssertTrue(card.label.contains("2 items"), card.label)
        XCTAssertTrue(card.label.contains("£2.49"), card.label)
        capture("Basket card", app: app)

        // Its screen: each item's latest price and the shop it was bought at.
        card.tap()
        XCTAssertTrue(app.navigationBars[basket].waitForExistence(timeout: 10), "The basket's screen opens")
        XCTAssertTrue(app.staticTexts["Basket Cost Over Time"].exists)
        XCTAssertTrue(app.staticTexts["£2.10"].waitForExistence(timeout: 5), "Basmati rice's price")
        XCTAssertTrue(app.staticTexts["£0.39"].exists, "Paracetamol's price")
        XCTAssertEqual(app.staticTexts.matching(NSPredicate(format: "label == %@", "UI Test Superstore")).count, 2,
                       "Both from the seeded shop")
        XCTAssertTrue(app.staticTexts["Need more receipts to show trend"].exists, "One receipt is no trend")
        capture("Basket detail", app: app)
        // Back, wherever the system puts it: in the bar, or in Apple's strip down the side (the Duo closed).
        app.buttons["BackButton"].firstMatch.tap()

        // Deleted (the store outlives the test).
        XCTAssertTrue(card.waitForExistence(timeout: 10))
        delete(card, named: basket, in: app)
        XCTAssertTrue(card.waitForNonExistence(timeout: 10), "The basket is gone")
    }

    // MARK: Helpers

    /// A text field by its placeholder.
    @MainActor
    private func field(_ placeholder: String, in app: XCUIApplication) -> XCUIElement {
        app.textFields.matching(NSPredicate(format: "placeholderValue == %@", placeholder)).firstMatch
    }

    /// Searches the receipts' items for `query` and adds the first match, by tapping its name: the row is a plain-style
    /// button, which takes taps only on what it draws, and its middle is a spacer (where XCTest's own tap lands). Tapped
    /// once the row has settled, again if need be.
    @MainActor
    private func choose(_ query: String, in app: XCUIApplication) {
        let search = field("Search receipt items", in: app)
        XCTAssertTrue(search.waitForExistence(timeout: 5))
        search.tap()
        search.typeText(query)
        let match = app.buttons.matching(NSPredicate(format: "label CONTAINS[c] %@ AND NOT (label BEGINSWITH %@)", query, "Remove"))
            .firstMatch
        let chosen = app.buttons.matching(NSPredicate(format: "label BEGINSWITH %@ AND label CONTAINS[c] %@", "Remove", query)).firstMatch
        XCTAssertTrue(match.waitForExistence(timeout: 5), "A receipt item matches \(query)")
        for _ in 0..<3 where !chosen.exists {
            let name = match.staticTexts.matching(NSPredicate(format: "label CONTAINS[c] %@", query)).firstMatch
            if match.exists, app.waitUntilSettledInView(match, timeout: 5) { (name.exists ? name : match).tap() }
            _ = chosen.waitForExistence(timeout: 5)
        }
        XCTAssertTrue(chosen.exists, "\(query) is chosen")
    }

    /// Swipe ▸ Delete ▸ the dialog's Delete. A swipe sometimes doesn't open the row's buttons, so it swipes again.
    @MainActor
    private func delete(_ card: XCUIElement, named basket: String, in app: XCUIApplication) {
        let title = app.staticTexts["Delete “\(basket)”?"]
        let shown = app.buttons["Delete"].firstMatch
        for _ in 0..<3 where !title.exists {
            card.swipeLeft()
            if shown.waitForExistence(timeout: 3), app.isSettledInView(shown) {
                shown.tap()
                _ = title.waitForExistence(timeout: 5)
            }
        }
        XCTAssertTrue(title.exists, "The basket's delete is confirmed first")
        let confirm = app.sheets.buttons["Delete"].exists ? app.sheets.buttons["Delete"] : app.buttons["Delete"].firstMatch
        confirm.tap()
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
