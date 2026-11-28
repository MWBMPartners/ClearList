//
//  SoleWriterRowsTests.swift
//  ClearlistTests
//
//  The rows only their owner writes, the personal backup and the first share
//  (API_CONTRACT §5.2, §8, invariant 15; SYNC_SPEC §2.4): they share ids, so
//  each sends every optional column, null when unset, and a value cleared
//  after a backup can't survive on the server and come back once the list is
//  shared. A shared list's other full rows still leave unset columns out.
//  Android ports these under the same names (`core/data/…/SoleWriterRowsTest.kt`).
//  No network: `Server` is PostgREST's merge-duplicates upsert over a dictionary.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// 2026-11-07T09:00:00Z.
private let nineAMDate = Date(timeIntervalSince1970: 1_794_042_000)
private let kettle = "https://www.johnlewis.com/kettle/p123"

/// Two tables as a merge-duplicates upsert leaves them: an existing row keeps
/// every column the body leaves out. Rows go in column groups, as
/// `upsertListRows` / `upsertListItemRows` send them.
@MainActor private struct Server {
    var lists: [String: [String: Any]] = [:]
    var items: [String: [String: Any]] = [:]

    mutating func upsertLists(_ bodies: [[String: Any]]) { Self.upsert(bodies, into: &lists) }
    mutating func upsertItems(_ bodies: [[String: Any]]) { Self.upsert(bodies, into: &items) }

    /// What the personal backup sends for `list`.
    mutating func backUp(_ list: ClearList) {
        let snapshot = SupabaseSyncService.Snapshot(list, userID: "user-1")
        upsertLists([snapshot.list])
        upsertItems(snapshot.items)
    }

    /// What `shareList` sends for `list`: its row, then every item's first push.
    mutating func share(_ list: ClearList) {
        upsertLists([SupabaseRows.list(list, userID: "user-1", soleWriter: true)])
        upsertItems(list.items.map {
            ItemAttribution.firstPushRow($0, listID: list.id, userID: "user-1", adderName: "Xavier", soleWriter: true)
        })
    }

    func item(_ item: ListItem) -> [String: Any] { items[item.id.uuidString.lowercased()] ?? [:] }
    func list(_ list: ClearList) -> [String: Any] { lists[list.id.uuidString.lowercased()] ?? [:] }

    /// The row as the next pull reads it.
    func remote<T: Decodable>(_ row: [String: Any], as type: T.Type) throws -> T {
        try JSONDecoder().decode(T.self, from: JSONSerialization.data(withJSONObject: row))
    }

    private static func upsert(_ bodies: [[String: Any]], into table: inout [String: [String: Any]]) {
        for group in SupabaseManager.columnGroups(bodies) {
            #expect(Set(group.map { Set($0.keys) }).count == 1)
            for body in group {
                let id = (body["id"] as? String ?? "").lowercased()
                table[id, default: [:]].merge(body) { _, new in new }
                table[id]?["updated_at"] = "2026-11-07T10:00:00Z"
            }
        }
    }
}

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, configurations: config)
    return (container, ModelContext(container))
}

@MainActor
@Suite struct SoleWriterRowsTests {
    @Test func soleWriterRowsSendEveryOptionalColumnAndSharedRowsOnlyWhatIsSet() {
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk")
        item.list = list
        let shared = SupabaseRows.item(item, listID: list.id, userID: "user-1")
        let sole = SupabaseRows.item(item, listID: list.id, userID: "user-1", soleWriter: true)
        // M5 adds the plan columns (20261107150000), which ROLLOUT pushes before the apps ship trips; M9e the link
        // price (20261107200100), pushed before either app ships.
        let optional = ["assignee_id", "assignee_name", "due_at", "link", "crossed_out_at", "crossed_out_by",
                        "start_at", "end_at", "duration_minutes", "day_date", "place_name", "place_address", "place_lat",
                        "place_lng", "place_maps_id", "place_tz", "booking_ref", "cost_minor", "currency", "travel_mode_to_next",
                        "link_price_minor", "link_price_currency", "link_price_at", "link_price_key"]
        #expect(SyncedItemFields.optionalColumns == optional)
        for column in optional {
            #expect(shared[column] == nil, "\(column)")
            #expect(sole[column] is NSNull, "\(column)")
        }
        // Nothing else changes, and no server-owned column is sent.
        #expect(Set(sole.keys).subtracting(optional) == Set(shared.keys))
        for key in ["updated_at", "created_at", "version", "last_modified_by", "last_modified_at", "deleted_at"] {
            #expect(sole[key] == nil, "\(key)")
        }
        // A set value is the value, as in the shared row.
        item.link = kettle
        item.setCrossedOut(true, by: nil, at: nineAMDate)
        let crossed = SupabaseRows.item(item, listID: list.id, userID: "user-1", soleWriter: true)
        #expect(crossed["link"] as? String == kettle)
        #expect(crossed["crossed_out_at"] as? String == "2026-11-07T09:00:00Z" && crossed["crossed_out_by"] is NSNull)
        #expect(crossed["due_at"] is NSNull && crossed["assignee_id"] is NSNull)

        // The list row: every event column, null when unset; the shared row none.
        let listRow = SupabaseRows.list(list, userID: "user-1", soleWriter: true)
        let events = ["event_at", "event_end_at", "event_place", "place_name", "place_address", "place_lat", "place_lng",
                      "place_maps_id", "place_tz"]
        for column in events {
            #expect(listRow[column] is NSNull, "\(column)")
            #expect(SupabaseRows.list(list, userID: "user-1")[column] == nil, "\(column)")
        }
        list.eventDate = nineAMDate
        #expect(SupabaseRows.list(list, userID: "user-1", soleWriter: true)["event_at"] as? String == "2026-11-07T09:00:00Z")
        // Every one of a sole writer's rows has the same keys: one bulk body.
        #expect(Set(SupabaseRows.list(list, userID: "user-1", soleWriter: true).keys) == Set(listRow.keys))
    }

    /// The M2 review's scenario: crossed out on a personal list, backed up,
    /// restored, then shared. Before, the backup and the first share left the
    /// pair out, the stale `crossed_out_at` survived, and the sharer's next pull
    /// (its baseline was the local copy) brought it back for every member.
    @Test func aCrossOutRestoredBeforeSharingIsNotCrossedOutOnTheServer() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Groceries")
        context.insert(list)
        let milk = ListItem(name: "Milk")
        milk.list = list
        context.insert(milk)
        var server = Server()

        milk.toggleCrossedOut(in: list, myName: "Xavier", at: nineAMDate)
        server.backUp(list)                     // the app was foregrounded
        #expect(server.item(milk)["crossed_out_at"] as? String == "2026-11-07T09:00:00Z")
        milk.toggleCrossedOut(in: list, myName: "Xavier")
        #expect(!milk.isCrossedOut)

        // Shared before the next backup: the first share clears it.
        server.share(list)
        #expect(server.item(milk)["crossed_out_at"] is NSNull)
        #expect(server.item(milk)["crossed_out_by"] is NSNull)
        // The sharer's baseline is what it sent; the next pull keeps it restored.
        let baseline = SyncedItemFields(milk)
        let pulled = SyncedItemFields(try server.remote(server.item(milk), as: RemoteListItem.self), fallback: milk)
        let merged = pulled.merging(localEdits: SyncedItemFields(milk), since: baseline)
        #expect(merged.crossedOutAt == nil && merged.crossedOutBy == nil)
        merged.apply(to: milk)
        #expect(!milk.isCrossedOut && milk.isOpen)

        // A backup after the restore clears it too, before any share.
        let bread = ListItem(name: "Bread")
        bread.list = list
        context.insert(bread)
        bread.setCrossedOut(true, by: nil, at: nineAMDate)
        server.backUp(list)
        bread.clearCrossOut()
        server.backUp(list)
        #expect(server.item(bread)["crossed_out_at"] is NSNull)
    }

    @Test func aLinkDueDateOrAssigneeClearedBeforeSharingIsClearedOnTheServer() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Party")
        context.insert(list)
        let cake = ListItem(name: "Cake")
        cake.list = list
        context.insert(cake)
        cake.link = kettle
        cake.dueDate = nineAMDate
        cake.assign(to: AssignablePerson(name: "Lily", userID: nil, colorHex: "#FF6B6B", isMe: false))
        var server = Server()
        server.backUp(list)
        #expect(server.item(cake)["link"] as? String == kettle)
        #expect(server.item(cake)["due_at"] as? String == "2026-11-07T09:00:00Z")
        #expect(server.item(cake)["assignee_name"] as? String == "Lily")

        cake.link = nil
        cake.dueDate = nil
        cake.assign(to: nil)
        server.share(list)
        for column in ["link", "due_at", "assignee_id", "assignee_name"] {
            #expect(server.item(cake)[column] is NSNull, "\(column)")
        }
        let baseline = SyncedItemFields(cake)
        let pulled = SyncedItemFields(try server.remote(server.item(cake), as: RemoteListItem.self), fallback: cake)
        let merged = pulled.merging(localEdits: SyncedItemFields(cake), since: baseline)
        #expect(merged.link == nil && merged.dueAt == nil && merged.assigneeID == nil && merged.assigneeName == nil)
        #expect(merged == baseline)
    }

    /// M9e §3.1: the link price group, null when unset, on every sole-writer row (so a baseline cleared after a
    /// backup is cleared on the server before the list is shared), and only once set on a shared list's full rows.
    @Test func soleWriterRowsSendLinkPriceNulls() throws {
        let columns = ["link_price_minor", "link_price_currency", "link_price_at", "link_price_key"]
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Wedding gifts")
        context.insert(list)
        let casserole = ListItem(name: "Casserole")
        casserole.list = list
        context.insert(casserole)
        casserole.link = kettle
        let sole = SupabaseRows.item(casserole, listID: list.id, userID: "user-1", soleWriter: true)
        let shared = SupabaseRows.item(casserole, listID: list.id, userID: "user-1")
        for column in columns {
            #expect(sole[column] is NSNull, "\(column)")
            #expect(shared[column] == nil, "\(column)")
        }
        let baseline = try #require(LinkPriceBaseline.from(.init(amountMinor: 23900, currency: "GBP"), link: kettle, fetchedAt: nineAMDate))
        casserole.linkPriceBaseline = baseline
        let set = SupabaseRows.item(casserole, listID: list.id, userID: "user-1", soleWriter: true)
        #expect(set["link_price_minor"] as? Int64 == 23900 && set["link_price_currency"] as? String == "GBP")
        #expect(set["link_price_at"] as? String == "2026-11-07T09:00:00Z" && set["link_price_key"] as? String == LinkPriceBaseline.key(kettle))
        // The same keys either way: one bulk body.
        #expect(Set(set.keys) == Set(sole.keys))

        // Backed up with a baseline, the link removed (which clears it), then shared: the server holds none.
        var server = Server()
        server.backUp(list)
        #expect(server.item(casserole)["link_price_minor"] as? Int64 == 23900)
        casserole.link = nil
        casserole.linkPriceBaseline = nil
        server.share(list)
        for column in columns { #expect(server.item(casserole)[column] is NSNull, "\(column)") }
        let sent = SyncedItemFields(casserole)
        let pulled = SyncedItemFields(try server.remote(server.item(casserole), as: RemoteListItem.self), fallback: casserole)
        let merged = pulled.merging(localEdits: SyncedItemFields(casserole), since: sent)
        #expect(merged.linkPrice == nil && merged == sent)
    }

    @Test func aStalePlaceIsClearedNotSentOnASoleWriterRow() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Barcelona")
        context.insert(list)
        let sagrada = Place(name: "Sagrada Família", address: "C/ de Mallorca, 401", latitude: 41.403629, longitude: 2.174356,
                            appleMapsID: "I6FD7682FE7B8E2F2", timeZoneID: "Europe/Madrid")
        list.place = sagrada
        list.eventPlace = sagrada.name
        var server = Server()
        server.backUp(list)
        #expect(server.list(list)["place_name"] as? String == "Sagrada Família")
        // An older build retypes the text and leaves the place fields behind.
        list.eventPlace = "Sagrada Familia"
        server.backUp(list)
        #expect(server.list(list)["event_place"] as? String == "Sagrada Familia")
        for column in ["place_name", "place_address", "place_lat", "place_lng", "place_maps_id", "place_tz"] {
            #expect(server.list(list)[column] is NSNull, "\(column)")
        }
    }

    @Test func anEventClearedBeforeSharingIsClearedOnTheServer() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Barcelona")
        context.insert(list)
        list.eventDate = nineAMDate
        list.eventEndDate = nineAMDate.addingTimeInterval(3 * 86_400)
        let sagrada = Place(name: "Sagrada Família", address: "C/ de Mallorca, 401", latitude: 41.403629, longitude: 2.174356,
                            appleMapsID: "I6FD7682FE7B8E2F2", timeZoneID: "Europe/Madrid")
        list.place = sagrada
        list.eventPlace = sagrada.name
        var server = Server()
        server.backUp(list)
        #expect(server.list(list)["place_name"] as? String == "Sagrada Família")
        #expect(server.list(list)["event_end_at"] as? String == "2026-11-10T09:00:00Z")

        list.place = nil
        list.eventPlace = nil
        list.eventEndDate = nil
        list.eventDate = nil
        server.share(list)
        for column in ["event_at", "event_end_at", "event_place", "place_name", "place_address", "place_lat", "place_lng",
                       "place_maps_id", "place_tz"] {
            #expect(server.list(list)[column] is NSNull, "\(column)")
        }
        // The sharer's baseline is what it sent (`shareList`); the next pull keeps it cleared.
        let sent = SyncedListMetadata(list)
        let pulled = SyncedListMetadata(try server.remote(server.list(list), as: RemoteList.self))
        #expect(pulled == sent)
        #expect(pulled.merging(local: SyncedListMetadata(list), baseline: sent) == sent)
    }
}
