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
        XCTAssertTrue(inbox.waitForExistence(timeout: 60))
        inbox.tap()
        XCTAssertTrue(element(app, "inbox-add").waitForExistence(timeout: 30))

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
                if inbox.waitForExistence(timeout: 60) { inbox.tap() }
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
            guard shown, let action = fileAway(read, app) else {
                keep(app, "\(name)-3-nothing-to-file")
                _ = try await ask("note?step=asked")
                continue
            }
            let notice = element(app, "inbox-filed"), filed = notice.waitForExistence(timeout: 20)
            keep(app, "\(name)-3-filed")
            // The notice, and its Undo, go after ten seconds: that press comes first, and what the script reads is what was saved before it.
            _ = try await ask("note?step=filed")
            let undo = filed && element(app, "inbox-filed-undo").exists ? element(app, "inbox-filed-undo") : element(app, "inbox-undo-\(action)")
            if undo.waitForExistence(timeout: 5), undo.isHittable { undo.tap() }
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
        file.tap()
        let open = app.buttons["Open"].firstMatch
        if open.waitForExistence(timeout: 5), open.isEnabled { open.tap() }
        let status = element(app, "inbox-capture-status")
        return status.waitForExistence(timeout: 60)
    }

    /// Pulls the sheet down until `target` is there.
    @MainActor
    private func refresh(_ app: XCUIApplication, until target: XCUIElement) -> Bool {
        for _ in 0..<6 {
            if target.waitForExistence(timeout: 4) { return true }
            let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.35))
            from.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.85)))
        }
        return target.exists
    }

    /// Files the capture's first proposal as a person who knows where it belongs would: the suggestion when there is one (the
    /// script checks where it went), the expected list when the app asks. The action it filed, or nil.
    @MainActor
    private func fileAway(_ read: Step, _ app: XCUIApplication) -> String? {
        for action in read.actions ?? [] {
            let save = element(app, "inbox-save-to-\(action)"), change = element(app, "inbox-change-\(action)"), confirm = element(app, "inbox-confirm-\(action)")
            if save.exists {
                app.reveal(save)
                save.tap()
            } else if change.exists, let place = read.place {
                app.reveal(change)
                change.tap()
                let row = element(app, "inbox-picker-place-\(place)")
                guard element(app, "inbox-picker-save").waitForExistence(timeout: 20) else { return nil }
                for _ in 0..<8 where !(row.exists && row.isHittable) { app.swipeUp() }
                guard row.exists, row.isHittable else { element(app, "inbox-picker-cancel").tap(); return nil }
                row.tap()
                element(app, "inbox-picker-save").tap()
            } else if confirm.exists {
                app.reveal(confirm)
                confirm.tap()
            } else { continue }
            finishCalendar(app)
            return action
        }
        return nil
    }

    /// A choice that includes the phone's calendar opens the system's own editor: the event is added, as the person asked.
    @MainActor
    private func finishCalendar(_ app: XCUIApplication) {
        guard app.navigationBars["New Event"].waitForExistence(timeout: 5) else { return }
        let add = app.navigationBars["New Event"].buttons["Add"].firstMatch
        if add.exists, add.isEnabled { add.tap() } else { app.buttons["Cancel"].firstMatch.tap() }
    }
}
