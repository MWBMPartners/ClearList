//
//  InboxItemActionTests.swift
//  ClearlistTests
//
//  `item.save` and `item.set_details` on the device (V2 A12; API_CONTRACT §19.5 to §19.7): the server's own payload cases,
//  what is offered, what is written and what Undo takes back. Made-up data only.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor @Suite struct InboxItemActionTests {

    private struct Vectors: Decodable {
        struct Case: Decodable { var name: String; var kind: String; var payload: InboxJSON }
        var valid: [Case]
        var invalid: [Case]
    }

    @Test func theServersPayloadCases() throws {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("supabase/tests/inbox-item-action-vectors.json")
        let vectors = try JSONDecoder().decode(Vectors.self, from: Data(contentsOf: url))
        for test in vectors.valid { #expect(InboxPayloads.validate(kind: test.kind, payload: test.payload) == nil, "\(test.name)") }
        for test in vectors.invalid { #expect(InboxPayloads.validate(kind: test.kind, payload: test.payload) != nil, "\(test.name)") }
    }

    private func facts(_ json: String) throws -> InboxJSON { try #require(InboxFacts.json(json)) }

    @Test func nothingIsSentBackUnlessItWasChanged() throws {
        let payload = InboxItemSave(itemID: UUID(), title: "Lamp", note: nil, facts: try facts(#"{"v":1,"type":"lamp"}"#))
        let draft = ListItem(name: "")
        draft.isDraft = true
        draft.factsJSON = InboxFacts.text(payload.facts)
        #expect(try InboxItemReview.correction(payload, title: "Lamp", note: "", draft: draft) == nil)
        #expect(throws: InboxEditError.self) { try InboxItemReview.correction(payload, title: " ", note: "", draft: draft) }

        #expect(draft.setDetail(label: "Link", value: .link("https://example.com/lamp")))
        #expect(draft.link == nil)
        let changed = try #require(try InboxItemReview.correction(payload, title: "Lamp", note: "", draft: draft))
        #expect(changed["facts"]?["fields"]?.array?.count == 1)
    }

    @Test func whatReplacesSomethingIsNeverChosenAndKeepsItsId() throws {
        let item = ListItem(name: "Tile")
        #expect(item.setDetail(label: "Size", value: .text("10 cm")))
        let held = item.details.fields[0].id
        let payload = InboxSetDetails(itemID: item.id, checked: false, parts: [
            .init(part: "fields", new: try facts(#"{"id":"n1","label":"Size","kind":"text","text":"20 cm","basis":"printed"}"#)),
            .init(part: "fields", new: try facts(#"{"id":"\#(held)","label":"Glaze","kind":"text","text":"Matt","basis":"seen"}"#)),
        ])
        let lines = InboxItemReview.lines(payload, item: item)
        let size = try #require(lines.first { $0.label == "Size" })
        #expect(size.current == "10 cm")
        #expect(size.isYours)
        #expect(size.part.new["id"]?.string == held)
        #expect(size.part.old != nil)
        // A new entry never lands on another one's id.
        let glaze = try #require(lines.first { $0.label == "Glaze" })
        #expect(glaze.part.new["id"]?.string != held)
        #expect(glaze.part.old == nil)
    }

    @Test func acceptedDetailsAreWrittenOnceAndTakenBack() throws {
        let phone = try InboxPhone()
        let list = ClearList(name: "Bathroom")
        list.backupAccountScope = phone.account
        phone.context.insert(list)
        let item = ListItem(name: "Tile")
        phone.context.insert(item)
        list.items.append(item)
        let part = InboxDetailPart(part: "fields",
                                   new: try facts(#"{"id":"n1","label":"Size","kind":"text","text":"20 cm","basis":"printed"}"#))
        let payload = InboxSetDetails(itemID: item.id, checked: true, parts: [part])
        let action = UUID()
        let applier = try #require(phone.applier)
        _ = try applier.writeDetails(payload, actionID: action, scope: phone.account, in: phone.context)
        #expect(item.details.fields.map(\.label) == ["Size"])

        let row = InboxActionRow(id: action, importID: UUID(), kind: "item.set_details", payload: payload.json, state: "undone", version: 3)
        #expect(applier.takeBackDetails(row, scope: phone.account, in: phone.context))
        #expect(item.details.isEmpty)
    }

    @Test func aKeptThingGoesToOneListEveryPhoneNames() throws {
        #expect(InboxKeptList.id(for: "00000000-0000-4000-8000-000000000001").uuidString.lowercased()
                == "2f29eaaf-c9d1-5e6b-9429-ee0ea91b9e3d")
        let phone = try InboxPhone()
        let applier = try #require(phone.applier)
        let payload = InboxItemSave(itemID: UUID(), title: "Winter lights", note: "By the slipway",
                                    facts: try facts(#"{"v":1,"type":"light trail","source":{"import":"x","subject":0}}"#))
        let kept = InboxKeptList.find(or: phone.context, account: phone.account)
        _ = try applier.writeSavedItem(payload, to: kept, in: phone.context)
        _ = try applier.writeSavedItem(payload, to: kept, in: phone.context)
        try phone.context.save()
        #expect(InboxKeptList.find(or: phone.context, account: phone.account).id == kept.id)
        let item = try #require(phone.all(ListItem.self).first { $0.id == payload.itemID })
        #expect(phone.all(ListItem.self).count == 1)
        #expect(item.details.type == "light trail")
        #expect(item.details.source == nil)
        #expect(item.notes == "By the slipway")
    }
}
