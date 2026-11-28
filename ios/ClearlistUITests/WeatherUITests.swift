import XCTest

/// The weather strip, its attribution and the day sheet, on the gallery's London trip. The weather
/// function is canned in the app (`-clearlist.uiTestSeedWeather`), so there's no network.
final class WeatherUITests: XCTestCase {
    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    private let dayChips = NSPredicate(format: "identifier BEGINSWITH %@", "weather-day-")

    /// 8 forecast days, then 8 typical ones with a badge; Apple's mark and legal link sit under the strip.
    @MainActor
    func testWeatherStripShowsSeededDaysTypicalBadgeAndAttribution() {
        let app = launch(weather: "forecast")
        let strip = app.descendants(matching: .any)["weather-strip"].firstMatch
        XCTAssertTrue(strip.waitForExistence(timeout: 15), "A trip with a place shows weather")
        XCTAssertTrue(strip.label.hasPrefix("Weather for London"), strip.label)
        let chips = app.buttons.matching(dayChips)
        XCTAssertEqual(chips.count, 16, "One chip per day of the trip")
        let typical = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@",
                                                       "weather-day-", "typical for this time of year"))
        XCTAssertEqual(typical.count, 8, "Days beyond the 10-day forecast are typical")
        let first = chips.element(boundBy: 0)
        XCTAssertFalse(first.label.contains("typical"), first.label)
        XCTAssertTrue(first.label.range(of: #", high \d+°, low \d+°"#, options: .regularExpression) != nil, first.label)
        let attribution = app.descendants(matching: .any)["weather-attribution"].firstMatch
        XCTAssertTrue(attribution.exists)
        XCTAssertEqual(attribution.label, "Apple Weather. Other data sources")
        capture("Weather strip", app: app)
        strip.swipeLeft()
        strip.swipeLeft()
        capture("Weather strip, typical days", app: app)
    }

    /// The temperature setting reaches the chips: Fahrenheit reads the same forecast as 57-64°.
    @MainActor
    func testWeatherChipsFollowTheTemperatureSetting() {
        let app = launch(weather: "forecast", extra: ["-clearlist.temperatureUnit", "fahrenheit"])
        let first = app.buttons.matching(dayChips).element(boundBy: 0)
        XCTAssertTrue(first.waitForExistence(timeout: 15))
        XCTAssertTrue(first.label.range(of: #"high (5[7-9]|6[0-4])°"#, options: .regularExpression) != nil, first.label)
    }

    /// A service that isn't set up (503) leaves no strip, no placeholder and no error.
    @MainActor
    func testUnconfiguredWeatherHidesTheStrip() {
        let app = launch(weather: "unconfigured")
        XCTAssertTrue(app.buttons["event-card"].waitForExistence(timeout: 15), "The list opened with its event")
        XCTAssertFalse(app.descendants(matching: .any)["weather-strip"].waitForExistence(timeout: 4))
        XCTAssertFalse(app.descendants(matching: .any)["weather-attribution"].exists)
        capture("List without weather", app: app)
    }

    /// A forecast day opens its hours; a typical day explains where its numbers come from.
    @MainActor
    func testWeatherDayOpensDetail() {
        let app = launch(weather: "forecast")
        let chips = app.buttons.matching(dayChips)
        let first = chips.element(boundBy: 0)
        XCTAssertTrue(first.waitForExistence(timeout: 15))
        first.tap()
        let sheet = app.descendants(matching: .any)["weather-day-sheet"].firstMatch
        XCTAssertTrue(sheet.waitForExistence(timeout: 5))
        XCTAssertTrue(app.staticTexts["Hourly"].waitForExistence(timeout: 5))
        let nine = app.descendants(matching: .any)["weather-hour-09"].firstMatch
        // The sheet opens at its medium detent and the hours list is lazy: on a shorter screen the 09:00 row is
        // below the fold and not built yet, so scroll the sheet (bounded) until it exists. The canned hours are
        // 06:00-22:00 in the place's zone, whatever the time of day.
        let hoursList = sheet.descendants(matching: .any)["weather-hour-06"].firstMatch
        XCTAssertTrue(hoursList.waitForExistence(timeout: 5), "The canned hours load")
        for _ in 0..<6 where !nine.exists || !nine.isHittable { sheet.swipeUp() }
        XCTAssertTrue(nine.waitForExistence(timeout: 5), "Hours come from the canned function")
        XCTAssertTrue(nine.label.hasPrefix("09:00, "), nine.label)
        capture("Weather day sheet", app: app)
        app.barButton("Done", in: app.navigationBars.firstMatch).tap()
        XCTAssertTrue(first.waitForExistence(timeout: 5))

        let strip = app.descendants(matching: .any)["weather-strip"].firstMatch
        strip.swipeLeft()
        strip.swipeLeft()
        // After two swipes the strip is at its end: the last chip is a typical day, in view.
        let typical = chips.element(boundBy: chips.count - 1)
        XCTAssertTrue(typical.label.contains("typical for this time of year"), typical.label)
        XCTAssertTrue(typical.isHittable)
        typical.tap()
        XCTAssertTrue(app.staticTexts["Typical for this time of year, from the same dates in the last 3 years."]
            .waitForExistence(timeout: 5))
        XCTAssertFalse(app.staticTexts["Hourly"].exists, "Typical days have no hours")
        capture("Weather day sheet, typical day", app: app)
    }

    /// Settings ▸ Travel ▸ Temperature, and the OpenStreetMap time-zone credit under About ▸ Credits.
    @MainActor
    func testSettingsHasTemperatureAndTheTimeZoneCredit() {
        let app = launch(weather: nil, extra: [])
        let settings = app.buttons["Settings"]
        XCTAssertTrue(settings.waitForExistence(timeout: 10))
        settings.tap()
        let picker = app.descendants(matching: .any)["temperature-unit"].firstMatch
        for _ in 0..<12 where !picker.exists { app.swipeUp() }
        XCTAssertTrue(picker.exists, "Settings has a Temperature row")
        capture("Settings temperature", app: app)
        let credits = app.buttons["Credits"].firstMatch
        for _ in 0..<12 where !credits.exists { app.swipeUp() }
        app.swipeUp()
        credits.tap()
        XCTAssertTrue(app.staticTexts["Time-zone data © OpenStreetMap contributors (ODbL)"].waitForExistence(timeout: 5))
        capture("Credits", app: app)
    }

    // MARK: Helpers

    @MainActor
    private func launch(weather: String?, extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        var arguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9"]
        if let weather {
            arguments += ["-ClearlistGallery", "weather", "-clearlist.uiTestSeedWeather", weather]
        }
        app.launchArguments = arguments + extra
        app.launch()
        return app
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
