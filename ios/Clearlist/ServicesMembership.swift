//
//  ServicesMembership.swift
//  Clearlist
//
//  Membership authority, leaving, ownership transfer and succession (API_CONTRACT §2.3, §3.31-§3.35;
//  run-notes loop-members-client-spec.md). Pure and testable: the wire (bodies, the members state, the refusals),
//  the rules for what each person sees on each row, and every word the People sheet and its dialogs say.
//
//  • THE RULES. Any admin (the owner and, on a trip, a delegated admin) changes a non-admin member's role and
//    removes non-admin members. Only the owner appoints or removes admins, touches an admin's row and transfers
//    ownership. Anyone can leave; when the owner does, the SERVER picks the successor (`successorId`): the device
//    never computes it.
//  • AVAILABILITY. Once per signed-in session `clearlist_list_members` is asked about the zero uuid: `404 PGRST202`
//    means the server lacks the feature (today's owner-only controls stay, no owner Leave, no Transfer), `403`
//    means it has it, anything else is asked again later and counts as absent meanwhile.
//

import Foundation

// MARK: - The members state

/// What `clearlist_list_members`, `_set_member_role`, `_remove_member` and `_transfer_ownership` return (§3.31).
/// Read leniently: a missing key takes its default and unknown keys are ignored.
nonisolated struct MembersState: Decodable, Equatable, Sendable {
    nonisolated struct Member: Decodable, Equatable, Sendable {
        var userId: String
        var role: String
        var displayName: String?
        var joinedAt: String?
        /// A delegated admin (never the owner).
        var isAdmin: Bool
        /// The member's account is being deleted. The contract's state doesn't carry it today; honoured when it does.
        var isDeleting: Bool

        init(userId: String, role: String, displayName: String? = nil, joinedAt: String? = nil, isAdmin: Bool = false,
             isDeleting: Bool = false) {
            self.userId = userId; self.role = role; self.displayName = displayName; self.joinedAt = joinedAt
            self.isAdmin = isAdmin; self.isDeleting = isDeleting
        }

        private enum CodingKeys: String, CodingKey { case userId, role, displayName, joinedAt, isAdmin, isDeleting }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            userId = try c.decode(String.self, forKey: .userId)
            role = (try? c.decode(String.self, forKey: .role)) ?? "editor"
            displayName = try? c.decodeIfPresent(String.self, forKey: .displayName)
            joinedAt = try? c.decodeIfPresent(String.self, forKey: .joinedAt)
            isAdmin = (try? c.decodeIfPresent(Bool.self, forKey: .isAdmin)) ?? false
            isDeleting = (try? c.decodeIfPresent(Bool.self, forKey: .isDeleting)) ?? false
        }
    }

    var listId: String
    var ownerId: String
    var isTrip: Bool
    var myRole: String
    var canManageMembers: Bool
    var canManageAdmins: Bool
    var canTransfer: Bool
    var successorId: String?
    var members: [Member]
    /// On a list in a group: the people who reach it through the group (read-only; docs/groups/DESIGN.md D8, §4 §3.31).
    /// Servers before 20261219100000 send none.
    var groupMembers: [Member] = []
    /// The row is a group root (`isGroup`), and the group a list is in (`groupId`, only when the caller has a role on it).
    var isGroup = false
    var groupId: String?

    /// A list in a group: its admins and its owner are the group's, so the controls for them live on the group.
    var isInGroup: Bool { groupId != nil && !isGroup }

    init(listId: String, ownerId: String, isTrip: Bool = false, myRole: String = "editor", canManageMembers: Bool = false,
         canManageAdmins: Bool = false, canTransfer: Bool = false, successorId: String? = nil, members: [Member] = []) {
        self.listId = listId; self.ownerId = ownerId; self.isTrip = isTrip; self.myRole = myRole
        self.canManageMembers = canManageMembers; self.canManageAdmins = canManageAdmins; self.canTransfer = canTransfer
        self.successorId = successorId; self.members = members
    }

    private enum CodingKeys: String, CodingKey {
        case listId, ownerId, isTrip, myRole, canManageMembers, canManageAdmins, canTransfer, successorId, members, groupMembers, isGroup, groupId
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        listId = try c.decode(String.self, forKey: .listId)
        ownerId = try c.decode(String.self, forKey: .ownerId)
        isTrip = (try? c.decodeIfPresent(Bool.self, forKey: .isTrip)) ?? false
        myRole = (try? c.decodeIfPresent(String.self, forKey: .myRole)) ?? "viewer"
        canManageMembers = (try? c.decodeIfPresent(Bool.self, forKey: .canManageMembers)) ?? false
        canManageAdmins = (try? c.decodeIfPresent(Bool.self, forKey: .canManageAdmins)) ?? false
        canTransfer = (try? c.decodeIfPresent(Bool.self, forKey: .canTransfer)) ?? false
        successorId = try? c.decodeIfPresent(String.self, forKey: .successorId)
        members = (try? c.decodeIfPresent([Member].self, forKey: .members)) ?? []
        groupMembers = (try? c.decodeIfPresent([Member].self, forKey: .groupMembers)) ?? []
        isGroup = (try? c.decodeIfPresent(Bool.self, forKey: .isGroup)) ?? false
        groupId = (try? c.decodeIfPresent(String.self, forKey: .groupId))?.lowercased()
    }

    static func decode(_ data: Data) throws -> MembersState {
        try JSONDecoder().decode(MembersState.self, from: data)
    }

    /// The person who would take over if the owner left now (the server's pick).
    var successor: Member? {
        successorId.flatMap { id in members.first { $0.userId.lowercased() == id.lowercased() } }
    }

    /// The People list's rows, in the shape the sheet and the rest of the engine read.
    var shareMembers: [ListShareMember] {
        members.map { ListShareMember(id: "\(listId.lowercased()):\($0.userId.lowercased())", listId: listId,
                                      userId: $0.userId, role: $0.role, displayName: $0.displayName) }
    }

    func member(_ userID: String?) -> Member? {
        guard let id = userID?.lowercased() else { return nil }
        return members.first { $0.userId.lowercased() == id }
    }
}

/// `clearlist_leave_list`'s reply. `left: false` means already gone, which is done too.
nonisolated struct LeaveReply: Decodable, Equatable, Sendable {
    var listId: String?
    var left: Bool
    var newOwnerId: String?

    private enum CodingKeys: String, CodingKey { case listId, left, newOwnerId }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        listId = try? c.decodeIfPresent(String.self, forKey: .listId)
        left = (try? c.decodeIfPresent(Bool.self, forKey: .left)) ?? true
        newOwnerId = try? c.decodeIfPresent(String.self, forKey: .newOwnerId)
    }

    init(listId: String?, left: Bool, newOwnerId: String?) {
        self.listId = listId; self.left = left; self.newOwnerId = newOwnerId
    }
}

// MARK: - Refusals

/// A refusal of a membership RPC, read from the reply's `code` and `hint` (§2 of the client spec).
nonisolated enum MembershipRefusal: Equatable, Sendable {
    case accountUnavailable   // 42501 account_unavailable
    case forbidden            // 42501 forbidden: not on the list any more
    case notAdmin             // 42501 not_admin
    case ownerOnly            // 42501 owner_only
    case invalidRequest       // 22023
    case owner                // 23514 owner
    case notMember            // 23514 not_member
    case selfRemoval          // 23514 self
    case soleMember           // 23514 sole_member
    case deleted              // 23514 deleted
    case inGroup              // 23514 in_group: leave or transfer the group instead (docs/groups/DESIGN.md §4 §3.31)
    case other

    /// A refusal that says nothing: the list is refreshed (the revocation path) and nothing is shown.
    var isSilent: Bool { self == .forbidden || self == .deleted }
}

/// A membership RPC's refusal as an error: its words are what the alert shows.
nonisolated struct MembershipError: LocalizedError, Equatable, Sendable {
    let refusal: MembershipRefusal
    let message: String

    var errorDescription: String? { message }
}

// MARK: - Wire

nonisolated enum MembershipWire {
    static let listMembersPath = "/rest/v1/rpc/clearlist_list_members"
    static let setRolePath = "/rest/v1/rpc/clearlist_set_member_role"
    static let removePath = "/rest/v1/rpc/clearlist_remove_member"
    static let leavePath = "/rest/v1/rpc/clearlist_leave_list"
    static let transferPath = "/rest/v1/rpc/clearlist_transfer_ownership"
    static let zeroID = "00000000-0000-0000-0000-000000000000"

    private static func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
    private static func lower(_ id: String) -> String { id.lowercased() }

    // Bodies: exactly the contract's parameters, lowercase ids, no caller id.
    static func listBody(_ list: UUID) -> [String: Any] { ["p_list": lower(list)] }
    static let probeBody: [String: Any] = ["p_list": zeroID]
    static func roleBody(list: UUID, member: String, role: String) -> [String: Any] {
        ["p_list": lower(list), "p_member": lower(member), "p_role": role]
    }
    static func removeBody(list: UUID, member: String) -> [String: Any] {
        ["p_list": lower(list), "p_member": lower(member)]
    }
    static func leaveBody(_ list: UUID) -> [String: Any] { ["p_list": lower(list)] }
    static func transferBody(list: UUID, newOwner: String) -> [String: Any] {
        ["p_list": lower(list), "p_new_owner": lower(newOwner)]
    }

    /// The probe's answer: false for `404 PGRST202` (the server lacks the feature), true for a `403` (it has it),
    /// nil for anything else (offline, a 5xx): ask again later.
    static func availability(status: Int, data: Data) -> Bool? {
        switch status {
        case 403: return true
        case 404: return errorBody(data).code == "PGRST202" ? false : nil
        default: return nil
        }
    }

    /// The refusal a non-2xx reply carries.
    static func refusal(status: Int, data: Data) -> MembershipRefusal {
        let body = errorBody(data)
        switch (body.code, body.hint) {
        case ("42501", "account_unavailable"): return .accountUnavailable
        case ("42501", "forbidden"): return .forbidden
        case ("42501", "not_admin"): return .notAdmin
        case ("42501", "owner_only"): return .ownerOnly
        case ("22023", _): return .invalidRequest
        case ("23514", "owner"): return .owner
        case ("23514", "not_member"): return .notMember
        case ("23514", "self"): return .selfRemoval
        case ("23514", "sole_member"): return .soleMember
        case ("23514", "deleted"): return .deleted
        case ("23514", "in_group"): return .inGroup
        default: return .other
        }
    }

    /// What the alert says for a refusal (nil: nothing is shown). `name` is the member it was about; `isTrip` picks
    /// "trip" or "list".
    static func message(for refusal: MembershipRefusal, name: String?, isTrip: Bool, op: Op = .other) -> String? {
        let noun = isTrip ? "trip" : "list"
        switch refusal {
        case .notAdmin: return "Only admins can manage members."
        case .ownerOnly: return "Only the owner can do that."
        case .invalidRequest, .selfRemoval: return "Something went wrong. Try again."
        case .owner: return "The owner's role can't be changed."
        case .notMember: return name.map { "\($0) isn't on this \(noun) any more." } ?? "They aren't on this \(noun) any more."
        case .soleMember: return "You're the only one on this \(noun). Stop sharing or delete it instead."
        // OWNER REVIEW. The server's own words are "transfer the group instead" / "leave the group instead".
        case .inGroup: return op == .leave ? "This list is in a folder. Leave the folder instead." : "This list is in a folder. Transfer the folder instead."
        case .forbidden, .deleted, .accountUnavailable: return nil
        case .other: return nil
        }
    }

    /// What was being asked, so a refusal can name the group's matching action.
    enum Op: Equatable, Sendable { case leave, transfer, other }

    fileprivate struct ErrorBody: Decodable {
        var code: String? = nil
        var hint: String? = nil
    }

    fileprivate static func errorBody(_ data: Data) -> ErrorBody {
        (try? JSONDecoder().decode(ErrorBody.self, from: data)) ?? ErrorBody()
    }
}

// MARK: - Words

nonisolated enum MembershipText {
    static let transferOwnership = "Transfer Ownership"
    static let transferMenu = "Transfer Ownership…"
    static let couldntTransfer = "Couldn't Transfer Ownership"
    static let ownerBadge = "Owner"
    static let adminBadge = "Admin"
    static let ownerAdminBadge = "Owner · Admin"

    static func transferTitle(_ name: String) -> String { "Make \(name) the Owner?" }

    static func transferMessage(name: String, list: String, isTrip: Bool) -> String {
        if isTrip {
            return "\(name) will own “\(list)” and decide who's on it and who's an admin. You'll stay on the trip as an admin, and can step down or leave later. Invite links you've sent will stop working."
        }
        return "\(name) will own “\(list)” and decide who's on it. You'll stay on the list as an editor, and can leave later. Invite links you've sent will stop working."
    }

    static func leaveButton(isTrip: Bool) -> String { isTrip ? "Leave Trip" : "Leave List" }
    static func leaveTitle(_ list: String) -> String { "Leave “\(list)”?" }
    static func couldntLeave(isTrip: Bool) -> String { isTrip ? "Couldn't Leave Trip" : "Couldn't Leave List" }

    /// A member's leave: unchanged text.
    static func memberLeaveMessage(isTrip: Bool) -> String {
        isTrip ? "The trip will be removed from your device. The owner and other members keep it."
               : "The list will be removed from your device. The owner and other members keep it."
    }

    /// The owner's leave: names who takes over.
    static func ownerLeaveMessage(successor: String, isTrip: Bool) -> String {
        let noun = isTrip ? "trip" : "list"
        return "\(successor) will become the owner and can manage everyone on it. The \(noun) will be removed from your device. Invite links you've sent will stop working."
    }

    /// The last person leaving deletes the list or trip: the confirmation's words.
    static func deleteTitle(_ list: String) -> String { "Delete “\(list)”?" }
    static func deleteMessage(isTrip: Bool) -> String {
        "You're the last person on this \(isTrip ? "trip" : "list"), so leaving deletes it for good."
    }
    static func deleteButton(isTrip: Bool) -> String { isTrip ? "Delete Trip" : "Delete List" }
    static func couldntDelete(isTrip: Bool) -> String { isTrip ? "Couldn't Delete Trip" : "Couldn't Delete List" }

    static func ownerChangedPhrase(_ member: String) -> String { "made \(member) the owner" }
    static let becameOwnerPhrase = "is now the owner"

    static let deleteAccountNote = "Lists and trips you share pass to the next person on them."
}

// MARK: - Rules

nonisolated enum MembershipRules {
    enum Action: Equatable, Hashable, Sendable {
        case makeEditor, makeViewer, makeAdmin, removeAdmin, stepDown, transfer, remove
    }

    /// What the Leave button does for the viewer.
    enum Leave: Equatable, Sendable {
        /// Not offered (an owner on a server without the feature).
        case hidden
        case available
        /// The last active member (no `successorId`): leaving means deleting, so the button asks to delete.
        case deletes
        /// The owner of a list in a group: the group is left, not the list (the server says `in_group`).
        case viaGroup
    }

    /// The badge on a member's row from the members state: "Owner · Admin" (trip) or "Owner", "Admin", or none.
    static func badge(for member: MembersState.Member, state: MembersState) -> String? {
        if member.userId.lowercased() == state.ownerId.lowercased() || member.role == "owner" {
            return state.isTrip ? MembershipText.ownerAdminBadge : MembershipText.ownerBadge
        }
        return member.isAdmin ? MembershipText.adminBadge : nil
    }

    /// What the viewer (`me`) can do to `member`'s row, from the server's members state. `adminSwitchOn` is the trip's
    /// AI switch (`TripAIState.available`), which Make Trip Admin needs.
    static func actions(member: MembersState.Member, me: String?, state: MembersState, adminSwitchOn: Bool) -> [Action] {
        let id = member.userId.lowercased()
        let isMe = id == (me ?? "").lowercased()
        if id == state.ownerId.lowercased() || member.role == "owner" { return [] }
        if isMe { return member.isAdmin ? [.stepDown] : [] }   // admins on every shared list (docs/groups/DESIGN.md P2)
        if member.isDeleting { return state.canManageMembers ? [.remove] : [] }
        guard state.canManageMembers else { return [] }
        // Admins and the handover are the server's call: on a list in a group both are false and live on the group
        // (docs/groups/DESIGN.md §4 §3.31).
        if member.isAdmin {
            // Only the owner touches an admin.
            guard state.canManageAdmins else { return [] }
            return [.makeEditor, .makeViewer, .removeAdmin] + (state.canTransfer ? [.transfer] : []) + [.remove]
        }
        var actions: [Action] = [.makeEditor, .makeViewer]
        // A trip's admins also need its AI switch; on any other shared list or a group the owner just makes them (P2).
        if state.canManageAdmins, (!state.isTrip || adminSwitchOn), member.role == "editor" || member.role == "viewer" {
            actions.append(.makeAdmin)
        }
        if state.canTransfer { actions.append(.transfer) }
        actions.append(.remove)
        return actions
    }

    /// Without the feature on the server (or before its state is read) only the owner manages members, as before.
    static func legacyActions(member userID: String, role: String, me: String?, iAmOwner: Bool) -> [Action] {
        guard iAmOwner, role != "owner", userID.lowercased() != (me ?? "").lowercased() else { return [] }
        return [.makeEditor, .makeViewer, .remove]
    }

    /// Leave for the viewer. A member always may; an owner needs the feature and a successor.
    static func leave(state: MembersState?, available: Bool, isOwner: Bool) -> Leave {
        guard isOwner else { return .available }
        guard available, let state else { return .hidden }
        if state.isInGroup { return .viaGroup }
        return state.successorId == nil ? .deletes : .available
    }

    static func title(_ action: Action, isTrip: Bool) -> String {
        switch action {
        case .makeEditor: return isTrip ? "Can add & edit plans" : "Can add & check items"
        case .makeViewer: return "View only"
        case .makeAdmin: return isTrip ? TripAIText.makeTripAdmin : GroupText.makeAdmin
        case .removeAdmin: return TripAIText.removeAdmin
        case .stepDown: return TripAIText.stepDownAsAdmin
        case .transfer: return MembershipText.transferMenu
        case .remove: return isTrip ? "Remove from Trip" : "Remove from List"
        }
    }

    /// The accessibility identifier of an action's menu button.
    static func identifier(_ action: Action) -> String {
        switch action {
        case .makeEditor: return "member-role-editor"
        case .makeViewer: return "member-role-viewer"
        case .makeAdmin: return "trip-admin-make"
        case .removeAdmin: return "trip-admin-remove"
        case .stepDown: return "trip-admin-stepDown"
        case .transfer: return "member-transfer-ownership"
        case .remove: return "member-remove"
        }
    }
}


/// What the People sheet says about admins on a list or a group (docs/groups/DESIGN.md P2). OWNER REVIEW, and no promises.
nonisolated enum GroupText {
    static let makeAdmin = "Make Admin"
    static func makeAdminTitle(_ name: String) -> String { "Make \(name) an Admin?" }
    static func removeAdminTitle(_ name: String) -> String { "Remove \(name) as Admin?" }
    static let adminPowers = "Admins can approve ticks, remove any item and manage members who aren't admins. Only you change the List Rules."
    static let viewerBecomesEditor = "They'll also be able to edit."
    static let removeAdminNote = "They can still add and edit items."
    static let stepDownTitle = "Step Down as Admin?"
    static let stepDownNote = "You'll still be able to add and edit items."
    /// On a list in a group (OWNER REVIEW).
    static let leaveViaGroup = "This list is in a folder. To leave, or to hand over ownership or admins, use the folder."
    static func openGroupPeople(_ name: String) -> String { "Open \(name)" }

    static func confirmation(_ action: TripAIAdminRules.Action, name: String, role: String) -> (title: String, message: String) {
        switch action {
        case .make: return (makeAdminTitle(name), adminPowers + (role == "viewer" ? " " + viewerBecomesEditor : ""))
        case .remove: return (removeAdminTitle(name), removeAdminNote)
        case .stepDown: return (stepDownTitle, stepDownNote)
        }
    }
}
