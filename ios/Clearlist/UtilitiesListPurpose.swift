//
//  UtilitiesListPurpose.swift
//  Clearlist
//
//  What each of a person's lists is for, worked out on the device from its name, a purpose they may write, what is in it and
//  what they chose it for, and, if they turned it on, what a reading of the list itself said (`ListAbout`); and which lists a
//  capture of any kind fits (ClearList V2 A12). No name of a list or kind of thing is written here: a list wins by its purpose,
//  name, contents and past choices. Nothing is sent anywhere. Pure. Android: `core/features-logic` `ListPurpose.kt`, the same
//  answers on ClearlistTests/ListPurposeVectors.json.
//
//  How to call it:
//    ListPurpose.profile(…)            one list's profile. Keep it on the device; make it again when the list is renamed, its
//                                      purpose, kind or items change, and drop it when the list goes. Leave out locked items.
//                                      `kindWords` is the list's `type.everydayWords`
//    CaptureMeaning(facts, title:, belongs:)    what the reading understood; `belongs` is beside the facts and isn't saved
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
    /// What the reading said a person would keep it under, when they chose this list for it. Kept on this device only, with the
    /// list's profile: it is how a list with a name of its own ("Quacks") comes to be known for what goes in it.
    var belongs: [String]? = nil
    /// `chosen`: how many things the person has placed since, in any list. 0 is their latest choice.
    var since: Int? = nil
}

/// What one list is about. Bounded, and only for this device.
nonisolated struct ListProfile: Codable, Equatable, Sendable {
    nonisolated struct Term: Codable, Equatable, Sendable {
        var word: String
        /// How many items have it, and how many of those the person chose the list for.
        var items: Int
        var chosen: Int
        /// How many things the person chose the list for were to be kept under it, by the reading: a word no item has in it, so it
        /// brings the list up and is never what the person "usually does". Absent: none.
        var kept: Int?
    }

    /// One thing the person placed here, as the words a new one is compared by.
    nonisolated struct Placed: Codable, Equatable, Sendable {
        var type: [String]
        var concepts: [[String]]
        var belongs: [String]
        /// `PurposeItem.since`.
        var since: Int
    }

    /// The list's id, as in `DestinationContainer`.
    var id: String
    var name: [String]
    var purpose: [String]
    /// The everyday words of its built-in kind.
    var kind: [String]
    /// The name and the purpose with their small words, for a phrase that is made of nothing else ("days out").
    var said: [String]
    /// The words most items share first, at most `ListPurpose.maxTerms`.
    var terms: [Term]
    /// What a reading of the list itself said it is for, if the person let it be read (`ListAbout`). Absent: not read.
    var about: [String]? = nil
    /// The last things the person placed here, the newest first, at most `Habit.maxPlaced`. Absent: none, or it isn't known in what order.
    var placed: [Placed]? = nil
}

/// What was understood of a capture. Each part is judged by itself and never averaged with another.
nonisolated struct CaptureMeaning: Codable, Equatable, Sendable {
    var title: String?
    var type: String?
    var concepts: [String]
    /// What a person would keep it under, likeliest first, in the phone's language (`subjects[].belongs`, API_CONTRACT §19.4).
    var belongs: [String]?
    /// The strongest way any of its details is known: a `Basis` word.
    var evidence: String
    /// It is booked, not only of interest: then a date in it belongs in the calendar.
    var confirmed: Bool

    init(title: String? = nil, type: String? = nil, concepts: [String] = [], belongs: [String]? = nil, evidence: String = "guessed",
         confirmed: Bool = false) {
        (self.title, self.type, self.concepts, self.belongs) = (title, type, concepts, belongs)
        (self.evidence, self.confirmed) = (evidence, confirmed)
    }

    init(_ facts: ItemFacts, title: String?, belongs: [String]? = nil) {
        let known = facts.fields.map(\.basis) + facts.dates.map(\.basis) + facts.places.filter { $0.role != .taken }.map(\.basis)
        let best = known.compactMap { $0 }.max { $0.strength < $1.strength } ?? .guessed
        self.init(title: title, type: facts.type, concepts: facts.concepts, belongs: belongs, evidence: best.rawValue,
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
    static let maxBelongs = 6

    /// `items` with the newest first: only `maxItems` are read.
    static func profile(id: String, name: String, purpose: String? = nil, kindWords: String = "", items: [PurposeItem],
                        about: [String]? = nil) -> ListProfile {
        var counts: [String: (items: Int, chosen: Int, kept: Int)] = [:]
        for item in items.prefix(maxItems) {
            var seen = Set(words(item.title) + words(item.type))
            for concept in (item.concepts ?? []).prefix(ItemFacts.maxConcepts) { seen.formUnion(words(concept)) }
            for word in seen {
                counts[word, default: (0, 0, 0)].items += 1
                if item.chosen == true { counts[word]!.chosen += 1 }
            }
            guard item.chosen == true else { continue }
            var under: Set<String> = []
            for name in (item.belongs ?? []).prefix(maxBelongs) { under.formUnion(words(name)) }
            for word in under { counts[word, default: (0, 0, 0)].kept += 1 }
        }
        let terms = counts.map { ListProfile.Term(word: $0.key, items: $0.value.items, chosen: $0.value.chosen, kept: $0.value.kept > 0 ? $0.value.kept : nil) }
            .sorted { a, b in
                let (x, y) = (max(a.chosen, a.kept ?? 0), max(b.chosen, b.kept ?? 0))
                if x != y { return x > y }
                if a.items != b.items { return a.items > b.items }
                return a.word.utf8.lexicographicallyPrecedes(b.word.utf8)
            }
        return ListProfile(id: id, name: words(name), purpose: words(purpose), kind: words(kindWords),
                           said: [name, purpose].map(whole), terms: Array(terms.prefix(maxTerms)),
                           about: about.map { Array($0.prefix(maxBelongs)) }, placed: Habit.placed(items.prefix(maxItems)))
    }

    /// How a list fits a capture.
    nonisolated struct Match: Codable, Equatable, Sendable {
        var id: String
        /// Enough to be chosen for the person when nothing else comes near: a word that at least three of the list's items have,
        /// or two words that fit, one of them in this list's name or purpose and no other's.
        var strong: Bool
        /// Only for putting lists in order.
        var score: Int
        /// What it rests on most: chosen, contents, purpose, name, kind or about.
        var from: String
        /// How many of the list's items share the word it rests on most.
        var items: Int
        /// The capture's own words that fit, best first, at most three.
        var words: [String]
    }

    /// The lists that fit what the capture is, best first. A list is left out when all it shares is a word of one of its items,
    /// part of a longer phrase, or words that more than a third of the lists have; and when another fits far better.
    static func rank(_ meaning: CaptureMeaning, _ profiles: [ListProfile]) -> [Match] {
        // Each word of the capture, by its form, with the phrase it is from. What a person would keep it under says most,
        // likeliest first, then what it is, then what it is called; and a word alone says more than one of several: "food" isn't
        // "food processor".
        var phrases: [(key: String, phrase: String, order: Int, worth: Int)] = []
        var asked: [String: (phrase: String, word: String, order: Int, worth: Int, said: Int)] = [:]
        func ask(_ phrase: String, _ worth: Int, _ said: Int) {
            let isTitle = said == 2
            let all = words(phrase).filter { !vague.contains($0) }
            // Two pairs of a script with no spaces make a word.
            let isPairs = all.contains { $0.unicodeScalars.count == 2 && $0.unicodeScalars.contains(where: isUnspaced) }
            let count = isPairs ? min(all.count, 2) : all.count
            for word in all {
                let key = form(word), worth = worth / count
                guard let old = asked[key] else { asked[key] = (isTitle ? word : phrase, word, asked.count, worth, said); continue }
                // What it is and what to keep it under agree.
                if old.said != said { asked[key] = (old.phrase, old.word, old.order, old.worth + worth, said) }
                else if old.worth < worth { asked[key] = (isTitle ? word : phrase, word, old.order, worth, said) }
            }
        }
        /// The words of what it would be kept under: only these, in a list's own name or purpose, may decide for the person.
        var kept: Set<String> = []
        for (index, phrase) in (meaning.belongs ?? []).prefix(maxBelongs).enumerated() {
            words(phrase).forEach { kept.insert(form($0)) }
            let worth = index < 2 ? 48 : 36, key = whole(phrase)
            // "Things to do" has no word that tells anything, but a list called so is the one.
            let isSmall = words(phrase).allSatisfy { vague.contains($0) || wide.contains($0) }
            if isSmall, key.contains(" "), !phrases.contains(where: { $0.key == key }) {
                kept.insert(key)
                phrases.append((key, phrase, index - maxBelongs, worth))
            }
            ask(phrase, worth, 0)
        }
        // When no list has a word of that, or the server doesn't say it, what it is has to do.
        let isHeard = profiles.contains { profile in
            (profile.name + profile.purpose + profile.kind + profile.terms.map(\.word)).contains { !wide.contains($0) && asked[form($0)] != nil }
        }
        let known = isHeard ? 24 : 36
        (meaning.concepts + [meaning.type].compactMap { $0 }).forEach { ask($0, known, 1) }
        meaning.title.map { ask($0, 12, 2) }
        guard !asked.isEmpty || !phrases.isEmpty else { return [] }

        /// `said`: the person's own words for the list have it, its name or its purpose, whatever else does.
        struct Hit { var form: String; var from: String; var strength: Int; var items: Int; var chosen: Int; var said = false }
        /// `read`: what only the reading of the list itself has.
        var found: [(id: String, hits: [Hit], read: [Hit])] = []
        /// The words of `kept` that something the person filed in the list has, or was to be kept under.
        func learned(_ profile: ListProfile, _ kept: Set<String>) -> Set<String> {
            Set(profile.terms.compactMap { term in
                guard term.chosen > 0 || (term.kept ?? 0) > 0 else { return nil }
                let key = form(term.word)
                return kept.contains(key) ? key : nil
            })
        }
        /// How many lists the person has filed something under each of those words in.
        var taught: [String: Int] = [:]
        if !kept.isEmpty {
            for profile in profiles { learned(profile, kept).forEach { taught[$0, default: 0] += 1 } }
        }
        var spread: [String: Int] = [:]
        /// The same with what the lists were read to be for.
        var spreadRead: [String: Int] = [:]
        /// How many lists have each word in their own name or purpose.
        var owned: [String: Int] = [:]
        for profile in profiles {
            var hits: [String: Hit] = [:]
            func add(_ word: String, _ from: String, _ strength: Int, items: Int? = nil, chosen: Int? = nil, isWhole: Bool = false) {
                let key = form(word)
                guard let known = asked[key] else { return }
                let old = hits[key]
                let said = old?.said == true || from == "name" || from == "purpose"
                // The same word says a little more than another form of it, and a word used for everything says little.
                let strength = strength * (known.word == word ? 12 : 9) / (wide.contains(word) && !isWhole ? 3 : 1)
                if let old, old.strength >= strength { hits[key]!.said = said; return }
                hits[key] = Hit(form: key, from: from, strength: strength, items: items ?? old?.items ?? 0,
                                chosen: chosen ?? old?.chosen ?? 0, said: said)
            }
            for term in profile.terms {
                let times = max(term.chosen, term.kept ?? 0)
                let byChoice = times > 0 ? min(times, 3) * 2 + 2 : 0, byContents = term.items > 0 ? min(term.items, 3) + 1 : 0
                add(term.word, byChoice >= byContents ? "chosen" : "contents", max(byChoice, byContents), items: term.items,
                    chosen: term.chosen)
            }
            profile.kind.forEach { add($0, "kind", 3) }
            let isWhole = profile.name.allSatisfy { asked[form($0)] != nil }
            // The reading would keep it under all the person called the list, or all they said it is for: it names the list,
            // which says more than a word another list picked up from what was filed there.
            // Not when the person files things of that word somewhere else: then what they do says more.
            func isNamed(_ said: [String]) -> Bool {
                let all = said.filter { !vague.contains($0) }.map(form)
                guard !all.isEmpty, all.allSatisfy(kept.contains) else { return false }
                let mine = learned(profile, kept)
                return all.allSatisfy { taught[$0, default: 0] == (mine.contains($0) ? 1 : 0) }
            }
            let nameStrength = isNamed(profile.name) ? 10 : 5, purposeStrength = isNamed(profile.purpose) ? 12 : 6
            profile.name.forEach { add($0, "name", nameStrength, isWhole: isWhole) }
            profile.purpose.forEach { add($0, "purpose", purposeStrength) }
            for phrase in phrases {
                for (text, (from, strength)) in zip(profile.said, [("name", 5), ("purpose", 6)])
                where " \(text) ".contains(" \(phrase.key) ") {
                    hits[phrase.key] = Hit(form: phrase.key, from: from, strength: strength * 12, items: 0, chosen: 0, said: true)
                }
            }
            // What a reading of the list said it is for, where nothing the person has or did says it. A word they file under
            // somewhere else, and not here, counts for nothing: they have shown where it goes.
            var read: [String: Hit] = [:]
            if let about = profile.about {
                let mine = learned(profile, kept)
                for phrase in about {
                    let all = words(phrase).filter { !vague.contains($0) }
                    let isAll = all.allSatisfy { asked[form($0)] != nil }
                    for word in all {
                        let key = form(word)
                        guard let known = asked[key], hits[key] == nil, kept.contains(key),
                              taught[key, default: 0] == 0 || mine.contains(key) else { continue }
                        // Half as much for a part of a phrase, and little for a word people use of everything, unless it is all.
                        let strength = told * (known.word == word ? 12 : 9) / (isAll ? 1 : 2) / (wide.contains(word) && all.count > 1 ? 3 : 1)
                        if read[key].map({ $0.strength < strength }) ?? true {
                            read[key] = Hit(form: key, from: "about", strength: strength, items: 0, chosen: 0)
                        }
                    }
                    let text = whole(phrase)
                    for phrase in phrases where hits[phrase.key] == nil && " \(text) ".contains(" \(phrase.key) ") {
                        read[phrase.key] = Hit(form: phrase.key, from: "about", strength: told * 12, items: 0, chosen: 0)
                    }
                }
            }
            guard !hits.isEmpty || !read.isEmpty else { continue }
            for key in Set(hits.keys).union(read.keys) { spreadRead[key, default: 0] += 1 }
            for (key, hit) in hits {
                spread[key, default: 0] += 1
                if hit.said { owned[key, default: 0] += 1 }
            }
            found.append((profile.id, Array(hits.values), Array(read.values)))
        }

        for phrase in phrases { asked[phrase.key] = (phrase.phrase, phrase.phrase, phrase.order, phrase.worth, 0) }
        let count = profiles.count
        /// How many lists have it: what the lists were read to be for counts only against itself.
        func among(_ hit: Hit) -> Int { (hit.from == "about" ? spreadRead : spread)[hit.form]! }
        func isCommon(_ hit: Hit) -> Bool { count >= 6 && among(hit) * 3 > count }
        func fit(_ hit: Hit) -> Int { hit.strength * asked[hit.form]!.worth }
        func weight(_ hit: Hit) -> Int { fit(hit) * (Int.bitWidth - (count / among(hit)).leadingZeroBitCount) }
        func total(_ hits: [Hit], _ value: (Hit) -> Int) -> Int { hits.reduce(0) { $0 + value($1) } }
        /// `own`: its score without the reading of the list, 0 when that isn't enough to offer it. `isSettled`: the list may be
        /// chosen, or the person has filed something under one of these words in it.
        var ranked = found.compactMap { id, hits, read -> (match: Match, own: Int, isSettled: Bool)? in
            let ranked = (hits + read).sorted { a, b in
                let (x, y) = (weight(a), weight(b))
                return x != y ? x > y : asked[a.form]!.order < asked[b.form]!.order
            }
            let telling = ranked.filter { !isCommon($0) }, own = telling.filter { $0.from != "about" }
            let isOffered = total(own, fit) >= floor
            guard let best = isOffered ? own.first : telling.first, total(telling, fit) >= floor else { return nil }
            var fitting: [String] = []
            for hit in ranked where fitting.count < 3 {
                let phrase = asked[hit.form]!.phrase
                if !fitting.contains(where: { ItemFacts.plain($0) == ItemFacts.plain(phrase) }) { fitting.append(phrase) }
            }
            // A kind of list is shared by many of them: it helps a list along and never decides. Nor does a reading of the list.
            let sure = own.filter { $0.from != "kind" }
            // What may be chosen for the person rests on a word that three of the list's items have, or on two words, one of
            // them in the person's own words for this list and no other, where the reading says to keep the thing under that
            // (with no such words from the reading, what it is has to do). One thing filed there before brings the list up and
            // never decides, nor does a word people use of everything.
            let narrow = sure.filter { !wide.contains(asked[$0.form]!.word) }
            let isUsual = narrow.contains { $0.items >= 3 }
            let isOwn = narrow.contains { $0.said && owned[$0.form] == 1 && (kept.isEmpty || kept.contains($0.form)) }
            let strong = (isUsual || sure.count >= 2 && isOwn) && total(sure, fit) >= firm
            return (Match(id: id, strong: strong, score: total(ranked, weight), from: best.from, items: best.items, words: fitting),
                    isOffered ? total(hits, weight) : 0,
                    strong || isOffered && own.contains { $0.from == "chosen" && kept.contains($0.form) })
        }
        // A reading of the lists orders only those that nothing better speaks for, and takes away nothing offered without it.
        let settled = ranked.filter(\.isSettled).map(\.own).max(), first = ranked.map(\.own).max() ?? 0
        for index in ranked.indices where ranked[index].match.score > ranked[index].own {
            let (own, isSettled) = (ranked[index].own, ranked[index].isSettled)
            ranked[index].match.score = isSettled ? own : max(own, min(ranked[index].match.score, settled.map { $0 - 1 } ?? .max))
        }
        ranked.sort { a, b in
            if a.match.score != b.match.score { return a.match.score > b.match.score }
            return a.match.id.utf8.lexicographicallyPrecedes(b.match.id.utf8)
        }
        return ranked.filter { $0.match.score * 4 >= ranked[0].match.score || $0.own > 0 && $0.own * 4 >= first }.map(\.match)
    }

    /// The least worth offering, and the least that may be chosen for the person, as a word's strength in the list times its worth
    /// in the capture: one item with one of the likeliest words is not enough, two are.
    private static let floor = 1200, firm = 1600

    /// How much a word of the reading of a list says: less than the person's own name for it (5) or purpose (6).
    private static let told = 4

    /// The second fits about as well as the first: neither may be chosen for the person.
    static func isClose(_ first: Match, _ second: Match) -> Bool { second.score * 2 > first.score }

    /// The second list fits by what the person themselves called it or said it is for, on two of the capture's phrases: it
    /// is a place for this too, however much better the first fits, so the person says which.
    static func fitsToo(_ second: Match) -> Bool { (second.from == "purpose" || second.from == "name") && second.words.count >= 2 }

    /// Whether another list may be meant as well as the first. One brought up by a reading of the lists can only add a doubt:
    /// it never hides the one that raised it before.
    static func isDoubted(_ ranked: [Match]) -> Bool {
        guard ranked.count > 1 else { return false }
        return isClose(ranked[0], ranked[1]) || ranked.dropFirst().first { $0.from != "about" }.map(fitsToo) ?? false
    }

    private static func whole(_ text: String?) -> String { DestinationSuggest.words(text).joined(separator: " ") }

    /// Words that say nothing of what a list is for. English, the app's own language; in another the lists' own spread tells.
    static let vague: Set<String> = [
        "thing", "stuff", "item", "idea", "every", "everything", "anything", "something", "other", "with", "from", "that", "thi", "this",
        "these", "those", "when", "there", "what", "where", "which", "who", "how", "about", "into", "out", "off", "over", "after", "before",
        "not", "all", "any", "some", "more", "per", "are", "was", "will", "can", "might", "you", "your", "her", "his", "their", "its",
        "need", "want", "have", "get", "got", "make", "take", "use", "find", "see", "look", "add", "buy", "check", "keep", "put",
    ]

    /// Words people use of everything: they say a third of what another word does, unless they are a list's whole name.
    static let wide: Set<String> = [
        "time", "year", "month", "week", "weekend", "today", "day", "night", "morning", "evening", "hour", "minute", "way", "part", "place",
        "point", "number", "group", "kind", "type", "side", "line", "end", "level", "name", "word", "area", "room", "home", "house",
        "work", "job", "service", "order", "booking", "ticket", "table", "note", "card", "set", "size", "colour", "color", "people",
        "person", "family", "friend", "old", "new", "good", "big", "small", "little", "long", "great", "last", "first", "next", "free",
        "open", "back", "visit", "online", "detail", "info", "information", "shopping", "shop", "store", "purchase", "appointment", "event",
        "hobby", "plan",
    ]

    /// Two words that only look like forms of one.
    private static let ownWords: Set<String> = ["booking", "booked", "parking", "parked", "training"]

    /// One word for the forms of a word: cook, cooking and cooked; bike and biking. Only for comparing.
    static func form(_ word: String) -> String {
        var out = Array(word.unicodeScalars)
        guard out.count > 3, out.allSatisfy(\.isASCII), !ownWords.contains(word) else { return word }
        func ends(_ suffix: String) -> Bool { out.reversed().starts(with: suffix.unicodeScalars.reversed()) }
        func isVowel(_ scalar: Unicode.Scalar) -> Bool { "aeiou".unicodeScalars.contains(scalar) }
        func isWord(_ rest: ArraySlice<Unicode.Scalar>) -> Bool { rest.count >= 3 && rest.contains { isVowel($0) || $0 == "y" } }
        let whole = out.count
        if ends("ing"), isWord(out.dropLast(3)) {
            out.removeLast(3)
        } else if ends("ed"), !ends("eed"), isWord(out.dropLast(2)) {
            out.removeLast(2)
        }
        // Biking is bike, not bik; and care isn't car, nor tape tap.
        if out.count == 3, whole > 3, !isVowel(out[0]), isVowel(out[1]), !isVowel(out[2]), !"wxy".unicodeScalars.contains(out[2]) {
            out.append("e")
        }
        if out.count > 4, ends("e") { out.removeLast() }
        if out.count > 3, out[out.count - 1] == out[out.count - 2] { out.removeLast() }
        var view = String.UnicodeScalarView()
        view.append(contentsOf: out)
        return String(view)
    }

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

// MARK: - Where the person has put things like this

/// The person's own choices, one by one: each thing they placed speaks for its list by how much a new one is like it, and less for
/// every choice about something like it that they made since. So one choice counts at once, two settle a change of mind, one odd one
/// doesn't, and a few things just like this one say more than many that only belong to the same part of life.
nonisolated enum Habit {
    static let maxPlaced = 60

    static let P: [String: Int] = Dictionary(uniqueKeysWithValues: (ProcessInfo.processInfo.environment["HABIT"] ?? "").split(separator: ",").map { let p = $0.split(separator: "="); return (String(p[0]), Int(p[1])!) })
    static func param(_ name: String, _ value: Int) -> Int { P[name] ?? value }

    nonisolated struct Vote: Equatable, Sendable {
        var id: String
        var score: Int
        /// How many things here are of the same kind, or like it.
        var alike: Int
        var like: Int
        /// The capture's own words they share, best first.
        var words: [String]
    }

    static func placed(_ items: ArraySlice<PurposeItem>) -> [ListProfile.Placed]? {
        let own = items.filter { $0.chosen == true && $0.since != nil }.sorted { $0.since! < $1.since! }
        guard !own.isEmpty else { return nil }
        return own.prefix(maxPlaced).map { item in
            ListProfile.Placed(type: telling(item.type), concepts: (item.concepts ?? []).prefix(ItemFacts.maxConcepts).map(telling).filter { !$0.isEmpty },
                               belongs: (item.belongs ?? []).prefix(ListPurpose.maxBelongs).flatMap(telling), since: item.since!)
        }
    }

    /// The forms of a phrase's words, without those people use of everything.
    private static func telling(_ text: String?) -> [String] {
        ListPurpose.words(text).filter { !ListPurpose.vague.contains($0) && !ListPurpose.wide.contains($0) }.map(ListPurpose.form)
    }

    /// The lists where things like this were put, best first.
    static func votes(_ meaning: CaptureMeaning, _ profiles: [ListProfile]) -> [Vote] {
        let type = Set(telling(meaning.type)), concepts = meaning.concepts.map { Set(telling($0)) }.filter { !$0.isEmpty }
        let belongs = Set((meaning.belongs ?? []).prefix(ListPurpose.maxBelongs).flatMap(telling))
        let known = concepts.reduce(into: type) { $0.formUnion($1) }
        var found: [(id: String, since: Int, points: Int)] = []
        for profile in profiles {
            for thing in profile.placed ?? [] {
                let its = Set(thing.type), all = thing.concepts.reduce(into: its) { $0.formUnion($1) }
                var what = 0
                if !type.isEmpty, its == type { what += param("type", 4) } else if !its.isDisjoint(with: type) { what += param("typeword", 2) }
                let phrases = Set(thing.concepts.map(Set.init)), same = Set(concepts).intersection(phrases)
                what += min(same.count, 3) * param("phrase", 2)
                let rest = all.intersection(known).subtracting(same.reduce(into: Set<String>()) { $0.formUnion($1) }).subtracting(its == type ? type : [])
                what += min(rest.count, 3) * param("word", 1)
                let under = min(belongs.intersection(thing.belongs).count, 3) * param("under", 1)
                let points = what + under
                if points >= param("least", 2) { found.append((profile.id, thing.since, points)) }
            }
        }
        found.sort { $0.since < $1.since }
        var out: [String: Vote] = [:]
        for (index, one) in found.enumerated() {
            // What they did since with things like it counts for more.
            let later = found[..<index].filter { $0.points * param("later", 2) >= one.points }.count
            var weight = 1000 * one.points * one.points
            for _ in 0..<min(later, 24) { weight = weight * param("decay", 70) / 100 }
            out[one.id, default: Vote(id: one.id, score: 0, alike: 0, like: 0, words: [])].score += weight / 100
            out[one.id]!.like += 1
            if one.points >= param("alike", 5) { out[one.id]!.alike += 1 }
        }
        let phrases = ((meaning.belongs ?? []).prefix(ListPurpose.maxBelongs) + meaning.concepts + [meaning.type].compactMap { $0 })
        for profile in profiles where out[profile.id] != nil {
            let all = Set((profile.placed ?? []).flatMap { $0.type + $0.concepts.flatMap { $0 } + $0.belongs })
            var words: [String] = []
            for phrase in phrases where words.count < 3 {
                if !all.isDisjoint(with: telling(phrase)), !words.contains(where: { ItemFacts.plain($0) == ItemFacts.plain(phrase) }) { words.append(phrase) }
            }
            out[profile.id]!.words = words
        }
        return out.values.sorted { $0.score != $1.score ? $0.score > $1.score : $0.id.utf8.lexicographicallyPrecedes($1.id.utf8) }
    }

    /// `ranked` with what the person did taken in: their choices add to what the lists are called and hold, which count together for
    /// about as much as one thing just like this one. Empty when they never placed anything like it.
    static func lead(_ votes: [Vote], _ ranked: [ListPurpose.Match]) -> [ListPurpose.Match] {
        guard !votes.isEmpty else { return [] }
        let top = max(1, ranked.map(\.score).max() ?? 1), byID = Dictionary(uniqueKeysWithValues: ranked.map { ($0.id, $0) })
        var out = ranked.map { match in
            var match = match
            match.score = match.score * param("prior", 24) * 10 / top + (votes.first { $0.id == match.id }?.score ?? 0)
            return match
        }
        for vote in votes where byID[vote.id] == nil && vote.score >= param("floor", 90) {
            out.append(ListPurpose.Match(id: vote.id, strong: false, score: vote.score, from: "chosen", items: vote.like, words: vote.words))
        }
        return out.sorted { $0.score != $1.score ? $0.score > $1.score : $0.id.utf8.lexicographicallyPrecedes($1.id.utf8) }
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
            let meaning = CaptureMeaning(concepts: [phrases[key]!], belongs: [phrases[key]!])
            if ListPurpose.rank(meaning, profiles).first?.strong == true { continue }
            best = (key, members)
        }
        return best.map { Suggestion(key: $0.key, shared: phrases[$0.key]!, items: $0.members.map { items[$0].id }) }
    }
}
