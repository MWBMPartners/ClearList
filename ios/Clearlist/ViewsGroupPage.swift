//
//  ViewsGroupPage.swift
//  Clearlist
//
//  A group's own page (docs/groups/DESIGN.md §5.3 3, 5, 6; scope 3, 5, 9, 10): its lists with "New list in this group",
//  People and Share (the group's memberships, which reach every list in it, present and future), List Rules, anything
//  on the group itself ("Other items", only when there are some, D4) and the group's feed. A list-only member never sees
//  this page: to them the list is a normal list (scope 8).
//
//  `ShareChoiceContent` is the share sheet's first step for a list in a group: "Share {group}" or "Share this list only".
//
//  With the V2 shell on, "New project in this group" (ClearList V2 A5).
//
//  Identifiers: `group-page`, `group-new-project`, `group-page-list-<name>`, `group-new-list`, `group-add-lists`, `group-people`,
//  `group-share`, `group-rules`, `group-other-items`, `group-activity`, `share-choice`, `share-choice-group`,
//  `share-choice-list`.
//

import SwiftUI
import SwiftData

struct GroupPage: View {
    let group: ClearList
    var onOpen: (ClearList) -> Void = { _ in }

    @Environment(\.modelContext) private var modelContext
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query private var allLists: [ClearList]
    @State private var showShare = false
    @State private var showNewList = false
    @State private var showAddLists = false
    @State private var showFeed = false
    @State private var chosen: Set<UUID> = []
    @State private var errorText: String?
    @State private var showNewProject = false
    @AppStorage(V2Flags.shellKey) private var v2Stored = false

    private var lists: [ClearList] { GroupTree.lists(in: group.id, from: allLists) }
    private var actor: ItemActor { engine.itemActor(for: group) }
    private var canManageLists: Bool { actor.isAdmin && !actor.isViewer }

    var body: some View {
        let theme = Theme.current
        List {
            if let errorText {
                Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
            }
            Section {
                ForEach(lists, id: \.persistentModelID) { list in
                    Button { onOpen(list) } label: {
                        HStack(spacing: 12) {
                            Text(list.emoji).appFont(size: 22).accessibilityHidden(true)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(list.name).appFont(size: 16, weight: .semibold).foregroundStyle(theme.text).lineLimit(1)
                                Text("\(list.countedCount - list.checkedCount) open")
                                    .appFont(size: 12).foregroundStyle(theme.textSecondary)
                            }
                            Spacer(minLength: 6)
                            Image(systemName: "chevron.right").appFont(size: 12).foregroundStyle(theme.textTertiary)
                        }
                        .frame(minHeight: 52)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .contextMenu {
                        if canManageLists {
                            Button(role: .destructive) { remove(list) } label: { Label("Remove from Group", systemImage: "rectangle.badge.minus") }
                        }
                    }
                    .accessibilityIdentifier("group-page-list-\(list.name)")
                }
                if lists.isEmpty {
                    Text("No lists in this group yet.").appFont(size: 15).foregroundStyle(theme.textSecondary).frame(minHeight: 44)   // OWNER REVIEW
                }
                if canManageLists {
                    Button { showNewList = true } label: { Label("New list in this group", systemImage: "plus") }   // OWNER REVIEW
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("group-new-list")
                    if V2Flags.isShellOn(stored: v2Stored) {
                        Button { showNewProject = true } label: { Label("New project in this group", systemImage: "checklist") }   // OWNER REVIEW
                            .frame(minHeight: 44)
                            .accessibilityIdentifier("group-new-project")
                    }
                    Button { showAddLists = true } label: { Label("Add lists", systemImage: "rectangle.badge.plus") }
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("group-add-lists")
                }
            } header: {
                StyleSectionTitle(title: "Lists", detail: GroupTree.countText(lists.count))
            }
            .styledRow()

            Section {
                NavigationLink { Pushed { ListRulesView(list: group).countsAsPushedInDetail() } } label: { Label("List Rules", systemImage: "slider.horizontal.3") }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("group-rules")
                if !group.isSharedRemotely || group.shareRole == "owner" || actor.isAdmin {
                    Button { showShare = true } label: {
                        Label(group.isSharedRemotely ? "People and Sharing" : "Share Group", systemImage: "person.2")   // OWNER REVIEW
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
            .sheet(isPresented: $showShare) { ShareListSheet(list: group) }
            .sheet(isPresented: $showFeed) { ActivityFeedSheet(entries: engine.activityByList[group.id] ?? []) }
        }
        .stage { $0
            .sheet(isPresented: $showNewList) {
                NewListSheet { created in
                    Task { await add([created]) }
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
            .onAppear { if group.isSharedRemotely, group.shareRole != "revoked" { engine.subscribe(to: group); holdsChannel = true } }
            .onDisappear { if holdsChannel { engine.unsubscribe(from: group.id); holdsChannel = false } }
        }
    }

    @State private var holdsChannel = false

    private var candidates: [ClearList] {
        allLists.filter { GroupTree.canMoveIn($0) && $0.isVisibleToCurrentAccount && $0.shareRole != "revoked" && !$0.isSharedViewer }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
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

    private func remove(_ list: ClearList) {
        Task {
            do { try await engine.removeFromGroup(list); try? modelContext.save() } catch { errorText = error.localizedDescription }
        }
    }
}

/// The share sheet's choice for a list inside a group the person owns.
struct ShareChoiceContent: View {
    let groupName: String
    let listName: String
    var onGroup: () -> Void = {}
    var onListOnly: () -> Void = {}

    var body: some View {
        let theme = Theme.current
        List {
            Section {
                choice("Share \(groupName)", "Everyone you invite gets every list in the group, now and later.",   // OWNER REVIEW
                       "person.3", id: "share-choice-group", action: onGroup)
                choice("Share this list only", "They see \(listName) and nothing else in the group.",   // OWNER REVIEW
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

/// What the list's Share button opens: a list in a group the person owns asks first which to share; anything else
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
