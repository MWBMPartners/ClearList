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
            "dates": facts.dates.map { present(["id": $0.id, "role": $0.role?.rawValue, "when": ItemFacts.shown($0.when).map(encoded),
                                                "other": ItemFacts.other($0).flatMap(ItemFacts.shown).map(encoded)]) },
            "others": facts.fields.compactMap(ItemFacts.other).compactMap(ItemFacts.shown).map(encoded),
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
        .init(start: json["start"] as! String, end: json["end"] as? String, time: json["time"] as? String, endTime: json["endTime"] as? String, zone: json["zone"] as? String,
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

/// The app's `ListType` (ModelsEnums.swift) without its colours, which would drag in SwiftUI and the theme.
nonisolated enum ListType: String { case grocery, todo, packing, gift, general }

enum ListPurposeAnswer {
    /// `lists` are both the containers and what is in them; the rest of `input` is what each rule asks for.
    static func answer(_ input: [String: Any]) -> [String: Any] {
        let lists = input["lists"] as? [[String: Any]] ?? []
        let profiles = lists.map { list in
            ListPurpose.profile(id: list["id"] as! String, name: list["name"] as? String ?? "", purpose: list["purpose"] as? String,
                                kindWords: (ListType(rawValue: list["type"] as? String ?? "") ?? .general).everydayWords,
                                items: many(list) + (list["items"] as? [[String: Any]] ?? []).map(item), about: list["about"] as? [String])
        }
        let learned = (input["learn"] as? [[String: Any]]).map(learn)
        var out: [String: Any] = ["profiles": profiles.map(encoded)]
        if let texts = input["words"] as? [String] { out["words"] = texts.map(ListPurpose.words) }
        if let words = input["forms"] as? [String] { out["forms"] = words.map(ListPurpose.form) }
        if input["meaning"] != nil || input["facts"] != nil {
            let meaning = readFacts(input["facts"]).map { CaptureMeaning($0, title: input["title"] as? String, belongs: input["belongs"] as? [String]) } ?? meaning(input["meaning"])
            out["meaning"] = encoded(meaning)
            out["clear"] = meaning.isClear
            out["rank"] = ListPurpose.rank(meaning, profiles).map(encoded)
            let result = DestinationSuggest.suggest(suggestInput(input, lists, meaning, profiles, learned))
            out["suggestions"] = result.suggestions.map(encoded)
            out["first"] = result.suggestions.first.map { $0.id ?? $0.kind ?? "calendar" }
            out["reasons"] = result.suggestions.map(\.reason)
            out["preselect"] = result.preselect
            out["check"] = encoded(result.check)
        }
        if let learned { out["learned"] = learned.state.entries.map(\.key) }
        if let kept = input["kept"] as? [[String: Any]] {
            let items = kept.map {
                KeptItem(id: $0["id"] as! String, title: $0["title"] as? String ?? "", type: $0["type"] as? String,
                         concepts: $0["concepts"] as? [String] ?? [], confirmed: $0["confirmed"] as? Bool ?? true)
            }
            out["cluster"] = RelatedCluster.find(items, profiles: profiles, dismissed: input["dismissed"] as? [String] ?? []).map(encoded)
        }
        return out
    }

    /// ListMenuVectors.json: `ListMenu.words`.
    static func menu(_ input: [String: Any]) -> [String: Any] {
        ["words": ListMenu.words(name: input["name"] as! String, purpose: input["purpose"] as? String, about: input["about"] as? [String] ?? [],
                                 items: (input["items"] as? [[String: Any]] ?? []).map(item), language: input["language"] as! String)]
    }

    private static func item(_ json: [String: Any]) -> PurposeItem {
        PurposeItem(title: json["title"] as? String ?? "", type: json["type"] as? String, concepts: json["concepts"] as? [String],
                    chosen: json["chosen"] as? Bool, belongs: json["belongs"] as? [String], since: json["since"] as? Int)
    }

    /// `many`: [{"count", …item}], for big lists. "#" in a title is the number.
    private static func many(_ list: [String: Any]) -> [PurposeItem] {
        (list["many"] as? [[String: Any]] ?? []).flatMap { group in
            (0..<(group["count"] as! Int)).map { index in
                var one = item(group)
                one.title = one.title.replacingOccurrences(of: "#", with: String(index))
                return one
            }
        }
    }

    private static func meaning(_ json: Any?) -> CaptureMeaning {
        let json = json as? [String: Any] ?? [:]
        return CaptureMeaning(title: json["title"] as? String, type: json["type"] as? String, concepts: json["concepts"] as? [String] ?? [],
                              belongs: json["belongs"] as? [String], evidence: json["evidence"] as? String ?? "printed", confirmed: json["confirmed"] as? Bool ?? false)
    }

    private static func learn(_ steps: [[String: Any]]) -> MeaningLearningState {
        var state: MeaningLearningState?
        for step in steps {
            let account = step["account"] as? String ?? "me", what = meaning(step["meaning"])
            let choice = decoded(step["choice"], Destination.self)!, day = CivilDate.day(step["day"] as! String)!
            for _ in 0..<(step["times"] as? Int ?? 1) {
                switch step["op"] as? String ?? "record" {
                case "record": state = MeaningLearning.record(state, account: account, what, choice: choice, today: day)
                case "undo": state = MeaningLearning.undo(state, account: account, what, choice: choice)
                default:
                    state = MeaningLearning.correct(state, account: account, what, from: choice, to: decoded(step["to"], Destination.self)!, today: day)
                }
            }
        }
        return state!
    }

    static func suggestInput(_ input: [String: Any], _ lists: [[String: Any]], _ meaning: CaptureMeaning, _ profiles: [ListProfile],
                             _ learned: MeaningLearningState?) -> DestinationInput {
        DestinationInput(
            type: input["type"] as? String ?? "notSure", title: meaning.title, place: input["place"] as? String,
            sender: input["sender"] as? String, startDate: input["startDate"] as? String, shape: decoded(input["shape"], ShapeResult.self),
            containers: lists.map {
                DestinationContainer(id: $0["id"] as! String, name: $0["name"] as? String ?? "", kind: $0["kind"] as? String ?? "list",
                                     groupId: $0["groupId"] as? String, editable: $0["editable"] as? Bool ?? true,
                                     archived: $0["archived"] as? Bool ?? false, shared: $0["shared"] as? Bool,
                                     lastUsed: $0["lastUsed"] as? Int, lastDay: $0["lastDay"] as? String)
            },
            learning: decoded(input["learning"], DestinationLearningState.self), today: input["today"] as? String ?? "2027-03-01",
            capture: CaptureContext(meaning: meaning, startedIn: decoded(input["startedIn"], Destination.self),
                                    rules: decoded(input["rules"], [FilingRule].self), related: decoded(input["related"], Destination.self),
                                    profiles: profiles, account: input["account"] as? String ?? "me", learned: learned,
                                    choice: decoded(input["choice"], ReadingChoice.self), alike: decoded(input["alike"], [ListAlike].self)))
    }
}

/// Filing at the size the app must stand: 2,000 lists with 20,000 items. The bound is generous; the point is that nothing
/// here grows with the square of either.
enum ListPurposeSpeed {
    static func seconds() -> (profiles: Double, suggest: Double, cluster: Double) {
        func concept(_ n: Int) -> String { "kind\(String(UnicodeScalar(UInt8(97 + n % 26))))\(n)x" }
        var profiles: [ListProfile] = []
        var containers: [DestinationContainer] = []
        // The processor's time, not the wall's: another build on the machine changes nothing.
        func measure(_ work: () -> Void) -> Double { let from = clock(); work(); return Double(clock() - from) / Double(CLOCKS_PER_SEC) }
        let build = measure {
            for list in 0..<2000 {
                let items = (0..<10).map { PurposeItem(title: "Thing \(concept(list * 10 + $0)) here", type: concept(list % 97), concepts: [concept(list), "shared word", concept($0)]) }
                profiles.append(ListPurpose.profile(id: "l\(list)", name: "List \(concept(list))", items: items))
                containers.append(DestinationContainer(id: "l\(list)", name: "List \(concept(list))", kind: "list", editable: true, archived: false, lastUsed: list))
            }
        }
        let meaning = CaptureMeaning(title: "Thing", type: concept(5), concepts: [concept(1234), "shared word", concept(3)], evidence: "printed")
        let input = DestinationInput(type: "notSure", title: "Thing", containers: containers, today: "2027-03-01",
                                     capture: CaptureContext(meaning: meaning, profiles: profiles))
        var first: String?
        let suggest = measure { first = DestinationSuggest.suggest(input).suggestions.first?.id }
        precondition(first == "l1234", "the big suggestion went to \(first ?? "nowhere")")
        let kept = (0..<20_000).map { KeptItem(id: "k\($0)", title: "Thing", concepts: ["shared word", concept($0 / 5), concept($0 % 40)], confirmed: true) }
        let cluster = measure { _ = RelatedCluster.find(kept, profiles: profiles) }
        return (build, suggest, cluster)
    }
}

enum PlaceMatchAnswer {
    static func answer(_ input: [String: Any]) -> [String: Any] {
        encoded(PlaceMatch.match(decoded(input["sign"], PlaceMatch.Sign.self)!, decoded(input["results"], [PlaceMatch.Found].self)!)) as! [String: Any]
    }
}

enum TextBlocksAnswer {
    static func answer(_ input: [String: Any]) -> [String: Any] {
        let pieces = (input["pieces"] as! [[Any]]).map { TextPiece(text: $0[0] as! String, corners: ($0[1] as! [NSNumber]).map(\.doubleValue)) }
        return ["text": TextBlocks.text(pieces)]
    }
}

enum ItemDetailsAnswer {
    static func answer(_ input: [String: Any]) -> [String: Any] {
        typealias Layout = ItemDetailsLayout
        func all(_ key: String) -> [ItemFacts] { (input[key] as? [Any] ?? []).map { readFacts($0)! } }
        let builtIn = (input["builtIn"] as? [[String: Any]] ?? []).map {
            Layout.BuiltIn(slot: .init(rawValue: $0["slot"] as! String)!, label: $0["label"] as! String,
                           value: ($0["value"] as? [String: Any]).map(ItemFactsAnswer.value))
        }
        var out: [String: Any] = [:]
        if let facts = readFacts(input["facts"]) {
            let sections = Layout.layout(facts, builtIn, today: CivilDate.day(input["today"] as? String ?? "2027-03-01")!,
                                         largeText: input["largeText"] as? Bool ?? false)
            let rows = sections.flatMap(\.rows)
            out["sections"] = Dictionary(uniqueKeysWithValues: sections.map { ($0.name, $0.rows.map(\.part)) })
            out["names"] = sections.map(\.name)
            out["half"] = rows.filter(\.isHalf).map(\.part)
            out["folded"] = rows.filter(\.isFolded).map(\.part)
            out["days"] = Dictionary(uniqueKeysWithValues: rows.compactMap { row in row.days.map { (row.part, $0) } })
            out["placed"] = facts.fields.map { encoded(Layout.place($0, builtIn)) }
        }
        if let text = input["text"] as? String {
            var only = ItemFacts()
            if let value = Layout.guessKind(text, decoded(input["writing"], Layout.Writing.self)!) {
                only.fields = [ItemFacts.Field(id: "f1", label: "L", kind: value.kind, value: value, basis: .you)]
                var guess = encoded(ItemFacts.shown(only.fields[0])) as! [String: Any]
                if case .date(let when) = value { guess["start"] = when.start }
                out["guess"] = guess
                out["storable"] = ItemFacts().setField(label: "L", value: value) != nil
            }
        }
        if let item = readFacts(input["item"]) {
            out["labels"] = Layout.suggestedLabels(for: item, in: all("others"), missing: input["missing"] as? [String] ?? [], builtIn).map(encoded)
        }
        if let new = readFacts(input["new"]) {
            let existing = readFacts(input["existing"]) ?? ItemFacts()
            out["offers"] = Layout.offer(new, existing, builtIn).map(encoded)
            if let choosing = input["choosing"] as? [String] {
                let merged = existing.merge(new, choosing: Set(choosing)).facts
                out["merged"] = merged.stored.map { try! JSONSerialization.jsonObject(with: Data($0.utf8)) }
            }
        }
        if let by = input["by"] as? String {
            out["runs"] = Layout.order(all("items"), by: by, descending: input["descending"] as? Bool ?? false).map(encoded)
            out["choices"] = Layout.choices(all("items"), by: by)
        }
        if let chosen = input["chosen"] as? [String] {
            out["columns"] = Layout.rowDetails(all("items"), chosen).map { $0.map { $0.map { encoded($0) } ?? NSNull() } }
        }
        return out
    }
}
