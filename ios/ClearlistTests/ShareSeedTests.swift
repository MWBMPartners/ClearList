import Foundation
import Testing
@testable import Clearlist

// The share sheet's starting rows and the widget's list and event helpers. The widget and share
// extension call these from UtilitiesAppGroup.swift, which the app compiles as well.

@Suite struct ShareSeedTests {

    private func names(_ seed: String, maxItems: Int = 100, maxNameLength: Int = 200) -> [String] {
        ShareSeed.names(from: seed, maxItems: maxItems, maxNameLength: maxNameLength)
    }

    @Test func titleSplitsAndCaps() {
        #expect(names("milk, eggs\nbread ,  , \n  jam  ") == ["milk", "eggs", "bread", "jam"])
        #expect(names(" , \n ,").isEmpty)
        let many = (1...150).map { "item\($0)" }.joined(separator: ",")
        #expect(names(many).count == 100)
        #expect(names(many).last == "item100")
        #expect(names(many, maxItems: 3) == ["item1", "item2", "item3"])
        let long = String(repeating: "x", count: 250)
        #expect(names("\(long), short", maxNameLength: 200).map(\.count) == [200, 5])
        // Only commas and newlines split: "and" and semicolons stay in the name.
        #expect(names("salt and pepper; oil") == ["salt and pepper; oil"])
    }

    @Test func seedTextIsTheTitleElseTheLastPathComponentWithSpaces() {
        let url = URL(string: "https://example.com/recipes/easy-pancake-batter")
        #expect(ShareSeed.text(pageTitle: "Pancakes", pageURL: url) == "Pancakes")
        #expect(ShareSeed.text(pageTitle: "", pageURL: url) == "easy pancake batter")
        #expect(ShareSeed.text(pageTitle: "", pageURL: nil) == "")
    }

    @Test func singleTitleUsesHostAsRecipe() {
        // The share view treats one piece (or none) as a single item named by the whole seed, and
        // takes the page's host as the recipe name; more than one piece becomes one row each.
        #expect(names("Best pancakes ever").count == 1)
        #expect(names("flour, eggs").count == 2)
        #expect(URL(string: "https://www.example.com/p/x")?.host == "www.example.com")
    }
}

@Suite struct WidgetHelperTests {

    private func list(_ id: String, pinned: Bool = false, event: Date? = nil) -> WidgetListSnapshot {
        WidgetListSnapshot(id: id, name: id, emoji: "🛒", accentColorHex: "#34C759", isPinned: pinned, eventDate: event, items: [])
    }

    @Test func boundariesIncludeStartAndMidnightsAcrossDST() throws {
        // Fixed 24 hours before, the event itself and the end of the celebration, whatever the clock does.
        // London springs forward on 29 March 2026; the day before the event is then 23 clock hours earlier.
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try #require(TimeZone(identifier: "Europe/London"))
        let event = try #require(calendar.date(from: DateComponents(year: 2026, month: 3, day: 29, hour: 12)))
        let long = event.addingTimeInterval(-10 * 86_400)
        #expect(EventPhase.boundaries(of: event, after: long)
                == [event.addingTimeInterval(-86_400), event, event.addingTimeInterval(EventPhase.celebrationWindow)])
        #expect(EventPhase.celebrationWindow == 3_600)
        #expect(EventPhase.boundaries(of: nil, after: long).isEmpty)
    }

    @Test func boundariesAlreadyPastAreDropped() {
        let event = Date(timeIntervalSince1970: 1_800_000_000)
        #expect(EventPhase.boundaries(of: event, after: event.addingTimeInterval(-3_600))
                == [event, event.addingTimeInterval(3_600)])
        // A boundary exactly at `now` is not "after" it.
        #expect(EventPhase.boundaries(of: event, after: event) == [event.addingTimeInterval(3_600)])
        #expect(EventPhase.boundaries(of: event, after: event.addingTimeInterval(3_600)).isEmpty)
    }

    @Test func resolveFallsBackToPrimary() {
        let all = [list("a"), list("b", pinned: true), list("c")]
        #expect(WidgetListSnapshot.resolve(configuredID: "c", in: all, groceryID: "a")?.id == "c")
        // None configured, or the configured list is gone: the grocery list, else the pinned one, else the first.
        #expect(WidgetListSnapshot.resolve(configuredID: nil, in: all, groceryID: "c")?.id == "c")
        #expect(WidgetListSnapshot.resolve(configuredID: "gone", in: all, groceryID: nil)?.id == "b")
        #expect(WidgetListSnapshot.resolve(configuredID: "gone", in: [list("x"), list("y")], groceryID: nil)?.id == "x")
        #expect(WidgetListSnapshot.resolve(configuredID: "a", in: [], groceryID: nil) == nil)
    }

    @Test func deepLinkOpensTheList() {
        #expect(list("abc-123").deepLink.absoluteString == "clearlist://list?id=abc-123")
        #expect(list("a b").deepLink.absoluteString == "clearlist://list?id=a%20b")
    }

    @Test func liveEventShowsUntilTheCelebrationEnds() {
        let event = Date(timeIntervalSince1970: 1_800_000_000)
        let s = list("a", event: event)
        #expect(s.liveEvent(at: event.addingTimeInterval(-1)) == event)
        #expect(s.liveEvent(at: event.addingTimeInterval(3_599)) == event)
        #expect(s.liveEvent(at: event.addingTimeInterval(3_600)) == nil)
        #expect(list("b").liveEvent(at: event) == nil)
    }
}
