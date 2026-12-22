//
//  UtilitiesItemFactsWire.swift
//  Clearlist
//
//  `list_items.facts` as it is kept and sent (ClearList V2 A12; android/docs/API_CONTRACT.md §19). Storage only: it
//  reads nothing inside the value but what must stay on the phone, so a value of a newer version travels unchanged.
//  Where a photo was taken (`places` with role `taken`) and which capture it came from (`source`) are never sent, and a
//  value arriving from the server keeps this device's own.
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

    /// What the server gets: the same text whoever wrote it, without `source` or a taken place. Nil for none, for
    /// something that isn't a `facts` object, and for one too big to send (never cut).
    static func shared(_ text: String?) -> String? {
        guard UniversalColumns.live, var object = object(text) else { return nil }
        object["source"] = nil
        if case .array(let places)? = object["places"] {
            let kept = places.filter { $0["role"]?.stringValue != "taken" }
            object["places"] = kept.isEmpty ? nil : .array(kept)
        }
        return bounded(.object(object))
    }

    /// The server's value with this device's `source` and taken places put back.
    static func keepingLocal(_ incoming: String, from local: String?) -> String {
        guard let mine = object(local), var result = object(incoming) else { return incoming }
        result["source"] = mine["source"]
        let taken = mine["places"]?.arrayValue?.filter { $0["role"]?.stringValue == "taken" } ?? []
        if !taken.isEmpty { result["places"] = .array((result["places"]?.arrayValue ?? []) + taken) }
        return RecipeJSON.object(result).text
    }

    /// The request body's value: a JSON object, not its text.
    static func column(_ text: String) -> Any {
        (try? JSONSerialization.jsonObject(with: Data(text.utf8))) ?? NSNull()
    }

    /// A row's value as `shared` writes it.
    static func text(_ remote: InboxJSON?) -> String? {
        guard let remote, remote != .null, let data = try? JSONEncoder().encode(remote) else { return nil }
        return shared(String(decoding: data, as: UTF8.self))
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
