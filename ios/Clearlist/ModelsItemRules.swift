//
//  ModelsItemRules.swift
//  Clearlist
//
//  The List Rules and the one place that decides what a person may do with an item (docs/groups/DESIGN.md D20, D32).
//  Pure and Foundation-only, so the widget extension and the Watch app share it with the app (docs/widgets/DESIGN.md
//  W10, §4.2). The SwiftData side (`ClearList.rules`, `ListItem.ruleFacts`) stays in `ModelsGroups.swift`.
//  Android: `core/features-logic` `ListRules.kt`, `ItemRules.kt`.
//

import Foundation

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
nonisolated struct RuleItemFacts: Equatable, Sendable {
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
    private static func isMine(_ actor: ItemActor, _ item: RuleItemFacts) -> Bool? {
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
    static func canRemove(_ actor: ItemActor, _ rules: ListRules, _ item: RuleItemFacts) -> Bool {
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
    static func tick(_ actor: ItemActor, _ rules: ListRules, _ item: RuleItemFacts) -> TickOutcome {
        guard !actor.isViewer else { return .refused }
        if actor.isAdmin { return .allowed }
        let mine = isMine(actor, item) ?? false
        if !mine && !rules.membersTick { return .refused }
        return rules.tickApproval ? .pending : .allowed
    }

    /// Unticking: "members can tick" or the item is theirs. Admins always.
    static func canUntick(_ actor: ItemActor, _ rules: ListRules, _ item: RuleItemFacts) -> Bool {
        guard !actor.isViewer else { return false }
        return actor.isAdmin || rules.membersTick || (isMine(actor, item) ?? false)
    }

    /// Crossing out ("not needed") follows the tick switches, and under approval only admins do it (P1).
    static func canCrossOut(_ actor: ItemActor, _ rules: ListRules, _ item: RuleItemFacts) -> Bool {
        guard !actor.isViewer else { return false }
        if actor.isAdmin { return true }
        if rules.tickApproval { return false }
        return rules.membersTick || (isMine(actor, item) ?? false)
    }

    /// Restoring a crossed-out item.
    static func canRestoreCrossOut(_ actor: ItemActor, _ rules: ListRules, _ item: RuleItemFacts) -> Bool {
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

extension ItemRules {
    /// What a tap on an item does now, as the snapshot's `tick` field says it (docs/widgets/DESIGN.md W10): "allowed",
    /// "pending" or "refused". An unticked item gives the `tick` outcome, a ticked one `canUntick`, and a viewer is
    /// always refused.
    static func widgetTick(_ actor: ItemActor, _ rules: ListRules, _ item: RuleItemFacts) -> String {
        if actor.isViewer { return "refused" }
        if item.isTicked { return canUntick(actor, rules, item) ? "allowed" : "refused" }
        switch tick(actor, rules, item) {
        case .allowed: return "allowed"
        case .pending: return "pending"
        case .refused: return "refused"
        }
    }
}
