//
//  UtilitiesListPurpose.swift
//  Clearlist
//
//  What each of a person's lists is for, worked out on the device from its name, a purpose they may write, what is in it and
//  what they chose it for; and which lists a capture of any kind fits (ClearList V2 A12). No name of a list or kind of thing is
//  written here: a list wins by its contents and past choices. Nothing is sent anywhere. Pure. Android: `core/features-logic`
//  `ListPurpose.kt`, the same answers on ClearlistTests/ListPurposeVectors.json.
//
//  How to call it:
//    ListPurpose.profile(…)            one list's profile. Keep it on the device; make it again when the list is renamed, its
//                                      purpose or items change, and drop it when the list goes. Leave out locked items
//    CaptureMeaning(facts, title:)     what the reading understood
//    DestinationSuggest.suggest(…)     with `capture` set: where to save it, best first, with the reason and what was checked
//    MeaningLearning.record / undo / correct    after the person chooses, takes it back or moves it; keep the state per account
//    RelatedCluster.find(…)            kept items that may deserve a list of their own: one suggestion, or none
//  Cost, for L lists, I items and a capture of T words: profiles O(words in I), made once and then one list at a time; each
//  suggestion O(L × 80 + T), since a profile has at most `maxTerms` words and its name and purpose; clusters O(words in I).
//

import Foundation

/// An item as far as filing cares.
nonisolated struct PurposeItem: Codable, Equatable, Sendable {
    var title: String
    var type: String?
    var concepts: [String]?
    /// The person chose this list for it, not only typed it there.
    var chosen: Bool?
}

/// What one list is about. Bounded, and only for this device.
nonisolated struct ListProfile: Codable, Equatable, Sendable {
    nonisolated struct Term: Codable, Equatable, Sendable {
        var word: String
        /// How many items have it, and how many of those the person chose the list for.
        var items: Int
        var chosen: Int
    }

    /// The list's id, as in `DestinationContainer`.
    var id: String
    var name: [String]
    var purpose: [String]
    /// The words most items share first, at most `ListPurpose.maxTerms`.
    var terms: [Term]
}

/// What was understood of a capture. Each part is judged by itself and never averaged with another.
nonisolated struct CaptureMeaning: Codable, Equatable, Sendable {
    var title: String?
    var type: String?
    var concepts: [String]
    /// The strongest way any of its details is known: a `Basis` word.
    var evidence: String
    /// It is booked, not only of interest: then a date in it belongs in the calendar.
    var confirmed: Bool

    init(title: String? = nil, type: String? = nil, concepts: [String] = [], evidence: String = "guessed", confirmed: Bool = false) {
        (self.title, self.type, self.concepts, self.evidence, self.confirmed) = (title, type, concepts, evidence, confirmed)
    }

    init(_ facts: ItemFacts, title: String?) {
        let known = facts.fields.map(\.basis) + facts.dates.map(\.basis) + facts.places.filter { $0.role != .taken }.map(\.basis)
        let best = known.compactMap { $0 }.max { $0.strength < $1.strength } ?? .guessed
        self.init(title: title, type: facts.type, concepts: facts.concepts, evidence: best.rawValue,
                  confirmed: facts.status?.value == .confirmed && facts.status?.basis?.isFirm ?? false)
    }

    /// What it is was said in enough words to go on.
    var isClear: Bool { !ListPurpose.words(type).isEmpty && concepts.count >= 2 }
}

/// Where things like this go, as the person wrote it or accepted it.
nonisolated struct FilingRule: Codable, Equatable, Sendable {
    /// written or accepted.
    var origin: String
    /// Every one of these that is there must hold; a rule with none never does.
    var type: String?
    var concepts: [String]?
    var sender: String?
    var target: Destination
    /// "YYYY-MM-DD", the last day it holds.
    var until: String?
}

/// Everything filing by meaning goes on, beside what `DestinationInput` has.
nonisolated struct CaptureContext: Codable, Equatable, Sendable {
    var meaning: CaptureMeaning
    /// The list or trip the person was in when they began.
    var startedIn: Destination?
    var rules: [FilingRule]?
    /// Where something it certainly belongs with is: the same booking reference, not a likeness.
    var related: Destination?
    var profiles: [ListProfile]?
    var account: String?
    var learned: MeaningLearningState?
}

/// Why the first suggestion may or may not be chosen for the person. Each is its own question.
nonisolated struct DestinationCheck: Codable, Equatable, Sendable {
    /// clear or thin.
    var understanding: String
    /// The meaning's `evidence`.
    var evidence: String
    /// started, rule, related, learned, strong, close (another fits as well), weak or none.
    var match: String
    /// none, shared (others would see it), or gone (where it was started, or a rule's own place, can't take it now).
    var risk: String
}

nonisolated enum ListPurpose {
    static let maxTerms = 64
    static let maxItems = 500

    /// `items` with the newest first: only `maxItems` are read.
    static func profile(id: String, name: String, purpose: String? = nil, items: [PurposeItem]) -> ListProfile {
        var counts: [String: (items: Int, chosen: Int)] = [:]
        for item in items.prefix(maxItems) {
            var seen = Set(words(item.title) + words(item.type))
            for concept in (item.concepts ?? []).prefix(ItemFacts.maxConcepts) { seen.formUnion(words(concept)) }
            for word in seen {
                counts[word, default: (0, 0)].items += 1
                if item.chosen == true { counts[word]!.chosen += 1 }
            }
        }
        let terms = counts.map { ListProfile.Term(word: $0.key, items: $0.value.items, chosen: $0.value.chosen) }.sorted { a, b in
            if a.chosen != b.chosen { return a.chosen > b.chosen }
            if a.items != b.items { return a.items > b.items }
            return a.word.utf8.lexicographicallyPrecedes(b.word.utf8)
        }
        return ListProfile(id: id, name: words(name), purpose: words(purpose), terms: Array(terms.prefix(maxTerms)))
    }

    /// How a list fits a capture.
    nonisolated struct Match: Codable, Equatable, Sendable {
        var id: String
        /// Two different words of what it is, or one that at least three of the list's items or two of the person's choices
        /// have. A word that more than a third of the lists have says nothing about one of them.
        var strong: Bool
        /// Only for putting lists in order.
        var score: Int
        /// What it rests on most: chosen, contents, purpose or name.
        var from: String
        /// How many of the list's items share the word it rests on most.
        var items: Int
        /// The capture's own words that fit, best first, at most three.
        var words: [String]
    }

    /// The lists that share a word with what the capture is, best first.
    static func rank(_ meaning: CaptureMeaning, _ profiles: [ListProfile]) -> [Match] {
        // Each word of the capture, with the phrase it is from. What it is says more than what it is called.
        var asked: [String: (phrase: String, order: Int, isMeaning: Bool)] = [:]
        for phrase in meaning.concepts + [meaning.type].compactMap({ $0 }) {
            for word in words(phrase) where asked[word] == nil { asked[word] = (phrase, asked.count, true) }
        }
        for word in words(meaning.title) where asked[word] == nil { asked[word] = (word, asked.count, false) }
        guard !asked.isEmpty else { return [] }

        struct Hit { var word: String; var from: String; var strength: Int; var items: Int; var chosen: Int }
        var found: [(id: String, hits: [Hit])] = []
        var spread: [String: Int] = [:]
        for profile in profiles {
            var hits: [String: Hit] = [:]
            func add(_ hit: Hit) {
                guard asked[hit.word] != nil else { return }
                if let old = hits[hit.word], old.strength >= hit.strength { return }
                hits[hit.word] = hit
            }
            for term in profile.terms where asked[term.word] != nil {
                let byChoice = min(term.chosen, 3) * 2, byContents = min(term.items, 3)
                add(Hit(word: term.word, from: byChoice >= byContents && term.chosen > 0 ? "chosen" : "contents",
                        strength: max(byChoice, byContents), items: term.items, chosen: term.chosen))
            }
            for word in profile.purpose { add(Hit(word: word, from: "purpose", strength: 4, items: hits[word]?.items ?? 0, chosen: hits[word]?.chosen ?? 0)) }
            for word in profile.name { add(Hit(word: word, from: "name", strength: 2, items: hits[word]?.items ?? 0, chosen: hits[word]?.chosen ?? 0)) }
            guard !hits.isEmpty else { continue }
            hits.keys.forEach { spread[$0, default: 0] += 1 }
            found.append((profile.id, Array(hits.values)))
        }

        let count = profiles.count
        func isCommon(_ word: String) -> Bool { count >= 6 && spread[word]! * 3 > count }
        func weight(_ hit: Hit) -> Int {
            let rare = Int.bitWidth - (count / spread[hit.word]!).leadingZeroBitCount
            return hit.strength * rare * (asked[hit.word]!.isMeaning ? 2 : 1)
        }
        return found.compactMap { id, hits -> Match? in
            let ranked = hits.sorted { a, b in
                let (x, y) = (weight(a), weight(b))
                return x != y ? x > y : asked[a.word]!.order < asked[b.word]!.order
            }
            let telling = ranked.filter { asked[$0.word]!.isMeaning && !isCommon($0.word) }
            guard let best = telling.first ?? ranked.first else { return nil }
            var phrases: [String] = []
            for hit in ranked where phrases.count < 3 {
                let phrase = asked[hit.word]!.phrase
                if !phrases.contains(where: { ItemFacts.plain($0) == ItemFacts.plain(phrase) }) { phrases.append(phrase) }
            }
            return Match(id: id, strong: telling.count >= 2 || telling.contains { $0.items >= 3 || $0.chosen >= 2 },
                         score: ranked.reduce(0) { $0 + weight($1) }, from: best.from, items: best.items, words: phrases)
        }.sorted { a, b in
            if a.strong != b.strong { return a.strong }
            if a.score != b.score { return a.score > b.score }
            return a.id.utf8.lexicographicallyPrecedes(b.id.utf8)
        }
    }

    /// The second fits about as well as the first: neither may be chosen for the person.
    static func isClose(_ first: Match, _ second: Match) -> Bool { first.strong == second.strong && second.score * 3 > first.score * 2 }

    /// The words worth comparing, each once, in order: plain, without English plurals, short words or bare numbers. A script
    /// with no spaces is cut into pairs, so a shared part of a word is found.
    static func words(_ text: String?) -> [String] {
        var seen: Set<String> = []
        let all = DestinationSuggest.words(text).filter { !DestinationSuggest.filler.contains($0) }.flatMap(pieces)
        return all.filter { word in
            let scalars = word.unicodeScalars
            // "TV" alone is a word worth having; "de" among others isn't.
            guard scalars.count >= (all.count > 1 && scalars.allSatisfy(\.isASCII) ? 3 : 2), !scalars.allSatisfy(isNumber)
            else { return false }
            return seen.insert(word).inserted
        }
    }

    private static func pieces(_ word: String) -> [String] {
        let scalars = Array(word.unicodeScalars)
        guard scalars.count > 2, scalars.contains(where: isUnspaced) else { return [word] }
        return (0..<(scalars.count - 1)).map { i in
            var pair = String.UnicodeScalarView()
            pair.append(contentsOf: scalars[i...(i + 1)])
            return String(pair)
        }
    }

    private static func isNumber(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.properties.generalCategory {
        case .decimalNumber, .letterNumber, .otherNumber: true
        default: false
        }
    }

    /// Kana, Han, Thai, Lao, Burmese and Khmer.
    private static func isUnspaced(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.value {
        case 0x3040...0x30FF, 0x3400...0x4DBF, 0x4E00...0x9FFF, 0x20000...0x3FFFF, 0x0E00...0x0EFF, 0x1000...0x109F, 0x1780...0x17FF: true
        default: false
        }
    }
}

// MARK: - What the person usually does with things of a kind nobody listed

/// `DestinationLearningState` for one account. Another account's is never read.
nonisolated struct MeaningLearningState: Codable, Equatable, Sendable {
    var account: String
    var state = DestinationLearningState()
}

/// The same learner as `DestinationLearning` (three in a row, forgotten after 180 days, stopped by an undo), under what the
/// thing is: its type, and each of its first concepts. One concept alone is too wide to go on.
nonisolated enum MeaningLearning {
    static let maxConcepts = 6
    static let maxEntries = 300

    static func keys(_ meaning: CaptureMeaning) -> [String] {
        var seen: Set<String> = []
        let concepts = meaning.concepts.map { ListPurpose.words($0).joined(separator: " ") }.filter { !$0.isEmpty && seen.insert($0).inserted }
        let type = ListPurpose.words(meaning.type).joined(separator: " ")
        return (type.isEmpty ? [] : ["what:\(type)"]) + concepts.prefix(maxConcepts).map { "concept:\($0)" }
    }

    static func record(_ state: MeaningLearningState?, account: String, _ meaning: CaptureMeaning, choice: Destination,
                       today: Int) -> MeaningLearningState {
        MeaningLearningState(account: account, state: DestinationLearning.record(
            own(state, account), keys: keys(meaning), choice: choice, today: today, maxEntries: maxEntries))
    }

    static func undo(_ state: MeaningLearningState?, account: String, _ meaning: CaptureMeaning, choice: Destination) -> MeaningLearningState {
        MeaningLearningState(account: account, state: DestinationLearning.undo(own(state, account), keys: keys(meaning), choice: choice))
    }

    static func correct(_ state: MeaningLearningState?, account: String, _ meaning: CaptureMeaning, from: Destination, to: Destination,
                        today: Int) -> MeaningLearningState {
        record(undo(state, account: account, meaning, choice: from), account: account, meaning, choice: to, today: today)
    }

    /// Where things like this have gone: one rule, none, or several that disagree. The rules to list, reset and prune are
    /// `DestinationLearning`'s, on `state`.
    static func rules(_ state: MeaningLearningState?, account: String?, _ meaning: CaptureMeaning, today: Int) -> [DestinationRule] {
        guard let account else { return [] }
        let own = own(state, account)
        let found = keys(meaning).compactMap { DestinationLearning.rule(own, key: $0, today: today) }
        var out: [DestinationRule] = []
        for rule in found where !out.contains(where: { $0.choice == rule.choice }) {
            let same = found.filter { $0.choice == rule.choice }
            if same.count >= 2 || rule.by == "what" { out.append(rule) }
        }
        return out
    }

    private static func own(_ state: MeaningLearningState?, _ account: String) -> DestinationLearningState {
        guard let state, state.account == account else { return DestinationLearningState() }
        return state.state
    }
}

// MARK: - A list that isn't there yet

/// One item kept with no list of its own.
nonisolated struct KeptItem: Codable, Equatable, Sendable {
    var id: String
    var title: String
    var type: String?
    var concepts: [String]
    /// The person said what it is, or accepted it. Others don't count.
    var confirmed: Bool
}

nonisolated enum RelatedCluster {
    static let least = 3
    static let most = 12

    nonisolated struct Suggestion: Codable, Equatable, Sendable {
        /// Remember it when the person says no: it isn't offered again.
        var key: String
        /// What the first of them have in common, in the items' own words: the reason, and a start for the list's name.
        var shared: String
        /// In the order given.
        var items: [String]
    }

    /// The largest group: items that share a concept, and those one step away that share another with at least half of them.
    /// Nothing when a list the person has already fits what they share.
    static func find(_ kept: [KeptItem], profiles: [ListProfile] = [], dismissed: [String] = []) -> Suggestion? {
        var seen: Set<String> = []
        let items = kept.filter { $0.confirmed && !$0.id.isEmpty && seen.insert($0.id).inserted }
        guard items.count >= least else { return nil }
        var phrases: [String: String] = [:]
        var holders: [String: [Int]] = [:]
        var words: [[String]] = []
        for (index, item) in items.enumerated() {
            var mine: [String] = []
            for phrase in item.concepts.prefix(ItemFacts.maxConcepts) {
                let word = ListPurpose.words(phrase).joined(separator: " ")
                guard !word.isEmpty, !mine.contains(word) else { continue }
                mine.append(word)
                holders[word, default: []].append(index)
                if phrases[word] == nil { phrases[word] = phrase }
            }
            words.append(mine)
        }
        // With many items, what most of them share isn't what brings a few together.
        func isTelling(_ word: String) -> Bool { items.count < 4 * least || holders[word]!.count * 3 <= items.count }
        let no = Set(dismissed)
        let refused = Set(words.indices.filter { index in words[index].contains(where: no.contains) })
        let seeds = holders.filter { $0.value.count >= 2 && isTelling($0.key) && !no.contains($0.key) }
            .sorted { a, b in
                a.value.count != b.value.count ? a.value.count > b.value.count : a.key.utf8.lexicographicallyPrecedes(b.key.utf8)
            }
        var best: (key: String, members: [Int])?
        for (key, core) in seeds.prefix(50) {
            var links: [Int: Set<Int>] = [:]
            let inCore = Set(core)
            for member in core.prefix(most) {
                for word in words[member] where word != key && isTelling(word) {
                    for other in holders[word]! where !inCore.contains(other) { links[other, default: []].insert(member) }
                }
            }
            let joined = links.filter { $0.value.count * 2 >= min(core.count, most) }.map(\.key)
            let members = (core + joined.sorted()).prefix(most).sorted()
            guard members.count >= least, members.count > best?.members.count ?? 0,
                  // The same things under another word: that was a no already.
                  members.filter(refused.contains).count * 2 < members.count else { continue }
            let meaning = CaptureMeaning(concepts: [phrases[key]!])
            if ListPurpose.rank(meaning, profiles).first?.strong == true { continue }
            best = (key, members)
        }
        return best.map { Suggestion(key: $0.key, shared: phrases[$0.key]!, items: $0.members.map { items[$0].id }) }
    }
}
