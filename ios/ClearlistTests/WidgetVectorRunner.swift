//
//  WidgetVectorRunner.swift
//  ClearlistTests
//
//  Runs `WidgetVectors.json` (docs/widgets/DESIGN.md §11.3) against the widget logic and returns what failed. Shared by
//  `WidgetModelsTests` (inside the app's test host) and `scripts/check-widgets.sh` (macOS `swiftc`, no simulator), so
//  both run the same cases. Android's `WidgetVectorsTest` reads the same file. It uses no test framework.
//

import Foundation
#if canImport(Clearlist)
@testable import Clearlist
#endif

enum WidgetVectorRunner {
    struct Result {
        var checked = 0
        var failures: [String] = []
        /// The number of cases per group, to prove each group ran.
        var perGroup: [String: Int] = [:]
    }

    static let groups = ["rules", "listModel", "leftText", "chips", "today", "chores", "group", "inboxText", "timelines",
                         "relevance", "look", "liveRows", "tokens"]

    private struct Fail: Error { let text: String }

    static func run(_ data: Data) -> Result {
        var result = Result()
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            result.failures.append("WidgetVectors.json is not a JSON object")
            return result
        }
        let table: [(String, (Case) throws -> Void)] = [
            ("rules", rules), ("listModel", listModel), ("leftText", leftText), ("chips", chips), ("today", today),
            ("chores", chores), ("group", group), ("inboxText", inboxText), ("timelines", timelines),
            ("relevance", relevance), ("look", look), ("liveRows", liveRows), ("tokens", tokens),
        ]
        for (name, check) in table {
            guard let cases = root[name] as? [[String: Any]], !cases.isEmpty else {
                result.failures.append("\(name): no cases")
                continue
            }
            for raw in cases {
                let item = Case(raw)
                result.perGroup[name, default: 0] += 1
                result.checked += 1
                do { try check(item) } catch let error as Fail {
                    result.failures.append("\(name): \(item.name): \(error.text)")
                } catch {
                    result.failures.append("\(name): \(item.name): \(error)")
                }
            }
        }
        return result
    }

    // MARK: - Reading a case

    private struct Case {
        let raw: [String: Any]
        init(_ raw: [String: Any]) { self.raw = raw }
        var name: String { raw["name"] as? String ?? "?" }
        func string(_ key: String) throws -> String {
            guard let value = raw[key] as? String else { throw Fail(text: "missing string \(key)") }
            return value
        }
        func optionalString(_ key: String) -> String? { raw[key] as? String }
        func int(_ key: String) throws -> Int {
            guard let value = raw[key] as? Int else { throw Fail(text: "missing int \(key)") }
            return value
        }
        func bool(_ key: String) throws -> Bool {
            guard let value = raw[key] as? Bool else { throw Fail(text: "missing bool \(key)") }
            return value
        }
        func strings(_ key: String) throws -> [String] {
            guard let value = raw[key] as? [String] else { throw Fail(text: "missing strings \(key)") }
            return value
        }
        func decode<T: Decodable>(_ key: String, as type: T.Type = T.self) throws -> T {
            guard let value = raw[key] else { throw Fail(text: "missing \(key)") }
            return try WidgetVectorRunner.decode(value, as: type)
        }
        func decodeIfPresent<T: Decodable>(_ key: String, as type: T.Type = T.self) throws -> T? {
            guard let value = raw[key], !(value is NSNull) else { return nil }
            return try WidgetVectorRunner.decode(value, as: type)
        }
        func date(_ key: String) throws -> Date { try WidgetVectorRunner.date(try string(key)) }
        func calendar() throws -> Calendar {
            let zone = try string("tz")
            guard let timeZone = TimeZone(identifier: zone) else { throw Fail(text: "unknown zone \(zone)") }
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = timeZone
            return calendar
        }
    }

    private static func decode<T: Decodable>(_ value: Any, as type: T.Type) throws -> T {
        let data = try JSONSerialization.data(withJSONObject: value, options: .fragmentsAllowed)
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .iso8601
        return try decoder.decode(type, from: data)
    }

    private static func date(_ text: String) throws -> Date {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        guard let date = formatter.date(from: text) else { throw Fail(text: "bad date \(text)") }
        return date
    }

    private static func iso(_ date: Date) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter.string(from: date)
    }

    private static func expect<T: Equatable>(_ actual: T, _ expected: T, _ what: String) throws {
        if actual != expected { throw Fail(text: "\(what): got \(actual), expected \(expected)") }
    }

    private static func keys(_ rows: [WidgetListedItem]) -> [String] { rows.map(\.key) }

    // MARK: - The groups

    private static func rules(_ c: Case) throws {
        let actorJSON = c.raw["actor"] as? [String: Any] ?? [:]
        let ruleJSON = c.raw["rules"] as? [String: Any] ?? [:]
        let factJSON = c.raw["item"] as? [String: Any] ?? [:]
        let actor = ItemActor(role: actorJSON["role"] as? String ?? "editor", isAdmin: actorJSON["isAdmin"] as? Bool ?? false,
                              userID: actorJSON["userID"] as? String)
        let rules = ListRules(wire: ruleJSON)
        let facts = RuleItemFacts(addedBy: factJSON["addedBy"] as? String, isTicked: factJSON["isTicked"] as? Bool ?? false,
                              isPending: factJSON["isPending"] as? Bool ?? false)
        try expect(ItemRules.canAdd(actor, rules), try c.bool("canAdd"), "canAdd")
        try expect(ItemRules.canReview(actor), try c.bool("isAdmin"), "isAdmin")
        try expect(ItemRules.widgetTick(actor, rules, facts), try c.string("tick"), "tick")
    }

    private static func listModel(_ c: Case) throws {
        let list: WidgetListSnapshot = try c.decode("list")
        try expect(ListWidgetModel.rows(list, limit: try c.int("limit")).map(\.id), try c.strings("rows"), "rows")
        try expect(ListWidgetModel.left(list), try c.int("left"), "left")
    }

    private static func leftText(_ c: Case) throws {
        try expect(ListWidgetModel.leftText(try c.int("n")), try c.string("text"), "text")
    }

    private static func chips(_ c: Case) throws {
        var json = c.raw["item"] as? [String: Any] ?? [:]
        for (key, value) in ["id": "i", "name": "n", "emoji": "", "unit": "each"] as [String: Any] where json[key] == nil { json[key] = value }
        if json["quantity"] == nil { json["quantity"] = 1 }
        if json["isChecked"] == nil { json["isChecked"] = false }
        let item: WidgetItemSnapshot = try decode(json, as: WidgetItemSnapshot.self)
        try expect(ListWidgetModel.chips(item), try c.strings("chips"), "chips")
    }

    private static func today(_ c: Case) throws {
        let model = TodayModel.make(lists: try c.decode("lists", as: [WidgetListSnapshot].self),
                                    nowNext: try c.decode("nowNext", as: [NowNextEntry].self),
                                    groceryID: c.optionalString("groceryID"), now: try c.date("now"), calendar: try c.calendar())
        try expect(model.next?.planID, c.optionalString("next"), "next")
        try expect(keys(model.due), try c.strings("due"), "due")
        try expect(keys(model.yours), try c.strings("yours"), "yours")
        try expect(model.shopping.map(\.id), try c.strings("shopping"), "shopping")
    }

    private static func chores(_ c: Case) throws {
        guard let mode = ChoresModel.Mode(rawValue: try c.string("mode")) else { throw Fail(text: "unknown mode") }
        let model = ChoresModel.make(lists: try c.decode("lists", as: [WidgetListSnapshot].self), mode: mode, now: try c.date("now"))
        try expect(model.pane.rawValue, try c.string("pane"), "pane")
        try expect(keys(model.approvals), try c.strings("approvals"), "approvals")
        try expect(keys(model.mine), try c.strings("mine"), "mine")
        try expect(model.done, try c.int("done"), "done")
        try expect(model.waiting, try c.int("waiting"), "waiting")
        try expect(model.total, try c.int("total"), "total")
    }

    private static func group(_ c: Case) throws {
        let model = GroupWidgetModel.make(group: try c.decode("group", as: WidgetGroupSnapshot.self),
                                          lists: try c.decode("lists", as: [WidgetListSnapshot].self))
        let rows = model.rows.map { "\($0.listID)|\($0.emoji)|\($0.name)|\($0.accentColorHex)|\($0.left)|\($0.total)" }
        let expected = (c.raw["rows"] as? [[Any]] ?? []).map { row in row.map { "\($0)" }.joined(separator: "|") }
        try expect(rows, expected, "rows")
        try expect(model.totalLeft, try c.int("totalLeft"), "totalLeft")
    }

    private static func inboxText(_ c: Case) throws {
        let snapshot: WidgetInboxSnapshot? = try c.decodeIfPresent("snapshot")
        try expect(InboxWidgetModel.text(snapshot), try c.string("text"), "text")
    }

    private static func timelines(_ c: Case) throws {
        let now = try c.date("now"), calendar = try c.calendar()
        let dates: [Date]
        switch try c.string("kind") {
        case "list":
            let dues = try c.strings("dueDates").map { try date($0) }
            dates = WidgetTimelines.listDates(eventDate: try c.optionalString("eventDate").map { try date($0) }, dueDates: dues,
                                              now: now, calendar: calendar)
        case "today":
            let entries = try c.decode("nowNext", as: [NowNextEntry].self)
            dates = WidgetTimelines.todayDates(nowNext: entries, now: now, calendar: calendar)
            try expect(iso(WidgetTimelines.todayReloadAt(nowNext: entries, now: now, calendar: calendar)), try c.string("reloadAt"), "reloadAt")
        default: throw Fail(text: "unknown kind")
        }
        try expect(dates.map(iso), try c.strings("dates"), "dates")
    }

    private static func relevance(_ c: Case) throws {
        let now = try c.date("now"), calendar = try c.calendar()
        let model = TodayModel.make(lists: try c.decode("lists", as: [WidgetListSnapshot].self),
                                    nowNext: try c.decode("nowNext", as: [NowNextEntry].self),
                                    groceryID: c.optionalString("groceryID"), now: now, calendar: calendar)
        let score = WidgetRelevance.today(model, now: now, calendar: calendar)
        guard let expected = c.raw["score"] as? Double ?? (c.raw["score"] as? Int).map(Double.init) else { throw Fail(text: "missing score") }
        try expect(score.score, expected, "score")
        let seconds = (c.raw["durationSeconds"] as? Double) ?? (c.raw["durationSeconds"] as? Int).map(Double.init)
        try expect(score.duration, seconds, "duration")
    }

    private static func look(_ c: Case) throws {
        guard let option = WidgetStyleChoice(rawValue: try c.string("option")) else { throw Fail(text: "unknown option") }
        let context = WidgetStyleResolver.Context(isFullColor: try c.bool("isFullColor"),
                                                  showsContainerBackground: try c.bool("showsContainerBackground"),
                                                  isAccessory: try c.bool("isAccessory"))
        let look = WidgetStyleResolver.look(option: option, appStyleRaw: c.optionalString("appStyle"), context: context)
        try expect(look.style.rawValue, try c.string("style"), "style")
        try expect(look.fills, try c.bool("fills"), "fills")
        try expect(look.typeface == .system ? "system" : "bundled", try c.string("typeface"), "typeface")
    }

    private static func liveRows(_ c: Case) throws {
        let rows = LiveActivityRows.fallback(listID: try c.string("listID"), snapshot: try c.decode("lists", as: [WidgetListSnapshot].self),
                                             limit: try c.int("limit"))
        try expect(rows.map(\.id), try c.strings("items"), "items")
    }

    private static func tokens(_ c: Case) throws {
        let hex = try c.string("hex")
        let fill = WidgetColorMaths.widgetFill(hex: hex), pastel = WidgetColorMaths.pastel(hex: hex)
        let wantFill = c.raw["widgetFill"] as? [String: String] ?? [:], wantPastel = c.raw["pastel"] as? [String: String] ?? [:]
        try expect(fill.light, wantFill["light"] ?? "", "widgetFill light")
        try expect(fill.dark, wantFill["dark"] ?? "", "widgetFill dark")
        try expect(pastel.light, wantPastel["light"] ?? "", "pastel light")
        try expect(pastel.dark, wantPastel["dark"] ?? "", "pastel dark")
    }
}
