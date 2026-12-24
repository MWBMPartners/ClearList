//
//  ViewsListRowActions.swift
//  Clearlist
//
//  What a list's row can do, the same on Lists and on a folder's page (docs/groups/DESIGN.md D47): its long-press menu,
//  its swipes, and the prompts behind them.
//
//  Identifiers: `row-move`, `row-remove`. Words are OWNER REVIEW.
//

import SwiftData
import SwiftUI

/// The lists the prompts are about, and the edits.
@MainActor
@Observable
final class ListRowActions {
    let deleter = ListDeleter()
    fileprivate(set) var archiving: ClearList?
    fileprivate(set) var clearing: ClearList?
    fileprivate(set) var moving: ClearList?
    /// Leaving a shared folder, which others lose it with.
    fileprivate(set) var leaving: ClearList?
    fileprivate var renaming: ClearList?
    fileprivate var isRenaming = false
    fileprivate var name = ""
    /// Told before a list is archived or deleted, so a screen showing it can close it.
    @ObservationIgnored fileprivate var isGoing: (ClearList) -> Void = { _ in }

    func rename(_ list: ClearList) {
        name = list.name
        renaming = list
        isRenaming = true
    }

    func delete(_ list: ClearList, in context: ModelContext) {
        guard !list.isPermanent else { return }
        isGoing(list)
        deleter.delete(list, in: context)
    }

    func archive(_ list: ClearList, reason: String?, in context: ModelContext) {
        archiving = nil
        guard ListViewSafety.isAvailable(list, in: context) else { return }
        isGoing(list)
        list.isArchived = true
        list.archiveReason = reason
        list.markAsUpdated()
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.impact(.light)
        #endif
    }

    fileprivate func clearCollected(_ list: ClearList, in context: ModelContext) {
        clearing = nil
        guard ListViewSafety.isAvailable(list, in: context), !list.isSharedViewer else { return }
        let engine = SharedListSyncEngine.shared
        withAnimation {
            _ = CollectedItems.clear(from: list, in: context, beforeDelete: { engine.itemWillBeDeleted($0, from: list) })
        }
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.notification(.success)
        #endif
    }

    fileprivate func takeOut(_ list: ClearList, in context: ModelContext) {
        leaving = nil
        Task {
            do {
                try await SharedListSyncEngine.shared.removeFromGroup(list)
                try? context.save()
            } catch { deleter.errorMessage = error.localizedDescription }
        }
    }

    /// Forgets lists that are gone: a saved deletion (here, by sync or CloudKit) leaves them unreadable.
    func forgetUnavailable(in context: ModelContext) {
        func isGone(_ list: ClearList?) -> Bool { list.map { !ListViewSafety.isAvailable($0, in: context) } ?? false }
        if isGone(archiving) { archiving = nil }
        if isGone(clearing) { clearing = nil }
        if isGone(moving) { moving = nil }
        if isGone(leaving) { leaving = nil }
        if isGone(renaming) {
            renaming = nil
            isRenaming = false
        }
    }

    /// The folder `list` shows in, on this device.
    static func folder(of list: ClearList, in context: ModelContext) -> ClearList? {
        list.folderIDs.lazy.compactMap { id in
            (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id })))?.first { $0.isGroup && !$0.isDeleted }
        }.first
    }

    /// Whether this person may take `list` out of `folder`: a shared folder's own lists are its admins' and their owner's to move.
    static func canTakeOut(_ list: ClearList, of folder: ClearList) -> Bool {
        list.groupID != folder.id || !folder.isSharedRemotely || list.shareRole == "owner"
            || SharedListSyncEngine.shared.itemActor(for: folder).isAdmin
    }
}

// MARK: - Menu

/// A list's long-press actions.
struct ListRowMenu: View {
    let list: ClearList
    let rows: ListRowActions
    @Environment(\.modelContext) private var modelContext

    var body: some View {
        if !list.isSharedViewer {
            Button { rows.rename(list) } label: { Label("Rename…", systemImage: "pencil") }
        }
        PinButton(list: list)
        if !list.isSharedViewer { PermanentButton(list: list) }
        folderButtons
        Divider()
        // Copy (the list stays) vs convert (the list becomes the template);
        // grouped only when both apply, so a lone action stays one tap.
        let canCopy = !list.items.isEmpty
        let canMove = !list.isSharedRemotely
        if canCopy && canMove {
            Menu {
                saveCopyAsTemplateButton
                moveToTemplatesButton
            } label: {
                Label("Template", systemImage: "square.on.square")
            }
        } else if canCopy {
            saveCopyAsTemplateButton
        } else if canMove {
            moveToTemplatesButton
        }
        if !list.isPermanent {
            Divider()
            // No "…": its dialog only confirms (the reason is optional).
            Button { withAnimation { rows.archiving = list } } label: { Label("Archive", systemImage: "archivebox") }
        }
        // The destructive ones, last and on their own.
        let canClear = !list.collectedItems.isEmpty && !list.isSharedViewer
            && (!list.isSharedRemotely || ItemRules.canClearTicked(SharedListSyncEngine.shared.itemActor(for: list), list.rules))
        if canClear || !list.isPermanent {
            Divider()
            if canClear {
                Button(role: .destructive) { rows.clearing = list } label: {
                    Label("Clear Collected (\(list.collectedItems.count))", systemImage: "checkmark.circle.badge.xmark")
                }
            }
            if !list.isPermanent {
                Button(role: .destructive) { withAnimation { rows.delete(list, in: modelContext) } } label: { Label("Delete", systemImage: "trash") }
            }
        }
    }

    @ViewBuilder private var folderButtons: some View {
        let folder = ListRowActions.folder(of: list, in: modelContext)
        let canTakeOut = folder.map { ListRowActions.canTakeOut(list, of: $0) } ?? true
        if canTakeOut && GroupTree.canMoveIn(list) {
            Button { rows.moving = list } label: { Label("Move to Folder…", systemImage: "folder.badge.plus") }
                .accessibilityIdentifier("row-move")
        }
        if let folder, canTakeOut {
            Button {
                // A shared folder's list says first who loses access (docs/groups/DESIGN.md §5.3 4).
                if folder.isSharedRemotely && list.groupID == folder.id { rows.leaving = list } else { rows.takeOut(list, in: modelContext) }
            } label: { Label("Remove from Folder", systemImage: "folder.badge.minus") }
                .accessibilityIdentifier("row-remove")
        }
    }

    private var saveCopyAsTemplateButton: some View {
        Button { withAnimation { _ = ListTemplates.saveAsTemplate(list, in: modelContext) } } label: {
            Label("Save Copy as Template", systemImage: "doc.on.doc")
        }
    }

    private var moveToTemplatesButton: some View {
        Button { withAnimation { markAsTemplate() } } label: { Label("Move to Templates", systemImage: "rectangle.stack.badge.plus") }
    }

    private func markAsTemplate() {
        for item in list.items where item.isChecked { item.toggleChecked() }
        list.leaveFolder()
        list.isTemplate = true
        list.isPinned = false
        list.isPermanent = false
        list.completedAt = nil
        list.markAsUpdated()
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.impact(.light)
        #endif
    }
}

private struct PinButton: View {
    let list: ClearList

    var body: some View {
        Button {
            withAnimation {
                list.isPinned.toggle()
                list.markAsUpdated()
            }
        } label: {
            Label(list.isPinned ? "Unpin" : "Pin", systemImage: list.isPinned ? "pin.slash.fill" : "pin.fill")
        }
    }
}

private struct PermanentButton: View {
    let list: ClearList

    var body: some View {
        Button {
            withAnimation {
                list.isPermanent.toggle()
                list.markAsUpdated()
            }
        } label: {
            // Not "Lock", which read as if the list couldn't be changed.
            Label(list.isPermanent ? "Remove Permanent" : "Make Permanent", systemImage: list.isPermanent ? "lock.open.fill" : "lock.fill")
        }
    }
}

// MARK: - Swipes and prompts

extension View {
    /// Swipe right to pin or keep, left to delete (all the way, with Undo) or archive; long press for the rest.
    func listRowActions(_ list: ClearList, _ rows: ListRowActions) -> some View { modifier(ListRowGestures(list: list, rows: rows)) }

    /// The prompts behind every row's actions, once per page (which also shows `listDeletionUndo(rows.deleter)`). `isGoing`: a
    /// list is about to be archived or deleted.
    func listRowPrompts(_ rows: ListRowActions, isGoing: @escaping (ClearList) -> Void = { _ in }) -> some View {
        modifier(ListRowPrompts(rows: rows)).onAppear { rows.isGoing = isGoing }
    }
}

private struct ListRowGestures: ViewModifier {
    let list: ClearList
    let rows: ListRowActions
    @Environment(\.modelContext) private var modelContext

    func body(content: Content) -> some View {
        content
            .swipeActions(edge: .leading, allowsFullSwipe: true) {
                PinButton(list: list).tint(list.isPinned ? .gray : .orange)
                if !list.isSharedViewer { PermanentButton(list: list).tint(.teal) }
            }
            .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                if !list.isPermanent {
                    // Not role: .destructive — SwiftUI's own row removal leaves a row restored by Undo unswipeable.
                    Button { withAnimation { rows.delete(list, in: modelContext) } } label: { Label("Delete", systemImage: "trash") }
                        .tint(.red)
                    Button { withAnimation { rows.archiving = list } } label: { Label("Archive", systemImage: "archivebox") }
                        .tint(Color(hex: "#636366"))
                }
            }
            .contextMenu { WhenShown { ListRowMenu(list: list, rows: rows) } }
    }
}

private struct ListRowPrompts: ViewModifier {
    @Bindable var rows: ListRowActions
    @Environment(\.modelContext) private var modelContext

    private func presented(_ list: ReferenceWritableKeyPath<ListRowActions, ClearList?>) -> Binding<Bool> {
        Binding { rows[keyPath: list] != nil } set: { if !$0 { rows[keyPath: list] = nil } }
    }

    /// Prompts act on a list chosen earlier, which sync may have deleted since.
    private var renamesTemplate: Bool {
        rows.renaming.map { ListViewSafety.isAvailable($0, in: modelContext) && $0.isTemplate } ?? false
    }

    func body(content: Content) -> some View {
        content
            .confirmationDialog("Archive \u{201C}\(rows.archiving?.name ?? "")\u{201D}?", isPresented: presented(\.archiving), titleVisibility: .visible) {
                ForEach(ClearList.archiveReasons, id: \.self) { reason in Button(reason) { archive(reason) } }
                Button("Archive") { archive(nil) }
                Button("Cancel", role: .cancel) { rows.archiving = nil }
            } message: {
                Text("Choose a reason (optional) — helps you organise your archive.")
            }
            .alert(renamesTemplate ? "Rename Template" : "Rename List", isPresented: $rows.isRenaming) {
                TextField(renamesTemplate ? "Template name" : "List name", text: $rows.name)
                Button("Save", action: rename)
                Button("Cancel", role: .cancel) {}
            }
            .confirmationDialog("Clear Collected Items from \u{201C}\(rows.clearing?.name ?? "")\u{201D}?", isPresented: presented(\.clearing),
                                titleVisibility: .visible) {
                Button("Clear \(rows.clearing?.collectedItems.count ?? 0) Collected", role: .destructive) {
                    if let list = rows.clearing { rows.clearCollected(list, in: modelContext) }
                }
                Button("Cancel", role: .cancel) { rows.clearing = nil }
            } message: {
                Text(rows.clearing?.isProject == true
                     ? "Items you still need stay on the list. This is a project: ticked tasks also leave its progress."
                     : "Items you still need stay on the list.")
            }
            .sheet(item: $rows.moving) { MoveToGroupSheet(list: $0) }
            .confirmationDialog("Remove from Folder?", isPresented: presented(\.leaving), titleVisibility: .visible) {
                Button("Remove from Folder", role: .destructive) {
                    if let list = rows.leaving { rows.takeOut(list, in: modelContext) }
                }
                Button("Cancel", role: .cancel) { rows.leaving = nil }
            } message: {
                Text(rows.leaving.map { GroupTree.moveOutNotice(groupName: ListRowActions.folder(of: $0, in: modelContext)?.name ?? "the folder") } ?? "")
            }
    }

    private func archive(_ reason: String?) {
        if let list = rows.archiving { rows.archive(list, reason: reason, in: modelContext) }
    }

    private func rename() {
        let name = rows.name.trimmingCharacters(in: .whitespaces)
        guard let list = rows.renaming, ListViewSafety.isAvailable(list, in: modelContext), !name.isEmpty else { return }
        let old = list.name
        list.name = name
        ListAboutReader.shared.renamed(list, from: old)
        list.markAsUpdated()
    }
}
