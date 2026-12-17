import XCTest

/// The Suggest Itinerary sheet (AI trips I3) on the seeded "Spring tour" with `-clearlist.uiTestSeedTripAI YES`: no
/// server, the store's seeded state answers every step (consent, questions, a run that moves a stage a second, then
/// two new suggestions).
final class TripAISheetUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Scope, consent, questions, progress and done, with the consent asked before the questions.
    @MainActor
    func testTheSheetWalksFromScopeThroughConsentAndQuestionsToDone() {
        let app = launch(ai: true)
        openTrip(in: app)
        let sparkle = element(app, "trip-ai-generate")
        XCTAssertTrue(sparkle.waitForExistence(timeout: 20), "An owner of a trip on a server with the feature sees the sparkle")
        XCTAssertEqual(sparkle.label, "Suggest Itinerary")
        sparkle.tap()

        // Scope: the whole trip (5 days) is chosen.
        let next = element(app, "trip-ai-next")
        XCTAssertTrue(next.waitForExistence(timeout: 20))
        XCTAssertTrue(element(app, "trip-ai-scope-wholeTrip").exists)
        XCTAssertTrue(element(app, "trip-ai-scope-selectedDays").exists)
        XCTAssertFalse(element(app, "trip-ai-scope-thisStop").exists, "This Stop is only offered from a stop")
        capture("Suggest Itinerary scope", app: app)
        next.tap()

        // Consent comes before any question, naming Anthropic and Apple, with the data and the three choices.
        let once = element(app, "trip-ai-allow-once")
        XCTAssertTrue(once.waitForExistence(timeout: 20))
        XCTAssertFalse(element(app, "trip-ai-interest-culture").exists, "No question before consent")
        XCTAssertTrue(app.staticTexts.matching(NSPredicate(format: "label CONTAINS 'Anthropic' AND label CONTAINS 'Apple'")).firstMatch.exists)
        XCTAssertTrue(element(app, "trip-ai-allow-always").exists && element(app, "trip-ai-view-data").exists)
        XCTAssertGreaterThanOrEqual(once.frame.height, 44, "A 44 pt target")
        capture("Suggest Itinerary consent", app: app)
        element(app, "trip-ai-view-data").tap()
        XCTAssertTrue(app.staticTexts["London"].waitForExistence(timeout: 10), "The data being shared lists the stops")
        app.navigationBars.buttons.firstMatch.tap()
        XCTAssertTrue(once.waitForExistence(timeout: 10))
        once.tap()

        // Questions: pick an interest, then Generate.
        let culture = element(app, "trip-ai-interest-culture")
        XCTAssertTrue(culture.waitForExistence(timeout: 20))
        let start = element(app, "trip-ai-start")
        XCTAssertFalse(start.isEnabled, "At least one interest is needed")
        culture.tap()
        XCTAssertTrue(waitUntil { start.isEnabled })
        capture("Suggest Itinerary questions", app: app)
        start.tap()

        // Progress, with a way to cancel, then done.
        XCTAssertTrue(element(app, "trip-ai-cancel-generation").waitForExistence(timeout: 20), "Cancel Generation while it runs")
        XCTAssertTrue(element(app, "trip-ai-stage-places").exists)
        capture("Suggest Itinerary progress", app: app)
        let result = element(app, "trip-ai-result")
        XCTAssertTrue(result.waitForExistence(timeout: 40), "The run finishes")
        XCTAssertEqual(result.label, "2 suggestions are ready")
        element(app, "trip-ai-done").tap()
        XCTAssertTrue(waitUntil { !self.element(app, "trip-ai-result").exists }, "The sheet closes")
    }

    /// Cancel on the consent leaves nothing behind, and without the feature there is no sparkle.
    @MainActor
    func testCancelClosesAndWithoutTheFeatureThereIsNoSparkle() {
        let app = launch(ai: true)
        openTrip(in: app)
        element(app, "trip-ai-generate").tap()
        element(app, "trip-ai-next").tap()
        XCTAssertTrue(element(app, "trip-ai-allow-once").waitForExistence(timeout: 20))
        element(app, "trip-ai-cancel").tap()
        XCTAssertTrue(waitUntil { !self.element(app, "trip-ai-allow-once").exists })
        app.terminate()

        let plain = launch(ai: false)
        openTrip(in: plain)
        XCTAssertTrue(element(plain, "trip-share").waitForExistence(timeout: 20))
        XCTAssertFalse(element(plain, "trip-ai-generate").exists)
    }

    // MARK: Helpers

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    @MainActor
    private func launch(ai: Bool) -> XCUIApplication {
        let app = XCUIApplication()
        var arguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                         "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast", "-clearlist.uiTestSeedPlaces", "YES"]
        if ai { arguments += ["-clearlist.uiTestSeedTripAI", "YES"] }
        app.launchArguments = arguments
        app.launch()
        return app
    }

    @MainActor
    private func openTrip(in app: XCUIApplication) {
        let row = app.buttons["list-Spring tour"]
        XCTAssertTrue(row.waitForExistence(timeout: 60), "The seeded trip is on the Lists tab")
        app.revealOnLists(row)
        row.tap()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 30))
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

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
