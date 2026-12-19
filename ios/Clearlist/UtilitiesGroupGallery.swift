//
//  UtilitiesGroupGallery.swift
//  Clearlist
//
//  Debug builds only: the group, item-rule and List Rules screens, each openable in every style
//  (`-ClearlistGallery groupcard | grouppage | newgroup | movetogroup | sharegroup | grouppeople | listrules |
//  pendingticks | pendingreview | history | cleartoast | archivegroup | grouppeoplelist`; docs/STYLE_COVERAGE.md rows 17-29). Like the other gallery
//  screens they draw from sample values with no server.
//

#if DEBUG
import Foundation
import SwiftData
import SwiftUI

enum GroupGallery {
    static let keys: Set<String> = ["groupcard", "grouppage", "newgroup", "movetogroup", "sharegroup", "grouppeople",
                                    "listrules", "pendingticks", "pendingreview", "history", "cleartoast", "archivegroup",
                                    "grouppeoplelist"]
    static let groupName = "Birthday weekend"
    static let collapsedName = "Home"
    static let me = "00000000-0000-4000-a000-000000000001"
    static let sam = "00000000-0000-4000-a000-000000000002"
    static let jo = "00000000-0000-4000-a000-000000000003"

    /// The gallery's group (made once), with the seeded "Example" and "Groceries" lists in it, and a second, collapsed one.
    @MainActor static func group(in context: ModelContext) -> ClearList {
        let all = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        if let found = all.first(where: { $0.isGroup && $0.name == groupName }) { return found }
        let group = GroupEdits.create(name: groupName, emoji: "🎉", accentHex: "#FF2D55", in: context)
        GroupEdits.addPersonal(all.filter { ["Example", StyleGallery.groceriesName].contains($0.name) }, to: group)
        let home = GroupEdits.create(name: collapsedName, emoji: "🏠", accentHex: "#34C759", in: context)
        UserDefaults.standard.set(false, forKey: "clearlist.groupExpanded.\(home.id.uuidString.lowercased())")
        try? context.save()
        return group
    }

    /// The group as a shared one Alex owns, with Sam an admin and Jo an editor (the People sheet).
    @MainActor static func sharedGroup(in context: ModelContext) -> ClearList {
        let group = group(in: context)
        group.isSharedRemotely = true
        group.sharedAccountScope = UITestTripSeed.votesAccountScope
        group.shareRole = "owner"
        group.shareOwnerId = me
        let id = group.id.uuidString
        let state = MembersState(listId: id, ownerId: me, isTrip: false, myRole: "owner", canManageMembers: true,
                                 canManageAdmins: true, canTransfer: true, successorId: sam,
                                 members: [.init(userId: me, role: "owner", displayName: "Alex"),
                                           .init(userId: sam, role: "editor", displayName: "Sam", isAdmin: true),
                                           .init(userId: jo, role: "editor", displayName: "Jo")])
        SharedListSyncEngine.shared.seedMembersForUITests(state.shareMembers, of: group.id)
        SharedListSyncEngine.shared.seedMembershipForUITests(state, of: group.id)
        SharedListSyncEngine.shared.seedInvitesForUITests([], of: group.id, me: me)
        return group
    }

    /// A list in the shared group that Alex owns: its own people, and "Through" the group's (the People sheet of a
    /// list in a group, whose Leave and hand-over are the group's).
    @MainActor static func sharedGroupedList(in context: ModelContext) -> ClearList? {
        let group = sharedGroup(in: context)
        let all = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        guard let list = all.first(where: { $0.groupID == group.id && !$0.isGroup }) else { return nil }
        list.isSharedRemotely = true
        list.sharedAccountScope = UITestTripSeed.votesAccountScope
        list.shareRole = "owner"
        list.shareOwnerId = me
        let state = try? MembersState.decode(Data("""
        {"listId":"\(list.id.uuidString)","ownerId":"\(me)","isTrip":false,"isGroup":false,"groupId":"\(group.id.uuidString.lowercased())",
         "myRole":"owner","canManageMembers":true,"canManageAdmins":false,"canTransfer":false,"successorId":null,
         "members":[{"userId":"\(me)","role":"owner","displayName":"Alex"}],
         "groupMembers":[{"userId":"\(sam)","role":"editor","displayName":"Sam","isAdmin":true},
                         {"userId":"\(jo)","role":"editor","displayName":"Jo"}]}
        """.utf8))
        if let state {
            SharedListSyncEngine.shared.seedMembersForUITests(state.shareMembers, of: list.id)
            SharedListSyncEngine.shared.seedMembershipForUITests(state, of: list.id)
            SharedListSyncEngine.shared.seedInvitesForUITests([], of: list.id, me: me)
        }
        return list
    }

    /// A waiting tick and an ordinary item, not stored.
    static func sampleItems() -> [ListItem] {
        let waiting = ListItem(name: "Wash the car", sortOrder: 0)
        waiting.tickPendingBy = sam
        waiting.tickPendingAt = Date(timeIntervalSinceNow: -600)
        waiting.tickPendingName = "Sam"
        let plain = ListItem(name: "Tidy the garden", sortOrder: 1)
        return [waiting, plain]
    }

    static let history: [HistoryEntry] = [
        HistoryEntry(id: "h1", name: "Bread", emoji: "🍞", addedBy: me, addedByName: "Alex", tickedByName: "Sam",
                     tickedAt: Date(timeIntervalSinceNow: -86_400 * 2), removedByName: "Sam",
                     removedAt: Date(timeIntervalSinceNow: -86_400), kind: "cleared", isPurged: false),
        HistoryEntry(id: "h2", name: "Balloons", emoji: "🎈", addedBy: jo, addedByName: "Jo", tickedByName: nil, tickedAt: nil,
                     removedByName: "Alex", removedAt: Date(timeIntervalSinceNow: -3_600 * 5), kind: "removed", isPurged: false),
        HistoryEntry(id: "h3", name: "Fireworks", emoji: "", addedBy: jo, addedByName: "Jo", tickedByName: nil, tickedAt: nil,
                     removedByName: nil, removedAt: Date(timeIntervalSinceNow: -3_600), kind: "not_added", isPurged: false),
    ]
}

/// The screen `-ClearlistGallery <key>` opens (over Lists, in a navigation stack).
struct GroupGalleryScreen: View {
    let key: String
    @Environment(\.modelContext) private var modelContext
    @State private var group: ClearList?
    @State private var rules = ListRules.chores
    @State private var chosen: Set<UUID> = []
    @State private var groupedList: ClearList?

    var body: some View {
        Group {
            if let group { screen(group) } else { Color.clear }
        }
        .task {
            group = key == "grouppeople" || key == "grouppeoplelist" ? GroupGallery.sharedGroup(in: modelContext)
                                                                       : GroupGallery.group(in: modelContext)
            if key == "grouppeoplelist" { groupedList = GroupGallery.sharedGroupedList(in: modelContext) }
            if key == "archivegroup" { group.map { GroupEdits.archive($0) } }
        }
    }

    @ViewBuilder
    private func screen(_ group: ClearList) -> some View {
        let theme = Theme.current
        switch key {
        case "groupcard":
            ScrollView {
                VStack(spacing: 12) {
                    GroupCard(group: group, lists: GroupTree.lists(in: group.id, from: all),
                              people: ["Alex", "Sam", "Jo"]) { list in
                        HomeListRow(list: list)
                    }
                    ForEach(all.filter { $0.isGroup && $0.name == GroupGallery.collapsedName }, id: \.persistentModelID) { collapsed in
                        GroupCard(group: collapsed, lists: [], people: []) { _ in EmptyView() }
                    }
                }
                .padding(16)
            }
            .styledCanvas()
        case "grouppage":
            GroupPage(group: group)
        case "newgroup":
            NewGroupSheet()
        case "movetogroup":
            if let list = all.first(where: { $0.name == "Example" }) { MoveToGroupSheet(list: list) }
        case "sharegroup":
            ShareChoiceContent(groupName: group.name, listName: "Groceries")
        case "grouppeople":
            ShareListSheet(list: group)
        case "grouppeoplelist":
            if let groupedList { ShareListSheet(list: groupedList) } else { Color.clear }
        case "archivegroup":
            ArchivedListsView(archived: all.filter { $0.isArchived && $0.parentListID == nil }, deleter: ListDeleter(), onOpen: { _ in })
        case "listrules":
            ListRulesForm(rules: $rules, canEdit: true, ownerName: "Alex", groupState: .following(groupName: group.name))
                .navigationTitle("List Rules")
        case "pendingticks":
            VStack(spacing: 8) {
                PendingTicksBanner(count: 2) {}
                List {
                    ForEach(GroupGallery.sampleItems(), id: \.id) { item in
                        ItemRow(item: item, isShared: true, onToggle: {}).styledRow()
                    }
                }
                .styledList()
            }
            .styledCanvas()
        case "pendingreview":
            PendingTicksContent(rows: GroupGallery.sampleItems().map {
                PendingTickRow(id: $0.id, itemName: $0.name, emoji: "", tickerName: "Sam", at: Date())
            })
            .navigationTitle("Ticks to approve")
        case "history":
            ItemHistoryContent(entries: GroupGallery.history, restorable: ["h1", "h2", "h3"], canEmpty: true)
                .navigationTitle("Done and removed")
        default:
            VStack {
                Spacer()
                ToastBar(message: ListDetailView.clearedMessage(6), action: {})
                    .padding(16)
                    .accessibilityIdentifier("clear-undo-toast")
            }
            .background(theme.canvas.ignoresSafeArea())
        }
    }

    @Query private var all: [ClearList]
}
#endif
