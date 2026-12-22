//
//  UtilitiesItemFactsWire.swift
//  Clearlist
//
//  `list_items.facts` as it is kept and sent (ClearList V2 A12; android/docs/API_CONTRACT.md §19). Storage only: it
//  reads nothing inside the value but what must stay on the phone, so a value of a newer version travels unchanged.
//  Where a photo was taken (`places` with role `taken`) and which capture it came from (`source`) are never sent, and a
//  value arriving from the server keeps this device's own. A row for a shared list carries less still: only what a
//  preview shows (§19.2). The cases both phones run: ItemFactsWireVectors.json.
//

import Foundation

/// Whether the server has the two columns of 20270101100000. Until a row from it has named one, neither is sent, on
/// any path, a personal backup included (API_CONTRACT §19.3). Once seen it stays: not per account. Android:
/// `UniversalColumns`.
nonisolated enum UniversalColumns {
    static let key = "clearlist.universal.columns"
    /// For tests.
    @TaskLocal static var override: Bool?

    static var live: Bool { override ?? UserDefaults.standard.bool(forKey: key) }

    static func seen() {
        if !UserDefaults.standard.bool(forKey: key) { UserDefaults.standard.set(true, forKey: key) }
    }
}

nonisolated enum ItemFactsWire {
    /// The column's CHECK, counted as Postgres writes it: a space after each comma and colon.
    static let maxBytes = 16_384

    /// What a row only its owner reads gets (the personal backup): the same text whoever wrote it, without `source` or a
    /// taken place. Nil for none, for something that isn't a `facts` object, and for one too big to send (never cut).
    static func shared(_ text: String?) -> String? {
        guard UniversalColumns.live, var object = object(text) else { return nil }
        object["source"] = nil
        if case .array(let places)? = object["places"] {
            let kept = places.filter { !isTaken($0) }
            object["places"] = kept.isEmpty ? nil : .array(kept)
        }
        return bounded(.object(object))
    }

    /// What everyone on a shared list gets: `shared`, and of that only what a preview shows. No quote, nothing of the
    /// camera's position, no key this version doesn't know. A newer version's value can't be told apart, so it travels
    /// as it is.
    static func forList(_ text: String?) -> String? {
        guard let text = shared(text), let object = object(text), isCurrent(object) else { return shared(text) }
        var out = RecipeJSON.Object()
        out["v"] = object["v"]
        for key in ["type", "look", "summary"] { out[key] = scalar(object[key]) }
        if case .array(let words)? = object["concepts"] {
            let kept = words.filter { $0.stringValue != nil }
            if !kept.isEmpty { out["concepts"] = .array(kept) }
        }
        if let status = object["status"]?.objectValue { out["status"] = .object(only(status, ["value", "basis"])) }
        for (list, row) in [("fields", field), ("dates", date), ("places", place), ("links", link)] {
            guard case .array(let items)? = object[list] else { continue }
            let kept = items.compactMap { $0.objectValue.flatMap(row) }
            if !kept.isEmpty { out[list] = .array(kept.map(RecipeJSON.object)) }
        }
        return bounded(.object(out))
    }

    private static let when = ["start", "end", "time", "endTime", "zone", "exact"]

    private static func field(_ row: RecipeJSON.Object) -> RecipeJSON.Object? {
        let kind = row["kind"]?.stringValue ?? ""
        let values: [String] = switch kind {
        case "text", "place", "choice": ["text"]
        case "number": ["number", "unit"]
        case "money": ["minor", "currency", "per"]
        case "flag": ["flag"]
        case "date": when
        case "link": ["url"]
        default: []
        }
        var out = only(row, ["id", "label", "kind", "basis"] + values)
        if kind == "date" { out["repeats"] = repeats(row) }
        if let main = values.first, out[main] != nil { return out }
        // A value that can't be read is seen as its own words, so those are what is shared.
        guard let said = row["said"]?.stringValue else { return nil }
        out = only(row, ["id", "label", "basis"])
        out["kind"] = .string("text")
        out["text"] = .string(said)
        return out
    }

    private static func date(_ row: RecipeJSON.Object) -> RecipeJSON.Object? {
        var out = only(row, ["id", "role", "basis"] + when)
        out["repeats"] = repeats(row)
        return out
    }

    private static func place(_ row: RecipeJSON.Object) -> RecipeJSON.Object? {
        guard ["shows", "event"].contains(row["role"]?.stringValue ?? "") else { return nil }
        return only(row, ["id", "role", "name", "address", "lat", "lon", "maps", "basis"])
    }

    private static func link(_ row: RecipeJSON.Object) -> RecipeJSON.Object? { only(row, ["id", "url", "from"]) }

    private static func repeats(_ row: RecipeJSON.Object) -> RecipeJSON? {
        row["repeats"]?.objectValue.map { .object(only($0, ["every", "unit"])) }
    }

    /// The named keys, each only when it holds one value: nothing can hide inside one.
    private static func only(_ row: RecipeJSON.Object, _ keys: [String]) -> RecipeJSON.Object {
        var out = RecipeJSON.Object()
        for key in keys { out[key] = scalar(row[key]) }
        return out
    }

    private static func scalar(_ value: RecipeJSON?) -> RecipeJSON? {
        switch value {
        case .array, .object, nil: nil
        default: value
        }
    }

    /// The server's value with what this device keeps to itself put back: `source`, taken places, and for each row the
    /// list left as it was, this device's quotes and other unsent keys.
    static func keepingLocal(_ incoming: String, from local: String?) -> String {
        guard let mine = object(local), var result = object(incoming) else { return incoming }
        result["source"] = mine["source"]
        let sent = isCurrent(mine) && isCurrent(result) ? object(forList(local)) : nil
        if let sent {
            let known: Set = ["v", "type", "look", "concepts", "summary", "fields", "dates", "places", "links", "status", "source"]
            for (key, value) in mine.sorted where !known.contains(key) && result[key] == nil { result[key] = value }
            if let status = sent["status"], status == result["status"] { result["status"] = mine["status"] }
        }
        for list in ["fields", "dates", "places", "links"] {
            var rows = result[list]?.arrayValue ?? []
            let own = mine[list]?.arrayValue ?? []
            var sentIDs: Set<String> = []
            for row in sent?[list]?.arrayValue ?? [] {
                guard let id = row["id"]?.stringValue else { continue }
                sentIDs.insert(id)
                if let index = rows.firstIndex(of: row), let kept = own.first(where: { $0["id"]?.stringValue == id }) {
                    rows[index] = kept
                }
            }
            let taken = Set(rows.compactMap { $0["id"]?.stringValue })
            // Never sent, so nobody else can have removed it.
            rows += own.filter { row in
                if list == "places", isTaken(row) { return true }
                guard sent != nil, let id = row["id"]?.stringValue else { return false }
                return !sentIDs.contains(id) && !taken.contains(id)
            }
            if !rows.isEmpty { result[list] = .array(rows) }
        }
        return RecipeJSON.object(result).text
    }

    private static func isTaken(_ place: RecipeJSON) -> Bool { place["role"]?.stringValue == "taken" }

    private static func isCurrent(_ object: RecipeJSON.Object) -> Bool {
        if case .number(let version)? = object["v"] { return Double(version) == Double(ItemFacts.version) }
        return false
    }

    /// The request body's value: a JSON object, not its text.
    static func column(_ text: String) -> Any {
        (try? JSONSerialization.jsonObject(with: Data(text.utf8))) ?? NSNull()
    }

    /// A shared list row's value as `forList` writes it.
    static func text(_ remote: InboxJSON?) -> String? {
        guard let remote, remote != .null, let data = try? JSONEncoder().encode(remote) else { return nil }
        return forList(String(decoding: data, as: UTF8.self))
    }

    private static func object(_ text: String?) -> RecipeJSON.Object? {
        guard let text, !text.isEmpty,
              case .object(let object)? = RecipeJSON.parse(text, maxBytes: maxBytes * 4),
              case .number? = object["v"] else { return nil }
        return object
    }

    private static func bounded(_ json: RecipeJSON) -> String? {
        var separators = 0
        func written(_ value: RecipeJSON) -> RecipeJSON {
            switch value {
            case .number(let text):
                // "24.50", "2.45e1" and 24.5 are one number to the server, which writes it its own way.
                guard let number = Double(text), number.isFinite else { return value }
                return .number(number == number.rounded() && abs(number) < 9e15 ? String(Int64(number)) : "\(number)")
            case .array(let items):
                separators += max(0, items.count - 1)
                return .array(items.map(written))
            case .object(let object):
                let members = object.sorted
                separators += max(0, members.count * 2 - 1)
                return .object(RecipeJSON.Object(members.map { ($0.key, written($0.value) as RecipeJSON?) }))
            default: return value
            }
        }
        let text = written(json).text
        return text.utf8.count + separators <= maxBytes ? text : nil
    }
}
