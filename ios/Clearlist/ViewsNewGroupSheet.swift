//
//  ViewsNewGroupSheet.swift
//  Clearlist
//
//  New Folder and Move to Folder (docs/groups/DESIGN.md §5.3 2, 4; §10; scope 3, 9): name, emoji and colour, then "Add
//  lists" (a multi-select of the lists in no folder). Moving one list says first what the move means for the people
//  involved, and can make the folder. Words are OWNER REVIEW.
//
//  Identifiers: `new-group-name`, `new-group-create`, `new-group-cancel`, `group-add-list-<name>`, `group-add-done`,
//  `move-to-group-<name>`, `move-new-folder`, `move-confirm`, `move-notice`.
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
    /// The list the folder is being made for, which `onCreate` moves in.
    var moving: ClearList? = nil
    var onCreate: (ClearList) -> Void = { _ in }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @Query private var lists: [ClearList]

    @State private var name = ""
    @State private var emoji = GroupEdits.defaultEmoji
    @State private var colorHex = "#007AFF"
    @State private var chosen: Set<UUID> = []

    private var candidates: [ClearList] { GroupTree.standalone(lists).filter { $0.id != moving?.id } }

    var body: some View {
        let theme = Theme.current
        NavigationStack {
            List {
                Section {
                    HStack(spacing: 12) {
                        Text(emoji).appFont(size: 28)
                        TextField("Folder name", text: $name)
                            .appFont(size: 17)
                            .accessibilityIdentifier("new-group-name")
                    }
                    .frame(minHeight: 44)
                    ColorSwatchRow(selectedHex: $colorHex)
                } header: {
                    StyleSectionTitle(title: "New folder")   // OWNER REVIEW
                } footer: {
                    Text(moving.map { "\u{201C}\($0.name)\u{201D} goes in it. A folder is only yours until you share it." }   // OWNER REVIEW
                        ?? "Keep lists that belong together in one place. A folder is only yours until you share it.")
                }
                .styledRow()
                AddListsPicker(candidates: candidates, chosen: $chosen)
            }
            .styledList()
            .navigationTitle("New Folder")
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

/// "Move to Folder…": the folders where the person is the owner or an admin, or a new one, with the confirmation first.
struct MoveToGroupSheet: View {
    let list: ClearList
    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var engine = SharedListSyncEngine.shared
    @Query(filter: #Predicate<ClearList> { !$0.isArchived && $0.parentListID == nil }) private var lists: [ClearList]
    @State private var target: ClearList?
    @State private var showNewFolder = false
    @State private var working = false
    @State private var errorText: String?

    private var current: ClearList? { ListRowActions.folder(of: list, in: modelContext) }

    /// The folders this person may add to, but the one it is in: their own, or one they administer.
    private var groups: [ClearList] {
        let current = current?.id
        return GroupTree.groups(in: lists)
            .filter { $0.id != current && $0.isVisibleToCurrentAccount && (!$0.isSharedRemotely || engine.itemActor(for: $0).isAdmin) }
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
                    Button { showNewFolder = true } label: {
                        Label("New Folder…", systemImage: "folder.badge.plus").foregroundStyle(theme.accent)
                    }
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("move-new-folder")
                } header: {
                    StyleSectionTitle(title: "Move \u{201C}\(list.name)\u{201D} to")
                } footer: {
                    if let target, let notice = notice(for: target) {
                        Text(notice).accessibilityIdentifier("move-notice")
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Move to Folder")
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
        .sheet(isPresented: $showNewFolder) {
            NewGroupSheet(moving: list) {
                target = $0
                move()
            }
        }
    }

    private func notice(for group: ClearList) -> String? {
        let out = current.flatMap { $0.isSharedRemotely && list.groupID == $0.id ? GroupTree.moveOutNotice(groupName: $0.name) : nil }
        let notices = [out, GroupTree.moveInNotice(into: group, of: list, ownerName: ownerName(of: group))].compactMap(\.self)
        return notices.isEmpty ? nil : notices.joined(separator: " ")
    }

    private func ownerName(of group: ClearList) -> String? {
        engine.members(of: group.id).first { $0.userId.lowercased() == group.shareOwnerId?.lowercased() }?.displayName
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
