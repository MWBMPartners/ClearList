//
//  UtilitiesDestinationSuggest.swift
//  Clearlist
//
//  Where a captured item could be saved (V2 brief §2.6, §5): the phone's calendar, a list, group, project or trip, or
//  the calendar and one of those. Everything here is a suggestion with a reason the screen words; nothing is filed.
//  Names are matched on the device and never sent anywhere. Android: `core/features-logic` `DestinationSuggest.kt`,
//  with the same answers on ClearlistTests/DestinationVectors.json.
//
//  Foundation only: no models, no clock, no network.
//

import Foundation

/// A list, group, project or trip the person has.
nonisolated struct DestinationContainer: Codable, Equatable, Sendable {
    var id: String
    var name: String
    /// list, group, project or trip; anything else is never suggested.
    var kind: String
    var groupId: String?
    var editable: Bool
    var archived: Bool
    /// Other people can see it: suggested, never preselected.
    var shared: Bool?
    /// Seconds since 1970.
    var lastUsed: Int?
}

/// What a suggestion files to: the calendar, a container, or both.
nonisolated struct Destination: Codable, Equatable, Hashable, Sendable {
    var calendar: Bool
    /// list, group, project, trip, or newTrip (no id); nil for the calendar alone.
    var kind: String?
    var id: String?
}

nonisolated struct DestinationSuggestion: Codable, Equatable, Sendable {
    var calendar: Bool
    var kind: String?
    var id: String?
    /// learned, datesInTrip, newTrip, dated, nameMatch, groupMatch, typeMatch, tripNearby or recent.
    var reason: String
    /// `learned`: how many times in a row.
    var count: Int?
    /// `learned`: sender or type.
    var by: String?
    /// `nameMatch`: sender, title or place.
    var field: String?

    var destination: Destination { Destination(calendar: calendar, kind: kind, id: id) }
}

nonisolated struct DestinationInput: Codable, Equatable, Sendable {
    /// A `DestinationItemType` word; anything else is read as `notSure`.
    var type: String
    var title: String?
    var place: String?
    /// The sender or provider.
    var sender: String?
    /// "YYYY-MM-DD".
    var startDate: String?
    /// `BookingShape`'s answer, when the item was classified.
    var shape: ShapeResult?
    var containers: [DestinationContainer]
    var learning: DestinationLearningState?
    /// "YYYY-MM-DD", for the learned choices' expiry.
    var today: String
}

nonisolated struct DestinationResult: Codable, Equatable, Sendable {
    /// Best first, at most `DestinationSuggest.maxSuggestions`.
    var suggestions: [DestinationSuggestion]
    /// Whether the screen may preselect the first one. The person still confirms.
    var preselect: Bool
}

nonisolated enum DestinationItemType: String, CaseIterable, Sendable {
    case travel, event, appointment, shopping, receipt, recipe, link, document, notSure

    /// A receipt's or recipe's date is not something that is going to happen.
    var goesInCalendar: Bool { self != .receipt && self != .recipe }
    /// A dated one of these is surely for the calendar.
    var isCalendarFirst: Bool { self == .travel || self == .event || self == .appointment }

    /// Names (stemmed) that say a list is for this type.
    var nameHints: Set<String> {
        switch self {
        case .travel: ["travel", "trip", "holiday"]
        case .event: ["event"]
        case .appointment: ["appointment"]
        case .shopping: ["shopping", "shop", "grocery"]
        case .receipt: ["receipt", "expense"]
        case .recipe: ["recipe"]
        case .link: ["link", "reading"]
        case .document: ["document"]
        case .notSure: []
        }
    }
}

nonisolated enum DestinationSuggest {
    static let maxSuggestions = 4
    static let maxContainers = 2000
    private static let filler: Set<String> = ["the", "a", "an", "my", "our", "of", "and", "for", "to", "list", "new"]
    private static let kinds: Set<String> = ["list", "group", "project", "trip"]

    /// The containers that may be suggested: editable, not archived (nor in an archived group), each id once.
    static func eligible(_ containers: [DestinationContainer]) -> [DestinationContainer] {
        let archived = Set(containers.lazy.filter { $0.kind == "group" && $0.archived }.map(\.id))
        func closed(_ c: DestinationContainer) -> Bool {
            !c.editable || c.archived || (c.groupId.map(archived.contains) ?? false)
        }
        // An id that reads as closed anywhere is closed: a second copy of it can't open it again.
        let shut = Set(containers.lazy.filter(closed).map(\.id))
        var seen: Set<String> = []
        return containers.prefix(maxContainers).filter {
            !shut.contains($0.id) && !$0.id.isEmpty && kinds.contains($0.kind) && seen.insert($0.id).inserted
        }
    }

    static func suggest(_ input: DestinationInput) -> DestinationResult {
        let type = DestinationItemType(rawValue: input.type) ?? .notSure
        let containers = eligible(input.containers)
        let byID = Dictionary(uniqueKeysWithValues: containers.map { ($0.id, $0) })
        let shape = input.shape
        let dated = shape?.calendar != nil || input.startDate.flatMap(CivilDate.day) != nil
        let calendar = dated && type.goesInCalendar

        func trip(_ id: String?) -> String? {
            guard let id, byID[id]?.kind == "trip" else { return nil }
            return id
        }
        let joined = shape?.decision == "joinTrip" ? trip(shape?.tripId) : nil
        let nearby = (shape?.choices ?? []).filter { $0.kind == "joinTrip" }.compactMap { trip($0.tripId) }
        let named = matches(input, type, containers)

        var out: [DestinationSuggestion] = []
        var seen: Set<Destination> = []
        func add(_ suggestion: DestinationSuggestion) {
            if seen.insert(suggestion.destination).inserted { out.append(suggestion) }
        }
        func offer(_ reason: String, _ kind: String?, _ id: String?, field: String? = nil) {
            add(DestinationSuggestion(calendar: calendar, kind: kind, id: id, reason: reason, field: field))
        }
        func offer(_ match: Match) {
            offer(match.reason, match.container.kind, match.container.id, field: match.field)
        }

        if let learned = learned(input, type, byID, dated: dated, trips: (joined.map { [$0] } ?? []) + nearby) {
            add(learned)
        }
        if let joined { offer("datesInTrip", "trip", joined) }
        if calendar && shape?.decision == "newTrip" { offer("newTrip", "newTrip", nil) }
        if calendar { offer("dated", nil, nil) }
        named.prefix(2).forEach(offer)
        nearby.prefix(2).forEach { offer("tripNearby", "trip", $0) }
        if type == .travel && (shape?.choices ?? []).contains(where: { $0.kind == "newTrip" }) {
            offer("newTrip", "newTrip", nil)
        }
        named.dropFirst(2).prefix(maxSuggestions).forEach(offer)
        if !calendar {
            containers.filter { $0.kind == "list" && $0.lastUsed != nil }
                .sorted { a, b in a.lastUsed! != b.lastUsed! ? a.lastUsed! > b.lastUsed! : precedes(a.id, b.id) }
                .prefix(maxSuggestions)
                .forEach { offer("recent", "list", $0.id) }
        }

        out = Array(out.prefix(maxSuggestions))
        return DestinationResult(suggestions: out, preselect: preselect(out.first, type, shape, byID, named))
    }

    private static func preselect(
        _ first: DestinationSuggestion?, _ type: DestinationItemType, _ shape: ShapeResult?,
        _ byID: [String: DestinationContainer], _ named: [Match]
    ) -> Bool {
        guard let first else { return false }
        // Saving to something shared shows it to other people: that is always asked.
        if let id = first.id, byID[id]?.shared == true { return false }
        switch first.reason {
        case "learned": return true
        case "datesInTrip": return shape?.reason == "daysAndPlace"
        case "dated": return type.isCalendarFirst
        case "nameMatch":
            // Only a whole name, and clearly better than any other.
            guard let best = named.first, best.tier == Match.whole else { return false }
            guard named.count > 1 else { return true }
            let next = named[1]
            return next.tier < best.tier || next.words < best.words
        default: return false
        }
    }

    private static func learned(
        _ input: DestinationInput, _ type: DestinationItemType, _ byID: [String: DestinationContainer], dated: Bool,
        trips: [String]
    ) -> DestinationSuggestion? {
        guard let state = input.learning, let today = CivilDate.day(input.today) else { return nil }
        for key in DestinationLearning.keys(type: type.rawValue, sender: input.sender) {
            guard let rule = DestinationLearning.rule(state, key: key, today: today) else { continue }
            var choice = rule.choice
            choice.calendar = choice.calendar && dated
            if let kind = choice.kind {
                guard let id = choice.id, byID[id]?.kind == kind else { continue }
                // A trip has its own days: a dated item goes there only when the dates say it could.
                if kind == "trip" && dated && !trips.contains(id) { continue }
            } else if !choice.calendar {
                continue
            }
            return DestinationSuggestion(calendar: choice.calendar, kind: choice.kind, id: choice.id,
                                         reason: "learned", count: rule.count, by: rule.by)
        }
        return nil
    }

    // MARK: Names

    private struct Match {
        static let whole = 3, part = 2, group = 1, hint = 0

        var container: DestinationContainer
        var tier: Int
        var words: Int
        /// sender 3, title 2, place 1.
        var rank: Int
        var name: String
        var field: String?
        var reason: String { tier == Self.group ? "groupMatch" : tier == Self.hint ? "typeMatch" : "nameMatch" }
    }

    /// The containers whose names fit the item, best first.
    private static func matches(
        _ input: DestinationInput, _ type: DestinationItemType, _ containers: [DestinationContainer]
    ) -> [Match] {
        let fields: [(name: String, rank: Int, words: Set<String>)] = [
            ("sender", 3, Set(words(input.sender))),
            ("title", 2, Set(words(input.title ?? input.shape?.calendar?.title))),
            ("place", 1, Set(words(input.place ?? input.shape?.calendar?.place))),
        ]
        var names: [String: [String]] = [:]
        for container in containers {
            var seen: Set<String> = []
            names[container.id] = words(container.name).filter { !filler.contains($0) && seen.insert($0).inserted }
        }
        /// Every word of the name is there; a name of one letter is never enough.
        func holds(_ field: Set<String>, _ name: [String]) -> Bool {
            !name.isEmpty && name.reduce(0) { $0 + $1.unicodeScalars.count } >= 2 && name.allSatisfy(field.contains)
        }
        let groups = Set(containers.filter { container in
            container.kind == "group" && fields.contains { holds($0.words, names[container.id] ?? []) }
        }.map(\.id))

        var found: [Match] = []
        for container in containers {
            let name = names[container.id] ?? []
            var best: (tier: Int, words: Int, rank: Int, field: String)?
            for field in fields {
                let candidate: (Int, Int)
                if holds(field.words, name) {
                    candidate = (Match.whole, name.count)
                } else {
                    let shared = name.filter { $0.unicodeScalars.count >= 3 && field.words.contains($0) }.count
                    if shared == 0 { continue }
                    candidate = (Match.part, shared)
                }
                if best == nil || candidate > (best!.tier, best!.words) {
                    best = (candidate.0, candidate.1, field.rank, field.name)
                }
            }
            let text = name.joined(separator: " ")
            if let best {
                found.append(Match(container: container, tier: best.tier, words: best.words, rank: best.rank,
                                   name: text, field: best.field))
            } else if container.groupId.map(groups.contains) == true {
                found.append(Match(container: container, tier: Match.group, words: 0, rank: 0, name: text))
            } else if !name.isEmpty && name.allSatisfy(type.nameHints.contains) {
                found.append(Match(container: container, tier: Match.hint, words: 0, rank: 0, name: text))
            }
        }
        return found.sorted { a, b in
            if a.tier != b.tier { return a.tier > b.tier }
            if a.words != b.words { return a.words > b.words }
            if a.rank != b.rank { return a.rank > b.rank }
            let used = (a.container.lastUsed ?? Int.min, b.container.lastUsed ?? Int.min)
            if used.0 != used.1 { return used.0 > used.1 }
            if a.name != b.name { return precedes(a.name, b.name) }
            return precedes(a.container.id, b.container.id)
        }
    }

    /// `BookingShape`'s words (lower case, no accents), each without its English plural.
    static func words(_ text: String?) -> [String] {
        guard let text else { return [] }
        return BookingShape.words(text).unicodeScalars.split(separator: " ").map { stem(String($0)) }
    }

    /// Both sides are cut the same way, so it only has to be consistent ("movies" and "movie" both become "movy").
    private static func stem(_ word: String) -> String {
        // Scalar by scalar, as Kotlin reads it.
        var out = Array(word.unicodeScalars)
        func ends(_ suffix: String) -> Bool { out.reversed().starts(with: suffix.unicodeScalars.reversed()) }
        if out.count > 3 {
            if ["sses", "xes", "ches", "shes"].contains(where: ends) {
                out.removeLast(2)
            } else if ends("s") && !ends("ss") {
                out.removeLast()
            }
        }
        if out.count > 3 && ends("ie") { out.replaceSubrange((out.count - 2)..., with: ["y"]) }
        var view = String.UnicodeScalarView()
        view.append(contentsOf: out)
        return String(view)
    }

    /// Code point order, the same on both platforms.
    private static func precedes(_ a: String, _ b: String) -> Bool { a.utf8.lexicographicallyPrecedes(b.utf8) }
}
