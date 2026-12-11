import XCTest

/// Add Stop opens on Find a Place (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §4.2). Its empty search takes
/// focus 350 ms after it shows, and an active search in the navigation bar's drawer trades the bar's Back for the
/// search's Cancel. Reading the bar straight away races that, so this ends the search first, then goes back.
extension XCUIApplication {
    /// Leaves Find a Place for the form behind it, to fill by hand.
    @MainActor
    func leavePlaceSearch(file: StaticString = #filePath, line: UInt = #line) {
        let bar = navigationBars["Find a Place"]
        XCTAssertTrue(bar.waitForExistence(timeout: 5), "Add Stop opens on Find a Place", file: file, line: line)
        // Only this bar's Cancel: the form behind has its own, which would close the whole sheet.
        let cancel = bar.buttons["Cancel"]
        if cancel.waitForExistence(timeout: 2) { cancel.tap() }
        // iOS 27 ends an active search with Close, and keeps the bar's Back button hidden until it has.
        let close = bar.buttons["Close"]
        if close.exists { close.tap() }
        let back = bar.buttons["BackButton"]
        XCTAssertTrue(back.waitForExistence(timeout: 5), "Find a Place has a way back to the form", file: file, line: line)
        back.tap()
    }

    /// Taps Add/Done on the stop form. With the name's keyboard up, iOS 27 can spend the first tap on the form, so the
    /// button is tapped again if the form is still there.
    @MainActor
    func tapStopSave() {
        let save = buttons["stop-save"]
        save.tap()
        if save.waitForNonExistence(timeout: 2) == false { save.tap() }
    }
}
