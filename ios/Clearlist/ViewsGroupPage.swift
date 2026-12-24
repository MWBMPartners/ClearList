//
//  ViewsGroupPage.swift
//  Clearlist
//
//  A folder's own page (docs/groups/DESIGN.md §5.3 3, 5, 6; §10; scope 3, 5, 9, 10): its lists, each with everything a list
//  can do on Lists, the ones only this person keeps here, People and Share (the folder's memberships, which reach every list
//  in it, present and future), List Rules, anything on the folder itself ("Other items", only when there are some, D4) and its
//  feed. A list-only member never sees this page: to them the list is a normal list (scope 8).
//
//  `ShareChoiceContent` is the share sheet's first step for a list in a folder: "Share {folder}" or "Share this list only".
//
//  With V2 on, "New Project" (ClearList V2 A5).
//
//  Identifiers: `group-page`, `group-more`, `group-new-project`, `group-page-list-<name>`, `group-new-list`, `group-add-lists`, `group-people`,
//  `group-own-lists`, `group-share`, `group-rules`, `group-other-items`, `group-activity`, `share-choice`, `share-choice-group`,
//  `share-choice-list`.
//

import SwiftUI
import Combine
import SwiftData

struct GroupPage: View {
    let group: ClearList
    var onOpen: (ClearList) -> Void = { _ in }

    @Environment(\.modelContext) private var modelContext
    @Environment(FolderActions.self) private var actions: FolderActions?
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query private var allLists: [ClearList]
    @State private var showShare = false
    @State private var showNewList = false
    @State private var showAddLists = false
    @State private var showFeed = false
    @State private var chosen: Set<UUID> = []
    @State private var errorText: String?
    @State private var showNewProject = false
    @State private var rows = ListRowActions()
    @AppStorage(V2Flags.shellKey) private var v2Stored = false
    @Query(filter: #Predicate<HouseholdMember> { $0.isCurrentUser }, sort: \HouseholdMember.createdAt)
    private var householdMe: [HouseholdMember]

    private var lists: [ClearList] {
        ClearList.inHomeOrder(GroupTree.lists(in: group.id, from: allLists).filter {
            ListViewSafety.isAvailable($0, in: modelContext) && !$0.isArchived && $0.isVisibleToCurrentAccount && !rows.deleter.isHidden($0)
        })
    }
    private var actor: ItemActor { engine.itemActor(for: group) }
    private var canManageLists: Bool { actor.isAdmin && !actor.isViewer }

    var body: some View {
        // Drawn once more as it goes, when its folder has just been deleted.
        if ListViewSafety.isAvailable(group, in: modelContext) { page }
    }

    private var page: some View {
        let theme = Theme.current
        let all = lists
        // Lists the server can't hold here are only this person's to see (D46).
        let own = group.isSharedRemotely ? all.filter { $0.groupID != group.id } : []
        let lists = own.isEmpty ? all : all.filter { $0.groupID == group.id }
        return List {
            if let errorText {
                Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
            }
            Section {
                listRows(lists)
                if lists.isEmpty {
                    Text("No lists in this folder yet.").appFont(size: 15).foregroundStyle(theme.textSecondary).frame(minHeight: 44)   // OWNER REVIEW
                }
                if canManageLists {
                    Button { showNewList = true } label: { Label("New List", systemImage: "plus") }   // OWNER REVIEW
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("group-new-list")
                    if V2Flags.isShellOn(stored: v2Stored) {
                        Button { showNewProject = true } label: { Label("New Project", systemImage: "checklist") }   // OWNER REVIEW
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("group-new-project")
                    }
                    Button { showAddLists = true } label: { Label("Add Lists…", systemImage: "folder.badge.plus") }
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("group-add-lists")
                }
            } header: {
                StyleSectionTitle(title: "Lists", detail: GroupTree.countText(lists.count))
            }
            .styledRow()

            if !own.isEmpty {
                Section {
                    listRows(own)
                } header: {
                    StyleSectionTitle(title: "Only You See These Here").accessibilityIdentifier("group-own-lists")   // OWNER REVIEW
                } footer: {
                    Text("People in this folder can't see these. Share a list itself to let them in.")   // OWNER REVIEW
                }
                .styledRow()
            }

            Section {
                NavigationLink { Pushed { ListRulesView(list: group).countsAsPushedInDetail() } } label: { Label("List Rules", systemImage: "slider.horizontal.3") }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("group-rules")
                if !group.isSharedRemotely || group.shareRole == "owner" || actor.isAdmin {
                    Button { showShare = true } label: {
                        Label(group.isSharedRemotely ? "People and Sharing" : "Share Folder", systemImage: "person.2")   // OWNER REVIEW
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier(group.isSharedRemotely ? "group-people" : "group-share")
                }
                if group.isSharedRemotely {
                    Button { showFeed = true } label: { Label("Activity", systemImage: "list.bullet.rectangle") }
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("group-activity")
                }
            }
            .styledRow()

            if !group.items.isEmpty {
                Section {
                    ForEach(group.items.sorted { $0.sortOrder < $1.sortOrder }, id: \.persistentModelID) { item in
                        Text(item.name).appFont(size: 15)
                    }
                } header: {
                    StyleSectionTitle(title: "Other items")   // OWNER REVIEW
                }
                .styledRow()
                .accessibilityIdentifier("group-other-items")
            }
        }
        .stage { $0
            .styledList()
            .accessibilityIdentifier("group-page")
            .navigationTitle("\(group.emoji) \(group.name)")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                if let actions {
                    ToolbarItem(placement: .primaryAction) {
                        Menu { GroupActionButtons(group: group) { actions.request = GroupActionRequest(group: group, action: $0) } } label: {
                            Image(systemName: "ellipsis.circle").frame(minWidth: 44, minHeight: 44)
                        }
                        .accessibilityLabel("More for \(group.name)")
                        .accessibilityIdentifier("group-more")
                    }
                }
            }
            .sheet(isPresented: $showShare) { ShareListSheet(list: group) }
            .sheet(isPresented: $showFeed) { ActivityFeedSheet(entries: engine.activityByList[group.id] ?? []) }
            .listRowPrompts(rows)
            .listDeletionUndo(rows.deleter)
        }
        .stage { $0
            .sheet(isPresented: $showNewList) {
                NewListSheet { created in
                    Task {
                        await add([created])
                        if errorText == nil { onOpen(created) }
                    }
                }
            }
            .sheet(isPresented: $showAddLists) { addListsSheet }
            .sheet(isPresented: $showNewProject) {
                ProjectSheet(group: group) { project, problem in
                    errorText = problem
                    if problem == nil { onOpen(project) }
                }
            }
            .task { if group.isSharedRemotely { await engine.refreshActivity(listID: group.id) } }
            // The page holds the group's channel while it is open (§5.2): lists others add show up as they are added.
            .onAppear { if group.isSharedRemotely, group.shareRole != "revoked" { engine.subscribe(to: group); channel = group.id } }
            .onDisappear {
                if let channel { engine.unsubscribe(from: channel) }
                channel = nil
                rows.deleter.commit()   // its Undo goes with the page
            }
            .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
                rows.forgetUnavailable(in: modelContext)
            }
        }
    }

    /// The folder's id while its channel is held: the folder itself may be gone when the page is.
    @State private var channel: UUID?

    private var candidates: [ClearList] { GroupTree.standalone(allLists) }

    /// The rows Lists has, on this page's own cards.
    private func listRows(_ lists: [ClearList]) -> some View {
        let theme = Theme.current
        let me = ListAssignments.Me(userID: SupabaseManager.shared.currentUserId, householdName: householdMe.first?.name)
        return ForEach(lists, id: \.persistentModelID) { list in
            Button { onOpen(list) } label: {
                HomeListRow(list: list, me: me, showsDivider: theme.style == .soft && list.id != lists.last?.id)
            }
            .buttonStyle(CardPressStyle())
            .accessibilityIdentifier("group-page-list-\(list.name)")
            .modifier(FolderRowChrome())
            .listRowActions(list, rows)
        }
    }

    private var addListsSheet: some View {
        NavigationStack {
            List { AddListsPicker(candidates: candidates, chosen: $chosen) }
                .styledList()
                .navigationTitle("Add Lists")
                #if canImport(UIKit)
                .navigationBarTitleDisplayMode(.inline)
                #endif
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { showAddLists = false } }
                    ToolbarItem(placement: .confirmationAction) {
                        BarButton("Add", systemImage: "checkmark") {
                            let picked = candidates.filter { chosen.contains($0.id) }
                            chosen = []
                            showAddLists = false
                            Task { await add(picked) }
                        }
                        .disabled(chosen.isEmpty)
                        .accessibilityIdentifier("group-add-done")
                    }
                }
        }
    }

    private func add(_ picked: [ClearList]) async {
        errorText = nil
        for list in picked {
            do { try await engine.moveList(list, into: group) } catch { errorText = error.localizedDescription }
        }
        try? modelContext.save()
    }

}

/// `HomeListRow` on a grouped page: Tint's rows are cards of their own, and Soft's and Compact's have their own margins.
private struct FolderRowChrome: ViewModifier {
    func body(content: Content) -> some View {
        switch Theme.current.style {
        case .native, .ledger: content
        case .tint: content.listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0)).listRowBackground(Color.clear).listRowSeparator(.hidden)
        case .soft, .compact: content.listRowInsets(EdgeInsets()).listRowSeparator(.hidden)
        }
    }
}

/// The share sheet's choice for a list inside a folder the person owns.
struct ShareChoiceContent: View {
    let groupName: String
    let listName: String
    var onGroup: () -> Void = {}
    var onListOnly: () -> Void = {}

    var body: some View {
        let theme = Theme.current
        List {
            Section {
                choice("Share \(groupName)", "Everyone you invite gets every list in the folder, now and later.",   // OWNER REVIEW
                       "person.3", id: "share-choice-group", action: onGroup)
                choice("Share this list only", "They see \(listName) and nothing else in the folder.",   // OWNER REVIEW
                       "person", id: "share-choice-list", action: onListOnly)
            } header: {
                StyleSectionTitle(title: "Share")
            }
            .styledRow()
        }
        .styledList()
        .accessibilityIdentifier("share-choice")
        .tint(theme.accent)
    }

    private func choice(_ title: String, _ detail: String, _ symbol: String, id: String, action: @escaping () -> Void) -> some View {
        let theme = Theme.current
        return Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: symbol).appFont(size: 18).foregroundStyle(theme.accent).iconColumn(28)
                VStack(alignment: .leading, spacing: 2) {
                    Text(LocalizedStringKey(title)).appFont(size: 16, weight: .semibold).foregroundStyle(theme.text)
                    Text(LocalizedStringKey(detail)).appFont(size: 12).foregroundStyle(theme.textSecondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 6)
                Image(systemName: "chevron.right").appFont(size: 12).foregroundStyle(theme.textTertiary)
            }
            .frame(minHeight: 56)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier(id)
    }
}

/// What the list's Share button opens: a list in a folder the person owns asks first which to share; anything else
/// goes straight to the share sheet.
struct ShareEntrySheet: View {
    let list: ClearList
    var onLeave: () -> Void = {}
    @Query private var allLists: [ClearList]
    @State private var chosen: ClearList?
    @Environment(\.dismiss) private var dismiss

    private var group: ClearList? {
        guard list.isGrouped, let id = list.groupID else { return nil }
        guard let found = allLists.first(where: { $0.id == id && $0.isGroup }),
              !found.isSharedRemotely || found.shareRole == "owner" else { return nil }
        return found
    }

    var body: some View {
        if let target = chosen {
            ShareListSheet(list: target, onLeave: onLeave)
        } else if let group {
            NavigationStack {
                ShareChoiceContent(groupName: group.name, listName: list.name,
                                   onGroup: { chosen = group }, onListOnly: { chosen = list })
                    .navigationTitle("Share")
                    #if canImport(UIKit)
                    .navigationBarTitleDisplayMode(.inline)
                    #endif
                    .toolbar { ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } } }
            }
            .presentationDetents([.medium])
        } else {
            ShareListSheet(list: list, onLeave: onLeave)
        }
    }
}
