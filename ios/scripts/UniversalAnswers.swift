//
//  UniversalAnswers.swift
//  ClearList
//
//  One JSON case in, one JSON answer out, for the rules for things of any kind. Compiled into ItemFactsLogicCheck.swift
//  (the vectors) and parity/ParityRun.swift (random inputs). Android's test classes answer the same way.
//

import Foundation

/// A value's JSON, as `JSONSerialization` reads it.
func encoded(_ value: some Encodable) -> Any {
    try! JSONSerialization.jsonObject(with: JSONEncoder().encode(value), options: .fragmentsAllowed)
}

func decoded<T: Decodable>(_ json: Any?, _ type: T.Type) -> T? {
    json.flatMap { try? JSONSerialization.data(withJSONObject: $0, options: .fragmentsAllowed) }
        .flatMap { try? JSONDecoder().decode(type, from: $0) }
}

/// The fields that are there.
func present(_ pairs: [String: Any?]) -> [String: Any] { pairs.compactMapValues { $0 } }

func jsonText(_ json: Any?) -> String? {
    json.map { String(decoding: try! JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys, .withoutEscapingSlashes]), as: UTF8.self) }
}

func readFacts(_ json: Any?) -> ItemFacts? {
    guard case .facts(let facts) = ItemFacts.read(jsonText(json)) else { return nil }
    return facts
}

enum ItemFactsAnswer {
    static func answer(_ input: [String: Any]) -> [String: Any] {
        switch ItemFacts.read(input["text"] as? String ?? jsonText(input["facts"])) {
        case .none: return ["reading": "none"]
        case .newer: return ["reading": "newer"]
        case .damaged: return ["reading": "damaged"]
        case .facts(let read): return answer(input, read)
        }
    }

    private static func answer(_ input: [String: Any], _ read: ItemFacts) -> [String: Any] {
        var facts = read
        var refused: [Int] = []
        for (index, op) in (input["you"] as? [[String: Any]] ?? []).enumerated() {
            if let next = apply(op, to: facts) { facts = next } else { refused.append(index) }
        }
        var changes: Any?
        if let reading = readFacts(input["merge"]) {
            let merge = facts.merge(reading)
            facts = merge.facts
            changes = encoded(merge.changes)
        }
        let text = facts.stored
        let search = facts.searchText
        let keep = input["keep"] as? [String]
        return present([
            "reading": "facts", "text": text, "facts": text.map { try! JSONSerialization.jsonObject(with: Data($0.utf8)) },
            "empty": facts.isEmpty, "refused": refused.isEmpty ? nil : refused, "changes": changes,
            "shown": facts.fields.compactMap(ItemFacts.shown).map(encoded),
            "dates": facts.dates.map { present(["id": $0.id, "role": $0.role?.rawValue, "when": ItemFacts.shown($0.when).map(encoded)]) },
            "search": search, "parts": facts.shareableParts,
            "shared": keep.map { try! JSONSerialization.jsonObject(with: Data((facts.sharedCopy(keep: Set($0)).stored ?? "{}").utf8)) },
            "sort": (input["sort"] as? [String]).map { $0.map { by in facts.sortKey(by: sortBy(by)) as Any? ?? NSNull() } },
            "fits": (input["filters"] as? [Any]).map { $0.map { facts.fits(decoded($0, ItemFacts.Filter.self)!) } },
            "found": (input["queries"] as? [String]).map { $0.map { ItemFacts.matches($0, in: search) } },
        ])
    }

    /// "type", "status", "date" or "field:Label".
    private static func sortBy(_ by: String) -> ItemFacts.SortBy {
        switch by {
        case "type": .type
        case "status": .status
        case "date": .date
        default: .field(String(by.dropFirst(6)))
        }
    }

    private static func apply(_ op: [String: Any], to facts: ItemFacts) -> ItemFacts? {
        let id = op["id"] as? String, text = op["text"] as? String
        switch op["op"] as! String {
        case "field": return facts.setField(id: id, label: op["label"] as! String, value: value(op["value"] as! [String: Any]))
        case "date": return facts.setDate(id: id, role: .init(rawValue: op["role"] as! String)!, when: when(op["when"] as! [String: Any]))
        case "place":
            return facts.setPlace(id: id, .init(id: "", role: .init(rawValue: op["role"] as! String)!, name: op["name"] as? String,
                                                address: op["address"] as? String, lat: op["lat"] as? String, lon: op["lon"] as? String))
        case "link": return facts.addLink(text!)
        case "type": return facts.setType(text)
        case "summary": return facts.setSummary(text)
        case "concepts": return facts.setConcepts(op["list"] as! [String])
        case "look": return facts.setLook(text.flatMap(ItemFacts.Look.init(rawValue:)))
        case "status": return facts.setStatus(.init(rawValue: text!)!)
        case "confirm": return facts.confirm(text!)
        case "remove": return facts.remove(text!)
        default: fatalError("unknown op \(op)")
        }
    }

    static func value(_ json: [String: Any]) -> ItemFacts.Value {
        let text = json["text"] as? String ?? ""
        switch json["kind"] as! String {
        case "text": return .text(text)
        case "place": return .place(text)
        case "choice": return .choice(text)
        case "number": return .number(json["number"] as! String, unit: json["unit"] as? String)
        case "money":
            return .money(minor: (json["minor"] as! NSNumber).int64Value, currency: json["currency"] as! String, per: json["per"] as? String)
        case "flag": return .flag(json["flag"] as! Bool)
        case "date": return .date(when(json))
        case "link": return .link(json["url"] as! String)
        default: fatalError("unknown kind \(json)")
        }
    }

    static func when(_ json: [String: Any]) -> ItemFacts.When {
        .init(start: json["start"] as! String, end: json["end"] as? String, zone: json["zone"] as? String,
              repeats: decoded(json["repeats"], ItemFacts.Repeats.self))
    }
}

enum ItemDatesAnswer {
    /// `now` and `since` are "2027-05-04T10:00Z"; so are the answers' times.
    static func answer(_ input: [String: Any]) -> [String: Any] {
        let zone = TimeZone(identifier: input["zone"] as? String ?? "Europe/London")!
        let now = epoch(input["now"] as! String)
        let facts = readFacts(input["facts"])!
        let reminders = ItemDates.reminders(
            item: input["item"] as? String ?? "i", facts: facts,
            settings: decoded(input["settings"], ReminderSettings.self) ?? ReminderSettings(),
            override: decoded(input["override"], ReminderOverride.self), closed: input["closed"] as? Bool ?? false,
            since: (input["since"] as? String).map(epoch) ?? now, now: now, zone: zone)
        return ["state": encoded(ItemDates.state(facts, now: now, zone: zone)),
                "ids": reminders.map(\.id), "times": reminders.map { utc($0.at) }, "kinds": reminders.map(\.kind),
                "reminders": reminders.map(encoded)]
    }

    static func epoch(_ text: String) -> Int {
        CivilDate.day(String(text.prefix(10)))! * 86_400 + CivilDate.minutes(String(text.dropFirst(11).prefix(5)))! * 60
    }

    private static func utc(_ at: Int) -> String {
        let day = (at - (at % 86_400 + 86_400) % 86_400) / 86_400, minute = (at - day * 86_400) / 60
        return "\(CivilDate.text(day))T\(minute / 600)\(minute / 60 % 10):\(minute % 60 / 10)\(minute % 10)Z"
    }
}
