import XCTest

/// The Smart Inbox's toolbar icon and review sheet (S1-12), with no server: `-clearlist.uiTestSeedInbox YES` gives the
/// inbox a fake server holding a shared link ("Kettle") and a scanned receipt ("Corner Shop"), each with one proposal.
/// Without it the icon is hidden. Ids below are the seed's (`UtilitiesInboxUITestSeed.swift`). Android ports these
/// under the same names.
final class InboxUITests: XCTestCase {
    private let linkAction = "11111111-0000-4000-8000-0000000000a1"
    private let linkImport = "11111111-0000-4000-8000-000000000001"
    private let receiptAction = "11111111-0000-4000-8000-0000000000a2"
    private let receiptImport = "11111111-0000-4000-8000-000000000002"

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    @MainActor
    private func launch(seeded: Bool, nothingFound: Bool = false, failsOnceEmpty: Bool = false) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-ClearlistStyle", "native"]
            + (seeded ? ["-clearlist.uiTestSeedInbox", "YES"] : [])
            + (nothingFound ? ["-clearlist.uiTestSeedInboxNothingFound", "YES"] : [])
            + (failsOnceEmpty ? ["-clearlist.uiTestSeedInboxFailsOnceEmpty", "YES"] : [])
        app.launch()
        return app
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    /// The row's status text. The header is read as one element ("Kettle, Needs Review, Safari · 5 minutes ago"),
    /// which carries the status identifier too (iOS 27), so the status itself is the last element with it.
    private func status(_ app: XCUIApplication, _ importID: String) -> XCUIElement {
        let matches = app.descendants(matching: .any).matching(identifier: "inbox-status-\(importID)").allElementsBoundByIndex
        return matches.last ?? element(app, "inbox-status-\(importID)")
    }

    @MainActor
    private func waitUntil(timeout: TimeInterval = 20, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.1))
        }
        return condition()
    }

    /// Swipes up (opening the sheet to its large height, then scrolling) until `target` can be tapped.
    @MainActor
    private func reveal(_ target: XCUIElement, in app: XCUIApplication) {
        for _ in 0..<6 {
            if app.canTap(target) { return }
            app.swipeUp()
        }
        XCTAssertTrue(app.canTap(target), "\(target) can be reached")
    }

    /// The icon's VoiceOver value, empty when nothing waits. Native's bar reads its own badge: "2 items".
    private func badge(_ app: XCUIApplication) -> String {
        // The bar words its own badge: "2 items" on iOS 27, "2" on iOS 26.
        let value = (element(app, "inbox-button").value as? String) ?? ""
        return value == "1" ? "1 item" : Int(value) == nil ? value : "\(value) items"
    }

    @MainActor
    private func openSheet(_ app: XCUIApplication) {
        let button = element(app, "inbox-button")
        XCTAssertTrue(button.waitForExistence(timeout: 30), "The inbox icon shows once the inbox holds something")
        button.tap()
        XCTAssertTrue(element(app, "inbox-row-\(linkImport)").waitForExistence(timeout: 20))
    }

    @MainActor
    func testTheIconIsHiddenUntilSmartFilingIsOnOrTheInboxHoldsSomething() {
        let app = launch(seeded: false)
        XCTAssertTrue(app.navigationBars["Lists"].waitForExistence(timeout: 30))
        XCTAssertFalse(element(app, "inbox-button").waitForExistence(timeout: 3), "A person who never turned it on sees today's toolbar")
        XCTAssertTrue(app.buttons["Settings"].exists)
    }

    @MainActor
    func testTheBadgeCountsWhatNeedsYouAndTheSheetOpens() {
        let app = launch(seeded: true)
        let button = element(app, "inbox-button")
        XCTAssertTrue(button.waitForExistence(timeout: 30))
        XCTAssertTrue(waitUntil { self.badge(app) == "2 items" }, "The count is the unresolved items, got \(badge(app))")
        button.tap()
        XCTAssertTrue(element(app, "inbox-sheet").waitForExistence(timeout: 20))
        XCTAssertTrue(element(app, "inbox-row-\(linkImport)").waitForExistence(timeout: 20))
        XCTAssertTrue(element(app, "inbox-confirm-\(linkAction)").exists && element(app, "inbox-dismiss-\(linkAction)").exists)
        XCTAssertEqual(status(app, linkImport).label, "Needs Review")
        element(app, "inbox-done").tap()
        XCTAssertTrue(waitUntil { !self.element(app, "inbox-sheet").exists })
    }

    @MainActor
    func testConfirmFilesTheItemAndLowersTheBadge() {
        let app = launch(seeded: true)
        openSheet(app)
        element(app, "inbox-confirm-\(linkAction)").tap()
        // Another finding can sit above the row, so the row's buttons may be below the fold of the half-height sheet.
        reveal(element(app, "inbox-undo-\(linkAction)"), in: app)
        XCTAssertFalse(element(app, "inbox-confirm-\(linkAction)").exists)
        XCTAssertEqual(status(app, linkImport).label, "Organised")
        element(app, "inbox-done").tap()
        XCTAssertTrue(waitUntil { self.badge(app) == "1 item" }, "got \(badge(app))")
    }

    @MainActor
    func testDismissRemovesTheItem() {
        let app = launch(seeded: true)
        openSheet(app)
        let dismiss = element(app, "inbox-dismiss-\(receiptAction)")
        reveal(dismiss, in: app)
        dismiss.tap()
        XCTAssertTrue(waitUntil { !self.element(app, "inbox-row-\(self.receiptImport)").exists }, "A dismissed item leaves the inbox")
        XCTAssertTrue(element(app, "inbox-row-\(linkImport)").exists)
    }

    /// "Nothing to Review" alone would say the inbox is empty when it only couldn't be read.
    @MainActor
    func testAnEmptyInboxSaysWhenItCouldNotLoadAndCanBePulledDown() {
        let app = launch(seeded: true, failsOnceEmpty: true)
        openSheet(app)
        for id in [linkAction, receiptAction] {
            let dismiss = element(app, "inbox-dismiss-\(id)")
            reveal(dismiss, in: app)
            dismiss.tap()
            XCTAssertTrue(waitUntil { !dismiss.exists })
        }
        let empty = element(app, "inbox-empty"), error = element(app, "inbox-refresh-error")
        XCTAssertTrue(empty.waitForExistence(timeout: 10))
        func pull() {
            // From the page itself: the sheet may still be half the screen, and a drag above it does nothing.
            empty.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05))
                .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.95)))
        }
        for _ in 0..<3 where !error.exists { pull(); _ = error.waitForExistence(timeout: 5) }
        XCTAssertTrue(error.exists, "The look that failed is said")
        XCTAssertTrue(empty.exists)
        for _ in 0..<3 where error.exists { pull(); _ = waitUntil(timeout: 5) { !error.exists } }
        XCTAssertFalse(error.exists, "Pulling down looks again")
        XCTAssertTrue(empty.exists)
    }

    @MainActor
    func testACaptureWithNothingToReviewCanBeDismissed() {
        let empty = "11111111-0000-4000-8000-000000000003"
        let app = launch(seeded: true, nothingFound: true)
        openSheet(app)
        let dismiss = element(app, "inbox-dismiss-capture-\(empty)")
        reveal(dismiss, in: app)
        XCTAssertTrue(app.staticTexts["Nothing to add was found."].exists)
        XCTAssertEqual(dismiss.label, "Dismiss Page.png")
        XCTAssertGreaterThanOrEqual(dismiss.frame.height, 44)
        dismiss.tap()
        XCTAssertTrue(waitUntil { !self.element(app, "inbox-row-\(empty)").exists }, "A dismissed capture leaves the inbox")
        XCTAssertTrue(element(app, "inbox-row-\(linkImport)").exists)
    }

    @MainActor
    func testSwipingACaptureWithNothingToReviewDismissesIt() {
        let empty = "11111111-0000-4000-8000-000000000003"
        let app = launch(seeded: true, nothingFound: true)
        openSheet(app)
        reveal(element(app, "inbox-dismiss-capture-\(empty)"), in: app)
        element(app, "inbox-status-\(empty)").swipeLeft()
        let swiped = element(app, "inbox-swipe-dismiss-\(empty)")
        if swiped.waitForExistence(timeout: 5) { swiped.tap() }
        XCTAssertTrue(waitUntil { !self.element(app, "inbox-row-\(empty)").exists })
    }

    @MainActor
    func testUndoTakesAConfirmedItemBack() {
        let app = launch(seeded: true)
        openSheet(app)
        element(app, "inbox-confirm-\(linkAction)").tap()
        let undo = element(app, "inbox-undo-\(linkAction)")
        reveal(undo, in: app)
        undo.tap()
        XCTAssertTrue(waitUntil { !self.element(app, "inbox-row-\(self.linkImport)").exists }, "An undone item leaves the inbox")
        XCTAssertTrue(element(app, "inbox-row-\(receiptImport)").exists, "The other item is untouched")
    }

    @MainActor
    func testAlwaysDoThisOnAConfirmedItemMakesARule() {
        let app = launch(seeded: true)
        openSheet(app)
        XCTAssertFalse(element(app, "inbox-rules-always-\(linkAction)").exists, "Nothing to make a rule from until the item is confirmed")
        element(app, "inbox-confirm-\(linkAction)").tap()
        let always = element(app, "inbox-rules-always-\(linkAction)")
        reveal(always, in: app)
        always.tap()
        XCTAssertTrue(element(app, "inbox-rules-saved-\(linkAction)").waitForExistence(timeout: 20), "The rule's explanation shows")
        XCTAssertFalse(always.exists, "The offer goes once the rule is made")
    }
}
