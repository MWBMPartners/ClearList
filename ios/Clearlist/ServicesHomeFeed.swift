//
//  ServicesHomeFeed.swift
//  Clearlist
//
//  Gathers what V2's Home is worked out from, and keeps the person's choices about it on this device
//  (docs/clearlist-v2/ARCHITECTURE.md A3). Nothing here is sent anywhere.
//

import Foundation
import Observation
import SwiftData

@MainActor
@Observable
final class HomeFeedStore {
    static let shared = HomeFeedStore()

    private(set) var prefs: HomeFeedPrefs
    @ObservationIgnored private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        prefs = defaults.data(forKey: HomeFeedPrefs.key).flatMap { try? JSONDecoder().decode(HomeFeedPrefs.self, from: $0) } ?? HomeFeedPrefs()
    }

    func change(_ edit: (inout HomeFeedPrefs) -> Void) {
        edit(&prefs)
        if let data = try? JSONEncoder().encode(prefs) { defaults.set(data, forKey: HomeFeedPrefs.key) }
    }

    /// Counts a list being opened, only while V2 is on: V1 has no use for it.
    func recordOpen(_ id: UUID, now: Date = .now) {
        guard V2Flags.shell(in: defaults) else { return }
        change { $0.recordOpen(id.uuidString, now: now) }
    }

    /// Puts Home back as it came. Which lists are used most is kept, as it isn't a choice.
    func reset() {
        change { $0 = HomeFeedPrefs(opens: $0.opens) }
    }

    /// An account change or deletion: the ids and names belong to the account that left.
    func forget() {
        prefs = HomeFeedPrefs()
        defaults.removeObject(forKey: HomeFeedPrefs.key)
    }
}

@MainActor
enum HomeFactsCollector {
    /// How far back a shopping habit is read.
    static let stockWindow: TimeInterval = 180 * 86_400

    static func collect(in context: ModelContext, accountScope: String, preferredGroceryID: String, smartSuggestions: Bool,
                        now: Date = .now) -> HomeFeedFacts {
        let engine = SharedListSyncEngine.shared
        let all = TripTree.uniqueLists(((try? context.fetch(FetchDescriptor<ClearList>())) ?? []).filter { !$0.isDeleted })
        let active = CompanionInboxApplier.activeLists(in: context, accountScope: accountScope)
        let snapshots = ContentView.widgetSnapshots(of: active, accountScope: accountScope,
                                                    actor: { engine.itemActor(for: $0) }, me: engine.myUserIDForRules)
        let grocery = CompanionInboxApplier.primaryWritableList(in: active, preferredID: preferredGroceryID)
            .flatMap { $0.listType == .grocery ? $0 : nil }
        var facts = HomeFeedFacts()
        facts.lists = snapshots
        facts.nowNext = AppGroupService.readNowNext()
        facts.trips = trips(in: all, accountScope: accountScope, now: now)
        facts.groceryID = grocery?.id.uuidString
        facts.inboxToReview = InboxStore.shared.unresolvedCount
        facts.stock = smartSuggestions && grocery != nil ? stock(in: context, now: now) : []
        return facts
    }

    /// The account's live trips with their days, and the plans on days still to come that overlap.
    static func trips(in all: [ClearList], accountScope: String, now: Date) -> [HomeTripFact] {
        let roots = all.filter {
            $0.layout == TripLayout.itinerary && $0.parentListID == nil && !$0.isArchived && !$0.isTemplate && $0.isVisible(in: accountScope)
        }
        return roots.compactMap { root in
            let days = TripTree.tripDays(rootID: root.id, in: all)
            guard let first = days.first, let last = days.last else { return nil }
            var fact = HomeTripFact(id: root.id.uuidString.lowercased(), name: root.name, emoji: root.emoji, accentColorHex: root.accentColorHex,
                                    startDay: first, endDay: last, zoneID: TripTree.zone(of: root, in: all).identifier)
            for stop in TripTree.tree(rootID: root.id, in: all) {
                let today = TripTime.localDate(now, zone: TripTree.zone(of: stop, in: all))
                for day in TripTree.days(of: stop, in: all) where day >= today {
                    let plans = TripPlanEdits.plans(of: stop, on: day).filter { !$0.isChecked }
                    let names = Dictionary(plans.map { ($0.id.uuidString, $0.name) }, uniquingKeysWith: { first, _ in first })
                    for (id, other) in TripDayRows.overlapping(plans.map(TripPlanEdits.rowPlan)) {
                        fact.clashes.append(.init(stopID: stop.id.uuidString.lowercased(), day: day, planID: id.lowercased(),
                                                  planName: names[id] ?? "", otherName: other))
                    }
                }
            }
            return fact
        }
    }

    private static func stock(in context: ModelContext, now: Date) -> [HomeStockFact] {
        let cutoff = now.addingTimeInterval(-stockWindow)
        let descriptor = FetchDescriptor<PurchaseHistory>(predicate: #Predicate { $0.purchasedAt >= cutoff && $0.listName != nil })
        var facts: [String: HomeStockFact] = [:]
        for record in (try? context.fetch(descriptor)) ?? [] where !record.itemName.isEmpty {
            var fact = facts[record.itemName] ?? HomeStockFact(name: record.itemName, purchases: [])
            fact.purchases.append(record.purchasedAt)
            if let emoji = record.emoji, !emoji.isEmpty { fact.emoji = emoji }
            facts[record.itemName] = fact
        }
        return facts.values.filter { $0.purchases.count >= StockEstimate.minDays }.sorted { $0.name < $1.name }
    }
}
