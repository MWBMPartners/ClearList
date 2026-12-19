import XCTest

/// The People sheet's membership controls (membership authority, leaving, ownership transfer and succession), with no
/// server: `-ClearlistGallery sharesheet` ("Team shop", a plain list Alex owns), `sharesheettrip` ("Lisbon trip", Alex
/// owns it; Mia is a delegated admin and would take over) and `sharesheetadmin` (the account is Sam, a delegated admin
/// of "Lisbon trip"; Mia is another admin, Alex the owner). The seeded members state answers every step. Android ports
/// these under the same names.
final class MembershipUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    @MainActor
    private func launch(_ screen: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-ClearlistGallery", screen, "-ClearlistStyle", "native"]
        app.launch()
        return app
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    /// Swipes up (opening the sheet to its large height, then scrolling) until `target` is on screen. Never down: at
    /// the top of a sheet's content that would close it.
    @MainActor
    private func reveal(_ target: XCUIElement, in app: XCUIApplication) {
        let height = app.windows.firstMatch.frame.height
        for _ in 0..<8 {
            if target.exists, target.isHittable, target.frame.midY < height * 0.8 { return }
            app.swipeUp()
        }
        XCTAssertTrue(target.exists && target.isHittable, "\(target) can be reached")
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

    /// The owner opens Sam's menu, chooses Transfer Ownership…, reads who will own the list and that they stay an
    /// editor, and confirms: Stop Sharing goes, the owner's row now reads Editor and Sam's reads Owner.
    @MainActor
    func testOwnerTransfersOwnershipFromPeopleSheet() {
        let app = launch("sharesheet")
        XCTAssertTrue(app.navigationBars["Shared List"].waitForExistence(timeout: 30))
        let manage = app.buttons["Manage Sam"]
        reveal(manage, in: app)
        manage.tap()
        let transfer = element(app, "member-transfer-ownership")
        XCTAssertTrue(transfer.waitForExistence(timeout: 10), "The owner can transfer ownership")
        XCTAssertTrue(element(app, "member-role-editor").exists && element(app, "member-role-viewer").exists && element(app, "member-remove").exists)
        XCTAssertEqual(transfer.label, "Transfer Ownership…")
        transfer.tap()

        let confirm = element(app, "transfer-ownership-confirm")
        XCTAssertTrue(confirm.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Make Sam the Owner?"].exists)
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS %@ AND label CONTAINS %@", "Sam will own “Team shop”", "You'll stay on the list as an editor")).firstMatch.exists)
        XCTAssertEqual(confirm.label, "Transfer Ownership")
        confirm.tap()

        XCTAssertTrue(waitUntil { !self.element(app, "share-stop-sharing").exists }, "Stop Sharing goes with the ownership")
        XCTAssertTrue(waitUntil { app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Sam, Owner")).firstMatch.exists },
                      "Sam is the owner")
        XCTAssertTrue(app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", "Alex (You), Editor")).firstMatch.exists,
                      "The previous owner is an editor")
        XCTAssertTrue(element(app, "share-leave").exists, "Leave stays")
        XCTAssertFalse(app.buttons["Manage Jo"].exists, "An editor manages nobody")
    }

    /// The owner of a trip taps Leave Trip and is told who takes over (Mia, the delegated admin the server named),
    /// then confirms: the sheet closes.
    @MainActor
    func testOwnerLeavesTripNamingSuccessor() {
        let app = launch("sharesheettrip")
        XCTAssertTrue(app.navigationBars["Shared Trip"].waitForExistence(timeout: 30))
        let leave = element(app, "share-leave")
        reveal(leave, in: app)
        XCTAssertEqual(leave.label, "Leave Trip")
        XCTAssertTrue(element(app, "share-stop-sharing").exists, "The owner keeps Stop Sharing")
        leave.tap()

        let confirm = element(app, "share-leave-confirm")
        XCTAssertTrue(confirm.waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["Leave “Lisbon trip”?"].exists)
        // (Not by subscript: an identifier query is capped at 128 characters, and this sentence is longer.)
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label == %@", "Mia will become the owner and can manage everyone on it. The trip will be removed from your device. Invite links you've sent will stop working.")).firstMatch.exists,
                      "The dialog names the successor")
        XCTAssertEqual(confirm.label, "Leave Trip")
        confirm.tap()
        XCTAssertTrue(waitUntil { !app.navigationBars["Shared Trip"].exists }, "The sheet closes after leaving")
    }

    /// The last person on a trip taps Leave and is asked to delete it instead (leaving would delete it for good).
    @MainActor
    func testLastMemberLeaveAsksToDeleteTheTrip() {
        let app = launch("sharesheetlast")
        XCTAssertTrue(app.navigationBars["Shared Trip"].waitForExistence(timeout: 30))
        let leave = element(app, "share-leave")
        reveal(leave, in: app)
        XCTAssertTrue(leave.isEnabled)
        leave.tap()
        let delete = element(app, "share-leave-delete-confirm")
        XCTAssertTrue(delete.waitForExistence(timeout: 10))
        XCTAssertFalse(element(app, "share-leave-confirm").exists, "No plain leave is offered")
        XCTAssertTrue(app.staticTexts["Delete “Lisbon trip”?"].exists)
        XCTAssertTrue(app.staticTexts["You're the last person on this trip, so leaving deletes it for good."].exists)
        XCTAssertEqual(delete.label, "Delete Trip")
        delete.tap()
        XCTAssertTrue(waitUntil { !app.navigationBars["Shared Trip"].exists }, "The trip is deleted and the sheet closes")
    }

    /// A delegated admin manages the non-admins, steps down on their own row, and has no menu on another admin's row or
    /// the owner's, and no Transfer, Make Admin, Stop Sharing or invite links; Leave stays.
    @MainActor
    func testDelegatedAdminCannotTouchAnotherAdmin() {
        let app = launch("sharesheetadmin")
        XCTAssertTrue(app.navigationBars["Shared Trip"].waitForExistence(timeout: 30))
        let jo = app.buttons["Manage Jo"]
        reveal(jo, in: app)
        XCTAssertTrue(app.buttons["Manage Sam"].exists, "Their own row steps down")
        XCTAssertFalse(app.buttons["Manage Mia"].exists, "Another admin's row has no menu")
        XCTAssertFalse(app.buttons["Manage Alex"].exists, "The owner's row has no menu")
        XCTAssertFalse(element(app, "share-stop-sharing").exists)
        XCTAssertTrue(element(app, "share-leave").exists, "A delegated admin can leave")

        jo.tap()
        XCTAssertTrue(element(app, "member-role-editor").waitForExistence(timeout: 10))
        XCTAssertTrue(element(app, "member-role-viewer").exists && element(app, "member-remove").exists)
        XCTAssertFalse(element(app, "member-transfer-ownership").exists, "Only the owner transfers")
        XCTAssertFalse(element(app, "trip-admin-make").exists, "Only the owner makes admins")
        app.tap()   // closes the menu

        let sam = app.buttons["Manage Sam"]
        reveal(sam, in: app)
        sam.tap()
        XCTAssertTrue(element(app, "trip-admin-stepDown").waitForExistence(timeout: 10), "Step Down as Admin on their own row")
        XCTAssertFalse(element(app, "member-remove").exists)
        XCTAssertFalse(element(app, "trip-admin-remove").exists)
    }
}
