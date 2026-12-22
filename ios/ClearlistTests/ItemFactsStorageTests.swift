//
//  ItemFactsStorageTests.swift
//  ClearlistTests
//
//  How item details and a list's purpose are stored and synced (ClearList V2 A12; android/docs/API_CONTRACT.md §19):
//  rows without them are V1's, a taken place and the capture they came from are never sent, a newer version's value
//  travels unchanged, and a row that doesn't name them leaves them.
//

import Foundation
import Testing
@testable import Clearlist

private let mine = """
{"v":1,"type":"tile","fields":[{"id":"f1","label":"Price","kind":"money","minor":2450,"currency":"GBP","basis":"you"}],\
"places":[{"id":"p1","role":"taken","lat":52.2001,"lon":0.12,"basis":"seen"}],"source":{"import":"abc","subject":0}}
"""

@MainActor
@Suite struct ItemFactsStorageTests {
    init() { UniversalColumns.seen() }

    @Test func nothingIsSentUntilTheServerHasTheColumns() {
        UniversalColumns.$override.withValue(false) {
            let item = ListItem(name: "Tile")
            item.factsJSON = mine
            let list = ClearList(name: "Bathroom")
            list.purpose = "Ideas"
            for sole in [false, true] {
                #expect(SupabaseRows.item(item, listID: UUID(), userID: "u", soleWriter: sole)["facts"] == nil)
                #expect(SupabaseRows.list(list, userID: "u", soleWriter: sole)["purpose"] == nil)
            }
            item.factsJSON = ""
            list.purpose = ""
            #expect(SupabaseRows.item(item, listID: UUID(), userID: "u", soleWriter: true)["facts"] == nil)
            #expect(SupabaseRows.list(list, userID: "u", soleWriter: true)["purpose"] == nil)
        }
    }

    @Test func whereAPhotoWasTakenAndItsCaptureStayOnThePhone() throws {
        let sent = try #require(ItemFactsWire.shared(mine))
        #expect(!sent.contains("taken") && !sent.contains("source") && !sent.contains("places"))
        #expect(sent.contains("\"minor\":2450"))
        let back = ItemFactsWire.keepingLocal(sent, from: mine)
        #expect(back.contains("\"role\":\"taken\"") && back.contains("\"import\":\"abc\""))
        #expect(ItemFactsWire.shared(back) == sent)
    }

    @Test func aNewerVersionTravelsAsItIsAndAnOversizeOneIsNotSent() {
        #expect(ItemFactsWire.shared(#"{"v":7,"later":[1,2.50,true,null]}"#) == #"{"later":[1,2.5,true,null],"v":7}"#)
        #expect(ItemFactsWire.shared("") == nil && ItemFactsWire.shared("[1]") == nil && ItemFactsWire.shared("{}") == nil)
        #expect(ItemFactsWire.shared("{\"v\":1,\"summary\":\"\(String(repeating: "a", count: 16_400))\"}") == nil)
    }

    @Test func rowsNameDetailsOnlyForAnItemThatHadThem() {
        let item = ListItem(name: "Tile")
        for sole in [false, true] {
            #expect(SupabaseRows.item(item, listID: UUID(), userID: "u", soleWriter: sole)["facts"] == nil)
        }
        item.factsJSON = mine
        let column = SupabaseRows.item(item, listID: UUID(), userID: "u")["facts"] as? [String: Any]
        #expect(column?["type"] as? String == "tile" && column?["source"] == nil && column?["places"] == nil)
        item.factsJSON = ""
        #expect(SupabaseRows.item(item, listID: UUID(), userID: "u", soleWriter: true)["facts"] is NSNull)
        #expect(SupabaseRows.item(item, listID: UUID(), userID: "u")["facts"] == nil)
    }

    @Test func detailsSyncBothWaysAndAnUnnamedColumnLeavesThem() throws {
        let item = ListItem(name: "Tile")
        let base = SyncedItemFields(item)
        item.factsJSON = mine
        let edited = SyncedItemFields(item)
        #expect(Set(edited.changes(since: base).keys) == ["facts"])
        #expect(base.merging(localEdits: edited, since: base).facts == edited.facts)

        func row(_ facts: Any?) throws -> RemoteListItem {
            var row: [String: Any] = ["id": item.id.uuidString, "list_id": UUID().uuidString, "name": "Tile", "emoji": "",
                                      "quantity": 1, "unit": "each", "category": "other", "is_checked": false, "sort_order": 0,
                                      "updated_at": "2026-12-22T10:00:00Z"]
            row["facts"] = facts
            return try JSONDecoder().decode(RemoteListItem.self, from: JSONSerialization.data(withJSONObject: row))
        }
        // Not named (an older server, or realtime leaving out a long value): kept.
        SyncedItemFields(try row(nil), fallback: item).apply(to: item)
        #expect(item.factsJSON == mine)
        // The server's own copy of what was sent changes nothing here.
        SyncedItemFields(try row(ItemFactsWire.column(try #require(edited.facts))), fallback: item).apply(to: item)
        #expect(item.factsJSON == mine)
        // Another member's edit arrives, with the photo's position still here.
        SyncedItemFields(try row(["v": 1, "type": "stone"]), fallback: item).apply(to: item)
        #expect(item.factsJSON?.contains("stone") == true && item.factsJSON?.contains("\"taken\"") == true)
        // Cleared on the server.
        SyncedItemFields(try row(NSNull()), fallback: item).apply(to: item)
        #expect(item.factsJSON == nil)
    }

    @Test func aCopyKeepsDetails() {
        let item = ListItem(name: "Tile")
        item.factsJSON = #"{"v":9,"later":true}"#
        #expect(ListTemplates.copy(of: item).factsJSON == item.factsJSON)
    }

    @Test func aListsPurposeSyncsAndClears() throws {
        let list = ClearList(name: "Bathroom")
        let base = SyncedListMetadata(list)
        #expect(SupabaseRows.list(list, userID: "u", soleWriter: true)["purpose"] == nil)
        list.purpose = "Ideas for the bathroom"
        let edited = SyncedListMetadata(list)
        #expect(edited.changes(since: base)["purpose"] as? String == list.purpose)
        #expect(SupabaseRows.list(list, userID: "u")["purpose"] as? String == list.purpose)

        // A server without the column says nothing; one with it can clear it.
        func remote(_ purpose: Any?) throws -> RemoteList {
            var row: [String: Any] = ["id": list.id.uuidString, "user_id": "u", "name": "Bathroom", "emoji": "📝",
                                      "list_type": "general", "accent_color_hex": "#007AFF", "updated_at": "2026-12-22T10:00:00Z"]
            row["purpose"] = purpose
            return try JSONDecoder().decode(RemoteList.self, from: JSONSerialization.data(withJSONObject: row))
        }
        SyncedListMetadata(try remote(nil)).merging(local: edited, baseline: edited).apply(to: list)
        #expect(list.purpose == "Ideas for the bathroom")
        SyncedListMetadata(try remote(NSNull())).merging(local: edited, baseline: edited).apply(to: list)
        #expect(list.purpose == "")
        #expect(SupabaseRows.list(list, userID: "u", soleWriter: true)["purpose"] is NSNull)
        #expect(SyncedListMetadata(list).changes(since: edited)["purpose"] is NSNull)
    }
}
