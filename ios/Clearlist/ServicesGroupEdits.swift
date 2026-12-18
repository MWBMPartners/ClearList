//
//  ServicesGroupEdits.swift
//  Clearlist
//
//  The edits a person makes to a group (docs/groups/DESIGN.md D13-D17, §5.3): make one, rename it, archive it, delete
//  it. A group is a list whose `layout` is "group" (`ModelsGroups.swift`). Personal groups sync like personal lists
//  (CloudKit, and the Supabase backup, D38); a shared group's moves go through `SharedListSyncEngine`.
//
//  • ARCHIVING a group archives its root only: its lists show with it in the Archive and come back with it (D16).
//  • DELETING offers two choices (D17): keep its lists (they become ordinary top-level lists, with the rules they have),
//    or delete the group and its lists, each by the normal list delete.
//

import Foundation
import SwiftData

@MainActor
enum GroupEdits {
    nonisolated static let defaultEmoji = "📁"

    /// A new personal group. The caller saves.
    @discardableResult
    static func create(name: String, emoji: String = defaultEmoji, accentHex: String, in context: ModelContext) -> ClearList {
        let group = ClearList(name: name.trimmingCharacters(in: .whitespacesAndNewlines), emoji: emoji, listType: .general,
                              accentColorHex: accentHex)
        group.layout = GroupLayout.group
        AccountDataMigration.bindNewPersonalList(group)
        context.insert(group)
        return group
    }

    /// Puts personal `lists` into `group` (a personal group: a local change that goes up with the next backup).
    static func addPersonal(_ lists: [ClearList], to group: ClearList) {
        for list in lists where GroupTree.canMoveIn(list) {
            list.groupID = group.id
            list.rulesFollowGroup = true
            list.rules = group.rules
            list.markAsUpdated()
        }
    }

    /// Archiving a group archives its root only (D16).
    static func archive(_ group: ClearList, reason: String? = nil) {
        group.isArchived = true
        group.archiveReason = reason
        group.markAsUpdated()
    }

    /// Deletes `group`. `deletingLists`: each of its lists goes by the normal list delete first; otherwise they stay as
    /// the owner's top-level lists (D17). Returns the shared deletions' tasks so a caller can wait.
    @discardableResult
    static func delete(_ group: ClearList, deletingLists: Bool, among all: [ClearList], in context: ModelContext,
                       failed: @escaping (String) -> Void) -> [Task<Void, Never>] {
        var tasks: [Task<Void, Never>] = []
        for list in GroupTree.lists(in: group.id, from: all) {
            if deletingLists {
                if let task = ListDeletion.delete(list, in: context, failed: failed) { tasks.append(task) }
            } else {
                list.groupID = nil
                list.rulesFollowGroup = nil
            }
        }
        if let task = ListDeletion.delete(group, in: context, failed: failed) { tasks.append(task) }
        return tasks
    }
}
