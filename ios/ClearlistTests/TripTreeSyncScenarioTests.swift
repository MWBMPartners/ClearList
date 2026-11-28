//
//  TripTreeSyncScenarioTests.swift
//  ClearlistTests
//
//  The sync engine's tree glue, scenario by scenario (holiday plan M5, docs/plans/designs/M5-trips.md §4; the
//  M5 sync review's findings 1-7): what a tree pull may conclude from absence, how the pull is fetched, what
//  sharing a trip does to rows under its root, stops that iCloud brings after the share, uploads that would
//  land on a tombstone or pull a moved-out stop back in, pulls older than an upload, how new stops reach
//  members, and the glue the engine runs (`TripTreeSync`: units, role targets, stop deletes, the per-row
//  upload fallback, adopting a remote stop). No network and no configured engine. Android ports these under
//  the same names (`core/sync` `TripTreeSyncTest`, `core/data` `SharedListSyncEngineTreeTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let owner = "11111111-1111-1111-1111-111111111111"

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, ListItem.self, configurations: config)
    return (container, ModelContext(container))
}

/// A `grocery_lists` row as PostgREST sends it.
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

/// A list made on another of the owner's devices while the trip was still personal there.
@MainActor private func personalStop(_ name: String, under parent: ClearList) -> ClearList {
    let list = stop(name, under: parent)
    list.isSharedRemotely = false
    list.sharedAccountScope = nil
    list.shareRole = nil
    list.shareOwnerId = nil
    list.backupAccountScope = "acct"
    return list
}

@MainActor
@Suite struct TripTreeSyncScenarioTests {

    // MARK: Finding 1: absence on the owner's devices

    @Test func aSubStopWaitsForAParentICloudHasntDelivered() throws {
        // A added stop S and sub-stop T offline; iCloud brought T to B before S.
        let root = trip(shared: true)
        let s = stop("S", under: root)
        let t = stop("T", under: s)
        var journal = ListMetadataJournal()
        journal.seedMissingBaseline(SyncedListMetadata(t), listID: t.id)

        // B's pull must neither delete T (iCloud would delete it, and its plans, on A too), nor upload it (the
        // server would refuse a parent it doesn't have), nor detach it.
        let waiting = TripTreeSync.plan(rootID: root.id, remote: [], local: [root, t], hasBaseline: journal.hasServerBaseline,
                                        isOwner: true)
        #expect(waiting.isEmpty)

        // S arrives: both go up, parents first.
        let arrived = TripTreeSync.plan(rootID: root.id, remote: [], local: [root, s, t], hasBaseline: journal.hasServerBaseline,
                                        isOwner: true)
        #expect(arrived.upload == [s.id, t.id] && arrived.remove.isEmpty && arrived.detach.isEmpty)

        // Only the parent's tombstone removes it.
        let deleted = TripTreeSync.plan(rootID: root.id, remote: [try row(s.id, parent: root.id, root: root.id, deleted: true)],
                                        local: [root, t], hasBaseline: journal.hasServerBaseline, isOwner: true)
        #expect(deleted.remove == [t.id] && deleted.upload.isEmpty)

        // A member's copy whose parent is gone everywhere can't stay.
        let memberRoot = trip(shared: true, role: "editor")
        let memberSub = stop("T", under: stop("S", under: memberRoot))
        let member = TripTreeSync.plan(rootID: memberRoot.id, remote: [], local: [memberRoot, memberSub],
                                       hasBaseline: { _ in true }, isOwner: false)
        #expect(member.remove == [memberSub.id])
    }

    // MARK: Finding 2: the pull's fetch

    @Test func aTruncatedPullDecidesNothingByAbsence() throws {
        let root = UUID(uuidString: "C0000000-0000-0000-0000-000000000000")!
        let a = UUID(uuidString: "A0000000-0000-0000-0000-000000000000")!
        let b = UUID(uuidString: "B0000000-0000-0000-0000-000000000000")!
        // Live rows, plus tombstones only for the lists this device has (deleted stops pile up without bound).
        #expect(TripTreeSync.treePath(rootID: root, knownIDs: [b, root, a, b]) ==
                "/rest/v1/grocery_lists?root_list_id=eq.c0000000-0000-0000-0000-000000000000"
                + "&or=(deleted_at.is.null,id.in.(a0000000-0000-0000-0000-000000000000,b0000000-0000-0000-0000-000000000000))"
                + "&select=*&order=id.asc&limit=100")
        #expect(TripTreeSync.treePath(rootID: root, knownIDs: [root]) ==
                "/rest/v1/grocery_lists?root_list_id=eq.c0000000-0000-0000-0000-000000000000&deleted_at=is.null"
                + "&select=*&order=id.asc&limit=100")

        // A full page may have cut rows off: it creates and updates, but absence proves nothing.
        #expect(TripTreeSync.isCompletePull(rowCount: TripTreeSync.treePageLimit - 1))
        #expect(!TripTreeSync.isCompletePull(rowCount: TripTreeSync.treePageLimit))
        let trip = trip(shared: true)
        let confirmed = stop("Confirmed", under: trip), seeded = stop("Seeded", under: trip)
        let page = try (0..<TripTreeSync.treePageLimit).map { _ in try row(UUID(), parent: trip.id, root: trip.id, deleted: true) }
        let complete = TripTreeSync.isCompletePull(rowCount: page.count)
        let ownerPlan = TripTreeSync.plan(rootID: trip.id, remote: page, local: [trip, confirmed, seeded],
                                          hasBaseline: { $0 == confirmed.id }, isOwner: true, complete: complete)
        #expect(ownerPlan.isEmpty)
        let memberPlan = TripTreeSync.plan(rootID: trip.id, remote: page, local: [trip, confirmed, seeded],
                                           hasBaseline: { _ in true }, isOwner: false, complete: complete)
        #expect(memberPlan.isEmpty)
    }

    // MARK: Finding 3: sharing a trip, stops iCloud brings later, tombstoned rows

    @Test func sharingATripKeepsListsThatLiveOnThisDevice() throws {
        let root = trip()                                       // being shared now
        let kept = stop("Kept", under: root)
        let movedOut = ClearList(name: "Moved out")             // backed up as a stop, moved out since
        movedOut.backupAccountScope = "acct"
        let other = trip("Spain", shared: true)
        let movedIn = stop("Seville", under: other)             // moved into another shared trip, its upload pending
        let deletedID = UUID()                                  // deleted while the trip was personal
        let rows = [try row(kept.id, parent: root.id, root: root.id),
                    try row(movedOut.id, parent: root.id, root: root.id),
                    try row(movedIn.id, parent: root.id, root: root.id),
                    try row(deletedID, parent: root.id, root: root.id),
                    try row(UUID(), parent: root.id, root: root.id, deleted: true)]
        let index = TripTree.index([root, kept, movedOut, other, movedIn])
        let actions = TripTreeSync.shareCleanup(rows: rows, treeIDs: [lower(root.id), lower(kept.id)], local: { index[$0] })
        // A list on this device keeps its own shape and is never tombstoned; only a list no device has is.
        #expect(actions == [.reshape(movedOut.id), .upload(movedIn.id, root: other.id), .tombstone(lower(deletedID))])
    }

    @Test func aStopICloudBringsAfterTheShareIsAdoptedWithNewIDs() throws {
        let (container, context) = try makeContext()
        _ = container
        // B made Naples (and Vomero under it) while the trip was personal; A shared the trip before iCloud brought
        // them, so A's share tombstoned their backed-up rows. Now they reach A: personal lists under a shared root.
        let root = trip(shared: true)
        let late = personalStop("Naples", under: root), sub = personalStop("Vomero", under: late)
        let fresh = personalStop("Capri", under: root)          // made after the share: never uploaded
        let plain = ClearList(name: "Groceries")
        plain.backupAccountScope = "acct"
        let plan = ListItem(name: "Pizza")
        for list in [root, late, sub, fresh, plain] { context.insert(list) }
        context.insert(plan)
        plan.list = late
        let candidates = TripTreeSync.readoptCandidates(rootID: root.id, in: [root, late, sub, fresh, plain], scope: "acct")
        #expect(Set(candidates.map(\.id)) == [late.id, sub.id, fresh.id])

        let old = (late: late.id, sub: sub.id, fresh: fresh.id, plan: plan.id)
        let map = TripTreeSync.readopt(candidates, tombstoned: [late.id, sub.id], under: root)
        // A tombstoned id can't be revived (merge-duplicates keeps `deleted_at`): new ids, the same on every device,
        // so two owner devices adopting it never make two stops.
        #expect(late.id == TripTreeSync.readoptedID(old.late) && sub.id == TripTreeSync.readoptedID(old.sub))
        #expect(plan.id == TripTreeSync.readoptedID(old.plan) && map[old.late] == late.id)
        #expect(late.id != old.late && TripTreeSync.readoptedID(old.late) == TripTreeSync.readoptedID(old.late))
        // The derivation Android repeats: SHA-256 of "clearlist.readopt.<lowercase id>", version 5 and variant bits.
        #expect(TripTreeSync.readoptedID(UUID(uuidString: "A0000000-0000-0000-0000-000000000000")!)
                == UUID(uuidString: "1313c844-ff44-577d-939b-cb24c2ee96ac"))
        #expect(fresh.id == old.fresh)
        #expect(sub.parentListID == late.id && sub.rootListID == root.id && late.parentListID == root.id)
        for list in [late, sub, fresh] {
            #expect(list.isSharedRemotely && list.shareRole == "owner" && list.sharedAccountScope == "acct" && list.isArchived)
        }
        // The tree pull then uploads them, parents first.
        let pull = TripTreeSync.plan(rootID: root.id,
                                     remote: [try row(old.late, parent: root.id, root: root.id, deleted: true),
                                              try row(old.sub, parent: old.late, root: root.id, deleted: true)],
                                     local: [root, late, sub, fresh], hasBaseline: { _ in false }, isOwner: true)
        #expect(Set(pull.upload) == [late.id, sub.id, fresh.id] && pull.upload.last == sub.id && pull.remove.isEmpty)
    }

    @Test func uploadsNeverLandOnATombstone() throws {
        let root = UUID(), other = UUID(), id = UUID()
        #expect(TripTreeSync.uploadCheck(row: nil, rootID: root, intended: false) == .upload)
        // Deleted in this tree: deletion wins, even over this device's own add.
        let here = try row(id, parent: root, root: root, deleted: true)
        #expect(TripTreeSync.uploadCheck(row: here, rootID: root, intended: false) == .remove)
        #expect(TripTreeSync.uploadCheck(row: here, rootID: root, intended: true) == .remove)
        // Deleted elsewhere (another trip's share, an old life): this device's move goes up under new ids;
        // a copy iCloud brought waits for the device that moved it.
        let elsewhere = try row(id, parent: other, root: other, deleted: true)
        #expect(TripTreeSync.uploadCheck(row: elsewhere, rootID: root, intended: true) == .reidentify)
        #expect(TripTreeSync.uploadCheck(row: elsewhere, rootID: root, intended: false) == .wait)
        // An upsert that "succeeded" on a deleted row comes back with `deleted_at`: read the same way, not accepted.
        let echoed = try row(id, parent: root, root: root, deleted: true)
        #expect(TripTreeSync.uploadCheck(row: echoed, rootID: root, intended: true) == .remove)
    }

    // MARK: Finding 4: a pull older than the device's newer knowledge

    @Test func aPullOlderThanAnUploadDoesntDetachIt() throws {
        let root = trip(shared: true)
        let added = stop("Added during the pull", under: root)
        // The upload's reply confirmed it after the pull's fetch began; the older snapshot lacks it.
        let ownerPlan = TripTreeSync.plan(rootID: root.id, remote: [], local: [root, added], hasBaseline: { _ in true },
                                          isOwner: true, changedDuringPull: [added.id])
        #expect(ownerPlan.isEmpty)
        // A member's copy that a realtime insert created during the pull.
        let memberRoot = trip(shared: true, role: "editor")
        let adopted = stop("Adopted during the pull", under: memberRoot)
        #expect(TripTreeSync.plan(rootID: memberRoot.id, remote: [], local: [memberRoot, adopted], hasBaseline: { _ in true },
                                  isOwner: false, changedDuringPull: [adopted.id]).isEmpty)
        // A stop removed during the pull isn't re-created from the older snapshot, nor is a fresher copy overwritten.
        let removedID = UUID()
        let stale = TripTreeSync.plan(rootID: root.id,
                                      remote: [try row(removedID, parent: root.id, root: root.id),
                                               try row(added.id, parent: root.id, root: root.id, name: "Older name")],
                                      local: [root, added], hasBaseline: { _ in true }, isOwner: true,
                                      changedDuringPull: [removedID, added.id])
        #expect(stale.isEmpty)
        // A tombstone is final: it still removes.
        let tombstone = TripTreeSync.plan(rootID: root.id, remote: [try row(added.id, parent: root.id, root: root.id, deleted: true)],
                                          local: [root, added], hasBaseline: { _ in true }, isOwner: true,
                                          changedDuringPull: [added.id])
        #expect(tombstone.remove == [added.id])
    }

    // MARK: Finding 5: new stops reach members with their plans

    @Test func newStopsReachMembersWithTheirPlans() throws {
        let rootID = UUID(uuidString: "C0000000-0000-0000-0000-000000000000")!
        let root = "c0000000-0000-0000-0000-000000000000"
        // A trip without stops already listens for its first stop's row.
        #expect(TripTreeSync.bindings(rootID: rootID, listIDs: [rootID], isTree: true) == [
            RealtimePostgresBinding(event: "*", table: "list_items", filter: "list_id=in.(\(root))"),
            RealtimePostgresBinding(event: "*", table: "grocery_lists", filter: "id=eq.\(root)"),
            RealtimePostgresBinding(event: "*", table: "grocery_lists", filter: "root_list_id=eq.\(root)"),
            RealtimePostgresBinding(event: "INSERT", table: "list_activity", filter: "list_id=in.(\(root))"),
            RealtimePostgresBinding(event: "*", table: "list_shares", filter: "list_id=eq.\(root)")])
        // A plain list keeps today's four. When a channel joins again, and what it owes then, is the engine's
        // (`TripTreeEngineTests.aTripsChannelRejoinsAndCatchesUpOnlyWhenItsBindingsChange`).
        let plain = TripTreeSync.bindings(rootID: rootID, listIDs: [rootID], isTree: false)
        #expect(plain.count == 4 && plain[0].filter == "list_id=eq.\(root)")

        // A realtime row that creates a stop pulls its items at once: its plans' events were filtered out until
        // the rebind.
        let trip = trip(shared: true, role: "editor")
        let newID = UUID()
        let created = TripTreeSync.plan(rootID: trip.id, remote: [try row(newID, parent: trip.id, root: trip.id)], local: [trip],
                                        hasBaseline: { _ in true }, isOwner: false, complete: false)
        #expect(TripTreeSync.itemPulls(after: created, complete: false) == [newID])
        // A tree pull pulls every list's items itself.
        #expect(TripTreeSync.itemPulls(after: created, complete: true).isEmpty)

        // After a rebind, once the new join is acknowledged, the tree is pulled (events on any list during the
        // switch are only in a pull), once.
        var catchUps = TreeCatchUps()
        catchUps.rebound(rootID)
        let another = catchUps.joined(UUID()), first = catchUps.joined(rootID), second = catchUps.joined(rootID)
        #expect(!another && first && !second)
    }

    // MARK: Finding 6: members' zombie stops

    @Test func membersDropStopsTheServerNoLongerHas() throws {
        // No baseline: mirrored by iCloud from the member's other iPhone, or wiped by a demotion.
        let root = trip(shared: true, role: "viewer"), s1 = stop(under: root), s2 = stop(under: s1)
        let complete = TripTreeSync.plan(rootID: root.id, remote: [], local: [root, s1, s2], hasBaseline: { _ in false },
                                         isOwner: false)
        #expect(complete.remove == [s2.id, s1.id] && complete.upload.isEmpty && complete.detach.isEmpty)
        // A single realtime row says nothing about the rest.
        #expect(TripTreeSync.plan(rootID: root.id, remote: [], local: [root, s1, s2], hasBaseline: { _ in false },
                                  isOwner: false, complete: false).isEmpty)
    }

    // MARK: Finding 7: an upload must not pull a moved-out stop back in

    @Test func anUploadNeverPullsAMovedOutStopBackIn() throws {
        let root = UUID(), other = UUID(), id = UUID()
        // A moved it out online; B's copy came through iCloud before A's detach did.
        let movedOut = try row(id, parent: nil, root: nil)
        #expect(TripTreeSync.uploadCheck(row: movedOut, rootID: root, intended: false) == .wait)
        #expect(TripTreeSync.uploadCheck(row: try row(id, parent: other, root: other), rootID: root, intended: false) == .wait)
        // This device moved a backed-up list in: its row is still the backup's, at the top level. It goes up.
        #expect(TripTreeSync.uploadCheck(row: movedOut, rootID: root, intended: true) == .upload)
        // Another device uploaded it after this pull's snapshot: the server's copy wins, nothing is sent.
        let landed = try row(id, parent: root, root: root)
        #expect(TripTreeSync.uploadCheck(row: landed, rootID: root, intended: false) == .adopt)
        #expect(TripTreeSync.uploadCheck(row: landed, rootID: root, intended: true) == .upload)

        // In a batch, a list waits (or goes) with its parent; a new child of an uploadable parent goes.
        let trip = trip(shared: true)
        let parent = stop("Rome", under: trip), child = stop("Trastevere", under: parent), next = stop("Florence", under: trip)
        let checks = TripTreeSync.uploadChecks([parent, child, next],
                                               rows: [try row(parent.id, parent: nil, root: nil),
                                                      try row(next.id, parent: trip.id, root: trip.id, deleted: true)],
                                               rootID: trip.id, intended: { _ in false })
        #expect(checks.map(\.id) == [parent.id, child.id, next.id])
        #expect(checks.map(\.check) == [.wait, .wait, .remove])
        let fresh = TripTreeSync.uploadChecks([parent, child], rows: [], rootID: trip.id, intended: { _ in false })
        #expect(fresh.map(\.check) == [.upload, .upload])
    }

    // MARK: The engine's glue (finding 13)

    @Test func adoptedStopsTakeTheServersCopyAndTheTripsSharing() throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip(shared: true, role: "editor")
        context.insert(root)
        let id = UUID()
        let remote = try row(id, parent: root.id, root: root.id, name: "Naples", extra: ["sort_order_in_parent": 2])
        let adopted = try #require(TripTreeSync.adoptRemote(remote, existing: nil, under: root, in: context))
        #expect(adopted.id == id && adopted.name == "Naples" && adopted.parentListID == root.id && adopted.rootListID == root.id)
        #expect(adopted.sortOrderInParent == 2 && adopted.isArchived && adopted.archiveReason == "In a trip")
        #expect(adopted.isSharedRemotely && adopted.shareRole == "editor" && adopted.sharedAccountScope == "acct")
        // A revoked copy (a rejoined trip) is reused and takes the server's copy.
        let revoked = stop("Old", under: root)
        revoked.shareRole = "revoked"
        context.insert(revoked)
        let again = try #require(TripTreeSync.adoptRemote(try row(revoked.id, parent: root.id, root: root.id, name: "New"),
                                                          existing: revoked, under: root, in: context))
        #expect(again === revoked && revoked.name == "New" && revoked.shareRole == "editor")
        // Which updates are merged and which adopted anew.
        #expect(TripTreeSync.updateAction(for: adopted, root: root, isTracked: true) == .merge)
        #expect(TripTreeSync.updateAction(for: adopted, root: root, isTracked: false) == .adopt)
        adopted.shareRole = "revoked"
        #expect(TripTreeSync.updateAction(for: adopted, root: root, isTracked: true) == .adopt)
    }

    @Test func aRefusedBulkUploadIsRetriedRowByRow() async throws {
        let a = UUID(), b = UUID(), c = UUID()
        let refusal = SupabaseError.httpError(statusCode: 400, message: "clearlist_tree: trips go three levels deep")
        var sent: [[String]] = []
        let uploads: [(id: UUID, row: [String: Any])] = [(a, ["id": lower(a)]), (b, ["id": lower(b)]), (c, ["id": lower(c)])]
        let result = await TripTreeSync.uploadRows(uploads) { rows in
            let ids = rows.compactMap { $0["id"] as? String }
            sent.append(ids)
            if ids.count > 1 || ids == [lower(b)] { throw refusal }
            return ids == [lower(c)] ? [try row(c, parent: UUID(), root: UUID(), deleted: true)] : []
        }
        #expect(sent == [[lower(a), lower(b), lower(c)], [lower(a)], [lower(b)], [lower(c)]])
        #expect(result.accepted == [a] && result.refused == [b] && result.tombstoned == [c] && !result.stopped)

        // Offline mid-way: the rest waits for the next pull.
        var calls = 0
        let offline = await TripTreeSync.uploadRows(uploads) { _ in
            calls += 1
            if calls == 1 { throw refusal }
            throw URLError(.notConnectedToInternet)
        }
        #expect(offline.accepted.isEmpty && offline.refused.isEmpty && offline.stopped && calls == 2)
    }

    // MARK: Review 2, S2: absence a member's pull may act on

    @Test func membersDecideAbsenceOnlyForListsTheFetchAskedAbout() throws {
        let root = trip(shared: true, role: "editor")
        let known = stop("Known", under: root)
        let brought = stop("Brought", under: root)              // iCloud brought it after the fetch began
        let sub = stop("Sub", under: stop("Not here", under: root))
        let asked: Set<UUID> = [root.id, known.id]
        let member = TripTreeSync.plan(rootID: root.id, remote: [], local: [root, known, brought, sub], hasBaseline: { _ in true },
                                       isOwner: false, asked: asked)
        // Only what the fetch asked about is gone; an unasked sub-stop whose parent isn't here waits too.
        #expect(member.remove == [known.id] && member.upload.isEmpty && member.detach.isEmpty)
        // Asked about, the same lists go (deepest first), as before.
        #expect(Set(TripTreeSync.plan(rootID: root.id, remote: [], local: [root, known, brought, sub], hasBaseline: { _ in true },
                                      isOwner: false, asked: asked.union([brought.id, sub.id])).remove) == [known.id, brought.id, sub.id])
        // A tombstone removes whatever the fetch asked.
        let tombstoned = TripTreeSync.plan(rootID: root.id, remote: [try row(brought.id, parent: root.id, root: root.id, deleted: true)],
                                           local: [root, brought], hasBaseline: { _ in true }, isOwner: false, asked: [root.id])
        #expect(tombstoned.remove == [brought.id])
        // The owner's rules don't depend on it.
        let owner = trip(shared: true)
        let added = stop("Added", under: owner)
        #expect(TripTreeSync.plan(rootID: owner.id, remote: [], local: [owner, added], hasBaseline: { _ in false }, isOwner: true,
                                  asked: [owner.id]).upload == [added.id])
    }

    // MARK: Review 2, S3: a backup reshapes only a row it shaped itself

    @Test func aBackupClearsAShapeOnlyItLastSent() async throws {
        let (container, context) = try makeContext()
        _ = container
        let root = trip()
        let rome = stop("Rome", under: root)
        let plain = ClearList(name: "Groceries")
        plain.backupAccountScope = "acct"
        for list in [root, rome, plain] { context.insert(list) }
        var sent: [[[String: Any]]] = []
        let uploader = SupabaseSyncService.Uploader(lists: { sent.append($0) }, items: { _ in })
        var uploaded: [String: String] = [:]
        func backUp() async {
            sent = []
            await SupabaseSyncService.upload(SupabaseSyncService.backupSnapshots(of: [root, rome, plain], scope: "acct",
                                                                                userID: owner, uploaded: uploaded),
                                             uploaded: &uploaded, using: uploader)
        }
        func row(_ list: ClearList) -> [String: Any]? { sent.flatMap { $0 }.first { ($0["id"] as? String) == list.id.uuidString } }
        let shape = ["layout", "parent_list_id", "root_list_id", "sort_order_in_parent"]

        // The stop's shape goes up, and the ledger remembers that it did; a plain list sends none.
        await backUp()
        #expect(row(rome)?["parent_list_id"] as? String == lower(root.id))
        #expect(SupabaseSyncService.Snapshot.hadStructure(uploaded[rome.id.uuidString]))
        #expect(!SupabaseSyncService.Snapshot.hadStructure(uploaded[plain.id.uuidString]))
        #expect(shape.allSatisfy { row(plain)?[$0] == nil })

        // Moved out of the personal trip and turned back into a plain list before the next backup: this device's own
        // last backup sent a shape, so the four nulls follow. (Moved out only, it keeps its layout, whose row
        // carries all four anyway.)
        #expect(TripTreeEdits.moveOutOfTrip(rome, lists: [root, rome]) && TripTreeEdits.turnBackIntoList(rome, in: [root, rome]))
        #expect(!SyncedListMetadata(rome).hasStructure)
        await backUp()
        #expect(shape.allSatisfy { row(rome)?[$0] is NSNull })
        #expect(!SupabaseSyncService.Snapshot.hadStructure(uploaded[rome.id.uuidString]))
        // Once they've landed, nothing changed: no upload, and never nulls again.
        await backUp()
        #expect(sent.isEmpty)
        rome.name = "Roma"
        await backUp()
        #expect(row(rome)?["name"] as? String == "Roma" && shape.allSatisfy { row(rome)?[$0] == nil })
        // A list the ledger never saw with a shape never sends nulls (a device that hasn't yet received a move
        // into a shared trip must not move the list back out).
        #expect(shape.allSatisfy { SupabaseSyncService.Snapshot(plain, userID: owner, previous: nil).list[$0] == nil })
        #expect(shape.allSatisfy { SupabaseSyncService.Snapshot(plain, userID: owner, previous: "abc=").list[$0] == nil })
    }
}
