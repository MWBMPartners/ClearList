//
//  OpenWorldTests.swift
//  ClearlistTests
//
//  UNI-09: things nobody listed, through the generic rules the phones run (OpenWorldVectors.json, which
//  supabase/tests/open-world-guard.test.mjs checks against made-up replies, and Android's OpenWorldTest.kt reads too).
//

import Foundation
import Testing
@testable import Clearlist

private struct Thing: Decodable {
    struct Saved: Decodable { var title: String?; var facts: InboxJSON }
    var name: String
    var saved: Saved
    var rows: [String]
}

struct OpenWorldTests {
    private func things() throws -> [Thing] {
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("OpenWorldVectors.json")
        return try JSONDecoder().decode([Thing].self, from: Data(contentsOf: url))
    }

    private func rows(_ facts: ItemFacts) -> [String] {
        ItemDetailsLayout.layout(facts, [], today: 0, largeText: false).flatMap(\.rows).map(\.part)
    }

    @Test func thingsNobodyListedAreShownAsSaidAndCanBeChanged() throws {
        let named = try things().filter { $0.saved.title != nil }
        #expect(named.count >= 4)
        for thing in named {
            let facts = InboxFacts.read(thing.saved.facts)
            #expect(facts.type != nil && facts.type == thing.saved.facts["type"]?.string, "\(thing.name)")
            #expect(rows(facts).sorted() == thing.rows, "\(thing.name)")
            #expect(CaptureMeaning(facts, title: thing.saved.title).type == facts.type)
            // Stored and read again, nothing it was called is lost.
            guard case .facts(let again) = ItemFacts.read(facts.stored) else { Issue.record("\(thing.name)"); continue }
            #expect(again.fields.map(\.label) == facts.fields.map(\.label) && again.type == facts.type)
        }
    }

    @Test func anUnclearOneClaimsNothingAndCanStillBeNamedSavedOrCleared() throws {
        let unclear = try things().filter { $0.saved.title == nil }
        #expect(unclear.count >= 2)
        for thing in unclear {
            let facts = InboxFacts.read(thing.saved.facts)
            #expect(facts.isEmpty && rows(facts).isEmpty)
            let payload = try InboxPayloads.itemSave(.object([
                "new_ids": .object(["item": .string(UUID().uuidString.lowercased())]), "facts": thing.saved.facts,
            ]))
            let draft = ListItem(name: "")
            draft.isDraft = true
            draft.factsJSON = InboxFacts.text(payload.facts)
            // With no name nothing is saved; with one, it is.
            #expect(throws: (any Error).self) { try InboxItemReview.correction(payload, title: " ", note: "", draft: draft) }
            let named = try #require(try InboxItemReview.correction(payload, title: "The thing in the shed", note: "", draft: draft))
            #expect(named["title"]?.string == "The thing in the shed")
            // A detail of the person's own can be added, and cleared again.
            let added = try #require(facts.setField(label: "Where", value: .text("Shed")))
            #expect(added.fields.count == 1 && added.remove("fields:\(added.fields[0].id)").isEmpty)
        }
    }
}
