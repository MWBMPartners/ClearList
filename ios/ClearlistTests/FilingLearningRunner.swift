//
//  FilingLearningRunner.swift
//  ClearlistTests
//
//  How the app learns where a person puts things, measured over time. Made-up people file things for simulated weeks
//  (FilingLearningScenarios.json, made by supabase/eval/learning/make.mjs); after 0, 5, 10, 20 and 50 filings the runner
//  asks, for things the person never filed, which list comes first. It drives the app's own code and storage and no copy
//  of the rules: `FilingMemoryStore` over a real `UserDefaults` suite, `ListPurpose.profile`, `DestinationSuggest.suggest`,
//  put together as `InboxChoiceModel.makeItem` and `InboxStore.learnItem` put them together. The same file's `cases` check
//  single behaviours (a correction, an undo, a relaunch, Forget, sign-out…).
//
//  Shared by the app's tests (FilingLearningTests) and `scripts/check-filing-learning.sh` (macOS, no simulator, prints the
//  learning curve), so it uses no test framework. Android: `FilingLearningTest`, which must give the same figures.
//

import Foundation
#if canImport(Clearlist)
@testable import Clearlist
#endif

nonisolated enum FilingLearningRunner {
    struct Thing: Decodable { var title: String, type: String?, concepts: [String], belongs: [String] }
    struct ListSpec: Decodable {
        var key: String, id: String, name: String, purpose: String?, type: String?, kind: String?, shared: Bool?, items: [String], used: Bool?
    }
    struct Filing: Decodable { var thing: String, list: String, odd: Bool?, usual: String? }
    struct Probe: Decodable { var thing: String, list: String }
    struct Person: Decodable {
        var key: String, set: String, about: String, startDay: Int, lists: [ListSpec], things: [String: Thing], filings: [Filing], probes: [Probe]
    }
    struct Step: Decodable {
        var op: String, id: String?, thing: Thing?, list: String?, filing: String?, to: String?, name: String?, archived: Bool?, n: Int?
        var words: String?, key: String?, label: String?, first: String??, preselect: Bool?, offered: [String]?, absent: [String]?, reason: String?
        var learned: Bool?, stored: Bool?, chosen: Bool?

        enum CodingKeys: String, CodingKey {
            case op, id, thing, list, filing, to, name, archived, n, words, key, label, first, preselect, offered, absent, reason, learned, stored, chosen
        }
        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            op = try c.decode(String.self, forKey: .op)
            id = try c.decodeIfPresent(String.self, forKey: .id); thing = try c.decodeIfPresent(Thing.self, forKey: .thing)
            list = try c.decodeIfPresent(String.self, forKey: .list); filing = try c.decodeIfPresent(String.self, forKey: .filing)
            to = try c.decodeIfPresent(String.self, forKey: .to); name = try c.decodeIfPresent(String.self, forKey: .name)
            archived = try c.decodeIfPresent(Bool.self, forKey: .archived); n = try c.decodeIfPresent(Int.self, forKey: .n)
            words = try c.decodeIfPresent(String.self, forKey: .words); key = try c.decodeIfPresent(String.self, forKey: .key)
            label = try c.decodeIfPresent(String.self, forKey: .label); preselect = try c.decodeIfPresent(Bool.self, forKey: .preselect)
            offered = try c.decodeIfPresent([String].self, forKey: .offered); absent = try c.decodeIfPresent([String].self, forKey: .absent)
            reason = try c.decodeIfPresent(String.self, forKey: .reason); learned = try c.decodeIfPresent(Bool.self, forKey: .learned)
            stored = try c.decodeIfPresent(Bool.self, forKey: .stored); chosen = try c.decodeIfPresent(Bool.self, forKey: .chosen)
            // "first": null says nothing may be offered; no "first" says nothing about it.
            first = c.contains(.first) ? .some(try c.decodeIfPresent(String.self, forKey: .first)) : nil
        }
    }
    struct Case: Decodable { var name: String, lists: [ListSpec], steps: [Step] }
    struct Floors: Decodable {
        /// By checkpoint: the least share (in hundredths) of `assert` people's probes whose right list comes first.
        var first: [String: Int]?
        /// The least the last checkpoint must be above the first, in hundredths.
        var gain: Int?
        /// The most marks ("chosen for the person") that were wrong, of every hundred made, and the most in all.
        var wrongMarksPerHundred: Int?
        var wrongMarks: Int?
        /// Both phones must print exactly these lines (`curve` below): a change to the rules changes them knowingly.
        var exact: [String]?
    }
    struct Scenarios: Decodable { var checkpoints: [Int], floors: Floors, people: [Person], cases: [Case] }

    // MARK: The phone

    /// One list as the phone holds it, with what is in it, newest first.
    struct Held {
        var spec: ListSpec
        var archived = false
        var items: [(id: UUID, title: String, facts: ItemFacts?)] = []
        var kind: String { spec.kind ?? "list" }
    }

    /// One account's lists and what this phone remembers of their filing.
    final class Phone {
        let defaults: UserDefaults
        var account: String
        var lists: [Held]
        var day: Int
        private var made = 0
        /// A filing by its label: the item, what it meant, and where it went.
        var filed: [String: (item: UUID, thing: Thing, list: String)] = [:]

        init(defaults: UserDefaults, account: String, lists: [ListSpec], day: Int) {
            (self.defaults, self.account, self.day) = (defaults, account, day)
            self.lists = lists.map { Held(spec: $0) }
            for index in self.lists.indices { self.lists[index].items = self.lists[index].spec.items.map { (newID(), $0, nil) } }
        }

        var store: FilingMemoryStore { FilingMemoryStore(defaults: defaults, scope: account) }
        func index(_ key: String) -> Int? { lists.firstIndex { $0.spec.key == key } }
        private func newID() -> UUID { made += 1; return UUID(uuidString: String(format: "00000000-0000-4000-8000-%012d", made))! }
        private var today: String {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = TimeZone(identifier: "UTC")!
            let parts = calendar.dateComponents([.year, .month, .day], from: Date(timeIntervalSince1970: Double(day) * 86_400))
            return String(format: "%04d-%02d-%02d", parts.year!, parts.month!, parts.day!)
        }

        static func facts(_ thing: Thing) -> ItemFacts {
            var json: [String: Any] = ["v": 1, "concepts": thing.concepts]
            if let type = thing.type { json["type"] = type }
            // Something printed, as a reading of a real capture has: only then may a list be marked for the person.
            if thing.type != nil { json["fields"] = [["id": "f1", "label": "Seen", "kind": "text", "basis": "printed", "text": thing.title]] }
            let text = String(decoding: try! JSONSerialization.data(withJSONObject: json, options: [.sortedKeys]), as: UTF8.self)
            guard case .facts(let facts) = ItemFacts.read(text) else { return ItemFacts() }
            return facts
        }

        /// Where the review screen would offer to save `thing`: `InboxChoiceModel.makeItem`, with this phone's lists.
        func offers(_ thing: Thing) -> (ids: [String], preselect: Bool, reasons: [String]) {
            let memory = store.memory
            let containers = lists.map {
                DestinationContainer(id: $0.spec.id, name: $0.spec.name, kind: $0.kind, groupId: nil, editable: true, archived: $0.archived,
                                     shared: $0.spec.shared, lastUsed: nil, lastDay: nil)
            }
            let ids = Set(DestinationSuggest.eligible(containers).filter { $0.kind != "group" }.map(\.id))
            let since = Dictionary(memory.chosen.reversed().enumerated().map { ($1, $0) }, uniquingKeysWith: min)
            let profiles = lists.filter { ids.contains($0.spec.id) }.map { list in
                ListPurpose.profile(id: list.spec.id, name: list.spec.name, purpose: list.spec.purpose,
                                    kindWords: (ListType(rawValue: list.spec.type ?? "") ?? .general).everydayWords,
                                    items: list.items.prefix(ListPurpose.maxItems).map { item in
                                        let id = item.id.uuidString.lowercased()
                                        return PurposeItem(title: item.title, type: item.facts?.type, concepts: item.facts?.concepts,
                                                           chosen: since[id] != nil, belongs: FilingLearningRunner.keptUnder(memory, id), since: since[id])
                                    })
            }
            let result = DestinationSuggest.suggest(DestinationInput(
                type: DestinationItemType.notSure.rawValue, title: thing.title, containers: containers, learning: DestinationLearningState(),
                today: today,
                capture: CaptureContext(meaning: CaptureMeaning(Self.facts(thing), title: thing.title, belongs: thing.belongs),
                                        rules: memory.rules.map(\.rule), profiles: profiles, account: account,
                                        learned: MeaningLearningState(account: account, state: memory.meaning))))
            let shown = result.suggestions.filter { $0.kind != nil && $0.kind != "newTrip" && !$0.calendar }
            return (shown.compactMap { $0.id }, result.preselect && shown.first == result.suggestions.first, shown.map { $0.reason })
        }

        /// The person saves `thing` to a list themselves: `InboxStore.learnItem`, and the item appears in the list.
        func file(_ thing: Thing, to key: String, label: String) {
            guard let at = index(key) else { return }
            let item = newID(), facts = Self.facts(thing)
            let choice = Destination(calendar: false, kind: lists[at].kind, id: lists[at].spec.id)
            store.change { FilingLearningRunner.record(&$0, CaptureMeaning(facts, title: thing.title), account: account, item: item, choice: choice, today: day, belongs: thing.belongs) }
            lists[at].items.insert((item, thing.title, facts), at: 0)
            filed[label] = (item, thing, key)
        }

        /// The person takes a save back: `InboxStore.forgetChoice`, and the item leaves the list.
        func undo(_ label: String) {
            guard let was = filed[label], let at = index(was.list) else { return }
            let choice = Destination(calendar: false, kind: lists[at].kind, id: lists[at].spec.id)
            store.change { $0.forget(CaptureMeaning(Self.facts(was.thing), title: was.thing.title), account: account, item: was.item, choice: choice) }
            lists[at].items.removeAll { $0.id == was.item }
            filed[label] = nil
        }

        /// The person moves a saved item to another list.
        /// The person moves a saved item to another list, or (`back`) takes that move back with Undo.
        func move(_ label: String, to key: String, back: Bool = false) {
            guard let was = filed[label], let from = index(was.list), let to = index(key), let item = lists[from].items.first(where: { $0.id == was.item }) else { return }
            lists[from].items.removeAll { $0.id == was.item }
            lists[to].items.insert(item, at: 0)
            let (old, new) = (Destination(calendar: false, kind: lists[from].kind, id: lists[from].spec.id), Destination(calendar: false, kind: lists[to].kind, id: lists[to].spec.id))
            let meaning = CaptureMeaning(Self.facts(was.thing), title: was.thing.title)
            store.change {
                if back { $0.unmoved(meaning, account: account, to: old) }
                else { $0.moved(meaning, account: account, item: was.item, from: old, to: new, today: day) }
            }
            filed[label] = (was.item, was.thing, key)
        }
    }

    // MARK: What the app calls
    // The places where this runner has to say what the app does with a choice. They are the app's own calls, as
    // `InboxStore.learnItem`, `InboxChoiceModel.profiles` and a move between lists make them.

    static func record(_ memory: inout FilingMemory, _ meaning: CaptureMeaning, account: String, item: UUID, choice: Destination, today: Int,
                       belongs: [String]) {
        memory.record(meaning, account: account, item: item, choice: choice, today: today, belongs: belongs)
    }

    static func keptUnder(_ memory: FilingMemory, _ item: String) -> [String]? { memory.belongs?[item] }


    // MARK: The curve

    struct Point { var first = 0, offered = 0, asked = 0, unusedFirst = 0, unusedAsked = 0 }
    struct Curve { var person: String, set: String, points: [Point], marked = 0, wrong = 0 }

    static func curve(_ person: Person, checkpoints: [Int], defaults: UserDefaults) -> Curve {
        let phone = Phone(defaults: defaults, account: person.key, lists: person.lists, day: person.startDay)
        FilingMemoryStore.removeAll(scope: person.key, defaults: defaults)
        var out = Curve(person: person.key, set: person.set, points: [])
        func id(_ key: String) -> String { person.lists.first { $0.key == key }!.id }
        func measure() {
            var point = Point()
            for probe in person.probes {
                let offers = phone.offers(person.things[probe.thing]!), right = id(probe.list)
                let unused = person.lists.first { $0.key == probe.list }!.used == false
                point.asked += 1
                if offers.ids.first == right { point.first += 1 }
                if offers.ids.contains(right) { point.offered += 1 }
                if unused { point.unusedAsked += 1; if offers.ids.first == right { point.unusedFirst += 1 } }
            }
            out.points.append(point)
        }
        for (n, filing) in person.filings.enumerated() {
            if checkpoints.contains(n) { measure() }
            let thing = person.things[filing.thing]!
            // What the screen marked before the person chose: a mark for another list than things like this go to is a wrong one.
            let offers = phone.offers(thing)
            if offers.preselect { out.marked += 1; if offers.ids.first != id(filing.usual ?? filing.list) { out.wrong += 1 } }
            phone.file(thing, to: filing.list, label: "\(n)")
            phone.day += 2
        }
        if checkpoints.contains(person.filings.count) { measure() }
        FilingMemoryStore.removeAll(scope: person.key, defaults: defaults)
        return out
    }

    /// The table, one line a person, and one a set. Both phones print the same lines.
    static func table(_ curves: [Curve], checkpoints: [Int]) -> [String] {
        func share(_ hits: Int, _ of: Int) -> Int { of == 0 ? 0 : (hits * 100 + of / 2) / of }
        func line(_ name: String, _ all: [Curve]) -> String {
            let cells = checkpoints.indices.map { i in String(format: "%3d", share(all.reduce(0) { $0 + $1.points[i].first }, all.reduce(0) { $0 + $1.points[i].asked })) }
            let last = checkpoints.count - 1
            let offered = share(all.reduce(0) { $0 + $1.points[last].offered }, all.reduce(0) { $0 + $1.points[last].asked })
            let unused = [0, last].map { i in share(all.reduce(0) { $0 + $1.points[i].unusedFirst }, all.reduce(0) { $0 + $1.points[i].unusedAsked }) }
            return "\(name.padding(toLength: 8, withPad: " ", startingAt: 0)) | \(cells.joined(separator: " ")) | offered \(String(format: "%3d", offered))"
                + " | unused lists \(String(format: "%3d", unused[0])) -> \(String(format: "%3d", unused[1]))"
                + " | marked \(String(format: "%3d", all.reduce(0) { $0 + $1.marked })) wrong \(String(format: "%2d", all.reduce(0) { $0 + $1.wrong }))"
        }
        var lines = ["right list first, % of probes, after \(checkpoints.map(String.init).joined(separator: ", ")) filings"]
        for set in ["tuning", "assert"] {
            let mine = curves.filter { $0.set == set }
            lines += mine.map { line($0.person, [$0]) }
            lines.append(line(set.uppercased(), mine))
        }
        return lines
    }

    // MARK: Single behaviours

    static func run(_ item: Case, defaults: UserDefaults) -> [String] {
        let home = "me"
        for account in [home, "someone-else"] { FilingMemoryStore.removeAll(scope: account, defaults: defaults) }
        var phone = Phone(defaults: defaults, account: home, lists: item.lists, day: 20_454)
        var failures: [String] = []
        func id(_ key: String) -> String { item.lists.first { $0.key == key }?.id ?? key }
        func fail(_ step: Step, _ what: String) { failures.append("\(item.name): \(step.label ?? step.op): \(what)") }
        for step in item.steps {
            switch step.op {
            case "file": phone.file(step.thing!, to: step.list!, label: step.id!); phone.day += 2
            case "undo": phone.undo(step.filing!)
            case "move": phone.move(step.filing!, to: step.to!)
            case "unmove": phone.move(step.filing!, to: step.to!, back: true)
            case "rename": if let at = phone.index(step.list!) { phone.lists[at].spec.name = step.name! }
            case "archive": if let at = phone.index(step.list!) { phone.lists[at].archived = step.archived! }
            case "delete": phone.lists.removeAll { $0.spec.key == step.list! }
            case "days": phone.day += step.n!
            case "relaunch":
                // Nothing is kept in memory between two runs of the app: a new phone object reads what was stored.
                defaults.synchronize()
                let again = Phone(defaults: defaults, account: phone.account, lists: [], day: phone.day)
                (again.lists, again.filed) = (phone.lists, phone.filed)
                phone = again
            case "clear": phone.store.forgetLearned()
            case "signOut": FilingMemoryStore.removeAll(scope: phone.account, defaults: defaults)
            case "account": phone.account = step.key!
            case "writeRule":
                guard let at = phone.index(step.list!) else { break }
                phone.store.change { $0.write(step.words!, target: Destination(calendar: false, kind: phone.lists[at].kind, id: phone.lists[at].spec.id)) }
            case "expectNoRule":
                if phone.store.memory.learned(today: phone.day).contains(where: { $0.choice.id == id(step.list!) }) { fail(step, "a habit for \(step.list!) is still in force") }
            case "expectEmpty":
                if step.learned == true, !phone.store.memory.learned(today: phone.day).isEmpty { fail(step, "something learned is still in force") }
                if step.chosen == true, !phone.store.memory.chosen.isEmpty || !(phone.store.memory.belongs ?? [:]).isEmpty { fail(step, "a choice is still remembered") }
                if step.stored == true, defaults.object(forKey: FilingMemoryStore.key(phone.account)) != nil { fail(step, "something is still stored") }
            case "expect":
                let offers = phone.offers(step.thing!)
                if let first = step.first, offers.ids.first != first.map(id) { fail(step, "first is \(offers.ids.first ?? "nothing"), not \(first ?? "nothing")") }
                if let preselect = step.preselect, offers.preselect != preselect { fail(step, "marked: \(offers.preselect)") }
                for key in step.offered ?? [] where !offers.ids.contains(id(key)) { fail(step, "\(key) isn't offered") }
                for key in step.absent ?? [] where offers.ids.contains(id(key)) { fail(step, "\(key) is offered") }
                if let reason = step.reason, offers.reasons.first != reason { fail(step, "the reason is \(offers.reasons.first ?? "none")") }
            default: fail(step, "an op this runner doesn't know")
            }
        }
        for account in [home, "someone-else"] { FilingMemoryStore.removeAll(scope: account, defaults: defaults) }
        return failures
    }

    // MARK: Everything

    struct Outcome { var lines: [String], failures: [String] }

    static func run(_ data: Data, defaults: UserDefaults) -> Outcome {
        guard let all = try? JSONDecoder().decode(Scenarios.self, from: data) else { return Outcome(lines: [], failures: ["the scenarios can't be read"]) }
        var failures = all.cases.flatMap { run($0, defaults: defaults) }
        let curves = all.people.map { curve($0, checkpoints: all.checkpoints, defaults: defaults) }
        let lines = table(curves, checkpoints: all.checkpoints)

        // The floors are measured on the `assert` people only.
        let held = curves.filter { $0.set == "assert" }
        func share(_ i: Int) -> Int { (held.reduce(0) { $0 + $1.points[i].first } * 100) / max(1, held.reduce(0) { $0 + $1.points[i].asked }) }
        for (i, checkpoint) in all.checkpoints.enumerated() {
            if let least = all.floors.first?[String(checkpoint)], share(i) < least { failures.append("after \(checkpoint) filings the right list is first for \(share(i))%, under the floor of \(least)%") }
            if i > 0, share(i) + 2 < share(i - 1) { failures.append("it got worse between \(all.checkpoints[i - 1]) and \(checkpoint) filings: \(share(i - 1))% to \(share(i))%") }
        }
        let last = all.checkpoints.count - 1
        if let gain = all.floors.gain, share(last) - share(0) < gain { failures.append("learning gained \(share(last) - share(0)) points, under \(gain)") }
        let unused = [0, last].map { i in (held.reduce(0) { $0 + $1.points[i].unusedFirst }, held.reduce(0) { $0 + $1.points[i].unusedAsked }) }
        if unused[1].0 < unused[0].0 { failures.append("lists nobody used got worse: \(unused[0].0) of \(unused[0].1) right at first, \(unused[1].0) at the end") }
        let (marked, wrong) = (held.reduce(0) { $0 + $1.marked }, held.reduce(0) { $0 + $1.wrong })
        if let most = all.floors.wrongMarks, wrong > most { failures.append("\(wrong) wrong marks, over \(most)") }
        if let most = all.floors.wrongMarksPerHundred, wrong * 100 > most * max(1, marked) { failures.append("\(wrong) of \(marked) marks were wrong, over \(most) in a hundred") }
        if let exact = all.floors.exact, exact != lines { failures.append("the curve isn't the one written down (floors.json `exact`): both phones must print the same") }
        return Outcome(lines: lines, failures: failures)
    }
}
