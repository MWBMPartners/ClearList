//
//  UtilitiesFilingPatterns.swift
//  Clearlist
//
//  What a person's own filing has in common, so ClearList can offer to do it for them (the owner, 25 December 2026): not "always
//  do this" after one thing, which doesn't say whether it went there as a T-shirt, as clothes or as something from that shop, but
//  an offer once several in a row have shown it. "T-shirt from Abercrombie: the last 5 went to Summer".
//
//  A pattern is as narrow as what it was learned from: five T-shirts all from one shop say nothing of another shop's, five from
//  three shops say the shop doesn't matter. Nothing is filed by a pattern the person hasn't said yes to, and one they correct is
//  forgotten. Pure; Android has the same (`FilingPatterns.kt`), checked by supabase/tests/filing-pattern-vectors.json.
//

import Foundation

/// Something the person put somewhere themselves.
nonisolated struct PlacedThing: Codable, Equatable, Sendable {
    /// The inbox action, or the item, it was: so a move or an undo finds it.
    var id: String
    var thing: FiledThing
    /// `Destination.key`: "list:<id>". Empty where ClearList filed it by itself and the person took it back: not there.
    var place: String
}

/// What things have in common: each part that is set must fit.
nonisolated struct FilingPattern: Codable, Hashable, Sendable {
    var kind: String?
    var group: String?
    var by: String?
    var who: String?
    var under: String?
    /// A word of their names, only where nothing else tells two lists apart.
    var word: String?

    /// How much it says of a thing, the narrower the more.
    var detail: Int { (kind == nil ? 0 : 3) + (group == nil ? 0 : 1) + (by == nil ? 0 : 2) + (who == nil ? 0 : 1) + (under == nil ? 0 : 1) + (word == nil ? 0 : 1) }

    func fits(_ thing: FiledThing) -> Bool {
        (kind == nil || Self.isOne(kind, thing.kind)) && (group == nil || group == thing.group) && (who == nil || who == thing.who)
            && (by.map { Self.has(thing.by, $0) } ?? true) && (under.map { name in thing.under.contains { Self.isOne($0, name) } } ?? true)
            && (word.map(thing.words.contains) ?? true)
    }

    /// "T-Shirt from Abercrombie & Fitch", for the person to say yes or no to. OWNER REVIEW.
    func words(_ kinds: ThingKinds) -> String {
        var said = kind ?? group.flatMap { kinds.labels[$0] } ?? "Anything"
        switch who {
        case "men": said += " for men"
        case "women": said += " for women"
        case "kids": said += " for children"
        case "baby": said += " for babies"
        default: break
        }
        if let by { said += " from \(by)" }
        if let under { said += " about \u{201C}\(under)\u{201D}" }
        if let word { said += " with \u{201C}\(word)\u{201D} in the name" }
        return said
    }

    static func isOne(_ a: String?, _ b: String?) -> Bool {
        guard let a, let b else { return false }
        return a == b || ThingKinds.phrase(a) == ThingKinds.phrase(b)
    }
    static func has(_ names: [String], _ name: String) -> Bool {
        let key = ThingKinds.key(name)
        return names.contains { ThingKinds.isSame(ThingKinds.key($0), key) }
    }
}

nonisolated enum FilingPatterns {
    /// This many in a row, with nothing like them ever put elsewhere, before anything is offered.
    static let enough = 5
    /// The same after some went elsewhere: they may have changed their mind.
    static let enoughAfterOthers = 8
    /// As few as this already say what to suggest, whatever went before.
    static let hint = 2
    static let most = 300

    struct Found: Equatable, Sendable {
        var pattern: FilingPattern
        var place: String
        /// How many in a row.
        var run: Int
    }

    /// What `thing` shares with the last things put in one place. `placed`: newest last. Nil while they don't agree, or while there
    /// are fewer than `needed`.
    static func found(for thing: FiledThing, in placed: [PlacedThing], needed: Int = enough) -> Found? {
        guard !thing.isEmpty else { return nil }
        var best: Found?
        /// The run a pattern has, nil when it is mixed or wider than what it was learned from.
        func look(_ pattern: FilingPattern) {
            let alike = placed.reversed().filter { pattern.fits($0.thing) }
            guard let first = alike.first, !first.place.isEmpty else { return }
            let run = alike.prefix { $0.place == first.place }
            guard run.count >= needed, run.count == alike.count || needed < enough || run.count >= enoughAfterOthers else { return }
            /// All but one at most have it, so the pattern has to say it too.
            func shared(_ value: (FiledThing) -> String?) -> Bool {
                var counts: [String: Int] = [:]
                for one in run { if let value = value(one.thing) { counts[value, default: 0] += 1 } }
                return (counts.values.max() ?? 0) >= max(2, run.count - 1)
            }
            if pattern.kind == nil, shared({ $0.kind.map(ThingKinds.phrase) }) { return }
            if pattern.kind == nil, pattern.group == nil, shared(\.group) { return }
            if pattern.who == nil, shared(\.who) { return }
            if pattern.by == nil, run.prefix(2).flatMap(\.thing.by).contains(where: { name in
                run.count { FilingPattern.has($0.thing.by, name) } >= max(2, run.count - 1)
            }) { return }
            let found = Found(pattern: pattern, place: first.place, run: run.count)
            // The one most things showed, then the one that says more, but what it is before what it would be kept under. A word is the
            // last resort.
            func rank(_ one: Found) -> (Int, Int, Int, Int) {
                let pattern = one.pattern
                return (pattern.word == nil ? 1 : 0, one.run, pattern.under == nil || pattern.kind == nil && pattern.group == nil ? 1 : 0, pattern.detail)
            }
            if best.map({ rank(found) > rank($0) }) ?? true { best = found }
        }
        let kinds: [(String?, String?)] = [(thing.kind, nil), (nil, thing.group), (nil, nil)].filter { $0.0 != nil || $0.1 != nil || $0 == (nil, nil) }
        for (kind, group) in kinds {
            for by in [nil] + thing.by.map(Optional.some) {
                for who in thing.who == nil ? [nil] : [nil, thing.who] {
                    for under in [nil] + thing.under.map(Optional.some) {
                        let pattern = FilingPattern(kind: kind, group: group, by: by, who: who, under: under)
                        guard kind != nil || group != nil || by != nil || under != nil else { continue }
                        look(pattern)
                        if kind != nil || group != nil, under == nil {
                            for word in thing.words { var narrower = pattern; narrower.word = word; look(narrower) }
                        }
                    }
                }
            }
        }
        return best
    }

    /// Where a thing goes by itself: the narrowest pattern the person agreed to that fits it. Nil when none does, when two as
    /// narrow disagree, or when what else is known of the thing always went elsewhere.
    static func place(for thing: FiledThing, agreed: [AgreedPattern], placed: [PlacedThing]) -> AgreedPattern? {
        let fitting = agreed.filter { $0.pattern.fits(thing) }
        guard let detail = fitting.map(\.pattern.detail).max() else { return nil }
        let narrowest = fitting.filter { $0.pattern.detail == detail }
        guard let one = narrowest.first, narrowest.allSatisfy({ $0.place == one.place }) else { return nil }
        let pattern = one.pattern
        var others: [FilingPattern] = []
        if pattern.kind == nil, let kind = thing.kind { others.append(FilingPattern(kind: kind)) }
        if pattern.by == nil { others += thing.by.map { FilingPattern(by: $0) } }
        if pattern.who == nil, let who = thing.who { others.append(FilingPattern(group: thing.group, who: who)) }
        for other in others {
            let alike = placed.filter { other.fits($0.thing) }
            if alike.count >= hint, !alike.contains(where: { $0.place == one.place }) { return nil }
        }
        return one
    }
}

/// A pattern the person said yes to.
nonisolated struct AgreedPattern: Codable, Equatable, Identifiable, Sendable {
    var id: String
    var pattern: FilingPattern
    var place: String
    /// The list was already shared then: only so may anything be put on a shared one by itself.
    var shared: Bool
}

/// One the person said "Not Now" to, and how many it had then.
nonisolated struct RefusedPattern: Codable, Equatable, Sendable {
    var pattern: FilingPattern
    var place: String
    var run: Int
}
