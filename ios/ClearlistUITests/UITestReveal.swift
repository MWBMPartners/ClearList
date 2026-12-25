import XCTest

extension XCUIApplication {
    /// Brings `target` into the middle band of the screen with held drags, not flinging swipes. A swipe flings the content
    /// further than the band is tall, so a row could jump past it and back for ever. A row that exists is dragged by its
    /// distance from the middle of the band (at most 30% of the screen per drag, kept clear of the keyboard); one not built yet
    /// (lazy) is looked for further down, 7 drags, then back up (`above`: up first, for a row known to have scrolled off the top). At the content's end, being on screen and hittable is enough. At most 10
    /// drags, then a clear failure.
    @MainActor
    func reveal(_ target: XCUIElement, above: Bool = false, file: StaticString = #filePath, line: UInt = #line) {
        waitForKeyboardToSettle()
        let height = windows.firstMatch.frame.height
        var looked = 0
        var lastY: CGFloat?
        for _ in 0..<10 {
            // The band and step follow the keyboard, which may have come up since the last drag: the target must end clear of it
            // and its suggestion bar. A drag moves content about 1.45x its length, so the step is scaled down to match.
            let clearBottom = visibleBottomAboveKeyboard()
            let navBottom = navigationBars.firstMatch.exists ? navigationBars.firstMatch.frame.maxY : 100
            let bottom = min(height * 0.8, clearBottom - 10)
            let band = 170...bottom
            let middle = (band.lowerBound + band.upperBound) / 2
            let step = min(height * 0.3, bottom * 0.5)
            guard target.exists else {
                drag(by: (looked < 7) == above ? step : -step)
                looked += 1
                continue
            }
            let y = target.frame.midY
            let atContentEnd = lastY.map { abs($0 - y) < 2 } ?? false
            // A row that is hittable and wholly between the navigation bar and the foot of the band is as good as one in the band; so, with
            // the keyboard up, is one whose middle (the point a tap lands on) is above the suggestion bar. A drag over-scrolls short rows past
            // a narrow band for ever. Lower than the band is the app's own bottom bar, which a row under it counts as hittable through.
            if band.contains(y) || atContentEnd || (target.frame.minY >= navBottom && target.frame.maxY <= bottom)
                || (clearBottom < height && y >= navBottom + 8 && y <= clearBottom - 4), target.isHittable { return }
            lastY = y
            drag(by: min(step, max(-step, (middle - y) / 1.4)))
        }
        XCTFail("\(target) isn't on screen after 10 drags (frame \(target.exists ? "\(target.frame)" : "none"))",
                file: file, line: line)
    }

    /// The same in a sheet, at whatever height it stands: short, held drags, either way, until a tap on `target` lands on it.
    /// A swipe flings a half-height sheet's content past the target, and only ever swiping up never came back to one above.
    /// One that isn't built yet is looked for further down, then back up; held, a drag down doesn't close the sheet.
    @MainActor
    func revealInSheet(_ target: XCUIElement, drags: Int = 16, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(dragsIntoReachInSheet(target, drags: drags), "\(target) can be reached", file: file, line: line)
    }

    /// `revealInSheet` for a caller that says itself what went wrong.
    @MainActor
    func dragsIntoReachInSheet(_ target: XCUIElement, drags: Int = 16) -> Bool {
        var looked = 0
        for _ in 0..<drags {
            if canTap(target) { return true }
            let up: Bool
            if target.exists { up = target.frame.midY > frame.midY } else { up = looked < drags / 2; looked += 1 }
            let from = coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.85 : 0.6))
            from.press(forDuration: 0.05, thenDragTo: coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: up ? 0.6 : 0.85)),
                       withVelocity: .default, thenHoldForDuration: 0.2)
        }
        return canTap(target)
    }

    /// Taps a button of the alert on screen once the alert has stopped moving. An alert with a text field slides as the keyboard
    /// comes and goes; tapped on the way, XCTest takes the alert for something in the button's way and cancels it.
    @MainActor
    func tapInAlert(_ label: String, file: StaticString = #filePath, line: UInt = #line) {
        waitForKeyboardToSettle()
        let button = alerts.buttons[label].firstMatch
        var last = CGRect.null
        let deadline = Date().addingTimeInterval(8)
        while Date() < deadline {
            let frame = button.exists && button.isHittable ? button.frame : .null
            if !frame.isNull && frame == last { button.tap(); return }
            last = frame
            RunLoop.current.run(until: Date().addingTimeInterval(0.3))
        }
        XCTFail("\(label) in the alert never held still", file: file, line: line)
    }

    /// Whether a tap on `target`'s middle lands on it: hittable, and clear of the screen's foot. A button half past the edge of a
    /// half-height sheet counts as hittable, and on iOS 26 a tap there falls outside the sheet and closes it.
    @MainActor
    func canTap(_ target: XCUIElement) -> Bool {
        // Where it is comes first: XCTest fails the test when asked whether a row clipped by the sheet's edge is hittable.
        target.exists && target.frame.midY > 0 && target.frame.midY <= frame.maxY - 50 && target.isHittable
    }

    /// A menu's button, by identifier or by title. On iOS 27 a menu item inside a `Section` loses its accessibility identifier
    /// (an item outside one keeps it), on every screen size, so a menu's rows are also looked up by the words a person reads.
    @MainActor
    func menuButton(_ identifier: String, title: String) -> XCUIElement {
        descendants(matching: .any).matching(NSPredicate(
            format: "identifier == %@ OR (elementType == %d AND label == %@)", identifier, XCUIElement.ElementType.button.rawValue, title)).firstMatch
    }

    /// Puts the keyboard away by dragging a scrolling form down (the forms dismiss it interactively). On the closed Duo the cover
    /// screen's toolbar column drops its Save button while the keyboard is up, so a test that saves dismisses it first.
    @MainActor
    func dismissKeyboardByDragging() {
        guard keyboards.firstMatch.exists else { return }
        drag(by: 150)
        let deadline = Date().addingTimeInterval(3)
        while keyboards.firstMatch.exists && Date() < deadline { RunLoop.current.run(until: Date().addingTimeInterval(0.2)) }
    }

    /// Makes a row on Lists tappable. Lists grows as tests add lists, and the banners above it don't scroll, so a row can sit
    /// under the bottom bar, where a tap lands on the bar. Scrolling there is unreliable: a swipe glides on, and a lazy row
    /// that leaves the top stops existing. So when the row isn't clear of the bars, Lists' own search narrows it to the
    /// lists of its name (`list-<name>`), and Search puts the keyboard away. A row that is already clear is left as it is. The
    /// row need not exist yet (at the largest text size the banners leave room for one or two rows, and Lists builds its rows
    /// lazily), so call this before waiting for it, and give its list's name (a row that doesn't exist has no identifier to read); `timeout` is how long a seeded row may take to show up.
    @MainActor
    func revealOnLists(_ row: XCUIElement, named: String? = nil, timeout: TimeInterval = 20, file: StaticString = #filePath, line: UInt = #line) {
        // Below the navigation bar (which shrinks while searching) and above the bottom bar, which rides up on the keyboard.
        let clear = {
            let top = self.navigationBars.firstMatch.exists ? self.navigationBars.firstMatch.frame.maxY : 100
            let bottom = min(self.windows.firstMatch.frame.height * 0.8, self.visibleBottomAboveKeyboard() - (self.keyboards.firstMatch.exists ? 70 : 0))
            return row.exists && row.frame.minY >= top - 1 && row.frame.maxY <= bottom && row.isHittable
        }
        // A field that kept the focus brings the keyboard back, and the bottom bar with it, over rows that looked clear.
        waitForKeyboardToSettle()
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

    /// The row of a seeded list or trip on Lists, ready to tap. Every test that opens a seeded list from Lists goes through this,
    /// never `waitForExistence` on the row: Lists keeps every list the earlier tests made, so the row can be off screen, under the
    /// bottom bar or not built yet, and the same test passes alone and fails in a full run. It waits for Lists itself to be up
    /// (its search field, or the row), then `revealOnLists` searches for the row by name.
    @MainActor
    func listRow(_ name: String, timeout: TimeInterval = 60, file: StaticString = #filePath, line: UInt = #line) -> XCUIElement {
        let row = buttons["list-\(name)"].firstMatch
        let deadline = Date().addingTimeInterval(timeout)
        let search = searchFields["Search lists and items"]
        while !row.exists && !search.exists && Date() < deadline { RunLoop.current.run(until: Date().addingTimeInterval(0.2)) }
        revealOnLists(row, named: name, timeout: timeout, file: file, line: line)
        return row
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

    /// Waits for the keyboard to be up and still, when a field has the focus. On iOS 27's simulator it slides away while a
    /// test types and comes back about a second and a half after, over whatever the test looked at in between.
    @MainActor
    func waitForKeyboardToSettle() {
        let focused = descendants(matching: .any).matching(NSPredicate(format: "hasKeyboardFocus == true")).firstMatch
        guard focused.exists else { return }
        let keyboard = keyboards.firstMatch
        var last = CGRect.null
        let deadline = Date().addingTimeInterval(4)
        while Date() < deadline {
            let frame = keyboard.exists ? keyboard.frame : .null
            if !frame.isNull && frame == last { return }
            last = frame
            RunLoop.current.run(until: Date().addingTimeInterval(0.4))
        }
    }

    /// The lowest y that isn't covered by the keyboard and the suggestion bar over it (the window's height without one).
    @MainActor
    private func visibleBottomAboveKeyboard() -> CGFloat {
        let height = windows.firstMatch.frame.height
        let keyboard = keyboards.firstMatch
        guard keyboard.exists else { return height }
        return min(height, keyboard.frame.minY - 44)
    }
}

extension XCUIElement {
    /// Taps once the element has stood still for a second. On iOS 27's simulator the keyboard slides away shortly after a test
    /// types and comes back, and a sheet follows it down and up: a tap sent in between lands where the element was.
    @MainActor
    func tapWhenStill(timeout: TimeInterval = 8) {
        var last = CGRect.null
        var since = Date()
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            let now = exists ? frame : .null
            if now != last {
                last = now
                since = Date()
            } else if !now.isNull && Date().timeIntervalSince(since) >= 1 {
                break
            }
            RunLoop.current.run(until: Date().addingTimeInterval(0.25))
        }
        tap()
    }

    /// Flips a row's switch, and once more if nothing came of it: neither `done` (its value changed, unless the test names something
    /// else) nor anything over it within five seconds. On a very busy computer iOS 27's simulator drops the first quick tap after a
    /// launch on any switch: a bare one of Apple's on a form of its own lost 4 of 10, one in the app's style 4 of 10. The second always worked.
    @MainActor
    func flip(until done: (() -> Bool)? = nil) {
        let before = value as? String
        let knob = switches.firstMatch
        knob.tap()
        let deadline = Date().addingTimeInterval(5)
        while Date() < deadline {
            if done?() ?? (value as? String != before) { return }
            RunLoop.current.run(until: Date().addingTimeInterval(0.2))
        }
        guard knob.exists, knob.isHittable, value as? String == before else { return }
        print("The first tap on \(identifier) did nothing: tapped again")
        knob.tap()
    }

    /// Taps a row, or a menu's entry, that opens something, and once more if five seconds on it is still there to tap with
    /// nothing over it: the lost first tap `flip` describes, on a row. It never darkens, and what it opens takes it away.
    @MainActor
    func tapToOpen() {
        let left = frame.minX
        tap()
        let deadline = Date().addingTimeInterval(5)
        while Date() < deadline {
            // Sliding out comes first: XCTest fails the test when asked whether a row half off the screen is hittable. One
            // reading says whether it is there and where: it also fails the test when asked where a row is that has just gone.
            if (try? snapshot())?.frame.minX != left || !isHittable { return }
            RunLoop.current.run(until: Date().addingTimeInterval(0.2))
        }
        print("The first tap on \(identifier) did nothing: tapped again")
        tap()
    }
}
