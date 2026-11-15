import XCTest

extension XCUIApplication {
    /// Brings `target` into the middle band of the screen with held drags, not flinging swipes. A swipe flings the content
    /// further than the band is tall, so a row could jump past it and back for ever. A row that exists is dragged by its
    /// distance from the middle of the band (at most 30% of the screen per drag, kept clear of the keyboard); one not built yet
    /// (lazy) is looked for further down, 7 drags, then back up. At the content's end, being on screen and hittable is enough. At most 10
    /// drags, then a clear failure.
    @MainActor
    func reveal(_ target: XCUIElement, file: StaticString = #filePath, line: UInt = #line) {
        let height = windows.firstMatch.frame.height
        let band = 170...(height * 0.8)
        let middle = (band.lowerBound + band.upperBound) / 2
        // The keyboard can cover the lower third, so every drag stays in the upper-middle of the screen.
        let step = height * 0.3
        var looked = 0
        var lastY: CGFloat?
        for _ in 0..<10 {
            guard target.exists else {
                drag(by: looked < 7 ? -step : step)
                looked += 1
                continue
            }
            let y = target.frame.midY
            let atContentEnd = lastY.map { abs($0 - y) < 2 } ?? false
            if target.isHittable, band.contains(y) || atContentEnd { return }
            lastY = y
            drag(by: min(step, max(-step, middle - y)))
        }
        XCTFail("\(target) isn't on screen after 10 drags (frame \(target.exists ? "\(target.frame)" : "none"))",
                file: file, line: line)
    }

    /// Drags the content `distance` points (up when negative) and holds still before lifting, so it stops where the
    /// finger does. The drag runs down the left margin (clear of the back-swipe edge), beside the rows rather than on their controls.
    @MainActor
    private func drag(by distance: CGFloat) {
        let from = coordinate(withNormalizedOffset: CGVector(dx: 0.06, dy: distance < 0 ? 0.55 : 0.25))
        from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: distance)),
                   withVelocity: .default, thenHoldForDuration: 0.3)
    }
}
