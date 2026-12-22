//
//  KitchenTests.swift
//  ClearlistTests
//
//  The kitchen hints and cooking controls (ClearList V2 G3, G9): `KitchenVectors.json`, Home's "cook it again", the
//  step shown away from the cooking screen, and the alerts and Watch context that carry it. Made-up data.
//

import Foundation
import Testing
@testable import Clearlist

private final class KitchenBundleToken {}

private struct Vectors: Decodable {
    struct AtHome: Decodable { var name: String, today: String, ingredients: [String], bought: [Kitchen.Bought], expect: [String: Kitchen.Hint] }
    struct Reuse: Decodable {
        var name: String, today: String, base: [String], excluding: [String], bought: [Kitchen.Bought]
        var candidates: [Kitchen.Dish], expect: [Kitchen.Reuse]
    }
    struct Price: Decodable {
        var name: String, today: String, preferred: String, ingredients: [String], prices: [Kitchen.Price], expect: Kitchen.Estimate?
    }
    struct Control: Decodable {
        var name: String, action: CookControl.Action, statuses: [[String]], focus: String?, named: String?, expect: String?
    }
    struct CookAgain: Decodable {
        struct Recipe: Decodable { var id: String, name: String, lastCooked: TimeInterval }
        struct Meal: Decodable { var name: String, date: String, done: Bool }
        struct Held: Decodable { var id: String, fingerprint: String }
        var name: String, now: TimeInterval, recipes: [Recipe], meals: [Meal], dismissed: Held?, expect: [String]
    }
    struct CookedLog: Decodable {
        struct Record: Decodable { var titles: [String], at: TimeInterval }
        var name: String, records: [Record], expect: [String: TimeInterval]
    }
    var atHome: [AtHome], reuse: [Reuse], price: [Price], control: [Control]
    var cookAgain: [CookAgain], cookedLog: [CookedLog]

    static func load() throws -> Vectors {
        let url = Bundle(for: KitchenBundleToken.self).url(forResource: "KitchenVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("KitchenVectors.json")
        return try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
    }
}

struct KitchenVectorTests {
    @Test func atHome() throws {
        for c in try Vectors.load().atHome {
            #expect(Kitchen.atHome(c.ingredients, bought: c.bought, today: c.today) == c.expect, "\(c.name)")
        }
    }

    @Test func reuse() throws {
        for c in try Vectors.load().reuse {
            #expect(Kitchen.reuse(c.base, candidates: c.candidates, excluding: Set(c.excluding), bought: c.bought, today: c.today) == c.expect, "\(c.name)")
        }
    }

    @Test func price() throws {
        for c in try Vectors.load().price {
            #expect(Kitchen.estimate(c.ingredients, prices: c.prices, preferred: c.preferred, today: c.today) == c.expect, "\(c.name)")
        }
    }

    @Test func control() throws {
        for c in try Vectors.load().control {
            let statuses = c.statuses.map { pair in
                (id: pair[0], status: ["done": CookPlan.Status.done, "ready": .ready, "running": .running, "paused": .paused,
                                       "blocked": .blocked][pair[1]]!)
            }
            #expect(CookControl.step(c.action, statuses: statuses, focus: c.focus, named: c.named) == c.expect, "\(c.name)")
        }
    }
}

/// The cases are the vectors' `cookAgain` and `cookedLog`, which Android runs too.
struct CookAgainTests {
    private var calendar: Calendar {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Europe/London")!
        return c
    }

    @Test func cookAgain() throws {
        for c in try Vectors.load().cookAgain {
            let now = Date(timeIntervalSince1970: c.now)
            var facts = HomeFeedFacts()
            facts.recipes = c.recipes.map { HomeRecipeFact(id: $0.id, name: $0.name, lastCooked: Date(timeIntervalSince1970: $0.lastCooked)) }
            facts.meals = c.meals.map { HomeMealFact(listID: "l", itemID: $0.name, name: $0.name, date: $0.date, slot: 2, isDone: $0.done) }
            var prefs = HomeFeedPrefs()
            if let held = c.dismissed {
                prefs.dismissed[held.id] = HomeFeedPrefs.Dismissal(fingerprint: held.fingerprint, at: now)
            }
            let shown = HomeFeed.make(facts, prefs: prefs, now: now, calendar: calendar).blocks
                .filter { $0.section == .suggestions }.flatMap(\.cards).map(\.id)
            #expect(shown == c.expect, "\(c.name)")
        }
    }

    @Test func cookedLog() throws {
        for c in try Vectors.load().cookedLog {
            var prefs = HomeFeedPrefs()
            for record in c.records { prefs.recordCooked(record.titles, at: Date(timeIntervalSince1970: record.at)) }
            #expect(prefs.cooked == c.expect.mapValues { Date(timeIntervalSince1970: $0) }, "\(c.name)")
        }
    }

    @Test func oldPrefsStillDecode() throws {
        let prefs = try JSONDecoder().decode(HomeFeedPrefs.self, from: Data(#"{"hiddenSections":[],"mutedKinds":[],"dismissed":{},"snoozed":{},"opens":{}}"#.utf8))
        #expect(prefs.cooked == nil)
    }
}

struct CookingGlanceTests {
    private func state() -> CookSessionState {
        var doc = RecipeDocument()
        doc.title = "Pasta"
        doc.steps = [
            RecipeDocument.Step(id: "s1", text: String(repeating: "a", count: 300), minutes: 10, handsOn: true),
            RecipeDocument.Step(id: "s2", text: "Rest.", minutes: 5, handsOn: false),
        ]
        var payload = CookPayload.make([CookingDish(document: doc)])
        payload.serveAt = 1_000_000 + 3_600
        let clock = CookClock(wall: 5_000_000, mono: 10, boot: "a")
        return CookSessionState(payload: payload, startedAt: 1_000_000, cooks: ["me"], me: "me",
                                anchor: CookAnchor(time: 1_000_000, clock: clock))
    }

    @Test func oneStepItsTimerAndNothingMore() throws {
        var session = state()
        let first = try #require(CookingGlance.make(session, now: 1_000_000))
        #expect(first.status == .ready && first.number == 1 && first.total == 2 && first.endsAt == nil && first.remaining == nil)
        #expect(first.text.count == CookingGlance.maxText)
        session.events = [CookEvent(id: "1", kind: "started", step: first.stepID, at: 1_000_000, by: "me")]
        let running = try #require(CookingGlance.make(session, now: 1_000_060))
        #expect(running.status == .running && running.remaining == 540)
        // On the phone's clock, not the session's.
        #expect(running.endsAt == Date(timeIntervalSince1970: 5_000_600))
        #expect(running.statusText(at: Date(timeIntervalSince1970: 5_000_600)) == "Time's up. Check the food.")
    }

    @Test func nothingWhenNothingIsCookingOrAllIsDone() {
        #expect(CookingGlance.make(nil, now: 0) == nil)
        var session = state()
        session.events = session.payload.steps.enumerated().map { CookEvent(id: "\($0)", kind: "finished", step: $1.id, at: 1_000_001, by: "me") }
        #expect(CookingGlance.make(session, now: 1_000_100) == nil)
    }

    @Test func theWatchContextCarriesItOnlyWhileCooking() throws {
        let glance = CookingGlance.make(state(), now: 1_000_000)
        let with = try #require(WatchPayload.context(lists: [], groceryListID: "", accountScope: "guest", style: nil,
                                                     nowNext: [], cooking: glance))
        let data = try #require(with["cooking"] as? Data)
        #expect(try JSONDecoder().decode(CookingGlance.self, from: data) == glance)
        let without = try #require(WatchPayload.context(lists: [], groceryListID: "", accountScope: "guest", style: nil, nowNext: []))
        #expect(without["cooking"] == nil)
    }
}
