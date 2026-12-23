import XCTest

/// Adds made-up images through the inbox's own "Add" button, files each one, undoes it, and keeps a screenshot of every step.
/// Started only by `supabase/eval/live/simulator.mjs`, which serves the app and says which image is next and where it should go;
/// without it the test is skipped. What is right or wrong is the script's to decide, from its database: here an image that
/// can't be added, or a screen that doesn't answer, is noted and the next image follows.
final class InboxLiveUITests: XCTestCase {
    private struct Step: Decodable {
        /// "add", "wait", "review" or "done".
        let state: String
        let file: String?
        let row: String?
        let actions: [String]?
        /// The list to choose when the app suggests none, or another.
        let place: String?
        /// Its name, for a row the app doesn't identify by its list.
        let placeName: String?
    }

    private var server = ""

    @MainActor
    func testEveryImageIsAddedFiledAndUndone() async throws {
        let environment = ProcessInfo.processInfo.environment
        guard let port = environment["CLEARLIST_LIVE_PORT"].flatMap(UInt16.init), let person = environment["CLEARLIST_LIVE_PERSON"] else {
            throw XCTSkip("Run by supabase/eval/live/simulator.mjs")
        }
        continueAfterFailure = true
        executionTimeAllowance = 3 * 60 * 60
        server = "http://127.0.0.1:\(port)/bench"
        let app = XCUIApplication()
        app.launchArguments = ["-clearlist.liveTestPort", String(port), "-clearlist.liveTestPerson", person, "-clearlist.tipShownCount", "9",
                               "-ClearlistStyle", "native", "-clearlist.v2.shell", "YES", "-clearlist.v2.startScreen", "home"]
        app.launch()
        let inbox = element(app, "inbox-button")
        turnOnSmartInbox(app)
        XCTAssertTrue(inbox.waitForExistence(timeout: 30))
        XCTAssertTrue(openInbox(app))

        var number = 0
        while true {
            let next = try await ask("next")
            guard next.state == "add", let file = next.file else { break }
            number += 1
            let name = String(format: "%02d", number)
            guard addFile(file, app) else {
                keep(app, "\(name)-not-added")
                _ = try await ask("note?step=not-added")
                app.launch()
                _ = openInbox(app)
                continue
            }
            keep(app, "\(name)-1-added")
            var read = try await ask("import")
            let deadline = Date().addingTimeInterval(300)
            while read.state == "wait", Date() < deadline {
                try await Task.sleep(for: .seconds(1))
                read = try await ask("import")
            }
            guard read.state == "review", let row = read.row else {
                keep(app, "\(name)-2-never-read")
                _ = try await ask("note?step=never-read")
                continue
            }
            let shown = refresh(app, until: element(app, "inbox-row-\(row)"))
            keep(app, "\(name)-2-review")
            _ = try await ask("note?step=\(shown ? "shown" : "not-shown")")
            guard shown, let action = fileAway(read, number, app) else {
                keep(app, "\(name)-3-nothing-to-file")
                _ = try await ask("note?step=asked")
                continue
            }
            let notice = element(app, "inbox-filed"), filed = notice.waitForExistence(timeout: 20)
            keep(app, "\(name)-3-filed")
            // What the script reads is what was saved before Undo. The notice goes after ten seconds, which that can take: the row
            // keeps an Undo of its own.
            _ = try await ask("note?step=filed")
            let onNotice = element(app, "inbox-filed-undo"), onRow = element(app, "inbox-undo-\(action)")
            if filed, onNotice.exists, onNotice.isHittable { onNotice.tap() } else if onRow.waitForExistence(timeout: 5) { onRow.tapWhenStill() }
            try await Task.sleep(for: .seconds(3))
            keep(app, "\(name)-4-undone")
            _ = try await ask("note?step=undone")
            if element(app, "inbox-filed-close").exists { element(app, "inbox-filed-close").tap() }
        }
        XCTAssertGreaterThan(number, 0)
    }

    // MARK: The script

    private func ask(_ path: String) async throws -> Step {
        guard let url = URL(string: "\(server)/\(path)") else { throw URLError(.badURL) }
        return try JSONDecoder().decode(Step.self, from: try await URLSession.shared.data(from: url).0)
    }

    // MARK: The app

    @MainActor
    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    @MainActor
    private func keep(_ app: XCUIApplication, _ name: String) {
        let shot = XCTAttachment(screenshot: app.screenshot())
        shot.name = name
        shot.lifetime = .keepAlways
        add(shot)
    }

    /// The made-up person turned the Smart Inbox on, and agreed to its notice, on another phone. This one, freshly
    /// installed, follows when they open Settings › Smart Inbox, as theirs would.
    @MainActor
    private func turnOnSmartInbox(_ app: XCUIApplication) {
        let settings = element(app, "home-settings")
        XCTAssertTrue(settings.waitForExistence(timeout: 60))
        settings.tap()
        let filing = app.switches["inbox-smart-filing"].firstMatch
        app.reveal(filing)
        let on = XCTNSPredicateExpectation(predicate: NSPredicate(format: "value == '1'"), object: filing)
        XCTAssertEqual(XCTWaiter.wait(for: [on], timeout: 30), .completed, "Settings shows the server's Smart Filing")
        keep(app, "00-settings")
        app.buttons["Done"].firstMatch.tap()
    }

    /// Add › Files › On My iPhone › the file. By name, because the photo picker's pictures have none a test can read.
    @MainActor
    private func addFile(_ name: String, _ app: XCUIApplication) -> Bool {
        let add = element(app, "inbox-add")
        guard add.waitForExistence(timeout: 20) else { return false }
        for _ in 0..<20 where !add.isEnabled { RunLoop.current.run(until: Date().addingTimeInterval(0.5)) }
        add.tap()
        let files = app.menuButton("inbox-add-files", title: "Files")
        guard files.waitForExistence(timeout: 10) else { return false }
        files.tap()
        let file = app.cells.matching(NSPredicate(format: "label BEGINSWITH %@", name)).firstMatch
        if !file.waitForExistence(timeout: 8) {
            // It opens where it was last, or on Recents.
            let browse = app.tabBars.buttons["Browse"].firstMatch
            if browse.exists { browse.tap() }
            let phone = app.descendants(matching: .any).matching(NSPredicate(format: "label == 'On My iPhone'")).firstMatch
            if phone.waitForExistence(timeout: 8) { phone.tap() }
            for _ in 0..<6 where !file.exists { app.swipeUp() }
        }
        guard file.waitForExistence(timeout: 8) else { return false }
        // The file picker's own: something filed before has an Open too, on its row in the inbox behind.
        let open = app.buttons.matching(NSPredicate(format: "label == 'Open' AND NOT identifier BEGINSWITH 'inbox-'")).firstMatch, status = element(app, "inbox-capture-status")
        // A tap while the files still scroll only stops them.
        for _ in 0..<3 where file.exists {
            file.tapWhenStill()
            if open.waitForExistence(timeout: 5), open.isEnabled { open.tap() }
            if status.waitForExistence(timeout: 10) { return true }
        }
        return status.waitForExistence(timeout: 60)
    }

    /// The inbox, its sheet pulled up to full height: at half height the rows are below its foot.
    @MainActor
    private func openInbox(_ app: XCUIApplication) -> Bool {
        let inbox = element(app, "inbox-button")
        guard inbox.waitForExistence(timeout: 60) else { return false }
        inbox.tapWhenStill()
        guard element(app, "inbox-add").waitForExistence(timeout: 30) else { return false }
        let bar = app.navigationBars["Inbox"].firstMatch
        if bar.waitForExistence(timeout: 5) {
            bar.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5))
                .press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.05)))
        }
        return true
    }

    /// Looks for the capture's row, and closes and reopens the inbox until it is there: opening it reads it again (the
    /// bench has no live updates). A pull to refresh isn't used: over an empty inbox it closes the sheet.
    @MainActor
    private func refresh(_ app: XCUIApplication, until target: XCUIElement) -> Bool {
        for _ in 0..<5 {
            if target.waitForExistence(timeout: 4) { return true }
            for _ in 0..<3 where !target.exists { app.swipeUp() }
            if target.exists { return true }
            let done = element(app, "inbox-done")
            if done.exists { done.tapWhenStill() }
            guard openInbox(app) else { return false }
        }
        return target.exists
    }

    /// Files the capture's first proposal as a person who knows where it belongs would: the app's suggestion when it marks
    /// one (the script checks where it went), the expected list when the app asks. The action it filed, or nil.
    @MainActor
    private func fileAway(_ read: Step, _ number: Int, _ app: XCUIApplication) -> String? {
        for action in read.actions ?? [] {
            let save = element(app, "inbox-save-to-\(action)"), change = element(app, "inbox-change-\(action)")
            let confirm = element(app, "inbox-confirm-\(action)"), accept = element(app, "inbox-accept-\(action)")
            let name = element(app, "inbox-item-name-\(action)"), keepIt = element(app, "inbox-keep-\(action)")
            if name.exists || keepIt.exists {
                guard saveThing(action, read, number, app) else { continue }
            } else if save.exists {
                press(save, app)
            } else if change.exists, let place = read.place {
                press(change, app)
                let row = element(app, "inbox-picker-place-\(place)")
                guard element(app, "inbox-picker-save").waitForExistence(timeout: 20) else { return nil }
                for _ in 0..<8 where !(row.exists && row.isHittable) { app.swipeUp() }
                guard row.exists, row.isHittable else { element(app, "inbox-picker-cancel").tap(); return nil }
                row.tapWhenStill()
                element(app, "inbox-picker-save").tapWhenStill()
            } else if confirm.exists, confirm.isEnabled {
                press(confirm, app)
            } else if accept.exists, accept.isEnabled {
                press(accept, app)
            } else { continue }
            finishCalendar(app)
            return action
        }
        return nil
    }

    /// The card for a thing of any kind: name it if ClearList couldn't, then one tap on a place, or Keep for Later.
    @MainActor
    private func saveThing(_ action: String, _ read: Step, _ number: Int, _ app: XCUIApplication) -> Bool {
        let name = element(app, "inbox-item-name-\(action)")
        // An empty field reads as its placeholder.
        if name.exists, ["", "Name"].contains(name.value as? String ?? "") {
            app.reveal(name)
            name.tapWhenStill()
            name.typeText("Thing to keep \(number)")
        }
        let first = element(app, "inbox-save-to-\(action)")
        if element(app, "inbox-suggestion-\(action)").exists {
            press(first, app)
            return true
        }
        if let place = read.place {
            let row = element(app, "inbox-place-\(action)-\(place)")
            // The first place offered has no list in its identifier.
            let firstIsIt = read.placeName.map { first.exists && first.label.contains($0) } ?? false
            if firstIsIt { press(first, app); return true }
            let all = element(app, "inbox-change-\(action)")
            if !row.exists, all.exists { press(all, app) }
            if row.waitForExistence(timeout: 3) { press(row, app); return true }
        }
        let keep = element(app, "inbox-keep-\(action)")
        guard keep.exists || first.exists else { return false }
        press(first.exists ? first : keep, app)
        return true
    }

    @MainActor
    private func press(_ target: XCUIElement, _ app: XCUIApplication) {
        app.reveal(target)
        target.tapWhenStill()
    }

    /// A choice that includes the phone's calendar opens the system's own editor: the event is added, as the person asked.
    @MainActor
    private func finishCalendar(_ app: XCUIApplication) {
        // The first time, the system asks for calendar access (ARCHITECTURE A9); this run goes on without it. Whichever comes is
        // dealt with as it comes: the notice with Undo is up for ten seconds, and two of them show that nothing else will. After a
        // refusal the editor always comes, some seconds later.
        let refuse = XCUIApplication(bundleIdentifier: "com.apple.springboard").alerts.buttons["Don\u{2019}t Allow"].firstMatch
        let editor = app.navigationBars["New Event"], notice = element(app, "inbox-filed")
        let deadline = Date().addingTimeInterval(20)
        var seen: Date?, refused = false
        while !editor.exists {
            if refuse.exists {
                refuse.tap()
                refused = true
            } else if !refused, notice.exists {
                if let seen, Date().timeIntervalSince(seen) > 2 { return }
                seen = seen ?? Date()
            }
            guard Date() < deadline else { return }
            RunLoop.current.run(until: Date().addingTimeInterval(0.2))
        }
        // iOS 27 calls it Done.
        let add = app.navigationBars["New Event"].buttons.matching(NSPredicate(format: "identifier == 'add-button' OR label == 'Add'")).firstMatch
        if add.exists, add.isEnabled { add.tap() } else { app.buttons["Cancel"].firstMatch.tap() }
    }
}
