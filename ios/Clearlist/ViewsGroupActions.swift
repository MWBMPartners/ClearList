//
//  ViewsGroupActions.swift
//  Clearlist
//
//  The Folders tab's actions on a folder (ClearList V2 G7): colour, rename, people (which is where ownership is handed
//  over), archive, leave and delete. The edits are V1's (`GroupEdits`, the sync engine); the last three ask first.
//
//  Identifiers: `group-action-<colour|rename|people|archive|leave|delete>`, `group-colour-done`, `group-leave-confirm`,
//  `group-archive-confirm`, `group-delete-keep`, `group-delete-all`. Words are OWNER REVIEW.
//

import SwiftData
import SwiftUI

/// The menu's buttons for one group, for both the row's "more" button and its long press.
struct GroupActionButtons: View {
    let group: ClearList
    let perform: (GroupActionRules.Action) -> Void
    @ObservedObject private var engine = SharedListSyncEngine.shared

    var body: some View {
        let actor = engine.itemActor(for: group)
        let actions = GroupActionRules.actions(isShared: group.isSharedRemotely, role: group.shareRole, isAdmin: actor.isAdmin,
                                               membershipAvailable: engine.membershipAvailable)
        ForEach(actions, id: \.self) { action in
            Button(role: action == .leave || action == .delete ? .destructive : nil) { perform(action) } label: {
                Label(title(action), systemImage: symbol(action))
            }
            .accessibilityIdentifier("group-action-\(action.rawValue)")
        }
    }

    private func title(_ action: GroupActionRules.Action) -> String {
        switch action {
        case .colour: "Change Colour…"
        case .rename: "Rename…"
        case .people: group.isSharedRemotely ? "People and Sharing" : "Share Folder"
        case .archive: "Archive…"
        case .leave: "Leave Folder…"
        case .delete: "Delete…"
        }
    }

    private func symbol(_ action: GroupActionRules.Action) -> String {
        switch action {
        case .colour: "paintpalette"
        case .rename: "pencil"
        case .people: "person.2"
        case .archive: "archivebox"
        case .leave: "rectangle.portrait.and.arrow.right"
        case .delete: "trash"
        }
    }
}

/// The action chosen for a group.
struct GroupActionRequest {
    let group: ClearList
    let action: GroupActionRules.Action
}

/// The Folders tab's, which a folder's page asks through: the prompts stay when the page goes with its folder.
@Observable
final class FolderActions {
    var request: GroupActionRequest?
}

/// The prompts and sheets behind a `GroupActionRequest`.
struct GroupActionPrompts: ViewModifier {
    @Binding var request: GroupActionRequest?
    /// The group is about to go: archived, left or deleted.
    let onGoing: () -> Void

    @Environment(\.modelContext) private var modelContext
    @Query private var everyList: [ClearList]
    @State private var renaming: ClearList?
    @State private var name = ""
    @State private var colouring: ClearList?
    @State private var sharing: ClearList?
    @State private var archiving: ClearList?
    @State private var leaving: ClearList?
    /// Asked for, or the sole owner's way out.
    @State private var deleting: ClearList?
    @State private var deleteMessage = ""
    @State private var leaveMessage = ""
    @State private var errorText: String?

    private var engine: SharedListSyncEngine { SharedListSyncEngine.shared }

    private func isAvailable(_ group: ClearList) -> Bool { ListViewSafety.isAvailable(group, in: modelContext) }

    func body(content: Content) -> some View {
        content
            .onChange(of: request?.group.id) { start() }
            .alert("Rename Folder", isPresented: presented($renaming)) {
                TextField("Folder name", text: $name)
                Button("Save") {
                    let trimmed = name.trimmingCharacters(in: .whitespaces)
                    if let group = renaming, isAvailable(group), !trimmed.isEmpty {
                        group.name = trimmed
                        save(group)
                    }
                }
                Button("Cancel", role: .cancel) {}
            }
            .sheet(item: $colouring) { group in
                GroupColourSheet(initial: group.accentColorHex) { hex in
                    guard isAvailable(group), hex != group.accentColorHex else { return }
                    group.accentColorHex = hex
                    save(group)
                }
            }
            .sheet(item: $sharing) { ShareListSheet(list: $0) }
            .confirmationDialog("Archive “\(archiving?.name ?? "")”?", isPresented: presented($archiving), titleVisibility: .visible) {
                Button("Archive") {
                    if let group = archiving, isAvailable(group) {
                        onGoing()
                        GroupEdits.archive(group)
                        try? modelContext.save()
                    }
                }
                .accessibilityIdentifier("group-archive-confirm")
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(GroupActionRules.archiveMessage(isShared: archiving?.isSharedRemotely == true))
            }
            .confirmationDialog("Leave “\(leaving?.name ?? "")”?", isPresented: presented($leaving), titleVisibility: .visible) {
                Button("Leave Folder", role: .destructive) {
                    if let group = leaving {
                        onGoing()
                        leave(group)
                    }
                }
                .accessibilityIdentifier("group-leave-confirm")
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(leaveMessage)
            }
            .confirmationDialog("Delete “\(deleting?.name ?? "")”?", isPresented: presented($deleting), titleVisibility: .visible) {
                let count = deleting.map { GroupTree.lists(in: $0.id, from: everyList).count } ?? 0
                Button(count == 0 ? "Delete Folder" : "Delete Folder, Keep Lists", role: count == 0 ? .destructive : nil) { delete(withLists: false) }
                    .accessibilityIdentifier("group-delete-keep")
                if count > 0 {
                    Button("Delete Folder and Its \(count) \(count == 1 ? "List" : "Lists")", role: .destructive) { delete(withLists: true) }
                        .accessibilityIdentifier("group-delete-all")
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(deleteMessage)
            }
            .alert("Couldn't Do That", isPresented: presented($errorText)) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(errorText ?? "")
            }
    }

    private func presented<T>(_ value: Binding<T?>) -> Binding<Bool> {
        Binding(get: { value.wrappedValue != nil }, set: { if !$0 { value.wrappedValue = nil } })
    }

    private func start() {
        guard let chosen = request else { return }
        request = nil
        let group = chosen.group
        guard isAvailable(group) else { return }
        switch chosen.action {
        case .colour: colouring = group
        case .rename:
            name = group.name
            renaming = group
        case .people: sharing = group
        case .archive: archiving = group
        case .leave: askToLeave(group)
        case .delete: askToDelete(group, GroupActionRules.deleteMessage(isShared: GroupTree.lists(in: group.id, from: everyList).contains(where: \.isSharedRemotely)))
        }
    }

    private func askToDelete(_ group: ClearList, _ message: String) {
        deleteMessage = message
        deleting = group
    }

    private func delete(withLists: Bool) {
        guard let group = deleting, isAvailable(group) else { return }
        onGoing()
        GroupEdits.delete(group, deletingLists: withLists, among: everyList, in: modelContext) { errorText = $0 }
        try? modelContext.save()
    }

    private func save(_ group: ClearList) {
        group.markAsUpdated()
        try? modelContext.save()
    }

    /// An owner's leave reads the members first, so the prompt names who would take over.
    private func askToLeave(_ group: ClearList) {
        guard group.shareRole == "owner" else {
            leaveMessage = GroupActionRules.memberLeaveMessage
            leaving = group
            return
        }
        Task {
            do { try await engine.refreshMembers(listID: group.id) } catch {
                errorText = "Check your connection and try again."
                return
            }
            guard isAvailable(group) else { return }
            let state = engine.membersState(of: group.id)
            switch MembershipRules.leave(state: state, available: engine.membershipAvailable == true, isOwner: true) {
            case .available:
                leaveMessage = GroupActionRules.ownerLeaveMessage(successor: state?.successor?.displayName ?? "Someone")
                leaving = group
            case .deletes: askToDelete(group, GroupActionRules.soleOwnerMessage)
            case .hidden, .viaGroup:
                errorText = "You own this folder. To stop sharing it, open People and Sharing."
            }
        }
    }

    private func leave(_ group: ClearList) {
        Task {
            guard isAvailable(group) else { return }
            do {
                try await engine.leaveList(group)
                try? modelContext.save()
            } catch let error as MembershipError where error.refusal == .soleMember {
                askToDelete(group, GroupActionRules.soleOwnerMessage)
            } catch {
                errorText = error.localizedDescription
            }
        }
    }
}

/// The colour swatches the group was made with.
private struct GroupColourSheet: View {
    let onSave: (String) -> Void
    @State private var hex: String
    @Environment(\.dismiss) private var dismiss

    init(initial: String, onSave: @escaping (String) -> Void) {
        self.onSave = onSave
        _hex = State(initialValue: initial)
    }

    var body: some View {
        NavigationStack {
            List {
                Section { ColorSwatchRow(selectedHex: $hex) }.styledRow()
            }
            .styledList()
            .navigationTitle("Colour")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") {
                        onSave(hex)
                        dismiss()
                    }
                    .accessibilityIdentifier("group-colour-done")
                }
            }
        }
        .appStyled()
        .presentationDetents([.medium])
    }
}
