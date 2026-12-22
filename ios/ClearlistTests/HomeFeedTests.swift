import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// ClearList V2's shell and Home (docs/clearlist-v2/ARCHITECTURE.md A1 to A3).
@MainActor
@Suite struct HomeFeedTests {
    private static let now = Date(timeIntervalSince1970: 1_798_020_000)

    private func defaults() -> UserDefaults {
        let name = "HomeFeedTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        defaults.removePersistentDomain(forName: name)
        return defaults
    }

    private func card(_ kind: HomeCardKind, fingerprint: String = "1", count: Int? = nil) -> HomeCard {
        HomeCard(id: "\(kind.rawValue):x", kind: kind, fingerprint: fingerprint, count: count)
    }

    @Test func everySharedVectorHolds() throws {
        let url = Bundle(for: HomeFeedBundleToken.self).url(forResource: "HomeFeedVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("HomeFeedVectors.json")
        let result = HomeFeedVectorRunner.run(try Data(contentsOf: url))
        #expect(result.failures.isEmpty, "\(result.failures.joined(separator: "\n"))")
        #expect(result.checked >= 57)
    }

    @Test func v2IsOffUntilItIsTurnedOnAndNeverInABuildThatDoesNotOfferIt() {
        let defaults = defaults()
        #expect(!V2Flags.shell(in: defaults))
        #expect(!V2Flags.isShellOn(stored: true, offered: false))
        #expect(V2Flags.isShellOn(stored: true, offered: true))
        #expect(StartScreen.stored(in: defaults) == .lists)
        defaults.set("nonsense", forKey: StartScreen.key)
        #expect(StartScreen.stored(in: defaults) == .lists)
    }

    @Test func theTabsAreThoseOfTheBriefAndV1KeepsItsTwo() {
        #expect(ShellTab.v1.map(\.title) == ["Lists", "Analytics"])
        #expect(ShellTab.v2.map(\.title) == ["Home", "Lists", "Groups"])
    }

    @Test func choicesAreKeptAndResetKeepsUse() {
        let defaults = defaults()
        defaults.set(true, forKey: V2Flags.shellKey)
        let store = HomeFeedStore(defaults: defaults)
        store.change { $0.dismiss(card(.overdue), now: Self.now); $0.mute(.lowStock); $0.hiddenSections.insert(.plans) }
        let list = UUID()
        store.recordOpen(list, now: Self.now)
        let again = HomeFeedStore(defaults: defaults)
        #expect(again.prefs.mutedKinds == [.lowStock] && again.prefs.hiddenSections == [.plans] && again.prefs.dismissed.count == 1)
        again.reset()
        #expect(again.prefs.mutedKinds.isEmpty && again.prefs.hiddenSections.isEmpty && again.prefs.dismissed.isEmpty)
        #expect(again.prefs.use(of: list.uuidString, now: Self.now).count == 1)
        again.forget()
        #expect(HomeFeedStore(defaults: defaults).prefs == HomeFeedPrefs())
    }

    @Test func v1RecordsNothing() {
        let defaults = defaults()
        HomeFeedStore(defaults: defaults).recordOpen(UUID(), now: Self.now)
        #expect(defaults.data(forKey: HomeFeedPrefs.key) == nil)
    }

    @Test func useIsBoundedAndForgotten() {
        var prefs = HomeFeedPrefs()
        for minute in 0..<30 { prefs.recordOpen("A", now: Self.now.addingTimeInterval(Double(minute) * 60)) }
        #expect(prefs.opens["a"]?.count == HomeFeedPrefs.maxOpens)
        prefs.recordOpen("B", now: Self.now.addingTimeInterval(HomeFeedPrefs.useWindow + 3_600))
        #expect(prefs.opens["a"] == nil && prefs.opens["b"]?.count == 1)
    }

    @Test func dismissalsAreBoundedOldestFirst() {
        var prefs = HomeFeedPrefs()
        for index in 0..<(HomeFeedPrefs.maxDismissed + 5) {
            prefs.dismiss(HomeCard(id: "overdue:\(index)", kind: .overdue, fingerprint: "1"), now: Self.now.addingTimeInterval(Double(index)))
        }
        #expect(prefs.dismissed.count == HomeFeedPrefs.maxDismissed)
        #expect(prefs.dismissed["overdue:4"] == nil && prefs.dismissed["overdue:5"] != nil)
    }

    @Test func aSnoozeEndsWhenTomorrowStarts() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        var prefs = HomeFeedPrefs()
        let card = card(.inbox, count: 1)
        prefs.snooze(card, now: Self.now, calendar: calendar)
        let midnight = WidgetTimelines.startOfTomorrow(Self.now, calendar: calendar)
        #expect(prefs.hides(card, now: midnight.addingTimeInterval(-1)))
        #expect(!prefs.hides(card, now: midnight))
    }

    @Test func pinnedListsCannotBeDismissedPutOffOrStopped() {
        var prefs = HomeFeedPrefs()
        let card = card(.pinned)
        prefs.dismiss(card, now: Self.now)
        prefs.snooze(card, now: Self.now, calendar: .current)
        prefs.mute(.pinned)
        #expect(!prefs.hides(card, now: Self.now))
    }

    @Test func everyKindExplainsItself() {
        for kind in HomeCardKind.allCases { #expect(!kind.name.isEmpty && !kind.why.isEmpty && !kind.symbol.isEmpty) }
        #expect(HomeCardKind.lowStock.why.contains("can't see what you have at home"))
    }

    @Test func cardWords() {
        #expect(HomeCardText.title(card(.approvals, count: 1)) == "1 tick to approve")
        #expect(HomeCardText.title(card(.inbox, count: 3)) == "3 items to review")
        #expect(HomeCardText.capitalised("oat milk") == "Oat milk")
        #expect(HomeCardText.starts(0) == "Starts today" && HomeCardText.starts(1) == "Starts tomorrow" && HomeCardText.starts(5) == "Starts in 5 days")
        var trip = card(.trip)
        trip.days = -2
        #expect(HomeCardText.detail(trip, now: Self.now) == "Under way")
    }

    @Test func aTripsOverlappingPlansAreFound() throws {
        let context = ModelContext(try ModelContainer(for: ClearList.self, configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)))
        let start = Date(timeIntervalSince1970: 1_798_020_000)
        let trip = ClearList(name: "Rome", emoji: "✈️")
        trip.layout = TripLayout.itinerary
        trip.eventDate = start
        context.insert(trip)
        let day = TripTime.localDate(start, zone: TripTree.zone(of: trip, in: [trip]))
        for (name, offset) in [("Lunch", 0.0), ("Museum", 1_800)] {
            let item = ListItem(name: name)
            item.dayDate = day
            item.startAt = start.addingTimeInterval(offset)
            item.durationMinutes = 60
            context.insert(item)
            item.list = trip
        }
        try context.save()
        let facts = HomeFactsCollector.trips(in: [trip], accountScope: SupabaseManager.shared.accountLease.scope, now: start)
        #expect(facts.count == 1)
        #expect(facts.first?.clashes.map(\.planName) == ["Museum"] && facts.first?.clashes.first?.otherName == "Lunch")
    }
}

private final class HomeFeedBundleToken {}
