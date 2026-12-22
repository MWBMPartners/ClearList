//
//  ViewsGroupActions.swift
//  Clearlist
//
//  The Groups tab's actions on a group (ClearList V2 G7): colour, rename, people (which is where ownership is handed
//  over), archive and leave. The edits are V1's (`GroupEdits`, the sync engine); archive and leave ask first.
//
//  Identifiers: `group-action-<colour|rename|people|archive|leave>`, `group-colour-done`, `group-leave-confirm`,
//  `group-archive-confirm`. Words are OWNER REVIEW.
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
            Button(role: action == .leave ? .destructive : nil) { perform(action) } label: {
                Label(title(action), systemImage: symbol(action))
            }
            .accessibilityIdentifier("group-action-\(action.rawValue)")
        }
    }

    private func title(_ action: GroupActionRules.Action) -> String {
        switch action {
        case .colour: "Change Colour…"
        case .rename: "Rename…"
        case .people: group.isSharedRemotely ? "People and Sharing" : "Share Group"
        case .archive: "Archive…"
        case .leave: "Leave Group…"
        }
    }

    private func symbol(_ action: GroupActionRules.Action) -> String {
        switch action {
        case .colour: "paintpalette"
        case .rename: "pencil"
        case .people: "person.2"
        case .archive: "archivebox"
        case .leave: "rectangle.portrait.and.arrow.right"
        }
    }
}

/// The action chosen for a group.
struct GroupActionRequest {
    let group: ClearList
    let action: GroupActionRules.Action
}

/// The prompts and sheets behind a `GroupActionRequest`.
struct GroupActionPrompts: ViewModifier {
    @Binding var request: GroupActionRequest?

    @Environment(\.modelContext) private var modelContext
    @Query private var everyList: [ClearList]
    @State private var renaming: ClearList?
    @State private var name = ""
    @State private var colouring: ClearList?
    @State private var sharing: ClearList?
    @State private var archiving: ClearList?
    @State private var leaving: ClearList?
    /// The sole owner's way out: delete the group, keeping its lists.
    @State private var deleting: ClearList?
    @State private var leaveMessage = ""
    @State private var errorText: String?

    private var engine: SharedListSyncEngine { SharedListSyncEngine.shared }

    private func isAvailable(_ group: ClearList) -> Bool { ListViewSafety.isAvailable(group, in: modelContext) }

    func body(content: Content) -> some View {
        content
            .onChange(of: request?.group.id) { start() }
            .alert("Rename Group", isPresented: presented($renaming)) {
                TextField("Group name", text: $name)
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
                Button("Leave Group", role: .destructive) {
                    if let group = leaving { leave(group) }
                }
                .accessibilityIdentifier("group-leave-confirm")
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(leaveMessage)
            }
            .confirmationDialog("Delete “\(deleting?.name ?? "")”?", isPresented: presented($deleting), titleVisibility: .visible) {
                Button("Delete Group, Keep Lists", role: .destructive) {
                    if let group = deleting, isAvailable(group) {
                        GroupEdits.delete(group, deletingLists: false, among: everyList, in: modelContext) { errorText = $0 }
                        try? modelContext.save()
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text(GroupActionRules.soleOwnerMessage)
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
        }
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
            case .deletes: deleting = group
            case .hidden, .viaGroup:
                errorText = "You own this group. To stop sharing it, open People and Sharing."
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
                deleting = group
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
