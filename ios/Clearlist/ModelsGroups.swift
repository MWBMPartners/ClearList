//
//  ModelsGroups.swift
//  Clearlist
//
//  List groups, item rules and List Rules (docs/groups/DESIGN.md §2, §5; scope lines 1-26).
//
//  • A GROUP is a list whose `layout` is "group" (D1); a list joins it through `groupID`, not `parentListID`.
//    Groups are one level deep, hold no trips, and a list is in at most one group (D2).
//  • LIST RULES are five switches on the list (or the group, which every list in it follows by default, D29-D31).
//    `ItemRules` is the one place that decides what a person may do with an item (D20, D32): the screens use it to
//    hide or disable what the server would refuse, the sync engine uses it before sending, and the tests pin the
//    D32 table. The SERVER decides in the end: an unknown author or a stale copy only ever makes this
//    more generous than the server, never stricter.
//  Android: `core/features-logic` `ListRules.kt`, `ItemRules.kt`, `GroupTree.kt`.
//

import Foundation
import SwiftData

nonisolated enum GroupLayout {
    /// `layout` of a group root.
    static let group = "group"
    /// Live lists in one group (the trip cap's number, hint `too_many`).
    static let maxLists = 50
    /// Days a removed item shows in "Done and removed" (D24).
    static let historyDays = 30
}

// MARK: - The list's stored rules

extension ClearList {
    /// The rules this list runs under: its own columns (the server copies a group's rules into every list that follows
    /// it, D29), each defaulting when unknown.
    var rules: ListRules {
        get {
            ListRules(membersAdd: ruleMembersAdd ?? true, membersTick: ruleMembersTick ?? true,
                      tickApproval: ruleTickApproval ?? false, membersClear: ruleMembersClear ?? true,
                      membersDeleteOwn: ruleMembersDeleteOwn ?? true)
        }
        set {
            // Writes only what changes (CloudKit and the save observer see real edits only).
            if ruleMembersAdd != newValue.membersAdd { ruleMembersAdd = newValue.membersAdd }
            if ruleMembersTick != newValue.membersTick { ruleMembersTick = newValue.membersTick }
            if ruleTickApproval != newValue.tickApproval { ruleTickApproval = newValue.tickApproval }
            if ruleMembersClear != newValue.membersClear { ruleMembersClear = newValue.membersClear }
            if ruleMembersDeleteOwn != newValue.membersDeleteOwn { ruleMembersDeleteOwn = newValue.membersDeleteOwn }
        }
    }

    /// Takes the server's rules and group from a row it sent. Always the server's: the columns are pinned for clients
    /// (a person's change goes through `clearlist_set_list_rules`). A server before 20261219100000 sends none of them,
    /// which leaves the list as it was. Each is written only when it changes.
    func takeRules(from remote: RemoteList) {
        if let value = remote.ruleMembersAdd, ruleMembersAdd != value { ruleMembersAdd = value }
        if let value = remote.ruleMembersTick, ruleMembersTick != value { ruleMembersTick = value }
        if let value = remote.ruleTickApproval, ruleTickApproval != value { ruleTickApproval = value }
        if let value = remote.ruleMembersClear, ruleMembersClear != value { ruleMembersClear = value }
        if let value = remote.ruleMembersDeleteOwn, ruleMembersDeleteOwn != value { ruleMembersDeleteOwn = value }
        if let value = remote.rulesFollowGroup, rulesFollowGroup != value { rulesFollowGroup = value }
        if let value = remote.rulesRev, rulesRev != value { rulesRev = value }
    }

    /// A group root: `layout` "group" at the top level.
    var isGroup: Bool { layout == GroupLayout.group && parentListID == nil }
    /// In a group (never a trip, a stop or a group itself).
    var isGrouped: Bool { groupID != nil && !isGroup && !isTripNode }
    /// The folders the list may show in, its row's first (`GroupTree.folder`).
    var folderIDs: [UUID] { isGroup || isStop ? [] : [groupID, folderID].compactMap(\.self) }

    /// Out of its folder, on this device. A list someone else owns stays in any folder of theirs.
    func leaveFolder() {
        if folderID != nil { folderID = nil }
        if groupID != nil && canShapeTree { groupID = nil; rulesFollowGroup = nil }
    }

    /// The server can't hold the list in its private folder any more (it is shared on its own, or a trip): it stays there
    /// for this person (D46).
    func keepsOwnFolder() {
        guard let id = groupID else { return }
        leaveFolder()
        folderID = id
    }

    /// Follows its group's rules (the default).
    var followsGroupRules: Bool { isGrouped && (rulesFollowGroup ?? true) }

    /// A person's standing for the rules: their role here, and whether they're an admin (`isAdmin`).
    func itemActor(isAdmin: Bool, userID: String?) -> ItemActor {
        guard isSharedRemotely else { return .personal }
        return ItemActor(role: shareRole ?? "editor", isAdmin: isAdmin, userID: userID)
    }
}

extension ListItem {
    /// Waiting for an admin (`tickPendingBy` is set; never with a tick).
    var isTickPending: Bool { tickPendingBy != nil && !isChecked }

    /// Shows this person's tick as waiting for approval at once, before the server has heard of it: the row is
    /// unticked, signed by them, and the next push sends the tick. Offline it stays so (`tickAsked`).
    func askTick(userID: String, name: String?, now: Date = Date()) {
        tickAsked = true
        tickPendingBy = userID.lowercased()
        tickPendingAt = now
        tickPendingName = name
        checkedBy = name
        checkedAt = now
    }

    /// Takes back a tick that never reached the server (a withdraw before it was sent).
    func cancelAskedTick() {
        tickAsked = nil
        tickPendingBy = nil; tickPendingAt = nil; tickPendingName = nil
        checkedBy = nil; checkedAt = nil
    }
    /// What the rules need to know (`addedByUserID` is nil until a pull has filled it).
    var ruleFacts: RuleItemFacts {
        RuleItemFacts(addedBy: addedByUserID, isTicked: isChecked, isPending: isTickPending, isCrossedOut: isCrossedOut)
    }
}

// MARK: - Group queries

/// The Archive's rows under their group (docs/groups/DESIGN.md D16): an archived group shows with every list in it
/// (archiving a group archives its root only), and a list archived on its own shows under its group's name.
struct ArchiveSection {
    /// The group the rows sit under; nil for lists in no group.
    var group: ClearList?
    /// Whether the group itself is archived (it can be restored here; its lists come back with it).
    var groupIsArchived: Bool
    var lists: [ClearList]
}

extension GroupTree {
    /// `archived` is what the Archive lists (newest first); `all` is every list on this device. Lists in no group come
    /// first, then each group by name.
    static func archiveSections(archived: [ClearList], all: [ClearList]) -> [ArchiveSection] {
        let archivedGroups = archived.filter(\.isGroup)
        let archivedGroupIDs = Set(archivedGroups.map(\.id))
        var loose: [ClearList] = []
        var byGroup: [UUID: [ClearList]] = [:]
        let here = archivedGroupIDs.union(folderIDs(in: all))
        for list in archived where !list.isGroup {
            if let id = folder(of: list, among: here) {
                byGroup[id, default: []].append(list)
            } else {
                loose.append(list)
            }
        }
        var sections: [ArchiveSection] = loose.isEmpty ? [] : [ArchiveSection(group: nil, groupIsArchived: false, lists: loose)]
        var groups: [ClearList] = archivedGroups
        for id in byGroup.keys where !archivedGroupIDs.contains(id) {
            if let group = all.first(where: { $0.id == id }) { groups.append(group) }
        }
        groups.sort {
            let order = $0.name.localizedCaseInsensitiveCompare($1.name)
            return order == .orderedSame ? $0.id.uuidString < $1.id.uuidString : order == .orderedAscending
        }
        for group in groups {
            let isArchived = archivedGroupIDs.contains(group.id)
            // An archived group's lists all go with it; otherwise only the ones archived on their own.
            var rows = isArchived ? lists(in: group.id, from: all) : (byGroup[group.id] ?? [])
            for extra in byGroup[group.id] ?? [] where !rows.contains(where: { $0.id == extra.id }) { rows.append(extra) }
            sections.append(ArchiveSection(group: group, groupIsArchived: isArchived, lists: rows))
        }
        return sections
    }
}

/// Pure queries over a fetched array of lists (tests pass arrays).
enum GroupTree {
    /// A group's realtime channel (`realtime:coop:<G>`, DESIGN §4 §5.23): the group's own row, the rows of the lists in
    /// it (so a list added to a shared group appears live), its memberships and its feed. No item binding: the lists
    /// keep their own channels while they are open.
    static func channelBindings(groupID: UUID) -> [RealtimePostgresBinding] {
        let group = groupID.uuidString.lowercased()
        return [RealtimePostgresBinding(event: "*", table: "grocery_lists", filter: "id=eq.\(group)"),
                RealtimePostgresBinding(event: "*", table: "grocery_lists", filter: "group_id=eq.\(group)"),
                RealtimePostgresBinding(event: "*", table: "list_shares", filter: "list_id=eq.\(group)"),
                RealtimePostgresBinding(event: "INSERT", table: "list_activity", filter: "list_id=eq.\(group)")]
    }

    /// The group pull's path (§5.23): the group's live lists and the tombstones of the lists already known.
    static func pullPath(groupID: UUID, known: [UUID]) -> String {
        let group = groupID.uuidString.lowercased()
        let ids = Set(known.map { $0.uuidString.lowercased() }).sorted()
        let filter = ids.isEmpty ? "deleted_at.is.null" : "deleted_at.is.null,id.in.(\(ids.joined(separator: ",")))"
        return "/rest/v1/grocery_lists?group_id=eq.\(group)&or=(\(filter))&select=*&order=id.asc&limit=100"
    }

    /// Whether a realtime row on `grocery_lists` is one of the group's lists (its `group_id`, new or old).
    static func isGroupListEvent(record: [String: Any], oldRecord: [String: Any], groupID: UUID) -> Bool {
        let group = groupID.uuidString.lowercased()
        return (record["group_id"] as? String)?.lowercased() == group || (oldRecord["group_id"] as? String)?.lowercased() == group
    }

    /// Lists held only through `groupID`: not the group, not owned here, and with no membership of their own. These
    /// go (revoked or removed) when the group does, or when the list leaves it (§5.2 Revocation).
    static func heldOnlyThrough(_ groupID: UUID, in lists: [ClearList], ownMemberships: Set<UUID>) -> [ClearList] {
        lists.filter {
            !$0.isDeleted && $0.groupID == groupID && !$0.isGroup && $0.id != groupID && $0.isSharedRemotely
                && $0.shareRole != "owner" && !ownMemberships.contains($0.id)
        }
    }

    /// The live lists that show in `folder`, by name then id.
    static func lists(in folder: UUID, from lists: [ClearList]) -> [ClearList] {
        let here = folderIDs(in: lists).union([folder])
        return lists.filter { !$0.isDeleted && $0.id != folder && Self.folder(of: $0, among: here) == folder }
            .sorted {
                let order = $0.name.localizedCaseInsensitiveCompare($1.name)
                return order == .orderedSame ? $0.id.uuidString < $1.id.uuidString : order == .orderedAscending
            }
    }

    /// The live lists whose row names `group`: what sync and the folder's rules go by (D46).
    static func held(in group: UUID, from lists: [ClearList]) -> [ClearList] {
        lists.filter { !$0.isDeleted && $0.groupID == group && !$0.isGroup && $0.id != group }
    }

    /// The folders on this device, archived ones too.
    static func folderIDs(in lists: [ClearList]) -> Set<UUID> {
        Set(lists.lazy.filter { !$0.isDeleted && $0.isGroup }.map(\.id))
    }

    /// The folder `list` shows in: the one its row names, else the one this person keeps it in, whichever is on this
    /// device (D46). Nil: it is a standalone list.
    static func folder(of list: ClearList, among folders: Set<UUID>) -> UUID? {
        list.folderIDs.first(where: folders.contains)
    }

    /// Whether the server can hold `list` in `folder`; otherwise `folderID` keeps it there for this person (D46).
    static func serverHolds(_ list: ClearList, in folder: ClearList) -> Bool {
        !list.isTripNode && (!list.isSharedRemotely || (folder.isSharedRemotely && list.shareRole == "owner"))
    }

    /// Puts `list` in `folder` on this device: all of it for a private folder, and this person's own filing in a shared one.
    static func file(_ list: ClearList, in folder: ClearList) {
        list.leaveFolder()
        guard serverHolds(list, in: folder) else { return list.folderID = folder.id }
        list.groupID = folder.id
        list.rulesFollowGroup = true
        list.rules = folder.rules
    }

    /// The live groups.
    static func groups(in lists: [ClearList]) -> [ClearList] {
        lists.filter { !$0.isDeleted && $0.isGroup && !$0.isArchived }
    }

    /// A list that can go into a folder (D46): any top-level list in use.
    static func canMoveIn(_ list: ClearList) -> Bool {
        !list.isDeleted && !list.isGroup && !list.isStop && !list.isArchived && !list.isTemplate
            && list.shareRole != "revoked" && !InboxKeptList.isKeptPrivate(list)
    }

    /// The lists a person can add to a folder: theirs to see, in no folder yet, by name.
    static func standalone(_ lists: [ClearList]) -> [ClearList] {
        let here = folderIDs(in: lists)
        return lists.filter { canMoveIn($0) && $0.isVisibleToCurrentAccount && folder(of: $0, among: here) == nil }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    /// What moving into `group` asks of the person (§5.3 4): nil when nothing needs saying.
    // OWNER REVIEW: move confirmations.
    static func moveInNotice(groupName: String, isShared: Bool, ownerName: String?, mineToGive: Bool) -> String? {
        guard isShared else { return nil }
        var text = "Everyone in \(groupName) will be able to see and edit this list."
        if mineToGive, let ownerName, !ownerName.isEmpty {
            text += " \(ownerName) will own this list. You'll still be able to edit it."
        }
        return text
    }

    /// The same for `list` as it is: one the server can't hold there stays out of the others' sight (D46).
    static func moveInNotice(into folder: ClearList, of list: ClearList, ownerName: String?) -> String? {
        guard !folder.isSharedRemotely || serverHolds(list, in: folder) else {
            return "People in \(folder.name) won't see this list. Share the list itself to let them in."   // OWNER REVIEW
        }
        return moveInNotice(groupName: folder.name, isShared: folder.isSharedRemotely, ownerName: ownerName, mineToGive: folder.shareRole != "owner")
    }

    // OWNER REVIEW.
    static func moveOutNotice(groupName: String) -> String { "People who are only in \(groupName) will lose access." }

    /// Which list of a group it is a "room" for: a group's headline "3 lists".
    static func countText(_ count: Int) -> String { count == 1 ? "1 list" : "\(count) lists" }
}

// MARK: - A history entry

/// A row of "Done and removed" (`clearlist_item_history`, §3.2 10).
nonisolated struct HistoryEntry: Identifiable, Equatable, Sendable {
    var id: String
    var name: String
    var emoji: String
    var addedBy: String?
    var addedByName: String?
    var tickedByName: String?
    var tickedAt: Date?
    var removedByName: String?
    var removedAt: Date?
    /// "removed", "cleared" or "not_added".
    var kind: String
    var isPurged: Bool

    var wasNotAdded: Bool { kind == "not_added" }

    /// "Added by A · Ticked by B, 2 Dec · Cleared by B, 3 Dec".
    func detail(style: Date.FormatStyle = .dateTime.day().month(.abbreviated)) -> String {
        var parts: [String] = []
        if let addedByName, !addedByName.isEmpty { parts.append("Added by \(addedByName)") }
        if let tickedByName, !tickedByName.isEmpty {
            parts.append("Ticked by \(tickedByName)" + (tickedAt.map { ", \($0.formatted(style))" } ?? ""))
        }
        let verb = kind == "cleared" ? "Cleared" : (kind == "not_added" ? "Not added" : "Removed")
        if let removedByName, !removedByName.isEmpty {
            parts.append("\(verb) by \(removedByName)" + (removedAt.map { ", \($0.formatted(style))" } ?? ""))
        } else if kind == "not_added" {
            parts.append("Not added")
        }
        return parts.joined(separator: " · ")
    }
}

// MARK: - Moving an item to another list

/// "Move to…" is a copy plus a removal (D27). Where the rules don't let a person remove the item, the app says "Copy to…":
/// the copy lands, and the original stays. (An older app's refused removal leaves a duplicate, never a loss.)
nonisolated enum ItemMove {
    static func verb(asCopy: Bool) -> String { asCopy ? "Copy" : "Move" }
    static func stopTitle(asCopy: Bool) -> String { asCopy ? "Copy to Stop" : "Move to Stop" }
}

// MARK: - Replies, as pure rules

/// The higher of two roles (owner over editor over viewer): a person's role on a list in a group is the higher of their
/// group role and their list role (D6).
nonisolated enum GroupRoles {
    static func rank(_ role: String?) -> Int {
        switch role { case "owner": return 3; case "editor": return 2; case "viewer": return 1; default: return 0 }
    }
    static func higher(_ first: String?, _ second: String?) -> String? {
        rank(first) >= rank(second) ? (rank(first) == 0 ? nil : first) : second
    }
}

/// What the server's reply to a tick says (docs/groups/DESIGN.md §4 §5.3).
nonisolated enum TickReply: Equatable {
    /// What was sent is what is stored.
    case matches
    /// Waiting for an admin: the item stays unticked, with this person as the ticker.
    case pending
    /// The rules dropped it: the stored state wins.
    case refused

    static func classify(sentChecked: Bool, storedChecked: Bool, pendingBy: String?, me: String?) -> TickReply {
        let mine = pendingBy != nil && pendingBy?.lowercased() == me?.lowercased()
        if sentChecked && !storedChecked && mine { return .pending }
        return storedChecked == sentChecked ? .matches : .refused
    }
}

/// The note shown once when a pulled tombstone says this person's add was refused (`removed_kind` "not_added", D34):
/// "Not added: only admins add items to this list."
nonisolated enum NotAddedNotice {
    static let text = "Not added: only admins add items to this list."   // OWNER REVIEW

    static func applies(kind: String?, addedBy: String?, me: String?, removedAt: Date?, now: Date = Date(),
                        within: TimeInterval = 300) -> Bool {
        guard kind == "not_added", let addedBy, let me, addedBy.lowercased() == me.lowercased() else { return false }
        guard let removedAt else { return true }
        return now.timeIntervalSince(removedAt) <= within
    }
}
