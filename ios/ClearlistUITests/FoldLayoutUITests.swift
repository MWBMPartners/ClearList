import XCTest

/// The screens with half-folded layouts (Shopping Mode, the scanners, recipe
/// import) on a flat screen: any iPhone, or an iPhone Duo closed or fully open.
/// Flat, each keeps the layout it always had, and the half-folded parts (the
/// item you're on, the live camera for photos, the recipe beside its
/// ingredients) stay out of the way. Opens each screen in a state through the
/// debug gallery (`-ClearlistGallery`).
final class FoldLayoutUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// The checklist and its header as always; no focus panel hidden behind it.
    @MainActor
    func testShoppingModeFlatIsTheOneColumnChecklist() {
        let app = launch("trip")
        let close = app.buttons["Close Shopping Mode"]
        XCTAssertTrue(close.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Spinach"].exists)
        XCTAssertTrue(app.buttons["Done Shopping"].isHittable)
        XCTAssertFalse(app.descendants(matching: .any)["shopping-focus"].exists,
                       "The item-you're-on panel is only for a half-folded phone")
        capture("Shopping mode, flat", app: app)
        close.tap()
        XCTAssertTrue(waitUntil { !close.exists })
    }

    /// Done Shopping's summary fits, with Finish and Keep Shopping in reach.
    @MainActor
    func testShoppingSummaryKeepsItsButtonsInReach() {
        let app = launch("tripdone")
        let finish = app.buttons["Finish"]
        XCTAssertTrue(finish.waitForExistence(timeout: 10))
        XCTAssertTrue(finish.isHittable)
        XCTAssertTrue(app.buttons["Keep Shopping"].firstMatch.exists)
        capture("Shopping summary", app: app)
    }

    /// The camera area is there (a placeholder without a camera); products
    /// waiting from a half-folded scan are added together.
    @MainActor
    func testBarcodeScannerAddsTheProductsWaiting() {
        let app = launch("barcodefound")
        let camera = app.descendants(matching: .any)["scanner-camera"]
        XCTAssertTrue(camera.waitForExistence(timeout: 30))
        let add = app.buttons["barcode-add-found"]
        XCTAssertTrue(add.waitForExistence(timeout: 5))
        XCTAssertTrue(add.label.contains("3"), "Three products wait to be added")
        capture("Barcode scanner with products waiting", app: app)
        add.tap()
        XCTAssertTrue(waitUntil { !camera.exists }, "Adding them closes the scanner")
    }

    /// Flat, receipts keep the source picker and the system camera: no live
    /// camera in the sheet. Cancel has a title for VoiceOver and the side bar.
    @MainActor
    func testReceiptScannerFlatKeepsTheSourcePicker() {
        let app = launch("receiptscan")
        XCTAssertTrue(app.buttons["Upload Screenshot or Photo"].waitForExistence(timeout: 10))
        XCTAssertFalse(app.descendants(matching: .any)["scanner-camera"].exists)
        let cancel = app.buttons["Cancel"]
        XCTAssertTrue(cancel.exists)
        capture("Receipt scanner, flat", app: app)
        cancel.tap()
        XCTAssertTrue(waitUntil { !app.buttons["Upload Screenshot or Photo"].exists })
    }

    /// A handwritten list is read and its items are ready to add, with Rescan.
    @MainActor
    func testHandwrittenListIsReadReadyToAdd() {
        let app = launch("listread")
        let add = app.buttons.matching(NSPredicate(format: "label BEGINSWITH 'Add ' AND label CONTAINS 'Item'")).firstMatch
        XCTAssertTrue(add.waitForExistence(timeout: 20), "The photo's text is read")
        // The bar's button arrives a moment after the rows.
        XCTAssertTrue(app.buttons["Rescan"].waitForExistence(timeout: 5))
        XCTAssertFalse(app.descendants(matching: .any)["scanner-photo"].exists,
                       "Flat, the photo isn't shown beside the items")
        capture("Handwritten list read", app: app)
    }

    /// A recipe read shows its name and ingredients in one column, ready to add.
    @MainActor
    func testRecipeImportShowsTheIngredientsReadyToAdd() {
        let app = launch("reciperead")
        XCTAssertTrue(app.buttons["Add 8 Items to Groceries"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Lemon Herb Roast Chicken"].exists)
        XCTAssertFalse(app.descendants(matching: .any)["recipe-source"].exists,
                       "The recipe beside its ingredients is only for a half-folded phone")
        capture("Recipe import, recipe read", app: app)
    }

    // MARK: Helpers

    @MainActor
    private func launch(_ screen: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-ClearlistGallery", screen, "-ClearlistStyle", "native"]
        app.launch()
        return app
    }

    @MainActor
    private func waitUntil(timeout: TimeInterval = 5, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.2))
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
