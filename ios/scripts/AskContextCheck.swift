//
//  AskContextCheck.swift
//  scripts/check-ask-context.sh compiles this with AskContext and runs it on macOS, with no simulator: every case in
//  `ClearlistTests/AskContextVectors.json` (Android's tests read the same file), then properties that must hold for any
//  question: nothing goes that wasn't named, picked or on screen, and what goes is within the server's limits.
//

import Foundation

typealias JSON = [String: Any]

/// The app's `ListType` (ModelsEnums.swift) without its colours, which would drag in SwiftUI and the theme.
nonisolated enum ListType: String, Sendable { case grocery, todo, packing, gift, general }

@main
struct AskContextCheck {
    static var failures: [String] = []

    static func main() {
        let arguments = CommandLine.arguments
        guard arguments.count > 1, let data = FileManager.default.contents(atPath: arguments[1]),
              let file = (try? JSONSerialization.jsonObject(with: data)) as? JSON,
              let contexts = file["contexts"] as? JSON, let cases = file["cases"] as? [JSON] else {
            print("usage: ask-context-check <AskContextVectors.json>")
            exit(2)
        }
        for entry in cases {
            let got = encode(AskContext.pick(input(entry, contexts))), expected = entry["expected"] as? JSON ?? [:]
            if !(got as NSDictionary).isEqual(expected as NSDictionary) {
                failures.append("\(entry["name"] ?? "")\n  expected \(text(expected))\n  got      \(text(got))")
            }
        }
        properties(input(["context": "home"], contexts))
        if failures.isEmpty {
            print("ask-context: \(cases.count) vector cases passed, and the properties")
            return
        }
        for failure in failures { print("FAIL \(failure)") }
        print("ask-context: \(failures.count) failure(s)")
        exit(1)
    }

    private static func properties(_ base: AskContext.Input) {
        let pieces = ["what", "is", "on", "my", "the", "weekly", "shop", "flat", "list", "home", "party", "food", "gift", "ideas", "italy", "rome", "this", "notes",
                      "booking", "where", "who", "ana", "how", "much", "make", "a", "bread", "\u{202E}", "🍕", "[", ";", "é", "\n", "trip", "x"]
        var seed: UInt64 = 7
        func random(_ below: Int) -> Int {
            seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Int((seed >> 33) % UInt64(below))
        }
        var big = base
        big.places += (0..<40).map { n in
            AskContext.Place(id: "big\(n)", kind: .trip, name: "Leg \(n)", parentID: "italy", items: (0..<200).map {
                AskContext.Item(id: "\(n)-\($0)", name: String(repeating: "🍕 word ", count: 40), note: String(repeating: "note; ", count: 90))
            })
        }
        for round in 0..<5_000 {
            var request = round % 500 == 0 ? big : base
            request.question = (0..<(1 + random(9))).map { _ in pieces[random(pieces.count)] }.joined(separator: " ")
            request.openID = [nil, "shop", "flat", "italy"][random(4)]
            if random(4) == 0 { request.pickedIDs = [base.places[random(base.places.count)].id] }
            guard case .send(let plan) = AskContext.pick(request) else { continue }
            let folded = " \(NativeCommand.folded(request.question)) "
            func fail(_ what: String) { failures.append("property \(what): \(request.question) open \(request.openID ?? "-") picked \(request.pickedIDs)") }
            for record in plan.records where !["item", "person"].contains(record.type) {
                let place = request.places.first { $0.id == record.id }!
                let wanted = [place] + request.places.filter { $0.id == place.parentID }
                if !wanted.contains(where: { request.pickedIDs.contains($0.id) || $0.id == request.openID || folded.contains(" \(NativeCommand.bareFolded($0.name)) ") }) { fail("sent unasked \(place.name)") }
                if place.shared && (!plan.picked.contains(place.id) || !request.pickedIDs.contains(place.id) && !folded.contains(" \(NativeCommand.bareFolded(place.name)) ")) { fail("shared without a choice") }
            }
            let lines = plan.records.flatMap(\.lines)
            if plan.records.count > 30 || plan.records.contains(where: { $0.lines.count > 100 || $0.title.utf16.count > 200 }) || lines.contains(where: { $0.utf16.count > 300 || $0.isEmpty }) { fail("limits") }
            if plan.records.reduce(0, { $0 + $1.title.utf16.count + $1.lines.reduce(0) { $0 + $1.utf16.count } }) > 22_000 { fail("size") }
            if Set(plan.records.map(\.ref)).count != plan.records.count { fail("labels") }
            let words = Set(folded.split(separator: " ").map(String.init))
            if words.isDisjoint(with: ["notes"]), lines.contains(where: { $0.contains("note ") }) { fail("notes unasked") }
            if words.isDisjoint(with: ["booking"]), lines.contains(where: { $0.contains("QX7PLM") }) { fail("reference unasked") }
            if words.isDisjoint(with: ["where"]), lines.contains(where: { $0.contains("Appia") }) { fail("address unasked") }
        }
    }

    private static func input(_ entry: JSON, _ contexts: JSON) -> AskContext.Input {
        let places = ((contexts[entry["context"] as? String ?? ""] as? JSON)?["places"] as? [JSON] ?? []).map { p in
            AskContext.Place(
                id: p["id"] as! String, kind: AskContext.Kind(rawValue: p["kind"] as! String)!, name: p["name"] as! String, revision: p["revision"] as? String ?? "1",
                shared: p["shared"] as? Bool ?? false, isPrivate: p["private"] as? Bool ?? false, unread: p["unread"] as? Bool ?? false, parentID: p["parent"] as? String, start: p["start"] as? String, end: p["end"] as? String, destination: p["destination"] as? String,
                items: (p["items"] as? [JSON] ?? []).map { i in
                    AskContext.Item(id: i["id"] as! String, name: i["name"] as! String, revision: i["revision"] as? String ?? "1", done: i["done"] as? Bool ?? false, due: i["due"] as? String,
                                    day: i["day"] as? String, time: i["time"] as? String, assignee: i["assignee"] as? String, note: i["note"] as? String, price: i["price"] as? String,
                                    bookingRef: i["ref"] as? String, address: i["address"] as? String)
                },
                people: (p["people"] as? [JSON] ?? []).map { AskContext.Person(id: $0["id"] as! String, name: $0["name"] as! String) })
        }
        return AskContext.Input(question: entry["question"] as? String ?? "", places: places, openID: entry["open"] as? String, pickedIDs: entry["picked"] as? [String] ?? [])
    }

    private static func encode(_ outcome: AskContext.Outcome) -> JSON {
        switch outcome {
        case .send(let plan):
            return ["send": plan.records.map { ["ref": $0.ref, "type": $0.type, "id": $0.id, "revision": $0.revision, "shared": $0.shared, "title": $0.title, "lines": $0.lines] as JSON },
                    "picked": plan.picked, "shows": plan.shows, "leftOut": plan.leftOut]
        case .which(let ask, let options): return ["which": ask.rawValue, "options": options]
        case .no(let refusal): return ["no": refusal.rawValue]
        }
    }

    private static func text(_ json: JSON) -> String {
        (try? JSONSerialization.data(withJSONObject: json, options: [.sortedKeys, .withoutEscapingSlashes])).flatMap { String(data: $0, encoding: .utf8) } ?? "?"
    }
}
