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

    var prefs: HomeFeedPrefs {
        access(keyPath: \.prefs)
        return stored
    }
    @ObservationIgnored private var stored: HomeFeedPrefs
    @ObservationIgnored private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        stored = defaults.json(HomeFeedPrefs.self, forKey: HomeFeedPrefs.key) ?? HomeFeedPrefs()
    }

    func change(_ edit: (inout HomeFeedPrefs) -> Void) {
        withMutation(keyPath: \.prefs) { edit(&stored) }
        save()
    }

    private func save() { defaults.setJSON(stored, forKey: HomeFeedPrefs.key) }

    /// Counts a list being opened. Nothing is drawn again for it, as the list is just then sliding in: Home and Lists read it
    /// the next time they are on screen.
    func recordOpen(_ id: UUID, now: Date = .now) {
        stored.recordOpen(id.uuidString, now: now)
        save()
    }

    /// Puts Home back as it came. Which lists are used most is kept, as it isn't a choice, and so is what Lists was told.
    func reset() {
        change { $0 = HomeFeedPrefs(opens: $0.opens, cooked: $0.cooked, dismissedFolders: $0.dismissedFolders) }
    }

    /// An account change or deletion: the ids and names belong to the account that left.
    func forget() {
        withMutation(keyPath: \.prefs) { stored = HomeFeedPrefs() }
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
        let fetched = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        let all = TripTree.uniqueLists(fetched.filter { !$0.isDeleted })
        let active = CompanionInboxApplier.activeLists(of: fetched, accountScope: accountScope)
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
        let plans = active.filter { $0.isProject && $0.projectKind == .mealPlan }
        facts.meals = meals(on: plans)
        facts.recipes = cookedRecipes(on: plans, in: context, log: HomeFeedStore.shared.prefs.cooked ?? [:], now: now)
        facts.mealShopping = mealShopping(for: plans, in: all.filter { $0.isVisible(in: accountScope) && !$0.isTemplate && !$0.isArchived },
                                          links: engine.projectLinks.links)
        return facts
    }

    static func meals(on plans: [ClearList]) -> [HomeMealFact] {
        plans.flatMap { plan in
            ListViewSafety.uniqueByID(plan.orderedItems).filter { !$0.isCrossedOut }.compactMap { item in
                item.meal.map { meal in
                    HomeMealFact(listID: plan.id.uuidString, itemID: item.id.uuidString, name: item.name, date: meal.date,
                                 slot: meal.slot.rawValue, isDone: item.isChecked)
                }
            }
        }
    }

    /// The saved recipes cooked before: by this device's own log, or a ticked meal of the same name on a past day.
    static func cookedRecipes(on plans: [ClearList], in context: ModelContext, log: [String: Date], now: Date) -> [HomeRecipeFact] {
        var last = log
        let today = MealWeek.day(now)
        for meal in meals(on: plans) where meal.isDone == true && meal.date <= today {
            guard let date = MealWeek.date(meal.date) else { continue }
            let key = StockEstimate.key(meal.name)
            last[key] = max(last[key] ?? date, date)
        }
        guard !last.isEmpty else { return [] }
        return ((try? context.fetch(FetchDescriptor<Recipe>())) ?? []).filter(\.isVisibleToCurrentAccount).compactMap { recipe in
            last[StockEstimate.key(recipe.name)].map { HomeRecipeFact(id: recipe.id.uuidString.lowercased(), name: recipe.name, lastCooked: $0) }
        }.sorted { $0.id < $1.id }
    }

    /// Unticked items each plan put on a list this account can see, told by the plan's link on them
    /// (`MealShoppingRecord.link`). A shared plan's links are the server's and are only known once its page has been
    /// opened this run: until then it has no count, and Home says nothing.
    static func mealShopping(for plans: [ClearList], in visible: [ClearList],
                             links: [UUID: ProjectWire.Links]) -> [String: Int] {
        guard !plans.isEmpty else { return [:] }
        var planOfLink: [String: String] = [:]
        for plan in plans {
            let ids = plan.localProjectLinks.filter { $0.kind == .list }.map(\.id)
                + (links[plan.id]?.links.filter { $0.state == .open }.map(\.id) ?? [])
            for id in ids { planOfLink[id.uuidString.lowercased()] = plan.id.uuidString.lowercased() }
        }
        var counts: [String: Int] = [:]
        for item in visible.flatMap(\.items) where !item.isDeleted && item.isOpen {
            guard let plan = item.mealShopping.flatMap({ planOfLink[$0.link] }) else { continue }
            counts[plan, default: 0] += 1
        }
        return counts
    }

    /// The hints a grocery list's own screen shows: Home's estimate and Home's dismissals, two at most. None with smart
    /// suggestions off, or on a list the person can't add to.
    static func runningLow(on list: ClearList, in context: ModelContext, accountScope: String, smartSuggestions: Bool,
                           prefs: HomeFeedPrefs, now: Date = .now) -> [HomeCard] {
        guard smartSuggestions, list.listType == .grocery, list.isVisible(in: accountScope) else { return [] }
        let lists = CompanionInboxApplier.activeLists(in: context, accountScope: accountScope)
        let engine = SharedListSyncEngine.shared
        guard lists.contains(where: { $0.id == list.id }), ItemRules.canAdd(engine.itemActor(for: list), list.rules) else { return [] }
        let waiting = Set(lists.flatMap { $0.items.filter { !$0.isCrossedOut && !$0.isChecked }.map { StockEstimate.key($0.name) } })
        let low = HomeFeed.runningLow(stock(in: context, now: now), waiting: waiting, groceryID: list.id.uuidString,
                                      groceryName: list.name, now: now, calendar: .current)
        return Array(low.filter { !prefs.hides($0, now: now) }.prefix(runningLowLimit))
    }

    static let runningLowLimit = 2

    /// The account's live trips with their days, and the plans on days still to come that overlap.
    static func trips(in all: [ClearList], accountScope: String, now: Date) -> [HomeTripFact] {
        let roots = all.filter {
            $0.layout == TripLayout.itinerary && $0.parentListID == nil && !$0.isArchived && !$0.isTemplate && $0.isVisible(in: accountScope)
        }
        // A stop or checklist this account can't see never counts, even under one of its trips.
        let visible = all.filter { $0.isVisible(in: accountScope) }
        return roots.compactMap { root in
            let tree = TripTree.tree(rootID: root.id, in: visible)
            let days = TripTree.tripDays(rootID: root.id, in: visible)
            let deadlines = deadlines(in: tree)
            // A trip with no days yet still has a booking to cancel by.
            guard !days.isEmpty || !deadlines.isEmpty else { return nil }
            var fact = HomeTripFact(id: root.id.uuidString.lowercased(), name: root.name, emoji: root.emoji, accentColorHex: root.accentColorHex,
                                    startDay: days.first ?? "", endDay: days.last ?? "", zoneID: TripTree.zone(of: root, in: visible).identifier)
            fact.clashes = TripHubFacts.clashes(root, in: visible, now: now)
            fact.unpacked = TripHubFacts.packing(root, in: visible)?.left ?? 0
            fact.deadlines = deadlines
            let items = tree.flatMap(TripPlanEdits.plans(of:)).filter { !$0.isCrossedOut }
            (fact.done, fact.total) = (items.filter(\.isChecked).count, items.count)
            fact.step = TripHub.make(TripHubFacts.input(root, in: visible, now: now)).next.map { step in
                HomeTripFact.Step(kind: step.kind, name: items.first { TripHubFacts.id($0.id) == step.planID }?.name)
            }
            return fact
        }
    }

    private static func deadlines(in tree: [ClearList]) -> [HomeTripFact.Deadline] {
        tree.flatMap { list in
            TripPlanEdits.plans(of: list).filter(\.isOpen).compactMap { item in
                item.cancelBy.map { by in
                    HomeTripFact.Deadline(planID: TripHubFacts.id(item.id), name: item.name, stopID: TripHubFacts.id(list.id),
                                          day: item.dayDate, cancelBy: by.text)
                }
            }
        }
    }

    private static func stock(in context: ModelContext, now: Date) -> [HomeStockFact] {
        purchases(in: context, now: now).filter { $0.purchases.count >= StockEstimate.minDays }.sorted { $0.name < $1.name }
    }

    /// Everything ticked off a list lately, by name.
    static func purchases(in context: ModelContext, now: Date) -> [HomeStockFact] {
        let cutoff = now.addingTimeInterval(-stockWindow)
        let descriptor = FetchDescriptor<PurchaseHistory>(predicate: #Predicate { $0.purchasedAt >= cutoff && $0.listName != nil })
        var facts: [String: HomeStockFact] = [:]
        for record in (try? context.fetch(descriptor)) ?? [] where !record.itemName.isEmpty {
            var fact = facts[record.itemName] ?? HomeStockFact(name: record.itemName, purchases: [])
            fact.purchases.append(record.purchasedAt)
            if let emoji = record.emoji, !emoji.isEmpty { fact.emoji = emoji }
            facts[record.itemName] = fact
        }
        return Array(facts.values)
    }
}
