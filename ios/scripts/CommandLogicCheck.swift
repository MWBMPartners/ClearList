//
//  CommandLogicCheck.swift
//  scripts/check-commands.sh compiles this with NativeCommand and runs it on macOS, with no simulator: every case in
//  `ClearlistTests/NativeCommandVectors.json` (Android's tests read the same file), then properties that must hold for
//  any sentence.
//

import Foundation

typealias JSON = [String: Any]

/// The app's `ListType` (ModelsEnums.swift) without its colours, which would drag in SwiftUI and the theme.
nonisolated enum ListType: String, Sendable { case grocery, todo, packing, gift, general }

@main
struct CommandLogicCheck {
    static var failures: [String] = []

    static func main() {
        let arguments = CommandLine.arguments
        guard arguments.count > 1, let data = FileManager.default.contents(atPath: arguments[1]),
              let file = (try? JSONSerialization.jsonObject(with: data)) as? JSON,
              let contexts = file["contexts"] as? JSON, let cases = file["cases"] as? [JSON] else {
            print("usage: command-logic-check <NativeCommandVectors.json>")
            exit(2)
        }
        for entry in cases {
            let name = entry["name"] as? String ?? ""
            let got = encode(NativeCommand.read(input(entry, contexts)))
            let expected = entry["expected"] as? JSON ?? [:]
            if !(got as NSDictionary).isEqual(expected as NSDictionary) {
                failures.append("\(name): \"\(entry["text"] ?? "")\"\n  expected \(text(expected))\n  got      \(text(got))")
            }
        }
        properties(cases, contexts)
        if failures.isEmpty {
            print("command-logic: \(cases.count) vector cases passed, and the properties")
            return
        }
        for failure in failures { print("FAIL \(failure)") }
        print("command-logic: \(failures.count) failure(s)")
        exit(1)
    }

    /// Whatever is typed: nothing crashes, nothing changes a view-only list, and only the list on screen is added to
    /// without asking.
    private static func properties(_ cases: [JSON], _ contexts: JSON) {
        let pieces = ["add", "to", "and", "\"", "'", ",", "tick", "remind me", "due", "next", "friday", "31st", "2", "kg",
                      "x", "Flat shopping", "toilet roll", "the", "list", "scale", "convert", "in", "how many days until",
                      "\u{202E}", "🍕", "é", "/", "-", ":", "5pm", "delete", "what's", "clashes", "$", "\u{E000}"]
        var seed: UInt64 = 7
        func random(_ below: Int) -> Int {
            seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Int((seed >> 33) % UInt64(below))
        }
        let base = input(["context": "home"], contexts)
        let locked = Set(base.targets.filter { !$0.canEdit }.map(\.id))
        let lockedItems = Set(base.items.filter { locked.contains($0.listID) }.map(\.id))
        func check(_ outcome: NativeCommand.Outcome, _ sentence: String, _ current: String?) {
            switch outcome {
            case .add(let list, let items, _, let now):
                if locked.contains(list) || items.isEmpty || now != (list == current) { failures.append("property add: \(sentence)") }
            case .tick(let item, _), .setDate(let item, _, _, _):
                if lockedItems.contains(item) { failures.append("property view-only: \(sentence)") }
            case .choose(_, let candidates):
                if candidates.isEmpty { failures.append("property empty question: \(sentence)") }
                for candidate in candidates { check(candidate.outcome, sentence, current) }
            default: break
            }
        }
        for round in 0..<20_000 {
            var request = base
            request.text = (0..<(1 + random(9))).map { _ in pieces[random(pieces.count)] }.joined(separator: random(4) == 0 ? "" : " ")
            request.currentListID = [nil, "shop", "chores", "flat"][round % 4]
            request.spoken = round % 3 == 0
            check(NativeCommand.read(request), request.text, request.currentListID)
        }
    }

    private static func input(_ entry: JSON, _ contexts: JSON) -> NativeCommand.Input {
        let context = contexts[entry["context"] as? String ?? ""] as? JSON ?? [:]
        let targets = (context["targets"] as? [JSON] ?? []).map { t in
            NativeCommand.Target(
                id: t["id"] as! String, name: t["name"] as! String, kind: NativeCommand.Kind(rawValue: t["kind"] as! String)!,
                listType: (t["listType"] as? String).flatMap(ListType.init(rawValue:)) ?? .general,
                canEdit: t["canEdit"] as? Bool ?? true, start: t["start"] as? String, end: t["end"] as? String,
                servings: t["servings"] as? Int)
        }
        let items = (context["items"] as? [JSON] ?? []).map { i in
            NativeCommand.Item(id: i["id"] as! String, name: i["name"] as! String, listID: i["list"] as! String,
                               done: i["done"] as? Bool ?? false)
        }
        let now = ISO8601DateFormatter().date(from: entry["now"] as? String ?? "2026-12-22T10:00:00Z")!
        return NativeCommand.Input(
            text: entry["text"] as? String ?? "", targets: targets, items: items, currentListID: entry["current"] as? String,
            defaultListID: context["default"] as? String, now: now,
            timeZone: TimeZone(identifier: entry["zone"] as? String ?? "Europe/London")!,
            locale: Locale(identifier: entry["locale"] as? String ?? "en-GB"),
            firstWeekday: entry["firstWeekday"] as? Int ?? 2, spoken: entry["spoken"] as? Bool ?? false)
    }

    private static func item(_ item: NativeCommand.NewItem) -> String {
        if item.quantity == 1 && item.unit == "each" { return item.name }
        let quantity = item.quantity == item.quantity.rounded() ? String(Int(item.quantity)) : String(item.quantity)
        return "\(item.name)|\(quantity)|\(item.unit)"
    }

    private static func encode(_ outcome: NativeCommand.Outcome) -> JSON {
        var out: JSON = [:]
        func set(_ key: String, _ value: Any?) { if let value { out[key] = value } }
        switch outcome {
        case .add(let list, let items, let other, let now):
            set("add", list)
            set("items", items.map(item))
            set("other", other?.map(item))
            if now { set("now", true) }
        case .open(let id): set("open", id)
        case .show(let id): set("show", id)
        case .due(let scope, let from, let to):
            set("due", scope.rawValue)
            set("from", from)
            set("to", to)
        case .setDate(let id, let kind, let day, let time):
            set("date", id)
            set("kind", kind.rawValue)
            set("day", day)
            set("time", time)
        case .tick(let id, let done):
            set("tick", id)
            set("done", done)
        case .scaleRecipe(let id, let from, let to):
            set("scale", id)
            set("from", from)
            set("to", to)
        case .scaleLine(let amount, let unit, let name, let rounded):
            set("line", name)
            set("amount", amount)
            set("unit", unit)
            set("rounded", rounded)
        case .convert(let c):
            set("convert", c.from)
            set("exact", c.exact)
            set("shown", c.shown)
            set("unit", c.unit)
            set("rounded", c.rounded)
            set("approx", c.approximate)
        case .daysUntil(let target, let day, let days, let weeks):
            set("target", target)
            set("day", day)
            set("days", days)
            if weeks { set("weeks", true) }
        case .dayInfo(let target, let day, let weekday):
            set("target", target)
            set("day", day)
            set("weekday", weekday)
        case .clashes(let target, let from, let to):
            set("target", target)
            set("clashes", from)
            set("to", to)
        case .choose(let reason, let candidates):
            set("choose", reason.rawValue)
            set("options", candidates.map { candidate in
                var option = encode(candidate.outcome)
                option["label"] = candidate.label
                return option
            })
        case .refused(let kind, let place, let target):
            set("refused", kind.rawValue)
            set("by", place.rawValue)
            set("target", target)
        case .notUnderstood(let reason): set("no", reason.rawValue)
        }
        return out
    }

    private static func text(_ json: JSON) -> String {
        (try? JSONSerialization.data(withJSONObject: json, options: [.sortedKeys]))
            .flatMap { String(data: $0, encoding: .utf8) } ?? "?"
    }
}
