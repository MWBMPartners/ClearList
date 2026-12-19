//
//  TripSyncTests.swift
//  ClearlistTests
//
//  Trips in sync (holiday plan M5, docs/plans/designs/M5-trips.md §1.7, §4, §4.11): plan fields as merge
//  groups, the owner-only structure group, row batches parents first, the tree pull's plan, one realtime
//  channel per tree, lifecycle reaching every stop, refusals that snap back or detach, and the backup of
//  trees. No network and no configured engine: the decisions are pure (`TripTreeSync`, the journals, the
//  row builders). Android ports these under the same names (`core/sync` `TripTreeSyncTest`,
//  `SyncedItemFieldsPlanTest`, `ListMetadataStructureTest`, `SupabaseRowsTest`; `core/data`
//  `SharedListSyncEngineTreeTest`, `PersonalBackupTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let owner = "11111111-1111-1111-1111-111111111111"
private let rome = Place(name: "Rome", address: "Lazio, Italy", latitude: 41.893, longitude: 12.483, timeZoneID: "Europe/Rome")
private let colosseum = Place(name: "Colosseum", latitude: 41.890210, longitude: 12.492231, timeZoneID: "Europe/Rome")

private func instant(_ iso: String) -> Date { SupabaseTimestamp.parse(iso)! }
private func seconds(_ iso: String) -> Int { ServerBounds.epochSeconds(instant(iso))! }
private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
    return (container, ModelContext(container))
}

/// A `grocery_lists` row of a tree as PostgREST sends it.
private func row(_ id: UUID, parent: UUID?, root: UUID?, deleted: Bool = false, name: String = "Stop",
                 extra: [String: Any] = [:]) throws -> RemoteList {
    var json: [String: Any] = ["id": lower(id), "user_id": owner, "name": name, "emoji": "🧭", "list_type": "general",
                               "accent_color_hex": "#2DD4BF", "updated_at": "2026-11-12T10:00:00.123456+00:00",
                               "layout": "itinerary"]
    if let parent { json["parent_list_id"] = lower(parent) }
    if let root { json["root_list_id"] = lower(root) }
    if deleted { json["deleted_at"] = "2026-11-12T09:00:00+00:00" }
    json.merge(extra) { _, new in new }
    return try JSONDecoder().decode(RemoteList.self, from: JSONSerialization.data(withJSONObject: json))
}

@MainActor private func trip(_ name: String = "Italy", shared: Bool = false, role: String = "owner") -> ClearList {
    let list = ClearList(name: name, emoji: "🧭", accentColorHex: "#2DD4BF")
    list.layout = TripLayout.itinerary
    list.backupAccountScope = "acct"
    if shared {
        list.isSharedRemotely = true
        list.sharedAccountScope = "acct"
        list.shareRole = role
        list.shareOwnerId = owner
    }
    return list
}

@MainActor private func stop(_ name: String = "Stop", under parent: ClearList, order: Int? = nil) -> ClearList {
    let list = ClearList(name: name, emoji: "🧭")
    list.layout = TripLayout.itinerary
    list.parentListID = parent.id
    list.rootListID = parent.treeRootID
    list.sortOrderInParent = order
    list.fileUnderTrip()
    TripTreeEdits.inheritSharing(list, from: parent)
    return list
}

private let planKeys = ["start_at", "end_at", "duration_minutes", "day_date", "place_name", "place_address", "place_lat",
                        "place_lng", "place_maps_id", "place_tz", "booking_ref", "cost_minor", "currency", "travel_mode_to_next"]
private let structureKeys: Set<String> = ["layout", "parent_list_id", "root_list_id", "sort_order_in_parent", "group_id"]

@MainActor
@Suite struct TripSyncTests {

    // MARK: Plan fields (§1.7)

    @Test func planFieldsSyncAsGroupsOnlyOnceSet() {
        let item = ListItem(name: "Colosseum")
        let unset = SyncedItemFields(item).fullBodyFields
        for key in planKeys { #expect(unset[key] == nil, "\(key)") }

        item.dayDate = "2026-06-02"
        var body = SyncedItemFields(item).fullBodyFields
        #expect(body["day_date"] as? String == "2026-06-02")
        #expect(body["start_at"] is NSNull && body["end_at"] is NSNull && body["duration_minutes"] is NSNull)
        #expect(Set(planKeys.filter { body[$0] != nil }) == ["start_at", "end_at", "duration_minutes", "day_date"])

        item.dayDate = nil
        item.startAt = instant("2026-06-02T08:30:00Z")
        item.durationMinutes = 90
        body = SyncedItemFields(item).fullBodyFields
        #expect(body["start_at"] as? String == "2026-06-02T08:30:00Z" && body["duration_minutes"] as? Int == 90)
        #expect(body["day_date"] is NSNull)

        let placeOnly = ListItem(name: "Lunch")
        placeOnly.place = colosseum
        body = SyncedItemFields(placeOnly).fullBodyFields
        #expect(Set(planKeys.filter { body[$0] != nil })
                == ["place_name", "place_address", "place_lat", "place_lng", "place_maps_id", "place_tz"])
        #expect(body["place_address"] is NSNull && body["place_tz"] as? String == "Europe/Rome")

        let costOnly = ListItem(name: "Tickets")
        costOnly.costMinor = 1_800
        costOnly.currency = "EUR"
        body = SyncedItemFields(costOnly).fullBodyFields
        #expect(Set(planKeys.filter { body[$0] != nil }) == ["cost_minor", "currency"])
        #expect(body["cost_minor"] as? Int == 1_800 && body["currency"] as? String == "EUR")

        let bookingAndTravel = ListItem(name: "Train")
        bookingAndTravel.bookingRef = "PNR 7XK2"
        bookingAndTravel.travelModeToNext = "walk"
        body = SyncedItemFields(bookingAndTravel).fullBodyFields
        #expect(Set(planKeys.filter { body[$0] != nil }) == ["booking_ref", "travel_mode_to_next"])

        // A sole-writer row (first share, backup) names every one of them, null when unset.
        let sole = SupabaseRows.item(ListItem(name: "Milk"), listID: UUID(), userID: owner, soleWriter: true)
        for key in planKeys { #expect(sole[key] is NSNull, "\(key)") }
    }

    @Test func planGroupsMergeAsWholes() {
        let item = ListItem(name: "Colosseum")
        item.dayDate = "2026-06-02"
        item.startAt = instant("2026-06-02T08:30:00Z")
        item.durationMinutes = 90
        item.bookingRef = "AB12"
        let base = SyncedItemFields(item)

        // Here: moved to 3 June, still 10:30 in Rome.
        item.dayDate = "2026-06-03"
        item.startAt = instant("2026-06-03T08:30:00Z")
        let local = SyncedItemFields(item)
        // Elsewhere, meanwhile: the time on 2 June changed.
        var remote = base
        remote.startAt = seconds("2026-06-02T12:00:00Z")
        remote.durationMinutes = 60
        let merged = remote.merging(localEdits: local, since: base)
        #expect(merged.dayDate == "2026-06-03" && merged.startAt == local.startAt && merged.durationMinutes == 90)
        #expect(Set(merged.changes(since: remote).keys) == ["start_at", "end_at", "duration_minutes", "day_date"])

        // A remote place pick applies beside a local booking edit.
        var placed = base
        placed.place = colosseum
        var booked = base
        booked.bookingRef = "ZZ99"
        let both = placed.merging(localEdits: booked, since: base)
        #expect(both.place == colosseum && both.bookingRef == "ZZ99")
        #expect(both.changes(since: placed).keys.sorted() == ["booking_ref"])

        // The cost pair merges whole: never one side's amount with the other's currency.
        var euros = base
        euros.costMinor = 1_000; euros.currency = "EUR"
        var pounds = base
        pounds.costMinor = 900; pounds.currency = "GBP"
        let cost = euros.merging(localEdits: pounds, since: base)
        #expect(cost.costMinor == 900 && cost.currency == "GBP")
    }

    @Test func clearingAPlanGroupSendsExplicitNulls() {
        let item = ListItem(name: "Tickets")
        item.costMinor = 1_800
        item.currency = "EUR"
        item.dayDate = "2026-06-02"
        let base = SyncedItemFields(item)
        item.costMinor = nil
        item.currency = nil
        let patch = SyncedItemFields(item).changes(since: base)
        #expect(patch.keys.sorted() == ["cost_minor", "currency"])
        #expect(patch["cost_minor"] is NSNull && patch["currency"] is NSNull)

        // Sending a plan to Ideas clears only the day; the group still goes whole.
        let ideas = SyncedItemFields(item)
        item.dayDate = nil
        let toIdeas = SyncedItemFields(item).changes(since: ideas)
        #expect(Set(toIdeas.keys) == ["start_at", "end_at", "duration_minutes", "day_date"])
        #expect(toIdeas.values.allSatisfy { $0 is NSNull })
        // Clearing a place sends all six as null.
        item.place = colosseum
        let placed = SyncedItemFields(item)
        item.place = nil
        let cleared = SyncedItemFields(item).changes(since: placed)
        #expect(cleared.count == 6 && cleared.values.allSatisfy { $0 is NSNull })
    }

    @Test func remotePlanRowsAreBoundedSoTheyDontEcho() throws {
        let long = String(repeating: "A", count: 250)
        let json = """
        {"id":"\(lower(UUID()))","list_id":"\(lower(UUID()))","name":"Colosseum","emoji":"","quantity":1,"unit":"each",
         "category":"other","sort_order":0,"is_checked":false,"updated_at":"2026-11-12T10:00:00.123456+00:00",
         "start_at":"2026-06-02T08:30:00.654321+00:00","end_at":"2026-06-02T08:00:00+00:00","duration_minutes":90,
         "day_date":"2026-06-02","place_name":"Colosseum","place_lat":41.8902104567,"place_lng":12.4922312345,
         "place_tz":"Europe/Rome","place_maps_id":"bad id","booking_ref":"\(long)","cost_minor":1800,"currency":"eur",
         "travel_mode_to_next":"Walk"}
        """
        let remote = try JSONDecoder().decode(RemoteListItem.self, from: Data(json.utf8))
        let item = ListItem(name: "Colosseum")
        let incoming = SyncedItemFields(remote, fallback: item)
        #expect(incoming.startAt == seconds("2026-06-02T08:30:00Z"))
        #expect(incoming.endAt == nil && incoming.durationMinutes == 90)   // an end before the start is dropped
        #expect(incoming.place?.latitude == 41.89021 && incoming.place?.longitude == 12.492231)
        #expect(incoming.place?.appleMapsID == nil)
        #expect(incoming.bookingRef?.unicodeScalars.count == 200)
        #expect(incoming.costMinor == 1_800 && incoming.currency == "EUR")
        #expect(incoming.travelModeToNext == nil)

        incoming.apply(to: item)
        item.fitServerBounds()
        let local = SyncedItemFields(item)
        #expect(local == incoming)
        #expect(local.changes(since: incoming).isEmpty)
        #expect(incoming.merging(localEdits: local, since: incoming) == incoming)
    }

    @Test func journalEntriesWithoutPlanFieldsStillDecode() throws {
        // `SyncedItemFields` as M4 builds wrote it.
        let fields = #"{"name":"Milk","emoji":"","quantity":1,"unit":"each","category":"dairy","isChecked":false,"sortOrder":0,"link":"https://example.com/milk","crossedOutAt":1794042000}"#
        let itemID = UUID(), listID = UUID()
        let json = """
        {"entries":{"\(itemID.uuidString)":{"listID":"\(listID.uuidString)","fields":\(fields),"baseline":\(fields),
         "revision":"\(UUID().uuidString)"}},
         "acknowledged":{"\(itemID.uuidString)":{"listID":"\(listID.uuidString)","fields":\(fields)}},"deletions":{}}
        """
        let journal = try JSONDecoder().decode(OfflineItemJournal.self, from: Data(json.utf8))
        let entry = try #require(journal.entries[itemID.uuidString])
        #expect(entry.fields.startAt == nil && entry.fields.dayDate == nil && entry.fields.place == nil)
        #expect(entry.fields.bookingRef == nil && entry.fields.costMinor == nil && entry.fields.travelModeToNext == nil)
        #expect(entry.fields.crossedOutAt == 1_794_042_000)
        #expect(entry.fields.changes(since: try #require(entry.baseline)).isEmpty)
        for key in planKeys { #expect(entry.fields.fullBodyFields[key] == nil, "\(key)") }

        // And fields with them round-trip.
        var planned = entry.fields
        planned.startAt = 1_780_389_000; planned.dayDate = "2026-06-02"; planned.place = colosseum
        planned.bookingRef = "AB12"; planned.costMinor = 1_800; planned.currency = "EUR"; planned.travelModeToNext = "walk"
        #expect(try JSONDecoder().decode(SyncedItemFields.self, from: JSONEncoder().encode(planned)) == planned)
    }

    @Test func olderServersSendNoPlanOrTreeFields() throws {
        let item = try JSONDecoder().decode(RemoteListItem.self, from: Data("""
        {"id":"\(lower(UUID()))","list_id":"\(lower(UUID()))","name":"Eggs","quantity":1,"unit":"each","category":"dairy",
         "sort_order":0,"is_checked":false,"updated_at":"2026-11-12T10:00:00+00:00"}
        """.utf8))
        #expect(item.startAt == nil && item.dayDate == nil && item.placeName == nil && item.costMinor == nil)
        let fields = SyncedItemFields(item, fallback: ListItem(name: "Eggs"))
        for key in planKeys { #expect(fields.fullBodyFields[key] == nil, "\(key)") }

        let list = try JSONDecoder().decode(RemoteList.self, from: Data("""
        {"id":"\(lower(UUID()))","user_id":"\(owner)","name":"Groceries","emoji":"🛒","list_type":"grocery",
         "accent_color_hex":"#34C759","updated_at":"2026-11-12T10:00:00+00:00"}
        """.utf8))
        #expect(list.layout == nil && list.parentListID == nil && list.rootListID == nil && list.sortOrderInParent == nil)
        let metadata = SyncedListMetadata(list)
        #expect(!metadata.hasStructure && metadata.structureFields.isEmpty)
        // A plain list's row names no tree column, so a server without them still takes it.
        let plain = ClearList(name: "Groceries")
        #expect(Set(SupabaseRows.list(plain, userID: owner).keys).isDisjoint(with: structureKeys))
    }

    @Test func unknownLayoutsReadAsPlainLists() throws {
        let list = ClearList(name: "Board")
        list.layout = "board"
        #expect(!list.isItinerary && !list.isTripNode)
        #expect(ServerBounds.layout("board") == "board")
        let remote = try row(UUID(), parent: nil, root: nil, extra: ["layout": "board"])
        SyncedListMetadata(remote).apply(to: list)
        #expect(list.layout == "board" && !list.isItinerary)
        #expect(SyncedListMetadata(try row(UUID(), parent: nil, root: nil, extra: ["layout": "Board!"])).layout == nil)
        // A child with an unknown layout is still a stop.
        list.parentListID = UUID()
        #expect(list.isTripNode && list.isStop)
        // Unknown list types still read as general.
        #expect((ListType(rawValue: "itinerary") ?? .general) == .general)
    }

    // MARK: The structure group (§1.7, §4.6, §4.8)

    @Test func structureIsOwnerOnlyAndMembersTakeTheServers() throws {
        let root = trip(shared: true), other = trip("Spain", shared: true)
        let s1 = stop(under: root, order: 0)
        let base = SyncedListMetadata(s1)
        s1.parentListID = other.id
        s1.rootListID = other.id
        s1.name = "Roma"
        let moved = SyncedListMetadata(s1)
        #expect(Set(moved.changes(since: base, includeStructure: false).keys) == ["name"])
        #expect(Set(moved.changes(since: base).keys) == ["name"])
        let ownerPatch = moved.changes(since: base, includeStructure: true)
        #expect(Set(ownerPatch.keys) == structureKeys.union(["name"]))
        #expect(ownerPatch["parent_list_id"] as? String == lower(other.id) && ownerPatch["sort_order_in_parent"] as? Int == 0)
        // A first push sends the group only once one is set.
        #expect(Set(SyncedListMetadata(ClearList(name: "Plain")).changes(since: nil, includeStructure: true).keys)
                    .isDisjoint(with: structureKeys))

        // The owner's local reshape survives a pull that changed only the name.
        var remote = base
        remote.name = "Rome"
        let ownerMerge = remote.merging(local: moved, baseline: base)
        #expect(ownerMerge.parentListID == lower(other.id) && ownerMerge.name == "Roma")
        // A member's copy takes the server's shape even with a local difference (as `applyRemoteList`).
        let memberMerge = remote.merging(local: moved.adoptingStructure(of: remote), baseline: base)
        #expect(memberMerge.hasSameStructure(as: remote) && memberMerge.name == "Roma")

        // Only the owner's (or a personal) row carries the shape.
        let editorCopy = stop(under: trip(shared: true, role: "editor"))
        #expect(Set(SupabaseRows.list(editorCopy, userID: owner).keys).isDisjoint(with: structureKeys))
        let ownerRow = SupabaseRows.list(stop(under: root), userID: owner)
        #expect(Set(ownerRow.keys).isSuperset(of: structureKeys))
        #expect(ownerRow["is_archived"] as? Bool == true && ownerRow["root_list_id"] as? String == lower(root.id))
    }

    @Test func listJournalEntriesWithoutStructureStillDecode() throws {
        let id = UUID()
        let older = Data("""
        {"pending":{"\(id.uuidString)":{"fields":{"name":"Rome","emoji":"🧭","accentColorHex":"#2DD4BF",
         "eventAt":1780315200,"eventEndAt":1780574400},"baseline":{"name":"Roma","emoji":"🧭","accentColorHex":"#2DD4BF",
         "eventAt":1780315200,"eventEndAt":1780574400},"revision":"\(UUID().uuidString)"}},
         "acknowledged":{"\(id.uuidString)":{"name":"Roma","emoji":"🧭","accentColorHex":"#2DD4BF"}}}
        """.utf8)
        var journal = try JSONDecoder().decode(ListMetadataJournal.self, from: older)
        let entry = try #require(journal.pending[id.uuidString])
        #expect(!entry.fields.hasStructure)
        #expect(Set(entry.fields.changes(since: entry.baseline, includeStructure: true).keys) == ["name"])
        #expect(journal.hasServerBaseline(id))

        // Seeded baselines are kept apart and round-trip; a pull confirms them.
        let seededID = UUID()
        journal.seedMissingBaseline(SyncedListMetadata(name: "Stop", emoji: "🧭", accentColorHex: "#2DD4BF", budget: nil),
                                    listID: seededID)
        #expect(!journal.hasServerBaseline(seededID))
        var restored = try JSONDecoder().decode(ListMetadataJournal.self, from: JSONEncoder().encode(journal))
        #expect(!restored.hasServerBaseline(seededID) && restored.hasServerBaseline(id))
        let server = SyncedListMetadata(name: "Stop", emoji: "🧭", accentColorHex: "#2DD4BF", budget: nil,
                                        layout: "itinerary", parentListID: lower(id), rootListID: lower(id), sortOrderInParent: 2)
        _ = restored.receive(server, local: server, listID: seededID)
        #expect(restored.hasServerBaseline(seededID))
        let again = try JSONDecoder().decode(ListMetadataJournal.self, from: JSONEncoder().encode(restored))
        #expect(again.acknowledged[seededID.uuidString] == server)
    }

    @Test func listRowsGoParentsFirstThenByColumns() {
        let a = UUID(), b = UUID(), c = UUID(), d = UUID()
        func list(_ id: UUID, parent: UUID?, event: Bool = false) -> [String: Any] {
            var row: [String: Any] = ["id": id.uuidString, "name": "x"]
            if let parent { row["parent_list_id"] = lower(parent) }
            if event { row["event_at"] = "2026-06-01T10:00:00Z" }
            return row
        }
        let batches = SupabaseManager.listBatches([list(c, parent: b, event: true), list(a, parent: nil),
                                                   list(b, parent: a), list(d, parent: a, event: true)])
        #expect(batches.map { $0.compactMap { $0["id"] as? String } } == [[a.uuidString], [b.uuidString], [d.uuidString], [c.uuidString]])

        // A row whose parent isn't in the batch goes first (each layer by key set); plain rows group as before.
        let outside = SupabaseManager.listBatches([list(b, parent: UUID()), list(c, parent: b), list(d, parent: nil)])
        #expect(outside.map { $0.compactMap { $0["id"] as? String } } == [[b.uuidString], [d.uuidString], [c.uuidString]])
        let plain = [list(a, parent: nil), list(b, parent: nil, event: true), list(c, parent: nil)]
        #expect(SupabaseManager.listBatches(plain).map(\.count) == SupabaseManager.columnGroups(plain).map(\.count))
        #expect(SupabaseManager.listBatches([]).isEmpty)
    }

    // MARK: The tree pull (§4.4)

    @Test func aTreePullCreatesUpdatesRemovesAndUploads() throws {
        let root = trip(shared: true)
        let kept = stop("Kept", under: root), tombstoned = stop("Tombstoned", under: root)
        let sub = stop("Sub", under: tombstoned), known = stop("Known", under: root), fresh = stop("Fresh", under: root)
        let lost = stop("Lost", under: root)
        lost.parentListID = UUID()                      // its parent is neither here nor in the pull
        let newID = UUID(), newChildID = UUID(), deadID = UUID()
        let remote = [try row(newChildID, parent: newID, root: root.id),   // a child before its parent
                      try row(kept.id, parent: root.id, root: root.id, name: "Kept (renamed)"),
                      try row(tombstoned.id, parent: root.id, root: root.id, deleted: true),
                      try row(newID, parent: root.id, root: root.id),
                      try row(deadID, parent: root.id, root: root.id, deleted: true),
                      try row(UUID(), parent: UUID(), root: UUID())]       // another tree's row
        let local = [root, kept, tombstoned, sub, known, fresh, lost]
        let baselines: Set<UUID> = [kept.id, tombstoned.id, known.id]

        // A member's copy keeps only what the server has: anything absent goes, baseline or not.
        let member = TripTreeSync.plan(rootID: root.id, remote: remote, local: local, hasBaseline: baselines.contains,
                                       isOwner: false)
        #expect(member.createIDs == [lower(newID), lower(newChildID)])
        #expect(member.updateIDs == [kept.id])
        #expect(Set(member.remove) == [tombstoned.id, sub.id, known.id, fresh.id, lost.id])
        #expect(member.remove.firstIndex(of: sub.id)! < member.remove.firstIndex(of: tombstoned.id)!)
        #expect(member.upload.isEmpty && member.detach.isEmpty)

        let ownerPlan = TripTreeSync.plan(rootID: root.id, remote: remote, local: local, hasBaseline: baselines.contains,
                                          isOwner: true)
        #expect(ownerPlan.createIDs == [lower(newID), lower(newChildID)])
        #expect(ownerPlan.updateIDs == [kept.id])
        #expect(Set(ownerPlan.remove) == [tombstoned.id, sub.id])
        #expect(ownerPlan.detach == [known.id])      // moved away by another owner device: kept, as a personal list
        #expect(ownerPlan.upload == [fresh.id])      // offline add: the server never had it
        // Its parent neither here nor on the server: iCloud hasn't brought it yet. Neither removed nor sent.
        #expect(!ownerPlan.remove.contains(lost.id) && !ownerPlan.upload.contains(lost.id) && !ownerPlan.detach.contains(lost.id))

        // One realtime row says nothing about the lists it doesn't name.
        let single = TripTreeSync.plan(rootID: root.id, remote: [try row(newID, parent: root.id, root: root.id)], local: local,
                                       hasBaseline: baselines.contains, isOwner: true, complete: false)
        #expect(single.createIDs == [lower(newID)] && single.remove.isEmpty && single.upload.isEmpty && single.detach.isEmpty)
        // Nothing to do for a pull that matches.
        let quiet = TripTreeSync.plan(rootID: root.id, remote: [], local: [root], hasBaseline: { _ in true }, isOwner: true)
        #expect(quiet.isEmpty)
    }

    @Test func aStopThatArrivedThroughICloudIsAdoptedNotUploaded() throws {
        let root = trip(shared: true)
        let s = stop("Rome", under: root)
        var journal = ListMetadataJournal()
        // It reached this device through iCloud: the engine seeds an assumed baseline.
        journal.seedMissingBaseline(SyncedListMetadata(s), listID: s.id)
        #expect(!journal.hasServerBaseline(s.id))

        let remote = try row(s.id, parent: root.id, root: root.id, name: "Roma", extra: ["sort_order_in_parent": 3])
        let plan = TripTreeSync.plan(rootID: root.id, remote: [remote], local: [root, s], hasBaseline: journal.hasServerBaseline,
                                     isOwner: true)
        #expect(plan.updateIDs == [s.id] && plan.upload.isEmpty && plan.create.isEmpty)
        // The server wins: nothing local was edited since the copy arrived.
        let merged = journal.receive(SyncedListMetadata(remote), local: SyncedListMetadata(s), listID: s.id)
        #expect(merged == SyncedListMetadata(remote) && journal.pending.isEmpty)
        #expect(journal.hasServerBaseline(s.id))

        // Absent from the server and never seen there: the owner uploads it, never deletes it.
        var fresh = ListMetadataJournal()
        fresh.seedMissingBaseline(SyncedListMetadata(s), listID: s.id)
        let absent = TripTreeSync.plan(rootID: root.id, remote: [], local: [root, s], hasBaseline: fresh.hasServerBaseline,
                                       isOwner: true)
        #expect(absent.upload == [s.id] && absent.remove.isEmpty && absent.detach.isEmpty)
    }

    @Test func membersNeverUploadStops() throws {
        let root = trip(shared: true, role: "editor")
        let s1 = stop(under: root), s2 = stop(under: s1)
        // Without baselines (iCloud's copy, or after a demotion) they're removed, never sent.
        let plan = TripTreeSync.plan(rootID: root.id, remote: [], local: [root, s1, s2], hasBaseline: { _ in false },
                                     isOwner: false)
        #expect(plan.upload.isEmpty && plan.remove == [s2.id, s1.id] && plan.detach.isEmpty)
        let gone = TripTreeSync.plan(rootID: root.id, remote: [], local: [root, s1, s2], hasBaseline: { _ in true },
                                     isOwner: false)
        #expect(gone.remove == [s2.id, s1.id] && gone.upload.isEmpty)
    }

    // MARK: Outbound and lifecycle (§4.6, §4.7)

    @Test func newStopsAreFiledAndInheritTheTripsSharing() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(shared: true)
        context.insert(root)
        let first = stop("Florence", under: root, order: 4)
        context.insert(first)
        let lists = [root, first]
        let added = try #require(TripTreeEdits.addStop(named: "  ", place: rome, firstDay: "2026-06-01", lastDay: "2026-06-04",
                                                       under: root, lists: lists, in: context))
        #expect(added.name == "Rome" && added.eventPlace == "Rome" && added.place == ServerBounds.place(rome))
        #expect(added.effectivePlace?.timeZoneID == "Europe/Rome")
        #expect(added.isArchived && added.archiveReason == "In a trip")
        #expect(added.layout == "itinerary" && added.parentListID == root.id && added.rootListID == root.id)
        #expect(added.sortOrderInParent == 5)
        #expect(added.isSharedRemotely && added.sharedAccountScope == "acct" && added.shareRole == "owner")
        #expect(added.shareOwnerId == owner && added.backupAccountScope == "acct")
        // Its days are stored at local noon in Rome (CEST, UTC+2).
        #expect(added.eventDate == instant("2026-06-01T10:00:00Z") && added.eventEndDate == instant("2026-06-04T10:00:00Z"))
        #expect(TripTree.days(of: added, in: lists + [added]) == ["2026-06-01", "2026-06-02", "2026-06-03", "2026-06-04"])

        // A sub-stop inherits the stop's zone; a fourth level and a member's copy are refused.
        let sub = try #require(TripTreeEdits.addStop(named: "Trastevere", place: nil, firstDay: "2026-06-02", lastDay: nil,
                                                     under: added, lists: lists + [added], in: context))
        #expect(sub.rootListID == root.id && sub.parentListID == added.id && sub.sortOrderInParent == 0)
        #expect(sub.eventDate == instant("2026-06-02T10:00:00Z") && sub.eventEndDate == nil)
        #expect(TripTreeEdits.addStop(named: "Too deep", place: nil, firstDay: nil, lastDay: nil, under: sub,
                                      lists: lists + [added, sub], in: context) == nil)
        let membersTrip = trip(shared: true, role: "editor")
        #expect(TripTreeEdits.addStop(named: "No", place: nil, firstDay: nil, lastDay: nil, under: membersTrip,
                                      lists: [membersTrip], in: context) == nil)
        // A trip holds at most 50 lists.
        let full = trip()
        let fortyNine = (0..<49).map { stop("S\($0)", under: full) }
        #expect(TripTreeEdits.addStop(named: "Fifty-first", place: nil, firstDay: nil, lastDay: nil, under: full,
                                      lists: [full] + fortyNine, in: context) == nil)
    }

    @Test func deletingAStopRemovesItsSubtreeAndQueuesOneTombstone() throws {
        let root = trip(shared: true)
        let s1 = stop("S1", under: root, order: 0), s2 = stop("S2", under: root, order: 1)
        let t1 = stop("T1", under: s1, order: 0), t2 = stop("T2", under: s1, order: 1)
        let lists = [root, s1, s2, t1, t2]
        #expect(TripTreeEdits.subtree(of: s1, in: lists).map(\.id) == [t2.id, t1.id, s1.id])
        #expect(TripTreeEdits.subtree(of: root, in: lists).last === root)

        // `treeListsWillBeDeleted`'s decision: forget the subtree deepest first, one tombstone for the top, always
        // (a stop this device never saw acknowledged may have been uploaded by another; a missing row answers 204).
        let at = instant("2026-11-12T09:30:00.250Z")
        let unit = TripTreeSync.unit(rootID: root.id, in: lists)
        let (forget, delete) = TripTreeSync.stopDelete(of: s1, unit: unit, at: at)
        #expect(forget == [t2.id, t1.id, s1.id])
        #expect(delete == QueuedListDelete(listID: lower(s1.id), deletedAt: "2026-11-12T09:30:00Z"))
        #expect(TripTreeSync.stopDelete(of: s2, unit: unit, at: at).delete.listID == lower(s2.id))

        var queue = ListDeleteQueue()
        queue.enqueue(delete)
        queue.enqueue(QueuedListDelete(listID: s1.id.uuidString, deletedAt: "2026-11-12T10:00:00Z"))
        #expect(queue.listDeletes == [delete])       // one per stop, the first instant kept
        queue.remove(listID: s1.id.uuidString)
        #expect(queue.listDeletes.isEmpty)
    }

    @Test func listDeletesPersistAndOlderQueuesDecode() throws {
        var queue = ListDeleteQueue()
        queue.enqueue(QueuedListDelete(listID: lower(UUID()), deletedAt: "2026-11-12T09:30:00Z"))
        queue.enqueue(QueuedListDelete(listID: lower(UUID()), deletedAt: "2026-11-12T09:31:00Z"))
        #expect(try JSONDecoder().decode(ListDeleteQueue.self, from: JSONEncoder().encode(queue)) == queue)
        #expect(try JSONDecoder().decode(ListDeleteQueue.self, from: Data("{}".utf8)).listDeletes.isEmpty)

        // Any 2xx is done; 401, 408, 409, 429, 5xx and offline keep it; any other 4xx drops it.
        #expect(TripTreeSync.listDeleteOutcome(after: nil) == .done)
        for status in [401, 408, 409, 429] {
            #expect(TripTreeSync.listDeleteOutcome(after: SupabaseError.httpError(statusCode: status, message: "")) == .keep)
        }
        #expect(TripTreeSync.listDeleteOutcome(after: SupabaseError.httpError(statusCode: 503, message: "")) == .keep)
        #expect(TripTreeSync.listDeleteOutcome(after: URLError(.notConnectedToInternet)) == .keep)
        #expect(TripTreeSync.listDeleteOutcome(after: SupabaseError.httpError(statusCode: 403, message: "")) == .drop)
        #expect(TripTreeSync.listDeleteOutcome(after: SupabaseError.httpError(statusCode: 400, message: "")) == .drop)
    }

    @Test func stopSharingReidentifiesTheWholeTreeAndKeepsItsShape() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(shared: true), s1 = stop("S1", under: root, order: 0), t1 = stop("T1", under: s1)
        let s2 = stop("S2", under: root, order: 1)
        let other = trip("Spain", shared: true)
        for list in [root, s1, t1, s2, other] { context.insert(list) }
        let plan = ListItem(name: "Colosseum")
        context.insert(plan)
        plan.list = s1
        let tree = TripTreeSync.unit(rootID: root.id, in: [root, s1, t1, s2, other])
        #expect(tree.map(\.id) == [root.id, s1.id, s2.id, t1.id])

        let old = (root: root.id, s1: s1.id, t1: t1.id, s2: s2.id, plan: plan.id)
        let map = TripTreeEdits.reidentify(tree)
        #expect(map.count == 5)
        #expect(root.id == map[old.root] && s1.id == map[old.s1] && t1.id == map[old.t1] && s2.id == map[old.s2])
        #expect(plan.id == map[old.plan])
        #expect(Set([root.id, s1.id, t1.id, s2.id, plan.id]).isDisjoint(with: [old.root, old.s1, old.t1, old.s2, old.plan]))
        // The shape is the same under the map.
        #expect(s1.parentListID == root.id && s1.rootListID == root.id && s2.parentListID == root.id)
        #expect(t1.parentListID == s1.id && t1.rootListID == root.id && root.parentListID == nil)
        #expect(TripTree.tree(rootID: root.id, in: [root, s1, t1, s2]).count == 4)
    }

    @Test func revocationOfTheRootRevokesEveryStop() {
        let root = trip(shared: true, role: "editor"), s1 = stop(under: root), t1 = stop(under: s1)
        let other = trip("Spain", shared: true, role: "editor"), elsewhere = stop(under: other)
        let tree = TripTreeSync.unit(rootID: root.id, in: [root, s1, t1, other, elsewhere])
        #expect(tree.map(\.id) == [root.id, s1.id, t1.id])
        TripTreeSync.revoke(tree)
        #expect(tree.allSatisfy { $0.shareRole == "revoked" && $0.isSharedViewer })
        #expect(root.isArchived)                                 // the trip shows in the Archive…
        #expect(s1.archiveReason == "In a trip" && t1.archiveReason == "In a trip" && s1.isArchived)   // …its stops under it
        #expect(other.shareRole == "editor" && elsewhere.shareRole == "editor")
    }

    @Test func roleChangesOnTheRootReachEveryStop() {
        let root = trip(shared: true, role: "editor"), s1 = stop(under: root), t1 = stop(under: s1), s2 = stop(under: root)
        // Stops whose own role went stale, and a revoked one (rejoined trees adopt those anew).
        s1.shareRole = "viewer"
        t1.shareRole = "owner"
        s2.shareRole = "revoked"
        let unit = TripTreeSync.unit(rootID: root.id, in: [t1, root, s2, s1])
        let targets = TripTreeSync.roleTargets(of: root, unit: unit)
        #expect(Set(targets.map(\.id)) == [root.id, s1.id, t1.id] && targets.first === root)
        // The engine's `setShareRole` for each: the root's role, whatever the stop held, and each copy's own change.
        #expect(targets.map(\.id) == [root.id, s1.id, t1.id])
        let changes = targets.map { TripTreeSync.setRole("viewer", of: $0) }
        #expect(changes == [.demoted, .none, .demoted])
        #expect(root.shareRole == "viewer" && s1.shareRole == "viewer" && t1.shareRole == "viewer" && s2.shareRole == "revoked")
        // Even a revoked root takes it (a rejoin).
        root.shareRole = "revoked"
        #expect(TripTreeSync.roleTargets(of: root, unit: unit).first === root)
        // The decision each copy's `setShareRole` takes.
        #expect(TripTreeSync.roleChange(from: "editor", to: "viewer") == .demoted)
        #expect(TripTreeSync.roleChange(from: "editor", to: "revoked") == .demoted)
        #expect(TripTreeSync.roleChange(from: "viewer", to: "editor") == .promoted)
        #expect(TripTreeSync.roleChange(from: nil, to: "editor") == .promoted)
        #expect(TripTreeSync.roleChange(from: "editor", to: "owner") == .none)
        #expect(TripTreeSync.roleChange(from: "viewer", to: "viewer") == .none)
    }

    // MARK: Realtime (§4.5)

    @Test func treeChannelsBindEveryLiveList() {
        let root = UUID(uuidString: "C0000000-0000-0000-0000-000000000000")!
        let a = UUID(uuidString: "A0000000-0000-0000-0000-000000000000")!
        let b = UUID(uuidString: "B0000000-0000-0000-0000-000000000000")!
        let ids = "in.(a0000000-0000-0000-0000-000000000000,b0000000-0000-0000-0000-000000000000,c0000000-0000-0000-0000-000000000000)"
        #expect(TripTreeSync.bindings(rootID: root, listIDs: [root, b, a]) == [
            RealtimePostgresBinding(event: "*", table: "list_items", filter: "list_id=\(ids)"),
            RealtimePostgresBinding(event: "*", table: "grocery_lists", filter: "id=eq.c0000000-0000-0000-0000-000000000000"),
            RealtimePostgresBinding(event: "*", table: "grocery_lists", filter: "root_list_id=eq.c0000000-0000-0000-0000-000000000000"),
            RealtimePostgresBinding(event: "INSERT", table: "list_activity", filter: "list_id=\(ids)"),
            RealtimePostgresBinding(event: "*", table: "list_shares", filter: "list_id=eq.c0000000-0000-0000-0000-000000000000")])
        // A list without stops keeps the single-list bindings, byte for byte.
        let single = "c0000000-0000-0000-0000-000000000000"
        #expect(TripTreeSync.bindings(rootID: root, listIDs: [root]).map(\.payload).map { $0 as NSDictionary } == [
            ["event": "*", "schema": "public", "table": "list_items", "filter": "list_id=eq.\(single)"],
            ["event": "*", "schema": "public", "table": "grocery_lists", "filter": "id=eq.\(single)"],
            ["event": "INSERT", "schema": "public", "table": "list_activity", "filter": "list_id=eq.\(single)"],
            ["event": "*", "schema": "public", "table": "list_shares", "filter": "list_id=eq.\(single)"]] as [NSDictionary])
        #expect(TripTreeSync.bindings(rootID: root, listIDs: []) == TripTreeSync.bindings(rootID: root, listIDs: [root]))
    }

    /// M9c §A4.4: once the probes say the server has bills and votes, a trip's channel joins the tree's 5 bindings,
    /// the bills' 5 (6 with M8's `bill_recurrences` once the balances probe says yes), then one `plan_votes` binding
    /// over the trip's lists (smoke check V3: 11 in all on an M7 server, 12 with balances).
    @Test func treeChannelsBindVotesWhenAvailable() async throws {
        for balances in [false, true] {
            let device = try TripVotesDevice(withBills: true)
            defer { device.remove() }
            device.router.bills?.hasBalances = balances
            let root = device.trip(role: "owner")
            let rome = device.stop("Rome", under: root)
            device.tree.put(root.id, name: "Italy", parent: nil, root: nil)
            device.tree.put(rome.id, name: "Rome", parent: root.id, root: root.id)
            try await device.start()
            #expect(device.votes.isAvailable == true && device.bills?.isAvailable == true)
            #expect(device.bills?.balancesAvailable == balances)
            device.engine.subscribe(to: root)
            await device.engine.settle()
            let bound = try #require(device.engine.boundBindings(root.id))
            let lists = [root.id, rome.id]
            let bills = BillWire.bindings(listIDs: lists, balances: balances)
            #expect(bills.count == (balances ? 6 : 5))
            #expect(bound.count == (balances ? 12 : 11))
            #expect(Array(bound.dropLast()) == TripTreeSync.bindings(rootID: root.id, listIDs: lists, isTree: true) + bills)
            let ids = lists.map(lower).sorted().joined(separator: ",")
            #expect(bound.last.map { $0.payload as NSDictionary } == ["event": "*", "schema": "public", "table": "plan_votes", "filter": "list_id=in.(\(ids))"])
            device.engine.unsubscribe(from: root.id)
        }
    }

    @Test func treeChannelEventsRouteToTheirList() throws {
        let root = trip(shared: true), s1 = stop(under: root)
        let otherRoot = UUID(), otherStop = UUID()
        let treeOf: [UUID: UUID] = [root.id: root.id, s1.id: root.id, otherStop: otherRoot]
        func route(_ table: String, _ record: [String: Any]) -> TreeRoute {
            TripTreeSync.route(table: table, record: record, rootID: root.id, treeRootOf: { treeOf[$0] })
        }
        #expect(route("list_items", ["list_id": lower(s1.id)]) == .item(listID: s1.id))
        #expect(route("list_items", ["list_id": lower(root.id)]) == .item(listID: root.id))
        #expect(route("list_items", ["list_id": lower(otherStop)]) == .drop)
        #expect(route("list_items", [:]) == .drop)                     // a hard DELETE carries only the key
        #expect(route("grocery_lists", ["id": lower(root.id)]) == .root)
        #expect(route("grocery_lists", ["id": lower(UUID()), "root_list_id": lower(root.id)]) == .treeList)
        #expect(route("grocery_lists", ["id": lower(UUID()), "root_list_id": lower(otherRoot)]) == .drop)
        #expect(route("list_activity", ["list_id": lower(s1.id)]) == .activity)
        #expect(route("list_shares", [:]) == .shares)

        // A stop inserted on another device: the single row's plan creates it.
        let newStop = try row(UUID(), parent: root.id, root: root.id, name: "Naples")
        let plan = TripTreeSync.plan(rootID: root.id, remote: [newStop], local: [root, s1], hasBaseline: { _ in true },
                                     isOwner: false, complete: false)
        #expect(plan.createIDs == [newStop.id.lowercased()] && plan.remove.isEmpty)
        // And its tombstone, later, removes it.
        let tombstone = try row(s1.id, parent: root.id, root: root.id, deleted: true)
        #expect(TripTreeSync.plan(rootID: root.id, remote: [tombstone], local: [root, s1], hasBaseline: { _ in true },
                                  isOwner: false, complete: false).remove == [s1.id])
    }

    // MARK: Refusals (§4.6)

    @Test func aRefusedStructureEditSnapsBackAndSendsTheRest() throws {
        let root = trip(shared: true), other = trip("Spain", shared: true)
        let s1 = stop("Rome", under: root, order: 1)
        let key = s1.id.uuidString
        var journal = ListMetadataJournal()
        let base = SyncedListMetadata(s1)
        journal.adopt(base, listID: s1.id)
        s1.name = "Roma"
        s1.parentListID = other.id
        s1.rootListID = other.id
        journal.record(SyncedListMetadata(s1), listID: s1.id)
        let sent = try #require(journal.pending[key])
        #expect(Set(sent.fields.changes(since: sent.baseline, includeStructure: true).keys) == structureKeys.union(["name"]))

        // Refused (HTTP 400, 23514 clearlist_tree:): only the shape goes back; the name is still sent.
        let refusal = SupabaseError.httpError(statusCode: 400, message: "clearlist_tree: a shared list can't become a stop")
        #expect(refusal.isTreeRefusal)
        let dropped = journal.dropStructure(listID: s1.id)
        let next = try #require(dropped)
        #expect(next.fields.hasSameStructure(as: base) && next.fields.name == "Roma")
        #expect(Set(next.fields.changes(since: next.baseline, includeStructure: true).keys) == ["name"])
        next.fields.applyStructure(to: s1)
        TripTreeSync.refile(s1, wasStop: true)
        #expect(s1.parentListID == root.id && s1.rootListID == root.id && s1.isArchived)
        journal.acknowledge(next, listID: s1.id)
        #expect(journal.pending.isEmpty)
        // A refusal of nothing but the shape leaves nothing to send.
        s1.sortOrderInParent = 7
        journal.record(SyncedListMetadata(s1), listID: s1.id)
        #expect(journal.dropStructure(listID: s1.id) == nil && journal.pending.isEmpty)
        s1.sortOrderInParent = 1

        // The server corrected the root it was sent: the stored shape becomes the baseline, nothing is re-sent.
        let sub = stop("Trastevere", under: s1)
        let subKey = sub.id.uuidString
        journal.adopt(SyncedListMetadata(sub), listID: sub.id)
        sub.rootListID = s1.id                                   // a wrong root
        journal.record(SyncedListMetadata(sub), listID: sub.id)
        let wrong = try #require(journal.pending[subKey])
        sub.name = "Trastevere!"                                 // a newer edit while the PATCH is in flight
        journal.record(SyncedListMetadata(sub), listID: sub.id)
        let stored = RemoteListShape(id: lower(sub.id), layout: "itinerary", parentListID: lower(s1.id),
                                     rootListID: lower(root.id), sortOrderInParent: nil)
        let baseline = journal.acknowledge(wrong, listID: sub.id, storedShape: stored)
        #expect(baseline.rootListID == lower(root.id))
        #expect(journal.acknowledged[subKey]?.rootListID == lower(root.id))
        let newer = try #require(journal.pending[subKey])
        #expect(newer.fields.rootListID == lower(root.id) && newer.fields.name == "Trastevere!")
        #expect(Set(newer.fields.changes(since: newer.baseline, includeStructure: true).keys) == ["name"])
    }

    @Test func aRefusedStopUploadDetachesItInsteadOfRetrying() throws {
        let (container, context) = try makeContext()
        _ = container
        let body = Data(#"{"code":"23514","message":"clearlist_tree: trips go three levels deep","hint":"too_deep","details":null}"#.utf8)
        #expect(SupabaseError.treeRefusalHint(status: 400, data: body) == "too_deep")
        let check = Data(#"{"code":"23514","message":"new row for relation \"grocery_lists\" violates check constraint \"grocery_lists_tree_shape\""}"#.utf8)
        #expect(SupabaseError.treeRefusalHint(status: 400, data: check) == nil)
        #expect(!SupabaseError.httpError(statusCode: 400, message: "new row violates check constraint").isTreeRefusal)
        #expect(!SupabaseError.httpError(statusCode: 403, message: "Share the whole trip instead.").isTreeRefusal)
        #expect(SupabaseError.treeRefusalHint(status: 403, data: body) == nil)

        let root = trip(shared: true), s1 = stop("Rome", under: root, order: 2)
        context.insert(root); context.insert(s1)
        let plan = ListItem(name: "Colosseum")
        context.insert(plan)
        plan.list = s1
        let oldStop = s1.id, oldPlan = plan.id
        let map = TripTreeSync.detach([s1])
        #expect(s1.parentListID == nil && s1.rootListID == nil && s1.sortOrderInParent == nil)
        #expect(!s1.isArchived && s1.archiveReason == nil)
        #expect(!s1.isSharedRemotely && s1.sharedAccountScope == nil && s1.shareRole == nil && s1.shareOwnerId == nil)
        #expect(s1.id != oldStop && map[oldStop] == s1.id && plan.id != oldPlan && plan.list === s1)
        #expect(root.isSharedRemotely && root.shareRole == "owner")
    }

    // MARK: Backup (§4.10)

    @Test func backupSendsStopsOfEligibleTripsParentsFirst() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(), s1 = stop("S1", under: root, order: 0), t1 = stop("T1", under: s1), s2 = stop("S2", under: root, order: 1)
        let restored = stop("Restored", under: root, order: 2)
        restored.isArchived = false                              // an older iPhone restored it from its Archive
        let foreign = trip("Not mine")
        foreign.backupAccountScope = "other"
        let foreignStop = stop(under: foreign)
        let archived = ClearList(name: "Old")
        archived.isArchived = true
        archived.backupAccountScope = "acct"
        let orphan = stop("Orphan", under: trip("Gone"))
        let plain = ClearList(name: "Groceries")
        plain.backupAccountScope = "acct"
        for list in [plain, t1, root, s2, foreignStop, s1, archived, foreign, orphan, restored] { context.insert(list) }
        let lists = try context.fetch(FetchDescriptor<ClearList>())

        let selected = SupabaseSyncService.backedUp(lists, scope: "acct")
        let selectedIDs = Set(selected.map(\.id))
        let expectedIDs: Set<UUID> = [plain.id, root.id, s1.id, s2.id, restored.id, t1.id]
        #expect(selectedIDs == expectedIDs)
        let rootIndex = try #require(selected.firstIndex { $0.id == root.id })
        let fromRoot: [UUID] = selected[rootIndex...].prefix(5).map(\.id)
        #expect(fromRoot == [root.id, s1.id, s2.id, restored.id, t1.id])

        let snapshots = selected.map { SupabaseSyncService.Snapshot($0, userID: owner) }
        let rows = snapshots.map(\.list)
        // Backup rows carry the tree's four columns only once set (finding 8: a device that hasn't received a
        // move into a shared trip must not move the list back out); a stop stays filed.
        let plainRow = try #require(rows.first { $0["id"] as? String == plain.id.uuidString })
        #expect(Set(plainRow.keys).isDisjoint(with: structureKeys))
        #expect(rows.filter { $0["id"] as? String != plain.id.uuidString }.allSatisfy { Set($0.keys).isSuperset(of: structureKeys) })
        // The first share still names all four, null when unset, so its row is reshaped.
        #expect(Set(SupabaseRows.list(plain, userID: owner, soleWriter: true).keys).isSuperset(of: structureKeys))
        let rootRow = try #require(rows.first { $0["id"] as? String == root.id.uuidString })
        #expect(rootRow["layout"] as? String == "itinerary" && rootRow["parent_list_id"] is NSNull)
        let s1Row = try #require(rows.first { $0["id"] as? String == s1.id.uuidString })
        #expect(s1Row["parent_list_id"] as? String == lower(root.id) && s1Row["is_archived"] as? Bool == true)
        let order = SupabaseManager.listBatches(rows).map { $0.compactMap { $0["id"] as? String } }
        let depth = { (id: String) in order.firstIndex { $0.contains(id) } ?? -1 }
        #expect(depth(root.id.uuidString) < depth(s1.id.uuidString) && depth(s1.id.uuidString) < depth(t1.id.uuidString))
    }

    // MARK: Archive and alerts (§3.3, §4.6)

    @Test func orphanedStopsShowInTheArchive() {
        let root = trip(), s1 = stop(under: root), t1 = stop(under: s1)
        let missing = trip("Deleted on an older iPhone")
        let orphan = stop("Orphan", under: missing), orphanChild = stop("Orphan child", under: orphan)
        let archived = ClearList(name: "Old")
        archived.isArchived = true
        let lists = [root, s1, t1, orphan, orphanChild, archived]
        #expect(Set(TripTree.orphans(in: lists).map(\.id)) == [orphan.id, orphanChild.id])
        let shown = TripTree.archiveShown(lists.filter(\.isArchived), allLists: lists)
        #expect(Set(shown.map(\.id)) == [archived.id, orphan.id, orphanChild.id])
        #expect(!shown.contains { $0 === s1 || $0 === t1 })
    }

    @Test func activatedStopsStayFiled() {
        let root = trip(shared: true, role: "editor"), s1 = stop(under: root)
        s1.shareRole = "revoked"
        root.isArchived = true
        SharedListSyncEngine.showActivatedCopy(root)
        SharedListSyncEngine.showActivatedCopy(s1)
        #expect(!root.isArchived && root.archiveReason == nil)
        #expect(s1.isArchived && s1.archiveReason == "In a trip")
    }

    @Test func collectedAlertsSkipTrips() {
        let plainList = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk")
        let base = SyncedItemFields(item)
        item.toggleChecked(by: "Sam")
        let ticked = SyncedItemFields(item)
        #expect(SharedListSyncEngine.alerts(in: plainList, fields: ticked, baseline: base, me: owner) == [.collected])
        let tripList = trip(shared: true), stopList = stop(under: tripList)
        #expect(SharedListSyncEngine.alerts(in: tripList, fields: ticked, baseline: base, me: owner).isEmpty)
        #expect(SharedListSyncEngine.alerts(in: stopList, fields: ticked, baseline: base, me: owner).isEmpty)
        // Given still works for plans.
        var given = base
        given.assigneeID = "22222222-2222-2222-2222-222222222222"
        #expect(SharedListSyncEngine.alerts(in: stopList, fields: given, baseline: base, me: owner) == [.given])
    }
}
