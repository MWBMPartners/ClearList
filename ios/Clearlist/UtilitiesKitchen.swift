//
//  UtilitiesKitchen.swift
//  Clearlist
//
//  What recipes and the week's plan can tell from the person's own lists and receipts (ClearList V2 Phase 6, BRIEF §2.7):
//  what is probably at home, which other recipes use more of something bought, what the ingredients cost last time, and
//  which step a cooking control means. All of it is a hint: nothing here changes a list. Android mirrors it;
//  `ClearlistTests/KitchenVectors.json` is the shared truth. Words are OWNER REVIEW.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network, no clock. Days are yyyy-MM-dd; money is in minor units.
//

import Foundation

nonisolated enum Kitchen {
    /// Bought within this many days counts as recent.
    static let recentDays = 7
    /// A staple is bought on at least this many days, at a median gap no longer than `stapleGap`.
    static let stapleTimes = 4
    static let stapleGap = 30
    static let windowDays = 180
    static let reuseLimit = 3

    /// Never worth a price, a hint or a suggestion.
    static let free: Set<String> = ["water"]
    /// Too common to say one recipe uses up what another bought.
    static let everyday: Set<String> = ["water", "salt", "pepper", "black pepper", "salt and pepper", "sugar", "oil",
                                        "olive oil", "vegetable oil", "sunflower oil"]

    static func key(_ name: String) -> String { RecipeMath.normalisedName(name) }

    /// Each name once, as first written, by `key`.
    private static func distinct(_ names: [String], without skipped: Set<String>) -> [(key: String, name: String)] {
        var seen: Set<String> = []
        return names.compactMap { name in
            let key = key(name)
            return key.isEmpty || skipped.contains(key) || !seen.insert(key).inserted ? nil : (key, name)
        }
    }

    // MARK: - Probably at home

    nonisolated struct Bought: Codable, Hashable, Sendable {
        var name: String
        var day: String
    }

    nonisolated struct Hint: Codable, Hashable, Sendable {
        nonisolated enum Kind: String, Codable, Sendable { case recent, staple }
        var kind: Kind
        /// Days since it was last bought.
        var days: Int

        var text: String {
            switch kind {
            case .recent: "Bought \(ago(days))"
            case .staple: "Usually at home, last bought \(ago(days))"
            }
        }
    }

    static func ago(_ days: Int) -> String {
        switch days {
        case ..<1: "today"
        case 1: "yesterday"
        default: "\(days) days ago"
        }
    }

    /// By ingredient key: the distinct days each was bought in the window, oldest first.
    private static func days(_ bought: [Bought], today: String) -> [String: [String]] {
        var result: [String: Set<String>] = [:]
        for purchase in bought {
            guard let age = HomeDays.between(purchase.day, today), (0...windowDays).contains(age) else { continue }
            result[key(purchase.name), default: []].insert(purchase.day)
        }
        return result.mapValues { $0.sorted() }
    }

    /// By ingredient key. Recent wins; a staple is only said while the next shop for it isn't due.
    static func atHome(_ ingredients: [String], bought: [Bought], today: String) -> [String: Hint] {
        let history = days(bought, today: today)
        var result: [String: Hint] = [:]
        for (key, _) in distinct(ingredients, without: free) {
            guard let days = history[key], let last = days.last, let since = HomeDays.between(last, today) else { continue }
            if since <= recentDays {
                result[key] = Hint(kind: .recent, days: since)
            } else if days.count >= stapleTimes {
                let gaps = zip(days, days.dropFirst()).compactMap { HomeDays.between($0, $1) }.sorted()
                let middle = gaps[(gaps.count - 1) / 2]
                if middle <= stapleGap, since < middle { result[key] = Hint(kind: .staple, days: since) }
            }
        }
        return result
    }

    // MARK: - Using up what was bought

    nonisolated struct Dish: Codable, Hashable, Sendable {
        var id: String
        var name: String
        var ingredients: [String]
        /// On this week's plan.
        var planned = false
    }

    nonisolated struct Reuse: Codable, Hashable, Sendable {
        var id: String
        var name: String
        var planned: Bool
        /// The shared ingredients, as the base writes them, the most recently bought first.
        var shared: [String]
        /// Days since the first of `shared` was bought.
        var days: Int

        var text: String {
            "Uses more of the \(shared.formatted(.list(type: .and).locale(Locale(identifier: "en_GB")))) you bought \(ago(days))"
        }
    }

    /// Other recipes that use something in `base` bought in the last `recentDays`: planned ones first, then those sharing
    /// the most, then by name. A candidate with the id in `excluding` is the base itself.
    static func reuse(_ base: [String], candidates: [Dish], excluding: Set<String> = [], bought: [Bought], today: String) -> [Reuse] {
        let history = days(bought, today: today)
        let recent: [(key: String, name: String, days: Int)] = distinct(base, without: everyday).compactMap { key, name in
            guard let last = history[key]?.last, let since = HomeDays.between(last, today), since <= recentDays else { return nil }
            return (key, name, since)
        }.sorted { ($0.days, $0.key) < ($1.days, $1.key) }
        var seen = excluding
        let found = candidates.compactMap { dish -> Reuse? in
            guard seen.insert(dish.id).inserted else { return nil }
            let keys = Set(dish.ingredients.map(key))
            let shared = recent.filter { keys.contains($0.key) }
            guard let first = shared.first else { return nil }
            return Reuse(id: dish.id, name: dish.name, planned: dish.planned, shared: shared.map(\.name), days: first.days)
        }
        return Array(found.sorted {
            if $0.planned != $1.planned { return $0.planned }
            if $0.shared.count != $1.shared.count { return $0.shared.count > $1.shared.count }
            return ($0.name, $0.id) < ($1.name, $1.id)
        }.prefix(reuseLimit))
    }

    // MARK: - Price

    /// One receipt line: what one of it cost.
    nonisolated struct Price: Codable, Hashable, Sendable {
        var name: String
        var minor: Int64
        var currency: String
        var day: String
    }

    nonisolated struct Estimate: Codable, Hashable, Sendable {
        /// One of each priced ingredient, as last paid.
        var minor: Int64
        var currency: String
        var priced: Int
        var of: Int
        /// The age of the oldest price used.
        var oldestDays: Int
    }

    /// From the person's receipts only, in one currency: `preferred` when any ingredient has a price in it, else the
    /// currency of the newest price. Nil when no ingredient has a price: none is ever made up.
    static func estimate(_ ingredients: [String], prices: [Price], preferred: String, today: String) -> Estimate? {
        let wanted = distinct(ingredients, without: free)
        let keys = Set(wanted.map(\.key))
        let usable = prices.compactMap { price -> (key: String, price: Price, age: Int)? in
            let key = key(price.name)
            guard keys.contains(key), price.minor > 0, price.minor <= 1_000_000_000,
                  let age = HomeDays.between(price.day, today), age >= 0 else { return nil }
            return (key, price, age)
        }
        guard let newest = usable.min(by: { ($0.age, $0.price.currency) < ($1.age, $1.price.currency) }) else { return nil }
        let currency = usable.contains { $0.price.currency == preferred } ? preferred : newest.price.currency
        var latest: [String: (minor: Int64, age: Int)] = [:]
        for entry in usable where entry.price.currency == currency {
            // The newest; on one day, the cheaper.
            if let held = latest[entry.key], (held.age, held.minor) <= (entry.age, entry.price.minor) { continue }
            latest[entry.key] = (entry.price.minor, entry.age)
        }
        return Estimate(minor: latest.values.reduce(0) { $0 + $1.minor }, currency: currency, priced: latest.count,
                        of: wanted.count, oldestDays: latest.values.map(\.age).max() ?? 0)
    }

    static func age(_ days: Int) -> String {
        switch days {
        case ..<1: "today"
        case 1: "yesterday"
        case ..<14: "\(days) days ago"
        case ..<60: "\(days / 7) weeks ago"
        default: "\(days / 30) months ago"
        }
    }
}

// MARK: - Cooking controls

/// Which step "pause", "resume" or "done" means, from a button, a notification or Siri.
nonisolated enum CookControl {
    nonisolated enum Action: String, Codable, CaseIterable, Sendable {
        case pause, resume, done

        var kind: CookPlan.EventKind {
            switch self {
            case .pause: .paused
            case .resume: .resumed
            case .done: .finished
            }
        }
    }

    /// The named step when the action would change it; else the one in hand (`focus`); else the first it fits. A step
    /// not yet started is only marked done when it is the one in hand. Nil: nothing to do, and nothing is guessed.
    static func step(_ action: Action, statuses: [(id: String, status: CookPlan.Status)], focus: String?,
                     named: String? = nil) -> String? {
        func fits(_ status: CookPlan.Status, inHand: Bool) -> Bool {
            switch action {
            case .pause: status == .running
            case .resume: status == .paused
            case .done: status == .running || status == .paused || (inHand && status == .ready)
            }
        }
        if let named {
            // A named step is never swapped for another.
            return statuses.first { $0.id == named && fits($0.status, inHand: true) }?.id
        }
        if let focus, let held = statuses.first(where: { $0.id == focus }), fits(held.status, inHand: true) { return focus }
        return statuses.first { fits($0.status, inHand: false) }?.id
    }
}
