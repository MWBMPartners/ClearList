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

// MARK: - List Rules

/// The five switches a list's owner sets (scope 19). They apply to members who can edit; viewers stay read-only and
/// admins can always do everything (D32).
nonisolated struct ListRules: Equatable, Codable, Sendable {
    var membersAdd = true
    var membersTick = true
    var tickApproval = false
    var membersClear = true
    var membersDeleteOwn = true

    /// Everyday: the defaults. Chores: approval on, clearing and deleting off. Custom: anything else (scope 20).
    enum Preset: String, CaseIterable, Sendable {
        case everyday, chores, custom

        /// The two a person can pick (Custom is only ever a state).
        static let choices: [Preset] = [.everyday, .chores]

        // OWNER REVIEW: preset names and summaries.
        var title: String {
            switch self {
            case .everyday: return "Everyday"
            case .chores: return "Chores"
            case .custom: return "Custom"
            }
        }

        var summary: String {
            switch self {
            case .everyday: return "Everyday: everyone can add, tick and tidy up."
            case .chores: return "Chores: ticks wait for an admin to approve them, and only admins remove items."
            case .custom: return "Custom: the switches below, set your own way."
            }
        }

        var rules: ListRules? {
            switch self {
            case .everyday: return .everyday
            case .chores: return .chores
            case .custom: return nil
            }
        }
    }

    static let everyday = ListRules()
    static let chores = ListRules(membersAdd: true, membersTick: true, tickApproval: true, membersClear: false,
                                  membersDeleteOwn: false)

    /// Computed, never stored (D32).
    var preset: Preset {
        if self == .everyday { return .everyday }
        if self == .chores { return .chores }
        return .custom
    }

    /// The `p_rules` body of `clearlist_set_list_rules` (§3.38).
    var wire: [String: Any] {
        ["membersAdd": membersAdd, "membersTick": membersTick, "tickApproval": tickApproval,
         "membersClear": membersClear, "membersDeleteOwn": membersDeleteOwn]
    }

    /// Reads the §3.38 reply's `rules` object; a missing key takes its default.
    init(wire object: [String: Any]?) {
        membersAdd = (object?["membersAdd"] as? Bool) ?? true
        membersTick = (object?["membersTick"] as? Bool) ?? true
        tickApproval = (object?["tickApproval"] as? Bool) ?? false
        membersClear = (object?["membersClear"] as? Bool) ?? true
        membersDeleteOwn = (object?["membersDeleteOwn"] as? Bool) ?? true
    }

    init(membersAdd: Bool = true, membersTick: Bool = true, tickApproval: Bool = false, membersClear: Bool = true,
         membersDeleteOwn: Bool = true) {
        self.membersAdd = membersAdd; self.membersTick = membersTick; self.tickApproval = tickApproval
        self.membersClear = membersClear; self.membersDeleteOwn = membersDeleteOwn
    }
}

// MARK: - Who is asking

/// A person's standing on a list, as `ItemRules` reads it.
nonisolated struct ItemActor: Equatable, Sendable {
    /// "owner", "editor" or "viewer".
    var role: String
    /// The owner, or a delegated admin (D9). Admins may do everything.
    var isAdmin: Bool
    /// The account id, lowercase; nil when unknown.
    var userID: String?

    init(role: String, isAdmin: Bool, userID: String?) {
        self.role = role; self.isAdmin = isAdmin || role == "owner"; self.userID = userID?.lowercased()
    }

    /// A personal list: the one person who has it may do everything.
    static let personal = ItemActor(role: "owner", isAdmin: true, userID: nil)
    var isViewer: Bool { role == "viewer" || role == "revoked" }
}

/// What the rules need to know about one item.
nonisolated struct ItemFacts: Equatable, Sendable {
    /// `list_items.user_id`, lowercase; nil until a pull has told this device.
    var addedBy: String?
    var isTicked: Bool
    var isPending: Bool
    var isCrossedOut: Bool

    init(addedBy: String? = nil, isTicked: Bool = false, isPending: Bool = false, isCrossedOut: Bool = false) {
        self.addedBy = addedBy?.lowercased(); self.isTicked = isTicked
        self.isPending = isPending; self.isCrossedOut = isCrossedOut
    }
}

/// The result of a tick under the rules (D32, D33).
nonisolated enum TickOutcome: Equatable, Sendable {
    /// The tick (or untick) stands.
    case allowed
    /// The tick waits for an admin ("Waiting for approval").
    case pending
    /// The server would drop it.
    case refused
}

/// The rules of D20 and D32, pure.
nonisolated enum ItemRules {
    /// Whether the actor wrote the item. An unknown author is "not mine" but the action is still offered (§5.1):
    /// the server decides.
    private static func isMine(_ actor: ItemActor, _ item: ItemFacts) -> Bool? {
        guard let author = item.addedBy, let me = actor.userID else { return nil }
        return author == me
    }

    /// Add an item.
    static func canAdd(_ actor: ItemActor, _ rules: ListRules) -> Bool {
        guard !actor.isViewer else { return false }
        return actor.isAdmin || rules.membersAdd
    }

    /// Remove one item (press and hold, swipe, multi-select, moving it out). Ticked items follow "members can clear";
    /// an unticked one is the author's own to delete, or an admin's. A pending tick counts as unticked (D20).
    static func canRemove(_ actor: ItemActor, _ rules: ListRules, _ item: ItemFacts) -> Bool {
        guard !actor.isViewer else { return false }
        if actor.isAdmin { return true }
        if item.isTicked { return rules.membersClear }
        guard rules.membersDeleteOwn else { return false }
        return isMine(actor, item) ?? true   // unknown author: offered, the server decides
    }

    /// Clear ticked items in bulk: every editor may when "members can clear" is on, an admin always.
    static func canClearTicked(_ actor: ItemActor, _ rules: ListRules) -> Bool {
        guard !actor.isViewer else { return false }
        return actor.isAdmin || rules.membersClear
    }

    /// The outcome of ticking an unticked item.
    static func tick(_ actor: ItemActor, _ rules: ListRules, _ item: ItemFacts) -> TickOutcome {
        guard !actor.isViewer else { return .refused }
        if actor.isAdmin { return .allowed }
        let mine = isMine(actor, item) ?? false
        if !mine && !rules.membersTick { return .refused }
        return rules.tickApproval ? .pending : .allowed
    }

    /// Unticking: "members can tick" or the item is theirs. Admins always.
    static func canUntick(_ actor: ItemActor, _ rules: ListRules, _ item: ItemFacts) -> Bool {
        guard !actor.isViewer else { return false }
        return actor.isAdmin || rules.membersTick || (isMine(actor, item) ?? false)
    }

    /// Crossing out ("not needed") follows the tick switches, and under approval only admins do it (P1).
    static func canCrossOut(_ actor: ItemActor, _ rules: ListRules, _ item: ItemFacts) -> Bool {
        guard !actor.isViewer else { return false }
        if actor.isAdmin { return true }
        if rules.tickApproval { return false }
        return rules.membersTick || (isMine(actor, item) ?? false)
    }

    /// Restoring a crossed-out item.
    static func canRestoreCrossOut(_ actor: ItemActor, _ rules: ListRules, _ item: ItemFacts) -> Bool {
        guard !actor.isViewer else { return false }
        return actor.isAdmin || rules.membersTick || (isMine(actor, item) ?? false)
    }

    /// Who may restore a history entry: the person who added it and the admins (scope 15).
    static func canRestoreHistory(_ actor: ItemActor, addedBy: String?) -> Bool {
        if actor.isAdmin { return true }
        guard let author = addedBy?.lowercased(), let me = actor.userID else { return false }
        return author == me
    }

    /// Approve or reject a pending tick: admins; the ticker can withdraw their own.
    static func canReview(_ actor: ItemActor) -> Bool { actor.isAdmin && !actor.isViewer }

    // MARK: Words

    // OWNER REVIEW: refusal footnotes (no promises).
    static let deleteRefusal = "Only admins can delete items others added."
    static let addRefusal = "Only admins can add items to this list."
    static let clearRefusal = "Only admins can clear items on this list."
    static let tickRefusal = "Only admins can tick items on this list."
    static let crossOutRefusal = "Only admins can cross items out on this list."

    /// The footnote under the list when a control stays visible but is refused for this person, nil when nothing is.
    static func footnote(_ actor: ItemActor, _ rules: ListRules) -> String? {
        guard !actor.isAdmin, !actor.isViewer else { return nil }
        if !rules.membersAdd { return addRefusal }
        if !rules.membersClear { return clearRefusal }
        if !rules.membersDeleteOwn { return deleteRefusal }
        return nil
    }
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
    var ruleFacts: ItemFacts {
        ItemFacts(addedBy: addedByUserID, isTicked: isChecked, isPending: isTickPending, isCrossedOut: isCrossedOut)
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
        for list in archived where !list.isGroup {
            if let id = list.groupID, archivedGroupIDs.contains(id) || all.contains(where: { $0.id == id && $0.isGroup && !$0.isDeleted }) {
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

    /// The live lists in `groupID`, by name then id.
    static func lists(in groupID: UUID, from lists: [ClearList]) -> [ClearList] {
        lists.filter { !$0.isDeleted && $0.groupID == groupID && !$0.isGroup && $0.id != groupID }
            .sorted {
                let order = $0.name.localizedCaseInsensitiveCompare($1.name)
                return order == .orderedSame ? $0.id.uuidString < $1.id.uuidString : order == .orderedAscending
            }
    }

    /// The live groups.
    static func groups(in lists: [ClearList]) -> [ClearList] {
        lists.filter { !$0.isDeleted && $0.isGroup && !$0.isArchived }
    }

    /// A list that can go into a group (D13, D2): top level, not a trip, group or stop, not already in a group, and not
    /// archived. `sharedGroup`: a shared group refuses a list with bills (the caller says which lists have some).
    static func canMoveIn(_ list: ClearList, intoSharedGroup sharedGroup: Bool = false, hasBills: Bool = false) -> Bool {
        guard !list.isDeleted, !list.isGroup, !list.isTripNode, list.groupID == nil, !list.isArchived,
              !list.isTemplate else { return false }
        return !(sharedGroup && hasBills)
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
