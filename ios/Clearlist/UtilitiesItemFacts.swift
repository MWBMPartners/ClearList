//
//  UtilitiesItemFacts.swift
//  Clearlist
//
//  What an item is, of any kind: its `facts` value, version 1 (ClearList V2 A12; android/docs/API_CONTRACT.md §19).
//  Open words and typed values, never a list of kinds: a new kind of thing needs no code here. Pure. Android:
//  `core/features-logic` `ItemFacts.kt`, the same bytes and answers on ClearlistTests/ItemFactsVectors.json.
//
//  How to call it:
//    ItemFacts.read(item.facts)            what is stored; show `.newer` as "Details from a newer version", never write it
//    facts.setField(…), setDate(…), …      what the person did: the new value, marked `you`; nil when it can't be kept
//    facts.merge(reading, choosing:)       a new reading of the same thing. Offer it with `ItemDetailsLayout.offer`, then merge the
//                                          parts the person chose; don't apply it unseen
//    facts.shown(field), facts.when(…)     which kind and which parts to show. The words and formats are the view's
//    facts.searchText, facts.matches(…)    search; facts.sortKey(…), facts.fits(filter) for sorting and filtering
//    facts.sharedCopy(keep:)               for a shared list: only the parts the person kept (`shareableParts`)
//    facts.stored                          the text to store; nil when it is over the limit, so nothing is written
//  A part is named "type", "look", "concepts", "summary", "status", or its list and id: "fields:f1", "dates:d1".
//

import Foundation

nonisolated struct ItemFacts: Equatable, Sendable {
    /// Which icon to show, and nothing else.
    nonisolated enum Look: String, CaseIterable, Sendable {
        case place, event, product, document, plant, vehicle, home, food, media, note, other
    }

    /// How a value is known, weakest first.
    nonisolated enum Basis: String, CaseIterable, Sendable {
        case guessed, seen, printed, checked, you

        var strength: Int { Self.allCases.firstIndex(of: self)! }
        /// Enough to act on: a reminder, or saying that something has passed.
        var isFirm: Bool { strength >= Basis.printed.strength }
    }

    nonisolated enum Status: String, CaseIterable, Sendable { case saved, todo, confirmed, done, cancelled }

    /// In the order they are read. The first eight can cause a reminder.
    nonisolated enum DateRole: String, CaseIterable, Sendable {
        case starts, ends, bookBy, cancelBy, expires, delivery, renews, serviceDue, issued, made, past, unknown
    }

    nonisolated enum PlaceRole: String, CaseIterable, Sendable {
        /// Where the camera was. Never what the photo shows.
        case taken
        case shows, event
    }

    nonisolated enum LinkOrigin: String, CaseIterable, Sendable { case printed, code, shared, you }

    nonisolated enum Exact: String, Codable, Sendable { case year, month, day, minute, dayNoYear }

    /// One end of a date, as numbers. What isn't known is absent.
    nonisolated struct Moment: Codable, Equatable, Sendable {
        var year: Int?
        var month: Int?
        var day: Int?
        /// Minutes after midnight.
        var minute: Int?
        var exact: Exact
    }

    nonisolated struct Repeats: Codable, Equatable, Sendable {
        /// 1 to 999.
        var every: Int
        /// day, week, month or year.
        var unit: String
    }

    /// A date or a range, both ends equally exact.
    nonisolated struct When: Equatable, Sendable {
        /// "2026", "2026-12", "2026-12-20", "2026-12-20T19:30" or, with no year known, "--12-20".
        var start: String
        var end: String?
        /// "HH:MM", printed with a date that has no year: `start` has no room for it. `endTime` only beside `time`.
        var time: String?
        var endTime: String?
        /// An IANA name, or nil when the source named none.
        var zone: String?
        var repeats: Repeats?

        init(start: String, end: String? = nil, time: String? = nil, endTime: String? = nil, zone: String? = nil, repeats: Repeats? = nil) {
            (self.start, self.end, self.time, self.endTime, self.zone, self.repeats) = (start, end, time, endTime, zone, repeats)
        }
    }

    nonisolated enum Value: Equatable, Sendable {
        case text(String)
        /// The number as decimal text: "12.5".
        case number(String, unit: String?)
        /// In the currency's minor units.
        case money(minor: Int64, currency: String, per: String?)
        case flag(Bool)
        case date(When)
        case link(String)
        case place(String)
        case choice(String)

        var kind: String {
            switch self {
            case .text: "text"
            case .number: "number"
            case .money: "money"
            case .flag: "flag"
            case .date: "date"
            case .link: "link"
            case .place: "place"
            case .choice: "choice"
            }
        }
    }

    // In each part, `extra` holds the keys this version doesn't know or can't read, written back as they were, and a nil
    // word (role, basis) is one it doesn't know.

    nonisolated struct Field: Equatable, Sendable {
        var id: String
        var label: String
        var kind: String
        /// nil for a kind or a value this version can't read: shown by `said`, and not editable.
        var value: Value?
        var basis: Basis?
        /// The source's own words.
        var said: String?
        var extra = RecipeJSON.Object()
    }

    nonisolated struct DateFact: Equatable, Sendable {
        var id: String
        var role: DateRole?
        var when: When
        var basis: Basis?
        var said: String?
        var extra = RecipeJSON.Object()
        /// The reader wasn't sure the item can be acted on (a date that holds only if something else happens): no reminder
        /// is made for it by itself. The person saying the date is right ends it. Kotlin: `DateFact.isAsk`.
        var isAsk: Bool { basis != .you && extra["ask"]?.boolValue == true }
    }

    nonisolated struct Place: Equatable, Sendable {
        var id: String
        var role: PlaceRole?
        var name: String?
        var address: String?
        /// Decimal degrees and metres, as written. Both of `lat` and `lon`, or neither.
        var lat: String?
        var lon: String?
        var accuracy: String?
        /// When the position was taken.
        var at: String?
        /// The map provider's own id for the place.
        var maps: String?
        var basis: Basis?
        var said: String?
        var extra = RecipeJSON.Object()
    }

    nonisolated struct Link: Equatable, Sendable {
        var id: String
        /// http or https. Never opened by itself.
        var url: String
        var from: LinkOrigin?
        var extra = RecipeJSON.Object()
    }

    nonisolated struct StatusFact: Equatable, Sendable {
        var value: Status
        var basis: Basis?
        var extra = RecipeJSON.Object()
    }

    var type: String?
    var look: Look?
    var concepts: [String] = []
    var summary: String?
    var fields: [Field] = []
    var dates: [DateFact] = []
    var places: [Place] = []
    var links: [Link] = []
    var status: StatusFact?
    /// Which capture it came from. Kept, never shown.
    var source: RecipeJSON.Object?
    var extra = RecipeJSON.Object()
    /// Rows that can't be read, by list, written back after the others.
    var unread: [String: [RecipeJSON]] = [:]

    static let version = 1
    static let maxBytes = 16_384
    static let maxFields = 24
    static let maxDates = 8
    static let maxPlaces = 4
    static let maxLinks = 5
    static let maxConcepts = 12

    init() {}

    var isEmpty: Bool { self == ItemFacts() }

    // MARK: - Reading

    nonisolated enum Reading: Equatable, Sendable {
        case none
        case facts(ItemFacts)
        /// Another version: show "Details from a newer version" and never write over it.
        case newer
        /// Not details. It may be replaced.
        case damaged
    }

    static func read(_ text: String?) -> Reading {
        guard let text, !text.isEmpty else { return .none }
        // Room for the spaces and escapes another writer may add.
        guard let json = RecipeJSON.parse(text, maxBytes: maxBytes * 4) else { return .damaged }
        if json == .null { return .none }
        guard let object = json.objectValue, case .number(let version)? = object["v"] else { return .damaged }
        guard Int(version) == Self.version else { return .newer }
        return .facts(ItemFacts(object))
    }

    private init(_ object: RecipeJSON.Object) {
        var row = Row(object)
        row.rest["v"] = nil
        type = row.line("type", 60)
        look = row.word("look", Look.self)
        concepts = row.take("concepts") { $0.arrayValue.map { Self.concepts($0.compactMap(\.stringValue)) } } ?? []
        summary = row.line("summary", 280)
        source = row.take("source", \.objectValue)
        if var state = Row(row.rest["status"]), let value = state.word("value", Status.self) {
            row.rest["status"] = nil
            status = StatusFact(value: value, basis: state.word("basis", Basis.self), extra: state.rest)
        }
        fields = rows(&row)
        dates = rows(&row)
        places = rows(&row)
        links = rows(&row)
        extra = row.rest
    }

    /// The rows of a list that can be read, each with an id of its own; the rest go to `unread`.
    private mutating func rows<T: FactRow>(_ row: inout Row) -> [T] {
        guard let items = row.take(T.list, \.arrayValue) else { return [] }
        var taken = Set(items.compactMap { $0["id"]?.stringValue.flatMap(Self.id) })
        var seen: Set<String> = []
        var out: [T] = []
        for item in items {
            guard out.count < T.limit, var fields = Row(item) else {
                unread[T.list, default: []].append(item)
                continue
            }
            var id = fields.take("id") { $0.stringValue.flatMap(Self.id) }
            if id == nil || !seen.insert(id!).inserted {
                fields.rest["id"] = nil
                id = Self.free(T.prefix, taken)
                taken.insert(id!)
                seen.insert(id!)
            }
            if let value = T(id!, &fields) { out.append(value) } else { unread[T.list, default: []].append(item) }
        }
        return out
    }

    /// An object being read: a key taken is one that was understood, and what is left is kept as it was.
    fileprivate struct Row {
        var rest: RecipeJSON.Object

        init(_ object: RecipeJSON.Object) { rest = object }

        init?(_ json: RecipeJSON?) {
            guard let object = json?.objectValue else { return nil }
            rest = object
        }

        mutating func take<T>(_ key: String, _ read: (RecipeJSON) -> T?) -> T? {
            guard let raw = rest[key], let value = read(raw) else { return nil }
            rest[key] = nil
            return value
        }

        mutating func line(_ key: String, _ limit: Int) -> String? {
            take(key) { ItemFacts.line($0.stringValue, limit) }
        }

        mutating func word<T: RawRepresentable>(_ key: String, _ type: T.Type) -> T? where T.RawValue == String {
            take(key) { $0.stringValue.flatMap(T.init(rawValue:)) }
        }

        /// A number's text, when it is within `range`.
        mutating func number(_ key: String, _ range: ClosedRange<Double>) -> String? {
            take(key) {
                guard case .number(let text) = $0, let value = Double(text), range.contains(value) else { return nil }
                return text
            }
        }

        mutating func when() -> When? {
            var copy = self
            guard let start = copy.take("start", \.stringValue) else { return nil }
            let end = copy.take("end", \.stringValue)
            let repeats = copy.take("repeats") { json -> Repeats? in
                guard let every = json["every"]?.intValue, let unit = json["unit"]?.stringValue else { return nil }
                return Repeats(every: every, unit: unit).usable
            }
            let zone = copy.take("zone") { $0.stringValue.flatMap { BookingShape.isZone($0) ? $0 : nil } }
            var when = When(start: start, end: end, zone: zone, repeats: repeats)
            // An end that isn't text, or words that disagree with the date, make it unreadable, not shorter.
            guard copy.rest["end"] == nil, when.isValid else { return nil }
            // A time that can't be read, or that isn't needed, stays as it was.
            for key in [\When.time, \When.endTime] {
                var timed = when
                timed[keyPath: key] = copy.rest[key == \.time ? "time" : "endTime"]?.stringValue
                if timed.isValid { when = timed }
            }
            if when.time != nil { copy.rest["time"] = nil }
            if when.endTime != nil { copy.rest["endTime"] = nil }
            if let exact = copy.rest["exact"] {
                guard exact.stringValue == when.first?.exact.rawValue else { return nil }
                copy.rest["exact"] = nil
            }
            self = copy
            return when
        }
    }

    /// One line of plain text (`BookingShape.clean`), at most `limit` characters (code points).
    static func line(_ text: String?, _ limit: Int) -> String? { BookingShape.clean(text, limit: limit) }

    /// 1 to 24 ASCII letters, digits, "-" or "_".
    private static func id(_ text: String) -> String? {
        let bytes = text.utf8
        guard (1...24).contains(bytes.count), bytes.allSatisfy({
            (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || $0 == 45 || $0 == 95
        }) else { return nil }
        return text
    }

    private static func free(_ prefix: String, _ taken: Set<String>) -> String {
        var number = 1
        while taken.contains("\(prefix)\(number)") { number += 1 }
        return "\(prefix)\(number)"
    }

    /// Each concept once, compared without case or accents.
    static func concepts(_ list: [String]) -> [String] {
        var seen: Set<String> = []
        return Array(list.compactMap { line($0, 40) }.filter { seen.insert(plain($0)).inserted }.prefix(maxConcepts))
    }

    /// For comparing labels, concepts and values: `BookingShape.words`, or the text itself when it has no letters.
    static func plain(_ text: String) -> String {
        let words = BookingShape.words(text, limit: 500)
        return words.isEmpty ? text.decomposedStringWithCanonicalMapping : words
    }

    /// "-12.50": up to 15 digits, then up to 9 decimals.
    static func isDecimal(_ text: String) -> Bool {
        let digits = text.hasPrefix("-") ? text.dropFirst() : text[...]
        let parts = digits.utf8.split(separator: 46, omittingEmptySubsequences: false)
        return (1...2).contains(parts.count) && (1...15).contains(parts[0].count)
            && (parts.count == 1 || (1...9).contains(parts[1].count))
            && parts.allSatisfy { $0.allSatisfy { (48...57).contains($0) } }
    }

    static func isCurrency(_ text: String) -> Bool { text.utf8.count == 3 && text.utf8.allSatisfy { (65...90).contains($0) } }

    /// The address's own site, lower case. nil for anything but a plain http or https address: nothing that hides where it
    /// goes, such as a name before an "@".
    static func host(_ url: String) -> String? {
        let lower = url.lowercased()
        guard url.unicodeScalars.count <= 2000, let scheme = ["https://", "http://"].first(where: { lower.utf8.starts(with: $0.utf8) }),
              url.unicodeScalars.allSatisfy({ c in
                  let v = c.value
                  return v > 0x20 && !(0x7F...0xA0).contains(v) && !(0x2000...0x200F).contains(v) && !(0x2028...0x202F).contains(v)
                      && !(0x2060...0x206F).contains(v) && v != 0x3000 && v != 0xFEFF && !["\\", "\"", "<", ">"].contains(c)
              }) else { return nil }
        let rest = lower.unicodeScalars.dropFirst(scheme.unicodeScalars.count)
        let authority = rest.prefix { !["/", "?", "#"].contains($0) }
        guard !authority.contains("@"), !authority.contains("%") else { return nil }
        let host = String(String.UnicodeScalarView(authority.prefix { $0 != ":" }))
        return host.isEmpty || host.hasPrefix(".") ? nil : host
    }

    // MARK: - Writing

    private var json: RecipeJSON {
        var out = extra
        out["v"] = .int(Self.version)
        func put(_ key: String, _ value: RecipeJSON?) { if let value { out[key] = value } }
        put("type", type.map(RecipeJSON.string))
        put("look", look.map { .string($0.rawValue) })
        put("concepts", concepts.isEmpty ? nil : .array(concepts.map(RecipeJSON.string)))
        put("summary", summary.map(RecipeJSON.string))
        put("source", source.map(RecipeJSON.object))
        if let status {
            put("status", Self.object(status.extra, [("value", .string(status.value.rawValue)), ("basis", Self.word(status.basis))]))
        }
        for (key, rows) in [("fields", fields.map(\.json)), ("dates", dates.map(\.json)), ("places", places.map(\.json)),
                            ("links", links.map(\.json))] {
            let all = rows + (unread[key] ?? [])
            put(key, all.isEmpty ? nil : .array(all))
        }
        return .object(out)
    }

    /// The text to store, the same on every device; nil when it is over `maxBytes` as the server counts it.
    var stored: String? {
        let json = json
        let text = json.text
        return text.utf8.count + Self.separators(json) <= Self.maxBytes ? text : nil
    }

    /// Postgres writes `jsonb` with a space after each comma and colon, and counts them.
    private static func separators(_ json: RecipeJSON) -> Int {
        switch json {
        case .array(let items): max(0, items.count - 1) + items.reduce(0) { $0 + separators($1) }
        case .object(let object):
            max(0, object.sorted.count * 2 - 1) + object.sorted.reduce(0) { $0 + separators($1.value) }
        default: 0
        }
    }

    fileprivate static func object(_ extra: RecipeJSON.Object, _ pairs: [(String, RecipeJSON?)]) -> RecipeJSON {
        var out = extra
        for (key, value) in pairs where value != nil { out[key] = value }
        return .object(out)
    }

    fileprivate static func word<T: RawRepresentable>(_ value: T?) -> RecipeJSON? where T.RawValue == String {
        value.map { .string($0.rawValue) }
    }

    // MARK: - What the person did

    /// Adds a field, or changes the one with `id`. nil when it can't be read back, there is no room, or the old value is of a
    /// kind this version doesn't know.
    func setField(id: String? = nil, label: String, value: Value) -> ItemFacts? {
        var field = Field(id: "", label: label, kind: value.kind, value: value, basis: .you)
        if let id {
            guard let old = fields.first(where: { $0.id == id }), old.value != nil else { return nil }
            field.said = old.said
            field.extra = old.extra
            // The person's value: nothing is left to ask about it.
            (field.extra["or"], field.extra["amount"]) = (nil, nil)
        }
        return putting(field, id: id, in: \.fields)
    }

    func setDate(id: String? = nil, role: DateRole, when: When) -> ItemFacts? {
        let old = dates.first { $0.id == id }
        var extra = old?.extra ?? .init()
        (extra["or"], extra["ask"]) = (nil, nil)
        let date = DateFact(id: "", role: role, when: when, basis: .you, said: old?.said, extra: extra)
        return putting(date, id: id, in: \.dates)
    }

    /// `place`'s own id and basis are ignored.
    func setPlace(id: String? = nil, _ place: Place) -> ItemFacts? {
        var place = place
        place.basis = .you
        return putting(place, id: id, in: \.places)
    }

    func addLink(_ url: String) -> ItemFacts? {
        putting(Link(id: "", url: url, from: .you), id: nil, in: \.links)
    }

    /// nil or blank clears it.
    func setType(_ text: String?) -> ItemFacts { with { $0.type = Self.line(text, 60) } }
    func setSummary(_ text: String?) -> ItemFacts { with { $0.summary = Self.line(text, 280) } }
    func setConcepts(_ list: [String]) -> ItemFacts { with { $0.concepts = Self.concepts(list) } }
    func setLook(_ look: Look?) -> ItemFacts { with { $0.look = look } }
    func setStatus(_ status: Status) -> ItemFacts {
        with { $0.status = StatusFact(value: status, basis: .you, extra: self.status?.extra ?? .init()) }
    }

    /// The person says a value is right as it stands.
    func confirm(_ part: String) -> ItemFacts {
        with { facts in
            for i in facts.fields.indices where "fields:\(facts.fields[i].id)" == part {
                (facts.fields[i].basis, facts.fields[i].extra["or"]) = (.you, nil)
            }
            for i in facts.dates.indices where "dates:\(facts.dates[i].id)" == part {
                (facts.dates[i].basis, facts.dates[i].extra["or"], facts.dates[i].extra["ask"]) = (.you, nil, nil)
            }
            for i in facts.places.indices where "places:\(facts.places[i].id)" == part { facts.places[i].basis = .you }
            if part == "status" { facts.status?.basis = .you }
        }
    }

    /// The person's answer to a date that can be read two ways: the first reading, or the `other`. nil: there is no such part.
    func choose(_ part: String, other wanted: Bool) -> ItemFacts? {
        if !wanted { return confirm(part) }
        if let date = dates.first(where: { "dates:\($0.id)" == part }), let when = Self.other(date) {
            return setDate(id: date.id, role: date.role ?? .unknown, when: when)
        }
        if let field = fields.first(where: { "fields:\($0.id)" == part }), let when = Self.other(field) {
            return setField(id: field.id, label: field.label, value: .date(when))
        }
        return nil
    }

    func remove(_ part: String) -> ItemFacts {
        with { facts in
            switch part {
            case "type": facts.type = nil
            case "look": facts.look = nil
            case "concepts": facts.concepts = []
            case "summary": facts.summary = nil
            case "status": facts.status = nil
            default:
                facts.fields.removeAll { "fields:\($0.id)" == part }
                facts.dates.removeAll { "dates:\($0.id)" == part }
                facts.places.removeAll { "places:\($0.id)" == part }
                facts.links.removeAll { "links:\($0.id)" == part }
            }
        }
    }

    private func with(_ change: (inout ItemFacts) -> Void) -> ItemFacts {
        var out = self
        change(&out)
        return out
    }

    /// `row`, checked by writing it and reading it back, so a person's value obeys the same rules as a source's.
    private func putting<T: FactRow>(_ row: T, id: String?, in list: WritableKeyPath<ItemFacts, [T]>) -> ItemFacts? {
        var out = self
        let rows = self[keyPath: list]
        guard var json = Row(row.json) else { return nil }
        json.rest["id"] = nil
        if let id {
            guard let index = rows.firstIndex(where: { $0.id == id }), let checked = T(id, &json), checked.isWhole(row)
            else { return nil }
            out[keyPath: list][index] = checked
        } else {
            guard rows.count + (unread[T.list]?.count ?? 0) < T.limit,
                  let checked = T(Self.free(T.prefix, Set(rows.map(\.id))), &json), checked.isWhole(row) else { return nil }
            out[keyPath: list].append(checked)
        }
        return out
    }

    // MARK: - A new reading of the same thing

    nonisolated struct Change: Codable, Equatable, Sendable {
        /// The part's name in the merged value; for `leftOut`, in the reading.
        var part: String
        /// added, replaced, kept (the item's own value stands: the person set it, or it is better known) or leftOut (no room).
        var what: String
        /// The part's name in the reading.
        var from: String
    }

    nonisolated struct Merge: Equatable, Sendable {
        var facts: ItemFacts
        var changes: [Change]
    }

    /// The item with what `reading` adds. A value the person set is never replaced, nor one by a weaker one. One value takes
    /// another's place only when it is plain which: the same label or role, once on each side. A date inside a range the item
    /// has (one evening of a run) is added beside it. What the item is, its summary and its concepts are only filled in.
    /// With `choosing`, only those of the reading's parts are taken, each in place of the item's own value if there is one: the
    /// person chose them (`ItemDetailsLayout.offer`).
    func merge(_ reading: ItemFacts, choosing: Set<String>? = nil) -> Merge {
        var out = self
        var changes: [Change] = []
        func fill<V>(_ part: String, _ mine: inout V?, _ theirs: V?) {
            guard mine == nil, let theirs, choosing?.contains(part) ?? true else { return }
            mine = theirs
            changes.append(Change(part: part, what: "added", from: part))
        }
        fill("type", &out.type, reading.type)
        fill("look", &out.look, reading.look)
        fill("summary", &out.summary, reading.summary)
        if out.concepts.isEmpty && !reading.concepts.isEmpty && choosing?.contains("concepts") ?? true {
            out.concepts = reading.concepts
            changes.append(Change(part: "concepts", what: "added", from: "concepts"))
        }
        if let theirs = reading.status {
            let new = StatusFact(value: theirs.value, basis: Self.asRead(theirs.basis), extra: theirs.extra)
            if let mine = out.status {
                if mine.value != new.value {
                    let wins = choosing?.contains("status") ?? Self.wins(new.basis, over: mine.basis)
                    if wins { out.status = StatusFact(value: new.value, basis: mine.basis == .you ? .you : new.basis, extra: new.extra) }
                    changes.append(Change(part: "status", what: wins ? "replaced" : "kept", from: "status"))
                } else if Self.wins(new.basis, over: mine.basis) {
                    out.status?.basis = new.basis
                }
            } else {
                fill("status", &out.status, new)
            }
        }
        mergeRows(&out.fields, reading.fields, choosing, &changes)
        mergeRows(&out.dates, reading.dates, choosing, &changes)
        mergeRows(&out.places, reading.places, choosing, &changes)
        mergeRows(&out.links, reading.links, choosing, &changes)
        if out.source == nil { out.source = reading.source }
        for (key, value) in reading.extra.sorted where out.extra[key] == nil { out.extra[key] = value }
        // Too much for one item: it stays as it was.
        guard out.stored != nil else { return Merge(facts: self, changes: [Change(part: "all", what: "leftOut", from: "all")]) }
        return Merge(facts: out, changes: changes)
    }

    /// Only the person can say `you`, and a reading isn't the person.
    fileprivate static func asRead(_ basis: Basis?) -> Basis? { basis == .you ? .guessed : basis }

    private static func wins(_ new: Basis?, over old: Basis?) -> Bool {
        old != .you && (new ?? .guessed).strength >= (old ?? .guessed).strength
    }

    private func mergeRows<T: FactRow>(_ mine: inout [T], _ theirs: [T], _ choosing: Set<String>?, _ changes: inout [Change]) {
        let limit = T.limit - (unread[T.list]?.count ?? 0)
        let theirs = theirs.map(\.asReading)
        let count = mine.count
        var free = Set(mine.indices)
        var waiting: [T] = []
        for row in theirs {
            // The same value again: at most it is better known now.
            guard let same = mine.indices.first(where: { $0 < count && free.contains($0) && mine[$0].says(row) }) else {
                waiting.append(row)
                continue
            }
            free.remove(same)
            if mine[same].basis != row.basis && Self.wins(row.basis, over: mine[same].basis) { mine[same].basis = row.basis }
        }
        for row in waiting {
            let from = "\(T.list):\(row.id)"
            let chosen = choosing?.contains(from)
            let rivals = waiting.filter { $0.group == row.group }.count
            let olds = free.filter { mine[$0].group == row.group }
            if rivals == 1, olds.count == 1, let old = olds.first, row.group != nil, !row.isInside(mine[old]) {
                free.remove(old)
                let (id, basis) = (mine[old].id, mine[old].basis)
                let replaces = chosen ?? Self.wins(row.basis, over: basis)
                if replaces {
                    mine[old] = row
                    mine[old].id = id
                    // What the person set, they changed: it is still theirs.
                    if basis == .you { mine[old].basis = .you }
                }
                changes.append(Change(part: "\(T.list):\(id)", what: replaces ? "replaced" : "kept", from: from))
            } else if chosen == false {
                continue
            } else if mine.count < limit {
                var new = row
                new.id = Self.free(T.prefix, Set(mine.map(\.id)))
                mine.append(new)
                changes.append(Change(part: "\(T.list):\(new.id)", what: "added", from: from))
            } else {
                changes.append(Change(part: from, what: "leftOut", from: from))
            }
        }
    }

    // MARK: - What to show

    /// Which kind of value it is and its parts. The view chooses the words, the formats and the direction.
    nonisolated struct Shown: Codable, Equatable, Sendable {
        var id: String
        var label: String
        /// text, number, money, flag, date, link, place, choice, or `said`: the source's own words, for a value that can't be
        /// read. That one can't be edited.
        var kind: String
        var text: String?
        var number: String?
        var unit: String?
        /// For `MinorUnits.text`.
        var minor: Int64?
        var currency: String?
        var per: String?
        var flag: Bool?
        var when: ShownWhen?
        var url: String?
        /// Shown for a link, so the person sees where it goes.
        var host: String?
        /// sure, seen (in the picture, not printed) or guess.
        var known: String
        var editable: Bool
    }

    nonisolated struct ShownWhen: Codable, Equatable, Sendable {
        var start: Moment
        var end: Moment?
        /// The largest part the two ends don't share: year, month, day or minute. A view can write "17–20 December 2026".
        var differs: String?
        var zone: String?
        var repeats: Repeats?
    }

    /// nil when there is nothing that can be shown.
    static func shown(_ field: Field) -> Shown? {
        var out = Shown(id: field.id, label: field.label, kind: field.value?.kind ?? "said", known: known(field.basis),
                        editable: field.value != nil)
        switch field.value {
        case .text(let text), .place(let text), .choice(let text): out.text = text
        case .number(let number, let unit): (out.number, out.unit) = (number, unit)
        case .money(let minor, let currency, let per): (out.minor, out.currency, out.per) = (minor, currency, per)
        case .flag(let flag): out.flag = flag
        case .date(let when): out.when = shown(when)
        case .link(let url): (out.url, out.host) = (url, host(url))
        case nil:
            guard let said = field.said else { return nil }
            out.text = said
        }
        return out
    }

    /// What the printed words of a date can also mean ("03/04/2027"), while it is only a guess: ask which. The person's answer is
    /// `confirm` or `setDate`, and nothing acts on the date before that.
    static func other(_ date: DateFact) -> When? { other(date.when, date.basis, date.extra) }
    static func other(_ field: Field) -> When? {
        guard case .date(let when) = field.value else { return nil }
        return other(when, field.basis, field.extra)
    }
    private static func other(_ when: When, _ basis: Basis?, _ extra: RecipeJSON.Object) -> When? {
        guard basis == .guessed, let start = extra["or"]?["start"]?.stringValue else { return nil }
        let isBare = When.moment(start)?.exact == .dayNoYear
        let other = When(start: start, end: extra["or"]?["end"]?.stringValue, time: isBare ? when.time : nil,
                         endTime: isBare ? when.endTime : nil, zone: when.zone, repeats: when.repeats)
        return other.isValid && other != when ? other : nil
    }

    /// A guessed date with no second reading: its weekday isn't that day's, so the person is asked to look.
    static func isDoubtful(_ date: DateFact) -> Bool { date.basis == .guessed && other(date) == nil }
    static func isDoubtful(_ field: Field) -> Bool {
        if case .date = field.value { field.basis == .guessed && other(field) == nil } else { false }
    }

    static func shown(_ when: When) -> ShownWhen? {
        guard let start = when.first else { return nil }
        let end = (when.end ?? when.start) == when.start && when.endTime == nil ? nil : when.last
        return ShownWhen(start: start, end: end, differs: end.map { end in
            start.year != end.year ? "year" : start.month != end.month ? "month" : start.day != end.day ? "day" : "minute"
        }, zone: when.zone, repeats: when.repeats)
    }

    static func known(_ basis: Basis?) -> String {
        switch basis ?? .guessed {
        case .printed, .checked, .you: "sure"
        case .seen: "seen"
        case .guessed: "guess"
        }
    }

    // MARK: - Search, sorting and filters

    /// Everything a search can find, as plain words. Slow enough to keep beside the item; `matches` reads it.
    var searchText: String {
        var parts: [String?] = [type, summary] + concepts
        for field in fields {
            parts += [field.label, field.said]
            switch field.value {
            case .text(let text), .place(let text), .choice(let text): parts.append(text)
            case .number(let number, let unit): parts += [number, unit]
            case .money(_, let currency, let per): parts += [currency, per]
            case .link(let url): parts.append(Self.host(url))
            case .date(let when): parts += [when.start, when.end]
            case .flag, nil: break
            }
        }
        for date in dates { parts += [date.said, date.when.start, date.when.end] }
        for place in places { parts += [place.name, place.address, place.said] }
        parts += links.map { Self.host($0.url) }
        return parts.compactMap { $0.map { BookingShape.words($0, limit: 500) } }.filter { !$0.isEmpty }.joined(separator: " ")
    }

    /// Every word of the query is in the text, anywhere: some languages put no spaces between words.
    static func matches(_ query: String, in searchText: String) -> Bool {
        let words = BookingShape.words(query).utf8.split(separator: 32).map(Array.init)
        guard !words.isEmpty else { return false }
        // Byte by byte: `range(of:)` skips a letter that joins the one after it.
        let text = Array(searchText.utf8)
        return words.allSatisfy { memmem(text, text.count, $0, $0.count) != nil }
    }

    nonisolated enum SortBy: Equatable, Sendable {
        case type, status, date
        /// By label.
        case field(String)
    }

    /// Text to sort by, lowest first by bytes (`utf8`); nil has nothing to sort by and goes last either way. Amounts sort
    /// within a currency, and numbers within a unit.
    func sortKey(by: SortBy) -> String? {
        switch by {
        case .type: return type.map(Self.plain)
        case .status: return String(Status.allCases.firstIndex(of: status?.value ?? .saved)!)
        case .date:
            return dates.compactMap { $0.role == .unknown || $0.role == nil ? nil : Self.sortKey($0.when) }
                .min { $0.utf8.lexicographicallyPrecedes($1.utf8) }
        case .field(let name):
            let label = Self.plain(name)
            return fields.first { Self.plain($0.label) == label }.flatMap(Self.sortKey)
        }
    }

    static func sortKey(_ field: Field) -> String? {
        switch field.value {
        case .number(let number, let unit): "0 \(unit.map(plain) ?? "") \(sortKey(number))"
        case .money(let minor, let currency, _): "1 \(currency) \(sortKey(String(minor)))"
        case .date(let when): sortKey(when).map { "2 \($0)" }
        case .flag(let flag): flag ? "3 0" : "3 1"
        case .text(let text), .place(let text), .choice(let text): "4 \(plain(text))"
        case .link(let url): "4 \(host(url) ?? "")"
        case nil: field.said.map { "4 \(plain($0))" }
        }
    }

    /// Digits padded to one length, so text order is number order; a negative number's digits are turned round.
    private static func sortKey(_ decimal: String) -> String {
        let negative = decimal.hasPrefix("-")
        let parts = decimal.drop { $0 == "-" }.split(separator: ".")
        let whole = String(parts[0]), rest = parts.count > 1 ? String(parts[1]) : ""
        let digits = String(repeating: "0", count: max(0, 19 - whole.count)) + whole + rest
            + String(repeating: "0", count: max(0, 9 - rest.count))
        guard negative, digits.contains(where: { $0 != "0" }) else { return "1\(digits)" }
        return "0" + String(decoding: digits.utf8.map { 105 - $0 }, as: UTF8.self)
    }

    /// The written date sorts as it stands; one with no year has no place in time.
    private static func sortKey(_ when: When) -> String? { when.first?.exact == .dayNoYear ? nil : when.start }

    /// Everything asked for must hold; an absent part asks for nothing.
    nonisolated struct Filter: Codable, Equatable, Sendable {
        /// Any of these, as a concept or as what the item is.
        var concepts: [String]?
        /// Has a field with this label…
        var field: String?
        /// …holding these words.
        var value: String?
        /// Any of these. An item with no status counts as saved.
        var statuses: [String]?
        /// Any date of these roles (all but unknown when absent) touching these days, "YYYY-MM-DD", both included.
        var roles: [String]?
        var from: String?
        var to: String?
    }

    func fits(_ filter: Filter) -> Bool {
        if let wanted = filter.concepts {
            let mine = Set((concepts + [type].compactMap { $0 }).map(Self.plain))
            guard wanted.contains(where: { mine.contains(Self.plain($0)) }) else { return false }
        }
        if let label = filter.field.map(Self.plain) {
            let found = fields.filter { Self.plain($0.label) == label }
            guard found.contains(where: { field in
                guard let value = filter.value else { return true }
                var only = ItemFacts()
                only.fields = [field]
                return Self.matches(value, in: only.searchText)
            }) else { return false }
        }
        if let statuses = filter.statuses, !statuses.contains((status?.value ?? .saved).rawValue) { return false }
        if filter.roles != nil || filter.from != nil || filter.to != nil {
            let from = filter.from.map(CivilDate.day), to = filter.to.map(CivilDate.day)
            // A day that isn't one finds nothing, not everything.
            if from == .some(nil) || to == .some(nil) { return false }
            guard dates.contains(where: { date in
                guard let role = date.role, role != .unknown, filter.roles?.contains(role.rawValue) ?? true,
                      let days = date.when.days else { return false }
                return days.upperBound >= (from ?? nil) ?? .min && days.lowerBound <= (to ?? nil) ?? .max
            }) else { return false }
        }
        return true
    }

    // MARK: - Sharing

    /// The parts that may go to a shared list, for the person to choose from: never where the photo was taken.
    var shareableParts: [String] {
        var out: [String] = []
        if type != nil { out.append("type") }
        if look != nil { out.append("look") }
        if !concepts.isEmpty { out.append("concepts") }
        if summary != nil { out.append("summary") }
        out += fields.filter { Self.shown($0) != nil }.map { "fields:\($0.id)" }
        out += dates.map { "dates:\($0.id)" }
        out += places.filter { $0.role == .shows || $0.role == .event }.map { "places:\($0.id)" }
        out += links.map { "links:\($0.id)" }
        if status != nil { out.append("status") }
        return out
    }

    /// Only the parts in `keep`, and in them only what a preview shows: no source, no quotes, no key this version doesn't know,
    /// and nothing of the camera's position.
    func sharedCopy(keep: Set<String>) -> ItemFacts {
        let kept = keep.intersection(shareableParts)
        var out = ItemFacts()
        if kept.contains("type") { out.type = type }
        if kept.contains("look") { out.look = look }
        if kept.contains("concepts") { out.concepts = concepts }
        if kept.contains("summary") { out.summary = summary }
        if kept.contains("status"), let status { out.status = StatusFact(value: status.value, basis: status.basis) }
        out.fields = fields.filter { kept.contains("fields:\($0.id)") }.map {
            // A value that can't be read is seen as its own words, so those are what is shared.
            Field(id: $0.id, label: $0.label, kind: $0.value == nil ? "text" : $0.kind, value: $0.value ?? $0.said.map(Value.text),
                  basis: $0.basis)
        }
        out.dates = dates.filter { kept.contains("dates:\($0.id)") }.map {
            DateFact(id: $0.id, role: $0.role ?? .unknown, when: $0.when, basis: $0.basis)
        }
        out.places = places.filter { kept.contains("places:\($0.id)") }.map {
            Place(id: $0.id, role: $0.role, name: $0.name, address: $0.address, lat: $0.lat, lon: $0.lon, maps: $0.maps, basis: $0.basis)
        }
        out.links = links.filter { kept.contains("links:\($0.id)") }.map { Link(id: $0.id, url: $0.url, from: $0.from) }
        return out
    }
}

// MARK: - Dates

nonisolated extension ItemFacts.Repeats {
    var usable: Self? { (1...999).contains(every) && ["day", "week", "month", "year"].contains(unit) ? self : nil }
}

nonisolated extension ItemFacts.When {
    var first: ItemFacts.Moment? { Self.moment(start, time) }
    var last: ItemFacts.Moment? { Self.moment(end ?? start, end == nil ? endTime ?? time : endTime) }

    /// Both ends are real, equally exact and in order. With no year known, an end before the start is in the next year.
    var isValid: Bool {
        guard let first, repeats == nil || repeats?.usable != nil, zone.map(BookingShape.isZone) ?? true else { return false }
        guard time == nil || first.exact == .dayNoYear, endTime == nil || time != nil,
              [time, endTime].allSatisfy({ $0.map { $0.utf8.count == 5 && CivilDate.minutes($0) != nil } ?? true }) else { return false }
        guard let end else { return true }
        return Self.moment(end)?.exact == first.exact && (first.exact == .dayNoYear || !end.utf8.lexicographicallyPrecedes(start.utf8))
    }

    /// The first and last day it touches (`CivilDate`), nil with no year.
    var days: ClosedRange<Int>? {
        guard let first, let last, let from = Self.day(first, last: false), let to = Self.day(last, last: true), from <= to
        else { return nil }
        return from...to
    }

    /// The day of a moment, or the first or last day of its month or year.
    static func day(_ m: ItemFacts.Moment, last: Bool) -> Int? {
        guard let year = m.year else { return nil }
        let month = m.month ?? (last ? 12 : 1)
        return CivilDate.day(year, month, m.day ?? (last ? CivilDate.length(month, of: year) : 1))
    }

    /// `text`, with the time that stands beside it.
    private static func moment(_ text: String, _ time: String?) -> ItemFacts.Moment? {
        var moment = moment(text)
        if let time { moment?.minute = CivilDate.minutes(time) }
        return moment
    }

    static func moment(_ text: String) -> ItemFacts.Moment? {
        let b = Array(text.utf8)
        func number(_ from: Int, _ count: Int) -> Int? {
            var value = 0
            for byte in b[from..<(from + count)] {
                guard (48...57).contains(byte) else { return nil }
                value = value * 10 + Int(byte - 48)
            }
            return value
        }
        if b.count == 7, b[0] == 45, b[1] == 45, b[4] == 45 {
            // 29 February is a real day of some year.
            guard let month = number(2, 2), let day = number(5, 2), CivilDate.day(2000, month, day) != nil else { return nil }
            return .init(month: month, day: day, exact: .dayNoYear)
        }
        guard [4, 7, 10, 16].contains(b.count), let year = number(0, 4), year > 0 else { return nil }
        if b.count == 4 { return .init(year: year, exact: .year) }
        guard b[4] == 45, let month = number(5, 2), (1...12).contains(month) else { return nil }
        if b.count == 7 { return .init(year: year, month: month, exact: .month) }
        guard b[7] == 45, let day = number(8, 2), CivilDate.day(year, month, day) != nil else { return nil }
        if b.count == 10 { return .init(year: year, month: month, day: day, exact: .day) }
        guard b[10] == 84, let minute = CivilDate.minutes(String(decoding: b[11...], as: UTF8.self)) else { return nil }
        return .init(year: year, month: month, day: day, minute: minute, exact: .minute)
    }

    fileprivate var pairs: [(String, RecipeJSON?)] {
        [("start", .string(start)), ("end", end.map(RecipeJSON.string)), ("exact", ItemFacts.word(first?.exact)),
         ("time", time.map(RecipeJSON.string)), ("endTime", endTime.map(RecipeJSON.string)), ("zone", zone.map(RecipeJSON.string)),
         ("repeats", repeats.map { .object(.init([("every", .int($0.every)), ("unit", .string($0.unit))])) })]
    }
}

// MARK: - The rows of each list

/// What merging and editing need of a row.
nonisolated private protocol FactRow {
    /// Its list's key, what new ids start with, and how many there may be.
    static var list: String { get }
    static var prefix: String { get }
    static var limit: Int { get }
    /// nil when it can't be read. What was understood is taken out of `row`.
    init?(_ id: String, _ row: inout ItemFacts.Row)
    var id: String { get set }
    var basis: ItemFacts.Basis? { get set }
    var json: RecipeJSON { get }
    /// Rows that say the same kind of thing; nil never takes another's place.
    var group: String? { get }
    /// The same thing as `other` says.
    func says(_ other: Self) -> Bool
    /// One day of the range `other` is.
    func isInside(_ other: Self) -> Bool
    /// Read back, nothing the person gave as `original` was dropped.
    func isWhole(_ original: Self) -> Bool
    /// As a reading may say it.
    var asReading: Self { get }
}

nonisolated extension FactRow {
    func isInside(_ other: Self) -> Bool { false }
    var asReading: Self {
        var out = self
        out.basis = ItemFacts.asRead(basis)
        return out
    }
}

nonisolated extension ItemFacts.Field: FactRow {
    fileprivate static var list: String { "fields" }
    fileprivate static var prefix: String { "f" }
    fileprivate static var limit: Int { ItemFacts.maxFields }

    fileprivate init?(_ id: String, _ row: inout ItemFacts.Row) {
        guard let label = row.line("label", 40), let kind = row.line("kind", 24) else { return nil }
        (self.id, self.label, self.kind) = (id, label, kind)
        switch kind {
        case "text": value = row.line("text", 500).map(ItemFacts.Value.text)
        case "place": value = row.line("text", 500).map(ItemFacts.Value.place)
        case "choice": value = row.line("text", 500).map(ItemFacts.Value.choice)
        case "number":
            if let number = row.take("number", { $0.stringValue.flatMap { ItemFacts.isDecimal($0) ? $0 : nil } }) {
                value = .number(number, unit: row.line("unit", 40))
            }
        case "money":
            let minor = row.rest["minor"]?.intValue, currency = row.rest["currency"]?.stringValue
            if let minor, let currency, minor.magnitude <= 9_007_199_254_740_991, ItemFacts.isCurrency(currency) {
                (row.rest["minor"], row.rest["currency"]) = (nil, nil)
                value = .money(minor: Int64(minor), currency: currency, per: row.line("per", 40))
            }
        case "flag": value = row.take("flag", \.boolValue).map(ItemFacts.Value.flag)
        case "date": value = row.when().map(ItemFacts.Value.date)
        case "link":
            value = row.take("url") { $0.stringValue.flatMap { ItemFacts.host($0) == nil ? nil : $0 } }.map(ItemFacts.Value.link)
        default: value = nil
        }
        basis = row.word("basis", ItemFacts.Basis.self)
        said = row.line("said", 200)
        extra = row.rest
    }

    fileprivate var json: RecipeJSON {
        var pairs: [(String, RecipeJSON?)] = [
            ("id", .string(id)), ("label", .string(label)), ("kind", .string(kind)), ("basis", ItemFacts.word(basis)),
            ("said", said.map(RecipeJSON.string)),
        ]
        switch value {
        case .text(let text), .place(let text), .choice(let text): pairs.append(("text", .string(text)))
        case .number(let number, let unit): pairs += [("number", .string(number)), ("unit", unit.map(RecipeJSON.string))]
        case .money(let minor, let currency, let per):
            pairs += [("minor", .number(String(minor))), ("currency", .string(currency)), ("per", per.map(RecipeJSON.string))]
        case .flag(let flag): pairs.append(("flag", .bool(flag)))
        case .date(let when): pairs += when.pairs
        case .link(let url): pairs.append(("url", .string(url)))
        case nil: break
        }
        return ItemFacts.object(extra, pairs)
    }

    fileprivate var group: String? { ItemFacts.plain(label) }

    fileprivate func says(_ other: Self) -> Bool {
        guard group == other.group else { return false }
        switch (value, other.value) {
        case (.text(let a), .text(let b)), (.place(let a), .place(let b)), (.choice(let a), .choice(let b)):
            return ItemFacts.plain(a) == ItemFacts.plain(b)
        case (.number(let a, let u), .number(let b, let v)): return a == b && ItemFacts.plain(u ?? "") == ItemFacts.plain(v ?? "")
        case (.money(let a, let c, let p), .money(let b, let d, let q)):
            return a == b && c == d && ItemFacts.plain(p ?? "") == ItemFacts.plain(q ?? "")
        case (nil, nil): return kind == other.kind && ItemFacts.plain(said ?? "") == ItemFacts.plain(other.said ?? "")
        default: return value == other.value
        }
    }

    fileprivate func isWhole(_ original: Self) -> Bool {
        if case .date = original.value { return value == original.value }
        return value != nil
    }
}

nonisolated extension ItemFacts.DateFact: FactRow {
    fileprivate static var list: String { "dates" }
    fileprivate static var prefix: String { "d" }
    fileprivate static var limit: Int { ItemFacts.maxDates }

    fileprivate init?(_ id: String, _ row: inout ItemFacts.Row) {
        guard let when = row.when() else { return nil }
        self.id = id
        self.when = when
        role = row.word("role", ItemFacts.DateRole.self)
        basis = row.word("basis", ItemFacts.Basis.self)
        said = row.line("said", 200)
        extra = row.rest
    }

    fileprivate var json: RecipeJSON {
        ItemFacts.object(extra, [("id", .string(id)), ("role", ItemFacts.word(role)), ("basis", ItemFacts.word(basis)),
                                 ("said", said.map(RecipeJSON.string))] + when.pairs)
    }

    fileprivate var group: String? { role == .unknown ? nil : role?.rawValue }
    fileprivate func says(_ other: Self) -> Bool { role == other.role && when == other.when }
    fileprivate func isInside(_ other: Self) -> Bool {
        guard let mine = when.days, let theirs = other.when.days, theirs.count > 1 else { return false }
        return mine.count < theirs.count && theirs.contains(mine.lowerBound) && theirs.contains(mine.upperBound)
    }
    fileprivate func isWhole(_ original: Self) -> Bool { when == original.when }
}

nonisolated extension ItemFacts.Place: FactRow {
    fileprivate static var list: String { "places" }
    fileprivate static var prefix: String { "p" }
    fileprivate static var limit: Int { ItemFacts.maxPlaces }

    fileprivate init?(_ id: String, _ row: inout ItemFacts.Row) {
        self.id = id
        role = row.word("role", ItemFacts.PlaceRole.self)
        name = row.line("name", 200)
        address = row.line("address", 300)
        var point = row
        if let lat = point.number("lat", -90...90), let lon = point.number("lon", -180...180) {
            (self.lat, self.lon) = (lat, lon)
            row = point
        }
        accuracy = row.number("accuracy", 0...100_000_000)
        at = row.line("at", 40)
        maps = row.line("maps", 200)
        basis = row.word("basis", ItemFacts.Basis.self)
        said = row.line("said", 200)
        extra = row.rest
        // A place with nothing to say where it is isn't one.
        if name == nil && address == nil && lat == nil && maps == nil { return nil }
    }

    fileprivate var json: RecipeJSON {
        ItemFacts.object(extra, [
            ("id", .string(id)), ("role", ItemFacts.word(role)), ("name", name.map(RecipeJSON.string)),
            ("address", address.map(RecipeJSON.string)), ("lat", lat.map(RecipeJSON.number)), ("lon", lon.map(RecipeJSON.number)),
            ("accuracy", accuracy.map(RecipeJSON.number)), ("at", at.map(RecipeJSON.string)), ("maps", maps.map(RecipeJSON.string)),
            ("basis", ItemFacts.word(basis)), ("said", said.map(RecipeJSON.string)),
        ])
    }

    fileprivate var group: String? { role?.rawValue }
    fileprivate func says(_ other: Self) -> Bool {
        role == other.role && name.map(ItemFacts.plain) == other.name.map(ItemFacts.plain)
            && address.map(ItemFacts.plain) == other.address.map(ItemFacts.plain) && lat == other.lat && lon == other.lon
    }
    fileprivate func isWhole(_ original: Self) -> Bool { lat == original.lat && lon == original.lon }
}

nonisolated extension ItemFacts.Link: FactRow {
    fileprivate static var list: String { "links" }
    fileprivate static var prefix: String { "l" }
    fileprivate static var limit: Int { ItemFacts.maxLinks }

    fileprivate init?(_ id: String, _ row: inout ItemFacts.Row) {
        guard let url = row.take("url", { $0.stringValue.flatMap { ItemFacts.host($0) == nil ? nil : $0 } }) else { return nil }
        (self.id, self.url) = (id, url)
        from = row.word("from", ItemFacts.LinkOrigin.self)
        extra = row.rest
    }

    fileprivate var json: RecipeJSON {
        ItemFacts.object(extra, [("id", .string(id)), ("url", .string(url)), ("from", ItemFacts.word(from))])
    }

    fileprivate var basis: ItemFacts.Basis? { get { nil } set {} }
    /// One address never stands for another.
    fileprivate var group: String? { nil }
    fileprivate func says(_ other: Self) -> Bool { url.utf8.elementsEqual(other.url.utf8) }
    fileprivate func isWhole(_ original: Self) -> Bool { true }
    fileprivate var asReading: Self {
        var out = self
        if from == .you { out.from = .shared }
        return out
    }
}
