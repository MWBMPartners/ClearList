import XCTest

/// The ideas board's votes (M9c §A6/§A8.2) on the seeded "Spring tour" (`-clearlist.uiTestSeedTrip YES`) made a shared
/// trip by `-clearlist.uiTestSeedVotes YES`: the London stop has three ideas (Borough Market, Thames walk, Camden Market,
/// by sort order) and Camden Market already has two votes from other people. No server: `SharedVotes` is seeded in memory
/// and a tap stays there as an unsent vote.
final class TripVotesUITests: XCTestCase {
    private static let ideaNames = ["Borough Market", "Thames walk", "Camden Market", "Old idea"]

    override func setUpWithError() throws {
        continueAfterFailure = false
        MainActor.assumeIsolated { XCUIDevice.shared.orientation = .portrait }
    }

    /// I3 (2 votes) first; voting for I2 puts it second (1 vote beats 0), and taking the vote back puts it last again.
    @MainActor
    func testIdeasSortByVotesAndTheVoteButtonToggles() {
        let app = launch(votes: "YES")
        openLondon(in: app)
        XCTAssertTrue(waitUntil { self.order(in: app) == ["Camden Market", "Borough Market", "Thames walk", "Old idea"] },
                      "Most votes first, then sort order: \(order(in: app))")
        let header = element(app, "stop-ideas")
        XCTAssertTrue(waitUntil { header.label == "Ideas, 4, most votes first" }, header.label)
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "plan-vote-")).count, 3,
                       "Only the three live Idea cards have a vote button: not the crossed-out one, not the scheduled plans")
        XCTAssertFalse(app.buttons["plan-vote-" + String(ideaCard(app, "Old idea").identifier.dropFirst(5))].exists, "No vote on a crossed-out idea")
        let third = voteButton(app, "Camden Market")
        XCTAssertEqual(third.label, "Vote")
        XCTAssertEqual(third.value as? String, "2 votes")
        XCTAssertFalse(third.isSelected)
        capture("Ideas by votes", app: app)

        let second = voteButton(app, "Thames walk")
        XCTAssertEqual(second.value as? String, "No votes")
        second.tap()
        XCTAssertTrue(waitUntil { self.voteButton(app, "Thames walk").value as? String == "Your vote" },
                      "\(voteButton(app, "Thames walk").value ?? "")")
        XCTAssertTrue(voteButton(app, "Thames walk").isSelected, "A vote of mine reads as selected")
        XCTAssertTrue(waitUntil { self.order(in: app) == ["Camden Market", "Thames walk", "Borough Market", "Old idea"] },
                      "One vote beats none: \(order(in: app))")
        capture("Ideas after a vote", app: app)

        voteButton(app, "Thames walk").tap()
        XCTAssertTrue(waitUntil { self.voteButton(app, "Thames walk").value as? String == "No votes" })
        XCTAssertFalse(voteButton(app, "Thames walk").isSelected)
        XCTAssertTrue(waitUntil { self.order(in: app) == ["Camden Market", "Borough Market", "Thames walk", "Old idea"] },
                      "Back to sort order: \(order(in: app))")
    }

    /// Viewers vote too (they only can't add or drag).
    @MainActor
    func testViewersCanVoteButNotAddPlans() {
        let app = launch(votes: "viewer")
        openLondon(in: app)
        XCTAssertTrue(waitUntil { self.order(in: app).first == "Camden Market" })
        XCTAssertFalse(app.textFields["add-plan"].exists, "A viewer has no add bar")
        let button = voteButton(app, "Borough Market")
        XCTAssertTrue(button.exists)
        button.tap()
        XCTAssertTrue(waitUntil { self.voteButton(app, "Borough Market").value as? String == "Your vote" })
        XCTAssertTrue(waitUntil { self.order(in: app) == ["Camden Market", "Borough Market", "Thames walk", "Old idea"] })
    }

    /// A personal trip has no votes: no buttons, no "most votes first", ideas by sort order.
    @MainActor
    func testAPersonalTripShowsNoVotes() {
        let app = launch(votes: nil)
        openLondon(in: app)
        XCTAssertTrue(element(app, "stop-ideas").waitForExistence(timeout: 30))
        XCTAssertEqual(element(app, "stop-ideas").label, "Ideas, 2")
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "plan-vote-")).count, 0)
        XCTAssertFalse(element(app, "stop-ideas-sorted").exists)
        XCTAssertEqual(order(in: app), ["Borough Market", "Thames walk"])
    }

    /// The store holds votes for the stop, but the trip is personal: still no votes on screen.
    @MainActor
    func testAPersonalTripShowsNoVotesEvenWhenTheStoreHoldsSome() {
        let app = launch(votes: "personal")
        openLondon(in: app)
        XCTAssertTrue(element(app, "stop-ideas").waitForExistence(timeout: 30))
        XCTAssertEqual(element(app, "stop-ideas").label, "Ideas, 4")
        XCTAssertEqual(app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@", "plan-vote-")).count, 0)
        XCTAssertFalse(element(app, "stop-ideas-sorted").exists)
        XCTAssertEqual(order(in: app), ["Borough Market", "Thames walk", "Camden Market", "Old idea"], "Sort order, not votes")
    }

    /// At the largest text size the button sits under the text, hittable, and the name isn't cut to one line.
    @MainActor
    func testVoteButtonAtLargestTextSize() {
        let app = launch(votes: "YES", extra: ["-UIPreferredContentSizeCategoryName", "UICTContentSizeCategoryAccessibilityXXXL"])
        openLondon(in: app)
        let button = voteButton(app, "Camden Market")
        XCTAssertTrue(button.waitForExistence(timeout: 30))
        XCTAssertTrue(waitUntil { button.isHittable }, "The vote button can be tapped")
        let card = ideaCard(app, "Camden Market")
        XCTAssertTrue(card.exists)
        XCTAssertGreaterThanOrEqual(button.frame.minY, card.frame.maxY - 1, "The button is under the card's text: \(button.frame) vs \(card.frame)")
        XCTAssertGreaterThan(card.frame.width, button.frame.width * 1.5, "The name keeps the card's width")
        capture("Vote button at the largest size", app: app)
        button.tap()
        XCTAssertTrue(waitUntil { self.voteButton(app, "Camden Market").value as? String == "3 votes, including yours" })
    }

    /// The card's menu has Vote outside the editors' entries (a viewer has it, and no Delete), and Remove Vote once voted.
    @MainActor
    func testTheCardMenuOffersVoteAndRemoveVote() {
        let app = launch(votes: "viewer")
        openLondon(in: app)
        let card = ideaCard(app, "Thames walk")
        XCTAssertTrue(card.waitForExistence(timeout: 30))
        card.press(forDuration: 1.0)
        let vote = menuEntry(app, "Vote")
        XCTAssertTrue(vote.waitForExistence(timeout: 10), "The menu offers Vote to a viewer")
        XCTAssertTrue(menuEntry(app, "View Details").exists)
        XCTAssertFalse(menuEntry(app, "Delete").exists, "A viewer has none of the editors' entries")
        vote.tap()
        XCTAssertTrue(waitUntil { self.voteButton(app, "Thames walk").value as? String == "Your vote" },
                      "\(voteButton(app, "Thames walk").value ?? "")")
        ideaCard(app, "Thames walk").press(forDuration: 1.0)
        let remove = menuEntry(app, "Remove Vote")
        XCTAssertTrue(remove.waitForExistence(timeout: 10), "Once voted, the menu takes it back")
        remove.tap()
        XCTAssertTrue(waitUntil { self.voteButton(app, "Thames walk").value as? String == "No votes" })
    }

    // MARK: Helpers

    /// A context-menu entry by its title (not a card's own vote button, whose label is "Vote" too).
    private func menuEntry(_ app: XCUIApplication, _ title: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "label == %@ AND NOT identifier BEGINSWITH %@", title, "plan-vote-")).firstMatch
    }

    private func element(_ app: XCUIApplication, _ id: String) -> XCUIElement {
        app.descendants(matching: .any)[id].firstMatch
    }

    private func ideaCard(_ app: XCUIApplication, _ name: String) -> XCUIElement {
        app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND NOT identifier BEGINSWITH %@ AND NOT identifier BEGINSWITH %@ AND label BEGINSWITH %@",
                                         "plan-", "plan-check-", "plan-vote-", name)).firstMatch
    }

    private func voteButton(_ app: XCUIApplication, _ name: String) -> XCUIElement {
        let card = ideaCard(app, name)
        guard card.exists else { return app.buttons["plan-vote-missing"] }
        return app.buttons[card.identifier.replacingOccurrences(of: "plan-", with: "plan-vote-")]
    }

    /// The ideas' names top to bottom.
    private func order(in app: XCUIApplication) -> [String] {
        Self.ideaNames.compactMap { name -> (String, CGFloat)? in
            let card = ideaCard(app, name)
            return card.exists ? (name, card.frame.minY) : nil
        }.sorted { $0.1 < $1.1 }.map(\.0)
    }

    @MainActor
    private func launch(votes: String?, extra: [String] = []) -> XCUIApplication {
        let app = XCUIApplication()
        var arguments = ["-clearlist.skippedAuth", "YES", "-clearlist.tipShownCount", "9", "-clearlist.uiTestTapWindow", "0.2",
                         "-clearlist.uiTestSeedTrip", "YES", "-clearlist.uiTestSeedWeather", "forecast",
                         "-clearlist.uiTestSeedPlaces", "YES"]
        if let votes { arguments += ["-clearlist.uiTestSeedVotes", votes] }
        app.launchArguments = arguments + extra
        app.launch()
        return app
    }

    @MainActor
    private func openLondon(in app: XCUIApplication) {
        let row = app.buttons["list-Spring tour"]
        XCTAssertTrue(row.waitForExistence(timeout: 60), "The seeded trip is on the Lists tab")
        app.revealOnLists(row)
        row.tap()
        XCTAssertTrue(element(app, "trip-overview").waitForExistence(timeout: 30))
        let card = app.buttons.matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label BEGINSWITH %@", "stop-card-", "London")).firstMatch
        XCTAssertTrue(card.waitForExistence(timeout: 20))
        card.tap()
        XCTAssertTrue(element(app, "stop-agenda").waitForExistence(timeout: 30))
        app.showStopIdeas()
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
