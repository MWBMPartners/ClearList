import XCTest

/// Lists the AI may see (A13), over the style tour's pages and a stand-in for the server: nothing is sent.
final class ListAboutUITests: XCTestCase {
    @MainActor
    private func open(_ page: String) -> XCUIApplication {
        let app = XCUIApplication()
        app.launchArguments = ["-ClearlistTour", "YES", "-ClearlistTourPage", page, "-ClearlistGallery", "tour",
                               "-clearlist.v2.shell", "YES", "-clearlist.skippedAuth", "YES"]
        app.launch()
        return app
    }

    @MainActor
    func testTheNoticeComesFirstThenTheWordsAndPrivateListsAndItTurnsOff() {
        let app = open("lists-about")
        let toggle = app.switches["lists-about"].firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 20))
        XCTAssertTrue(app.staticTexts["lists-about-note"].label.hasPrefix("Off by default"))
        XCTAssertFalse(app.buttons["lists-private-link"].exists)
        toggle.switches.firstMatch.tap()
        XCTAssertTrue(app.buttons["Continue"].waitForExistence(timeout: 10))
        app.buttons["Continue"].tap()

        // The look at the lists comes before anything goes.
        XCTAssertTrue(app.buttons["lists-review-done"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["lists-review-body"].exists)
        app.buttons["lists-review-done"].tap()

        XCTAssertTrue(app.buttons["lists-private-link"].waitForExistence(timeout: 10))
        XCTAssertTrue(app.staticTexts["lists-about-note"].label.hasPrefix("On."))
        toggle.switches.firstMatch.tap()
        XCTAssertTrue(app.buttons["lists-private-link"].waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["lists-about-note"].label.hasPrefix("Off by default"))
    }

    @MainActor
    func testUnlockingASharedListIsConfirmedAndAListOnThePhoneStaysPrivate() {
        let app = open("lists-private")
        let shared = app.switches.matching(NSPredicate(format: "label == %@", "Flat share")).firstMatch
        XCTAssertTrue(shared.waitForExistence(timeout: 20))
        XCTAssertEqual(shared.value as? String, "1")
        let onlyHere = app.switches.matching(NSPredicate(format: "label == %@", "Scribbles")).firstMatch
        XCTAssertFalse(onlyHere.isEnabled)
        shared.switches.firstMatch.tap()
        XCTAssertTrue(app.buttons["Unlock"].waitForExistence(timeout: 10))
        app.buttons["Unlock"].tap()
        XCTAssertTrue(app.staticTexts["You let the AI see this one."].waitForExistence(timeout: 10))
    }

    @MainActor
    func testAListsOwnSettingsHaveItsLock() {
        let app = open("list-settings-ai")
        let lock = app.switches["list-private"].firstMatch
        XCTAssertTrue(lock.waitForExistence(timeout: 20))
        XCTAssertEqual(lock.value as? String, "0")
        lock.switches.firstMatch.tap()
        XCTAssertTrue(app.staticTexts["You made this private."].waitForExistence(timeout: 10))
    }

    /// Where the phone's own model reads the lists: on from the start, without a notice, and off with one tap. The AI switch is
    /// another one, and off.
    @MainActor
    func testOnAPhoneThatCanItIsOnWithoutANoticeAndCanBeTurnedOff() {
        let app = open("lists-about-phone")
        let toggle = app.switches["lists-about-phone"].firstMatch
        XCTAssertTrue(toggle.waitForExistence(timeout: 20))
        XCTAssertEqual(app.switches["lists-about"].firstMatch.value as? String, "0")
        let all = app.buttons["lists-about-remove-all"]
        XCTAssertTrue(all.waitForExistence(timeout: 10))
        toggle.switches.firstMatch.tap()
        XCTAssertTrue(all.waitForNonExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["lists-about-phone-note"].label.hasPrefix("Off."))
        XCTAssertFalse(app.buttons["Continue"].exists)
    }
}
