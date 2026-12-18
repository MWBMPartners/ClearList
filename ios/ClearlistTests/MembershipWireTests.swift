//
//  MembershipWireTests.swift
//  ClearlistTests
//
//  The membership RPCs' wire (API_CONTRACT §3.31-§3.35; run-notes loop-members-client-spec.md §2, §7): the members
//  state, the leave reply, every refusal and its words, and the availability probe. Android ports these under the
//  same names (`core/data` `MembershipWireTest`).
//

import Foundation
import Testing
@testable import Clearlist

@Suite struct MembershipWireTests {
    private static let list = UUID(uuidString: "00000000-0000-4000-8000-0000000000F1")!
    private static let member = "00000000-0000-4000-8000-0000000000A2"

    private func body(_ code: String?, _ hint: String? = nil) -> Data {
        var object: [String: Any] = ["message": "refused"]
        if let code { object["code"] = code }
        if let hint { object["hint"] = hint }
        return (try? JSONSerialization.data(withJSONObject: object)) ?? Data()
    }

    @Test func decodesMembersState() throws {
        let json = """
        {"listId":"00000000-0000-4000-8000-0000000000f1","ownerId":"00000000-0000-4000-8000-0000000000a1","isTrip":true,
         "myRole":"owner","canManageMembers":true,"canManageAdmins":true,"canTransfer":true,
         "successorId":"00000000-0000-4000-8000-0000000000a2",
         "members":[{"userId":"00000000-0000-4000-8000-0000000000a1","role":"owner","displayName":"Olive","joinedAt":"2026-01-01T00:00:00Z","isAdmin":false},
                    {"userId":"00000000-0000-4000-8000-0000000000a2","role":"editor","displayName":"Sam","joinedAt":"2026-01-02T00:00:00Z","isAdmin":true}]}
        """
        let state = try MembersState.decode(Data(json.utf8))
        #expect(state.isTrip && state.myRole == "owner" && state.canManageMembers && state.canManageAdmins && state.canTransfer)
        #expect(state.members.count == 2 && state.members[1].isAdmin && state.members[1].displayName == "Sam")
        #expect(state.successor?.displayName == "Sam")
        #expect(state.shareMembers.map(\.role) == ["owner", "editor"] && state.shareMembers.map(\.displayName) == ["Olive", "Sam"])
    }

    @Test func membersStateIgnoresUnknownKeys() throws {
        let json = """
        {"listId":"a","ownerId":"b","future":{"x":1},"successorId":null,
         "members":[{"userId":"b","role":"owner","displayName":null,"somethingNew":[1,2]}]}
        """
        let state = try MembersState.decode(Data(json.utf8))
        #expect(state.successorId == nil && state.successor == nil)
        #expect(!state.isTrip && !state.canTransfer && state.myRole == "viewer")
        #expect(state.members.first?.displayName == nil && state.members.first?.isAdmin == false)
    }

    @Test func leaveReplyLeftFalseIsDone() throws {
        let gone = try JSONDecoder().decode(LeaveReply.self, from: Data(#"{"listId":"x","left":false,"newOwnerId":null}"#.utf8))
        #expect(!gone.left && gone.newOwnerId == nil)
        let owner = try JSONDecoder().decode(LeaveReply.self, from: Data(#"{"listId":"x","left":true,"newOwnerId":"y","extra":1}"#.utf8))
        #expect(owner.left && owner.newOwnerId == "y")
    }

    @Test func refusalHintsMapToMessages() {
        func message(_ code: String, _ hint: String?, name: String? = "Ada", trip: Bool = true) -> String? {
            let refusal = MembershipWire.refusal(status: code == "42501" ? 403 : 400, data: body(code, hint))
            return MembershipWire.message(for: refusal, name: name, isTrip: trip)
        }
        func refusal(_ code: String, _ hint: String?) -> MembershipRefusal {
            MembershipWire.refusal(status: 400, data: body(code, hint))
        }
        #expect(refusal("42501", "account_unavailable") == .accountUnavailable)
        #expect(refusal("42501", "forbidden") == .forbidden && message("42501", "forbidden") == nil)
        #expect(message("42501", "not_admin") == "Only admins can manage members.")
        #expect(message("42501", "owner_only") == "Only the owner can do that.")
        #expect(message("22023", "invalid_request") == "Something went wrong. Try again.")
        #expect(message("23514", "owner") == "The owner's role can't be changed.")
        #expect(message("23514", "not_member") == "Ada isn't on this trip any more.")
        #expect(message("23514", "not_member", trip: false) == "Ada isn't on this list any more.")
        #expect(message("23514", "not_member", name: nil) == "They aren't on this trip any more.")
        #expect(refusal("23514", "self") == .selfRemoval)
        #expect(message("23514", "sole_member") == "You're the only one on this trip. Stop sharing or delete it instead.")
        #expect(message("23514", "sole_member", trip: false) == "You're the only one on this list. Stop sharing or delete it instead.")
        #expect(refusal("23514", "deleted") == .deleted && message("23514", "deleted") == nil)
        #expect(MembershipRefusal.forbidden.isSilent && MembershipRefusal.deleted.isSilent && !MembershipRefusal.notAdmin.isSilent)
        #expect(refusal("XX000", nil) == .other)
        #expect(MembershipWire.refusal(status: 500, data: Data("not json".utf8)) == .other)
    }

    @Test func probe404HidesNewControls_probe403ShowsThem() {
        #expect(MembershipWire.availability(status: 404, data: body("PGRST202")) == false)
        #expect(MembershipWire.availability(status: 403, data: body("42501", "forbidden")) == true)
        // Anything else says nothing: asked again later, absent meanwhile.
        #expect(MembershipWire.availability(status: 404, data: body(nil)) == nil)
        #expect(MembershipWire.availability(status: 500, data: Data()) == nil)
        #expect(MembershipWire.availability(status: 200, data: Data("{}".utf8)) == nil)
    }

    @Test func requestsUseLowercaseIdsAndNoCallerId() {
        let list = Self.list
        let bodies: [[String: Any]] = [
            MembershipWire.listBody(list),
            MembershipWire.roleBody(list: list, member: Self.member, role: "viewer"),
            MembershipWire.removeBody(list: list, member: Self.member),
            MembershipWire.leaveBody(list),
            MembershipWire.transferBody(list: list, newOwner: Self.member),
        ]
        #expect(Set(bodies[0].keys) == ["p_list"] && Set(bodies[1].keys) == ["p_list", "p_member", "p_role"])
        #expect(Set(bodies[2].keys) == ["p_list", "p_member"] && Set(bodies[3].keys) == ["p_list"])
        #expect(Set(bodies[4].keys) == ["p_list", "p_new_owner"])
        for body in bodies {
            for (key, value) in body {
                guard let text = value as? String, key != "p_role" else { continue }
                #expect(text == text.lowercased(), "\(key) is lowercase")
            }
        }
        #expect(bodies[1]["p_role"] as? String == "viewer")
        #expect(MembershipWire.probeBody["p_list"] as? String == "00000000-0000-0000-0000-000000000000")
        #expect(MembershipWire.setRolePath == "/rest/v1/rpc/clearlist_set_member_role")
        #expect(MembershipWire.removePath == "/rest/v1/rpc/clearlist_remove_member")
        #expect(MembershipWire.leavePath == "/rest/v1/rpc/clearlist_leave_list")
        #expect(MembershipWire.transferPath == "/rest/v1/rpc/clearlist_transfer_ownership")
        #expect(MembershipWire.listMembersPath == "/rest/v1/rpc/clearlist_list_members")
    }
}
