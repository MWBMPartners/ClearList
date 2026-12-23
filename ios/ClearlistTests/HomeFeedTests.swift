import Foundation
import SwiftData
import SwiftUI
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

    /// Whether `change` tells whoever draws from the store's prefs to draw again.
    private func drawsAgain(_ store: HomeFeedStore, _ change: () -> Void) -> Bool {
        final class Told: @unchecked Sendable { var yes = false }
        let told = Told()
        withObservationTracking { _ = store.prefs } onChange: { told.yes = true }
        change()
        return told.yes
    }

    /// The screens behind a list being opened aren't drawn again for it: that held up the list as it slid in.
    @Test func openingAListDrawsNoOtherScreenAgain() {
        let defaults = defaults()
        defaults.set(true, forKey: V2Flags.shellKey)
        let store = HomeFeedStore(defaults: defaults), id = UUID()
        #expect(!drawsAgain(store) { store.recordOpen(id, now: Self.now) })
        #expect(store.prefs.opens[id.uuidString.lowercased()] != nil)
        #expect(HomeFeedStore(defaults: defaults).prefs == store.prefs)
        #expect(drawsAgain(store) { store.change { $0.recordCooked(["soup"], at: Self.now) } })
        #expect(drawsAgain(store) { store.forget() })
    }

    /// Made again by the app around them, the tabs and the open list are the same screens (`.equatable()`).
    @Test func theTabsAndAnOpenListAreTheSameScreenWhenMadeAgain() {
        let list = ClearList(name: "Groceries"), other = ClearList(name: "Camping")
        #expect(HomeView(tabs: ShellTab.v2) == HomeView(tabs: ShellTab.v2))
        #expect(HomeView(tabs: ShellTab.v2) != HomeView(tabs: ShellTab.v1))
        #expect(ListDestination(list: list) { _ in } == ListDestination(list: list) { _ in })
        #expect(ListDestination(list: list) { _ in } != ListDestination(list: other) { _ in })
        #expect(OpenTotal(in: [list, other]) { Text("\($0.left)") } == OpenTotal(in: [list, other]) { Text("\($0.left)") })
        #expect(OpenTotal(in: [list]) { Text("\($0.left)") } != OpenTotal(in: [list, other]) { Text("\($0.left)") })
        // Made anew each time, the store would count as a changed setting.
        #expect(AppGroup.defaults === AppGroup.defaults)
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

    // MARK: Cancel-by, meals, projects and running low

    private static let morning = Date(timeIntervalSince1970: 1_798_020_000)

    private func store() throws -> ModelContext {
        ModelContext(try ModelContainer(for: ClearList.self, PurchaseHistory.self, UserCustomItem.self,
                                        configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)))
    }

    private func list(_ name: String, in context: ModelContext, items: [String] = [], type: ListType = .general,
                      foreign: Bool = false) -> ClearList {
        let list = ClearList(name: name, emoji: "📋", listType: type)
        if foreign { (list.isSharedRemotely, list.sharedAccountScope) = (true, "someone-else") }
        context.insert(list)
        for (order, name) in items.enumerated() { add(name, to: list, order: order, in: context) }
        return list
    }

    @discardableResult
    private func add(_ name: String, to list: ClearList, order: Int = 0, in context: ModelContext) -> ListItem {
        let item = ListItem(name: name, sortOrder: order)
        context.insert(item)
        item.list = list
        return item
    }

    @Test func aTripsCancelByProgressAndNextStepAreCollected() throws {
        let context = try store()
        let trip = list("Rome", in: context, items: ["Hotel", "Flight", "Old", "Ticked"])
        trip.layout = TripLayout.itinerary
        trip.eventDate = Self.morning
        let items = Dictionary(uniqueKeysWithValues: trip.items.map { ($0.name, $0) })
        items["Hotel"]?.cancelByText = "2026-12-23 18:00 Europe/Rome assumed"
        items["Flight"]?.cancelByText = "2026-12-23 18:00 Nowhere/Town"
        items["Old"]?.cancelByText = "2026-12-23 Europe/Rome"
        items["Old"]?.setCrossedOut(true, by: nil)
        items["Ticked"]?.cancelByText = "2026-12-23 Europe/Rome"
        items["Ticked"]?.isChecked = true
        let foreign = list("Theirs", in: context, items: ["Secret"], foreign: true)
        foreign.layout = TripLayout.itinerary
        foreign.parentListID = trip.id
        foreign.items.first?.cancelByText = "2026-12-23 Europe/Rome"
        try context.save()

        let facts = HomeFactsCollector.trips(in: [trip, foreign], accountScope: "guest", now: Self.morning)
        #expect(facts.count == 1)
        #expect(facts.first?.deadlines?.map(\.name) == ["Hotel"])
        #expect(facts.first?.deadlines?.first?.cancelBy == "2026-12-23 18:00 Europe/Rome assumed")
        #expect(facts.first?.done == 1 && facts.first?.total == 3)
        #expect(facts.first?.step == HomeTripFact.Step(kind: "decideCancellation", name: "Hotel"))
    }

    @Test func mealsAndTheirShoppingAreCollectedFromWhatTheAccountCanSee() throws {
        let context = try store()
        let plan = list("Week", in: context, items: ["Soup", "Pie", "Choose"])
        plan.layout = ProjectLayout.project
        plan.projectType = ProjectType.mealPlan.rawValue
        let items = Dictionary(uniqueKeysWithValues: plan.items.map { ($0.name, $0) })
        #expect(items["Soup"]?.setMeal(PlannedMeal(date: "2026-12-23", slot: .dinner)) == true)
        #expect(items["Pie"]?.setMeal(PlannedMeal(date: "2026-12-23", slot: .lunch)) == true)
        items["Pie"]?.setCrossedOut(true, by: nil)

        let shopping = list("Shop", in: context, items: ["Leek", "Stock", "Bread", "Own"], type: .grocery)
        let foreign = list("Theirs", in: context, items: ["Leek"], type: .grocery, foreign: true)
        let link = LocalProjectLink(role: .shopping, kind: .list, target: shopping.id)
        plan.localProjectLinks = [link]
        let other = UUID()
        for item in shopping.items + foreign.items where item.name != "Own" {
            let record = MealShoppingRecord(key: item.name, name: item.name, amount: nil, unit: nil,
                                            link: (item.name == "Bread" ? other : link.id).uuidString)
            #expect(item.setMealShopping(record))
        }
        shopping.items.first { $0.name == "Stock" }?.isChecked = true
        try context.save()

        #expect(HomeFactsCollector.meals(on: [plan]).map(\.name) == ["Soup"])
        #expect(HomeFactsCollector.meals(on: [plan]).first?.slot == MealShopping.Slot.dinner.rawValue)
        let visible = [plan, shopping, foreign].filter { $0.isVisible(in: "guest") }
        #expect(HomeFactsCollector.mealShopping(for: [plan], in: visible, links: [:]) == [plan.id.uuidString.lowercased(): 1])
    }

    @Test func runningLowHintsAreTwoAtMostShareHomesDismissalAndFollowTheSetting() throws {
        let context = try store()
        let grocery = list("Groceries", in: context, items: ["Eggs"], type: .grocery)
        _ = list("Theirs", in: context, items: ["Milk"], foreign: true)
        for name in ["milk", "bread", "tea", "eggs"] {
            for weeks in 1...4 {
                let record = PurchaseHistory(itemName: name, quantity: 1, unit: "each", listName: "Groceries")
                record.purchasedAt = Self.morning.addingTimeInterval(Double(-weeks * 7) * 86_400)
                context.insert(record)
            }
        }
        try context.save()
        func hints(_ prefs: HomeFeedPrefs = HomeFeedPrefs(), smart: Bool = true, scope: String = "guest") -> [HomeCard] {
            HomeFactsCollector.runningLow(on: grocery, in: context, accountScope: scope, smartSuggestions: smart, prefs: prefs,
                                          now: Self.morning)
        }
        // Eggs are already on the list; another account's list doesn't count milk as waiting.
        #expect(hints().map(\.name) == ["bread", "milk"])
        var prefs = HomeFeedPrefs()
        prefs.dismiss(hints()[0], now: Self.morning)
        #expect(hints(prefs).map(\.name) == ["milk", "tea"])
        prefs.mute(.lowStock)
        #expect(hints(prefs).isEmpty)
        #expect(hints(smart: false).isEmpty)
        #expect(grocery.items.count == 1)
    }

    @Test func onlyANewAttentionCardIsNews() {
        func feed(_ ids: [String], count: Int = 1) -> HomeFeed {
            HomeFeed(blocks: ids.isEmpty ? [] : [.init(section: .attention, cards: ids.map {
                HomeCard(id: $0, kind: .overdue, fingerprint: "\(count)", count: count)
            }, more: 0)])
        }
        var news = HomeNews()
        #expect(news.news(in: feed(["a"])).isEmpty)
        #expect(news.news(in: feed(["a"], count: 2)).isEmpty)
        #expect(news.news(in: feed(["a", "b"])).map(\.id) == ["b"])
        #expect(news.news(in: feed([])).isEmpty)
        #expect(news.news(in: feed(["a"])).map(\.id) == ["a"])
    }

    @Test func homeIsWorkedOutAgainWhenACancelByComesUpDueOrGoes() {
        var facts = HomeFeedFacts()
        var trip = HomeTripFact(id: "t", name: "t", emoji: "", accentColorHex: "", startDay: "", endDay: "", zoneID: "GMT")
        trip.deadlines = [.init(planID: "p", name: "p", stopID: "s", cancelBy: "2026-12-30 10:00 Europe/London")]
        facts.trips = [trip]
        let moment = HomeFeed.moment(of: "2026-12-30 10:00 Europe/London")!
        #expect(HomeFeed.nextChange(facts, now: Self.morning) == moment.addingTimeInterval(-HomeFeed.cancelByWindow))
        #expect(HomeFeed.nextChange(facts, now: moment.addingTimeInterval(-3_600)) == moment)
        #expect(HomeFeed.nextChange(facts, now: moment) == nil)
    }

    @Test func anAssumedCancelByZoneIsSaid() {
        let british = Locale(identifier: "en_GB")
        let now = Int(Self.morning.timeIntervalSince1970)
        let text = TripHubText.cancelBy("2026-12-24 18:00 Europe/Rome assumed", now: now, locale: british) ?? ""
        #expect(text.hasSuffix("18:00 (Rome time, assumed): 1 day left"), "\(text)")
        #expect(TripHubText.cancelBy("2026-12-24 18:00 Europe/Rome", now: now, locale: british)?.contains("assumed") == false)
    }
}

private final class HomeFeedBundleToken {}
