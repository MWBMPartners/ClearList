//
//  UtilitiesGroupActions.swift
//  Clearlist
//
//  What the Folders tab offers for a folder, and what it says before the bigger ones (ClearList V2 G7). Permissions
//  are V1's: a view-only member changes nothing; who may manage members and transfer ownership is the People sheet's.
//  Words are OWNER REVIEW.
//

import Foundation

nonisolated enum GroupActionRules {
    enum Action: String, CaseIterable { case colour, rename, people, archive, leave, delete }

    /// `isAdmin`: the owner or a delegated admin. `canLeave`: false for an owner on a server without ownership hand-over.
    static func actions(isShared: Bool, role: String?, isAdmin: Bool, membershipAvailable: Bool?) -> [Action] {
        let revoked = isShared && role == "revoked"
        let viewer = isShared && (role == "viewer" || revoked)
        var result: [Action] = []
        if !viewer { result += [.colour, .rename] }
        if !revoked && (!isShared || role == "owner" || isAdmin) { result.append(.people) }
        if !viewer || revoked { result.append(.archive) }
        if isShared && !revoked && (role != "owner" || membershipAvailable != false) { result.append(.leave) }
        if !isShared || role == "owner" { result.append(.delete) }
        return result
    }

    static func archiveMessage(isShared: Bool) -> String {
        "Its lists go to the Archive with it and come back when you restore it. Nothing is deleted."
            + (isShared ? " This is only for you: everyone else keeps using the folder." : "")
    }

    static let memberLeaveMessage =
        "The folder and the lists you have through it are removed from this device. Lists shared with you on their own stay. Everyone else keeps them all."

    static func ownerLeaveMessage(successor: String) -> String {
        "\(successor) will become the owner. The folder and its lists are removed from this device, and everyone else keeps them. Invite links you've sent will stop working."
    }

    /// The owner who is the only person in the folder: there is nobody to leave it to.
    static let soleOwnerMessage = "You're the only person in this folder, so there is nobody to leave it to. You can delete the folder and keep its lists."

    /// `isShared`: a list in it is shared.
    static func deleteMessage(isShared: Bool) -> String {
        "Lists you keep go back to the Lists tab."
            + (isShared ? " Deleting a shared list stops sharing it if it's yours, and leaves it if it isn't." : "")
    }
}
