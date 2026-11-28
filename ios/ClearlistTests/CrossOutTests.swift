//
//  CrossOutTests.swift
//  ClearlistTests
//
//  Crossing out (holiday plan M2, docs/plans/designs/M2-cross-out.md §9.1):
//  how the cross-out pair syncs on shared lists (a merge group of its own,
//  beside the check group), the model rules (a tick wins), and every count that
//  leaves crossed-out items out. No network. `CrossOutSyncTests` is SYNC_SPEC
//  §9.14; Android ports it under the same names.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// 2026-11-07T09:00:00Z.
private let nineAM: Int = 1_794_042_000
private let nineAMDate = Date(timeIntervalSince1970: TimeInterval(nineAM))

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(for: ClearList.self, configurations: config)
    return (container, ModelContext(container))
}

@discardableResult
private func add(_ name: String, to list: ClearList, in context: ModelContext, category: AisleCategory = .other,
                 checked: Bool = false, price: Double? = nil) -> ListItem {
    let item = ListItem(name: name, category: category, isChecked: checked, estimatedPrice: price,
                        sortOrder: list.items.count)
    item.list = list
    context.insert(item)
    return item
}

/// A `list_items` row as PostgREST or realtime sends it, with `extra` JSON members.
@MainActor private func remoteRow(_ extra: String) throws -> RemoteListItem {
    try JSONDecoder().decode(RemoteListItem.self, from: Data("""
    {"id":"\(UUID().uuidString.lowercased())","list_id":"\(UUID().uuidString.lowercased())","name":"Milk",
     "quantity":1,"unit":"each","category":"dairy","sort_order":0,"is_checked":false,
     "updated_at":"2026-11-07T09:00:00Z"\(extra)}
    """.utf8))
}

// MARK: - Sync (design §2, SYNC_SPEC §9.14)

@MainActor
@Suite struct CrossOutSyncTests {
    private func fields(_ configure: (ListItem) -> Void = { _ in }) -> SyncedItemFields {
        let item = ListItem(name: "Milk", quantity: 1, category: .dairy, sortOrder: 0)
        configure(item)
        return SyncedItemFields(item)
    }

    @Test func crossOutTravelsWithWhoAndWhen() {
        let base = fields()
        let local = fields { $0.setCrossedOut(true, by: "Sam", at: nineAMDate.addingTimeInterval(0.6)) }
        #expect(local.crossedOutAt == nineAM && local.crossedOutBy == "Sam")
        let remote = fields { $0.notes = "semi-skimmed" }

        let merged = remote.merging(localEdits: local, since: base)
        #expect(merged.crossedOutAt == nineAM)
        #expect(merged.crossedOutBy == "Sam")
        #expect(merged.notes == "semi-skimmed")
        #expect(!merged.isChecked)

        // A collaborator's cross-out wins when this device didn't touch the pair,
        // and a local restore survives their rename.
        let theirs = fields { $0.setCrossedOut(true, by: "Olive", at: nineAMDate) }
        #expect(theirs.merging(localEdits: base, since: base).crossedOutBy == "Olive")
        var renamed = local
        renamed.name = "Oat milk"
        let restored = renamed.merging(localEdits: base, since: local)
        #expect(restored.name == "Oat milk" && restored.crossedOutAt == nil && restored.crossedOutBy == nil)
    }

    @Test func crossingOutSendsBothColumnsAndRestoringSendsNulls() {
        let base = fields()
        let crossed = fields { $0.setCrossedOut(true, by: "Sam", at: nineAMDate.addingTimeInterval(0.7)) }
        let patch = crossed.changes(since: base)
        #expect(Set(patch.keys) == ["crossed_out_at", "crossed_out_by"])
        #expect(patch["crossed_out_at"] as? String == "2026-11-07T09:00:00Z")   // whole seconds, UTC Z
        #expect(patch["crossed_out_by"] as? String == "Sam")
        // Re-signed with the same time: the pair still goes together.
        var resigned = crossed
        resigned.crossedOutBy = "Olive"
        #expect(Set(resigned.changes(since: crossed).keys) == ["crossed_out_at", "crossed_out_by"])

        let restore = base.changes(since: crossed)
        #expect(Set(restore.keys) == ["crossed_out_at", "crossed_out_by"])
        #expect(restore["crossed_out_at"] is NSNull)
        #expect(restore["crossed_out_by"] is NSNull)
        // Unsigned (a personal list's backup): the name is an explicit null.
        let unsigned = fields { $0.setCrossedOut(true, by: nil, at: nineAMDate) }
        #expect(unsigned.changes(since: base)["crossed_out_by"] is NSNull)
        #expect(crossed.changes(since: crossed).isEmpty)
        // No server-owned column, ever.
        for key in ["updated_at", "created_at", "version", "last_modified_by", "last_modified_at", "deleted_at"] {
            #expect(patch[key] == nil && restore[key] == nil)
        }
    }

    @Test func crossOutStaysOutOfFullRowsUntilSet() {
        let listID = UUID()
        let item = ListItem(name: "Milk")
        let plain = SyncedItemFields(item).fullBodyFields
        #expect(plain["crossed_out_at"] == nil && plain["crossed_out_by"] == nil)
        #expect(SupabaseRows.item(item, listID: listID, userID: nil)["crossed_out_at"] == nil)

        item.setCrossedOut(true, by: "Sam", at: nineAMDate)
        let row = SupabaseRows.item(item, listID: listID, userID: "user-1")
        #expect(row["crossed_out_at"] as? String == "2026-11-07T09:00:00Z")
        #expect(row["crossed_out_by"] as? String == "Sam")
        #expect(row["updated_at"] == nil && row["deleted_at"] == nil)

        // A personal list never signs a cross-out: its backup row says null.
        let personal = ClearList(name: "Groceries")
        let mine = ListItem(name: "Bread")
        mine.list = personal
        mine.toggleCrossedOut(in: personal, myName: "Xavier", at: nineAMDate)
        let backup = SupabaseRows.item(mine, listID: personal.id, userID: "user-1")
        #expect(backup["crossed_out_at"] as? String == "2026-11-07T09:00:00Z")
        #expect(backup["crossed_out_by"] is NSNull)

        // Restored: out of the full row again (the PATCH sends the nulls).
        item.setCrossedOut(false, by: nil)
        #expect(SupabaseRows.item(item, listID: listID, userID: nil)["crossed_out_at"] == nil)
        #expect(SupabaseRows.item(item, listID: listID, userID: nil)["crossed_out_by"] == nil)
    }

    @Test func remoteRowsReadTheCrossOutAndOlderServersSendNone() throws {
        let local = ListItem(name: "Milk", category: .dairy)
        let crossed = try remoteRow(#","crossed_out_at":"2026-11-07T09:00:00.123456+00:00","crossed_out_by":"Sam""#)
        #expect(crossed.crossedOutBy == "Sam")
        let incoming = SyncedItemFields(crossed, fallback: local)
        #expect(incoming.crossedOutAt == nineAM && incoming.crossedOutBy == "Sam")
        incoming.apply(to: local)
        #expect(local.isCrossedOut && local.crossedOutBy == "Sam")
        #expect(local.crossedOutAt == nineAMDate)

        let cleared = SyncedItemFields(try remoteRow(#","crossed_out_at":null,"crossed_out_by":null"#), fallback: local)
        #expect(cleared.crossedOutAt == nil && cleared.crossedOutBy == nil)
        cleared.apply(to: local)
        #expect(!local.isCrossedOut && local.crossedOutAt == nil && local.crossedOutBy == nil)

        // A server before 20261107130000 has no such keys.
        let older = try remoteRow("")
        #expect(older.crossedOutAt == nil && older.crossedOutBy == nil)
        let fromOlder = SyncedItemFields(older, fallback: local)
        #expect(fromOlder.crossedOutAt == nil && fromOlder.crossedOutBy == nil)
        // Clamped as `checked_at` is.
        let ancient = try remoteRow(#","crossed_out_at":"1900-01-01T00:00:00Z","crossed_out_by":"Sam""#)
        #expect(SyncedItemFields(ancient, fallback: local).crossedOutAt == 0)
    }

    @Test func subSecondCrossOutDifferencesAreNotEdits() {
        let a = fields { $0.setCrossedOut(true, by: "Sam", at: nineAMDate) }
        let b = fields { $0.setCrossedOut(true, by: "Sam", at: nineAMDate.addingTimeInterval(0.4)) }
        #expect(a == b)
        #expect(b.changes(since: a).isEmpty)
        // Applying the server's whole second keeps this device's sub-second instant.
        let item = ListItem(name: "Milk", category: .dairy)
        item.setCrossedOut(true, by: "Sam", at: nineAMDate.addingTimeInterval(0.4))
        a.apply(to: item)
        #expect(item.crossedOutAt == nineAMDate.addingTimeInterval(0.4))
    }

    @Test func checkingACrossedOutItemClearsItInTheSamePatch() {
        let item = ListItem(name: "Milk", category: .dairy)
        item.setCrossedOut(true, by: "Olive", at: nineAMDate)
        let base = SyncedItemFields(item)
        item.toggleChecked(by: "Sam")
        #expect(item.isChecked && item.crossedOutAt == nil && item.crossedOutBy == nil)
        let patch = SyncedItemFields(item).changes(since: base)
        #expect(Set(patch.keys) == ["is_checked", "checked_by", "checked_at", "crossed_out_at", "crossed_out_by"])
        #expect(patch["is_checked"] as? Bool == true)
        #expect(patch["checked_by"] as? String == "Sam")
        #expect(patch["checked_at"] is String)
        #expect(patch["crossed_out_at"] is NSNull && patch["crossed_out_by"] is NSNull)
    }

    /// Design §2.4 rule 3: A ticks while B (this device) crosses out, offline.
    @Test func aTickOnOneDeviceAndACrossOutOnAnotherShowAsCollected() {
        let base = fields()
        let local = fields { $0.setCrossedOut(true, by: "Bea", at: nineAMDate) }
        let remote = fields { $0.isChecked = true; $0.checkedBy = "Al"; $0.checkedAt = nineAMDate.addingTimeInterval(60) }

        // The remote tick wins, so B takes the remote pair too (the trigger cleared
        // it): B sends nothing (`aRemoteTickTakesTheRemoteCrossOutSoNothingIsSent`).
        let merged = remote.merging(localEdits: local, since: base)
        #expect(merged.isChecked && merged.checkedBy == "Al")
        #expect(merged.crossedOutAt == nil && merged.crossedOutBy == nil)
        #expect(merged.changes(since: remote).isEmpty)

        // B's copy shows as collected.
        let list = ClearList(name: "Shared")
        let item = ListItem(name: "Milk", quantity: 1, category: .dairy, sortOrder: 0)
        item.list = list
        list.items = [item]
        merged.apply(to: item)
        #expect(list.collectedItems.map(\.id) == [item.id])
        #expect(!item.isCrossedOut && !item.isOpen)
        #expect(list.uncheckedCount == 0 && list.countedCount == 1 && list.progress == 1)

        // B's cross-out was already on its way when the tick landed: the trigger
        // drops it, and until then B's copy holds both and still shows as
        // collected (a tick wins).
        var both = remote
        both.crossedOutAt = nineAM
        both.crossedOutBy = "Bea"
        both.apply(to: item)
        #expect(list.collectedItems.map(\.id) == [item.id])
        #expect(!item.isCrossedOut && !item.isOpen)
        #expect(list.uncheckedCount == 0 && list.countedCount == 1 && list.progress == 1)

        // B's next pull brings the normalised row and, with nothing unsent, takes it.
        let normalised = remote
        let settled = normalised.merging(localEdits: SyncedItemFields(item), since: both)
        #expect(settled == remote)
        settled.apply(to: item)
        #expect(item.isChecked && item.crossedOutAt == nil && item.crossedOutBy == nil)
    }

    /// M2 review item 4: a cross-out the trigger would drop still restamps the
    /// row's `last_modified_by`, and the "collected" batch then credits the
    /// cross-outer with the other person's tick. So when the remote tick wins,
    /// the merge takes the remote pair and nothing is sent.
    @Test func aRemoteTickTakesTheRemoteCrossOutSoNothingIsSent() throws {
        let base = fields()
        let crossed = fields { $0.setCrossedOut(true, by: "Bea", at: nineAMDate) }
        let ticked = fields { $0.isChecked = true; $0.checkedBy = "Al"; $0.checkedAt = nineAMDate.addingTimeInterval(60) }
        let merged = ticked.merging(localEdits: crossed, since: base)
        #expect(merged == ticked)
        #expect(merged.changes(since: ticked).isEmpty)

        // The same through the offline journal: the entry has nothing left to send.
        let itemID = UUID(), listID = UUID()
        var journal = OfflineItemJournal()
        journal.remember(base, itemID: itemID, listID: listID)
        journal.record(itemID: itemID, listID: listID, fields: crossed, baseline: nil)
        let pendingMerge = journal.merge(remote: ticked, itemID: itemID)
        let pending = try #require(pendingMerge)
        #expect(pending == ticked)
        let entry = try #require(journal.entries[itemID.uuidString])
        #expect(entry.fields.changes(since: try #require(entry.baseline)).isEmpty)

        // Other edits beside the cross-out still survive the tick.
        var renamed = crossed
        renamed.name = "Oat milk"
        let kept = ticked.merging(localEdits: renamed, since: base)
        #expect(kept.name == "Oat milk" && kept.isChecked && kept.crossedOutAt == nil)
        #expect(Set(kept.changes(since: ticked).keys) == ["name"])

        // Without a remote tick, the local cross-out is kept (a remote note merges in).
        let noted = fields { $0.notes = "semi-skimmed" }
        let both = noted.merging(localEdits: crossed, since: base)
        #expect(both.crossedOutAt == nineAM && both.crossedOutBy == "Bea" && both.notes == "semi-skimmed")
        // An item already checked at the base isn't a new tick: a local clear stays.
        var stale = ticked
        stale.crossedOutAt = nineAM
        stale.crossedOutBy = "Olive"
        let cleared = stale.merging(localEdits: ticked, since: stale)
        #expect(cleared.crossedOutAt == nil && cleared.crossedOutBy == nil)

        // A local tick of a crossed-out item still sends both groups (rule 1),
        // even when a remote rename arrives meanwhile.
        let item = ListItem(name: "Milk", quantity: 1, category: .dairy, sortOrder: 0)
        item.setCrossedOut(true, by: "Olive", at: nineAMDate)
        let crossedBase = SyncedItemFields(item)
        item.toggleChecked(by: "Sam")
        var remoteRename = crossedBase
        remoteRename.name = "Oat milk"
        let mine = remoteRename.merging(localEdits: SyncedItemFields(item), since: crossedBase)
        #expect(mine.isChecked && mine.crossedOutAt == nil && mine.crossedOutBy == nil && mine.name == "Oat milk")
        #expect(Set(mine.changes(since: remoteRename).keys)
                == ["is_checked", "checked_by", "checked_at", "crossed_out_at", "crossed_out_by"])
    }

    @Test func offlineCrossOutSurvivesRestartAndMergesARemoteRename() throws {
        let itemID = UUID(), listID = UUID()
        let item = ListItem(id: itemID, name: "Milk", quantity: 1, category: .dairy, sortOrder: 0)
        let base = SyncedItemFields(item)
        var journal = OfflineItemJournal()
        journal.remember(base, itemID: itemID, listID: listID)
        item.setCrossedOut(true, by: "Sam", at: nineAMDate)
        journal.record(itemID: itemID, listID: listID, fields: SyncedItemFields(item), baseline: nil)

        // The app is killed offline and relaunched.
        var restored = try JSONDecoder().decode(OfflineItemJournal.self, from: JSONEncoder().encode(journal))
        let pending = try #require(restored.entries[itemID.uuidString])
        #expect(pending.fields.crossedOutAt == nineAM && pending.fields.crossedOutBy == "Sam")
        #expect(pending.baseline == base)

        // A collaborator renamed it meanwhile.
        var renamed = base
        renamed.name = "Oat milk"
        let pendingMerge = restored.merge(remote: renamed, itemID: itemID)
        let merged = try #require(pendingMerge)
        #expect(merged.name == "Oat milk" && merged.crossedOutAt == nineAM && merged.crossedOutBy == "Sam")
        let entry = try #require(restored.entries[itemID.uuidString])
        let patch = entry.fields.changes(since: try #require(entry.baseline))
        #expect(Set(patch.keys) == ["crossed_out_at", "crossed_out_by"])
        #expect(patch["crossed_out_at"] as? String == "2026-11-07T09:00:00Z")

        restored.acknowledge(itemID: itemID, sent: entry)
        #expect(restored.entries.isEmpty)
        #expect(restored.acknowledged[itemID.uuidString]?.fields == merged)
    }

    @Test func legacyJournalEntriesWithoutCrossOutKeysStillDecode() throws {
        // `SyncedItemFields` as builds before cross-outs wrote it.
        let fields = #"{"name":"Milk","emoji":"","quantity":1,"unit":"each","category":"dairy","isChecked":false,"sortOrder":0,"link":"https://example.com/milk"}"#
        let decoded = try JSONDecoder().decode(SyncedItemFields.self, from: Data(fields.utf8))
        #expect(decoded.crossedOutAt == nil && decoded.crossedOutBy == nil)
        #expect(decoded.link == "https://example.com/milk")

        let itemID = UUID(), listID = UUID(), revision = UUID()
        let json = """
        {"entries":{"\(itemID.uuidString)":{"listID":"\(listID.uuidString)","fields":\(fields),"baseline":\(fields),
         "revision":"\(revision.uuidString)"}},
         "acknowledged":{"\(itemID.uuidString)":{"listID":"\(listID.uuidString)","fields":\(fields)}},"deletions":{}}
        """
        let journal = try JSONDecoder().decode(OfflineItemJournal.self, from: Data(json.utf8))
        let entry = try #require(journal.entries[itemID.uuidString])
        #expect(entry.fields.crossedOutAt == nil && entry.baseline?.crossedOutBy == nil)
        #expect(journal.acknowledged[itemID.uuidString]?.fields.crossedOutAt == nil)
        // Nothing to send for the pair: an old entry's next PATCH never clears a cross-out.
        #expect(entry.fields.changes(since: try #require(entry.baseline)).isEmpty)
        #expect(entry.fields.fullBodyFields["crossed_out_at"] == nil)
    }

    /// A companion or an older build can hand over any Date; every shared save
    /// and personal backup builds `SyncedItemFields` from it.
    @Test func everySyncPathSurvivesAnAbsurdCrossedOutAt() throws {
        for date in [Date.distantFuture, Date(timeIntervalSince1970: 1e300), Date(timeIntervalSince1970: .nan),
                     Date(timeIntervalSinceReferenceDate: .infinity), Date.distantPast] {
            let item = ListItem(name: "Milk")
            item.setCrossedOut(true, by: "Sam", at: date)
            let fields = SyncedItemFields(item)
            // Full-row upserts, field PATCHes and rows encode as ordinary JSON.
            _ = try SupabaseManager.jsonBody(fields.fullBodyFields)
            _ = try SupabaseManager.jsonBody(fields.changes(since: SyncedItemFields(ListItem(name: "Milk"))))
            _ = try SupabaseManager.jsonBody(SupabaseRows.item(item, listID: UUID(), userID: nil))
            if let seconds = fields.crossedOutAt { #expect((0...ServerBounds.latestEpochSecond).contains(seconds)) }
            // Applying server state back replaces an unrepresentable date.
            fields.apply(to: item)
            if let crossedOutAt = item.crossedOutAt { #expect(crossedOutAt.timeIntervalSince1970.isFinite) }
            #expect(SyncedItemFields(item) == fields)
        }
    }

    @Test func crossedOutByIsBoundedToTheServerLimit() {
        let item = ListItem(name: "Milk")
        item.setCrossedOut(true, by: String(repeating: "é", count: 300), at: nineAMDate)
        let fields = SyncedItemFields(item)
        #expect(fields.crossedOutBy?.unicodeScalars.count == ServerBounds.displayNameLength)
        #expect((fields.fullBodyFields["crossed_out_by"] as? String)?.unicodeScalars.count == 200)
        item.fitServerBounds()
        #expect(item.crossedOutBy?.unicodeScalars.count == 200)
        #expect(SyncedItemFields(item) == fields)
        // An emoji is never split.
        item.crossedOutBy = String(repeating: "a", count: 199) + "👍🏽"
        item.fitServerBounds()
        #expect(item.crossedOutBy == String(repeating: "a", count: 199))
    }

    /// M1's `columnGroups` (one POST per key set) is what lets "only once set" columns
    /// ride in bulk upserts; nothing is filled with nulls (design §2.2, D10).
    @Test func bulkItemRowsWithCrossOutGoInTheirOwnColumnGroup() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Party")
        context.insert(list)
        let cups = add("Cups", to: list, in: context)
        let cake = add("Cake", to: list, in: context)
        cake.setCrossedOut(true, by: "Sam", at: nineAMDate)
        let dip = add("Dip", to: list, in: context)
        dip.dueDate = nineAMDate
        let plates = add("Plates", to: list, in: context)
        let candles = add("Candles", to: list, in: context)
        candles.setCrossedOut(true, by: nil, at: nineAMDate)
        let rows = [cups, cake, dip, plates, candles].map { SupabaseRows.item($0, listID: list.id, userID: "user-1") }

        let groups = SupabaseManager.columnGroups(rows)
        #expect(groups.map { $0.map { $0["name"] as? String ?? "" } } == [["Cups", "Plates"], ["Cake", "Candles"], ["Dip"]])
        for group in groups { #expect(Set(group.map { Set($0.keys) }).count == 1) }
        // The plain and due-dated rows gained no cross-out keys (no filled-in nulls).
        #expect(groups[0].allSatisfy { $0["crossed_out_at"] == nil && $0["crossed_out_by"] == nil })
        #expect(groups[2].allSatisfy { $0["crossed_out_at"] == nil && $0["due_at"] as? String == "2026-11-07T09:00:00Z" })
        // Values are kept.
        #expect(groups[1][0]["crossed_out_by"] as? String == "Sam")
        #expect(groups[1][1]["crossed_out_by"] is NSNull)
        #expect(groups[1].allSatisfy { $0["crossed_out_at"] as? String == "2026-11-07T09:00:00Z" })
        // The personal backup's rows are the owner's alone, so every row sends
        // every optional column (null when unset): one group (`SoleWriterRowsTests`).
        let snapshot = SupabaseSyncService.Snapshot(list, userID: "user-1")
        let backup = SupabaseManager.columnGroups(snapshot.items)
        #expect(backup.count == 1 && backup[0].count == 5)
        #expect(snapshot.items.filter { $0["crossed_out_at"] is String }.count == 2)
        #expect(snapshot.items.filter { $0["crossed_out_at"] is NSNull }.count == 3)
    }
}

// MARK: - Model (design §1.1, §5, D5, D9)

@MainActor
@Suite struct CrossOutModelTests {
    @Test func crossingOutKeepsTheItemInPlaceAndUnchecked() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Groceries", listType: .grocery)
        context.insert(list)
        let milk = add("Milk", to: list, in: context, category: .dairy)
        let cheese = add("Cheese", to: list, in: context, category: .dairy)
        let yogurt = add("Yogurt", to: list, in: context, category: .dairy)
        let bread = add("Bread", to: list, in: context, category: .bakery)

        cheese.toggleCrossedOut(in: list, myName: "Sam", at: nineAMDate)
        #expect(cheese.isCrossedOut && !cheese.isChecked && !cheese.isOpen)
        #expect(milk.isOpen && !milk.isCrossedOut)
        // Still in its aisle, in its place, never among the collected items.
        let sections = ListDetailView.sections(of: list.items.filter { !$0.isChecked },
                                               aisleOrder: AisleCategory.defaultOrder, sortOrder: .category)
        let dairy = try #require(sections.first { $0.category == .dairy })
        #expect(dairy.items.map(\.id) == [milk.id, cheese.id, yogurt.id])
        #expect(sections.contains { $0.category == .bakery && $0.items.map(\.id) == [bread.id] })
        #expect(list.collectedItems.isEmpty)
    }

    @Test func crossingOutAgainRestoresIt() {
        let list = ClearList(name: "Groceries")
        list.isSharedRemotely = true
        let item = ListItem(name: "Milk")
        item.list = list
        item.toggleCrossedOut(in: list, myName: "Sam", at: nineAMDate)
        #expect(item.isCrossedOut && item.crossedOutAt == nineAMDate && item.crossedOutBy == "Sam")
        item.toggleCrossedOut(in: list, myName: "Sam")
        #expect(!item.isCrossedOut && item.isOpen)
        #expect(item.crossedOutAt == nil && item.crossedOutBy == nil)
        // Restoring an item that isn't crossed out writes nothing.
        item.clearCrossOut()
        #expect(item.crossedOutAt == nil && item.crossedOutBy == nil)
    }

    @Test func aCollectedItemCantBeCrossedOut() {
        let list = ClearList(name: "Groceries")
        let item = ListItem(name: "Milk")
        item.list = list
        item.toggleChecked()
        item.setCrossedOut(true, by: "Sam", at: nineAMDate)
        #expect(item.crossedOutAt == nil && item.crossedOutBy == nil)
        item.toggleCrossedOut(in: list, myName: "Sam")
        #expect(item.crossedOutAt == nil && item.isChecked)

        // Ticking a crossed-out item collects it and clears the cross-out.
        let bread = ListItem(name: "Bread")
        bread.setCrossedOut(true, by: "Sam", at: nineAMDate)
        bread.toggleChecked(by: "Olive")
        #expect(bread.isChecked && bread.checkedBy == "Olive")
        #expect(bread.crossedOutAt == nil && bread.crossedOutBy == nil && !bread.isCrossedOut)

        // An older build ticked a crossed-out item and left the time: a tick wins,
        // and unticking clears what was left (it never comes back crossed out).
        let eggs = ListItem(name: "Eggs", isChecked: true)
        eggs.crossedOutAt = nineAMDate
        #expect(!eggs.isCrossedOut && !eggs.isOpen)
        eggs.toggleChecked()
        #expect(!eggs.isChecked && eggs.crossedOutAt == nil && eggs.isOpen)
    }

    @Test func sharedListsNameWhoCrossedItOutAndPersonalListsDont() {
        let shared = ClearList(name: "Party")
        shared.isSharedRemotely = true
        let cake = ListItem(name: "Cake")
        cake.list = shared
        cake.toggleCrossedOut(in: shared, myName: "Sam", at: nineAMDate)
        #expect(cake.crossedOutBy == "Sam" && cake.crossedOutAt == nineAMDate)

        let personal = ClearList(name: "Groceries")
        let milk = ListItem(name: "Milk")
        milk.list = personal
        milk.toggleCrossedOut(in: personal, myName: "Sam", at: nineAMDate)
        #expect(milk.isCrossedOut && milk.crossedOutBy == nil)
        #expect(ItemAttribution.crossedOutText(by: milk.crossedOutBy) == nil)
    }

    @Test func theCrossedOutLineNamesWhoCrossedItOut() {
        #expect(ItemAttribution.crossedOutText(by: "Sam") == "Crossed out by Sam")
        #expect(ItemAttribution.crossedOutText(by: "  Sam Lee \n") == "Crossed out by Sam Lee")
        #expect(ItemAttribution.crossedOutText(by: " \n ") == nil)
        #expect(ItemAttribution.crossedOutText(by: "") == nil)
        #expect(ItemAttribution.crossedOutText(by: nil) == nil)
    }

    @Test func resetRestoresItemsCrossedOutBeforeTheReset() {
        let due = nineAMDate
        let list = ClearList(name: "Weekly")
        func item(_ name: String) -> ListItem {
            let item = ListItem(name: name)
            item.list = list
            list.items.append(item)
            return item
        }
        let before = item("Before"), after = item("After"), ticked = item("Ticked")
        before.setCrossedOut(true, by: "Sam", at: due.addingTimeInterval(-3_600))
        after.setCrossedOut(true, by: "Sam", at: due.addingTimeInterval(60))
        ticked.toggleChecked()
        ticked.checkedAt = due.addingTimeInterval(-120)
        ticked.crossedOutAt = due.addingTimeInterval(-60)     // left by an older build

        list.resetForNewCycle(due: due, now: due.addingTimeInterval(120))
        #expect(!before.isCrossedOut && before.crossedOutAt == nil && before.crossedOutBy == nil && before.isOpen)
        #expect(after.isCrossedOut && after.crossedOutBy == "Sam")       // belongs to the new cycle
        #expect(!ticked.isChecked && ticked.crossedOutAt == nil && ticked.isOpen)
        // Running the same reset again (another of the owner's devices) changes nothing.
        list.resetForNewCycle(due: due, now: due.addingTimeInterval(180))
        #expect(after.isCrossedOut && after.crossedOutAt == due.addingTimeInterval(60))
    }

    @Test func copiesNeverCarryACrossOut() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Weekly", listType: .grocery)
        list.isPermanent = true
        context.insert(list)
        let crossed = add("Milk", to: list, in: context)
        crossed.setCrossedOut(true, by: "Sam", at: nineAMDate)
        let bought = add("Bread", to: list, in: context)
        bought.toggleChecked()
        bought.crossedOutAt = nineAMDate                       // left by an older build
        try context.save()

        #expect(ListTemplates.copy(of: crossed).crossedOutAt == nil)
        #expect(ListTemplates.copy(of: crossed).crossedOutBy == nil)
        #expect(ListTemplates.copy(of: bought, keepChecked: true).crossedOutAt == nil)
        let template = ListTemplates.saveAsTemplate(list, in: context)
        #expect(template.items.allSatisfy { $0.crossedOutAt == nil && $0.crossedOutBy == nil })
        let started = ListTemplates.startList(from: template, in: context)
        #expect(started.items.count == 2 && started.items.allSatisfy(\.isOpen))

        // Finish archives what was bought; the crossed-out item stays, still crossed out.
        PermanentListCycle.archiveTripAndClear(list, in: context)
        try context.save()
        let archive = try #require(try context.fetch(FetchDescriptor<ClearList>()).first(where: \.isArchived))
        #expect(archive.items.map(\.name) == ["Bread"])
        #expect(archive.items.allSatisfy { $0.crossedOutAt == nil })
        #expect(list.items.map(\.name) == ["Milk"] && crossed.isCrossedOut)
        // Clear Collected leaves it alone too.
        #expect(CollectedItems.clear(from: list, in: context) == 0)
        #expect(crossed.isCrossedOut)
    }

    @Test func companionCheckOffClearsACrossOut() {
        let list = ClearList(name: "Shared")
        list.isSharedRemotely = true
        list.shareRole = "owner"
        let item = ListItem(name: "Milk")
        item.list = list
        item.toggleCrossedOut(in: list, myName: "Sam", at: nineAMDate)
        func toggle(_ checked: Bool) -> ToggleQueueItem {
            ToggleQueueItem(listID: list.id.uuidString, itemID: item.id.uuidString, targetChecked: checked, requestedAt: .now)
        }
        #expect(ExtensionItemMutation.apply(toggle(true), to: item))
        #expect(item.isChecked && item.crossedOutAt == nil && item.crossedOutBy == nil)
        // An untick also clears one an older build left.
        item.crossedOutAt = nineAMDate
        #expect(ExtensionItemMutation.apply(toggle(false), to: item))
        #expect(!item.isChecked && item.crossedOutAt == nil && item.isOpen)
    }

    @Test func aChipForACrossedOutItemRestoresItInsteadOfBumping() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Groceries", listType: .grocery)
        context.insert(list)
        let milk = add("Milk", to: list, in: context)
        milk.setCrossedOut(true, by: nil, at: nineAMDate)
        let target = try #require(ListDetailView.incrementTarget(named: " milk ", in: list, context: context))
        #expect(target.id == milk.id)
        ListDetailView.bumpOrRestore(target)
        #expect(!milk.isCrossedOut && milk.quantity == 1)
        // Once it's back, another tap adds one more.
        ListDetailView.bumpOrRestore(target)
        #expect(milk.quantity == 2)
        // A collected one is still left alone.
        milk.toggleChecked()
        #expect(ListDetailView.incrementTarget(named: "Milk", in: list, context: context) == nil)
    }

    @Test func crossOutGestureDefaultsToDoubleTap() {
        #expect(CrossOutGesture.defaultsKey == "clearlist.crossOutGesture")
        #expect(CrossOutGesture.from("") == .doubleTap)
        #expect(CrossOutGesture.from("bogus") == .doubleTap)
        #expect(CrossOutGesture.from("DoubleTap") == .doubleTap)
        #expect(CrossOutGesture.from("doubleTap") == .doubleTap)
        #expect(CrossOutGesture.from("longPress") == .longPress)
        #expect(CrossOutGesture.allCases.map(\.rawValue) == ["doubleTap", "longPress"])
        #expect(CrossOutGesture.allCases.map(\.label) == ["Double Tap", "Long-Press Menu"])
    }

    @Test func aSecondTapOnTheSameRowInsideTheWindowIsADoubleTap() async throws {
        let row = UUID(), other = UUID()
        // At the reference date 0.3 s is exact; a 2026 Date's Double can land just under it.
        let first = Date(timeIntervalSinceReferenceDate: 0)
        #expect(RowTapGate.window == 0.3)
        #expect(RowTapGate.isSecondTap(on: row, after: (row, first), at: first.addingTimeInterval(0.299)))
        #expect(RowTapGate.isSecondTap(on: row, after: (row, first), at: first))
        #expect(!RowTapGate.isSecondTap(on: row, after: (row, first), at: first.addingTimeInterval(0.3)))
        #expect(!RowTapGate.isSecondTap(on: row, after: (other, first), at: first.addingTimeInterval(0.1)))
        #expect(!RowTapGate.isSecondTap(on: row, after: nil, at: first))

        // A double tap crosses out and never also opens.
        let gate = RowTapGate()
        var singles = 0, doubles = 0
        let now = Date()
        gate.tap(row, now: now, single: { singles += 1 }, double: { doubles += 1 })
        gate.tap(row, now: now.addingTimeInterval(0.1), single: { singles += 1 }, double: { doubles += 1 })
        #expect(doubles == 1)
        try await Task.sleep(for: .milliseconds(500))
        #expect(singles == 0 && doubles == 1)
    }

    @Test func aTapOnAnotherRowOpensTheWaitingRowAtOnce() async throws {
        let a = UUID(), b = UUID()
        let gate = RowTapGate()
        var opened: [UUID] = []
        let now = Date()
        gate.tap(a, now: now, single: { opened.append(a) }, double: {})
        gate.tap(b, now: now.addingTimeInterval(0.1), single: { opened.append(b) }, double: {})
        #expect(opened == [a], "A's open fires when B is tapped, not dropped")
        // Await B's own wait rather than sleeping past it: a fixed sleep failed under load.
        let waiting = try #require(gate.pendingTask)
        await waiting.value
        #expect(opened == [a, b])
    }
}

@Suite struct RowActivationTests {
    @Test func onlyAnUncheckedEditableRowInDoubleTapModeOpensDirectly() {
        for gesture in CrossOutGesture.allCases {
            for isChecked in [false, true] {
                for isViewer in [false, true] {
                    for isEditing in [false, true] {
                        let expected: RowActivation =
                            gesture == .doubleTap && !isChecked && !isViewer && !isEditing ? .opensDirectly : .buttonDefault
                        #expect(RowActivation.forRow(gesture: gesture, isChecked: isChecked,
                                                     isViewer: isViewer, isEditing: isEditing) == expected)
                    }
                }
            }
        }
        #expect(RowActivation.forRow(gesture: .longPress, isChecked: false, isViewer: false, isEditing: false) == .buttonDefault)
    }
}

// MARK: - Counts (design §7, D3, D4, D7)

@MainActor
@Suite struct CrossOutCountsTests {
    @Test func countsIgnoreCrossedOutItems() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Groceries", listType: .grocery)
        context.insert(list)
        add("Apples", to: list, in: context, price: 1)
        add("Bread", to: list, in: context, checked: true, price: 2)
        add("Cheese", to: list, in: context, price: 4).setCrossedOut(true, by: nil, at: nineAMDate)
        add("Dates", to: list, in: context)
        #expect(list.totalCount == 4)              // templates' "N items": every item
        #expect(list.countedCount == 3)
        #expect(list.uncheckedCount == 2)
        #expect(list.checkedCount == 1)
        #expect(abs(list.progress - 1.0 / 3.0) < 1e-9)
        #expect(list.estimatedTotal == 3)
        #expect(!list.allCollected)
        // Only crossed-out prices: no estimate.
        let party = ClearList(name: "Party")
        context.insert(party)
        add("Cake", to: party, in: context, price: 10).setCrossedOut(true, by: nil, at: nineAMDate)
        #expect(party.estimatedTotal == nil && party.budgetUsageRatio == nil)
    }

    @Test func aListWhoseOnlyOpenItemsAreCrossedOutIsComplete() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Groceries", listType: .grocery)
        context.insert(list)
        add("Apples", to: list, in: context, checked: true)
        add("Bread", to: list, in: context, checked: true)
        let cheese = add("Cheese", to: list, in: context)
        #expect(!list.allCollected && list.progress < 1)
        cheese.setCrossedOut(true, by: nil, at: nineAMDate)
        #expect(list.allCollected)
        #expect(list.progress == 1)
        #expect(list.uncheckedCount == 0)
        // Everything crossed out: nothing to get, but nothing collected either.
        let all = ClearList(name: "Packing")
        context.insert(all)
        add("Hat", to: all, in: context).setCrossedOut(true, by: nil, at: nineAMDate)
        #expect(all.allCollected && all.countedCount == 0 && all.progress == 0)
    }

    @Test func widgetSnapshotsLeaveCrossedOutItemsOut() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Groceries", listType: .grocery)
        context.insert(list)
        let apples = add("Apples", to: list, in: context, price: 1)
        let bread = add("Bread", to: list, in: context, checked: true, price: 2)
        add("Cheese", to: list, in: context, price: 4).setCrossedOut(true, by: nil, at: nineAMDate)
        let snapshots = ContentView.widgetSnapshots(of: [list], accountScope: "alice")
        let snapshot = try #require(snapshots.first)
        #expect(snapshot.items.map(\.id) == [apples.id.uuidString, bread.id.uuidString])
        #expect(snapshot.totalCount == 2 && snapshot.checkedCount == 1 && snapshot.progress == 0.5)
        #expect(snapshot.estimatedSpend == 3)
        #expect(snapshot.accountScope == "alice")
        // Siri and the Watch read the same snapshot.
        #expect(WatchPayload.candidates(snapshots, groceryListID: list.id.uuidString)
            .allSatisfy { $0.allSatisfy { !$0.items.contains { $0.name == "Cheese" } } })
    }

    @Test func shoppingCountsAndLiveActivitySkipCrossedOutItemsButTheListShowsThem() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Groceries", listType: .grocery)
        context.insert(list)
        let milk = add("Milk", to: list, in: context, category: .dairy, checked: true)
        let cheese = add("Cheese", to: list, in: context, category: .dairy)
        cheese.setCrossedOut(true, by: nil, at: nineAMDate)
        let bread = add("Bread", to: list, in: context, category: .bakery)
        let peas = add("Peas", to: list, in: context, category: .frozen)
        peas.setCrossedOut(true, by: nil, at: nineAMDate)

        // The list shows crossed-out rows (dimmed), in their aisles.
        let visible = ShoppingItemOrdering.visibleItems(list.items, recentlyChecked: [])
        #expect(Set(visible.map(\.id)) == [cheese.id, bread.id, peas.id])
        let sections = ShoppingItemOrdering.sections(list.items, recentlyChecked: [], preferred: [.frozen, .dairy, .bakery],
                                                     by: { $0.sortOrder < $1.sortOrder })
        #expect(sections.map(\.category) == [.frozen, .dairy, .bakery])
        // …but the focus skips them,
        let focus = try #require(ShoppingItemOrdering.focus(in: sections))
        #expect(focus.current.id == bread.id && focus.aisle == .bakery && focus.next == nil)
        // and so do the Live Activity's aisles: dairy is done (Milk), frozen isn't one.
        #expect(ShoppingLiveActivity.completedAisles(list.items) == 1)
        bread.toggleChecked()
        #expect(ShoppingLiveActivity.completedAisles(list.items) == 2)
        #expect(ShoppingItemOrdering.focus(in: ShoppingItemOrdering.sections(
            list.items, recentlyChecked: [], preferred: AisleCategory.defaultOrder)) == nil)
        // Shopping's "c of t", its summary and the Live Activity's total.
        #expect(list.checkedCount == 2 && list.countedCount == 2)
        #expect(cheese.isCrossedOut && !milk.isCrossedOut)
        // A combined row is never crossed out.
        #expect(CombinedItem(id: "k", name: "Milk", emoji: "", quantity: 1, unit: "each", category: .dairy,
                             sourceItems: [milk], sourceListNames: ["Groceries"]).isCrossedOut == false)
    }

    @Test func combinedShoppingLeavesCrossedOutItemsOut() throws {
        let (container, context) = try makeContext()
        _ = container
        let weekly = ClearList(name: "Weekly", listType: .grocery)
        let party = ClearList(name: "Party", listType: .grocery)
        context.insert(weekly)
        context.insert(party)
        let weeklyMilk = add("Milk", to: weekly, in: context)
        let eggs = add("Eggs", to: weekly, in: context)
        eggs.setCrossedOut(true, by: nil, at: nineAMDate)
        let partyMilk = add("Milk", to: party, in: context)
        partyMilk.setCrossedOut(true, by: nil, at: nineAMDate)
        add("Cake", to: party, in: context)

        let session = CombinedShoppingSession(lists: [weekly, party])
        #expect(Set(session.allItems.map(\.name)) == ["Milk", "Cake"])
        let milk = try #require(session.allItems.first { $0.name == "Milk" })
        #expect(milk.sourceItems.map(\.id) == [weeklyMilk.id] && milk.quantity == 1)
        #expect(session.totalCount == 2)
        session.checkItem(milk)
        #expect(weeklyMilk.isChecked && partyMilk.isCrossedOut && !partyMilk.isChecked)
        #expect(session.checkedCount == 1 && !session.isComplete)

        // Restored mid-trip: it joins; crossed out mid-trip: it leaves.
        let before = session.membershipFingerprint
        eggs.clearCrossOut()
        #expect(session.membershipFingerprint != before)
        session.refreshMembership()
        #expect(session.allItems.contains { $0.name == "Eggs" })
        let cake = try #require(party.items.first { $0.name == "Cake" })
        cake.setCrossedOut(true, by: nil, at: nineAMDate)
        #expect(!session.allItems.contains { $0.name == "Cake" })
    }

    @Test func assignmentsAndShareOutIgnoreCrossedOutItems() throws {
        let (container, context) = try makeContext()
        _ = container
        let lily = AssignablePerson(name: "Lily", userID: nil, colorHex: "#FF6B6B", isMe: true)
        let list = ClearList(name: "Chores", listType: .todo)
        context.insert(list)
        let dishes = add("Dishes", to: list, in: context)
        let bins = add("Bins", to: list, in: context)
        let lawn = add("Lawn", to: list, in: context)
        let spare = add("Spare", to: list, in: context)
        for job in [dishes, bins, lawn] { job.assign(to: lily) }
        dishes.toggleChecked()
        lawn.setCrossedOut(true, by: nil, at: nineAMDate)
        spare.setCrossedOut(true, by: nil, at: nineAMDate)

        #expect(ListAssignments.openItemsForMe(on: list, myUserID: nil, myHouseholdName: "Lily") == 1)
        #expect(ListAssignments.progress(of: lily.id, in: list.items) == (1, 2))
        #expect(ListAssignments.progress(of: nil, in: list.items) == (0, 0))
        #expect(ListAssignments.progressByKey(list.items)[lily.id].map { [$0.done, $0.total] } == [1, 2])
        bins.toggleChecked()
        #expect(ListAssignments.finished([lily], in: list.items) == [lily.id])
        // Share Out divides only what's still to get.
        bins.toggleChecked()
        #expect(ShareOutSheet.openItems(of: list).map(\.id) == [bins.id])
        spare.clearCrossOut()
        #expect(Set(ShareOutSheet.openItems(of: list).map(\.id)) == [bins.id, spare.id])
    }

    @Test func dueRemindersSkipCrossedOutItems() {
        let list = ClearList(name: "Chores", listType: .todo)
        let item = ListItem(name: "Bins")
        item.dueDate = nineAMDate
        item.list = list
        #expect(NotificationService.remindsHere(item, myUserID: nil))
        item.setCrossedOut(true, by: nil, at: nineAMDate)
        #expect(!NotificationService.remindsHere(item, myUserID: nil))
        item.clearCrossOut()
        #expect(NotificationService.remindsHere(item, myUserID: nil))
    }

    @Test func exportMarksCrossedOutItems() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Groceries", emoji: "🛒", listType: .grocery)
        context.insert(list)
        let milk = ListItem(name: "Milk", emoji: "🥛", quantity: 2, unit: "L", sortOrder: 0)
        let cheese = ListItem(name: "Cheese", emoji: "🧀", sortOrder: 1)
        let bread = ListItem(name: "Bread", emoji: "🍞", sortOrder: 2)
        for item in [milk, cheese, bread] { item.list = list; context.insert(item) }
        cheese.setCrossedOut(true, by: nil, at: nineAMDate)
        bread.toggleChecked()
        let text = SettingsView.exportText(of: [list])
        let lines = text.components(separatedBy: "\n")
        let milkLine = try #require(lines.firstIndex { $0.hasPrefix("☐ 🥛 Milk (") })
        // In place among the items to get (a single "each" shows no amount), then what's collected.
        #expect(lines[milkLine + 1] == "✗ 🧀 Cheese")
        #expect(lines[milkLine + 2] == "☑ 🍞 Bread")
        #expect(!text.contains("☐ 🧀 Cheese"))
        cheese.quantity = 3
        #expect(SettingsView.exportText(of: [list]).contains("✗ 🧀 Cheese (3 each)"))
    }

    @Test func aiExportLeavesCrossedOutItemsOut() throws {
        let (container, context) = try makeContext()
        _ = container
        let list = ClearList(name: "Groceries", listType: .grocery)
        context.insert(list)
        add("Apples", to: list, in: context)
        add("Bread", to: list, in: context, checked: true)
        add("Cheese", to: list, in: context).setCrossedOut(true, by: nil, at: nineAMDate)
        let export = try #require(AIExportService.exported([list]).first)
        #expect(export.totalItems == 2 && export.checkedItems == 1)
        #expect(Set(export.items.map(\.name)) == ["Apples", "Bread"])
    }
}

@Suite struct CrossOutRowFadeTests {
    @Test func aCrossedOutRowFadesToFortyFivePercentOrSeventyUnderIncreasedContrast() {
        #expect(RowFade.opacity(isCrossedOut: false, highContrast: false) == 1)
        #expect(RowFade.opacity(isCrossedOut: false, highContrast: true) == 1)
        #expect(RowFade.opacity(isCrossedOut: true, highContrast: false) == 0.45)
        #expect(RowFade.opacity(isCrossedOut: true, highContrast: true) == 0.7)
    }

    @MainActor @Test func theRowReadsTheFadeFromTheItem() {
        let item = ListItem(name: "Milk")
        #expect(RowFade.opacity(for: item, highContrast: false) == 1)
        item.setCrossedOut(true, by: nil, at: Date())
        #expect(RowFade.opacity(for: item, highContrast: false) == 0.45)
        #expect(RowFade.opacity(for: item, highContrast: true) == 0.7)
    }
}
