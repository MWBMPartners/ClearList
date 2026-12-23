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
    /// A trip's last day, "YYYY-MM-DD". Once it is over, nothing is suggested for it.
    var lastDay: String?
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
    /// learned, datesInTrip, newTrip, dated, nameMatch, groupMatch, typeMatch, tripNearby or recent. With a `capture` also
    /// startedHere, rule, related, purpose and fits (the reading chose it from the lists it may see), and never typeMatch.
    var reason: String
    /// `learned`: how many times in a row. `purpose`: how many of the list's items share what fits.
    var count: Int?
    /// `learned`: sender, type, what or concept. `rule`: written or accepted. `fits`: well or loosely.
    var by: String?
    /// `nameMatch`: sender, title or place. `purpose`: chosen, contents, purpose, name or about.
    var field: String?
    /// `purpose`: the capture's own words that fit, best first.
    var words: [String]?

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
    /// What the capture means and where it was started, for a thing of any kind. Absent: only the rules above.
    var capture: CaptureContext?
}

nonisolated struct DestinationResult: Codable, Equatable, Sendable {
    /// Best first, at most `DestinationSuggest.maxSuggestions`.
    var suggestions: [DestinationSuggestion]
    /// Whether the screen may preselect the first one. The person still confirms.
    var preselect: Bool
    /// Why, part by part; only with a `capture`.
    var check: DestinationCheck?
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
    static let filler: Set<String> = ["the", "a", "an", "my", "our", "of", "and", "for", "to", "list", "new"]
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
        if let capture = input.capture { return suggest(input, capture) }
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
        if !calendar { recent(containers).forEach { offer("recent", "list", $0) } }

        out = Array(out.prefix(maxSuggestions))
        return DestinationResult(suggestions: out, preselect: preselect(out.first, type, shape, byID, named))
    }

    /// The same for a thing of any kind. The order is fixed: where it was started, a rule the person wrote, a rule they
    /// accepted, a certain relation, then what they usually do and what fits. Understanding, evidence, match and risk are asked
    /// one by one, so a good answer to one never makes up for a bad answer to another.
    private static func suggest(_ input: DestinationInput, _ capture: CaptureContext) -> DestinationResult {
        let type = DestinationItemType(rawValue: input.type) ?? .notSure
        let meaning = capture.meaning
        let containers = eligible(input.containers)
        let byID = Dictionary(uniqueKeysWithValues: containers.map { ($0.id, $0) })
        let shape = input.shape
        let dated = shape?.calendar != nil || input.startDate.flatMap(CivilDate.day) != nil
        // Being interested in something isn't having it in the calendar.
        let calendar = dated && type.goesInCalendar && meaning.confirmed
        let evidence = ItemFacts.Basis(rawValue: meaning.evidence) ?? .guessed

        func usable(_ target: Destination) -> Destination? {
            var target = target
            target.calendar = target.calendar && dated
            guard let kind = target.kind else { return target.calendar ? target : nil }
            guard let id = target.id, byID[id]?.kind == kind else { return nil }
            return target
        }
        let trips = ([shape?.decision == "joinTrip" ? shape?.tripId : nil] + (shape?.choices ?? []).filter { $0.kind == "joinTrip" }.map(\.tripId))
            .compactMap { $0 }.filter { byID[$0]?.kind == "trip" }
        /// A trip has its own days: a dated item goes there only when the dates say it could.
        func inTime(_ id: String) -> Bool { byID[id]?.kind != "trip" || !dated || trips.contains(id) }

        var check = DestinationCheck(understanding: meaning.isClear ? "clear" : "thin", evidence: meaning.evidence, match: "none", risk: "none")
        var out: [DestinationSuggestion] = []
        var seen: Set<Destination> = []
        var may = false
        /// `match` and `may` count for the first one only.
        func add(_ suggestion: DestinationSuggestion, _ match: String, may choose: Bool) {
            if out.isEmpty { (check.match, may) = (match, choose) }
            if seen.insert(suggestion.destination).inserted { out.append(suggestion) }
        }
        func offer(_ reason: String, _ target: Destination, _ match: String, may: Bool, by: String? = nil) {
            add(DestinationSuggestion(calendar: target.calendar, kind: target.kind, id: target.id, reason: reason, by: by), match, may: may)
        }
        func here(_ kind: String?, _ id: String?) -> Destination { Destination(calendar: calendar, kind: kind, id: id) }

        if let started = capture.startedIn {
            if let target = usable(started) { offer("startedHere", target, "started", may: true) } else { check.risk = "gone" }
        }
        for origin in ["written", "accepted"] {
            let rules = narrowest(capture.rules ?? [], origin, input, meaning)
            let targets = rules.compactMap(usable)
            if targets.count < rules.count && out.isEmpty { check.risk = "gone" }
            for target in targets { offer("rule", target, "rule", may: targets.count == 1 && meaning.isClear, by: origin) }
        }
        if let related = capture.related.flatMap(usable) {
            offer("related", related, "related", may: evidence.isFirm)
        }
        if shape?.decision == "joinTrip", let trip = trips.first, trip == shape?.tripId {
            offer("datesInTrip", here("trip", trip), "related", may: shape?.reason == "daysAndPlace")
        }

        // A trip that is over takes only what was started in it or has a rule of its own.
        let today = CivilDate.day(input.today)
        func isOver(_ id: String) -> Bool {
            guard let today, let last = byID[id]?.lastDay.flatMap(CivilDate.day) else { return false }
            return last < today
        }
        func isOpen(_ id: String) -> Bool { inTime(id) && !isOver(id) }

        let profiles = (capture.profiles ?? []).filter { byID[$0.id] != nil && isOpen($0.id) }
        var ranked = ListPurpose.rank(meaning, profiles)
        // Where they put things like this themselves, newest first, goes before what the reading chose, and that before what the lists
        // are called and hold.
        let corrected = today.flatMap { MeaningLearning.corrected(capture.learned, account: capture.account, meaning, today: $0) }
        let votes = Habit.votes(meaning, profiles, corrected: corrected), habit = Habit.lead(votes, ranked, meaning, profiles)
        let open = Set(profiles.map(\.id))
        /// Only lists that were in the menu and are still there. `isShared`: those other people see, which the reading alone never puts
        /// before the person's own.
        func chosen(isShared: Bool) -> ReadingChoice? {
            guard var choice = capture.choice, choice.fit == "well" || choice.fit == "loosely" else { return nil }
            func isKept(_ id: String) -> Bool { choice.menu.contains(id) && open.contains(id) && (byID[id]!.shared == true) == isShared }
            // Without its first list the rest says nothing.
            if let list = choice.list, !(choice.menu.contains(list) && open.contains(list)) { return nil }
            choice.also = (choice.also ?? []).filter { $0 != choice.list && isKept($0) }
            if let list = choice.list, !isKept(list) { choice.list = nil }
            return choice.list == nil && choice.also!.isEmpty ? nil : choice
        }
        let choice = chosen(isShared: false)
        /// The first without the reading: only that may be chosen for them.
        let own = (habit.isEmpty ? ranked : habit).first?.id
        let led = Habit.lead(votes, ranked, meaning, profiles, choice: choice)
        if !led.isEmpty { ranked = led }
        let isDivided = choice.map { choice in ([choice.list].compactMap { $0 } + choice.also!).contains { $0 != own } } == true && !votes.contains { $0.alike > 0 }
        /// Their last choices about things like this were all this list: only then may it be chosen for them.
        func holds(_ id: String?) -> Bool {
            let made = votes.reduce(0) { $0 + $1.like }
            return made == 0 || votes.first { $0.id == id }.map { $0.run >= min(made, 3) } ?? false
        }
        let strong = ranked.filter(\.strong)
        /// What they usually do is only chosen when nothing else fits well.
        func agrees(_ target: Destination) -> Bool { strong.allSatisfy { $0.id == target.id } }
        let usual = today.map { MeaningLearning.rules(capture.learned, account: capture.account, meaning, today: $0) } ?? []
        for rule in usual {
            guard let target = usable(rule.choice), target.id.map(isOpen) ?? true, votes.isEmpty || target.id == nil || target.id == habit[0].id else { continue }
            add(DestinationSuggestion(calendar: target.calendar, kind: target.kind, id: target.id, reason: "learned", count: rule.count, by: rule.by),
                "learned", may: usual.count == 1 && meaning.isClear && agrees(target) && holds(target.id) && (habit.count < 2 || !ListPurpose.isClose(habit[0], habit[1])))
        }
        if let learned = learned(input, type, byID, dated: dated, trips: trips) {
            // "The last three events" is too wide to go on by itself.
            add(learned, "learned", may: learned.by == "sender" && usual.isEmpty && agrees(learned.destination))
        }

        let named = matches(input, type, containers).filter { $0.tier != Match.hint && $0.isTelling && isOpen($0.container.id) }
        let whole = named.filter { $0.tier == Match.whole }
        func fits(_ id: String, _ fit: String, _ word: String) {
            add(DestinationSuggestion(calendar: calendar, kind: byID[id]!.kind, id: id, reason: "fits", by: fit), word, may: false)
        }
        func purpose(_ match: ListPurpose.Match, _ word: String, may: Bool) {
            if match.from == "fits" { return fits(match.id, choice?.list == match.id ? choice!.fit : "loosely", word) }
            add(DestinationSuggestion(calendar: calendar, kind: byID[match.id]!.kind, id: match.id, reason: "purpose", count: match.items,
                                      field: match.from, words: match.words), word, may: may)
        }
        func name(_ match: Match) {
            add(DestinationSuggestion(calendar: calendar, kind: match.container.kind, id: match.container.id, reason: match.reason,
                                      field: match.field), "weak", may: false)
        }
        if calendar && shape?.decision == "newTrip" { offer("newTrip", here("newTrip", nil), "weak", may: false) }
        let lead = led.isEmpty ? ranked.prefix { $0.strong }.prefix(2)
            : ranked.prefix(1) + ranked.dropFirst().prefix(1).filter { $0.strong || ListPurpose.isClose(ranked[0], $0) || choice?.also?.contains($0.id) == true }
        if let best = lead.first {
            // Another list fits about as well, or the capture names another list in its own words: then the person says which.
            let rival = ListPurpose.isDoubted(ranked) || named.contains { $0.container.id != best.id }
            purpose(best, rival ? "close" : best.from == "fits" ? "fits" : "strong", may: best.strong && holds(best.id) && best.id == own && !isDivided && !rival && meaning.isClear && evidence.isFirm)
            lead.dropFirst().forEach { purpose($0, "strong", may: false) }
        }
        whole.prefix(2).forEach(name)
        if calendar { offer("dated", here(nil, nil), "weak", may: type.isCalendarFirst && lead.isEmpty) }
        ranked.dropFirst(lead.count).prefix(maxSuggestions).forEach { purpose($0, "weak", may: false) }
        named.filter { $0.tier != Match.whole }.prefix(maxSuggestions).forEach(name)
        trips.prefix(2).forEach { offer("tripNearby", here("trip", $0), "weak", may: false) }
        if dated && !calendar && type.goesInCalendar { offer("dated", Destination(calendar: true), "weak", may: false) }
        let isFound = out.contains { $0.id != nil }
        if !calendar { recent(containers).forEach { offer("recent", here("list", $0), "none", may: false) } }
        out = Array(out.prefix(maxSuggestions))
        // Behind everything else, in the last places there are: a list other people see that the reading chose, or where nothing was
        // found, those whose words mean about the same.
        var last: [(id: String, reason: String, by: String?)] = []
        if let other = chosen(isShared: true) {
            let ids = ([other.list].compactMap { $0 } + other.also!).filter { id in !out.contains { $0.id == id } }
            last = ids.prefix(1).map { ($0, "fits", $0 == other.list ? other.fit : "loosely") }
        } else if !isFound {
            let near = (capture.alike ?? []).filter { $0.score >= ListAlike.floor && open.contains($0.id) && byID[$0.id]!.shared != true }
                .sorted { $0.score != $1.score ? $0.score > $1.score : $0.id.utf8.lexicographicallyPrecedes($1.id.utf8) }
            last = near.prefix(2).filter { one in near[0].score - one.score <= ListAlike.near && !out.contains { $0.id == one.id } }.map { ($0.id, "means", nil) }
        }
        if !last.isEmpty {
            out = Array(out.prefix(maxSuggestions - last.count))
            seen = Set(out.map(\.destination))
            for one in last {
                add(DestinationSuggestion(calendar: calendar, kind: byID[one.id]!.kind, id: one.id, reason: one.reason, by: one.by), one.reason == "fits" ? "fits" : "weak", may: false)
            }
        }
        // Saving to something shared shows it to other people: that is always asked.
        if out.first?.id.flatMap({ byID[$0] })?.shared == true { check.risk = "shared" }
        return DestinationResult(suggestions: out, preselect: may && check.risk == "none", check: check)
    }

    /// The targets of the rules that hold and ask for the most, each once.
    private static func narrowest(_ rules: [FilingRule], _ origin: String, _ input: DestinationInput, _ meaning: CaptureMeaning) -> [Destination] {
        func plain(_ text: String?) -> String { words(text).joined(separator: " ") }
        let known = Set((meaning.concepts + [meaning.type].compactMap { $0 }).map(plain))
        var best = 1
        var out: [Destination] = []
        for rule in rules where rule.origin == origin {
            if let until = rule.until {
                guard let last = CivilDate.day(until), let today = CivilDate.day(input.today), today <= last else { continue }
            }
            let concepts = Set((rule.concepts ?? []).map(plain))
            guard concepts.isSubset(of: known), !concepts.contains("") else { continue }
            if let type = rule.type, plain(type).isEmpty || plain(type) != plain(meaning.type) { continue }
            if let sender = rule.sender, plain(sender).isEmpty || plain(sender) != plain(input.sender) { continue }
            let asks = concepts.count + (rule.type == nil ? 0 : 1) + (rule.sender == nil ? 0 : 1)
            if asks < best { continue }
            if asks > best { (best, out) = (asks, []) }
            if !out.contains(rule.target) { out.append(rule.target) }
        }
        return out
    }

    private static func recent(_ containers: [DestinationContainer]) -> [String] {
        containers.filter { $0.kind == "list" && $0.lastUsed != nil }
            .sorted { a, b in a.lastUsed! != b.lastUsed! ? a.lastUsed! > b.lastUsed! : precedes(a.id, b.id) }
            .prefix(maxSuggestions).map(\.id)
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
        /// `part`: how many words the name has, and which are there.
        var length = 0
        var shared: [String] = []
        /// The whole name, its group's, or at least half of it, without words people use of everything.
        var isTelling: Bool {
            tier != Self.part || words * 2 >= length && !shared.allSatisfy(ListPurpose.wide.contains)
        }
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
                                   name: text, field: best.field, length: name.count,
                                   shared: fields.first { $0.name == best.field }.map { f in name.filter(f.words.contains) } ?? []))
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
