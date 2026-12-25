//
//  UniversalListsTests.swift
//  ClearlistTests
//
//  What a list is for, what is remembered about where things go, one item in several lists, "Kept for later" and the
//  list suggested for related things (ClearList V2 A12, U4), and details written before the server could take them.
//  Made-up data only.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let tile = #"{"v":1,"type":"tile","concepts":["bathroom","flooring"],"fields":[{"id":"f1","label":"Size","kind":"text","text":"20 cm","basis":"printed","said":"200mm"}],"places":[{"id":"p1","role":"taken","lat":1,"lon":2,"basis":"seen"}]}"#

@MainActor @Suite struct UniversalListsTests {

    @Test func thePurposeSuggestionCases() throws {
        struct Vectors: Decodable {
            struct Case: Decodable { var name: String; var concepts: [[String]]; var expected: String? }
            var cases: [Case]
        }
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("ListPurposeSuggestionVectors.json")
        for test in try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url)).cases {
            #expect(ListPurpose.suggestedPurpose(test.concepts) == test.expected, "\(test.name)")
        }
    }

    @Test func aChoiceIsRememberedRepeatedAcceptedAndTakenBack() throws {
        let target = Destination(calendar: false, kind: "list", id: "a")
        let meaning = CaptureMeaning(title: "Kiln day", type: "pottery class", concepts: ["pottery", "evening classes"],
                                     evidence: "printed")
        var memory = FilingMemory()
        let first = UUID()
        for (day, item) in [first, UUID(), UUID()].enumerated() {
            memory.record(meaning, account: "me", item: item, choice: target, today: 100 + day)
        }
        let learned = memory.learned(today: 102)
        #expect(learned.contains { $0.key.hasPrefix("what:") && memory.words($0) == "pottery class" })
        #expect(memory.chosen.count == 3)
        memory.forget(meaning, account: "me", item: first, choice: target)
        #expect(memory.chosen.count == 2)
        #expect(memory.learned(today: 102).isEmpty)

        memory.record(meaning, account: "me", item: UUID(), choice: target, today: 103)
        for day in 104...105 { memory.record(meaning, account: "me", item: UUID(), choice: target, today: day) }
        let type = try #require(memory.learned(today: 105).first { $0.key.hasPrefix("what:") })
        memory.accept(type)
        let rule = try #require(memory.rules.first)
        #expect(rule.rule.origin == "accepted" && rule.rule.type == "pottery class" && rule.rule.target == target)
        #expect(!memory.learned(today: 105).contains { $0.key == type.key })

        memory.write("  evening   classes ", target: target)
        memory.write("the", target: target)
        #expect(memory.rules.map(\.about) == ["pottery class", "evening classes"])
        memory.remove(rule: rule.id)
        #expect(memory.rules.map(\.about) == ["evening classes"])

        // The written rule is what the ranking reads.
        let result = DestinationSuggest.suggest(DestinationInput(
            type: "notSure", containers: [DestinationContainer(id: "a", name: "A", kind: "list", editable: true, archived: false)],
            today: "2027-01-01", capture: CaptureContext(meaning: meaning, rules: memory.rules.map(\.rule), account: "me")))
        #expect(result.suggestions.first?.reason == "rule" && result.suggestions.first?.by == "written")
    }

    private func list(_ name: String, on phone: InboxPhone, shared: Bool = false) -> ClearList {
        let list = ClearList(name: name)
        list.backupAccountScope = phone.account
        if shared {
            list.isSharedRemotely = true
            list.sharedAccountScope = SupabaseManager.shared.accountScope
            list.shareRole = "owner"
        }
        phone.context.insert(list)
        return list
    }

    private func item(_ name: String, in list: ClearList, on phone: InboxPhone, facts: String? = nil) -> ListItem {
        let item = ListItem(name: name)
        item.factsJSON = facts
        phone.context.insert(item)
        list.items.append(item)
        return item
    }

    @Test func detailsMoveOnlyOnceTheDeleteHasHappenedAndTheExportNamesThePlaces() throws {
        let phone = try InboxPhone()
        let restaurants = list("Restaurants", on: phone), weekend = list("Weekend", on: phone)
        let original = item("The Copper Pot", in: restaurants, on: phone, facts: tile)
        original.estimatedPrice = 30
        let row = try #require(ItemPlaces.show(original, in: weekend, context: phone.context))
        try phone.context.save()

        let exported = try JSONSerialization.jsonObject(with: DeviceExport.json(in: phone.context)) as? [String: Any]
        let places = try #require(exported?["item_places"] as? [[String: String]])
        #expect(places.count == 1)
        #expect(places.first?["item_id"] == row.id.uuidString.lowercased() && places.first?["list"] == "Weekend")
        #expect(places.first?["same_item_id"] == original.id.uuidString.lowercased())

        let handOn = ItemPlaces.handingOver(restaurants.items, in: phone.context)
        // A delete that fails never runs it, so nothing is there twice.
        #expect(row.sameItemID == original.id && row.estimatedPrice == nil && row.factsJSON == nil)
        phone.context.delete(restaurants)
        handOn()
        try phone.context.save()
        #expect(row.sameItemID == nil && row.estimatedPrice == 30 && row.details.type == "tile")
    }

    @Test func twoFilingsBringAPlayfullyNamedListFirstForAThirdThingAndResetForgets() throws {
        let phone = try InboxPhone()
        let quacks = list("Quacks", on: phone)
        let others = [list("Odds and Ends", on: phone), list("Saturday", on: phone)]
        var memory = FilingMemory()
        for name in ["Physio", "Optician"] {
            let saved = item(name, in: quacks, on: phone)
            memory.record(CaptureMeaning(title: name, type: name, concepts: [], evidence: "printed"), account: phone.account,
                          item: saved.id, choice: Destination(calendar: false, kind: "list", id: quacks.id.uuidString.lowercased()),
                          today: 100, belongs: ["health"])
        }
        // Used since, so nothing but what was learned puts Quacks first.
        for other in others { other.updatedAt = Date().addingTimeInterval(3600) }
        try phone.context.save()
        let payload = try JSONDecoder().decode(InboxJSON.self, from: Data(#"{"title":"Flu jab","item_id":"\#(UUID().uuidString.lowercased())"}"#.utf8))
        let action = InboxActionRow(id: UUID(), importID: UUID(), kind: "item.save", payload: payload, state: "proposed", version: 1)
        let places = InboxPlaces.load(phone.context, scope: phone.account, canAdd: { _ in true })
        func choice(_ memory: FilingMemory) -> InboxChoiceModel {
            InboxChoiceModel.makeItem(action: action, places: places, origin: nil, belongs: ["health"],
                                      learning: DestinationLearningState(), memory: memory)
        }
        let learned = choice(memory)
        #expect(learned.suggestions.first?.id == quacks.id.uuidString.lowercased())
        #expect(!learned.preselect)
        let forgotten = choice(FilingMemory()).suggestions
        #expect(forgotten.first?.id != quacks.id.uuidString.lowercased() && !forgotten.contains { $0.reason == "purpose" })

        // Data stored before there were such words still reads.
        var old = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(memory)) as? [String: Any])
        old["belongs"] = nil
        let read = try JSONDecoder().decode(FilingMemory.self, from: JSONSerialization.data(withJSONObject: old))
        #expect(read.chosen.count == 2 && read.belongs == nil)
    }

    @Test func whereNoListFitsANewOneIsSuggested() throws {
        let phone = try InboxPhone()
        let films = list("Films", on: phone)
        _ = list("Odds and Ends", on: phone)
        try phone.context.save()
        let payload = try JSONDecoder().decode(InboxJSON.self, from: Data(#"{"title":"Sourdough starter","item_id":"\#(UUID().uuidString.lowercased())"}"#.utf8))
        let action = InboxActionRow(id: UUID(), importID: UUID(), kind: "item.save", payload: payload, state: "proposed", version: 1)
        func model(_ belongs: [String]?) -> InboxChoiceModel {
            InboxChoiceModel.makeItem(action: action, places: InboxPlaces.load(phone.context, scope: phone.account, canAdd: { _ in true }), origin: nil,
                                      belongs: belongs, learning: DestinationLearningState())
        }
        let new = model(["baking", "bread"])
        #expect(new.newListName == "Baking" && new.offered == InboxChoiceModel.newList && !new.preselect)
        #expect(new.title(InboxChoiceModel.newList) == "New list \u{201C}Baking\u{201D}")
        // The lists used lately are still in the picker.
        #expect(new.suggestions.allSatisfy { $0.reason == "recent" })
        // Nothing to name it after, a list that fits, and a list of that name.
        #expect(model(nil).newListName == nil && model(nil).offered?.kind != "newList")
        #expect(model(["films"]).newListName == nil)
        #expect(model(["films"]).offered?.id == films.id.uuidString.lowercased() || model(["films"]).offered?.kind == "list")
    }

    @Test func oneItemInTwoListsCountsOnceAndOutlivesEitherPlace() throws {
        let phone = try InboxPhone()
        let restaurants = list("Restaurants", on: phone), weekend = list("Weekend", on: phone)
        let original = item("The Copper Pot", in: restaurants, on: phone, facts: tile)
        original.estimatedPrice = 30
        original.notes = "Ask for the window"

        #expect(ItemPlaces.targets(for: original, in: phone.context, canAdd: { _ in true }).map(\.name).contains("Weekend"))
        let row = try #require(ItemPlaces.show(original, in: weekend, context: phone.context))
        try phone.context.save()
        #expect(row.name == original.name && row.sameItemID == original.id)
        #expect(row.estimatedPrice == nil && row.factsJSON == nil && row.notes == nil && row.dueDate == nil)
        #expect(!ItemPlaces.targets(for: original, in: phone.context, canAdd: { _ in true }).map(\.name).contains("Weekend"))
        // A row that only shows an item isn't shown on again.
        #expect(ItemPlaces.show(row, in: restaurants, context: phone.context) == nil)

        // Removing the row leaves the item as it was.
        #expect(ItemPlaces.stillIn(row, in: phone.context)?.contains("Restaurants") == true)
        // Removing the item with the details moves them to the row that stays.
        ItemPlaces.handOver([original], in: phone.context)
        phone.context.delete(original)
        try phone.context.save()
        #expect(row.sameItemID == nil && row.estimatedPrice == 30 && row.notes == "Ask for the window")
        #expect(row.details.type == "tile")
    }

    @Test func anItemInTwoListsIsTickedPricedAndBoughtOnce() throws {
        let phone = try InboxPhone()
        let shop = list("Shop", on: phone), party = list("Party", on: phone), friends = list("Friends", on: phone, shared: true)
        shop.listType = .grocery
        party.listType = .grocery
        let original = item("Lemons", in: shop, on: phone)
        original.estimatedPrice = 2
        let row = try #require(ItemPlaces.show(original, in: party, context: phone.context))
        let shared = ListItem(name: "Lemons")
        shared.sameItemID = original.id
        phone.context.insert(shared)
        friends.items.append(shared)
        try phone.context.save()
        func bought() throws -> Int { try phone.context.fetchCount(FetchDescriptor<PurchaseHistory>()) }

        #expect(row.priced === original && party.estimatedTotal == 2)
        #expect(ItemPlaces.combined([original, row, shared]) == (1, 1))
        #expect(CombinedShoppingSession(lists: [shop, party, friends]).allItems.map(\.quantity) == [1])

        row.toggleChecked()
        ItemPlaces.ticked([row], in: phone.context)
        PurchaseHistoryService.record(row, listName: party.name, in: phone.context)
        #expect(original.isChecked && row.isChecked && !shared.isChecked)
        #expect(try bought() == 1)

        shared.toggleChecked()
        ItemPlaces.ticked([shared], in: phone.context)
        shared.toggleChecked()
        ItemPlaces.ticked([shared], in: phone.context)
        #expect(original.isChecked && row.isChecked)
        #expect(try bought() == 1)

        original.toggleChecked()
        ItemPlaces.ticked([original], in: phone.context)
        PurchaseHistoryService.unrecord(original, in: phone.context)
        #expect(!row.isChecked)
        #expect(try bought() == 0)
    }

    @Test func aResetFollowsOwnRowsAndUndoPutsEveryRowBack() throws {
        let phone = try InboxPhone()
        let shop = list("Shop", on: phone), weekly = list("Weekly", on: phone), party = list("Party", on: phone)
        let original = item("Lemons", in: shop, on: phone)
        let row = try #require(ItemPlaces.show(original, in: weekly, context: phone.context))
        let other = try #require(ItemPlaces.show(original, in: party, context: phone.context))
        original.toggleChecked()
        try phone.context.save()

        // `original` already disagrees with the other two.
        let was = ItemPlaces.states(of: row, in: phone.context)
        row.toggleChecked()
        ItemPlaces.ticked([row], in: phone.context)
        #expect(original.isChecked && other.isChecked)
        #expect(ItemPlaces.undoTick(of: row, was: was, done: true, in: phone.context) { row.toggleChecked(); return true })
        #expect(original.isChecked && !row.isChecked && !other.isChecked)

        row.toggleChecked()
        ItemPlaces.ticked([row], in: phone.context)
        weekly.resetForNewCycle(due: Date().addingTimeInterval(60))
        #expect(!row.isChecked && !original.isChecked && !other.isChecked)
    }

    @Test func aSharedListGetsOnlyTheApprovedParts() {
        let facts = InboxFacts.read(InboxFacts.json(tile))
        #expect(!facts.shareableParts.contains("places:p1"))
        let copy = facts.sharedCopy(keep: ["fields:f1"])
        #expect(copy.fields.map(\.label) == ["Size"] && copy.fields[0].said == nil)
        #expect(copy.places.isEmpty && copy.type == nil && copy.concepts.isEmpty)
    }

    @Test func keptForLaterIsNeverSharedOrGrouped() async throws {
        let phone = try InboxPhone()
        let kept = InboxKeptList.find(or: phone.context, account: phone.account)
        kept.backupAccountScope = phone.account
        #expect(InboxKeptList.isKeptPrivate(kept))
        #expect(!GroupTree.canMoveIn(kept))
        #expect(!ListPurposeSheet.offered(kept))
        await #expect(throws: SharedListError.self) { try await SharedListSyncEngine.shared.shareList(kept) }
        #expect(!kept.isSharedRemotely)
    }

    @Test func aSuggestedListTakesWhatWasLeftInItAndUndoPutsItAllBack() throws {
        let phone = try InboxPhone()
        let kept = InboxKeptList.find(or: phone.context, account: phone.account)
        let paint = item("Paint", in: kept, on: phone), tiles = item("Tiles", in: kept, on: phone)
        let left = item("Sofa", in: kept, on: phone)
        try phone.context.save()
        let model = KeptForLaterModel()
        model.makeList(name: "Home", items: [paint, tiles], context: phone.context)
        let made = try #require(model.made?.list)
        #expect(made.name == "Home" && !made.isSharedRemotely)
        #expect(Set(made.items.map(\.name)) == ["Paint", "Tiles"] && kept.items.map(\.name) == [left.name])
        model.undo(context: phone.context)
        try phone.context.save()
        #expect(Set(kept.items.map(\.name)) == ["Paint", "Tiles", "Sofa"])
        #expect(!phone.all(ClearList.self).contains { $0.name == "Home" })
    }
}

/// Details and a purpose written while the server wasn't yet seen to have their columns are sent once it is, with no
/// further edit (API_CONTRACT §19.3).
@MainActor @Suite(.serialized) final class UniversalResendTests {
    private let device: TreeDevice
    private nonisolated let scope: String

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    @Test func whatWasWrittenTooEarlyIsSentWithoutAnotherEdit() async throws {
        let list = device.trip()
        list.layout = nil
        device.server.put(list.id, name: list.name, parent: nil, root: nil, layout: nil)
        let item = device.plan("Tile", in: list)
        device.server.putItem(item.id, name: "Tile", in: list.id)
        try await UniversalColumns.$override.withValue(false) {
            try await device.start()
            item.factsJSON = #"{"v":1,"type":"tile"}"#
            list.purpose = "Bathroom ideas"
            list.markAsUpdated()
            try device.context.save()
            device.engine.pushItem(item, listID: list.id)
            device.engine.pushListMetadata(list)
            await device.engine.settle()
            // The server is asked before anything of the new columns goes.
            device.server.clearLog()
            device.engine.handleScenePhaseActive()
            await device.engine.settle()
        }
        #expect(!"\(device.server.writes.map(\.body))".contains("Bathroom ideas"))

        device.server.clearLog()
        await UniversalColumns.$override.withValue(true) {
            device.engine.handleScenePhaseActive()
            await device.engine.settle()
        }
        let sent = "\(device.server.writes.map(\.body))"
        #expect(sent.contains("facts") && sent.contains("tile"))
        #expect(sent.contains("Bathroom ideas"))
    }
}
