//
//  ListAboutTests.swift
//  ClearlistTests
//
//  "Learn What My Lists Are For" (ServicesListAbout.swift; API_CONTRACT §17.9): nothing is sent while it is off, each list is
//  read once, which lists go and what of them, what ends a round, and what turning off, signing out and removing words leave.
//  Android's `ListAboutReaderTest` has the same cases.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// A stand-in for the `assistant` function's three `lists` ops. It keeps every body it was sent.
@MainActor
private final class StubLists: AskTransport {
    var bodies: [[String: Any]] = []
    var available = true, consent = false, offline = false
    /// A refusal for each coming `lists` call, in order; nil answers it.
    var refusals: [(Int, String)?] = []
    var skipped: [String: String] = [:]
    var words = ["bird watching", "nature"]
    /// Runs before a `lists` call is answered.
    var meanwhile: () async -> Void = {}

    var ops: [String] { bodies.compactMap { $0["op"] as? String } }
    var asked: [[[String: Any]]] { bodies.compactMap { $0["lists"] as? [[String: Any]] } }

    func post(_ body: [String: Any], timeout: TimeInterval) async throws -> (status: Int, data: Data) {
        bodies.append(body)
        if offline { throw URLError(.notConnectedToInternet) }
        func answer(_ object: [String: Any], _ status: Int = 200) throws -> (status: Int, data: Data) {
            (status, try JSONSerialization.data(withJSONObject: object.merging(["v": 1]) { a, _ in a }))
        }
        guard body["op"] as? String == "lists" else {
            if body["op"] as? String == "lists_consent" { consent = body["version"] as? Int == 1 }
            return try answer(["available": available, "consent": consent, "consent_version": 1])
        }
        await meanwhile()
        if !refusals.isEmpty, let (status, code) = refusals.removeFirst() { return try answer(["error": "x", "code": code], status) }
        return try answer(["lists": (body["lists"] as? [[String: Any]] ?? []).map { row -> [String: Any] in
            let id = row["id"] as? String ?? ""
            return skipped[id].map { ["id": id, "skipped": $0] } ?? ["id": id, "words": words]
        }])
    }
}

@MainActor
private final class Rig {
    let container: ModelContainer
    let defaults: UserDefaults
    let server = StubLists()
    var scope = "ada", today = 20_000, allowed = true
    var lists: [ClearList] = []
    private(set) var reader: ListAboutReader!

    init() throws {
        container = try ModelContainer(for: ClearList.self, ListItem.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        defaults = try #require(UserDefaults(suiteName: "ListAboutTests.\(UUID().uuidString)"))
        reader = ListAboutReader(
            client: AskClient(transport: server),
            places: { [unowned self] in InboxPlaces(lists: self.lists, scope: self.scope, canAdd: { !$0.isSharedViewer }) },
            store: { [unowned self] in self.store }, isAllowed: { [unowned self] in self.allowed }, today: { [unowned self] in self.today },
            locale: Locale(identifier: "en_GB"))
    }

    var store: FilingMemoryStore { FilingMemoryStore(defaults: defaults, scope: scope) }
    var about: ListsAbout? { store.memory.about }

    @discardableResult
    func list(_ name: String, _ items: [String] = ["Hide", "Scope"], _ change: (ClearList) -> Void = { _ in }) -> ClearList {
        let list = ClearList(name: name)
        list.backupAccountScope = scope
        container.mainContext.insert(list)
        for (index, name) in items.enumerated() {
            let item = ListItem(name: name, emoji: "", category: .other, sortOrder: index)
            item.createdAt = Date(timeIntervalSince1970: Double(index))
            container.mainContext.insert(item)
            list.items.append(item)
        }
        change(list)
        lists.append(list)
        return list
    }

    func id(_ list: ClearList) -> String { list.id.uuidString.lowercased() }
    func on() async { await reader.turnOn(); await reader.run() }
}

@MainActor
@Suite struct ListAboutTests {
    @Test func whileItIsOffNothingIsSent() async throws {
        let rig = try Rig()
        rig.list("Hide notes")
        await rig.reader.run()
        await rig.reader.run(byHand: true)
        await rig.reader.turnOff()
        #expect(rig.server.bodies.isEmpty)
        // Nor where V2, the inbox or the server's own switch is off: not even whether it is there.
        rig.allowed = false
        await rig.reader.load()
        #expect(rig.server.bodies.isEmpty && !rig.reader.isOn)
        // A guest has no account to agree for.
        (rig.allowed, rig.scope) = (true, "guest")
        await rig.reader.load(); await rig.reader.turnOn(); await rig.reader.run()
        #expect(rig.server.bodies.isEmpty)
    }

    @Test func turningItOnRecordsTheAgreementThenReadsEachListOnce() async throws {
        let rig = try Rig()
        let hide = rig.list("Hide notes")
        await rig.on()
        #expect(rig.server.ops == ["lists_consent", "lists"] && rig.server.bodies[0]["version"] as? Int == ListAboutReader.noticeVersion)
        #expect(rig.server.bodies[1]["locale"] as? String == "en-GB")
        #expect(rig.about?.words(for: rig.id(hide), named: "Hide notes") == ["bird watching", "nature"])
        #expect(rig.reader.isOn && rig.reader.counts == (1, 0) && !rig.reader.isReading)
        // Editing it, another day, another start of the app: not again.
        hide.items.first?.name = "Binoculars"
        rig.today += 1
        await rig.reader.run(); await rig.reader.run(byHand: true)
        #expect(rig.server.asked.count == 1)
        // A new list is.
        rig.list("Second list")
        await rig.reader.run()
        #expect(rig.server.asked.count == 2 && rig.server.asked[1].count == 1)
    }

    @Test func withoutTheServersYesItStaysOff() async throws {
        let rig = try Rig()
        rig.list("Hide notes")
        rig.server.available = false
        await rig.on()
        #expect(!rig.reader.isOn && rig.reader.message != nil && rig.server.ops == ["lists_consent"])
        rig.server.offline = true
        await rig.on()
        #expect(!rig.reader.isOn && rig.about == nil && rig.server.asked.isEmpty)
    }

    @Test func onlyListsThatMayGoAreSentAndOnlyWhatIsNeededOfThem() async throws {
        let rig = try Rig()
        let mine = rig.list("Hide notes", (1...15).map { "Bird \($0)" }) { $0.listType = .todo }
        let shared = rig.list("Shared", ["Somebody's words"]) { $0.isSharedRemotely = true; $0.sharedAccountScope = "ada"; $0.shareRole = "editor" }
        rig.list("Only here") { $0.backupAccountScope = nil }
        rig.list("Another account's") { $0.backupAccountScope = "ben" }
        rig.list("Kept") { $0.id = InboxKeptList.id(for: "ada") }
        rig.list("Archived") { $0.isArchived = true }
        rig.list("Template") { $0.isTemplate = true }
        rig.list("Only viewed") { $0.isSharedRemotely = true; $0.sharedAccountScope = "ada"; $0.shareRole = "viewer" }
        rig.list("Stop") { $0.parentListID = UUID() }
        rig.list("Empty, with its purpose", []) { $0.purpose = "Owls" }
        let empty = rig.list(String(repeating: "🦉", count: 100), [])
        await rig.on()
        let sent = Dictionary(uniqueKeysWithValues: try #require(rig.server.asked.first).map { ($0["id"] as? String ?? "", $0) })
        #expect(Set(sent.keys) == [rig.id(mine), rig.id(shared), rig.id(empty)])
        let own = try #require(sent[rig.id(mine)]?["own"] as? [String: Any])
        #expect(Set(own.keys) == ["name", "kind", "items"] && own["kind"] as? String == "todo")
        #expect(own["items"] as? [String] == (4...15).reversed().map { "Bird \($0)" })
        // A shared list's words aren't sent: the server reads what this person may send of it.
        #expect(sent[rig.id(shared)]?["own"] is NSNull && Set(sent[rig.id(shared)]?.keys.map { $0 } ?? []) == ["id", "own"])
        #expect((sent[rig.id(empty)]?["own"] as? [String: Any])?["name"] as? String == String(repeating: "🦉", count: 60))
    }

    @Test func tenListsAtATimeAndTheFirstRefusalEndsTheRound() async throws {
        let rig = try Rig()
        for n in 1...25 { rig.list("List \(n)") }
        rig.server.refusals = [nil, (503, "paused")]
        await rig.on()
        #expect(rig.server.asked.map(\.count) == [10, 10])
        #expect(rig.reader.stopped == "paused" && rig.reader.counts == (10, 15))
        // Not again by itself that day, though the app is opened again.
        await rig.reader.run()
        #expect(rig.server.asked.count == 2)
        rig.today += 1
        await rig.reader.run()
        #expect(rig.server.asked.map(\.count) == [10, 10, 10, 5] && rig.reader.stopped == nil && rig.reader.counts == (25, 0))
        let units = rig.server.bodies.compactMap { $0["unit"] as? String }
        #expect(Set(units).count == 4)
    }

    @Test(arguments: [(429, "limit_reached", "limit"), (429, "rate_limited", "paused"), (403, "ask_unavailable", "unavailable"),
                      (422, "no_answer", "failed"), (504, "try_again", "failed")])
    func aRefusalSaysWhyAndTheirOwnTapTriesAgain(status: Int, code: String, reason: String) async throws {
        let rig = try Rig()
        rig.list("Hide notes")
        rig.server.refusals = [(status, code)]
        await rig.on()
        #expect(rig.reader.stopped == reason && rig.server.asked.count == 1 && rig.reader.isOn)
        await rig.reader.run()
        #expect(rig.server.asked.count == 1)
        await rig.reader.run(byHand: true)
        #expect(rig.server.asked.count == 2 && rig.reader.stopped == nil && rig.reader.counts == (1, 0))
    }

    @Test func aListThatNeverGetsAnAnswerIsAskedAboutThreeTimesAtMost() async throws {
        let rig = try Rig()
        let bad = rig.list("Hide notes"), gone = rig.list("Not there yet")
        rig.server.skipped = [rig.id(gone): "not_found"]
        rig.server.refusals = Array(repeating: (502, "no_answer"), count: 2)
        await rig.on()
        for _ in 0..<6 { rig.today += 1; await rig.reader.run() }
        #expect(rig.server.asked.map(\.count) == [2, 2, 2])
        #expect(rig.about?.lists[rig.id(bad)]?.words.isEmpty == false && rig.about?.lists[rig.id(gone)]?.reads == 3)
    }

    @Test func offlineIsNotARefusal() async throws {
        let rig = try Rig()
        rig.list("Hide notes")
        await rig.reader.turnOn()
        rig.server.offline = true
        await rig.reader.run()
        #expect(rig.reader.stopped == "offline" && rig.about?.lists.isEmpty == true)
        rig.server.offline = false
        await rig.reader.run()
        #expect(rig.reader.stopped == nil && rig.reader.counts == (1, 0))
    }

    @Test func aRenamedListIsReadOnceMoreAndItsOldWordsStopCounting() async throws {
        let rig = try Rig()
        let list = rig.list("Hide notes")
        await rig.on()
        list.name = "HIDE notes!"
        await rig.reader.run()
        #expect(rig.server.asked.count == 1 && rig.about?.words(for: rig.id(list), named: list.name) != nil)
        list.name = "Loft"
        #expect(rig.about?.words(for: rig.id(list), named: "Loft") == nil)
        rig.server.words = ["storage"]
        await rig.reader.run()
        #expect(rig.about?.words(for: rig.id(list), named: "Loft") == ["storage"])
        for name in ["Cellar", "Attic", "Shed"] { list.name = name; await rig.reader.run() }
        #expect(rig.server.asked.count == ListsAbout.maxReads)
    }

    @Test func removedWordsStayRemoved() async throws {
        let rig = try Rig()
        let one = rig.list("Hide notes"), two = rig.list("Second")
        await rig.on()
        rig.store.change { $0.about?.remove("nature", from: rig.id(one)) }
        #expect(rig.about?.words(for: rig.id(one), named: "Hide notes") == ["bird watching"])
        rig.store.change { $0.about?.clear() }
        one.name = "Another name"
        await rig.reader.run(byHand: true)
        #expect(rig.server.asked.count == 1 && rig.about?.words(for: rig.id(two), named: "Second") == [])
        // "Forget" and "Reset" take the words too, and leave the setting as the person has it.
        rig.store.change { $0.about?.record("x", named: "X", words: ["y"], missing: false, today: 1); $0.write("tiles", target: Destination(calendar: false, kind: "list", id: "x")) }
        rig.store.forgetLearned()
        #expect(rig.about?.lists["x"]?.words == [] && rig.store.memory.rules.count == 1)
        #expect(rig.store.memory.emptied().rules.isEmpty && rig.store.memory.emptied().about != nil)
    }

    @Test func turningItOffRemovesEveryWordAndWithdraws() async throws {
        let rig = try Rig()
        rig.list("Hide notes")
        await rig.on()
        rig.server.offline = true
        await rig.reader.turnOff()
        #expect(!rig.reader.isOn && rig.about == nil && rig.store.memory.withdrawsAbout == true)
        // The server hears of it when it can be reached, and nothing else is sent.
        rig.server.offline = false
        await rig.reader.run()
        #expect(!rig.server.consent && rig.store.memory.withdrawsAbout == nil && rig.server.asked.count == 1)
        await rig.reader.run()
        #expect(rig.server.ops == ["lists_consent", "lists", "lists_consent", "lists_consent"])
    }

    @Test func anAnswerThatComesAfterItWasTurnedOffOrSignedOutIsDropped() async throws {
        let off = try Rig()
        off.list("Hide notes")
        off.server.meanwhile = { [unowned off] in await off.reader.turnOff() }
        await off.on()
        #expect(off.about == nil && !off.reader.isOn)

        let out = try Rig()
        out.list("Hide notes")
        out.server.meanwhile = { [unowned out] in
            InboxLearningStore.removeAll(scope: "ada", defaults: out.defaults)   // what signing out and deleting the account do
            out.scope = "ben"
        }
        await out.on()
        #expect(out.defaults.object(forKey: FilingMemoryStore.key("ada")) == nil && out.about == nil)
    }

    @Test func withdrawnOnAnotherDeviceItIsOffHereToo() async throws {
        let rig = try Rig()
        rig.list("Hide notes")
        await rig.on()
        rig.server.consent = false
        await rig.reader.load()
        #expect(!rig.reader.isOn && rig.about == nil && rig.reader.message == ListAboutText.endedElsewhere)

        await rig.reader.turnOn()
        rig.server.refusals = [(403, "consent_required")]
        await rig.reader.run()
        #expect(!rig.reader.isOn && rig.about == nil)
    }

    @Test func theWordsReachTheRankingAndTheDownloadAndOnlyUnderTheirName() async throws {
        let rig = try Rig()
        let list = rig.list("Blue tin", [])
        rig.list("Front desk", [])
        await rig.on()
        let places = InboxPlaces(lists: rig.lists, scope: "ada", canAdd: { _ in true })
        let ids = Set(rig.lists.map(rig.id))
        func about() -> [String]? { InboxChoiceModel.profiles(places, ids: ids, memory: rig.store.memory).first { $0.id == rig.id(list) }?.about }
        #expect(about() == ["bird watching", "nature"])
        let file = try #require(try JSONSerialization.jsonObject(with: DeviceExport.json(in: rig.container.mainContext, about: rig.about)) as? [String: Any])
        #expect((file["list_readings"] as? [[String: Any]])?.first { $0["list_id"] as? String == rig.id(list) }?["words"] as? [String] == ["bird watching", "nature"])
        list.name = "Red tin"
        #expect(about() == nil)
        // Off, there is nothing to rank by.
        await rig.reader.turnOff()
        #expect(about() == nil)
    }

    @Test func memoryFromBeforeThisReadsAsOff() throws {
        // Exactly what a phone wrote before this setting: a memory whose setting was never touched has no key for it.
        let old = try JSONEncoder().encode(FilingMemory(chosen: ["a"]))
        let keys = try #require(try JSONSerialization.jsonObject(with: old) as? [String: Any]).keys
        #expect(Set(keys) == ["meaning", "labels", "chosen", "rules", "refused"])
        let memory = try JSONDecoder().decode(FilingMemory.self, from: old)
        #expect(memory.about == nil && memory.chosen == ["a"])
    }

    @Test func everyStateHasItsOwnWords() {
        func state(_ stopped: String? = nil, _ read: Int = 0, _ waiting: Int = 0, on: Bool = true, reading: Bool = false) -> String {
            ListAboutText.state(isOn: on, isReading: reading, stopped: stopped, read: read, waiting: waiting)
        }
        let all = [state(on: false), state("offline", on: false), state(reading: true), state("offline"), state("limit"), state("paused"),
                   state("unavailable"), state("failed"), state(nil, 0), state(nil, 1), state(nil, 2), state(nil, 2, 3)]
        #expect(Set(all).count == all.count)
        #expect(ListAboutText.notice.contains("Anthropic") && ListAboutText.notice.contains("consent") && !ListAboutText.notice.contains("remove the personal"))
    }
}
