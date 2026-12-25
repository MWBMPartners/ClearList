//
//  UtilitiesAtHome.swift
//  Clearlist
//
//  What a person probably still has at home (the owner, 25 December 2026), worked out from how often they tick things off
//  their grocery lists. It uses the same habit as "may be running low" (`StockEstimate`): four separate days at a steady
//  gap. An estimate, never a count: it shows only once enough things have a habit, says why, and what the person notes
//  themselves comes first. Android: `core/features-logic` `AtHome`; shared cases: ClearlistTests/AtHomeVectors.json.
//  Words are OWNER REVIEW.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network, no clock.
//

import Foundation

nonisolated enum AtHome {
    /// This many things need a habit before anything is said.
    static let minThings = 5

    nonisolated struct Thing: Codable, Hashable, Identifiable, Sendable {
        nonisolated enum Level: String, Codable, Sendable { case enough, low }

        /// As last bought, lowercased.
        var name: String
        var emoji = ""
        var level: Level
        var elapsedDays: Int
        var typicalDays: Int
        /// yyyy-MM-dd of the last time.
        var lastDay: String

        var id: String { Kitchen.key(name) }
        /// How much of the usual gap is still to come, 0 to 100.
        var left: Int { max(0, 100 - elapsedDays * 100 / typicalDays) }
        var text: String { "Bought \(Kitchen.ago(elapsedDays)), usually lasts \(typicalDays) days" }
    }

    /// What the page shows. Nothing is in both.
    nonisolated struct Page: Equatable, Sendable {
        var things: [Thing] = []
        var noted: [Pantry.Entry] = []
        /// Enough habits to say anything about what is at home.
        var isReady = false

        var enough: [Thing] { things.filter { $0.level == .enough } }
        var low: [Thing] { things.filter { $0.level == .low } }
        /// Whether there is a page to open at all.
        var isShown: Bool { isReady || !noted.isEmpty }
        /// Under the page's name, where it is opened from.
        var summary: String {
            if !enough.isEmpty { return enough.count == 1 ? "1 thing you likely have" : "\(enough.count) things you likely have" }
            if !low.isEmpty { return low.count == 1 ? "1 thing running low" : "\(low.count) things running low" }
            return "What you noted"
        }
    }

    /// `stock` is every name ticked off, with its times; names that mean one ingredient ("egg", "eggs") count together.
    static func page(_ stock: [HomeStockFact], entries: [Pantry.Entry], now: Date, calendar: Calendar) -> Page {
        var habits: [String: Thing] = [:]
        for (key, facts) in Dictionary(grouping: stock, by: { Kitchen.key($0.name) }) where !key.isEmpty && !Kitchen.free.contains(key) {
            guard let estimate = StockEstimate.make(purchases: facts.flatMap(\.purchases), now: now, calendar: calendar),
                  estimate.isSteady, StockEstimate.typicalRange.contains(estimate.typicalDays),
                  estimate.elapsedDays <= estimate.typicalDays * 3 else { continue }
            let latest = facts.max { a, b in
                let x = a.purchases.max() ?? .distantPast, y = b.purchases.max() ?? .distantPast
                return x != y ? x < y : a.name > b.name
            }
            // The last quarter of the usual gap is running low.
            habits[key] = Thing(name: latest?.name ?? key, emoji: latest?.emoji ?? "",
                                level: estimate.elapsedDays * 4 < estimate.typicalDays * 3 ? .enough : .low,
                                elapsedDays: estimate.elapsedDays, typicalDays: estimate.typicalDays, lastDay: estimate.lastDay)
        }
        var page = Page(isReady: habits.count >= minThings)
        // What the person last said about something holds until they next buy it.
        let said = Dictionary(entries.map { (Kitchen.key($0.name), $0.day) }, uniquingKeysWith: max)
        if page.isReady {
            page.things = habits.filter { key, thing in said[key].map { $0 < thing.lastDay } ?? true }.map(\.value)
                .sorted { a, b in a.left != b.left ? a.left > b.left : a.name.utf8.lexicographicallyPrecedes(b.name.utf8) }
        }
        let shown = Set(page.things.map(\.id))
        page.noted = Pantry.sorted(entries).filter { $0.gone != true && !shown.contains(Kitchen.key($0.name)) }
        return page
    }

    // MARK: - Shopping for a recipe

    /// By ingredient key, why the person likely has enough of each of `names`: what they noted lately, else the habit.
    /// Empty until the estimate is ready, except for what they noted.
    static func enough(_ names: [String], page: Page, today: String) -> [String: String] {
        var result: [String: String] = [:]
        let things = Dictionary(page.enough.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let noted = Pantry.have(names, entries: page.noted, today: today)
        for key in Set(names.map(Kitchen.key)) where !key.isEmpty {
            if let entry = noted[key] {
                if !Pantry.isOld(entry, today: today) { result[key] = Pantry.detail(entry, today: today) }
            } else if let thing = things[key] {
                result[key] = thing.text
            }
        }
        return result
    }

    /// How many of a recipe's ingredients there are to buy; nil until the estimate is ready.
    static func toBuy(_ names: [String], page: Page, today: String) -> Int? {
        guard page.isReady else { return nil }
        let keys = Set(names.map(Kitchen.key)).subtracting(Kitchen.free).subtracting([""])
        return keys.isEmpty ? nil : keys.subtracting(enough(names, page: page, today: today).keys).count
    }

    /// Beside a recipe.
    static func summary(toBuy count: Int) -> String {
        count == 0 ? "You likely have everything" : count == 1 ? "1 thing to buy" : "\(count) things to buy"
    }
}
