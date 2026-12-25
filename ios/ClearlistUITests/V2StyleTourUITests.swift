import XCTest

/// The screenshot tour: each ClearList V2 page opened once and captured in all five styles, light and dark, the look
/// changed in place (`UtilitiesStyleTour.swift`), then once at the largest text and once right to left (Native, a launch
/// each). `ios/scripts/style-tour-sheets.sh` makes one contact sheet per page from the result. It compares no pictures.
///
/// To add a page: a row in one of the tables below (a new table if the method would pass four minutes). The row is the
/// page's name (unique, it names the sheet), its `-ClearlistTourPage` key, the identifier that shows it is up, any
/// steps to get there from where the key leaves it, and any seed arguments. A page no key reaches also needs a `case` in
/// `StyleTourHost`.
final class V2StyleTourUITests: XCTestCase {
    private enum Step {
        /// Tap the button (or element) with this identifier or label, scrolling to it if need be; a switch is flipped.
        case tap(String)
        /// Type into the first text field, then Return.
        case type(String)
        /// Type into the field with this identifier.
        case write(String, String)
        /// Scroll until this can be seen.
        case reveal(String)
    }

    private struct Page {
        let name: String
        let key: String
        let marker: String
        var steps: [Step] = []
        var arguments: [String] = []
    }

    private static let styles = ["native", "ledger", "tint", "soft", "compact"]

    private static let trip = ["-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedTripHub", "YES",
                               "-clearlist.uiTestSeedWeather", "forecast", "-clearlist.uiTestSeedTravel", "stub"]
    private static let inbox = ["-clearlist.uiTestSeedInbox", "YES", "-clearlist.uiTestSeedDestinations", "YES"]
    private static let ask = ["-clearlist.uiTestAsk", "YES", "-clearlist.v2.startScreen", "home"]
    private static let home = ["-clearlist.v2.startScreen", "home"]
    private static let concert = "11111111-0000-4000-8000-0000000000a3"
    private static let telescope = "11111111-0000-4000-8000-0000000000a5"
    private static let daysOut = "33333333-0000-4000-8000-000000000001"

    override func setUpWithError() throws {
        // One page that won't open doesn't stop the rest.
        continueAfterFailure = true
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    // MARK: Tables

    @MainActor
    func testFirstPages() {
        tour([
            Page(name: "home", key: "app", marker: "dashboard", arguments: Self.home + Self.trip),
            Page(name: "project", key: "project", marker: "project-page"),
            Page(name: "trip-facts", key: "trip", marker: "trip-travellers", steps: [.tap("trip-hub-edit-facts")], arguments: Self.trip),
        ])
    }

    @MainActor
    func testShell() {
        tour([
            Page(name: "lists", key: "app", marker: "new-list", arguments: ["-clearlist.v2.startScreen", "lists"]),
            Page(name: "groups-empty", key: "app-no-projects", marker: "groups-empty-new-project", steps: [.tap("Folders")], arguments: Self.home),
            Page(name: "capture-menu", key: "app", marker: "capture-library", steps: [.tap("capture-add")], arguments: Self.home),
        ])
    }

    @MainActor
    func testDetails() {
        tour([
            Page(name: "item-details", key: "item-details", marker: "detail-add"),
            Page(name: "item-detail-add", key: "item-details", marker: "detail-name", steps: [.tap("detail-add")]),
            Page(name: "inbox-item-save", key: "inbox-item", marker: "inbox-keep-22222222-0000-4000-8000-000000000001",
                 arguments: Self.inbox),
            Page(name: "inbox-item-details", key: "inbox-details", marker: "inbox-accept-22222222-0000-4000-8000-000000000002",
                 arguments: Self.inbox),
        ])
    }

    @MainActor
    func testListsTheAIMaySee() {
        tour([
            Page(name: "lists-about-phone", key: "lists-about-phone", marker: "lists-about-phone"),
            Page(name: "lists-about", key: "lists-about", marker: "lists-about", steps: [.tap("lists-about"), .tap("Continue")]),
            Page(name: "lists-private", key: "lists-private", marker: "Flat share"),
            Page(name: "list-settings-ai", key: "list-settings-ai", marker: "list-private"),
        ])
    }

    @MainActor
    func testHome() {
        tour([
            Page(name: "home-section", key: "app-more", marker: "BackButton", steps: [.tap("home-more-pinned")], arguments: Self.home),
            Page(name: "home-customise", key: "customise", marker: "customise-attention"),
            Page(name: "insights", key: "insights", marker: "insights"),
        ])
    }

    @MainActor
    func testSettingsAndHints() {
        tour([
            Page(name: "settings-v2", key: "settings", marker: "v2-shell", steps: [.reveal("v2-shell")]),
            Page(name: "settings-ask", key: "app", marker: "ask-withdraw",
                 steps: [.type("what should I cook with my groceries?"), .tap("ask-continue"), .tap("Done"), .tap("home-settings"),
                         .reveal("ask-withdraw")], arguments: Self.ask),
            Page(name: "running-low", key: "running-low", marker: "running-low-add-coffee"),
            Page(name: "project-restore", key: "project-restore", marker: "project-restore"),
        ])
    }

    @MainActor
    func testProjects() {
        tour([
            Page(name: "project-new", key: "project-new", marker: "project-name"),
            Page(name: "project-edit", key: "project-edit", marker: "project-save"),
            Page(name: "project-link", key: "project-link", marker: "project-link-role"),
        ])
    }

    @MainActor
    func testRecipes() {
        tour([
            Page(name: "recipe-library", key: "recipes", marker: "recipes-add"),
            Page(name: "recipe", key: "recipe", marker: "recipe-title"),
            Page(name: "recipe-editor", key: "recipe-edit", marker: "recipe-form-title"),
        ])
    }

    @MainActor
    func testRecipeImport() {
        tour([
            Page(name: "recipe-import", key: "recipe-import", marker: "recipe-import-text"),
            Page(name: "recipe-import-pages", key: "recipe-import-pages", marker: "recipe-import-remove-2"),
            Page(name: "recipe-import-list", key: "recipe-import-list", marker: "Test Tomato Pasta"),
        ])
    }

    @MainActor
    func testReceipts() {
        tour([
            Page(name: "receipts", key: "receipts", marker: "receipt-row-Corner Shop"),
            Page(name: "receipt", key: "receipt", marker: "Delete Receipt", steps: [.reveal("Delete Receipt")]),
            Page(name: "receipts-answers", key: "receipts-answers", marker: "ask-card"),
        ])
    }

    @MainActor
    func testMeals() {
        tour([
            Page(name: "week-plan", key: "meal-plan", marker: "meal-plan-page"),
            Page(name: "meal-add", key: "meal-add", marker: "meal-add-sheet"),
            Page(name: "meal", key: "meal", marker: "meal-sheet"),
        ])
    }

    @MainActor
    func testMealsMore() {
        tour([
            Page(name: "meal-repeat", key: "meal", marker: "meal-repeat-save", steps: [.tap("meal-repeat")]),
            Page(name: "shopping", key: "shopping", marker: "shopping-row-spaghetti"),
            Page(name: "whats-at-home", key: "pantry", marker: "pantry-thing-spaghetti"),
        ])
    }

    @MainActor
    func testCooking() {
        tour([
            Page(name: "cooking-choose", key: "cooking-choose", marker: "cooking-choose-Test Tomato Pasta"),
            Page(name: "cooking-review", key: "cooking-review", marker: "cooking-start"),
            Page(name: "cooking", key: "cooking", marker: "cooking-screen"),
            Page(name: "cooking-steps", key: "cooking-timers", marker: "cooking-strip-1"),
        ])
    }

    @MainActor
    func testCookingEnds() {
        tour([
            Page(name: "cooking-stopped", key: "cooking-stopped", marker: "cooking-close"),
            Page(name: "cooking-bar", key: "app-cooking", marker: "cooking-bar", arguments: Self.home),
        ])
    }

    @MainActor
    func testAsk() {
        let question: [Step] = [.type("what should I cook with my groceries?"), .tap("ask-continue")]
        tour([
            Page(name: "ask-card", key: "app", marker: "ask-card-Undo", steps: [.type("Figs")], arguments: Self.ask),
            Page(name: "ask-preview", key: "app", marker: "ask-send", steps: question, arguments: Self.ask),
            Page(name: "ask-answer", key: "app", marker: "ask-approve-0", steps: question + [.tap("ask-send")], arguments: Self.ask),
            Page(name: "ask-edit", key: "app", marker: "Save", steps: question + [.tap("ask-send"), .tap("ask-edit-0")], arguments: Self.ask),
        ])
    }

    @MainActor
    func testInbox() {
        let id = Self.concert
        tour([
            // The sheet opens at half height, with the Save button below its edge.
            Page(name: "inbox-suggestion", key: "inbox", marker: "inbox-suggestion-\(id)", steps: [.reveal("inbox-save-to-\(id)")],
                 arguments: Self.inbox),
            Page(name: "inbox-new-list", key: "inbox", marker: "inbox-suggestion-\(Self.telescope)", steps: [.reveal("inbox-save-to-\(Self.telescope)")],
                 arguments: Self.inbox + ["-clearlist.uiTestSeedNewThing", "YES"]),
            Page(name: "inbox-picker", key: "inbox", marker: "inbox-picker", steps: [.tap("inbox-change-\(id)")], arguments: Self.inbox),
            // To a list alone: with the calendar on, Save opens the system's event editor, which isn't ours to look at.
            Page(name: "inbox-saved", key: "inbox", marker: "inbox-saved-to-\(id)",
                 steps: [.tap("inbox-change-\(id)"), .tap("inbox-picker-calendar"), .tap("inbox-picker-place-\(Self.daysOut)"),
                         .tap("inbox-picker-save"), .tap("inbox-filed-close"), .reveal("inbox-undo-\(id)")], arguments: Self.inbox),
            Page(name: "inbox-levels", key: "inbox-choices", marker: "inbox-levels-note", steps: [.tap("inbox-levels-link")],
                 arguments: Self.inbox),
        ])
    }

    @MainActor
    func testTripHub() {
        tour([
            Page(name: "trip-hub", key: "trip", marker: "trip-hub", arguments: Self.trip),
            Page(name: "trip-stay", key: "trip-stay", marker: "stay-add-place", arguments: Self.trip),
            Page(name: "trip-copy", key: "trip-copy", marker: "trip-copy-start",
                 arguments: Self.trip + ["-clearlist.uiTestSeedTripOver", "YES"]),
        ])
    }

    @MainActor
    func testBookings() {
        tour([
            Page(name: "booking-change", key: "booking-change", marker: "booking-change", arguments: Self.trip),
            Page(name: "booking-rows", key: "booking-rows", marker: "plan-cancel-by", steps: [.reveal("plan-cancel-by")],
                 arguments: Self.trip),
        ])
    }

    /// V1's pages that kept Apple's own form whatever the style, until 23 December.
    @MainActor
    func testOlderForms() {
        let booking = Self.trip + ["-clearlist.uiTestSeedPlaces", "YES", "-clearlist.uiTestSeedBooking", "spring-tour"]
        let read: [Step] = [.write("booking-text", "Hotel in London, check-in 15:00, check-out 11:00, reference ZT4821."), .tap("booking-read")]
        tour([
            Page(name: "booking-import", key: "booking-import", marker: "booking-intro", arguments: booking),
            Page(name: "booking-review", key: "booking-import", marker: "booking-review", steps: read, arguments: booking),
            Page(name: "bill-line", key: "bill-line", marker: "bill-edit-line-name"),
            Page(name: "archived-list", key: "archived-list", marker: "Restore"),
        ])
    }

    /// The items' own pictures.
    @MainActor
    func testItemPictures() {
        tour([
            Page(name: "pictures", key: "pictures", marker: "item-toggle-Bananas"),
            Page(name: "pictures-jobs", key: "pictures-jobs", marker: "item-toggle-Walk the dog"),
            Page(name: "pictures-shopping", key: "pictures-shopping", marker: "Bananas"),
        ])
    }

    // MARK: The tour

    @MainActor
    private func tour(_ pages: [Page]) {
        for page in pages {
            XCTContext.runActivity(named: page.name) { _ in
                let started = Date()
                if let app = open(page) {
                    // Numbered so a sheet sets light on one row and dark on the next.
                    for (index, style) in Self.styles.enumerated() {
                        for (scheme, first) in [("light", 1), ("dark", 6)] {
                            look(style, scheme, app: app, page: page)
                            capture(page, String(format: "%02d-%@-%@", first + index, style, scheme), app: app)
                        }
                    }
                    app.terminate()
                }
                for (name, extra) in [("11-largest-text", ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"]),
                                      ("12-right-to-left", ["-AppleTextDirection", "YES", "-NSForceRightToLeftWritingDirection", "YES"])] {
                    guard let app = open(page, extra) else { continue }
                    capture(page, name)
                    app.terminate()
                }
                print("TOUR \(page.name) \(Int(Date().timeIntervalSince(started).rounded()))s")
            }
        }
    }

    /// Launches and goes to `page`; nil (and a failure) when it doesn't come up.
    @MainActor
    private func open(_ page: Page, _ extra: [String] = []) -> XCUIApplication? {
        let app = XCUIApplication()
        app.launchArguments = ["-ClearlistTour", "YES", "-ClearlistTourPage", page.key, "-ClearlistGallery", "tour",
                               "-ClearlistStyle", "native", "-clearlist.colorScheme", "system", "-clearlist.v2.shell", "YES",
                               "-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9",
                               "-clearlist.defaultListType", "grocery"] + page.arguments + extra
        app.launch()
        for step in page.steps {
            switch step {
            case .tap(let id):
                guard let target = find(id, in: app, page: page) else { return nil }
                // A tap on the middle of a switch's row does nothing: the switch itself is at its end.
                if target.elementType == .switch, target.switches.firstMatch.exists { target.flip() } else { target.tap() }
            case .type(let text):
                let field = app.textFields.firstMatch
                guard field.waitForExistence(timeout: 30) else { XCTFail("\(page.name): no text field"); return nil }
                field.tap()
                field.typeText(text + "\n")
            case .write(let id, let text):
                guard let field = find(id, in: app, page: page) else { return nil }
                field.tap()
                field.typeText(text)
            case .reveal(let id):
                guard find(id, in: app, page: page) != nil else { return nil }
            }
        }
        guard element(page.marker, in: app).waitForExistence(timeout: 30) else {
            XCTFail("\(page.name) didn't open: no \(page.marker)")
            capture(page, "00-did-not-open")
            app.terminate()
            return nil
        }
        // Sheets and pushes finish moving.
        Thread.sleep(forTimeInterval: 0.8)
        return app
    }

    @MainActor
    private func element(_ id: String, in app: XCUIApplication) -> XCUIElement { app.descendants(matching: .any)[id].firstMatch }

    @MainActor
    private func find(_ id: String, in app: XCUIApplication, page: Page) -> XCUIElement? {
        let button = app.buttons[id].firstMatch
        let other = element(id, in: app)
        _ = button.waitForExistence(timeout: 1) || other.waitForExistence(timeout: 8)
        let flip = app.switches[id].firstMatch
        let target = button.exists ? button : flip.exists ? flip : other
        // With the keyboard up, the sheet's drags would start on the keys; `reveal`'s stay above it.
        if app.keyboards.firstMatch.exists { app.reveal(target) }
        if app.dragsIntoReachInSheet(target, drags: 26) { return target }
        XCTFail("\(page.name): can't reach \(id)")
        capture(page, "00-did-not-open")
        app.terminate()
        return nil
    }

    /// Asks for a look and waits until the app says it draws it; an earlier "dark" capture was silently light.
    @MainActor
    private func look(_ style: String, _ scheme: String, app: XCUIApplication, page: Page) {
        CFNotificationCenterPostNotification(CFNotificationCenterGetDarwinNotifyCenter(),
                                             CFNotificationName("ClearlistTour.\(style).\(scheme)" as CFString), nil, nil, true)
        let drawn = app.staticTexts.matching(NSPredicate(format: "identifier == %@ AND label == %@", "tour-look", "\(style) \(scheme)"))
        // Long enough for the redraw; `waitForExistence` alone looks only once a second.
        Thread.sleep(forTimeInterval: 0.6)
        XCTAssertTrue(drawn.firstMatch.exists || drawn.firstMatch.waitForExistence(timeout: 5),
                      "\(page.name): asked for \(style) \(scheme), the app shows \(app.staticTexts["tour-look"].firstMatch.label)")
        XCTAssertTrue(element(page.marker, in: app).exists, "\(page.name): \(page.marker) is gone after \(style) \(scheme)")
    }

    @MainActor
    private func capture(_ page: Page, _ look: String, app: XCUIApplication? = nil) {
        let screen = XCUIScreen.main.screenshot()
        if let app, look.hasSuffix("dark") { checkSwitches(app, on: screen, "\(page.name) \(look)") }
        let shot = XCTAttachment(screenshot: screen, quality: .medium)
        shot.name = "\(page.name)__\(look)"
        shot.lifetime = .keepAlways
        add(shot)
    }

    /// Apple's knob is white: every switch that is on needs a track it shows on (3:1, less a little for the drawing). On a
    /// style's bare dark accent it was a blank pill.
    @MainActor
    private func checkSwitches(_ app: XCUIApplication, on screen: XCUIScreenshot, _ look: String) {
        guard let image = screen.image.cgImage else { return XCTFail("\(look): no picture") }
        let scale = Double(image.width) / app.frame.width
        for control in app.switches.allElementsBoundByIndex where control.exists && control.value as? String == "1" {
            // A row's switch holds the control itself at its end.
            guard control.switches.count == 0, control.frame.width < 80, control.isHittable else { continue }
            // The knob is at the end when it is on, so the track shows near its start.
            let point = CGRect(x: ((control.frame.minX + control.frame.width * 0.22) * scale).rounded(),
                               y: (control.frame.midY * scale).rounded(), width: 1, height: 1)
            var pixel = [UInt8](repeating: 0, count: 4)
            guard let dot = image.cropping(to: point),
                  let space = CGColorSpace(name: CGColorSpace.sRGB),
                  let context = CGContext(data: &pixel, width: 1, height: 1, bitsPerComponent: 8, bytesPerRow: 4, space: space,
                                          bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { continue }
            context.draw(dot, in: CGRect(x: 0, y: 0, width: 1, height: 1))
            let linear = pixel.prefix(3).map { value -> Double in
                let part = Double(value) / 255
                return part <= 0.04045 ? part / 12.92 : pow((part + 0.055) / 1.055, 2.4)
            }
            let contrast = 1.05 / (0.2126 * linear[0] + 0.7152 * linear[1] + 0.0722 * linear[2] + 0.05)
            XCTAssertGreaterThan(contrast, 2.8, "\(look): the knob of \(control.identifier) on its track \(pixel.prefix(3))")
        }
    }
}
