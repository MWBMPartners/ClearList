//
//  Filing.swift
//
//  The thousand scenarios' filing (README.md): one JSON question a line in, one answer a line out. A person's earlier filings go,
//  in the order they happened, through the apps' own learning code and storage (`FilingMemoryStore` over a real UserDefaults
//  suite), each put together as `InboxStore.learnItem` does; then `InboxChoiceModel.makeItem`'s own steps say where the capture
//  would go. Nothing is decided here. `lastUsed` isn't given, so "used lately" never adds an offer.
//

import Foundation

nonisolated enum ListType: String { case grocery, todo, packing, gift, general }

struct Thing: Decodable { var title: String?, type: String?, concepts: [String]?, belongs: [String]? }
struct Item: Decodable { var name: String }
struct List: Decodable {
    var key: String, name: String, kind: String?, type: String?, purpose: String?, archived: Bool?, by: String?, role: String?, ends: String?
    var shared: [[String: String]]?, items: [Item]
    var `in`: String?
}
struct Step: Decodable { var op: String, id: String?, day: Int, thing: Thing?, list: String?, filing: String?, to: String?, name: String? }
struct Person: Decodable { var key: String, lists: [List], history: [Step] }
struct Capture: Decodable { var title: String?, belongs: [String]? }
struct Question: Decodable { var me: Person, other: Person?, day: Int, capture: Capture, about: [String: [String]]?, choice: Chosen?, alike: [ListAlike]? }
/// The reading's own choice of a list (combined.mjs), by the lists' keys.
struct Chosen: Decodable { var fit: String, also: [String], menu: [String], list: String? }

@main
struct Filing {
    static func today(_ day: Int) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let p = calendar.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: Double(day) * 86_400))
        return String(format: "%04d-%02d-%02d", p.year!, p.month!, p.day!)
    }
    static func facts(_ json: [String: Any]) -> ItemFacts {
        let text = String(decoding: try! JSONSerialization.data(withJSONObject: json, options: [.sortedKeys]), as: UTF8.self)
        guard case .facts(let facts) = ItemFacts.read(text) else { return ItemFacts() }
        return facts
    }
    static func facts(_ thing: Thing) -> ItemFacts {
        var json: [String: Any] = ["v": 1, "concepts": thing.concepts ?? []]
        if let type = thing.type { json["type"] = type }
        if let title = thing.title { json["fields"] = [["id": "f1", "label": "Seen", "kind": "text", "basis": "printed", "text": title]] }
        return facts(json)
    }

    final class Phone {
        struct Held { var id: UUID, title: String, facts: ItemFacts? }
        let account: String, defaults: UserDefaults
        var lists: [List], items: [String: [Held]] = [:], filed: [String: (item: UUID, thing: Thing, list: String)] = [:], made = 0
        init(_ person: Person, defaults: UserDefaults) {
            (account, lists, self.defaults) = (person.key, person.lists, defaults)
            for l in lists { items[l.key] = l.items.map { Held(id: next(), title: $0.name, facts: nil) } }
        }
        var store: FilingMemoryStore { FilingMemoryStore(defaults: defaults, scope: account) }
        func next() -> UUID { made += 1; return UUID(uuidString: String(format: "00000000-0000-4000-8000-%012d", made))! }
        func place(_ key: String) -> Destination { Destination(calendar: false, kind: lists.first { $0.key == key }?.kind ?? "list", id: key) }

        func take(_ s: Step) {
            switch s.op {
            case "file":
                let thing = s.thing!, item = next(), facts = Filing.facts(thing)
                store.change { $0.record(CaptureMeaning(facts, title: thing.title), account: account, item: item, choice: place(s.list!), today: s.day, belongs: thing.belongs ?? []) }
                items[s.list!]!.insert(Held(id: item, title: thing.title ?? "", facts: facts), at: 0)
                filed[s.id!] = (item, thing, s.list!)
            case "move":
                guard let was = filed[s.filing!], let at = items[was.list]!.firstIndex(where: { $0.id == was.item }) else { return }
                items[s.to!]!.insert(items[was.list]!.remove(at: at), at: 0)
                store.change { $0.moved(CaptureMeaning(Filing.facts(was.thing), title: was.thing.title), account: account, item: was.item, from: place(was.list), to: place(s.to!), today: s.day) }
                filed[s.filing!] = (was.item, was.thing, s.to!)
            case "archive": lists[lists.firstIndex { $0.key == s.list! }!].archived = true
            case "rename": lists[lists.firstIndex { $0.key == s.list! }!].name = s.name!
            case "delete": lists.removeAll { $0.key == s.list! }
            default: fatalError("an unknown step \(s.op)")
            }
        }

        /// `InboxChoiceModel.makeItem` and `profiles`, with these lists. `asOwn`: as if nobody else saw any of them.
        func offers(_ capture: Capture, _ facts: ItemFacts, day: Int, about: [String: [String]]?, choice: Chosen? = nil, alike: [ListAlike]? = nil, asOwn: Bool = false) -> [String: Any] {
            let memory = store.memory, today = Filing.today(day), groups = Set(lists.filter { $0.kind == "group" }.map(\.key))
            let containers = lists.map { l in
                DestinationContainer(id: l.key, name: l.name, kind: l.kind ?? "list", groupId: l.in.flatMap { groups.contains($0) ? $0 : nil }, editable: l.role != "viewer", archived: l.archived ?? false,
                                     shared: !asOwn && (l.by != nil || !(l.shared ?? []).isEmpty), lastUsed: nil, lastDay: l.ends.map { String($0.prefix(10)) })
            }
            let ids = Set(DestinationSuggest.eligible(containers).filter { $0.kind != "group" }.map(\.id)), since = Habit.since(memory.chosen)
            let profiles = lists.filter { ids.contains($0.key) }.map { l in
                ListPurpose.profile(id: l.key, name: l.name, purpose: l.purpose, kindWords: (ListType(rawValue: l.type ?? "") ?? .general).everydayWords,
                                    items: items[l.key]!.prefix(ListPurpose.maxItems).map { item in
                                        let id = item.id.uuidString.lowercased()
                                        return PurposeItem(title: item.title, type: item.facts?.type, concepts: item.facts?.concepts, chosen: since[id] != nil, belongs: since[id] != nil ? memory.belongs?[id] : nil, since: since[id])
                                    }, about: about?[l.key])
            }
            let r = DestinationSuggest.suggest(DestinationInput(
                type: DestinationItemType.notSure.rawValue, title: capture.title, containers: containers, learning: DestinationLearningState(), today: today,
                capture: CaptureContext(meaning: CaptureMeaning(facts, title: capture.title, belongs: capture.belongs), rules: memory.rules.map(\.rule), profiles: profiles, account: account,
                                        learned: MeaningLearningState(account: account, state: memory.meaning),
                                        choice: choice.map { ReadingChoice(list: $0.list, also: $0.also, fit: $0.fit, menu: $0.menu) }, alike: alike)))
            let shown = r.suggestions.filter { $0.kind != nil && $0.kind != "newTrip" && !$0.calendar }
            return ["offered": shown.compactMap(\.id), "why": shown.map { "\($0.reason)" + ($0.words.map { ":" + $0.joined(separator: "+") } ?? "") }, "chosen": (r.preselect && shown.first == r.suggestions.first ? shown.first?.id : nil) ?? NSNull()]
        }
    }

    static func main() {
        // Its own for each process: two runs at once would otherwise learn from each other's people.
        let suite = "clearlist-thousand-\(ProcessInfo.processInfo.processIdentifier)", defaults = UserDefaults(suiteName: suite)!
        while let line = readLine() {
            defaults.removePersistentDomain(forName: suite)
            let data = Data(line.utf8), q = try! JSONDecoder().decode(Question.self, from: data)
            let raw = (try! JSONSerialization.jsonObject(with: data) as! [String: Any])["capture"] as! [String: Any], seen = facts(raw["facts"] as? [String: Any] ?? [:])
            let me = Phone(q.me, defaults: defaults), other = q.other.map { Phone($0, defaults: defaults) }
            // What the lists give before anything was filed.
            var out: [String: Any] = ["before": me.offers(q.capture, seen, day: q.day, about: nil)]
            // Two people's filings are taken in the order they happened, on one phone.
            var steps = q.me.history.map { (me, $0) } + (q.other?.history ?? []).map { (other!, $0) }
            steps.sort { $0.1.day < $1.1.day }
            for (phone, step) in steps { phone.take(step) }
            out["plain"] = me.offers(q.capture, seen, day: q.day, about: nil)
            if let about = q.about { out["described"] = me.offers(q.capture, seen, day: q.day, about: about) }
            if let choice = q.choice {
                out["chose"] = me.offers(q.capture, seen, day: q.day, about: nil, choice: choice)
                out["filled"] = me.offers(q.capture, seen, day: q.day, about: nil, choice: choice, alike: q.alike)
                out["asOwn"] = me.offers(q.capture, seen, day: q.day, about: nil, choice: choice, asOwn: true)
            }
            // And with the learning forgotten: only what is on the lists still speaks.
            defaults.removePersistentDomain(forName: suite)
            if !q.me.history.isEmpty { out["unlearned"] = me.offers(q.capture, seen, day: q.day, about: nil) }
            print(String(decoding: try! JSONSerialization.data(withJSONObject: out, options: [.sortedKeys]), as: UTF8.self))
            fflush(stdout)
        }
        defaults.removePersistentDomain(forName: suite)
    }
}
