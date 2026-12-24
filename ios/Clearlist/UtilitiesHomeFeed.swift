//
//  UtilitiesHomeFeed.swift
//  Clearlist
//
//  What V2's Home shows and in what order (docs/clearlist-v2/ARCHITECTURE.md A3, BRIEF §2.2 and §6). Pure and
//  Foundation-only: no model is called and nothing leaves the device. Android mirrors it in `HomeFeed.kt`;
//  `ClearlistTests/HomeFeedVectors.json` is the shared truth.
//

import Foundation

// MARK: - Facts

/// A live trip, as Home needs it.
nonisolated struct HomeTripFact: Codable, Equatable, Sendable {
    /// Two plans on one day whose times overlap.
    struct Clash: Codable, Equatable, Sendable {
        var stopID: String, day: String, planID: String
        var planName: String, otherName: String
    }
    var id: String, name: String, emoji: String, accentColorHex: String
    /// yyyy-MM-dd in the trip's own zone.
    var startDay: String, endDay: String
    var zoneID: String
    /// Unticked items on the trip's packing lists.
    var unpacked: Int = 0
    var clashes: [Clash] = []
    /// Bookings not ticked or crossed out that carry a cancel-by.
    var deadlines: [Deadline]?
    /// Ticks in the trip, crossed-out items aside.
    var done: Int?
    var total: Int?
    /// The trip hub's next step (`TripHub.make`).
    var step: Step?

    struct Deadline: Codable, Equatable, Sendable {
        var planID: String, name: String, stopID: String
        var day: String?
        /// `list_items.cancel_by` as stored (`StoredCancelBy.text`).
        var cancelBy: String
    }

    struct Step: Codable, Equatable, Sendable {
        /// `TripHubStep.kind`.
        var kind: String
        /// The plan it is about.
        var name: String?
    }
}

/// A meal on a meal plan, crossed-out ones left out.
nonisolated struct HomeMealFact: Codable, Equatable, Sendable {
    /// The plan.
    var listID: String
    var itemID: String
    var name: String
    /// yyyy-MM-dd, the plan's local day.
    var date: String
    /// `MealShopping.Slot`'s order: breakfast 0, lunch, dinner, snack, other.
    var slot: Int
    /// Ticked.
    var isDone: Bool?
}

/// A saved recipe that has been cooked.
nonisolated struct HomeRecipeFact: Codable, Equatable, Sendable {
    var id: String
    var name: String
    var lastCooked: Date
}

/// Something ticked off before, with every time it was.
nonisolated struct HomeStockFact: Codable, Equatable, Sendable {
    /// Lowercased and trimmed, as purchase history keeps it.
    var name: String
    var emoji: String = ""
    var purchases: [Date]
}

nonisolated struct HomeFeedFacts: Codable, Equatable {
    var lists: [WidgetListSnapshot] = []
    var nowNext: [NowNextEntry] = []
    var trips: [HomeTripFact] = []
    /// The list a grocery suggestion adds to; nil offers none.
    var groceryID: String?
    var inboxToReview: Int = 0
    var stock: [HomeStockFact] = []
    var meals: [HomeMealFact]?
    /// By meal plan id (lowercase): unticked items the plan put on its shopping lists.
    var mealShopping: [String: Int]?
    var recipes: [HomeRecipeFact]?
}

// MARK: - Cards

nonisolated enum HomeSection: String, Codable, CaseIterable, Sendable {
    case attention, today, pinned, plans, suggestions

    /// How many cards show before "more".
    var limit: Int {
        switch self {
        case .attention: 3
        case .today: 5
        case .pinned: 6
        case .plans: 3
        case .suggestions: 2
        }
    }
}

nonisolated enum HomeCardKind: String, Codable, CaseIterable, Sendable {
    case cancelBy, clash, overdue, unassigned, approvals, inbox, overBudget
    case nextPlan, eventToday, dueToday, mealToday, yours
    case pinned, recent
    case trip, event, project, mealPlan
    case packing, mealPrep, lowStock, cookAgain

    /// Pinned and recent lists are the person's own choice and use: they are unpinned or left alone, not dismissed.
    var isDismissible: Bool { self != .pinned && self != .recent }
}

nonisolated struct HomeCard: Codable, Equatable, Identifiable, Sendable {
    /// The kind and its subject, the same on every computation.
    var id: String
    var kind: HomeCardKind
    /// The facts a dismissal covers: the card returns when they change.
    var fingerprint: String
    var listID: String?
    var itemID: String?
    var stopID: String?
    var day: String?
    var name: String = ""
    var otherName: String?
    var emoji: String = ""
    var accentColorHex: String?
    var count: Int?
    var date: Date?
    /// Whole days from today; 0 is today and a trip under way is negative.
    var days: Int?
    var isShared: Bool?
    /// A meal's `HomeMealFact.slot`.
    var slot: Int?
    /// A plan's progress.
    var done: Int?
    var total: Int?
    /// A plan's next step: "item", or a trip hub step's kind; with the item or plan it is about.
    var step: String?
    var stepName: String?
    /// `StoredCancelBy.text`.
    var cancelBy: String?
}

nonisolated struct HomeFeed: Equatable {
    struct Block: Equatable, Identifiable {
        var section: HomeSection
        var cards: [HomeCard]
        /// Cards past the limit.
        var more: Int
        var id: HomeSection { section }
    }
    /// In `HomeSection` order; empty sections are left out.
    var blocks: [Block]

    static let planHorizonDays = 30
    static let packingHorizonDays = 3
    static let unassignedHorizonDays = 3
    /// A cancel-by is shown this long before its moment, and ranked first this close to it.
    static let cancelByWindow: TimeInterval = 3 * 86_400
    static let cancelByUrgent: TimeInterval = 86_400
    /// One kind can't fill Needs attention.
    static let attentionPerKind = 2

    static func make(_ facts: HomeFeedFacts, prefs: HomeFeedPrefs = HomeFeedPrefs(), now: Date,
                     calendar: Calendar = .current, limited: Bool = true) -> HomeFeed {
        // Items a shown "nobody assigned" card counts, so Today doesn't list them again. `HomeSection` puts attention first.
        var counted: Set<String> = []
        let blocks = HomeSection.allCases.compactMap { section -> Block? in
            guard !prefs.hiddenSections.contains(section) else { return nil }
            let cards = Self.cards(section, facts, prefs, now, calendar)
                .filter { !prefs.hides($0, now: now) && !($0.kind == .dueToday && counted.contains("\($0.listID ?? "")/\($0.itemID ?? "")")) }
            guard !cards.isEmpty else { return nil }
            var shown: [HomeCard] = []
            var perKind: [HomeCardKind: Int] = [:]
            for card in cards where shown.count < section.limit {
                if section == .attention, perKind[card.kind, default: 0] >= attentionPerKind { continue }
                perKind[card.kind, default: 0] += 1
                shown.append(card)
            }
            // Only what is on screen stands in for an item: a card behind "more", dismissed or stopped hides nothing.
            for card in shown where card.kind == .unassigned {
                for list in facts.lists where list.id == card.listID {
                    counted.formUnion(unassigned(list, now, calendar).map { "\(list.id)/\($0.id)" })
                }
            }
            guard limited else { return Block(section: section, cards: cards, more: 0) }
            return Block(section: section, cards: shown, more: cards.count - shown.count)
        }
        return HomeFeed(blocks: blocks)
    }

    private static func cards(_ section: HomeSection, _ facts: HomeFeedFacts, _ prefs: HomeFeedPrefs, _ now: Date,
                              _ calendar: Calendar) -> [HomeCard] {
        switch section {
        case .attention: attention(facts, now, calendar)
        case .today: today(facts, now, calendar)
        case .pinned: pinnedOrRecent(facts, prefs, now, calendar)
        case .plans: plans(facts, now, calendar)
        case .suggestions: suggestions(facts, now, calendar)
        }
    }

    // MARK: Needs attention

    private static func attention(_ facts: HomeFeedFacts, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        var ranked: [(rank: Int, date: Date, card: HomeCard)] = []
        for trip in facts.trips {
            let today = HomeDays.text(now, zoneID: trip.zoneID, fallback: calendar)
            let over = HomeDays.between(today, trip.endDay).map { $0 < 0 } ?? false
            for deadline in over ? [] : trip.deadlines ?? [] {
                guard let moment = moment(of: deadline.cancelBy), case let left = moment.timeIntervalSince(now),
                      left > 0, left <= cancelByWindow else { continue }
                ranked.append((left <= cancelByUrgent ? -1 : 2, moment, HomeCard(
                    id: "cancelBy:\(deadline.planID)", kind: .cancelBy, fingerprint: HomeDays.stamp(moment), listID: trip.id,
                    stopID: deadline.stopID, day: deadline.day, name: deadline.name, otherName: trip.name, emoji: trip.emoji,
                    accentColorHex: trip.accentColorHex, date: moment, cancelBy: deadline.cancelBy)))
            }
            for clash in trip.clashes {
                guard let days = HomeDays.between(today, clash.day), days >= 0 else { continue }
                ranked.append((days <= 1 ? 0 : 2, now.addingTimeInterval(Double(days) * 86_400), HomeCard(
                    id: "clash:\(clash.planID)", kind: .clash, fingerprint: "\(clash.day)|\(clash.otherName)",
                    listID: trip.id, stopID: clash.stopID, day: clash.day, name: clash.planName, otherName: clash.otherName,
                    emoji: trip.emoji, accentColorHex: trip.accentColorHex, days: days)))
            }
        }
        let startOfToday = calendar.startOfDay(for: now)
        for entry in dueEntries(facts.lists) where entry.due < startOfToday {
            ranked.append((1, entry.due, itemCard(.overdue, entry)))
        }
        for list in facts.lists {
            let items = unassigned(list, now, calendar)
            guard let first = items.compactMap(\.dueAt).min() else { continue }
            ranked.append((3, first, HomeCard(
                id: "unassigned:\(list.id)", kind: .unassigned, fingerprint: String(items.count), listID: list.id, name: list.name,
                emoji: list.emoji, accentColorHex: list.accentColorHex, count: items.count)))
        }
        let approvals = ChoresModel.make(lists: facts.lists, mode: .toApprove, now: now).approvals
        if let first = approvals.first {
            let oneList = Set(approvals.map(\.list.id)).count == 1
            ranked.append((3, first.item.pendingAt ?? now, HomeCard(
                id: "approvals", kind: .approvals, fingerprint: String(approvals.count), listID: first.list.id,
                name: oneList ? first.list.name : "", emoji: first.list.emoji, count: approvals.count)))
        }
        if facts.inboxToReview > 0 {
            ranked.append((4, now, HomeCard(id: "inbox", kind: .inbox, fingerprint: String(facts.inboxToReview),
                                            count: facts.inboxToReview)))
        }
        for list in facts.lists {
            guard let ratio = list.budgetUsageRatio, ratio > 1, let budget = list.budget else { continue }
            ranked.append((5, now, HomeCard(id: "overBudget:\(list.id)", kind: .overBudget, fingerprint: String(Int(budget.rounded())),
                                            listID: list.id, name: list.name, emoji: list.emoji, accentColorHex: list.accentColorHex)))
        }
        return ranked.sorted { ($0.rank, $0.date, $0.card.id) < ($1.rank, $1.date, $1.card.id) }.map(\.card)
    }

    /// The moment a stored cancel-by ends: its time, or the end of its day when none is printed.
    static func moment(of stored: String) -> Date? {
        guard let by = StoredCancelBy(stored)?.by, let zone = TimeZone(identifier: by.zone) else { return nil }
        if let minute = by.time.flatMap(CancelBy.minute) { return TripTime.instant(day: by.date, minute: minute, zone: zone) }
        guard let day = TripTime.parseDay(by.date) else { return nil }
        let next = TripTime.civil(fromDays: TripTime.daysFromCivil(day.0, day.1, day.2) + 1)
        return TripTime.instant(day: String(format: "%04d-%02d-%02d", next.0, next.1, next.2), minute: 0, zone: zone)
    }

    /// The next time a cancel-by card appears, moves up or goes, so Home can be worked out again then.
    static func nextChange(_ facts: HomeFeedFacts, now: Date) -> Date? {
        facts.trips.flatMap { $0.deadlines ?? [] }.compactMap { moment(of: $0.cancelBy) }
            .flatMap { [$0.addingTimeInterval(-cancelByWindow), $0.addingTimeInterval(-cancelByUrgent), $0] }
            .filter { $0 > now }.min()
    }

    /// A shared project's or dated list's unticked items, due from today to the horizon, that nobody has. Overdue ones have
    /// their own card. Not for someone who can only view: there is nothing they can do.
    private static func unassigned(_ list: WidgetListSnapshot, _ now: Date, _ calendar: Calendar) -> [WidgetItemSnapshot] {
        guard list.isShared == true, list.isProject == true || list.eventDate != nil, list.isReadOnly != true else { return [] }
        let today = calendar.startOfDay(for: now)
        return list.items.filter { item in
            guard !item.isChecked, item.isPending != true, item.assignee == nil, item.assignedToMe != true, let due = item.dueAt,
                  let days = calendar.dateComponents([.day], from: today, to: calendar.startOfDay(for: due)).day else { return false }
            return (0...unassignedHorizonDays).contains(days)
        }
    }

    // MARK: Today

    private static func today(_ facts: HomeFeedFacts, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        let startOfToday = calendar.startOfDay(for: now)
        let startOfTomorrow = WidgetTimelines.startOfTomorrow(now, calendar: calendar)
        var cards: [HomeCard] = []
        if let next = NowNextPhase.current(facts.nowNext, at: now), next.start < startOfTomorrow {
            cards.append(HomeCard(id: "nextPlan:\(next.planID)", kind: .nextPlan, fingerprint: HomeDays.stamp(next.start),
                                  listID: next.tripID, itemID: next.planID, stopID: next.stopID, day: next.day, name: next.planName,
                                  otherName: next.tripName, emoji: next.tripEmoji, accentColorHex: next.accentColorHex, date: next.start))
        }
        cards += events(facts, now, calendar).filter { $0.days == 0 }.map { card in
            var card = card
            card.id = "eventToday:\(card.listID ?? "")"
            card.kind = .eventToday
            return card
        }
        let due = dueEntries(facts.lists).filter { $0.due >= startOfToday && $0.due < startOfTomorrow }
        cards += due.sorted { ($0.due, $0.entry.key) < ($1.due, $1.entry.key) }.map { itemCard(.dueToday, $0) }
        cards += meals(facts, days: 0, now, calendar).map { meal, plan in
            HomeCard(id: "mealToday:\(meal.itemID)", kind: .mealToday, fingerprint: "\(meal.date)|\(meal.slot)|\(meal.name)",
                     listID: plan.id, itemID: meal.itemID, name: meal.name, otherName: plan.name, emoji: plan.emoji,
                     accentColorHex: plan.accentColorHex, slot: meal.slot)
        }
        for list in facts.lists {
            let mine = list.items.filter { item in
                !item.isChecked && item.assignedToMe == true && (item.dueAt.map { $0 >= startOfTomorrow } ?? true)
            }
            guard !mine.isEmpty else { continue }
            cards.append(HomeCard(id: "yours:\(list.id)", kind: .yours, fingerprint: String(mine.count), listID: list.id, name: list.name,
                                  emoji: list.emoji, accentColorHex: list.accentColorHex, count: mine.count))
        }
        return cards
    }

    // MARK: Pinned, or the lists used most when nothing is pinned

    private static func pinnedOrRecent(_ facts: HomeFeedFacts, _ prefs: HomeFeedPrefs, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        let trips = Dictionary(facts.trips.map { ($0.id.lowercased(), $0) }, uniquingKeysWith: { first, _ in first })
        func card(_ kind: HomeCardKind, _ list: WidgetListSnapshot) -> HomeCard {
            let trip = trips[list.id.lowercased()]
            let days = trip.flatMap { HomeDays.between(HomeDays.text(now, zoneID: $0.zoneID, fallback: calendar), $0.startDay) }
            return HomeCard(id: "\(kind.rawValue):\(list.id)", kind: kind, fingerprint: "", listID: list.id, name: list.name, emoji: list.emoji,
                            accentColorHex: list.accentColorHex, count: ListWidgetModel.left(list), days: days, isShared: list.isShared == true)
        }
        let pinned = facts.lists.filter(\.isPinned)
        if !pinned.isEmpty { return pinned.map { card(.pinned, $0) } }
        let used = facts.lists.enumerated().map { index, list in
            (index: index, list: list, use: prefs.use(of: list.id, now: now))
        }
        let ordered = used.sorted { lhs, rhs in
            if lhs.use.count != rhs.use.count { return lhs.use.count > rhs.use.count }
            if lhs.use.last != rhs.use.last { return (lhs.use.last ?? .distantPast) > (rhs.use.last ?? .distantPast) }
            return lhs.index < rhs.index
        }
        return ordered.prefix(4).map { card(.recent, $0.list) }
    }

    // MARK: Active plans

    /// Dated plans by date, then the undated in the lists' own order.
    private static func plans(_ facts: HomeFeedFacts, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        let pinned = Set(facts.lists.filter(\.isPinned).map { $0.id.lowercased() })
        let trips = facts.trips.compactMap { trip -> HomeCard? in
            let today = HomeDays.text(now, zoneID: trip.zoneID, fallback: calendar)
            guard !pinned.contains(trip.id.lowercased()), let start = HomeDays.between(today, trip.startDay),
                  let end = HomeDays.between(today, trip.endDay), end >= 0, start <= planHorizonDays else { return nil }
            var card = HomeCard(id: "trip:\(trip.id)", kind: .trip, fingerprint: trip.startDay, listID: trip.id, name: trip.name,
                                emoji: trip.emoji, accentColorHex: trip.accentColorHex, days: start)
            (card.done, card.total) = (trip.done, trip.total)
            (card.step, card.stepName) = (trip.step?.kind, trip.step?.name)
            return card
        }
        let events = events(facts, now, calendar).filter { card in
            (card.days ?? 0) > 0 && !pinned.contains((card.listID ?? "").lowercased())
        }
        let dated = (trips + events).sorted { (max($0.days ?? 0, 0), $0.id) < (max($1.days ?? 0, 0), $1.id) }
        return dated + undated(facts, now, calendar).filter { !pinned.contains(($0.listID ?? "").lowercased()) }
    }

    /// Meal plans with a meal today or later, and other projects with something left, without a date of their own.
    private static func undated(_ facts: HomeFeedFacts, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        let trips = Set(facts.trips.map { $0.id.lowercased() })
        let today = HomeDays.text(now, calendar: gregorian(calendar))
        let meals = Dictionary(grouping: facts.meals ?? [], by: { $0.listID.lowercased() })
        return facts.lists.compactMap { list in
            guard list.eventDate == nil, !trips.contains(list.id.lowercased()) else { return nil }
            let kind: HomeCardKind
            if let planned = meals[list.id.lowercased()] {
                guard planned.contains(where: { HomeDays.between(today, $0.date).map { (0...planHorizonDays).contains($0) } ?? false })
                else { return nil }
                kind = .mealPlan
            } else {
                guard list.isProject == true, list.items.contains(where: { !$0.isChecked }) else { return nil }
                kind = .project
            }
            var card = HomeCard(id: "\(kind.rawValue):\(list.id)", kind: kind, fingerprint: "", listID: list.id, name: list.name,
                                emoji: list.emoji, accentColorHex: list.accentColorHex)
            progress(of: list, on: &card)
            // Dismissed until something is ticked, added or becomes the next step.
            card.fingerprint = "\(card.done ?? 0)/\(card.total ?? 0)|\(card.stepName ?? "")"
            return card
        }
    }

    /// Done of total, and the next step by the project's own rule (`ProjectSummary`): the earliest due unticked item,
    /// else the first, someone else's only when there is nothing else, never one waiting for approval.
    private static func progress(of list: WidgetListSnapshot, on card: inout HomeCard) {
        let tasks = list.items.enumerated().map { index, item in
            ProjectTask(id: item.id, isDone: item.isChecked, isWaiting: item.isPending == true,
                        assigneeID: item.assignedToMe == true ? "me" : item.assignee, assigneeName: item.assignee,
                        due: item.dueAt.map { Int64($0.timeIntervalSince1970) }, sortOrder: index)
        }
        let summary = ProjectSummary.make(me: "me", now: 0, startOfTomorrow: 0, tasks: tasks, costs: [], budget: nil, linkStates: [])
        (card.done, card.total) = (summary.progress.done, summary.progress.total)
        guard let step = summary.nextStep, let item = list.items.first(where: { $0.id == step.taskID }) else { return }
        (card.step, card.stepName) = ("item", item.name)
    }

    // MARK: Meals

    private static func gregorian(_ calendar: Calendar) -> Calendar {
        var gregorian = Calendar(identifier: .gregorian)
        gregorian.timeZone = calendar.timeZone
        return gregorian
    }

    /// Unticked meals `days` from today on a plan in `facts.lists`, in the order of the day.
    private static func meals(_ facts: HomeFeedFacts, days: Int, _ now: Date,
                              _ calendar: Calendar) -> [(meal: HomeMealFact, plan: WidgetListSnapshot)] {
        let today = HomeDays.text(now, calendar: gregorian(calendar))
        let plans = Dictionary(facts.lists.map { ($0.id.lowercased(), $0) }, uniquingKeysWith: { first, _ in first })
        return (facts.meals ?? []).compactMap { meal -> (meal: HomeMealFact, plan: WidgetListSnapshot)? in
            guard meal.isDone != true, HomeDays.between(today, meal.date) == days, let plan = plans[meal.listID.lowercased()]
            else { return nil }
            return (meal, plan)
        }.sorted { ($0.meal.slot, $0.plan.id, $0.meal.itemID) < ($1.meal.slot, $1.plan.id, $1.meal.itemID) }
    }

    /// Lists with a date from today to the horizon. Trips have their own card.
    private static func events(_ facts: HomeFeedFacts, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        let trips = Set(facts.trips.map { $0.id.lowercased() })
        let today = calendar.startOfDay(for: now)
        return facts.lists.compactMap { list in
            guard !trips.contains(list.id.lowercased()), let date = list.liveEvent(at: now),
                  let days = calendar.dateComponents([.day], from: today, to: calendar.startOfDay(for: date)).day,
                  (0...planHorizonDays).contains(days) else { return nil }
            var card = HomeCard(id: "event:\(list.id)", kind: .event, fingerprint: HomeDays.stamp(date), listID: list.id, name: list.name,
                                emoji: list.emoji, accentColorHex: list.accentColorHex, count: ListWidgetModel.left(list), date: date, days: days)
            progress(of: list, on: &card)
            return card
        }
    }

    // MARK: Suggestions

    private static func suggestions(_ facts: HomeFeedFacts, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        let packing = facts.trips.compactMap { trip -> HomeCard? in
            let today = HomeDays.text(now, zoneID: trip.zoneID, fallback: calendar)
            guard trip.unpacked > 0, let days = HomeDays.between(today, trip.startDay), (0...packingHorizonDays).contains(days) else { return nil }
            return HomeCard(id: "packing:\(trip.id)", kind: .packing, fingerprint: trip.startDay, listID: trip.id, name: trip.name,
                            emoji: trip.emoji, accentColorHex: trip.accentColorHex, count: trip.unpacked, days: days)
        }.sorted { ($0.days ?? 0, $0.id) < ($1.days ?? 0, $1.id) }
        var seen: Set<String> = []
        let prep = meals(facts, days: 1, now, calendar).compactMap { meal, plan -> HomeCard? in
            guard seen.insert(plan.id).inserted, let left = facts.mealShopping?[plan.id.lowercased()], left > 0 else { return nil }
            return HomeCard(id: "mealPrep:\(plan.id)", kind: .mealPrep, fingerprint: meal.date, listID: plan.id, name: plan.name,
                            emoji: plan.emoji, accentColorHex: plan.accentColorHex, count: left)
        }.sorted { $0.id < $1.id }
        return packing + prep + runningLow(facts, now: now, calendar: calendar) + cookAgain(facts, now, calendar)
    }

    /// How long since a recipe was cooked before Home offers it again, and after which it stops.
    static let cookAgainDays = 28...365

    /// One recipe: the one cooked longest ago, unless it is planned today or later.
    static func cookAgain(_ facts: HomeFeedFacts, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        let today = HomeDays.text(now, calendar: gregorian(calendar))
        let planned = Set((facts.meals ?? []).filter { $0.date >= today && $0.isDone != true }.map { StockEstimate.key($0.name) })
        let due = (facts.recipes ?? []).compactMap { recipe -> (days: Int, card: HomeCard)? in
            let cooked = HomeDays.text(recipe.lastCooked, calendar: gregorian(calendar))
            guard let days = HomeDays.between(cooked, today), cookAgainDays.contains(days),
                  !planned.contains(StockEstimate.key(recipe.name)) else { return nil }
            return (days, HomeCard(id: "cookAgain:\(recipe.id)", kind: .cookAgain, fingerprint: cooked, itemID: recipe.id,
                                   name: recipe.name, days: days))
        }
        return due.min { ($1.days, $0.card.id) < ($0.days, $1.card.id) }.map { [$0.card] } ?? []
    }

    /// What may be running low and could be added to the grocery list, the most overdue first. Home shows these, and so
    /// does that list's own screen; a dismissal covers both.
    static func runningLow(_ facts: HomeFeedFacts, now: Date, calendar: Calendar) -> [HomeCard] {
        guard let groceryID = facts.groceryID, let grocery = facts.lists.first(where: { $0.id == groceryID }), grocery.canAdd == true else {
            return []
        }
        let waiting = Set(facts.lists.flatMap { $0.items.filter { !$0.isChecked }.map { StockEstimate.key($0.name) } })
        return runningLow(facts.stock, waiting: waiting, groceryID: groceryID, groceryName: grocery.name, now: now, calendar: calendar)
    }

    /// The same from what a list's own screen has: `waiting` holds the keys of the names still to be got.
    static func runningLow(_ stock: [HomeStockFact], waiting: Set<String>, groceryID: String, groceryName: String,
                           now: Date, calendar: Calendar) -> [HomeCard] {
        let low = stock.compactMap { fact -> (score: Int, card: HomeCard)? in
            guard !waiting.contains(StockEstimate.key(fact.name)),
                  let estimate = StockEstimate.make(purchases: fact.purchases, now: now, calendar: calendar), estimate.isLikelyLow else { return nil }
            return (estimate.score, HomeCard(id: "lowStock:\(fact.name)", kind: .lowStock, fingerprint: estimate.lastDay, listID: groceryID,
                                             name: fact.name, otherName: groceryName, emoji: fact.emoji, count: estimate.typicalDays,
                                             days: estimate.elapsedDays))
        }.sorted { ($1.score, $0.card.id) < ($0.score, $1.card.id) }.map(\.card)
        return low
    }

    // MARK: Items with a due date

    private struct DueEntry {
        var due: Date
        var entry: WidgetListedItem
    }

    /// Unticked items with a due date, less those given to someone else.
    private static func dueEntries(_ lists: [WidgetListSnapshot]) -> [DueEntry] {
        lists.flatMap { list in
            list.items.compactMap { item in
                guard !item.isChecked, let due = item.dueAt, item.assignee == nil || item.assignedToMe == true else { return nil }
                return DueEntry(due: due, entry: WidgetListedItem(list: list, item: item))
            }
        }
    }

    private static func itemCard(_ kind: HomeCardKind, _ due: DueEntry) -> HomeCard {
        let (list, item) = (due.entry.list, due.entry.item)
        return HomeCard(id: "\(kind.rawValue):\(list.id)/\(item.id)", kind: kind, fingerprint: HomeDays.stamp(due.due), listID: list.id,
                        itemID: item.id, name: item.name, otherName: list.name, emoji: item.emoji.isEmpty ? list.emoji : item.emoji,
                        accentColorHex: list.accentColorHex, date: due.due)
    }
}

// MARK: - Announcing

/// Which Needs attention cards are new since Home was last worked out, for VoiceOver and TalkBack. The first answer is
/// never news, and neither is a change to a card already there.
nonisolated struct HomeNews: Equatable {
    private var seen: Set<String>?

    mutating func news(in feed: HomeFeed) -> [HomeCard] {
        let cards = feed.blocks.first { $0.section == .attention }?.cards ?? []
        defer { seen = Set(cards.map(\.id)) }
        guard let seen else { return [] }
        return cards.filter { !seen.contains($0.id) }
    }
}

// MARK: - Days

/// Calendar days as yyyy-MM-dd text, so a trip's days compare in the trip's own zone.
nonisolated enum HomeDays {
    static func text(_ date: Date, zoneID: String, fallback: Calendar) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: zoneID) ?? fallback.timeZone
        return text(date, calendar: calendar)
    }

    static func text(_ date: Date, calendar: Calendar) -> String {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    /// Whole days from one day to another; nil when either isn't a day.
    static func between(_ from: String, _ to: String) -> Int? {
        guard let start = utc(from), let end = utc(to) else { return nil }
        return Int((end.timeIntervalSince(start) / 86_400).rounded())
    }

    /// A moment as whole seconds, the same text on both platforms.
    static func stamp(_ date: Date) -> String { String(Int(date.timeIntervalSince1970.rounded(.down))) }

    private static func utc(_ day: String) -> Date? {
        let parts = day.split(separator: "-", omittingEmptySubsequences: false).map { Int($0) }
        guard day.count == 10, parts.count == 3, let year = parts[0], let month = parts[1], let dayOfMonth = parts[2] else { return nil }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0) ?? .current
        let components = DateComponents(year: year, month: month, day: dayOfMonth)
        guard let date = calendar.date(from: components),
              calendar.dateComponents([.year, .month, .day], from: date) == components else { return nil }
        return date
    }
}

// MARK: - Likely low

/// Whether something bought regularly may be running low, from the days it was ticked off. An estimate, never a stock
/// count: it needs four separate days at a fairly steady interval, and gives up once the habit looks over.
nonisolated struct StockEstimate: Equatable {
    static let minDays = 4
    static let typicalRange = 2...45

    /// The median gap in days, rounded down.
    var typicalDays: Int
    var elapsedDays: Int
    /// yyyy-MM-dd of the last time.
    var lastDay: String
    /// Whether two thirds of the gaps are within half the median of it.
    var isSteady: Bool

    var isLikelyLow: Bool {
        isSteady && Self.typicalRange.contains(typicalDays) && elapsedDays >= typicalDays && elapsedDays <= typicalDays * 3
    }

    /// How far past the usual gap, in thousandths.
    var score: Int { typicalDays > 0 ? elapsedDays * 1_000 / typicalDays : 0 }

    static func key(_ name: String) -> String { name.lowercased().trimmingCharacters(in: .whitespacesAndNewlines) }

    static func make(purchases: [Date], now: Date, calendar: Calendar) -> StockEstimate? {
        var gregorian = Calendar(identifier: .gregorian)
        gregorian.timeZone = calendar.timeZone
        let days = Set(purchases.filter { $0 <= now }.map { HomeDays.text($0, calendar: gregorian) }).sorted()
        guard days.count >= minDays, let last = days.last,
              let elapsed = HomeDays.between(last, HomeDays.text(now, calendar: gregorian)) else { return nil }
        let gaps = zip(days, days.dropFirst()).compactMap { HomeDays.between($0, $1) }.sorted()
        guard gaps.count == days.count - 1 else { return nil }
        // Twice the median, so an even count needs no fraction.
        let middle = gaps.count / 2
        let twice = gaps.count.isMultiple(of: 2) ? gaps[middle - 1] + gaps[middle] : gaps[middle] * 2
        let near = gaps.filter { abs($0 * 2 - twice) * 2 <= twice }.count
        return StockEstimate(typicalDays: twice / 2, elapsedDays: elapsed, lastDay: last, isSteady: near * 3 >= gaps.count * 2)
    }
}

// MARK: - The person's choices

/// What the person hid, dismissed or put off, and which lists they open. Kept on this device only.
nonisolated struct HomeFeedPrefs: Codable, Equatable {
    static let key = "clearlist.v2.homeFeed"
    static let useWindow: TimeInterval = 14 * 86_400
    static let maxOpens = 10
    /// Old dismissals are forgotten past this many.
    static let maxDismissed = 200

    struct Dismissal: Codable, Equatable {
        var fingerprint: String
        var at: Date
    }
    var hiddenSections: Set<HomeSection> = []
    var mutedKinds: Set<HomeCardKind> = []
    var dismissed: [String: Dismissal] = [:]
    var snoozed: [String: Date] = [:]
    var opens: [String: [Date]] = [:]
    /// When each recipe was last cooked here, by its title lowercased and trimmed (`StockEstimate.key`).
    var cooked: [String: Date]?
    /// The folder suggestions on Lists answered "Not Now" (`ListTidy.Suggestion.keys`).
    var dismissedFolders: [String]?

    func hides(_ card: HomeCard, now: Date) -> Bool {
        if mutedKinds.contains(card.kind) { return true }
        guard card.kind.isDismissible else { return false }
        if let until = snoozed[card.id], now < until { return true }
        guard let dismissal = dismissed[card.id] else { return false }
        // A count that only fell is nothing new.
        if card.count != nil, let then = Int(dismissal.fingerprint), let current = Int(card.fingerprint),
           [.approvals, .inbox, .yours, .unassigned].contains(card.kind) {
            return current <= then
        }
        return dismissal.fingerprint == card.fingerprint
    }

    mutating func dismiss(_ card: HomeCard, now: Date) {
        guard card.kind.isDismissible else { return }
        dismissed[card.id] = Dismissal(fingerprint: card.fingerprint, at: now)
        if dismissed.count > Self.maxDismissed {
            let oldest = dismissed.sorted { ($0.value.at, $0.key) < ($1.value.at, $1.key) }.prefix(dismissed.count - Self.maxDismissed)
            for entry in oldest { dismissed[entry.key] = nil }
        }
    }

    /// Hides the card until tomorrow starts.
    mutating func snooze(_ card: HomeCard, now: Date, calendar: Calendar) {
        guard card.kind.isDismissible else { return }
        snoozed = snoozed.filter { $0.value > now }
        snoozed[card.id] = WidgetTimelines.startOfTomorrow(now, calendar: calendar)
    }

    mutating func mute(_ kind: HomeCardKind) {
        if kind.isDismissible { mutedKinds.insert(kind) }
    }

    mutating func recordCooked(_ titles: [String], at date: Date) {
        var held = cooked ?? [:]
        for key in titles.map(StockEstimate.key) where !key.isEmpty { held[key] = max(held[key] ?? date, date) }
        if held.count > Self.maxDismissed {
            for old in held.sorted(by: { ($0.value, $0.key) < ($1.value, $1.key) }).prefix(held.count - Self.maxDismissed) { held[old.key] = nil }
        }
        cooked = held
    }

    mutating func dismissFolder(_ keys: [String]) {
        dismissedFolders = Array(((dismissedFolders ?? []) + keys).suffix(Self.maxDismissed))
    }

    /// Kept for as long as Lists asks which lists are still used (`ListTidy.quiet`).
    mutating func recordOpen(_ listID: String, now: Date) {
        let cutoff = now.addingTimeInterval(-ListTidy.quietAfter)
        opens = opens.mapValues { $0.filter { $0 > cutoff } }.filter { !$0.value.isEmpty }
        opens[listID.lowercased()] = Array(((opens[listID.lowercased()] ?? []) + [now]).suffix(Self.maxOpens))
    }

    func use(of listID: String, now: Date) -> (count: Int, last: Date?) {
        let cutoff = now.addingTimeInterval(-Self.useWindow)
        let recent = (opens[listID.lowercased()] ?? []).filter { $0 > cutoff && $0 <= now }
        return (min(recent.count, Self.maxOpens), recent.max())
    }
}
