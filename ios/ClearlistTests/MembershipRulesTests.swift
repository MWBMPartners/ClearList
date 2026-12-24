//
//  MembershipRulesTests.swift
//  ClearlistTests
//
//  Membership authority, leaving, ownership transfer and succession (run-notes loop-members-client-spec.md §3, §7):
//  what each person sees on each row of the People sheet, the Leave and Transfer words, and the older server.
//  Android ports these under the same names (`core/features-logic` `MembershipRulesTest`).
//

import Foundation
import Testing
@testable import Clearlist

@Suite struct MembershipRulesTests {
    private static let list = "00000000-0000-4000-8000-0000000000f1"
    private static let olive = "00000000-0000-4000-8000-0000000000a1"   // the owner
    private static let sam = "00000000-0000-4000-8000-0000000000a2"     // a delegated admin
    private static let mia = "00000000-0000-4000-8000-0000000000a3"     // another delegated admin
    private static let ada = "00000000-0000-4000-8000-0000000000a4"     // an editor
    private static let jo = "00000000-0000-4000-8000-0000000000a5"      // a viewer

    private static let members: [MembersState.Member] = [
        .init(userId: olive, role: "owner", displayName: "Olive"),
        .init(userId: sam, role: "editor", displayName: "Sam", isAdmin: true),
        .init(userId: mia, role: "editor", displayName: "Mia", isAdmin: true),
        .init(userId: ada, role: "editor", displayName: "Ada"),
        .init(userId: jo, role: "viewer", displayName: "Jo"),
    ]

    private func state(as me: String, trip: Bool = true, members: [MembersState.Member] = MembershipRulesTests.members,
                       successor: String? = MembershipRulesTests.sam) -> MembersState {
        let owner = me == Self.olive
        let admin = members.first { $0.userId == me }?.isAdmin == true
        return MembersState(listId: Self.list, ownerId: Self.olive, isTrip: trip,
                            myRole: members.first { $0.userId == me }?.role ?? "viewer",
                            canManageMembers: owner || admin, canManageAdmins: owner, canTransfer: owner,
                            successorId: successor, members: members)
    }

    private func actions(_ target: String, as me: String, state: MembersState, switchOn: Bool = true) -> [MembershipRules.Action] {
        MembershipRules.actions(member: state.member(target)!, me: me, state: state, adminSwitchOn: switchOn)
    }

    @Test func ownerSeesRoleAdminTransferAndRemoveOnEveryOtherRow() {
        let s = state(as: Self.olive)
        #expect(actions(Self.olive, as: Self.olive, state: s) == [], "The owner's own row has no menu")
        #expect(actions(Self.ada, as: Self.olive, state: s) == [.makeEditor, .makeViewer, .makeAdmin, .transfer, .remove])
        #expect(actions(Self.jo, as: Self.olive, state: s) == [.makeEditor, .makeViewer, .makeAdmin, .transfer, .remove])
        #expect(actions(Self.sam, as: Self.olive, state: s) == [.makeEditor, .makeViewer, .removeAdmin, .transfer, .remove])
        // Make Trip Admin needs the trip's switch.
        #expect(actions(Self.ada, as: Self.olive, state: s, switchOn: false) == [.makeEditor, .makeViewer, .transfer, .remove])
        // The words and identifiers (testTags) the menu uses.
        #expect(MembershipRules.title(.transfer, isTrip: true) == "Transfer Ownership…")
        #expect(MembershipRules.title(.remove, isTrip: true) == "Remove from Trip" && MembershipRules.title(.remove, isTrip: false) == "Remove from List")
        #expect(MembershipRules.title(.makeEditor, isTrip: true) == "Can add & edit plans")
        #expect(MembershipRules.title(.makeEditor, isTrip: false) == "Can add & check items")
        #expect(MembershipRules.title(.makeViewer, isTrip: true) == "View only")
        let ids = [MembershipRules.Action.makeEditor, .makeViewer, .remove, .transfer, .makeAdmin, .removeAdmin, .stepDown].map(MembershipRules.identifier)
        #expect(ids == ["member-role-editor", "member-role-viewer", "member-remove", "member-transfer-ownership",
                        "trip-admin-make", "trip-admin-remove", "trip-admin-stepDown"])
    }

    @Test func delegatedAdminSeesRoleAndRemoveOnNonAdminsOnly() {
        let s = state(as: Self.sam)
        #expect(actions(Self.ada, as: Self.sam, state: s) == [.makeEditor, .makeViewer, .remove])
        #expect(actions(Self.jo, as: Self.sam, state: s) == [.makeEditor, .makeViewer, .remove])
        for action in [MembershipRules.Action.makeAdmin, .removeAdmin, .transfer] {
            #expect(!actions(Self.ada, as: Self.sam, state: s).contains(action), "\(action) is the owner's")
        }
    }

    @Test func delegatedAdminSeesNothingOnAdminsOrTheOwner() {
        let s = state(as: Self.sam)
        #expect(actions(Self.mia, as: Self.sam, state: s) == [], "Another admin's row")
        #expect(actions(Self.olive, as: Self.sam, state: s) == [], "The owner's row")
        #expect(MembershipRules.badge(for: s.member(Self.mia)!, state: s) == "Admin")
        #expect(MembershipRules.badge(for: s.member(Self.olive)!, state: s) == "Owner · Admin")
    }

    @Test func delegatedAdminStepsDownOnOwnRowOnly() {
        let s = state(as: Self.sam)
        #expect(actions(Self.sam, as: Self.sam, state: s) == [.stepDown])
        #expect(MembershipRules.title(.stepDown, isTrip: true) == "Step Down as Admin")
        #expect(MembershipRules.title(.removeAdmin, isTrip: true) == "Remove Admin")
        #expect(MembershipRules.title(.makeAdmin, isTrip: true) == "Make Trip Admin")
    }

    @Test func editorsAndViewersSeeNoMemberControls() {
        for me in [Self.ada, Self.jo] {
            let s = state(as: me)
            for target in [Self.olive, Self.sam, Self.mia, Self.ada, Self.jo] {
                #expect(actions(target, as: me, state: s) == [], "\(me) on \(target)")
            }
        }
    }

    @Test func plainListOwnerMakesAdminsAndTransfers() {
        let plain: [MembersState.Member] = [
            .init(userId: Self.olive, role: "owner", displayName: "Olive"),
            .init(userId: Self.ada, role: "editor", displayName: "Ada"),
            .init(userId: Self.jo, role: "viewer", displayName: "Jo"),
        ]
        // P2: the owner of any root that isn't in a group manages admins and transfers; the server says so.
        let s = state(as: Self.olive, trip: false, members: plain)
        #expect(actions(Self.ada, as: Self.olive, state: s) == [.makeEditor, .makeViewer, .makeAdmin, .transfer, .remove])
        #expect(MembershipRules.title(.remove, isTrip: false) == "Remove from List")
        #expect(MembershipRules.badge(for: s.member(Self.olive)!, state: s) == "Owner")
        #expect(MembershipRules.badge(for: s.member(Self.ada)!, state: s) == nil)
    }

    /// On a list in a group `canManageAdmins` and `canTransfer` are false (docs/groups/DESIGN.md §4 §3.31): the owner
    /// manages members, and leaving or handing over is the group's.
    @Test func aListInAGroupLeavesAdminsAndOwnershipToTheGroup() throws {
        let json = """
        {"listId":"\(Self.list)","ownerId":"\(Self.olive)","isTrip":false,"isGroup":false,"groupId":"00000000-0000-4000-8000-0000000000ff",
         "myRole":"owner","canManageMembers":true,"canManageAdmins":false,"canTransfer":false,"successorId":null,
         "members":[{"userId":"\(Self.olive)","role":"owner"},{"userId":"\(Self.ada)","role":"editor"},{"userId":"\(Self.sam)","role":"editor","isAdmin":true}],
         "groupMembers":[{"userId":"\(Self.jo)","role":"viewer"}]}
        """
        let s = try MembersState.decode(Data(json.utf8))
        #expect(s.isInGroup && !s.isGroup && s.groupMembers.count == 1)
        #expect(actions(Self.ada, as: Self.olive, state: s) == [.makeEditor, .makeViewer, .remove])
        #expect(actions(Self.sam, as: Self.olive, state: s) == [], "A grouped list's admins are its group's")
        #expect(MembershipRules.leave(state: s, available: true, isOwner: true) == .viaGroup)
        // A plain list's reply names no group.
        let plain = try MembersState.decode(Data(#"{"listId":"a","ownerId":"b","groupId":null,"members":[]}"#.utf8))
        #expect(!plain.isInGroup)
    }

    @Test func inGroupRefusalsSayWhatToDoOnTheGroup() {
        let body = Data(#"{"code":"23514","hint":"in_group","message":"clearlist_members: transfer the group instead"}"#.utf8)
        let refusal = MembershipWire.refusal(status: 400, data: body)
        #expect(refusal == .inGroup)
        #expect(MembershipWire.message(for: refusal, name: nil, isTrip: false, op: .transfer) == "This list is in a folder. Transfer the folder instead.")
        #expect(MembershipWire.message(for: refusal, name: nil, isTrip: false, op: .leave) == "This list is in a folder. Leave the folder instead.")
        #expect(!refusal.isSilent)
    }

    @Test func memberBeingDeletedOffersOnlyRemove() {
        var members = Self.members
        members[3].isDeleting = true   // Ada
        let owner = state(as: Self.olive, members: members)
        #expect(actions(Self.ada, as: Self.olive, state: owner) == [.remove])
        let admin = state(as: Self.sam, members: members)
        #expect(actions(Self.ada, as: Self.sam, state: admin) == [.remove])
        let viewer = state(as: Self.jo, members: members)
        #expect(actions(Self.ada, as: Self.jo, state: viewer) == [])
    }

    @Test func everyoneSeesLeave_ownerOnlyWithASuccessor() {
        // Members always may leave (with or without the feature).
        for me in [Self.sam, Self.ada, Self.jo] {
            #expect(MembershipRules.leave(state: state(as: me), available: true, isOwner: false) == .available)
            #expect(MembershipRules.leave(state: nil, available: false, isOwner: false) == .available)
        }
        // An owner: with the feature and a successor; leaving deletes when nobody can take over; hidden without the feature.
        #expect(MembershipRules.leave(state: state(as: Self.olive), available: true, isOwner: true) == .available)
        #expect(MembershipRules.leave(state: state(as: Self.olive, successor: nil), available: true, isOwner: true) == .deletes)
        #expect(MembershipRules.leave(state: nil, available: false, isOwner: true) == .hidden)
        #expect(MembershipRules.leave(state: state(as: Self.olive), available: false, isOwner: true) == .hidden)
        #expect(MembershipText.leaveButton(isTrip: true) == "Leave Trip" && MembershipText.leaveButton(isTrip: false) == "Leave List")
        // The last person leaving deletes: the words (the sheet shows them for `.deletes` and for the server's `sole_member`).
        #expect(MembershipText.deleteTitle("Spring tour") == "Delete “Spring tour”?")
        #expect(MembershipText.deleteMessage(isTrip: true) == "You're the last person on this trip, so leaving deletes it for good.")
        #expect(MembershipText.deleteMessage(isTrip: false) == "You're the last person on this list, so leaving deletes it for good.")
        #expect(MembershipText.deleteButton(isTrip: true) == "Delete Trip" && MembershipText.deleteButton(isTrip: false) == "Delete List")
    }

    @Test func ownerLeaveConfirmationNamesTheSuccessor() {
        let s = state(as: Self.olive)
        let name = s.successor?.displayName
        #expect(name == "Sam")
        #expect(MembershipText.leaveTitle("Lisbon") == "Leave “Lisbon”?")
        #expect(MembershipText.ownerLeaveMessage(successor: name ?? "", isTrip: true)
                == "Sam will become the owner and can manage everyone on it. The trip will be removed from your device. Invite links you've sent will stop working.")
        #expect(MembershipText.ownerLeaveMessage(successor: "Sam", isTrip: false)
                == "Sam will become the owner and can manage everyone on it. The list will be removed from your device. Invite links you've sent will stop working.")
        // A member's leave is unchanged.
        #expect(MembershipText.memberLeaveMessage(isTrip: true) == "The trip will be removed from your device. The owner and other members keep it.")
        #expect(MembershipText.memberLeaveMessage(isTrip: false) == "The list will be removed from your device. The owner and other members keep it.")
        // The successor changed (or went) after a refresh: the name follows the state, nobody makes the button disabled.
        let changed = state(as: Self.olive, successor: Self.mia)
        #expect(changed.successor?.displayName == "Mia")
        #expect(state(as: Self.olive, successor: nil).successor == nil)
    }

    @Test func transferConfirmationNamesNewOwnerAndSaysOwnerStaysAdmin() {
        #expect(MembershipText.transferTitle("Ada") == "Make Ada the Owner?")
        #expect(MembershipText.transferMessage(name: "Ada", list: "Lisbon", isTrip: true)
                == "Ada will own “Lisbon” and decide who's on it and who's an admin. You'll stay on the trip as an admin, and can step down or leave later. Invite links you've sent will stop working.")
        #expect(MembershipText.transferOwnership == "Transfer Ownership" && MembershipText.couldntTransfer == "Couldn't Transfer Ownership")
    }

    @Test func transferConfirmationNamesNewOwnerAndSaysOwnerStaysEditor() {
        #expect(MembershipText.transferMessage(name: "Ada", list: "Groceries", isTrip: false)
                == "Ada will own “Groceries” and decide who's on it. You'll stay on the list as an editor, and can leave later. Invite links you've sent will stop working.")
    }

    @Test func withoutProbeOnlyOwnerControlsAsBefore() {
        // No members state (the server lacks the feature, or none was read): today's owner-only menu.
        #expect(MembershipRules.legacyActions(member: Self.ada, role: "editor", me: Self.olive, iAmOwner: true) == [.makeEditor, .makeViewer, .remove])
        #expect(MembershipRules.legacyActions(member: Self.olive, role: "owner", me: Self.olive, iAmOwner: true) == [])
        #expect(MembershipRules.legacyActions(member: Self.ada, role: "editor", me: Self.sam, iAmOwner: false) == [], "A delegated admin gets nothing")
        // The owner's Leave and Transfer don't exist without the feature.
        #expect(MembershipRules.leave(state: nil, available: false, isOwner: true) == .hidden)
        // And the trip admin rules are the owner's alone, as the spec says.
        let id = UUID(uuidString: Self.olive)!
        let admin = UUID(uuidString: Self.sam)!
        let ai = TripAIState(tripId: UUID(), mode: .shared, ownerId: id, adminIds: [admin], serverTime: Date())
        #expect(TripAIAdminRules.actions(member: Self.ada, role: "editor", me: Self.olive, state: ai) == [.make])
        #expect(TripAIAdminRules.actions(member: Self.ada, role: "editor", me: Self.sam, state: ai) == [])
        #expect(TripAIAdminRules.actions(member: Self.mia, role: "editor", me: Self.sam, state: ai) == [])
        #expect(TripAIAdminRules.actions(member: Self.sam, role: "editor", me: Self.sam, state: ai) == [.stepDown])
    }
}
