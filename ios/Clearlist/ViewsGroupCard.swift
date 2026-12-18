//
//  ViewsGroupCard.swift
//  Clearlist
//
//  The group on Home (docs/groups/DESIGN.md §5.3 1; scope 3): a card with the group's emoji, name, list count and, when
//  it is shared, its people; a chevron expands and collapses it (the state is saved on this device). Its lists show
//  inside as the ordinary list rows. Lists without a group are drawn as before.
//
//  Identifiers: `group-card-<name>`, `group-toggle-<name>`, `group-open-<name>`.
//

import SwiftUI
import SwiftData

struct GroupCard<Row: View>: View {
    let group: ClearList
    let lists: [ClearList]
    /// Names of the people the group is shared with (avatars); empty for a personal group.
    var people: [String] = []
    var onOpen: () -> Void = {}
    @ViewBuilder var row: (ClearList) -> Row

    @AppStorage private var expanded: Bool
    /// This card holds the group's realtime channel while it is open, so lists added by others appear live (§5.2).
    @State private var holdsChannel = false

    init(group: ClearList, lists: [ClearList], people: [String] = [], onOpen: @escaping () -> Void = {},
         @ViewBuilder row: @escaping (ClearList) -> Row) {
        self.group = group
        self.lists = lists
        self.people = people
        self.onOpen = onOpen
        self.row = row
        _expanded = AppStorage(wrappedValue: true, "clearlist.groupExpanded.\(group.id.uuidString.lowercased())")
    }

    var body: some View {
        let theme = Theme.current
        let colors = theme.listColors(group.accentColorHex)
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                Button(action: onOpen) {
                    HStack(spacing: 12) {
                        Text(group.emoji).appFont(size: 24).accessibilityHidden(true)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(group.name)
                                .appFont(size: 17, weight: .semibold)
                                .foregroundStyle(theme.text)
                                .lineLimit(1)
                            Text(GroupTree.countText(lists.count))
                                .appFont(size: 12)
                                .foregroundStyle(theme.textSecondary)
                        }
                        Spacer(minLength: 6)
                        if !people.isEmpty {
                            HStack(spacing: -8) {
                                ForEach(Array(people.prefix(3).enumerated()), id: \.offset) { _, name in
                                    AvatarCircle(name: name, colorHex: Collaborator.avatarColorHex(for: name), size: 22)
                                        .overlay(Circle().stroke(theme.surface, lineWidth: 1.5))
                                }
                            }
                        }
                    }
                    .frame(minHeight: 52)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("\(group.name), \(GroupTree.countText(lists.count))")
                .accessibilityHint("Opens the group")
                .accessibilityIdentifier("group-open-\(group.name)")
                Button {
                    withAnimation(.easeInOut(duration: 0.2)) { expanded.toggle() }
                } label: {
                    Image(systemName: "chevron.down")
                        .appFont(size: 14, weight: .semibold)
                        .foregroundStyle(colors.ink)
                        .rotationEffect(.degrees(expanded ? 0 : -90))
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(expanded ? "Collapse \(group.name)" : "Expand \(group.name)")
                .accessibilityIdentifier("group-toggle-\(group.name)")
            }
            .padding(.leading, 14)
            .padding(.trailing, 4)

            if expanded && !lists.isEmpty {
                Rectangle().fill(theme.separator).frame(height: 1)
                VStack(spacing: 0) {
                    ForEach(lists, id: \.persistentModelID) { list in
                        row(list)
                        if list.persistentModelID != lists.last?.persistentModelID {
                            Rectangle().fill(theme.separator).frame(height: 1).padding(.leading, 14)
                        }
                    }
                }
            }
        }
        .styledCard()
        .accessibilityIdentifier("group-card-\(group.name)")
        .onAppear { syncChannel() }
        .onChange(of: expanded) { _, _ in syncChannel() }
        .onChange(of: group.isSharedRemotely) { _, _ in syncChannel() }
        .onDisappear { setChannel(false) }
    }

    private func syncChannel() { setChannel(expanded && group.isSharedRemotely && group.shareRole != "revoked") }

    private func setChannel(_ wanted: Bool) {
        guard wanted != holdsChannel else { return }
        holdsChannel = wanted
        if wanted { SharedListSyncEngine.shared.subscribe(to: group) } else { SharedListSyncEngine.shared.unsubscribe(from: group.id) }
    }
}
