//
//  ListGroupsTests.swift
//  ClearlistTests
//
//  List groups, item rules and List Rules (docs/groups/DESIGN.md §5.7; scope 36). The truth tables of the delete and
//  tick rules (D20, D32), the presets, the removal and tick replies, the "Not added" notice, the structure group's
//  five columns, the backup's order, the group role, "Copy to…", and the feed's new actions. No network. Android
//  ports each under the same name (`android/docs/TEST_PORT_MAP.md`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let alex = "00000000-0000-4000-a000-000000000001"
private let sam = "00000000-0000-4000-a000-000000000002"

private func editor(_ id: String = sam) -> ItemActor { ItemActor(role: "editor", isAdmin: false, userID: id) }
private let admin = ItemActor(role: "editor", isAdmin: true, userID: alex)
private let owner = ItemActor(role: "owner", isAdmin: false, userID: alex)   // an owner is an admin
private let viewer = ItemActor(role: "viewer", isAdmin: false, userID: sam)

// MARK: - Presets

@Suite struct ListRulesPresetTests {
    @Test func everydayIsTheDefaults() {
        let rules = ListRules()
        #expect(rules == .everyday && rules.preset == .everyday)
        #expect(rules.membersAdd && rules.membersTick && !rules.tickApproval && rules.membersClear && rules.membersDeleteOwn)
    }

    @Test func choresTurnsApprovalOnAndClearingAndDeletingOff() {
        let chores = ListRules.chores
        #expect(chores.preset == .chores)
        #expect(chores.membersAdd && chores.membersTick && chores.tickApproval && !chores.membersClear && !chores.membersDeleteOwn)
    }

    @Test func anythingElseIsCustom() {
        var rules = ListRules.chores
        rules.membersClear = true
        #expect(rules.preset == .custom)
        #expect(ListRules(membersAdd: false).preset == .custom)
        #expect(ListRules.Preset.custom.rules == nil && ListRules.Preset.choices == [.everyday, .chores])
    }

    @Test func rulesRoundTripThroughTheWire() {
        let wire = ListRules.chores.wire
        #expect(ListRules(wire: wire) == .chores)
        #expect(ListRules(wire: nil) == .everyday)   // a missing key takes its default
    }

    @MainActor @Test func aListReadsItsRulesAndDefaultsWhenUnknown() {
        let list = ClearList(name: "Chores")
        #expect(list.rules == .everyday && !list.isGroup && !list.isGrouped)
        list.rules = .chores
        #expect(list.ruleTickApproval == true && list.ruleMembersClear == false && list.rules.preset == .chores)
    }
}

// MARK: - The delete rule (D20) and the tick rules (D32)

@Suite struct ItemRulesTests {
    private let mine = ItemFacts(addedBy: sam)
    private let theirs = ItemFacts(addedBy: alex)
    private let theirsTicked = ItemFacts(addedBy: alex, isTicked: true)
    private let mineTicked = ItemFacts(addedBy: sam, isTicked: true)

    @Test func anUntickedItemIsDeletedByItsAuthorOrAnAdmin() {
        #expect(ItemRules.canRemove(editor(), .everyday, mine))
        #expect(!ItemRules.canRemove(editor(), .everyday, theirs))
        #expect(ItemRules.canRemove(admin, .everyday, theirs))
        #expect(ItemRules.canRemove(owner, .chores, theirs))
    }

    @Test func membersDeleteOwnTurnedOffLeavesOnlyAdmins() {
        let rules = ListRules(membersDeleteOwn: false)
        #expect(!ItemRules.canRemove(editor(), rules, mine))
        #expect(ItemRules.canRemove(admin, rules, mine))
    }

    @Test func tickedItemsFollowMembersCanClear() {
        #expect(ItemRules.canRemove(editor(), .everyday, theirsTicked))
        #expect(ItemRules.canRemove(editor(), .everyday, mineTicked))
        #expect(!ItemRules.canRemove(editor(), .chores, theirsTicked))
        #expect(!ItemRules.canRemove(editor(), .chores, mineTicked))
        #expect(ItemRules.canRemove(admin, .chores, theirsTicked))
    }

    @Test func aPendingTickCountsAsUnticked() {
        let pending = ItemFacts(addedBy: alex, isTicked: false, isPending: true)
        #expect(!ItemRules.canRemove(editor(), .everyday, pending))
    }

    @Test func aLeaversItemsAreAdminOnlyWhenUnticked() {
        // The leaver's id belongs to nobody present: only admins delete it, anyone clears it ticked (scope 17).
        let leaver = ItemFacts(addedBy: "00000000-0000-4000-a000-0000000000ff")
        #expect(!ItemRules.canRemove(editor(), .everyday, leaver))
        #expect(ItemRules.canRemove(admin, .everyday, leaver))
        #expect(ItemRules.canRemove(editor(), .everyday, ItemFacts(addedBy: leaver.addedBy, isTicked: true)))
    }

    @Test func anUnknownAuthorIsOfferedAndTheServerDecides() {
        #expect(ItemRules.canRemove(editor(), .everyday, ItemFacts(addedBy: nil)))
        #expect(!ItemRules.canRemove(editor(), ListRules(membersDeleteOwn: false), ItemFacts(addedBy: nil)))
    }

    @Test func viewersRemoveNothingAndAddNothing() {
        #expect(!ItemRules.canRemove(viewer, .everyday, mine))
        #expect(!ItemRules.canAdd(viewer, .everyday))
        #expect(!ItemRules.canClearTicked(viewer, .everyday))
        #expect(ItemRules.tick(viewer, .everyday, mine) == .refused)
    }

    @Test func addAndClearFollowTheirSwitchesForMembersOnly() {
        let rules = ListRules(membersAdd: false, membersClear: false)
        #expect(!ItemRules.canAdd(editor(), rules) && ItemRules.canAdd(admin, rules))
        #expect(!ItemRules.canClearTicked(editor(), rules) && ItemRules.canClearTicked(admin, rules))
    }

    @Test func tickTable() {
        // Their own item, someone else's, under each switch (D32).
        #expect(ItemRules.tick(editor(), .everyday, mine) == .allowed)
        #expect(ItemRules.tick(editor(), .everyday, theirs) == .allowed)
        #expect(ItemRules.tick(editor(), .chores, mine) == .pending)
        #expect(ItemRules.tick(editor(), .chores, theirs) == .pending)
        let noTick = ListRules(membersTick: false)
        #expect(ItemRules.tick(editor(), noTick, mine) == .allowed)    // their own item, always
        #expect(ItemRules.tick(editor(), noTick, theirs) == .refused)
        #expect(ItemRules.tick(admin, .chores, theirs) == .allowed)    // admins never wait
    }

    @Test func untickAndCrossOutTable() {
        let noTick = ListRules(membersTick: false)
        #expect(ItemRules.canUntick(editor(), .everyday, theirs))
        #expect(ItemRules.canUntick(editor(), noTick, mine) && !ItemRules.canUntick(editor(), noTick, theirs))
        // Crossing out follows the tick switches, and under approval only admins do it (P1).
        #expect(ItemRules.canCrossOut(editor(), .everyday, theirs))
        #expect(!ItemRules.canCrossOut(editor(), .chores, mine))
        #expect(ItemRules.canCrossOut(admin, .chores, mine))
        #expect(!ItemRules.canCrossOut(editor(), noTick, theirs) && ItemRules.canCrossOut(editor(), noTick, mine))
        #expect(ItemRules.canRestoreCrossOut(editor(), .everyday, theirs))
    }

    @Test func historyRestoreIsTheAuthorsAndTheAdmins() {
        #expect(ItemRules.canRestoreHistory(editor(), addedBy: sam))
        #expect(!ItemRules.canRestoreHistory(editor(), addedBy: alex))
        #expect(ItemRules.canRestoreHistory(admin, addedBy: sam))
    }

    @Test func theFootnoteNamesWhatIsRefused() {
        #expect(ItemRules.footnote(editor(), .everyday) == nil)
        #expect(ItemRules.footnote(editor(), ListRules(membersAdd: false)) == ItemRules.addRefusal)
        #expect(ItemRules.footnote(editor(), .chores) == ItemRules.clearRefusal)
        #expect(ItemRules.footnote(editor(), ListRules(membersDeleteOwn: false)) == ItemRules.deleteRefusal)
        #expect(ItemRules.footnote(admin, .chores) == nil)
    }
}

// MARK: - Replies

@Suite struct RuleReplyTests {
    @Test func aLiveRowMeansTheRemovalWasRefused() {
        let refused = Data(#"[{"id":"a","deleted_at":null}]"#.utf8)
        #expect(SupabaseManager.softDeleteOutcome(of: refused) == .refused)
    }

    @Test func aRowWithADeletedAtMeansItWasRemoved() {
        #expect(SupabaseManager.softDeleteOutcome(of: Data(#"[{"id":"a","deleted_at":"2026-12-18T10:00:00Z"}]"#.utf8)) == .deleted)
        // An older server's reply, or a stand-in, has no key: the removal happened.
        #expect(SupabaseManager.softDeleteOutcome(of: Data(#"[{"id":"a"}]"#.utf8)) == .deleted)
        #expect(SupabaseManager.softDeleteOutcome(of: Data("[]".utf8)) == .noRow)
    }

    @Test func aTickIsPendingRefusedOrAsSent() {
        #expect(TickReply.classify(sentChecked: true, storedChecked: false, pendingBy: sam, me: sam.uppercased()) == .pending)
        #expect(TickReply.classify(sentChecked: true, storedChecked: false, pendingBy: nil, me: sam) == .refused)
        #expect(TickReply.classify(sentChecked: false, storedChecked: true, pendingBy: nil, me: sam) == .refused)
        #expect(TickReply.classify(sentChecked: true, storedChecked: true, pendingBy: nil, me: sam) == .matches)
        #expect(TickReply.classify(sentChecked: false, storedChecked: false, pendingBy: nil, me: sam) == .matches)
    }

    @Test func aRefusedAddIsAnnouncedToItsAuthorOnce() {
        let now = Date()
        #expect(NotAddedNotice.applies(kind: "not_added", addedBy: sam, me: sam, removedAt: now.addingTimeInterval(-10), now: now))
        #expect(!NotAddedNotice.applies(kind: "not_added", addedBy: alex, me: sam, removedAt: now, now: now))
        #expect(!NotAddedNotice.applies(kind: "removed", addedBy: sam, me: sam, removedAt: now, now: now))
        #expect(!NotAddedNotice.applies(kind: "not_added", addedBy: sam, me: sam, removedAt: now.addingTimeInterval(-3_600), now: now))
    }

    @Test func theRulesReplyAndTheRefusalsAreRead() {
        let reply = GroupWire.rulesReply(Data(#"{"listId":"x","rules":{"membersAdd":true,"membersTick":true,"tickApproval":true,"membersClear":false,"membersDeleteOwn":false},"followGroup":false,"inGroup":true,"rev":3,"preset":"chores"}"#.utf8))
        #expect(reply?.rules == .chores && reply?.rev == 3 && reply?.inGroup == true)
        func refusal(_ status: Int, _ body: String) -> GroupWire.Refusal { GroupWire.refusal(status: status, data: Data(body.utf8)) }
        #expect(refusal(404, #"{"code":"PGRST202"}"#) == .unavailable)
        #expect(refusal(403, #"{"code":"42501","hint":"owner_only"}"#) == .ownerOnly)
        #expect(refusal(403, #"{"code":"42501","hint":"not_admin"}"#) == .notAdmin)
        #expect(refusal(400, #"{"code":"23514","message":"clearlist_tree: x","hint":"has_bills"}"#) == .structure("has_bills"))
        #expect(refusal(400, #"{"code":"23514","message":"clearlist_rules: x"}"#) == .rules)
    }

    @Test func historyEntriesSayWhoAndWhen() throws {
        let data = Data(#"""
        {"listId":"l","entries":[{"id":"A1","name":"Bread","emoji":"🍞","addedBy":"Alex","addedById":"X","checkedBy":"Sam","checkedAt":"2026-12-02T10:00:00Z","removedBy":"Sam","removedAt":"2026-12-03T10:00:00Z","kind":"cleared","canRestore":true}],"cursor":null,"canEmpty":true}
        """#.utf8)
        let reply = try #require(GroupWire.historyReply(data))
        let entry = try #require(reply.entries.first)
        #expect(reply.canEmpty && reply.restorable.contains("a1") && entry.kind == "cleared")
        #expect(entry.detail().hasPrefix("Added by Alex · Ticked by Sam, "))
        #expect(entry.detail().contains("Cleared by Sam, "))
    }

    @Test func restoreAndReviewBodiesAreBounded() {
        let ids = (0..<600).map { _ in UUID() }
        #expect((GroupWire.reviewBody(list: UUID(), items: ids, action: .confirm)["p_items"] as? [String])?.count == 500)
        #expect((GroupWire.restoreBody(list: UUID(), items: ids)["p_items"] as? [String])?.count == 100)
        #expect(GroupWire.reviewBody(list: UUID(), items: [], action: .withdraw)["p_action"] as? String == "withdraw")
        #expect(GroupWire.followGroupBody(list: UUID())["p_follow_group"] as? Bool == true)
    }
}

// MARK: - Groups

@MainActor
@Suite struct GroupModelTests {
    private func context() throws -> ModelContext {
        ModelContext(try ModelContainer(for: ClearList.self,
                                        configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)))
    }

    @Test func aGroupIsALayoutAtTheTopLevel() {
        let group = ClearList(name: "Birthday")
        group.layout = GroupLayout.group
        #expect(group.isGroup && !group.isGrouped && !group.isTripNode)
        group.parentListID = UUID()
        #expect(!group.isGroup)
        let list = ClearList(name: "Shop")
        list.groupID = group.id
        #expect(list.isGrouped && !list.isGroup && list.followsGroupRules)
        list.rulesFollowGroup = false
        #expect(!list.followsGroupRules)
    }

    @Test func onlyTopLevelPlainListsMoveIn() {
        let plain = ClearList(name: "Plain")
        #expect(GroupTree.canMoveIn(plain))
        let trip = ClearList(name: "Trip"); trip.layout = TripLayout.itinerary
        let stop = ClearList(name: "Stop"); stop.parentListID = UUID()
        let group = ClearList(name: "Group"); group.layout = GroupLayout.group
        let grouped = ClearList(name: "Grouped"); grouped.groupID = UUID()
        let archived = ClearList(name: "Old", isArchived: true)
        for list in [trip, stop, group, grouped, archived] { #expect(!GroupTree.canMoveIn(list)) }
        #expect(!GroupTree.canMoveIn(plain, intoSharedGroup: true, hasBills: true))
        #expect(GroupTree.canMoveIn(plain, intoSharedGroup: false, hasBills: true))
    }

    @Test func movingInStartsFollowingAndMovingOutKeepsTheRules() throws {
        let context = try context()
        let group = GroupEdits.create(name: "Event", accentHex: "#007AFF", in: context)
        group.rules = .chores
        let list = ClearList(name: "Shop")
        list.rules = ListRules(membersAdd: false)
        context.insert(list)
        GroupEdits.addPersonal([list], to: group)
        #expect(list.groupID == group.id && list.followsGroupRules && list.rules == .chores)
        // Moving out keeps the effective rules as the list's own (D31).
        list.groupID = nil
        #expect(list.rules == .chores && !list.isGrouped)
    }

    @Test func aGroupsListsAreSortedAndLive() throws {
        let context = try context()
        let group = GroupEdits.create(name: "Event", accentHex: "#007AFF", in: context)
        let b = ClearList(name: "banana"), a = ClearList(name: "Apple"), other = ClearList(name: "Other")
        for list in [b, a, other] { context.insert(list) }
        GroupEdits.addPersonal([b, a], to: group)
        #expect(GroupTree.lists(in: group.id, from: [group, b, a, other]).map(\.name) == ["Apple", "banana"])
        #expect(GroupTree.groups(in: [group, a]).count == 1)
    }

    @Test func deletingAGroupKeepsOrDeletesItsLists() throws {
        let context = try context()
        let group = GroupEdits.create(name: "Event", accentHex: "#007AFF", in: context)
        let list = ClearList(name: "Shop")
        context.insert(list)
        GroupEdits.addPersonal([list], to: group)
        try context.save()
        let all = try context.fetch(FetchDescriptor<ClearList>())
        GroupEdits.delete(group, deletingLists: false, among: all, in: context) { _ in }
        try context.save()
        let left = try context.fetch(FetchDescriptor<ClearList>())
        #expect(left.map(\.name) == ["Shop"] && left.first?.groupID == nil)

        let again = GroupEdits.create(name: "Two", accentHex: "#007AFF", in: context)
        let mine = ClearList(name: "Mine")
        context.insert(mine)
        GroupEdits.addPersonal([mine], to: again)
        let both = try context.fetch(FetchDescriptor<ClearList>())
        GroupEdits.delete(again, deletingLists: true, among: both, in: context) { _ in }
        try context.save()
        #expect(try context.fetch(FetchDescriptor<ClearList>()).map(\.name) == ["Shop"])
    }

    @Test func aRolesHigherOfTheTwoWins() {
        #expect(GroupRoles.higher("viewer", "editor") == "editor")
        #expect(GroupRoles.higher("editor", "viewer") == "editor")
        #expect(GroupRoles.higher("owner", "editor") == "owner")
        #expect(GroupRoles.higher(nil, "viewer") == "viewer")
        #expect(GroupRoles.higher(nil, nil) == nil)
    }

    @Test func movingBecomesCopyingWhereRemovalIsRefused() {
        #expect(ItemMove.stopTitle(asCopy: false) == "Move to Stop" && ItemMove.stopTitle(asCopy: true) == "Copy to Stop")
        #expect(ItemMove.verb(asCopy: true) == "Copy")
    }

    @Test func theMoveNoticesSaySoWithoutPromises() {
        #expect(GroupTree.moveInNotice(groupName: "Event", isShared: false, ownerName: nil, mineToGive: false) == nil)
        #expect(GroupTree.moveInNotice(groupName: "Event", isShared: true, ownerName: nil, mineToGive: false)
                == "Everyone in Event will be able to see and edit this list.")
        #expect(GroupTree.moveInNotice(groupName: "Event", isShared: true, ownerName: "Alex", mineToGive: true)?
            .hasSuffix("Alex will own this list. You'll still be able to edit it.") == true)
        #expect(GroupTree.moveOutNotice(groupName: "Event") == "People who are only in Event will lose access.")
    }
}

// MARK: - Sync wire

@MainActor
@Suite struct GroupSyncWireTests {
    private func listRow(_ extra: String = "") throws -> RemoteList {
        try JSONDecoder().decode(RemoteList.self, from: Data("""
        {"id":"\(UUID().uuidString.lowercased())","user_id":"\(alex)","name":"Shop","emoji":"🛒","list_type":"grocery",
         "accent_color_hex":"#34C759","budget":null,"deleted_at":null,"updated_at":"2026-12-18T09:00:00Z"\(extra)}
        """.utf8))
    }

    @Test func theStructureGroupHasFiveColumnsAndGroupIDTravelsInIt() {
        #expect(SyncedListMetadata.structureColumnNames == ["layout", "parent_list_id", "root_list_id", "sort_order_in_parent", "group_id"])
        let group = UUID()
        let list = ClearList(name: "Shop")
        #expect(!SyncedListMetadata(list).hasStructure && SyncedListMetadata(list).structureFields.isEmpty)
        list.groupID = group
        let meta = SyncedListMetadata(list)
        #expect(meta.hasStructure && meta.groupID == group.uuidString.lowercased())
        // Once any is set all five go, null when unset (the contract's "all five go once any is set").
        #expect(Set(meta.structureFields.keys) == SyncedListMetadata.structureColumnNames)
        #expect(meta.structureFields["group_id"] as? String == group.uuidString.lowercased())
        #expect(meta.structureFields["layout"] is NSNull)
        // A change of group alone is a structure change, and it applies back.
        var other = meta
        other.groupID = nil
        #expect(!meta.hasSameStructure(as: other))
        let target = ClearList(name: "Copy")
        meta.apply(to: target)
        #expect(target.groupID == group)
    }

    @Test func aRemoteRowCarriesTheGroupAndTheRules() throws {
        let group = UUID()
        let row = try listRow(#","group_id":"\#(group.uuidString.lowercased())","rule_members_add":false,"rule_members_tick":true,"rule_tick_approval":true,"rule_members_clear":false,"rule_members_delete_own":false,"rules_follow_group":false,"rules_rev":4"#)
        let list = ClearList(name: "Shop")
        SyncedListMetadata(row).apply(to: list)
        list.takeRules(from: row)
        #expect(list.groupID == group && list.rulesFollowGroup == false && list.rulesRev == 4)
        #expect(list.rules == ListRules(membersAdd: false, membersTick: true, tickApproval: true, membersClear: false, membersDeleteOwn: false))
        // A server before the migrations sends none: the list is left as it was.
        let older = try listRow()
        list.takeRules(from: older)
        #expect(list.rulesRev == 4 && list.rules.tickApproval)
    }

    @Test func aRemoteItemCarriesWhoAddedWhoTickedAndTheWaitingTick() throws {
        func item(_ extra: String) throws -> RemoteListItem {
            try JSONDecoder().decode(RemoteListItem.self, from: Data("""
            {"id":"\(UUID().uuidString.lowercased())","list_id":"\(UUID().uuidString.lowercased())","name":"Milk","quantity":1,
             "unit":"each","category":"dairy","sort_order":0,"updated_at":"2026-12-18T09:00:00Z"\(extra)}
            """.utf8))
        }
        let pending = ListItem(name: "Milk")
        ItemAttribution.receiveRuleFields(try item(#","is_checked":false,"user_id":"\#(alex.uppercased())","tick_pending_by":"\#(sam)","tick_pending_at":"2026-12-18T09:30:00Z","tick_pending_name":"Sam""#), into: pending)
        #expect(pending.addedByUserID == alex && pending.isTickPending && pending.tickPendingName == "Sam" && !pending.isChecked)
        #expect(pending.ruleFacts == ItemFacts(addedBy: alex, isTicked: false, isPending: true))
        let ticked = ListItem(name: "Milk")
        ItemAttribution.receiveRuleFields(try item(#","is_checked":true,"user_id":"\#(alex)","checked_by_id":"\#(sam)""#), into: ticked)
        #expect(ticked.checkedByUserID == sam && !ticked.isTickPending)
        // An older server sends none of them: nothing changes.
        let before = ListItem(name: "Milk"); before.addedByUserID = alex
        ItemAttribution.receiveRuleFields(try item(#","is_checked":false"#), into: before)
        #expect(before.addedByUserID == alex)
    }

    @Test func aGroupSortsBeforeItsListsInABackupBatch() {
        let group = UUID().uuidString.lowercased(), list = UUID().uuidString.lowercased()
        let rows: [[String: Any]] = [["id": list, "group_id": group, "name": "Shop"], ["id": group, "name": "Event", "layout": "group"]]
        let batches = SupabaseManager.listBatches(rows)
        #expect(batches.flatMap { $0 }.map { $0["id"] as? String } == [group, list])
        // The two rows go in separate POSTs, the group first.
        #expect(batches.count == 2 && batches[0].first?["id"] as? String == group)
    }

    @Test func theBackupSendsAGroupRootWithItsLists() throws {
        let scope = "acct"
        let group = ClearList(name: "Event"); group.layout = GroupLayout.group; group.backupAccountScope = scope
        let list = ClearList(name: "Shop"); list.groupID = group.id; list.backupAccountScope = scope
        let plain = ClearList(name: "Plain"); plain.backupAccountScope = scope
        let archivedGroup = ClearList(name: "Old event", isArchived: true); archivedGroup.layout = GroupLayout.group
        archivedGroup.backupAccountScope = scope
        let inArchived = ClearList(name: "Kept"); inArchived.groupID = archivedGroup.id; inArchived.backupAccountScope = scope
        let selected = SupabaseSyncService.backedUp([plain, list, group, inArchived, archivedGroup], scope: scope)
        // An archived group still goes while one of its lists does; plain archived lists don't.
        #expect(Set(selected.map(\.id)) == [plain.id, list.id, group.id, inArchived.id, archivedGroup.id])
        let row = SupabaseRows.list(list, userID: alex, soleWriter: true, backup: true)
        #expect(row["group_id"] as? String == group.id.uuidString.lowercased() && row["layout"] is NSNull)
    }

    @Test func theFeedReadsTheNewActionsAndStillDropsUnknownOnes() async {
        let engine = await SharedListSyncEngine.shared
        func row(_ action: String, count: Int? = nil) -> ListActivityRow {
            ListActivityRow(id: "1", userId: alex, userName: "Sam", action: action, itemName: "Bread", itemEmoji: "🍞",
                            createdAt: "2026-12-18T09:00:00Z", targetName: nil, itemCount: count)
        }
        let cleared = await MainActor.run { engine.activityEntry(from: row("cleared", count: 6))?.description }
        #expect(cleared == "cleared 6 ticked items")
        let texts = await MainActor.run {
            ["restored", "rules_changed", "tick_confirmed", "tick_rejected", "history_emptied", "deleted"].map { engine.activityEntry(from: row($0, count: 2))?.description }
        }
        #expect(texts == ["restored 🍞 Bread", "changed the list rules", "approved 2 ticks", "rejected 2 ticks", "emptied the history", "removed 🍞 Bread"])
        let unknown = await MainActor.run { engine.activityEntry(from: row("from_the_future")) }
        #expect(unknown == nil)
    }

    @Test func theBulkClearMessageCounts() {
        #expect(ListDetailView.clearedMessage(6) == "Cleared 6 ticked items")
        #expect(ListDetailView.clearedMessage(1) == "Cleared 1 ticked item")
    }
}
