//
//  UtilitiesAskContext.swift
//  Clearlist
//
//  ClearList V2 P5-1 (docs/clearlist-v2/BRIEF.md §4, SECURITY_PRIVACY.md "Ask ClearList"): which of the person's records go
//  with a question to Ask ClearList, and the words that show them before anything is sent. Only what was named, picked or
//  is on screen goes. Something that is merely similar never does: it is offered as a question (`which`), and so is a
//  shared list that is only on screen, because its words are other people's too. Notes, booking references, prices,
//  addresses and who has what go only when the question is about them; attachments and links never do.
//
//  A record's lines are "Milk", "Milk [done; due 2026-06-01]", or "[starts 2026-06-01]" for its own details. The server
//  reads them the same way (supabase/functions/assistant/records.ts) and writes a shared list's again from the database.
//  Android: `core/features-logic` `AskContext`; the shared vectors are ClearlistTests/AskContextVectors.json. English only,
//  as `NativeCommand`. Only Foundation: no SwiftUI, no SwiftData, no network, no clock.
//

import Foundation

nonisolated enum AskContext {
    // MARK: - What comes in

    nonisolated enum Kind: String, Sendable { case list, group, project, trip, recipe }

    nonisolated struct Item: Sendable {
        let id: String
        let name: String
        var revision = "1"
        var done = false
        /// Days are "yyyy-MM-dd" and times "HH:mm", as the screen shows them.
        var due: String? = nil
        var day: String? = nil
        var time: String? = nil
        var assignee: String? = nil
        var note: String? = nil
        /// Decimal text with its currency, if it has one: "3.50", "12.00 GBP".
        var price: String? = nil
        var bookingRef: String? = nil
        var address: String? = nil
    }

    nonisolated struct Person: Sendable {
        let id: String
        let name: String
    }

    /// A list, group, project, trip (or a stop of one) or recipe, whose items are its ingredients.
    nonisolated struct Place: Sendable {
        let id: String
        let kind: Kind
        let name: String
        var revision = "1"
        /// Whether anybody else can see it.
        var shared = false
        /// The person keeps it from the AI (A13): it goes only when they pick it.
        var isPrivate = false
        /// The account's locks couldn't be read here: its name alone doesn't send it.
        var unread = false
        /// A stop's trip.
        var parentID: String? = nil
        var start: String? = nil
        var end: String? = nil
        var destination: String? = nil
        var items: [Item] = []
        /// Everyone on it, for a shared one.
        var people: [Person] = []
    }

    nonisolated struct Input: Sendable {
        var question: String
        /// In the app's own order. Never one the person can't see, a template or a deleted one.
        var places: [Place] = []
        /// What is on screen, if any.
        var openID: String? = nil
        /// What the person chose when asked, or added themselves.
        var pickedIDs: [String] = []
    }

    // MARK: - What comes out

    /// A record in the request's own shape (API_CONTRACT §17).
    nonisolated struct Record: Equatable, Sendable {
        let ref: String
        let type: String
        let id: String
        let revision: String
        let shared: Bool
        let title: String
        var lines: [String]
    }

    nonisolated struct Plan: Equatable, Sendable {
        /// Most relevant first.
        let records: [Record]
        /// The shared ones among them the person chose: the request's `picked`.
        let picked: [String]
        /// What will be sent, a line each, to show before it is. The records' titles and lines are the exact words.
        let shows: [String]
        /// Items and whole records there was no room for.
        let leftOut: Int
    }

    nonisolated enum Ask: String, Sendable {
        /// More than one has that name.
        case same
        /// Something like it, or an item of that name, is there: is it the one meant?
        case unsure
        /// What is on screen is shared: may it be sent?
        case shared
        /// The question is about something of theirs, and doesn't say what.
        case none
        /// It is a private list: only the person's pick sends it.
        case privateList
    }

    nonisolated enum Refusal: String, Sendable { case empty, tooLong }

    nonisolated enum Outcome: Equatable, Sendable {
        case send(Plan)
        /// Ask which is meant. `options` are places, best first, and may be empty: then the app offers them all.
        case which(Ask, options: [String])
        case no(Refusal)
    }

    /// Well inside the server's REQUEST_LIMITS and its 24,000 characters, which placeholders also have to fit.
    static let maxRecords = 30, maxLines = 100, maxLine = 300, maxQuestion = 2_000, maxCharacters = 16_000
    static let maxItems = 10, maxPeople = 5, maxOptions = 6

    // MARK: - Choosing

    static func pick(_ input: Input) -> Outcome {
        let question = input.question.trimmingCharacters(in: .whitespacesAndNewlines)
        if question.isEmpty { return .no(.empty) }
        if question.utf16.count > maxQuestion { return .no(.tooLong) }
        let words = split(NativeCommand.folded(question)), said = Set(words)

        var chosen = input.places.filter { input.pickedIDs.contains($0.id) }
        let names = named(input.places, in: words)
        if input.pickedIDs.isEmpty {
            if !names.same.isEmpty { return .which(.same, options: options(names.same)) }
            if !names.unsure.isEmpty, names.sure.isEmpty, !names.unsure.contains(where: { $0.id == input.openID }) {
                return .which(.unsure, options: options(names.unsure))
            }
        }
        chosen += names.sure.filter { place in !chosen.contains { $0.id == place.id } }

        let open = input.places.first { $0.id == input.openID }
        if let open, !chosen.contains(where: { $0.id == open.id }), input.pickedIDs.isEmpty,
           chosen.isEmpty ? !makesNew(words) : !said.isDisjoint(with: here) {
            if open.shared { return .which(.shared, options: [open.id]) }
            chosen.append(open)
        }
        if chosen.isEmpty, !makesNew(words) {
            let near = similar(input.places, words)
            if !near.isEmpty { return .which(.unsure, options: options(near)) }
            if !said.isDisjoint(with: theirs) { return .which(.none, options: []) }
        }
        // What is held back goes only when the person picks it. A stop is held as its trip is, and goes with a picked trip.
        func waiting(_ held: (Place) -> Bool) -> [Place] {
            chosen.filter { place in
                !input.pickedIDs.contains(place.id) && chain(place, input.places).contains { held($0) && !input.pickedIDs.contains($0.id) }
            }
        }
        let unpicked = waiting(\.isPrivate)
        if !unpicked.isEmpty { return .which(.privateList, options: options(unpicked)) }
        // Where the locks aren't known, nothing is taken for free: the person says it is the one meant.
        let unknown = waiting(\.unread)
        if !unknown.isEmpty { return .which(.unsure, options: options(unknown)) }
        return .send(plan(chosen, input, words))
    }

    /// The place, then what it is a stop of.
    private static func chain(_ place: Place, _ all: [Place]) -> [Place] {
        var out = [place]
        while let id = out.last?.parentID, let next = all.first(where: { $0.id == id }), !out.contains(where: { $0.id == id }) { out.append(next) }
        return out
    }

    private static let kindWords: Set<String> = ["list", "lists", "group", "folder", "project", "trip", "recipe"]
    private static let here: Set<String> = ["this", "these", "here"]
    private static let theirs: Set<String> = kindWords.union(here).union(["my", "our", "it", "left"])
    /// A word before a one-word name that says it is a name: "on Groceries", but not "at home".
    private static let leads: Set<String> = ["on", "in", "from", "my", "our", "the", "to", "for", "this"]
    private static let making: Set<String> = ["make", "create", "write", "plan", "suggest", "draft", "start", "give"]
    /// Too common to make a name similar.
    private static let small: Set<String> = kindWords.union(here).union(leads).union([
        "a", "an", "and", "at", "is", "are", "of", "with", "what", "whats", "when", "who", "how", "do", "does", "i", "we", "me", "us",
        "it", "all", "any", "s", "be", "have", "need", "get", "by", "or", "new", "add", "left", "still", "there", "much", "many",
    ])

    private static func split(_ text: String) -> [String] { text.split(separator: " ").map(String.init) }

    /// "Make a packing list for a beach holiday": about nothing they have yet.
    private static func makesNew(_ words: [String]) -> Bool {
        guard let first = words.first(where: { $0 != "please" && $0 != "can" && $0 != "you" }), making.contains(first) else { return false }
        return !words.contains { ["my", "our"].contains($0) || here.contains($0) }
    }

    /// Where `name` stands in `words`, whole words only.
    private static func runs(of name: [String], in words: [String]) -> [Range<Int>] {
        guard !name.isEmpty, name.count <= words.count else { return [] }
        return (0...(words.count - name.count)).filter { Array(words[$0..<($0 + name.count)]) == name }.map { $0..<($0 + name.count) }
    }

    /// The places the question names in full, in the order it names them. The longest name takes its words, so "Party" isn't
    /// named by "Party food". A stop with its trip's name is the trip.
    private static func named(_ places: [Place], in words: [String]) -> (sure: [Place], same: [Place], unsure: [Place]) {
        var byName: [String: [Place]] = [:]
        for place in places { byName[NativeCommand.bareFolded(place.name), default: []].append(place) }
        var taken = Set<Int>(), found: [(at: Int, places: [Place], sure: Bool)] = []
        let names = byName.keys.map { (key: $0, words: split($0)) }.sorted { ($0.words.count, $1.key) > ($1.words.count, $0.key) }
        for name in names {
            let free = runs(of: name.words, in: words).filter { run in !run.contains { taken.contains($0) } }
            guard let first = free.first else { continue }
            for run in free { taken.formUnion(run) }
            let all = byName[name.key]!, ids = Set(all.map(\.id))
            let sure = name.words.count > 1 || free.contains { run in
                (run.lowerBound > 0 && (leads.contains(words[run.lowerBound - 1]) || kindWords.contains(words[run.lowerBound - 1])))
                    || (run.upperBound < words.count && kindWords.contains(words[run.upperBound]))
            }
            found.append((first.lowerBound, all.filter { $0.parentID.map { !ids.contains($0) } ?? true }, sure))
        }
        found.sort { $0.at < $1.at }
        return (found.filter { $0.sure && $0.places.count == 1 }.flatMap(\.places), found.first { $0.sure && $0.places.count > 1 }?.places ?? [],
                found.filter { !$0.sure }.flatMap(\.places))
    }

    /// Places that share a word with the question, or hold an item it names: enough to ask about, never to send.
    private static func similar(_ places: [Place], _ words: [String]) -> [Place] {
        let said = Set(words).subtracting(small)
        let scored = places.map { place -> (Place, Int) in
            let shared = Set(split(NativeCommand.folded(place.name))).intersection(said).count
            let holds = place.items.contains { !runs(of: split(NativeCommand.folded($0.name)), in: words).isEmpty }
            return (place, shared * 2 + (holds ? 1 : 0))
        }
        let best = scored.enumerated().filter { $0.element.1 > 0 }
        return best.sorted { ($0.element.1, $1.offset) > ($1.element.1, $0.offset) }.map(\.element.0)
    }

    private static func options(_ places: [Place]) -> [String] { places.prefix(maxOptions).map(\.id) }

    // MARK: - Writing

    /// What the question is about, so what an item's line may hold.
    private static func topics(_ words: [String]) -> Set<String> {
        var out: Set<String> = ["done", "due", "day", "time"]
        let said = Set(words)
        func about(_ kind: String, _ any: Set<String>) { if !said.isDisjoint(with: any) { out.insert(kind) } }
        about("note", ["note", "notes", "noted"])
        about("ref", ["booking", "bookings", "booked", "reference", "references", "ref", "confirmation", "reservation", "reservations"])
        about("price", ["price", "prices", "priced", "cost", "costs", "spend", "spent", "spending", "budget", "total", "cheap", "cheaper",
                        "cheapest", "expensive", "afford"])
        about("at", ["address", "addresses", "where", "wheres", "map", "directions", "postcode"])
        about("for", ["who", "whos", "whose", "assigned", "assign", "assignee", "everyone", "everybody"])
        if zip(words, words.dropFirst()).enumerated().contains(where: { i, pair in
            pair.0 == "how" && pair.1 == "much" && words.count > i + 2 && ["is", "are", "was", "were", "did", "does", "do", "will", "would", "have"].contains(words[i + 2])
        }) { out.insert("price") }
        return out
    }

    private static func plan(_ chosen: [Place], _ input: Input, _ words: [String]) -> Plan {
        var places: [Place] = []
        for place in chosen {
            // A trip goes with its stops: its plans are on them.
            for next in [place] + input.places.filter({ $0.parentID == place.id }) where !places.contains(where: { $0.id == next.id }) { places.append(next) }
        }
        var topics = topics(words)
        let people = places.filter(\.shared).flatMap(\.people).reduce(into: [Person]()) { out, person in
            let name = split(NativeCommand.folded(person.name))
            guard !out.contains(where: { $0.id == person.id }), !name.isEmpty, !runs(of: name, in: words).isEmpty || words.contains(name[0]) else { return }
            out.append(person)
        }.prefix(maxPeople)
        if !people.isEmpty { topics.insert("for") }
        let namedItems = places.map { place in place.items.filter { !runs(of: split(NativeCommand.folded($0.name)), in: words).isEmpty } }
        let items = zip(places, namedItems).flatMap { place, named in named.map { (place, $0) } }.prefix(maxItems)

        var records: [Record] = [], shows: [String] = [], counts: [String: Int] = [:], left = maxCharacters, leftOut = 0
        func ref(_ letter: String) -> String { counts[letter, default: 0] += 1; return "\(letter)\(counts[letter]!)" }
        for (place, named) in zip(places, namedItems) {
            let title = title(place.name), cost = title.utf16.count + 40
            guard records.count + items.count + people.count < maxRecords, cost <= left else { leftOut += 1 + place.items.count; continue }
            left -= cost
            var lines: [String] = [], kinds = Set<String>()
            func add(_ line: (text: String, kinds: [String])) -> Bool {
                guard !line.text.isEmpty, lines.count < maxLines, line.text.utf16.count + 3 <= left else { return false }
                left -= line.text.utf16.count + 3
                lines.append(line.text)
                kinds.formUnion(line.kinds)
                return true
            }
            let own = write("", [("starts", place.start), ("ends", place.end), ("place", place.destination.map { value($0, 100) })], place.kind == .trip || topics.contains("at") ? ["starts", "ends", "place"] : ["starts", "ends"])
            if place.kind != .recipe { _ = add(own) }
            // The ones the question names, then what is left to do, then what is done.
            let first = Set(named.map(\.id)), rest = place.items.filter { !first.contains($0.id) }
            let order = named + rest.filter { !$0.done } + rest.filter(\.done)
            let sent = order.filter { add(write(name($0.name), details($0), topics)) }.count
            leftOut += order.count - sent
            records.append(Record(ref: ref(letter(place.kind)), type: place.kind.rawValue, id: place.id, revision: place.revision, shared: place.shared, title: title, lines: lines))
            shows.append(show(place, title, sent, kinds))
        }
        for (place, item) in items where records.contains(where: { $0.id == place.id }) {
            let line = write("", details(item), topics)
            records.append(Record(ref: ref("I"), type: "item", id: item.id, revision: item.revision, shared: place.shared, title: title(item.name), lines: line.text.isEmpty ? [] : [line.text]))
        }
        for person in people { records.append(Record(ref: ref("P"), type: "person", id: person.id, revision: "member", shared: true, title: title(person.name), lines: [])) }
        if !people.isEmpty { shows.append("Names: \(people.map { title($0.name) }.joined(separator: ", "))") }
        return Plan(records: records, picked: places.filter { place in place.shared && records.contains { $0.id == place.id } }.map(\.id), shows: ["Your question"] + shows, leftOut: leftOut)
    }

    private static func letter(_ kind: Kind) -> String {
        switch kind { case .list: "L"; case .group: "G"; case .project: "J"; case .trip: "T"; case .recipe: "R" }
    }

    /// "Groceries, a shared list: 12 items, with dates and notes".
    private static func show(_ place: Place, _ title: String, _ count: Int, _ kinds: Set<String>) -> String {
        let one = place.kind == .recipe ? "ingredient" : "item"
        let words = [("dates", ["due", "day", "time", "starts", "ends"]), ("the place", ["place"]), ("what is done", ["done"]), ("who has what", ["for"]),
                     ("booking references", ["ref"]), ("prices", ["price"]), ("addresses", ["at"]), ("notes", ["note"])]
            .filter { !kinds.isDisjoint(with: $0.1) }.map(\.0)
        let list = words.count < 2 ? words.joined() : words.dropLast().joined(separator: ", ") + " and " + words.last!
        return "\(title), a \(place.shared ? "shared " : "")\(place.kind.rawValue): \(count) \(one)\(count == 1 ? "" : "s")\(list.isEmpty ? "" : ", with \(list)")"
    }

    private static func details(_ item: Item) -> [(String, String?)] {
        [("done", item.done ? "" : nil), ("due", item.due), ("for", item.assignee.map { value($0, 60) }), ("day", item.day), ("time", item.time),
         ("ref", item.bookingRef.map { value($0, 60) }), ("price", item.price), ("at", item.address.map { value($0, 100) }), ("note", item.note.map { value($0, 120) })]
    }

    /// `name` with its details of the kinds asked for, while the line has room.
    private static func write(_ name: String, _ details: [(String, String?)], _ topics: Set<String>) -> (text: String, kinds: [String]) {
        func line(_ shown: [String]) -> String { ([name] + (shown.isEmpty ? [] : ["[\(shown.joined(separator: "; "))]"])).filter { !$0.isEmpty }.joined(separator: " ") }
        var shown: [String] = [], kinds: [String] = []
        for (kind, text) in details {
            guard let text, topics.contains(kind), kind == "done" || !text.isEmpty else { continue }
            let next = shown + [text.isEmpty ? kind : "\(kind) \(text)"]
            if line(next).utf16.count <= maxLine { shown = next; kinds.append(kind) }
        }
        return (line(shown), kinds)
    }

    /// An item's name on a line: square brackets, which mark the details, become round (the server compares it so).
    static func name(_ text: String) -> String { cut(spaced(text.replacingOccurrences(of: "[", with: "(").replacingOccurrences(of: "]", with: ")")), 120) }
    private static func value(_ text: String, _ max: Int) -> String {
        cut(spaced(text.replacingOccurrences(of: "[", with: "(").replacingOccurrences(of: "]", with: ")").replacingOccurrences(of: ";", with: ",")), max)
    }
    /// The server refuses a record with no title.
    private static func title(_ text: String) -> String {
        let out = cut(spaced(text), 100)
        return out.isEmpty ? "Untitled" : out
    }
    private static func cut(_ text: String, _ max: Int) -> String {
        var out = String.UnicodeScalarView()
        out.append(contentsOf: text.unicodeScalars.prefix(max))
        return spaced(String(out))
    }
    /// White space made single, none at the ends.
    private static func spaced(_ text: String) -> String {
        text.unicodeScalars.split { [0x20, 0x09, 0x0A, 0x0B, 0x0C, 0x0D].contains($0.value) }.map { String($0) }.joined(separator: " ")
    }
}
