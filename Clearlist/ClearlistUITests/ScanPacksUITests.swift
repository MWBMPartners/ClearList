//
//  ScanPacksUITests.swift
//  ClearlistUITests
//

import XCTest

final class ScanPacksUITests: XCTestCase {

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Settings → Receipt scans opens the scan-packs screen; signed out, it
    /// explains that packs need an account instead of offering purchases.
    @MainActor
    func testSignedOutReceiptScansExplainTheAccountRequirement() {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES"]
        app.launch()
        let settings = app.buttons["Settings"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.tap()
        XCTAssertTrue(app.buttons["Done"].waitForExistence(timeout: 5))
        // Settings is a lazy list: rows below the fold exist only once scrolled to.
        let row = app.buttons["receipt-scans"]
        for _ in 0..<10 where !(row.exists && row.isHittable) { app.swipeUp() }
        XCTAssertTrue(row.isHittable)
        row.tap()
        XCTAssertTrue(app.staticTexts["Scan packs need a Clearlist account"].waitForExistence(timeout: 5))
        XCTAssertTrue(app.buttons["Sign In with Apple"].firstMatch.exists)
        XCTAssertFalse(app.buttons["Already bought? Refresh"].exists)
        app.navigationBars.buttons.element(boundBy: 0).tap()
        XCTAssertTrue(row.waitForExistence(timeout: 5))
    }
}
