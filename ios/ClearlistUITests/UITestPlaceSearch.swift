import XCTest

/// Add Stop opens on Find a Place (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §4.2).
extension XCUIApplication {
    /// Leaves Find a Place for the form behind it, to fill by hand.
    @MainActor
    func leavePlaceSearch(file: StaticString = #filePath, line: UInt = #line) {
        let bar = navigationBars["Find a Place"]
        XCTAssertTrue(bar.waitForExistence(timeout: 5), "Add Stop opens on Find a Place", file: file, line: line)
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
