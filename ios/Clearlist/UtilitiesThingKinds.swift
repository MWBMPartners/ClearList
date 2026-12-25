//
//  UtilitiesThingKinds.swift
//  Clearlist
//
//  What a thing is, as far as filing it goes: its kind (T-shirt), the wider kind (clothes), who makes or sells it, whom it is for
//  and what it would be kept under. From a reading where there is one, else from a page's title, address and shop, on the phone.
//
//  kinds.txt has one wider kind a line: `id|Label|pictures|words|shops`. Pictures are names in item-icons.txt ("A..B" is from A to
//  B in that file's order), words are what people and pages say for the whole kind, shops sell one kind of thing. The line `-` has
//  the words that say too little ("card", "bar"). Android reads the same file (`ThingKinds.kt`); both check themselves against
//  supabase/tests/filing-pattern-vectors.json.
//

import Foundation

/// A thing as the person's filing is learned from it. Every field may be missing: nothing is guessed to fill one.
nonisolated struct FiledThing: Codable, Equatable, Sendable {
    /// "T-Shirt", as a picture is named or a reading says.
    var kind: String?
    /// The wider kind, an id in kinds.txt: "clothes".
    var group: String?
    /// Who makes it, sells it or runs it, as it is written: "Abercrombie & Fitch".
    var by: [String] = []
    /// "men", "women", "kids" or "baby".
    var who: String?
    /// What a reading says it would be kept under.
    var under: [String] = []
    /// The rest of its name, for telling two lists apart when nothing above does.
    var words: [String] = []

    /// Too little is known to learn anything.
    var isEmpty: Bool { kind == nil && group == nil && by.isEmpty && under.isEmpty }

    /// A reading of a page, with what the page itself says: who sells a thing is often only in the address.
    func joined(by page: FiledThing) -> FiledThing {
        var thing = self
        (thing.kind, thing.group, thing.who) = (kind ?? page.kind, group ?? page.group, who ?? page.who)
        thing.by += page.by.filter { !FilingPattern.has(by, $0) }
        if words.isEmpty { thing.words = page.words }
        return thing
    }
}

nonisolated struct ThingKinds: Sendable {
    private let icons: ItemIconLibrary
    private(set) var labels: [String: String] = [:]
    /// Pictures' places in their file, and the words and shops, by wider kind.
    private var pictures: [Int: String] = [:]
    private var words: [String: String] = [:]
    private var shops: [String: String] = [:]
    private var vague: Set<String> = []

    private static let longest = 4
    /// The rest of a name after one of these says something about the thing, not what it is.
    private static let cuts: Set = ["with", "for", "in", "of", "by", "from", "on", "at", "to", "and", "or", "plus", "inside", "featuring"]
    private static let people = ["men": ["men", "man"], "women": ["women", "woman", "lady"], "baby": ["baby", "toddler", "newborn", "infant"],
                                 "kids": ["kid", "child", "children", "boy", "girl", "junior", "youth"]]
    /// What a detail that names a business is called, stemmed. "By" and "from" are as often a person.
    private static let byLabels: Set = ["brand", "maker", "make", "made by", "manufacturer", "designer", "seller", "sold by", "shop", "store", "retailer",
                                        "merchant", "busines", "run by", "organiser", "publisher", "marca", "marque", "vendeur", "tienda", "boutique", "loja"]

    init(text: String, icons: ItemIconLibrary) {
        self.icons = icons
        for line in text.split(separator: "\n") {
            let fields = line.split(separator: "|", omittingEmptySubsequences: false).map(String.init)
            guard fields.count == 5 else { continue }
            let said = fields[3].split(separator: ",").map { Self.phrase($0) }
            if fields[0] == "-" { vague = Set(said); continue }
            labels[fields[0]] = fields[1]
            for range in fields[2].split(separator: ",") {
                let ends = range.components(separatedBy: "..")
                guard let first = icons.place(of: ends[0]), let last = icons.place(of: ends[ends.count - 1]), first <= last else { continue }
                for place in first...last { pictures[place] = fields[0] }
            }
            for word in said { words[word] = fields[0] }
            for shop in fields[4].split(separator: ",") { shops[Self.phrase(shop)] = fields[0] }
        }
    }

    // MARK: From a reading

    /// `fields`: its details as (label, value). `provider`: who a booking is with.
    func thing(title: String?, type: String?, concepts: [String], belongs: [String], fields: [(label: String, text: String)] = [],
               provider: String? = nil) -> FiledThing {
        var votes: [String: Double] = [:]
        for (weight, name) in zip([3, 2.5, 2, 1.2, 1, 1], belongs) { vote(&votes, name, weight) }
        vote(&votes, type ?? "", 2.5)
        for concept in concepts.prefix(8) { vote(&votes, concept, 0.5) }
        voteTitle(&votes, title ?? "", 0.6)
        let by = fields.filter { Self.byLabels.contains(Self.phrase($0.label)) }.map(\.text) + [provider].compactMap { $0 }
        let own = type.flatMap { $0.isEmpty ? nil : icons.match($0)?.name ?? $0 }
        return finish(FiledThing(kind: own ?? title.flatMap { icons.match($0)?.name }, group: Self.top(votes), by: by, under: belongs),
                      said: [title, type].compactMap { $0 } + belongs, title: title)
    }

    // MARK: From a page

    func thing(title: String?, url: String?) -> FiledThing {
        let address = url.flatMap(URLComponents.init(string:)), host = Self.name(ofHost: address?.host?.lowercased() ?? "")
        let parts = Self.parts(title ?? ""), path = (address?.path ?? "").replacing(/[^A-Za-z]+/, with: " ")
        // A page's title often starts or ends with the shop's name, beside the thing's own, which may start with it too.
        let shop = parts.filter { !host.isEmpty && Self.isSame(Self.key($0), Self.key(host)) || shops[Self.phrase($0)] != nil }.min { $0.count < $1.count }
        let own = parts.count > 1 ? parts.filter { $0 != shop } : parts
        var votes: [String: Double] = [:]
        voteTitle(&votes, title ?? "", 2)
        vote(&votes, path, 1)
        let sold = ([host.replacing("-", with: " ")] + parts).compactMap { hits(Self.tokens($0), in: { shops[$0] }).max { $0.length < $1.length } }
        if let shop = sold.max(by: { $0.length < $1.length }) { votes[shop.group, default: 0] += 1.6 }
        // "Nike Sportswear T-Shirt | JD Sports" is by one and sold by the other.
        let named = own.flatMap { part in
            let tokens = Self.tokens(part)
            return hits(tokens, in: { shops[$0] }).map { tokens[$0.start..<$0.start + $0.length].joined(separator: " ").capitalized }
        }
        let seller = parts.count > 1 ? shop : nil
        return finish(FiledThing(kind: icons.match(own.joined(separator: ", "))?.name, group: Self.top(votes),
                                 by: [seller ?? (host.isEmpty ? nil : host.capitalized)].compactMap { $0 } + named),
                      said: [title ?? "", path], title: own.joined(separator: " "))
    }

    /// Several things for one list, such as a shopping list: only what most of them are.
    func thing(names: [String]) -> FiledThing {
        let groups = names.compactMap { thing(title: $0, url: nil).group }
        let most = Dictionary(grouping: groups) { $0 }.max { ($0.value.count, $1.key) < ($1.value.count, $0.key) }
        return FiledThing(group: most.flatMap { $0.value.count * 5 >= names.count * 3 ? $0.key : nil })
    }

    // MARK: Parts

    private func finish(_ thing: FiledThing, said: [String], title: String?) -> FiledThing {
        var thing = thing, seen: [String] = []
        thing.by = thing.by.filter { name in
            let key = Self.key(name)
            guard key.count > 1, key.count < 40, !seen.contains(where: { Self.isSame($0, key) }) else { return false }
            seen.append(key)
            return true
        }
        let all = Set(said.flatMap(Self.tokens))
        thing.who = Self.people.keys.sorted().first { !all.isDisjoint(with: Self.people[$0]!) }
        // The wider kind says those already.
        thing.under = thing.under.prefix(5).filter { !Self.phrase($0).isEmpty && words[Self.phrase($0)] == nil }
        let known = Set(Self.tokens(thing.kind ?? "") + thing.by.flatMap(Self.tokens) + Self.people.values.joined())
        var rest: [String] = []
        for word in Self.tokens(title ?? "") where word.count > 2 && word.contains(where: \.isLetter) && !known.contains(word) && !Self.cuts.contains(word)
            && !rest.contains(word) { rest.append(word) }
        thing.words = Array(rest.prefix(8))
        return thing
    }

    private typealias Hit = (start: Int, length: Int, group: String)

    /// The longest phrases of `tokens` that `group` knows, from the left.
    private func hits(_ tokens: [String], in group: (String) -> String?) -> [Hit] {
        var found: [Hit] = [], at = 0
        while at < tokens.count {
            let hit = stride(from: min(Self.longest, tokens.count - at), to: 0, by: -1).lazy
                .compactMap { length in group(tokens[at..<at + length].joined(separator: " ")).map { (at, length, $0) } }.first
            if let hit { found.append(hit) }
            at += hit?.1 ?? 1
        }
        return found
    }

    /// The wider kind of a phrase, and whether it is said of the whole kind.
    private func group(_ phrase: String) -> String? {
        if let group = words[phrase] { return group }
        guard phrase.count > 2, !vague.contains(phrase) else { return nil }
        return icons.place(called: phrase).flatMap { pictures[$0] }
    }

    private func vote(_ votes: inout [String: Double], _ text: String, _ weight: Double) {
        let tokens = Self.tokens(text), found = hits(tokens, in: group)
        for (index, hit) in found.enumerated() {
            let isWide = words[tokens[hit.start..<hit.start + hit.length].joined(separator: " ")] != nil
            votes[hit.group, default: 0] += weight * (index == found.count - 1 ? 1 : 0.4) * (isWide ? 1 : 0.35)
        }
    }

    /// In a title the last thing named before "with", "for" and the like is what it is.
    private func voteTitle(_ votes: inout [String: Double], _ title: String, _ weight: Double) {
        for part in Self.parts(title) {
            let tokens = Self.tokens(part), cut = tokens.firstIndex(where: Self.cuts.contains) ?? tokens.count
            let found = hits(tokens, in: group), head = found.last { $0.start < cut }?.start
            for hit in found { votes[hit.group, default: 0] += weight * (hit.start == head ? 1 : 0.3) * (hit.length > 1 ? 1.3 : 1) }
        }
    }

    /// The clear winner, nil when two are close.
    private static func top(_ votes: [String: Double]) -> String? {
        let order = votes.sorted { ($0.value, $1.key) > ($1.value, $0.key) }
        guard let first = order.first, first.value >= 1, order.count == 1 || order[1].value < 0.85 * first.value else { return nil }
        return first.key
    }

    static func parts(_ title: String) -> [String] {
        title.split(separator: /\s[-–—:\/]\s|[|•·()\[\]]|:\s|,\s/).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
    }

    private static func tokens(_ text: some StringProtocol) -> [String] { ItemIconLibrary.words(text) }
    static func phrase(_ text: some StringProtocol) -> String { tokens(text).joined(separator: " ") }
    static func key(_ text: String) -> String { tokens(text).joined() }

    /// "Abercrombie" and "Abercrombie & Fitch" are one; "Next" and "Nextbase" aren't.
    static func isSame(_ a: String, _ b: String) -> Bool {
        let (short, long) = a.count < b.count ? (a, b) : (b, a)
        return a == b || short.count > 4 && long.hasPrefix(short)
    }

    /// "abercrombie" of "eu.abercrombie.com", "next" of "www.next.co.uk".
    static func name(ofHost host: String) -> String {
        var labels = host.split(separator: ".").map(String.init)
        guard labels.count > 1 else { return "" }
        labels.removeLast()
        if labels.count > 1, ["co", "com", "org", "net", "gov", "ac"].contains(labels.last!) { labels.removeLast() }
        return labels.last!
    }
}
