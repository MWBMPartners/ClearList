//
//  ViewsNewGroupSheet.swift
//  Clearlist
//
//  New Group and Move to Group (docs/groups/DESIGN.md §5.3 2, 4; scope 3, 9): name, emoji and colour, then "Add lists"
//  (a multi-select of eligible top-level lists: not trips, groups or grouped lists; in a shared group not lists with
//  bills). Moving one list asks first what the move means for the people involved. Words are OWNER REVIEW.
//
//  Identifiers: `new-group-name`, `new-group-create`, `new-group-cancel`, `group-add-list-<name>`, `group-add-done`,
//  `move-to-group-<name>`, `move-confirm`, `move-notice`.
//

import SwiftUI
import SwiftData

/// The eligible lists, as the picker shows them.
struct AddListsPicker: View {
    let candidates: [ClearList]
    @Binding var chosen: Set<UUID>

    var body: some View {
        let theme = Theme.current
        Section {
            if candidates.isEmpty {
                Text("No lists to add.")   // OWNER REVIEW
                    .appFont(size: 15)
                    .foregroundStyle(theme.textSecondary)
                    .frame(minHeight: 44)
            }
            ForEach(candidates, id: \.persistentModelID) { list in
                Button {
                    if chosen.contains(list.id) { chosen.remove(list.id) } else { chosen.insert(list.id) }
                } label: {
                    HStack(spacing: 12) {
                        Text(list.emoji).appFont(size: 20).accessibilityHidden(true)
                        Text(list.name).appFont(size: 16).foregroundStyle(theme.text).lineLimit(1)
                        Spacer(minLength: 6)
                        Image(systemName: chosen.contains(list.id) ? "checkmark.circle.fill" : "circle")
                            .foregroundStyle(chosen.contains(list.id) ? theme.accent : theme.textTertiary)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(chosen.contains(list.id) ? .isSelected : [])
                .accessibilityIdentifier("group-add-list-\(list.name)")
            }
        } header: {
            StyleSectionTitle(title: "Add lists")
        }
        .styledRow()
    }
}

struct NewGroupSheet: View {
    var onCreate: (ClearList) -> Void = { _ in }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @Query(filter: #Predicate<ClearList> { !$0.isArchived && !$0.isTemplate && $0.parentListID == nil })
    private var lists: [ClearList]

    @State private var name = ""
    @State private var emoji = GroupEdits.defaultEmoji
    @State private var colorHex = "#007AFF"
    @State private var chosen: Set<UUID> = []

    private var candidates: [ClearList] {
        lists.filter { GroupTree.canMoveIn($0) && $0.isVisibleToCurrentAccount && $0.shareRole != "revoked" && !$0.isSharedViewer }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            List {
                Section {
                    HStack(spacing: 12) {
                        Text(emoji).appFont(size: 28)
                        TextField("Group name", text: $name)
                            .appFont(size: 17)
                            .accessibilityIdentifier("new-group-name")
                    }
                    .frame(minHeight: 44)
                    ColorSwatchRow(selectedHex: $colorHex)
                } header: {
                    StyleSectionTitle(title: "New group")   // OWNER REVIEW
                } footer: {
                    Text("A group holds several lists, for an event or a family.")   // OWNER REVIEW
                }
                .styledRow()
                AddListsPicker(candidates: candidates, chosen: $chosen)
            }
            .styledList()
            .navigationTitle("New Group")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("new-group-cancel")
                }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Create", systemImage: "checkmark") { create() }
                        .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityIdentifier("new-group-create")
                }
            }
        }
        .tint(theme.accent)
    }

    private func create() {
        let group = GroupEdits.create(name: name, emoji: emoji, accentHex: colorHex, in: modelContext)
        GroupEdits.addPersonal(candidates.filter { chosen.contains($0.id) }, to: group)
        try? modelContext.save()
        onCreate(group)
        dismiss()
    }
}

/// "Move to Group…": a picker of the groups where the person is the owner or an admin, with the confirmation first.
struct MoveToGroupSheet: View {
    let list: ClearList
    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query(filter: #Predicate<ClearList> { !$0.isArchived && $0.parentListID == nil }) private var lists: [ClearList]
    @State private var target: ClearList?
    @State private var working = false
    @State private var errorText: String?

    /// The groups this person may add to: their own, or one they administer.
    private var groups: [ClearList] {
        GroupTree.groups(in: lists).filter { $0.isVisibleToCurrentAccount && (!$0.isSharedRemotely || engine.itemActor(for: $0).isAdmin) }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            List {
                if let errorText {
                    Section { Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText) }.styledRow()
                }
                Section {
                    if groups.isEmpty {
                        Text("You have no groups yet.").appFont(size: 15).foregroundStyle(theme.textSecondary).frame(minHeight: 44)   // OWNER REVIEW
                    }
                    ForEach(groups, id: \.persistentModelID) { group in
                        Button { target = group } label: {
                            HStack(spacing: 12) {
                                Text(group.emoji).appFont(size: 20).accessibilityHidden(true)
                                Text(group.name).appFont(size: 16).foregroundStyle(theme.text)
                                Spacer(minLength: 6)
                                if target?.id == group.id { Image(systemName: "checkmark").foregroundStyle(theme.accent) }
                            }
                            .frame(minHeight: 44)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("move-to-group-\(group.name)")
                    }
                } header: {
                    StyleSectionTitle(title: "Move to group")
                } footer: {
                    if let target, let notice = notice(for: target) {
                        Text(notice).accessibilityIdentifier("move-notice")
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Move to Group")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Move", systemImage: "checkmark") { move() }
                        .disabled(target == nil || working)
                        .accessibilityIdentifier("move-confirm")
                }
            }
        }
        .tint(theme.accent)
    }

    private func notice(for group: ClearList) -> String? {
        let ownerName = engine.members(of: group.id).first { $0.userId.lowercased() == group.shareOwnerId?.lowercased() }?.displayName
        let mine = group.isSharedRemotely && group.shareRole != "owner" && !list.isSharedRemotely || list.shareRole == "owner" && group.shareRole != "owner" && group.isSharedRemotely
        return GroupTree.moveInNotice(groupName: group.name, isShared: group.isSharedRemotely, ownerName: ownerName, mineToGive: mine)
    }

    private func move() {
        guard let target else { return }
        working = true
        errorText = nil
        Task {
            do {
                try await engine.moveList(list, into: target)
                try? modelContext.save()
                dismiss()
            } catch { errorText = error.localizedDescription }
            working = false
        }
    }
}

/// A row of accent colours for a group.
struct ColorSwatchRow: View {
    @Binding var selectedHex: String
    private static let choices = ["#007AFF", "#34C759", "#FF9500", "#FF2D55", "#5856D6", "#AF52DE", "#00C7BE", "#8E8E93"]

    var body: some View {
        HStack(spacing: 10) {
            ForEach(Self.choices, id: \.self) { hex in
                Button { selectedHex = hex } label: {
                    Circle()
                        .fill(Color(hex: hex))
                        .frame(width: 28, height: 28)
                        .overlay {
                            if selectedHex == hex {
                                Image(systemName: "checkmark").font(.app(size: 11, weight: .bold)).foregroundStyle(.white)
                            }
                        }
                        .frame(minWidth: 32, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(hex)
                .accessibilityAddTraits(selectedHex == hex ? .isSelected : [])
            }
        }
    }
}

/// Home's two group dialogs, as one modifier so Home's own modifier chain stays short enough to type-check: the move
/// picker, and the group delete's two choices (docs/groups/DESIGN.md D17).
struct GroupHomeModals: ViewModifier {
    @Binding var listToMove: ClearList?
    @Binding var groupToDelete: ClearList?
    @Binding var listToRemove: ClearList?
    var memberCount: (ClearList) -> Int
    var groupName: (ClearList) -> String
    var onDelete: (ClearList, Bool) -> Void
    var onRemove: (ClearList) -> Void

    func body(content: Content) -> some View {
        content
            .sheet(item: $listToMove) { list in MoveToGroupSheet(list: list) }
            .confirmationDialog("Remove from Group?", isPresented: Binding(get: { listToRemove != nil }, set: { if !$0 { listToRemove = nil } }),
                                titleVisibility: .visible) {
                if let list = listToRemove {
                    Button("Remove from Group", role: .destructive) { onRemove(list) }
                }
                Button("Cancel", role: .cancel) { listToRemove = nil }
            } message: {
                Text(listToRemove.map { GroupTree.moveOutNotice(groupName: groupName($0)) } ?? "")
            }
            .confirmationDialog("Delete \(groupToDelete?.name ?? "Group")?",
                                isPresented: Binding(get: { groupToDelete != nil }, set: { if !$0 { groupToDelete = nil } }),
                                titleVisibility: .visible) {
                if let group = groupToDelete {
                    let count = memberCount(group)
                    Button("Delete Group, Keep Its Lists") { onDelete(group, false) }   // OWNER REVIEW
                    if count > 0 {
                        Button("Delete Group and Its \(count) \(count == 1 ? "List" : "Lists")", role: .destructive) {
                            onDelete(group, true)
                        }
                    }
                }
                Button("Cancel", role: .cancel) { groupToDelete = nil }
            } message: {
                Text("Keeping its lists puts them back on Lists with the rules they have now.")   // OWNER REVIEW
            }
    }
}
