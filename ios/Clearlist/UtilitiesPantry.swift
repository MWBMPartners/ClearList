//
//  UtilitiesPantry.swift
//  Clearlist
//
//  What a person says they have at home (ClearList V2, BRIEF §2.7 and §3: quantity, provenance, date, confidence).
//  Every entry is theirs, typed by hand, with the day they last noted it; the older that is, the less is claimed. It
//  says nothing about whether food is safe, and it never takes anything off a shopping list. Android:
//  `core/features-logic` `Pantry`; the shared vectors are ClearlistTests/PantryVectors.json. Words are OWNER REVIEW.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network, no clock. Days are yyyy-MM-dd.
//

import Foundation

nonisolated enum Pantry {
    static let maxEntries = 500
    static let maxName = 200
    static let maxQuantity = 60

    nonisolated struct Entry: Codable, Hashable, Identifiable, Sendable {
        var id: String
        var name: String
        /// As the person wrote it ("500 g", "half a jar"); empty when they didn't. Never worked out or added up.
        var quantity = ""
        /// The day they last said it was there.
        var day: String
    }

    /// Trimmed and cut to length. nil without a name.
    static func entry(id: String, name: String, quantity: String, day: String) -> Entry? {
        func cut(_ text: String, _ max: Int) -> String {
            RecipeDocument.prefix(text.trimmingCharacters(in: .whitespacesAndNewlines), max)
                .trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let name = cut(name, maxName)
        return name.isEmpty ? nil : Entry(id: id, name: name, quantity: cut(quantity, maxQuantity), day: day)
    }

    /// Changes the entry with that id, else adds it. A full pantry takes no more.
    static func saving(_ entry: Entry, to entries: [Entry]) -> [Entry] {
        var entries = entries
        if let at = entries.firstIndex(where: { $0.id == entry.id }) {
            entries[at] = entry
        } else if entries.count < maxEntries {
            entries.append(entry)
        }
        return entries
    }

    /// By name.
    static func sorted(_ entries: [Entry]) -> [Entry] {
        entries.sorted { a, b in
            let x = [Kitchen.key(a.name), a.name, a.id], y = [Kitchen.key(b.name), b.name, b.id]
            for (p, q) in zip(x, y) where !p.utf8.elementsEqual(q.utf8) { return p.utf8.lexicographicallyPrecedes(q.utf8) }
            return false
        }
    }

    /// Days since it was noted; a day ahead of today counts as today.
    static func age(_ entry: Entry, today: String) -> Int { max(0, HomeDays.between(entry.day, today) ?? 0) }

    /// Noted long enough ago that it may well have been used.
    static func isOld(_ entry: Entry, today: String) -> Bool { age(entry, today: today) > Kitchen.recentDays }

    /// By ingredient key, the most recently noted entry for each of `names` that has one.
    static func have(_ names: [String], entries: [Entry], today: String) -> [String: Entry] {
        let wanted = Set(names.map(Kitchen.key)).subtracting([""])
        var result: [String: Entry] = [:]
        for entry in sorted(entries) {
            let key = Kitchen.key(entry.name)
            guard wanted.contains(key) else { continue }
            if let held = result[key], age(held, today: today) <= age(entry, today: today) { continue }
            result[key] = entry
        }
        return result
    }

    // MARK: - Words

    private static func noted(_ entry: Entry, today: String) -> String {
        let when = Kitchen.age(age(entry, today: today))
        return isOld(entry, today: today) ? "noted \(when), so it may be gone" : "noted \(when)"
    }

    /// Under an entry's name.
    static func detail(_ entry: Entry, today: String) -> String {
        let noted = noted(entry, today: today)
        return entry.quantity.isEmpty ? noted.prefix(1).uppercased() + noted.dropFirst() : "\(entry.quantity) · \(noted)"
    }

    /// Beside a shopping line.
    static func mayHave(_ entry: Entry, today: String) -> String {
        "You may have this: " + (entry.quantity.isEmpty ? "" : "\(entry.quantity), ") + noted(entry, today: today)
    }
}
