import XCTest

/// Start Shopping opens its sheet only when another grocery list has something to get (F3,
/// docs/plans/designs/F3-fewer-taps-everywhere.md §2); otherwise shopping mode opens at once. A UI test's simulator keeps
/// lists from earlier tests, so a flow that isn't about the sheet takes whichever shows.
extension XCUIApplication {
    /// Taps Start Shopping, then the sheet's solo start if the sheet shows, and waits for shopping mode.
    @MainActor
    func startSoloShopping(file: StaticString = #filePath, line: UInt = #line) {
        let start = buttons["Start Shopping"]
        XCTAssertTrue(start.waitForExistence(timeout: 5), "Start Shopping shows", file: file, line: line)
        if !start.isHittable { reveal(start, file: file, line: line) }
        start.tap()
        let close = buttons["Close Shopping Mode"]
        let solo = buttons["start-shopping-solo"]
        let deadline = Date().addingTimeInterval(5)
        while Date() < deadline, !close.exists {
            if solo.exists {
                if !solo.isHittable { reveal(solo, file: file, line: line) }
                solo.tap()
                break
            }
            RunLoop.current.run(until: Date().addingTimeInterval(0.1))
        }
        XCTAssertTrue(close.waitForExistence(timeout: 5), "Shopping mode opens", file: file, line: line)
    }
}
