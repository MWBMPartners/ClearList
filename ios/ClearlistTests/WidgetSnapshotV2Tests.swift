//
//  WidgetSnapshotV2Tests.swift
//  ClearlistTests
//
//  Snapshot v2 (docs/widgets/DESIGN.md W9, W10, W12, W13, §4.2): `ContentView.widgetSnapshots` fills what the person
//  may do from real `ClearList` models, `groupName` and `groupID` reach the widget (iOS bug 1.53) only for groups the
//  account can read, and the new fields encode and decode. No network.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private let alex = "00000000-0000-4000-a000-000000000001"
private let sam = "00000000-0000-4000-a000-000000000002"

private func context() throws -> (ModelContainer, ModelContext) {
    let container = try ModelContainer(for: ClearList.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    return (container, ModelContext(container))
}

private func shared(_ name: String, rules: ListRules = .everyday, role: String = "editor", in context: ModelContext) -> ClearList {
    let list = ClearList(name: name, listType: .grocery)
    list.isSharedRemotely = true
    list.shareRole = role
    list.sharedAccountScope = "acct"
    list.rules = rules
    context.insert(list)
    return list
}

@discardableResult
private func add(_ name: String, to list: ClearList, in context: ModelContext, by author: String? = nil,
                 checked: Bool = false) -> ListItem {
    let item = ListItem(name: name, isChecked: checked, sortOrder: list.items.count)
    item.list = list
    item.addedByUserID = author
    context.insert(item)
    return item
}

private func editor(_ id: String = sam) -> ItemActor { ItemActor(role: "editor", isAdmin: false, userID: id) }
private let admin = ItemActor(role: "editor", isAdmin: true, userID: alex)
private let viewer = ItemActor(role: "viewer", isAdmin: false, userID: sam)

@MainActor
@Suite struct WidgetSnapshotV2Tests {
    @Test func aPersonalListOffersEverything() throws {
        let (container, context) = try context()
        _ = container
        let list = ClearList(name: "Home", listType: .todo)
        context.insert(list)
        add("Bins", to: list, in: context)
        add("Post", to: list, in: context, checked: true)
        let snapshot = try #require(ContentView.widgetSnapshots(of: [list], accountScope: "acct").first)
        #expect(snapshot.canAdd == true && snapshot.isAdmin == true && snapshot.isShared == false)
        #expect(snapshot.needsApproval == false && snapshot.listType == "todo")
        #expect(snapshot.items.map(\.tick) == ["allowed", "allowed"])
    }

    @Test func approvalListsHoldAMembersTickAndAllowAnAdmins() throws {
        let (container, context) = try context()
        _ = container
        let list = shared("Chores", rules: .chores, in: context)
        add("Dishes", to: list, in: context, by: sam)
        add("Bins", to: list, in: context, by: alex)

        let member = try #require(ContentView.widgetSnapshots(of: [list], accountScope: "acct",
                                                              actor: { _ in editor() }, me: sam).first)
        #expect(member.items.map(\.tick) == ["pending", "pending"])
        #expect(member.needsApproval == true && member.isAdmin == false && member.isShared == true)
        #expect(member.canAdd == true)

        let boss = try #require(ContentView.widgetSnapshots(of: [list], accountScope: "acct",
                                                             actor: { _ in admin }, me: alex).first)
        #expect(boss.items.map(\.tick) == ["allowed", "allowed"] && boss.isAdmin == true)
    }

    @Test func rulesThatForbidATickRefuseItForOthersItemsOnly() throws {
        let (container, context) = try context()
        _ = container
        let list = shared("Rota", rules: ListRules(membersAdd: false, membersTick: false), in: context)
        add("Mine", to: list, in: context, by: sam)
        add("Theirs", to: list, in: context, by: alex)
        add("Done", to: list, in: context, by: alex, checked: true)
        let snapshot = try #require(ContentView.widgetSnapshots(of: [list], accountScope: "acct",
                                                                actor: { _ in editor() }, me: sam).first)
        // The author may still tick and untick their own; another's unticked item is refused, and a ticked one can't be unticked.
        #expect(snapshot.items.map(\.tick) == ["allowed", "refused", "refused"])
        #expect(snapshot.canAdd == false)
    }

    @Test func aViewerIsRefusedEverything() throws {
        let (container, context) = try context()
        _ = container
        let list = shared("Family", role: "viewer", in: context)
        add("Milk", to: list, in: context, by: alex)
        add("Eggs", to: list, in: context, by: alex, checked: true)
        let snapshot = try #require(ContentView.widgetSnapshots(of: [list], accountScope: "acct",
                                                                actor: { _ in viewer }, me: sam).first)
        #expect(snapshot.items.map(\.tick) == ["refused", "refused"])
        #expect(snapshot.canAdd == false && snapshot.isAdmin == false && snapshot.allowsChanges == false)
    }

    @Test func pendingTicksNameTheTickerOnlyToAdminsAndTheTicker() throws {
        let (container, context) = try context()
        _ = container
        let list = shared("Chores", rules: .chores, in: context)
        let mine = add("Mine", to: list, in: context, by: sam)
        mine.askTick(userID: sam, name: "Sam", now: Date(timeIntervalSince1970: 1_000))
        let theirs = add("Theirs", to: list, in: context, by: alex)
        theirs.askTick(userID: alex, name: "Alex", now: Date(timeIntervalSince1970: 2_000))

        let member = try #require(ContentView.widgetSnapshots(of: [list], accountScope: "acct",
                                                              actor: { _ in editor() }, me: sam).first)
        #expect(member.items.map(\.isPending) == [true, true])
        #expect(member.items.map(\.pendingMine) == [true, nil])
        #expect(member.items.map(\.pendingBy) == ["Sam", nil])
        let boss = try #require(ContentView.widgetSnapshots(of: [list], accountScope: "acct",
                                                            actor: { _ in admin }, me: alex).first)
        #expect(boss.items.map(\.pendingBy) == ["Sam", "Alex"])
        #expect(boss.items.map(\.pendingMine) == [nil, true])
        #expect(boss.items[0].pendingAt == Date(timeIntervalSince1970: 1_000))
    }

    @Test func peopleAreNamedOnlyWhenKnownToBeSomeoneElse() throws {
        let (container, context) = try context()
        _ = container
        let list = shared("Party", in: context)
        let other = add("Cake", to: list, in: context, by: alex)
        other.addedBy = "Alex"
        other.assignedTo = "Sam Jones"
        other.assignedToUserID = sam.uppercased()
        other.dueDate = Date(timeIntervalSince1970: 5_000)
        let unknown = add("Cups", to: list, in: context)
        unknown.addedBy = "Someone"
        let own = add("Plates", to: list, in: context, by: sam)
        own.addedBy = "Sam"
        let snapshot = try #require(ContentView.widgetSnapshots(of: [list], accountScope: "acct",
                                                                actor: { _ in editor() }, me: sam).first)
        #expect(snapshot.items.map(\.addedBy) == ["Alex", nil, nil])
        #expect(snapshot.items[0].assignee == "Sam Jones" && snapshot.items[0].assignedToMe == true)
        #expect(snapshot.items[1].assignedToMe == nil)
        #expect(snapshot.items[0].dueAt == Date(timeIntervalSince1970: 5_000))
    }

    // MARK: Groups (W13)

    @Test func groupNameAndIDReachTheSnapshotAndItsEncoding() throws {
        let (container, context) = try context()
        _ = container
        let group = ClearList(name: "Holiday")
        group.layout = GroupLayout.group
        context.insert(group)
        let list = ClearList(name: "Packing", listType: .packing)
        list.groupID = group.id
        context.insert(list)
        let outside = ClearList(name: "Loose")
        context.insert(outside)
        let names = Dictionary(uniqueKeysWithValues: ContentView.visibleGroups(in: [group, list, outside], accountScope: "acct")
            .map { ($0.id, $0.name) })
        let snapshots = ContentView.widgetSnapshots(of: [list, outside], accountScope: "acct", groupNames: names)
        #expect(snapshots[0].groupName == "Holiday" && snapshots[0].groupID == group.id.uuidString.lowercased())
        #expect(snapshots[1].groupName == nil && snapshots[1].groupID == nil)

        // Bug 1.53: `encode(to:)` dropped `groupName`, so "in {group}" never showed.
        let data = try JSONEncoder().encode(snapshots[0])
        let decoded = try JSONDecoder().decode(WidgetListSnapshot.self, from: data)
        #expect(decoded.groupName == "Holiday" && decoded.groupID == snapshots[0].groupID)
        #expect(decoded == snapshots[0])
    }

    @Test func aListOnlyMembersSnapshotHasNeitherGroupField() throws {
        let (container, context) = try context()
        _ = container
        // D8: the group's root is never stored on a list-only member's device, so no name resolves.
        let list = shared("Shop", in: context)
        list.groupID = UUID()
        let snapshot = try #require(ContentView.widgetSnapshots(of: [list], accountScope: "acct", groupNames: [:]).first)
        #expect(snapshot.groupName == nil && snapshot.groupID == nil)
    }

    @Test func onlyReadableLiveGroupsAreListed() throws {
        let (container, context) = try context()
        _ = container
        func group(_ name: String) -> ClearList {
            let root = ClearList(name: name)
            root.layout = GroupLayout.group
            context.insert(root)
            return root
        }
        let live = group("Live")
        let archived = group("Archived")
        archived.isArchived = true
        let foreign = group("Foreign")
        foreign.isSharedRemotely = true
        foreign.sharedAccountScope = "someone-else"
        let mine = group("Shared mine")
        mine.isSharedRemotely = true
        mine.sharedAccountScope = "acct"
        let plain = ClearList(name: "Not a group")
        context.insert(plain)
        let visible = ContentView.visibleGroups(in: [live, archived, foreign, mine, plain], accountScope: "acct")
        #expect(Set(visible.map(\.name)) == ["Live", "Shared mine"])
    }

    @Test func theGroupsKeyListsTheVisibleListsOfEachGroup() throws {
        let (container, context) = try context()
        _ = container
        let root = ClearList(name: "Holiday", emoji: "🏖️")
        root.layout = GroupLayout.group
        context.insert(root)
        let a = ClearList(name: "Packing"), b = ClearList(name: "Shopping"), c = ClearList(name: "Loose")
        a.groupID = root.id; b.groupID = root.id
        [a, b, c].forEach(context.insert)
        let snapshots = ContentView.widgetSnapshots(of: [a, b, c], accountScope: "acct", groupNames: [root.id: "Holiday"])
        let groups = ContentView.widgetGroups(roots: [root], lists: snapshots)
        #expect(groups.count == 1)
        #expect(groups[0].id == root.id.uuidString.lowercased() && groups[0].name == "Holiday" && groups[0].emoji == "🏖️")
        #expect(groups[0].listIDs == [a.id.uuidString, b.id.uuidString])
    }

    // MARK: Encoding

    @Test func v2FieldsRoundTripAndTheFlagsAreWrittenOnlyWhenTrue() throws {
        var item = WidgetItemSnapshot(id: "1", name: "Milk", emoji: "🥛", quantity: 1, unit: "L", isChecked: false)
        item.tick = "pending"
        item.pendingMine = false
        item.assignedToMe = false
        let json = try #require(String(data: try JSONEncoder().encode(item), encoding: .utf8))
        #expect(json.contains("\"tick\":\"pending\"") && !json.contains("pendingMine") && !json.contains("assignedToMe"))
        item.pendingMine = true
        item.pendingBy = "Sam"
        item.pendingAt = Date(timeIntervalSince1970: 100)
        item.addedBy = "Alex"; item.assignee = "Sam"; item.assignedToMe = true
        item.dueAt = Date(timeIntervalSince1970: 200)
        #expect(try JSONDecoder().decode(WidgetItemSnapshot.self, from: JSONEncoder().encode(item)) == item)

        var list = WidgetListSnapshot(id: "L", name: "Chores", emoji: "🧹", accentColorHex: "#34C759", isPinned: false, items: [item])
        list.canAdd = false; list.isAdmin = false; list.needsApproval = false; list.isShared = false; list.listType = "todo"
        let back = try JSONDecoder().decode(WidgetListSnapshot.self, from: JSONEncoder().encode(list))
        // `false` is written when it is known (§4.2), so it reads back as false, not as "unknown".
        #expect(back.canAdd == false && back.isAdmin == false && back.needsApproval == false && back.isShared == false)
        #expect(back == list)
    }

    @Test func anOlderSnapshotDecodesWithNothingOffered() throws {
        let old = ##"{"id":"L","name":"Old","emoji":"📝","accentColorHex":"#007AFF","isPinned":false,"items":[{"id":"1","name":"Milk","emoji":"","quantity":1,"unit":"each","isChecked":false}]}"##
        let list = try JSONDecoder().decode(WidgetListSnapshot.self, from: Data(old.utf8))
        #expect(list.canAdd == nil && list.isAdmin == nil && list.items[0].tick == nil)
    }
}
