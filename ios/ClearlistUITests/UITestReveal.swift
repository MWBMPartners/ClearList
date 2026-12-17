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
        // The keyboard can cover the lower third, so every drag stays in the upper-middle of the screen (see `drag`).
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

    /// Makes a row on Lists tappable. Lists grows as tests add lists, and the banners above it don't scroll, so a row can sit
    /// under the bottom bar, where a tap lands on the bar. Scrolling there is unreliable: a swipe glides on, and a lazy row
    /// that leaves the top stops existing. So when the row isn't clear of the bars, Lists' own search narrows it to the
    /// lists of its name (`list-<name>`), and Search puts the keyboard away. A row that is already clear is left as it is. The
    /// row need not exist yet (at the largest text size the banners leave room for one or two rows, and Lists builds its rows
    /// lazily), so call this before waiting for it, and give its list's name (a row that doesn't exist has no identifier to read); `timeout` is how long a seeded row may take to show up.
    @MainActor
    func revealOnLists(_ row: XCUIElement, named: String? = nil, timeout: TimeInterval = 20, file: StaticString = #filePath, line: UInt = #line) {
        // Below the navigation bar (which shrinks while searching) and above the bottom bar.
        let clear = {
            let top = self.navigationBars.firstMatch.exists ? self.navigationBars.firstMatch.frame.maxY : 100
            return row.exists && row.isHittable && row.frame.minY >= top - 1 && row.frame.maxY <= self.windows.firstMatch.frame.height * 0.8
        }
        if clear() { return }
        let name = named ?? String(row.identifier.dropFirst("list-".count))
        let search = searchFields["Search lists and items"]
        // Lists can come back scrolled (after a list is closed), with the field above the top edge: pull it back down.
        for _ in 0..<6 where !search.waitForExistence(timeout: 1) || !search.isHittable {
            // The banners above the rows don't scroll, so the drag starts on the rows themselves.
            let rows = collectionViews.firstMatch.frame
            let from = coordinate(withNormalizedOffset: .zero).withOffset(CGVector(dx: 8, dy: rows.minY + rows.height * 0.2))
            from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: rows.height * 0.7)),
                       withVelocity: .default, thenHoldForDuration: 0.1)
        }
        XCTAssertTrue(search.waitForExistence(timeout: 5), "Lists' search field", file: file, line: line)
        search.tap()
        search.typeText(name + "\n")
        let deadline = Date().addingTimeInterval(timeout)
        while !clear() && Date() < deadline { RunLoop.current.run(until: Date().addingTimeInterval(0.2)) }
        XCTAssertTrue(clear(), "\(name) is clear of the bars after a search (frame \(row.exists ? "\(row.frame)" : "none"))",
                      file: file, line: line)
    }

    /// Drags the content `distance` points (up when negative) and holds still before lifting, so it stops where the
    /// finger does. The drag runs down the left margin (clear of the back-swipe edge), beside the rows rather than on their controls.
    @MainActor
    private func drag(by distance: CGFloat) {
        let height = windows.firstMatch.frame.height
        let visibleBottom = visibleBottomAboveKeyboard()
        // An upward drag starts low and a downward one high, but never on the keyboard: a drag that starts there types.
        let startY = distance < 0 ? min(height * 0.55, visibleBottom - 20) : height * 0.25
        let from = coordinate(withNormalizedOffset: CGVector(dx: 0.06, dy: 0)).withOffset(CGVector(dx: 0, dy: startY))
        from.press(forDuration: 0.05, thenDragTo: from.withOffset(CGVector(dx: 0, dy: distance)),
                   withVelocity: .default, thenHoldForDuration: 0.3)
    }

    /// The lowest y that isn't covered by the keyboard and the suggestion bar over it (the window's height without one).
    @MainActor
    private func visibleBottomAboveKeyboard() -> CGFloat {
        let height = windows.firstMatch.frame.height
        let keyboard = keyboards.firstMatch
        guard keyboard.exists else { return height }
        return min(height, keyboard.frame.minY - 50)
    }
}
