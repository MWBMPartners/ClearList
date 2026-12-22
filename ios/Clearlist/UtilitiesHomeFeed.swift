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
    case clash, overdue, approvals, inbox, overBudget
    case nextPlan, eventToday, dueToday, yours
    case pinned, recent
    case trip, event
    case packing, lowStock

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
    /// One kind can't fill Needs attention.
    static let attentionPerKind = 2

    static func make(_ facts: HomeFeedFacts, prefs: HomeFeedPrefs = HomeFeedPrefs(), now: Date,
                     calendar: Calendar = .current, limited: Bool = true) -> HomeFeed {
        let blocks = HomeSection.allCases.compactMap { section -> Block? in
            guard !prefs.hiddenSections.contains(section) else { return nil }
            let cards = Self.cards(section, facts, prefs, now, calendar).filter { !prefs.hides($0, now: now) }
            guard !cards.isEmpty else { return nil }
            guard limited else { return Block(section: section, cards: cards, more: 0) }
            var shown: [HomeCard] = []
            var perKind: [HomeCardKind: Int] = [:]
            for card in cards where shown.count < section.limit {
                if section == .attention, perKind[card.kind, default: 0] >= attentionPerKind { continue }
                perKind[card.kind, default: 0] += 1
                shown.append(card)
            }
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

    private static func plans(_ facts: HomeFeedFacts, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        let pinned = Set(facts.lists.filter(\.isPinned).map { $0.id.lowercased() })
        let trips = facts.trips.compactMap { trip -> HomeCard? in
            let today = HomeDays.text(now, zoneID: trip.zoneID, fallback: calendar)
            guard !pinned.contains(trip.id.lowercased()), let start = HomeDays.between(today, trip.startDay),
                  let end = HomeDays.between(today, trip.endDay), end >= 0, start <= planHorizonDays else { return nil }
            return HomeCard(id: "trip:\(trip.id)", kind: .trip, fingerprint: trip.startDay, listID: trip.id, name: trip.name,
                            emoji: trip.emoji, accentColorHex: trip.accentColorHex, days: start)
        }
        let events = events(facts, now, calendar).filter { card in
            (card.days ?? 0) > 0 && !pinned.contains((card.listID ?? "").lowercased())
        }
        return (trips + events).sorted { (max($0.days ?? 0, 0), $0.id) < (max($1.days ?? 0, 0), $1.id) }
    }

    /// Lists with a date from today to the horizon. Trips have their own card.
    private static func events(_ facts: HomeFeedFacts, _ now: Date, _ calendar: Calendar) -> [HomeCard] {
        let trips = Set(facts.trips.map { $0.id.lowercased() })
        let today = calendar.startOfDay(for: now)
        return facts.lists.compactMap { list in
            guard !trips.contains(list.id.lowercased()), let date = list.liveEvent(at: now),
                  let days = calendar.dateComponents([.day], from: today, to: calendar.startOfDay(for: date)).day,
                  (0...planHorizonDays).contains(days) else { return nil }
            return HomeCard(id: "event:\(list.id)", kind: .event, fingerprint: HomeDays.stamp(date), listID: list.id, name: list.name,
                            emoji: list.emoji, accentColorHex: list.accentColorHex, count: ListWidgetModel.left(list), date: date, days: days)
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
        guard let groceryID = facts.groceryID, let grocery = facts.lists.first(where: { $0.id == groceryID }), grocery.canAdd == true else {
            return packing
        }
        let waiting = Set(facts.lists.flatMap { $0.items.filter { !$0.isChecked }.map { StockEstimate.key($0.name) } })
        let low = facts.stock.compactMap { fact -> (score: Int, card: HomeCard)? in
            guard !waiting.contains(StockEstimate.key(fact.name)),
                  let estimate = StockEstimate.make(purchases: fact.purchases, now: now, calendar: calendar), estimate.isLikelyLow else { return nil }
            return (estimate.score, HomeCard(id: "lowStock:\(fact.name)", kind: .lowStock, fingerprint: estimate.lastDay, listID: groceryID,
                                             name: fact.name, otherName: grocery.name, emoji: fact.emoji, count: estimate.typicalDays,
                                             days: estimate.elapsedDays))
        }.sorted { ($1.score, $0.card.id) < ($0.score, $1.card.id) }.map(\.card)
        return packing + low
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

    func hides(_ card: HomeCard, now: Date) -> Bool {
        if mutedKinds.contains(card.kind) { return true }
        guard card.kind.isDismissible else { return false }
        if let until = snoozed[card.id], now < until { return true }
        guard let dismissal = dismissed[card.id] else { return false }
        // A count that only fell is nothing new.
        if card.count != nil, let then = Int(dismissal.fingerprint), let current = Int(card.fingerprint),
           [.approvals, .inbox, .yours].contains(card.kind) {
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

    mutating func recordOpen(_ listID: String, now: Date) {
        let cutoff = now.addingTimeInterval(-Self.useWindow)
        opens = opens.mapValues { $0.filter { $0 > cutoff } }.filter { !$0.value.isEmpty }
        opens[listID.lowercased()] = Array(((opens[listID.lowercased()] ?? []) + [now]).suffix(Self.maxOpens))
    }

    func use(of listID: String, now: Date) -> (count: Int, last: Date?) {
        let cutoff = now.addingTimeInterval(-Self.useWindow)
        let recent = (opens[listID.lowercased()] ?? []).filter { $0 > cutoff && $0 <= now }
        return (min(recent.count, Self.maxOpens), recent.max())
    }
}
