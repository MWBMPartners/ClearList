//
//  GroupsClientRegressionTests.swift
//  ClearlistTests
//
//  The client side of docs/groups/DESIGN.md §6.3 ("Old-app compatibility"), for the iOS code as it is now, and the
//  pieces GI-02 closed (pending ticks shown at once, the group's channel, the Archive under a group, the widget glyph,
//  the group invite link). A refused removal, a held or dropped tick and a refused add (a `not_added` tombstone) each
//  end, after one pull, with the server's state locally and an empty queue, and nothing is sent twice (no loop). A real
//  `SharedListSyncEngine` on TB2's `TreeDevice`; the server's answers are the ones the backend gives (§4 §5.7, §5.3).
//  No network.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

@MainActor
@Suite(.serialized) final class GroupsClientRegressionTests {
    private let device: TreeDevice
    private nonisolated let scope: String
    private static let ownerID = "00000000-0000-0000-0000-0000000000a1"

    /// What the server does with the writes of the items it holds back.
    private var keepsRemovals = false
    /// The tick reply to give: nil lets the stand-in server apply the PATCH as sent.
    private var tickReply: [String: Any]?

    init() throws {
        device = try TreeDevice()
        scope = device.scope
        let earlier = device.server.intercept
        device.server.intercept = { [unowned self] request in
            if let answer = self.answer(request) { return answer }
            return try await earlier?(request)
        }
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    // MARK: Helpers

    private func reply(_ status: Int, _ json: Any) -> (Data, URLResponse) {
        (try! JSONSerialization.data(withJSONObject: json),
         HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
    }

    /// The backend's answers, as §4 says: a removal the rules forbid comes back with `deleted_at` null; a tick the
    /// rules hold or drop comes back as stored.
    private func answer(_ request: URLRequest) -> (Data, URLResponse)? {
        guard let url = request.url, url.path == "/rest/v1/list_items", request.httpMethod == "PATCH",
              let id = url.query?.split(separator: "&").first(where: { $0.hasPrefix("id=eq.") }).map({ String($0.dropFirst(6)).lowercased() }),
              let fields = request.httpBody.flatMap({ try? JSONSerialization.jsonObject(with: $0) }) as? [String: Any]
        else { return nil }
        if keepsRemovals, Array(fields.keys) == ["deleted_at"] {
            return reply(200, [["id": id, "deleted_at": NSNull()]])
        }
        if let tickReply, fields.keys.contains("is_checked") {
            var row = tickReply
            row["id"] = id
            return reply(200, [row])
        }
        return nil
    }

    private func groceries(role: String = "editor") -> (list: ClearList, milk: ListItem) {
        let list = device.sharedList("Groceries", role: role, owner: Self.ownerID)
        let milk = device.plan("Milk", in: list)
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, owner: Self.ownerID, layout: nil)
        device.server.members[lower(list.id)] = [device.membership("m-me", user: scope, role: role, of: list.id)]
        device.server.putItem(milk.id, name: "Milk", in: list.id, by: Self.ownerID)
        return (list, milk)
    }

    private func key(_ name: String) -> String { "clearlist.coopQueue.\(scope).\(name)" }

    private func storedDeletes() -> Int {
        let data = UserDefaults.standard.data(forKey: key("deletes")) ?? Data("[]".utf8)
        return ((try? JSONSerialization.jsonObject(with: data)) as? [Any])?.count ?? 0
    }

    private func itemWrites() -> [String] { device.server.log.filter { !$0.hasPrefix("GET") && $0.contains("/list_items") } }

    private func settle(_ engine: SharedListSyncEngine? = nil) async {
        await (engine ?? device.engine).settle()
        await withCheckedContinuation { done in DispatchQueue.main.async { done.resume() } }
    }

    // MARK: A refused removal

    /// The server keeps the item and says so (`deleted_at` null): the tombstone is dropped, the row comes back at the
    /// pull, the person is told once, and a later pass sends nothing more.
    @Test func aRefusedRemovalComesBackAndLeavesNothingQueued() async throws {
        let (list, milk) = groceries()
        try await device.start()
        let milkID = milk.id, listID = list.id
        device.engine.subscribe(to: list)
        await settle()
        keepsRemovals = true
        device.server.clearLog()

        device.engine.itemWillBeDeleted(milk)
        list.removeItem(milk)
        device.context.delete(milk)
        try device.context.save()
        await settle()

        #expect(device.item(milkID) != nil, "The server's row is back")
        #expect(storedDeletes() == 0)
        #expect(device.engine.itemNotice?.text == ItemRules.deleteRefusal)
        let sent = itemWrites().filter { $0.hasPrefix("PATCH") }.count
        #expect(sent == 1)

        let relaunched = device.relaunch()
        await settle(relaunched)
        #expect(itemWrites().filter { $0.hasPrefix("PATCH") }.count == sent, "Nothing is sent again")
        #expect(device.item(milkID) != nil && storedDeletes() == 0)
    }

    // MARK: A tick the server drops or holds

    /// A dropped tick snaps back to what the server stored, tells the person, and isn't sent again.
    @Test func aDroppedTickSnapsBackWithoutALoop() async throws {
        let (list, milk) = groceries()
        try await device.start()
        let milkID = milk.id
        device.engine.subscribe(to: list)
        await settle()
        tickReply = ["is_checked": false]   // refused: the old values are kept
        device.server.clearLog()

        milk.toggleChecked(by: "Me")
        device.engine.itemToggled(milk, in: list)
        await settle()

        let stored = try #require(device.item(milkID))
        #expect(!stored.isChecked && !stored.isTickPending && stored.tickAsked == nil)
        #expect(device.engine.itemNotice?.text == ItemRules.tickRefusal)
        let sent = itemWrites().filter { $0.hasPrefix("PATCH") }.count
        #expect(sent == 1)
        await settle(device.relaunch())
        #expect(itemWrites().filter { $0.hasPrefix("PATCH") }.count == sent, "Nothing is sent again")
    }

    /// Under approval the row waits at once: unticked, signed by this person, the tick still to be sent. The server
    /// answers pending, which is what the row already says, and the ask is spent.
    @Test func aTickUnderApprovalWaitsAtOnceAndTheServerAgrees() async throws {
        let (list, milk) = groceries()
        try await device.start()
        let milkID = milk.id
        device.engine.subscribe(to: list)
        await settle()
        tickReply = ["is_checked": false, "tick_pending_by": scope, "tick_pending_at": "2026-12-18T10:00:00.000000+00:00",
                     "tick_pending_name": "Me"]
        device.server.clearLog()

        milk.askTick(userID: scope, name: "Me")
        #expect(milk.isTickPending && !milk.isChecked && milk.tickAsked == true, "Shown as waiting before anything is sent")
        device.engine.itemTickAsked(milk, in: list)
        await settle()

        let patches = device.server.writes.filter { $0.method == "PATCH" && $0.path.hasSuffix("/list_items") }
        let body = try #require(patches.first?.body as? [String: Any])
        #expect(body["is_checked"] as? Bool == true, "The tick goes up as a tick")
        let stored = try #require(device.item(milkID))
        #expect(stored.isTickPending && !stored.isChecked && stored.tickAsked == nil)
        #expect(stored.tickPendingBy == scope)
    }

    /// Offline the tick stays waiting, and goes up with the next pass, once.
    @Test func aWaitingTickSurvivesBeingOfflineAndIsSentOnce() async throws {
        let (list, milk) = groceries()
        try await device.start()
        let milkID = milk.id
        device.engine.subscribe(to: list)
        await settle()
        tickReply = ["is_checked": false, "tick_pending_by": scope, "tick_pending_at": "2026-12-18T10:00:00.000000+00:00",
                     "tick_pending_name": "Me"]
        device.server.offline = true

        milk.askTick(userID: scope, name: "Me")
        device.engine.itemTickAsked(milk, in: list)
        await settle()
        let waiting = try #require(device.item(milkID))
        #expect(waiting.isTickPending && !waiting.isChecked && waiting.tickAsked == true, "Still waiting, still shown so")

        device.server.offline = false
        device.server.clearLog()
        await settle(device.relaunch())
        let sent = itemWrites().filter { $0.hasPrefix("PATCH") }.count
        #expect(sent == 1)
        let after = try #require(device.item(milkID))
        #expect(after.isTickPending && after.tickAsked == nil)
    }

    /// A waiting tick the server hasn't heard of is taken back on the device alone.
    @Test func aWaitingTickNotYetSentIsWithdrawnLocally() {
        let item = ListItem(name: "Milk")
        item.askTick(userID: "u1", name: "Me")
        item.cancelAskedTick()
        #expect(!item.isTickPending && !item.isChecked && item.tickAsked == nil && item.checkedBy == nil && item.checkedAt == nil)
    }

    /// A pull while the tick is still to be sent doesn't un-wait it, and a merge doesn't tick it.
    @Test func aPullDoesNotUndoAWaitingTick() {
        let item = ListItem(name: "Milk")
        item.askTick(userID: "u1", name: "Me")
        let fields = SyncedItemFields(item)
        #expect(fields.isChecked, "The tick is sent as a tick")
        var asTheServerHasIt = fields
        asTheServerHasIt.isChecked = true
        asTheServerHasIt.apply(to: item)
        #expect(!item.isChecked, "Shown as waiting until the server answers")
    }

    // MARK: A refused add

    /// A refused add is stored as a `not_added` tombstone. The pull removes the row here, says so once, and nothing
    /// is left to send.
    @Test func aRefusedAddEndsAsATombstoneWithTheNotice() async throws {
        let (list, _) = groceries()
        try await device.start()
        device.engine.subscribe(to: list)
        await settle()
        let beer = device.plan("Beer", in: list)
        let beerID = beer.id
        let tombstone: [String: Any] = [
            "id": lower(beerID), "list_id": lower(list.id), "name": "Beer", "quantity": 1, "unit": "each", "category": "other",
            "is_checked": false, "sort_order": 0, "user_id": scope, "last_modified_by": scope,
            "deleted_at": "2026-12-18T10:00:01.000000+00:00", "removed_at": ISO8601DateFormatter().string(from: Date()),
            "removed_by": scope, "removed_kind": "not_added", "updated_at": "2026-12-18T10:00:01.000000+00:00",
            "created_at": "2026-12-18T10:00:00.000000+00:00",
        ]
        let earlier = device.server.intercept
        device.server.intercept = { [unowned self] request in
            if request.httpMethod == "POST", request.url?.path == "/rest/v1/list_items" {
                device.server.items[lower(list.id), default: []].removeAll { ($0["id"] as? String) == lower(beerID) }
                device.server.items[lower(list.id), default: []].append(tombstone)
                return self.reply(201, [[String: Any]]())
            }
            return try await earlier?(request)
        }
        device.server.clearLog()

        device.engine.pushItem(beer, listID: list.id)
        await settle()
        let relaunched = device.relaunch()
        await settle(relaunched)

        #expect(device.item(beerID) == nil, "The refused add is gone here too")
        // The relaunched engine is the one whose pull sees the tombstone (the old one was let go), so it says so.
        #expect(relaunched.itemNotice?.text == NotAddedNotice.text)
        #expect(itemWrites().filter { $0.hasPrefix("POST") }.count == 1, "It isn't sent again")
    }

    // MARK: Group channel

    /// A list added to a shared group appears at once, from the group's own channel.
    @Test func aListAddedToASharedGroupAppearsLive() async throws {
        let group = device.sharedList("Holiday", role: "editor", owner: Self.ownerID)
        group.layout = GroupLayout.group
        device.server.put(group.id, name: "Holiday", parent: nil, root: nil, owner: Self.ownerID, layout: GroupLayout.group)
        device.server.members[lower(group.id)] = [device.membership("m-me", user: scope, role: "editor", of: group.id)]
        try await device.start()
        device.engine.subscribe(to: group)
        await settle()

        let newID = UUID()
        device.server.put(newID, name: "Packing", parent: nil, root: nil, owner: Self.ownerID, layout: nil)
        var row = try #require(device.server.row(newID))
        row["group_id"] = lower(group.id)
        row["deleted_at"] = NSNull()
        device.server.lists[lower(newID)] = row
        // Held only through the group: the server has no membership row of this account on the list itself.
        device.server.members[lower(newID)] = []
        device.receive("grocery_lists", .insert, record: row, on: group.id)
        await settle()

        let added = try #require(device.list(newID))
        #expect(added.isSharedRemotely && added.shareRole == "editor", "The group's role reaches the list")
        #expect(device.engine.boundBindings(group.id) == GroupTree.channelBindings(groupID: group.id))
    }

    // MARK: Pure parts

    @Test func theGroupChannelBindsTheFourTablesOfSection523() {
        let id = UUID()
        let bindings = GroupTree.channelBindings(groupID: id)
        let g = lower(id)
        #expect(bindings.map(\.table) == ["grocery_lists", "grocery_lists", "list_shares", "list_activity"])
        #expect(bindings.map { $0.filter ?? "" } == ["id=eq.\(g)", "group_id=eq.\(g)", "list_id=eq.\(g)", "list_id=eq.\(g)"])
        #expect(bindings.last?.event == "INSERT")
    }

    @Test func theGroupPullAsksForLiveListsAndKnownTombstones() {
        let group = UUID(), a = UUID(), b = UUID()
        let path = GroupTree.pullPath(groupID: group, known: [b, a])
        #expect(path.hasPrefix("/rest/v1/grocery_lists?group_id=eq.\(lower(group))&or=(deleted_at.is.null,id.in.("))
        #expect(path.hasSuffix(")&select=*&order=id.asc&limit=100"))
        #expect(path.contains([lower(a), lower(b)].sorted().joined(separator: ",")))
        #expect(GroupTree.pullPath(groupID: group, known: []).contains("&or=(deleted_at.is.null)&"))
    }

    @Test func aGroupListEventIsKnownByItsGroupNewOrOld() {
        let g = UUID()
        #expect(GroupTree.isGroupListEvent(record: ["group_id": lower(g)], oldRecord: [:], groupID: g))
        #expect(GroupTree.isGroupListEvent(record: ["group_id": NSNull()], oldRecord: ["group_id": lower(g).uppercased()], groupID: g))
        #expect(!GroupTree.isGroupListEvent(record: ["group_id": lower(UUID())], oldRecord: [:], groupID: g))
    }

    @Test func listsHeldOnlyThroughTheGroupGoWithIt() throws {
        let container = try ModelContainer(for: ClearList.self, ListItem.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let group = ClearList(name: "Holiday"); group.layout = GroupLayout.group
        func list(_ name: String, role: String?) -> ClearList {
            let l = ClearList(name: name); l.groupID = group.id
            l.isSharedRemotely = role != nil; l.shareRole = role
            context.insert(l)
            return l
        }
        let through = list("Through", role: "editor"), own = list("Own", role: "editor"), mine = list("Mine", role: "owner")
        let personal = list("Personal", role: nil)
        context.insert(group)
        let held = GroupTree.heldOnlyThrough(group.id, in: [group, through, own, mine, personal], ownMemberships: [own.id])
        #expect(held.map(\.name) == ["Through"])
    }

    // MARK: Archive

    @Test func theArchiveShowsAnArchivedGroupWithAllItsListsAndLooseOnesAlone() throws {
        let container = try ModelContainer(for: ClearList.self, ListItem.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        func make(_ name: String, group: ClearList? = nil, archived: Bool = false, asGroup: Bool = false) -> ClearList {
            let l = ClearList(name: name)
            if asGroup { l.layout = GroupLayout.group }
            l.groupID = group?.id
            l.isArchived = archived
            context.insert(l)
            return l
        }
        let gone = make("Gone", archived: true, asGroup: true), live = make("Live", asGroup: true)
        let inGone = make("A", group: gone), inGone2 = make("B", group: gone, archived: true)
        let inLive = make("C", group: live, archived: true), loose = make("Loose", archived: true)
        _ = make("Open", group: live)
        let all = [gone, live, inGone, inGone2, inLive, loose]
        let sections = GroupTree.archiveSections(archived: [gone, inGone2, inLive, loose], all: all)
        #expect(sections.map { $0.group?.name } == [nil, "Gone", "Live"])
        #expect(sections[0].lists.map(\.name) == ["Loose"])
        #expect(sections[1].groupIsArchived && sections[1].lists.map(\.name) == ["A", "B"], "An archived group brings every list")
        #expect(!sections[2].groupIsArchived && sections[2].lists.map(\.name) == ["C"], "A live group shows only what was archived")
    }

    // MARK: Widgets and Watch

    @Test func aWidgetItemSaysWhenItsTickIsWaitingAndOlderSnapshotsReadFine() throws {
        let waiting = WidgetItemSnapshot(id: "1", name: "Milk", emoji: "🥛", quantity: 1, unit: "each", isChecked: false,
                                         category: nil, isPending: true)
        let data = try JSONEncoder().encode(waiting)
        #expect(try JSONDecoder().decode(WidgetItemSnapshot.self, from: data).isPending == true)
        let plain = WidgetItemSnapshot(id: "2", name: "Eggs", emoji: "🥚", quantity: 1, unit: "each", isChecked: false, category: nil)
        let text = String(decoding: try JSONEncoder().encode(plain), as: UTF8.self)
        #expect(!text.contains("isPending"), "Nothing new is written for an ordinary item")
        let old = Data(#"{"id":"3","name":"Tea","emoji":"","quantity":1,"unit":"each","isChecked":true}"#.utf8)
        #expect(try JSONDecoder().decode(WidgetItemSnapshot.self, from: old).isPending == nil)
    }

    // MARK: Links

    @Test func aGroupsInviteLinkCarriesItsListCountAndAPlainOneDoesNot() {
        #expect(ShareLinks.listInvite(token: "abc") == "https://clearl1st.mwbm.io/join?token=abc")
        #expect(ShareLinks.listInvite(token: "abc", groupLists: 4) == "https://clearl1st.mwbm.io/join?token=abc&layout=group&lists=4")
        #expect(ShareLinks.listInvite(token: "abc", groupLists: 400).hasSuffix("&lists=50"))
    }

    // MARK: Server replies

    @Test func theGroupsOwnRowPullsTheGroupEvenOnOurOwnEcho() {
        #expect(SharedListSyncEngine.pullsGroupOnRootEvent(isGroup: true))
        #expect(!SharedListSyncEngine.pullsGroupOnRootEvent(isGroup: false))
    }

    @Test func theAddAndRemoveRepliesAreRead() {
        let added = GroupWire.addListReply(Data(#"{"groupId":"G1","listId":"L1","ownerId":"O1","moved":false}"#.utf8))
        #expect(added == GroupWire.AddListReply(groupID: "g1", listID: "l1", ownerID: "o1", moved: false))
        #expect(GroupWire.removedFromGroupID(Data(#"{"groupId":"g1","listId":"l1","moved":true}"#.utf8)) == "g1")
        #expect(GroupWire.removedFromGroupID(Data(#"{"groupId":null,"moved":false}"#.utf8)) == nil)
    }

    @Test func theRulesReplyNamesTheRootAndTheServersPreset() throws {
        let data = Data(#"{"listId":"R1","rules":{"membersAdd":true,"membersTick":true,"tickApproval":true,"membersClear":false,"membersDeleteOwn":false},"followGroup":false,"inGroup":false,"groupId":null,"rev":3,"preset":"chores"}"#.utf8)
        let reply = try #require(GroupWire.rulesReply(data))
        #expect(reply.listID == "r1" && reply.preset == "chores" && reply.rev == 3 && reply.rules == .chores)
    }

    @Test func theRefusalsOfSectionFourAreReadAndWorded() {
        func refusal(_ body: String, status: Int = 400) -> GroupWire.Refusal { GroupWire.refusal(status: status, data: Data(body.utf8)) }
        #expect(refusal(#"{"code":"22023","message":"invalid_request"}"#) == .invalidRequest)
        let deleted = refusal(#"{"code":"23514","hint":"deleted","message":"clearlist_tree: deleted"}"#)
        #expect(deleted == .structure("deleted") && GroupWire.message(for: deleted) == "That list was deleted.")
        for hint in ["not_a_group", "group_missing", "in_other_group", "has_bills", "too_many", "other_owner", "group_top_level"] {
            #expect(GroupWire.message(for: .structure(hint)) != GroupWire.message(for: .structure("nonsense")), Comment(rawValue: hint))
        }
    }
}
