import XCTest

/// AI trip suggestions (AI trips I2) on the seeded "Spring tour" (`-clearlist.uiTestSeedTrip YES`) with
/// `-clearlist.uiTestSeedTripAI YES`: the London stop holds a timed suggestion on its first day (between the museum and
/// lunch), an unchecked Idea and, on the second day, "Sky Garden". No server: the store's state is seeded in memory and
/// every action changes it there. The trip is a personal one (a local trip) unless `-clearlist.uiTestSeedVotes` shares it.
final class TripAIUITests: XCTestCase {
    private let walk = "00000000-0000-4000-c000-0000000000a1"
    private let idea = "00000000-0000-4000-c000-0000000000a2"
    private let poll = "00000000-0000-4000-c000-0000000000a3"

    override func setUpWithError() throws {
        continueAfterFailure = false
    }

    /// Cards sit at their time and in Ideas, say they aren't confirmed, and Accept makes a plan on a local trip.
    @MainActor
    func testACardSitsAtItsTimeAndAcceptMakesAPlan() {
        let app = launch(ai: true, votes: nil)
        openLondon(in: app, showing: .day(0))
        let card = reveal(app, "trip-ai-suggestion-\(walk)", band: 230...520)
        XCTAssertTrue(card.label.hasPrefix("AI suggestion, Walk in Hyde Park, "), card.label)
        XCTAssertTrue(card.label.hasSuffix(", not confirmed"), card.label)
        let museum = named(app, "British Museum"), lunch = named(app, "Lunch at Dishoom")
        XCTAssertTrue(museum.exists && lunch.exists)
        XCTAssertTrue(museum.frame.minY < card.frame.minY && card.frame.minY < lunch.frame.minY,
                      "Between the museum and lunch: \(museum.frame.minY) < \(card.frame.minY) < \(lunch.frame.minY)")
        capture("AI suggestion between plans", app: app)

        let accept = element(app, "trip-ai-accept-\(walk)")
        XCTAssertTrue(accept.waitForExistence(timeout: 10))
        XCTAssertGreaterThanOrEqual(accept.frame.height, 44, "A 44 pt target")
        accept.tap()
        XCTAssertTrue(waitUntil { !self.element(app, "trip-ai-suggestion-\(self.walk)").exists }, "The card is gone")
        XCTAssertTrue(waitUntil { self.named(app, "Walk in Hyde Park").exists }, "An ordinary plan took its place")
    }

    /// The whole path on the seeded trip, with no server: the sparkle, the consent, the questions, a generate that answers
    /// 202 and then moves a stage a read until it is ready, the new card in the stop's Ideas, Accept, and the plan row.
    @MainActor
    func testSuggestItineraryEndToEndFromSparkleToAPlan() {
        let app = launch(ai: true, votes: nil)
        openTrip(in: app)
        openStop(in: app, showing: .ideas)
        let sparkle = element(app, "trip-ai-generate")
        XCTAssertTrue(sparkle.waitForExistence(timeout: 20), "The sparkle is on the stop too")
        sparkle.tap()
        let next = element(app, "trip-ai-next")
        XCTAssertTrue(next.waitForExistence(timeout: 20))
        let thisStop = element(app, "trip-ai-scope-thisStop")
        XCTAssertTrue(thisStop.exists, "Opened from a stop it offers This Stop")
        thisStop.tap()
        next.tap()
        let once = element(app, "trip-ai-allow-once")
        XCTAssertTrue(once.waitForExistence(timeout: 20), "Consent comes before the questions")
        once.tap()
        let culture = element(app, "trip-ai-interest-culture")
        XCTAssertTrue(culture.waitForExistence(timeout: 20))
        culture.tap()
        let start = app.buttons["trip-ai-start"]
        XCTAssertTrue(waitUntil { start.isEnabled })
        start.tap()
        XCTAssertTrue(element(app, "trip-ai-cancel-generation").waitForExistence(timeout: 20), "The run is going")
        let result = element(app, "trip-ai-result")
        XCTAssertTrue(result.waitForExistence(timeout: 40), "The run finishes")
        XCTAssertEqual(result.label, "2 suggestions are ready")
        element(app, "trip-ai-done").tap()
        XCTAssertTrue(waitUntil { !self.element(app, "trip-ai-result").exists }, "The sheet closes")

        XCTAssertTrue(element(app, "trip-ai-ideas").waitForExistence(timeout: 20))
        let market = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@",
                                                                        "trip-ai-suggestion-", "AI suggestion, Tate Modern")).firstMatch
        let height = app.windows.firstMatch.frame.height
        func inView() -> Bool { market.exists && market.frame.minY > 120 && market.frame.maxY < height - 120 }
        for _ in 0..<3 where !inView() {
            for _ in 0..<10 where !inView() { nudge(app) }
            for _ in 0..<6 where !inView() { app.swipeDown() }
        }
        XCTAssertTrue(market.exists, "The new card is in Ideas: \(app.debugDescription.prefix(0))")
        XCTAssertTrue(market.label.hasSuffix(", not confirmed"), market.label)
        let id = market.identifier.replacingOccurrences(of: "trip-ai-suggestion-", with: "")
        XCTAssertFalse(planCard(app, "Tate Modern").exists, "A draft is not a plan: \(planCard(app, "Tate Modern").identifier) \(planCard(app, "Tate Modern").label)")
        // The card is on screen, but its buttons may sit under the tab bar: bring Accept clear of the bottom first.
        let accept = element(app, "trip-ai-accept-\(id)")
        for _ in 0..<10 where !(accept.isHittable && accept.frame.maxY < height - 140) { nudge(app) }
        accept.tap()
        XCTAssertTrue(waitUntil(timeout: 10) { !self.element(app, "trip-ai-suggestion-\(id)").exists }, "The card is gone")
        // The run gave it the first day of the scope, so the accepted plan sits on that day (an Idea has no day).
        app.showStopDay(day(0))
        let plan = planCard(app, "Tate Modern")
        for _ in 0..<12 where !plan.exists { nudge(app) }
        XCTAssertTrue(plan.exists, "An ordinary plan row took its place on the day")
        capture("Accepted suggestion as a plan", app: app)
    }

    /// An unscheduled suggestion sits under "AI Suggestions" in Ideas; one that needs checking asks before it's accepted.
    @MainActor
    func testAnIdeaAsksBeforeAcceptingWhatNeedsChecking() {
        let app = launch(ai: true, votes: nil)
        openLondon(in: app, showing: .ideas)
        XCTAssertTrue(element(app, "trip-ai-ideas").waitForExistence(timeout: 20), "A labelled AI section in Ideas")
        let card = reveal(app, "trip-ai-suggestion-\(idea)")
        XCTAssertEqual(card.label, "AI suggestion, Greenwich Market, Idea, not confirmed")
        XCTAssertTrue(card.value as? String != nil && (card.value as! String).contains("Needs checking"), "\(card.value ?? "")")
        element(app, "trip-ai-accept-\(idea)").tap()
        let anyway = app.buttons["Accept Anyway"]
        XCTAssertTrue(anyway.waitForExistence(timeout: 10), "Asks first")
        XCTAssertTrue(element(app, "trip-ai-suggestion-\(idea)").exists, "Nothing is accepted before the answer")
        anyway.tap()
        XCTAssertTrue(waitUntil { self.named(app, "Greenwich Market").exists })
    }

    /// An editor on a shared trip opens and closes a poll, discards and undoes.
    @MainActor
    func testAnEditorPollsDiscardsAndUndoes() {
        let app = launch(ai: true, votes: "editor")
        openLondon(in: app, showing: .day(0))
        _ = reveal(app, "trip-ai-suggestion-\(walk)")
        let askGroup = element(app, "trip-ai-poll-\(walk)")
        XCTAssertEqual(askGroup.label, "Ask Group to Vote")
        askGroup.tap()
        XCTAssertTrue(waitUntil { self.element(app, "trip-ai-poll-\(self.walk)").label == "Close Voting" })
        XCTAssertTrue(waitUntil { self.element(app, "trip-ai-vote-yes-\(self.walk)").exists }, "Members can vote while it's open")
        _ = reveal(app, "trip-ai-discard-\(walk)", band: 150...560)
        element(app, "trip-ai-discard-\(walk)").tap()
        let undo = element(app, "trip-ai-undo-\(walk)")
        XCTAssertTrue(undo.waitForExistence(timeout: 10), "Undo Discard: \(app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "trip-ai-")).allElementsBoundByIndex.map(\.identifier))")
        XCTAssertFalse(element(app, "trip-ai-accept-\(walk)").exists)
        _ = reveal(app, "trip-ai-undo-\(walk)", band: 150...560)
        undo.tap()
        XCTAssertTrue(waitUntil { self.element(app, "trip-ai-accept-\(self.walk)").exists }, "Back as a suggestion")
        capture("Poll open on a shared trip", app: app)
    }

    /// A viewer sees cards and votes, with the tallies, but has no decisions.
    @MainActor
    func testAViewerVotesButCannotDecide() {
        let app = launch(ai: true, votes: "viewer")
        openLondon(in: app, showing: .day(1))
        let card = reveal(app, "trip-ai-suggestion-\(poll)")
        XCTAssertTrue(card.label.hasPrefix("AI suggestion, Sky Garden, "), card.label)
        let tallies = element(app, "trip-ai-tallies-\(poll)")
        XCTAssertTrue(tallies.exists)
        XCTAssertEqual(tallies.label, "2 interested · 1 not for me · 1 haven't voted")
        XCTAssertFalse(element(app, "trip-ai-accept-\(poll)").exists, "A viewer can't accept")
        XCTAssertFalse(element(app, "trip-ai-discard-\(poll)").exists)
        XCTAssertFalse(element(app, "trip-ai-accept-day").exists)
        XCTAssertFalse(element(app, "trip-ai-generate").exists, "A viewer can't ask for suggestions either")
        let yes = element(app, "trip-ai-vote-yes-\(poll)")
        XCTAssertTrue(yes.exists)
        yes.tap()
        XCTAssertTrue(waitUntil { self.element(app, "trip-ai-tallies-\(self.poll)").label == "3 interested · 1 not for me · 0 haven't voted" },
                      element(app, "trip-ai-tallies-\(poll)").label)
        XCTAssertTrue(element(app, "trip-ai-vote-yes-\(poll)").isSelected, "My vote reads as selected")
    }

    /// All (the continuous agenda) with AI cards in it settles: opening it, scrolling it end to end, discarding a card
    /// and undoing it each let the app go idle again. These used to put the agenda into a layout loop that never ended
    /// (docs/IOS_RECOMMENDED_CHANGES.md 1.47): a hang here fails at the test's time limit. The day under the top keeps
    /// its header there, and the header still takes taps.
    @MainActor
    func testAllWithCardsSettlesWhileScrollingAndDeciding() {
        let app = launch(ai: true, votes: "editor")
        openLondon(in: app, showing: .all)
        XCTAssertTrue(element(app, "day-chip-all").isSelected, "All is on screen")
        let field = app.textFields["add-plan"]
        XCTAssertEqual(field.placeholderValue, "Add an idea…", "Ideas are at the top")

        // Into the first day: its header reaches the top (the add bar turns to the day) and stays there as the day moves.
        for _ in 0..<12 where field.placeholderValue == "Add an idea…" { nudge(app) }
        XCTAssertTrue(field.placeholderValue?.hasPrefix("Add a plan to ") == true, "Scrolled into the first day: \(field.placeholderValue ?? "")")
        let header = element(app, "day-header-\(day(0))")
        let museum = named(app, "British Museum")
        let headerTop = header.frame.minY, museumTop = museum.frame.minY
        nudge(app)
        XCTAssertLessThan(museum.frame.minY, museumTop - 50, "The day's plans moved up")
        XCTAssertEqual(header.frame.minY, headerTop, accuracy: 2, "The day's header stayed at the top")
        XCTAssertTrue(element(app, "day-open-\(day(0))").isHittable, "The header at the top still takes taps")

        for _ in 0..<6 { app.swipeUp() }
        XCTAssertTrue(field.placeholderValue?.hasPrefix("Add a plan to ") == true, "Scrolled into a day: \(field.placeholderValue ?? "")")
        for _ in 0..<8 where field.placeholderValue != "Add an idea…" { app.swipeDown() }
        XCTAssertTrue(waitUntil { field.placeholderValue == "Add an idea…" }, "Back at the top: \(field.placeholderValue ?? "")")

        _ = reveal(app, "trip-ai-discard-\(walk)", band: 150...560)
        element(app, "trip-ai-discard-\(walk)").tap()
        let undo = element(app, "trip-ai-undo-\(walk)")
        XCTAssertTrue(undo.waitForExistence(timeout: 10), "The card turns into its Undo Discard row")
        for _ in 0..<6 { app.swipeUp() }
        for _ in 0..<6 { app.swipeDown() }
        _ = reveal(app, "trip-ai-undo-\(walk)", band: 150...560)
        element(app, "trip-ai-undo-\(walk)").tap()
        XCTAssertTrue(waitUntil { self.element(app, "trip-ai-accept-\(self.walk)").exists }, "Back as a suggestion")
        for _ in 0..<6 { app.swipeUp() }
        XCTAssertTrue(element(app, "day-chip-all").isSelected, "Still All, and still answering")
    }

    /// Without the seed (and so without the feature) nothing about AI shows.
    @MainActor
    func testNothingShowsWithoutTheFeature() {
        let app = launch(ai: false, votes: nil)
        openLondon(in: app, showing: .ideas)
        XCTAssertTrue(element(app, "stop-ideas").waitForExistence(timeout: 20))
        let any = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "trip-ai-"))
        XCTAssertEqual(any.count, 0)
    }

    /// At the largest text size Accept stays reachable.
    @MainActor
    func testAcceptIsReachableAtTheLargestTextSize() {
        let app = launch(ai: true, votes: nil, extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        openLondon(in: app, showing: .day(0))
        XCTAssertTrue(element(app, "trip-ai-suggestion-\(walk)").waitForExistence(timeout: 20))
        let accept = element(app, "trip-ai-accept-\(walk)")
        let screen = app.windows.firstMatch.frame
        func bring(_ button: XCUIElement) { scrollBelowPinnedHeader(app, button) }
        bring(accept)
        XCTAssertTrue(accept.exists, "Accept is reachable by scrolling")
        XCTAssertGreaterThanOrEqual(accept.frame.height, 44, "and stays a 44 pt target")
        capture("AI suggestion at the largest size", app: app)
        let width = screen.width
        for id in ["accept", "edit", "discard"] {
            let button = element(app, "trip-ai-\(id)-\(walk)")
            bring(button)
            XCTAssertTrue(button.exists, id)
            XCTAssertGreaterThanOrEqual(button.frame.minX, 0, "\(id) starts on screen: \(button.frame)")
            XCTAssertLessThanOrEqual(button.frame.maxX, width, "\(id) ends on screen: \(button.frame)")
            XCTAssertTrue(button.isHittable, "\(id) is hittable: \(button.frame)")
        }
        bring(accept)
        XCTAssertTrue(accept.isHittable, "Accept is hittable before the tap: \(accept.frame)")
        let card = element(app, "trip-ai-card-\(walk)")
        XCTAssertGreaterThanOrEqual(card.frame.minX, 0, "The card starts on screen: \(card.frame)")
        XCTAssertLessThanOrEqual(card.frame.maxX, width, "The card ends on screen: \(card.frame)")
        accept.tap()
        capture("After Accept at the largest size", app: app)
        XCTAssertTrue(waitUntil { !self.element(app, "trip-ai-suggestion-\(self.walk)").exists }, "Tapping Accept worked (Accept was at \(accept.frame))")
        XCTAssertTrue(waitUntil { self.named(app, "Walk in Hyde Park").exists }, "and made a plan")
    }

    /// Scrolls until the middle of the element, where a tap lands, sits in the gap between the pinned day header (about 500 pt
    /// down at the largest text size) and the add bar and tab bar. Its middle, not all of it: at that size a button can be
    /// taller than the gap.
    @MainActor
    private func scrollBelowPinnedHeader(_ app: XCUIApplication, _ button: XCUIElement) {
        let screen = app.windows.firstMatch.frame
        let gap = 500 ... screen.height - 140
        // Past the target, the next drag is made shorter, or it swings from one side to the other for ever.
        var share: CGFloat = 1
        var last: CGFloat = 0
        for _ in 0..<16 {
            guard button.exists else { app.swipeUp(); last = 0; continue }
            let away = button.frame.midY - (gap.lowerBound + gap.upperBound) / 2
            // Inside the gap with 20 pt to spare. A drag from any nearer the middle could be short enough to count as a tap.
            if abs(away) < (gap.upperBound - gap.lowerBound) / 2 - 20 { return }
            if away * last < 0 { share = max(0.5, share * 0.6) }
            last = away
            let delta = max(-0.3, min(0.45, away * share / screen.height))
            let start = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: delta > 0 ? 0.75 : 0.6))
            let end = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: (delta > 0 ? 0.75 : 0.6) - delta))
            // Slowly: let go at the usual speed and the page coasts on some 250 pt, however short the drag.
            start.press(forDuration: 0.05, thenDragTo: end, withVelocity: XCUIGestureVelocity(rawValue: 100), thenHoldForDuration: 0.3)
        }
    }

    /// At the largest text size an editor's four buttons, Ask Group to Vote among them, wrap and stay on screen and hittable.
    @MainActor
    func testAnEditorsButtonsAndThePollFitAtTheLargestTextSize() {
        let app = launch(ai: true, votes: "editor", extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        openLondon(in: app, showing: .day(0))
        XCTAssertTrue(element(app, "trip-ai-suggestion-\(walk)").waitForExistence(timeout: 20))
        let width = app.windows.firstMatch.frame.width
        for id in ["accept", "edit", "discard", "poll"] {
            let button = element(app, "trip-ai-\(id)-\(walk)")
            scrollBelowPinnedHeader(app, button)
            XCTAssertTrue(button.exists, id)
            XCTAssertGreaterThanOrEqual(button.frame.minX, 0, "\(id) starts on screen: \(button.frame)")
            XCTAssertLessThanOrEqual(button.frame.maxX, width, "\(id) ends on screen: \(button.frame)")
            XCTAssertTrue(button.isHittable, "\(id) is hittable: \(button.frame)")
        }
        let askGroup = element(app, "trip-ai-poll-\(walk)")
        scrollBelowPinnedHeader(app, askGroup)
        askGroup.tap()
        XCTAssertTrue(waitUntil { self.element(app, "trip-ai-poll-\(self.walk)").label == "Close Voting" })
        for value in ["yes", "no"] {
            let vote = element(app, "trip-ai-vote-\(value)-\(walk)")
            scrollBelowPinnedHeader(app, vote)
            XCTAssertGreaterThanOrEqual(vote.frame.minX, 0, "\(value) starts on screen: \(vote.frame)")
            XCTAssertLessThanOrEqual(vote.frame.maxX, width, "\(value) ends on screen: \(vote.frame)")
            XCTAssertTrue(vote.isHittable, "\(value) vote is hittable: \(vote.frame)")
        }
        capture("Poll open at the largest size", app: app)
    }

    // MARK: Helpers

    private enum Showing { case all, ideas, day(Int) }

    /// The seeded London days: the trip starts three days from today (in London).
    private func day(_ offset: Int) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/London")!
        let date = calendar.date(byAdding: .day, value: 3 + offset, to: Date())!
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.timeZone = calendar.timeZone
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter.string(from: date)
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    /// Anything on screen whose label starts with `name` (a plan's card reads its name first).
    private func named(_ app: XCUIApplication, _ name: String) -> XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@ AND NOT identifier BEGINSWITH %@", name, "trip-ai-")).firstMatch
    }

    private func planCard(_ app: XCUIApplication, _ name: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND NOT identifier BEGINSWITH %@ AND NOT identifier BEGINSWITH %@ AND label BEGINSWITH %@",
                                         "plan-", "plan-check-", "plan-vote-", name)).firstMatch
    }

    /// Scrolls the agenda until the element is on screen.
    @MainActor
    private func reveal(_ app: XCUIApplication, _ id: String, band: ClosedRange<CGFloat>? = nil) -> XCUIElement {
        let target = element(app, id)
        for _ in 0..<24 where !onScreen(app, target, band: band) { nudge(app) }
        XCTAssertTrue(target.exists, id)
        return target
    }

    /// A short upward drag: the agenda moves by about a fifth of the screen, so neighbouring cards stay in sight.
    @MainActor
    private func nudge(_ app: XCUIApplication) {
        let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.7))
        from.press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)))
    }

    /// On screen by its frame (the card sits between the navigation bar and the add bar).
    @MainActor
    private func onScreen(_ app: XCUIApplication, _ target: XCUIElement, band: ClosedRange<CGFloat>? = nil) -> Bool {
        guard target.exists else { return false }
        let window = app.windows.firstMatch.frame
        if let band { return band.contains(target.frame.minY) }
        return target.frame.minY > 120 && target.frame.maxY < window.height - 120
    }

    @MainActor
    private func launch(ai: Bool, votes: String?, extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        var arguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                         "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast", "-clearlist.uiTestSeedPlaces", "YES"]
        if ai { arguments += ["-clearlist.uiTestSeedTripAI", "YES"] }
        if let votes { arguments += ["-clearlist.uiTestSeedVotes", votes] }
        app.launchArguments = arguments + extra
        app.launch()
        return app
    }

    @MainActor
    private func openTrip(in app: XCUIApplication) {
        app.listRow("Spring tour").tapToOpen()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 30))
    }

    @MainActor
    private func openStop(in app: XCUIApplication, showing: Showing) {
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 20))
        card.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 30))
        switch showing {
        case .all: app.showStopAll()
        case .ideas: app.showStopIdeas()
        case .day(let offset): app.showStopDay(day(offset))
        }
    }

    @MainActor
    private func openLondon(in app: XCUIApplication, showing: Showing) {
        openTrip(in: app)
        openStop(in: app, showing: showing)
    }

    @MainActor
    private func waitUntil(timeout: TimeInterval = 20, _ condition: @escaping () -> Bool) -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while Date() < deadline {
            if condition() { return true }
            RunLoop.current.run(until: Date().addingTimeInterval(0.1))
        }
        return condition()
    }

    @MainActor
    private func capture(_ name: String, app: XCUIApplication) {
        let attachment = XCTAttachment(screenshot: app.screenshot())
        attachment.name = name
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
