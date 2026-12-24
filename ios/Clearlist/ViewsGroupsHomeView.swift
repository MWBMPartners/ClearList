//
//  ViewsGroupsHomeView.swift
//  Clearlist
//
//  The Folders tab (docs/groups/DESIGN.md §10 D47; BRIEF §2.4): the account's folders, each with its people, lists and what
//  is left. A folder opens its page (`GroupPage`). With V2 on, projects that are in no folder are listed below them (A5).
//
//  A row's "more" button and long press change the folder (`ViewsGroupActions.swift`).
//
//  Identifiers: `groups-home`, `groups-row-<name>`, `groups-menu-<name>`, `groups-new`, `groups-new-project`,
//  `groups-project-<name>`. Words are OWNER REVIEW.
//

import SwiftData
import SwiftUI

struct GroupsHomeView: View, Equatable {
    @Binding var selectedTab: ShellTab
    /// An invite link this phone opened and hasn't joined, and what to do about it (`ContentView` holds it).
    var invitationWaiting = false
    var onOpenInvitation: () -> Void = {}
    var onForgetInvitation: () -> Void = {}

    @Environment(\.modelContext) private var modelContext
    @Environment(\.verticalBarEdge) private var verticalBarEdge
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query private var everyList: [ClearList]
    @State private var path: [ShellRoute] = []
    @State private var showNewGroup = false
    @State private var showNewProject = false
    @State private var actions = FolderActions()
    @AppStorage(V2Flags.shellKey) private var v2Stored = false
    private var isV2: Bool { V2Flags.isShellOn(stored: v2Stored) }
    /// A widget, a link or an invite asks for a folder with it (`HomeView` takes the lists).
    @AppStorage("clearlist.openListID") private var openListID = ""

    /// Drawn again for its own lists and state, not whenever the app around the tabs is (see `HomeView`).
    nonisolated static func == (one: Self, other: Self) -> Bool {
        one.invitationWaiting == other.invitationWaiting && one.shownFor == other.shownFor
    }
    private let shownFor = ShownFor.now

    /// Projects on their own: one in a folder shows on that folder's page.
    private func projects(besides groups: [ClearList]) -> [ClearList] {
        guard isV2 else { return [] }
        let folders = Set(groups.map(\.id))
        return ClearList.inHomeOrder(everyList.filter {
            ListViewSafety.isAvailable($0, in: modelContext) && $0.isProject && !$0.isArchived && !$0.isTemplate
                && $0.isVisibleToCurrentAccount && GroupTree.folder(of: $0, among: folders) == nil
        })
    }

    private var groups: [ClearList] {
        ClearList.inHomeOrder(everyList.filter {
            ListViewSafety.isAvailable($0, in: modelContext) && $0.isGroup && !$0.isArchived && $0.isVisibleToCurrentAccount
        })
    }

    var body: some View {
        let theme = Theme.current
        let groups = groups
        let projects = projects(besides: groups)
        let invitations = InvitationsSection(
            lists: groups + groups.flatMap { GroupTree.lists(in: $0.id, from: everyList).filter { !$0.isArchived } } + projects,
            opened: invitationWaiting, onOpenInvitation: onOpenInvitation, onForgetInvitation: onForgetInvitation,
            gap: groups.isEmpty && projects.isEmpty ? 24 : 12)
        NavigationStack(path: $path) {
            Group {
                if groups.isEmpty && projects.isEmpty {
                    ScrollView {
                        VStack(spacing: 24) {
                            invitations.padding(.horizontal, 16)
                            emptyState(theme)
                        }
                    }
                    .defaultScrollAnchor(.center, for: .alignment)
                } else {
                    ScrollView {
                        LazyVStack(spacing: 12) {
                            invitations
                            ForEach(groups, id: \.persistentModelID) { row($0, theme) }
                            if !projects.isEmpty {
                                StyleSectionTitle(title: "Projects").padding(.horizontal, 4)
                                ForEach(projects, id: \.persistentModelID) { projectRow($0, theme) }
                            }
                        }
                        .padding(16)
                        .frame(maxWidth: 720)
                        .frame(maxWidth: .infinity)
                    }
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .styledCanvas()
            .accessibilityIdentifier("groups-home")
            .navigationTitle("Folders")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(theme.style == .native ? .large : .inline)
            #endif
            .toolbar { newButton(theme) }
            .styleTabBarVisibility()
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if !theme.usesSystemTabBar { StyleTabBar(selection: $selectedTab) }
            }
            .styleRail(tabs: StyleRailTabs(selection: $selectedTab)) {
                StyleIconButton(systemName: "plus", label: "New Folder") { showNewGroup = true }
                if isV2 { StyleIconButton(systemName: "checklist", label: "New Project") { showNewProject = true } }
            }
            .pushes(for: ShellRoute.self) { route in
                if case .list(let id) = route, let list = everyList.first(where: { $0.id == id && ListViewSafety.isAvailable($0, in: modelContext) }) {
                    ListDestination(list: list) { open($0) }.equatable().styleTabBarVisibility()
                } else {
                    ContentUnavailableView("List Not Available", systemImage: "list.bullet",
                                           description: Text("It was deleted, archived or is no longer shared with you."))
                }
            }
        }
        .environment(actions)
        .modifier(GroupActionPrompts(request: $actions.request) { path = [] })
        .sheet(isPresented: $showNewGroup) { NewGroupSheet { open($0) } }
        .sheet(isPresented: $showNewProject) { ProjectSheet { project, _ in open(project) } }
        .onChange(of: openListID, initial: true) { _, id in
            guard let folder = HomeView.requestedList(id, in: modelContext), folder.isGroup else { return }
            openListID = ""
            selectedTab = .groups
            path = []
            open(folder)
        }
    }

    private func open(_ list: ClearList) {
        HomeFeedStore.shared.recordOpen(list.id)
        path.append(.list(list.id))
    }

    @ToolbarContentBuilder
    private func newButton(_ theme: Theme) -> some ToolbarContent {
        #if canImport(UIKit)
        if theme.style == .native {
            if isV2 {
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showNewProject = true } label: { BarIcon("New Project", systemImage: "checklist") }
                        .tint(theme.accent)
                        .accessibilityLabel("New Project")
                        .accessibilityIdentifier("groups-new-project")
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button { showNewGroup = true } label: { BarIcon("New Folder", systemImage: "plus") }
                    .tint(theme.accent)
                    .accessibilityLabel("New Folder")
                    .accessibilityIdentifier("groups-new")
            }
        } else if StyleBarPlacement.resolve(style: theme.style, verticalEdge: verticalBarEdge) == .bottom {
            if isV2 {
                ToolbarItem(placement: .topBarTrailing) {
                    StyleIconButton(systemName: "checklist", label: "New Project") { showNewProject = true }
                        .accessibilityIdentifier("groups-new-project")
                }
                .sharedBackgroundVisibility(.hidden)
            }
            ToolbarItem(placement: .topBarTrailing) {
                StyleIconButton(systemName: "plus", label: "New Folder") { showNewGroup = true }
                    .accessibilityIdentifier("groups-new")
            }
            .sharedBackgroundVisibility(.hidden)
        }
        #else
        ToolbarItem(placement: .automatic) { Button("New Folder") { showNewGroup = true } }
        if isV2 {
            ToolbarItem(placement: .automatic) { Button("New Project") { showNewProject = true } }
        }
        #endif
    }

    private func row(_ group: ClearList, _ theme: Theme) -> some View {
        let lists = GroupTree.lists(in: group.id, from: everyList).filter { !$0.isArchived && $0.isVisibleToCurrentAccount }
        let left = ItemPlaces.combined(lists.flatMap { $0.items.filter { !$0.isCrossedOut } }).left
        let people = engine.members(of: group.id).compactMap(\.displayName)
        let summary = "\(GroupTree.countText(lists.count)) · \(left) left"
        let perform: (GroupActionRules.Action) -> Void = { actions.request = GroupActionRequest(group: group, action: $0) }
        return HStack(spacing: 0) {
            Button { open(group) } label: {
                HStack(spacing: 12) {
                    Text(group.emoji).appFont(size: 26).accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 6) {
                            Circle().fill(theme.listBaseColor(group.accentColorHex)).frame(width: 10, height: 10)
                                .accessibilityHidden(true)
                            Text(group.name).appFont(size: 17, weight: .semibold).foregroundStyle(theme.text).lineLimit(2)
                        }
                        Text(summary).appFont(size: 13).foregroundStyle(theme.textSecondary)
                        if !lists.isEmpty {
                            Text(lists.prefix(3).map(\.name).joined(separator: ", "))
                                .appFont(size: 13).foregroundStyle(theme.textTertiary).lineLimit(1)
                        }
                    }
                    .multilineTextAlignment(.leading)
                    Spacer(minLength: 6)
                    if group.isSharedRemotely {
                        Label("\(max(people.count, 1))", systemImage: "person.2")
                            .appFont(size: 13)
                            .foregroundStyle(theme.textSecondary)
                            .accessibilityLabel(people.count == 1 ? "1 person" : "\(max(people.count, 1)) people")
                    }
                }
                .padding(.vertical, 14)
                .padding(.leading, 14)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("groups-row-\(group.name)")
            Menu { GroupActionButtons(group: group, perform: perform) } label: {
                Image(systemName: "ellipsis")
                    .appFont(size: 15, weight: .semibold)
                    .foregroundStyle(theme.textTertiary)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("More for \(group.name)")
            .accessibilityIdentifier("groups-menu-\(group.name)")
        }
        .styledCard()
        .contextMenu { GroupActionButtons(group: group, perform: perform) }
    }

    private func projectRow(_ project: ClearList, _ theme: Theme) -> some View {
        let summary = "\(project.projectKind.title) · \(project.checkedCount) of \(project.countedCount) done"
        return Button { open(project) } label: {
            HStack(spacing: 12) {
                Text(project.emoji).appFont(size: 26).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(project.name).appFont(size: 17, weight: .semibold).foregroundStyle(theme.text).lineLimit(2)
                    Text(summary).appFont(size: 13).foregroundStyle(theme.textSecondary)
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 6)
                Image(systemName: "chevron.right").appFont(size: 12).foregroundStyle(theme.textTertiary).accessibilityHidden(true)
            }
            .padding(14)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .styledCard()
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("groups-project-\(project.name)")
    }

    private func emptyState(_ theme: Theme) -> some View {
        VStack(spacing: 10) {
            Image(systemName: "folder").appFont(size: 36).foregroundStyle(theme.textTertiary).accessibilityHidden(true)
            Text("No Folders Yet").appFont(size: 22, weight: .bold).foregroundStyle(theme.text).multilineTextAlignment(.center)
                .accessibilityAddTraits(.isHeader)
            Text("Keep lists that belong together in one place. A folder is only yours until you share it.")
                .appFont(size: 15).foregroundStyle(theme.textSecondary).multilineTextAlignment(.center)
            Button { showNewGroup = true } label: {
                Label("New Folder", systemImage: "plus")
                    .appFont(size: 16, weight: .semibold)
                    .foregroundStyle(theme.onCTA)
                    .padding(.horizontal, 28)
                    .padding(.vertical, 14)
                    .background(theme.cta, in: Capsule())
            }
            .buttonStyle(.tactile)
            .padding(.top, 12)
            if isV2 {
                Button { showNewProject = true } label: {
                    Text("New Project")
                        .appFont(size: 15, weight: .medium)
                        .foregroundStyle(theme.accent)
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("groups-empty-new-project")
            }
        }
        .padding(.horizontal, 40)
    }
}
