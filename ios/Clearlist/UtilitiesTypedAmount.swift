//
//  UtilitiesTypedAmount.swift
//  Clearlist
//
//  F3 (docs/plans/designs/F3-fewer-taps-everywhere.md §1): an amount typed with the item's name, so "2 milk",
//  "500g mince" or "milk x2" adds the item with its quantity in the one submit, instead of three more taps in Item
//  Details. Android: `core/features-logic` `TypedAmount` (same rule, same tests).
//

import Foundation

nonisolated enum TypedAmount {
    struct Typed: Equatable {
        let name: String
        let quantity: Double
        let unit: String
    }

    /// Whether the add bar reads amounts on a list of this kind: not on to-do lists, where "2 loads of washing" is a
    /// job's name, not two of something.
    static func applies(to type: ListType) -> Bool { type != .todo }

    /// The name and amount typed, or nil when the text holds no amount (the whole text is then the name):
    /// - a count first: "2 milk", "2x milk", "2 x milk" (whole numbers 1–99);
    /// - a weight, volume or pack first, joined or spaced, with an optional "of": "500g mince", "1.5 kg potatoes",
    ///   "2 bunches of coriander" (up to 9999, at most two decimals, a point or a comma);
    /// - a count last after an x: "milk x2", "milk x 2".
    ///
    /// Nothing else counts: "2% milk", "7up", "1st aid kit", "10:30 dentist", "Toy Story 2" and "2 kg" stay names.
    /// The name keeps its words and case, single-spaced.
    static func parse(_ text: String) -> Typed? {
        let words = text.split(whereSeparator: \.isWhitespace).map(String.init)
        guard words.count >= 2, let first = words.first?.first else { return nil }
        return isDigit(first) ? leading(words) : trailing(words)
    }

    // MARK: Forms

    private static func leading(_ words: [String]) -> Typed? {
        guard let parsed = number(atStartOf: words[0]) else { return nil }
        let (value, suffix) = parsed
        let unit: String
        var start = 1
        if suffix.isEmpty {
            if let spaced = unitWord(words[1]) {
                guard words.count >= 3 else { return nil }   // "2 kg": no name
                unit = spaced
                start = 2
            } else if isTimes(words[1]) {
                guard words.count >= 3 else { return nil }   // "2 x": no name
                unit = "each"
                start = 2
            } else {
                unit = "each"
            }
        } else if isTimes(suffix) {
            unit = "each"
        } else if let joined = unitWord(suffix) {
            unit = joined
        } else {
            return nil                                       // "2%", "7up", "1st", "10:30"
        }
        if words[start].lowercased() == "of" {
            guard words.count > start + 1 else { return nil }
            start += 1
        }
        guard fits(value, unit: unit) else { return nil }
        return named(words[start...], value, unit)
    }

    private static func trailing(_ words: [String]) -> Typed? {
        let last = words[words.count - 1]
        if let x = last.first, isTimes(String(x)), let count = wholeCount(String(last.dropFirst())) {
            return named(words[..<(words.count - 1)], Double(count), "each")
        }
        if words.count >= 3, isTimes(words[words.count - 2]), let count = wholeCount(last) {
            return named(words[..<(words.count - 2)], Double(count), "each")
        }
        return nil
    }

    private static func named(_ words: ArraySlice<String>, _ quantity: Double, _ unit: String) -> Typed? {
        let name = words.joined(separator: " ")
        guard name.contains(where: \.isLetter) else { return nil }
        return Typed(name: name, quantity: quantity, unit: unit)
    }

    // MARK: Pieces

    /// The number a word starts with (1–4 digits, then optionally a point or comma and 1–2 digits) and what follows
    /// it; nil when the word doesn't start with one ("1,000g" and "12345" don't).
    private static func number(atStartOf word: String) -> (Double, String)? {
        let chars = Array(word)
        var i = 0
        while i < chars.count, isDigit(chars[i]) { i += 1 }
        guard (1...4).contains(i) else { return nil }
        var text = String(chars[0..<i])
        if i < chars.count, chars[i] == "." || chars[i] == "," {
            var j = i + 1
            while j < chars.count, isDigit(chars[j]) { j += 1 }
            guard (1...2).contains(j - i - 1) else { return nil }
            text += "." + String(chars[(i + 1)..<j])
            i = j
        }
        guard let value = Double(text) else { return nil }
        return (value, String(chars[i...]))
    }

    /// A count after an x: 1–99, written with 1–2 digits.
    private static func wholeCount(_ text: String) -> Int? {
        guard (1...2).contains(text.count), text.allSatisfy(isDigit), let count = Int(text), count >= 1 else { return nil }
        return count
    }

    /// Counts, packs, bunches and dozens are whole, 1–99; weights and volumes are above 0 and up to 9999.
    private static func fits(_ value: Double, unit: String) -> Bool {
        guard value > 0 else { return false }
        switch unit {
        case "each", "pack", "bunch", "dozen": return value == value.rounded() && value <= 99
        default: return value <= 9999
        }
    }

    private static func isTimes(_ word: String) -> Bool {
        word == "x" || word == "X" || word == "×"
    }

    /// An ASCII digit only: a keycap "2️⃣" or an Arabic-Indic digit is not one.
    private static func isDigit(_ c: Character) -> Bool { c.isASCII && c.isWholeNumber }

    /// The item unit (`ItemUnit` raw value) a word names, any case.
    private static func unitWord(_ word: String) -> String? {
        units[word.lowercased()]
    }

    private static let units: [String: String] = {
        var units: [String: String] = [:]
        let names: [(String, [String])] = [
            ("kg", ["kg", "kgs", "kilo", "kilos", "kilogram", "kilograms"]),
            ("g", ["g", "gram", "grams"]),
            ("lb", ["lb", "lbs", "pound", "pounds"]),
            ("oz", ["oz"]),
            ("L", ["l", "litre", "litres", "liter", "liters"]),
            ("ml", ["ml", "millilitre", "millilitres", "milliliter", "milliliters"]),
            ("pack", ["pack", "packs"]),
            ("bunch", ["bunch", "bunches"]),
            ("dozen", ["dozen"]),
        ]
        for (unit, words) in names {
            for word in words { units[word] = unit }
        }
        return units
    }()
}
