//
//  SharedListSyncEngineMembershipTests.swift
//  ClearlistTests
//
//  The sync engine's membership authority, leaving, ownership transfer and succession (run-notes
//  loop-members-client-spec.md §4, §7): a real `SharedListSyncEngine` over an in-memory store and a scripted PostgREST
//  (`TreeServer`, whose `intercept` answers the RPCs). Each test fails when the engine line it names is deleted. No
//  network. Android ports these under the same names (`core/data` `SharedListSyncEngineMembershipTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

@MainActor
@Suite(.serialized) final class SharedListSyncEngineMembershipTests {
    private let device: TreeDevice
    private nonisolated let scope: String
    private static let sam = "00000000-0000-4000-8000-0000000000a2"
    private static let mia = "00000000-0000-4000-8000-0000000000a3"

    init() throws {
        device = try TreeDevice()
        scope = device.scope
    }

    deinit { TreeDevice.removeDefaults(scope: scope) }

    // MARK: Scripted RPCs

    /// What the scripted server answers: the probe, the members state per call, the leave reply.
    private final class Script {
        var present = true
        var state: [String: Any] = [:]
        var leave: [String: Any] = [:]
        var refusal: (code: String, hint: String, status: Int)?
    }

    private func answer(_ status: Int, _ json: Any) -> (Data, URLResponse) {
        let data = (try? JSONSerialization.data(withJSONObject: json)) ?? Data("{}".utf8)
        return (data, HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
    }

    private func install(_ script: Script) {
        device.server.intercept = { [weak self] request in
            guard let self, let path = request.url?.path, path.hasPrefix("/rest/v1/rpc/clearlist_") else { return nil }
            let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any] ?? [:]
            if path == MembershipWire.listMembersPath, body["p_list"] as? String == MembershipWire.zeroID {
                return script.present ? self.answer(403, ["code": "42501", "hint": "forbidden", "message": "Not a member"])
                                      : self.answer(404, ["code": "PGRST202", "message": "no function"])
            }
            if let refusal = script.refusal {
                return self.answer(refusal.status, ["code": refusal.code, "hint": refusal.hint, "message": "refused"])
            }
            return path == MembershipWire.leavePath ? self.answer(200, script.leave) : self.answer(200, script.state)
        }
    }

    private func stateJSON(root: UUID, owner: String, myRole: String, members: [(String, String, String, Bool)],
                           successor: String?, trip: Bool = true) -> [String: Any] {
        ["listId": lower(root), "ownerId": owner, "isTrip": trip, "myRole": myRole,
         "canManageMembers": myRole == "owner" || (trip && myRole == "editor"), "canManageAdmins": myRole == "owner" && trip,
         "canTransfer": myRole == "owner", "successorId": successor.map { $0 as Any } ?? NSNull(),
         "members": members.map { ["userId": $0.0, "role": $0.1, "displayName": $0.2, "joinedAt": "2026-12-01T00:00:00Z", "isAdmin": $0.3] }]
    }

    private func rpcWrites(_ path: String) -> [[String: Any]] {
        device.server.writes.filter { $0.path == path }.compactMap { $0.body as? [String: Any] }
    }

    // MARK: Leaving

    @Test func ownerLeaveCallsRpcPostsNoLeftRowAndDeletesTheLocalTree() async throws {
        let root = device.trip()
        let rome = device.stop("Rome", under: root)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        try await device.start()
        let script = Script()
        script.leave = ["listId": lower(root.id), "left": true, "newOwnerId": Self.sam]
        install(script)
        await device.engine.probeMembershipIfNeeded()
        #expect(device.engine.membershipAvailable == true)
        device.server.clearLog()
        let (rootID, romeID) = (root.id, rome.id)

        try await device.engine.leaveList(root)

        let leaves = rpcWrites(MembershipWire.leavePath)
        #expect(leaves.count == 1 && leaves.first?["p_list"] as? String == lower(rootID), "One leave call, the root's lowercase id")
        #expect(device.server.count("POST /rest/v1/list_activity") == 0, "The server writes the left row, not the app")
        #expect(device.server.count("DELETE /rest/v1/list_shares") == 0, "No membership DELETE")
        try device.context.save()
        #expect(device.list(rootID) == nil && device.list(romeID) == nil, "The whole local tree is gone")
    }

    @Test func memberLeaveCallsRpcWhenPresent_fallsBackToDeleteWhen404() async throws {
        // The server has the feature: the RPC, no activity row, no DELETE.
        let list = device.sharedList("Groceries", role: "editor", owner: Self.sam)
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, owner: Self.sam, layout: nil)
        try await device.start()
        let present = Script()
        present.leave = ["listId": lower(list.id), "left": true, "newOwnerId": NSNull()]
        install(present)
        await device.engine.probeMembershipIfNeeded()
        device.server.clearLog()
        let id = list.id
        try await device.engine.leaveList(list)
        #expect(rpcWrites(MembershipWire.leavePath).count == 1)
        #expect(device.server.count("POST /rest/v1/list_activity") == 0 && device.server.count("DELETE /rest/v1/list_shares") == 0)
        try device.context.save()
        #expect(device.list(id) == nil)

        // An older server (404 PGRST202): the left row, then the membership DELETE, as before.
        let fresh = try TreeDevice()
        defer { TreeDevice.removeDefaults(scope: fresh.scope) }
        let list2 = fresh.sharedList("Pantry", role: "editor", owner: Self.sam)
        fresh.server.put(list2.id, name: "Pantry", parent: nil, root: nil, owner: Self.sam, layout: nil)
        try await fresh.start()
        fresh.server.intercept = { [weak self] request in
            guard let self, request.url?.path == MembershipWire.listMembersPath else { return nil }
            return self.answer(404, ["code": "PGRST202", "message": "no function"])
        }
        await fresh.engine.probeMembershipIfNeeded()
        #expect(fresh.engine.membershipAvailable == false)
        fresh.server.clearLog()
        try await fresh.engine.leaveList(list2)
        #expect(fresh.server.count("POST /rest/v1/list_activity") == 1, "The left row")
        #expect(fresh.server.count("DELETE /rest/v1/list_shares") == 1, "The membership DELETE")
        #expect(fresh.server.count("POST /rest/v1/rpc/clearlist_leave_list") == 0)
    }

    @Test func soleMemberRefusalThrowsTheDeleteBackstop() async throws {
        let root = device.trip()
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        try await device.start()
        let script = Script()
        install(script)
        await device.engine.probeMembershipIfNeeded()
        script.refusal = ("23514", "sole_member", 400)
        do {
            try await device.engine.leaveList(root)
            Issue.record("A sole member's leave must be refused")
        } catch let error as MembershipError {
            #expect(error.refusal == .soleMember, "The sheet answers it with the delete confirmation")
        }
        #expect(!root.isDeleted && root.shareRole == "owner", "Nothing was removed locally")
    }

    // MARK: Transfer

    @Test func transferMakesMeEditorAndStopsOwnerOnlyColumns() async throws {
        let root = device.trip()
        let rome = device.stop("Rome", under: root)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil)
        device.server.put(rome.id, name: "Rome", parent: root.id, root: root.id)
        try await device.start()
        let script = Script()
        script.state = stateJSON(root: root.id, owner: Self.sam, myRole: "editor",
                                 members: [(Self.sam, "owner", "Sam", false), (scope, "editor", "Me", true)], successor: Self.sam)
        install(script)
        await device.engine.probeMembershipIfNeeded()
        device.server.clearLog()
        let sam = ListShareMember(id: "m", listId: lower(root.id), userId: Self.sam, role: "editor", displayName: "Sam")

        try await device.engine.transferOwnership(to: sam, in: root)

        let calls = rpcWrites(MembershipWire.transferPath)
        #expect(calls.count == 1 && calls.first?["p_new_owner"] as? String == Self.sam && calls.first?["p_list"] as? String == lower(root.id))
        #expect(root.shareRole == "editor" && rome.shareRole == "editor", "The reply makes me an editor on the whole trip")
        #expect(root.shareOwnerId == Self.sam)
        #expect(device.engine.membersState(of: root.id)?.myRole == "editor")

        // Owner-only columns no longer go: a rename is sent, the structure group isn't.
        device.server.clearLog()
        root.name = "Italy 2027"
        device.engine.pushListMetadata(root)
        for _ in 0..<200 where device.server.count("PATCH /rest/v1/grocery_lists") == 0 { try? await Task.sleep(nanoseconds: 10_000_000) }
        let patch = try #require(device.server.writes.first { $0.method == "PATCH" && $0.path == "/rest/v1/grocery_lists" }?.body as? [String: Any])
        #expect(patch["name"] as? String == "Italy 2027")
        #expect(patch["layout"] == nil && patch["parent_list_id"] == nil && patch["root_list_id"] == nil)
    }

    @Test func newOwnerDropsCachedInviteLinks() async throws {
        let list = device.sharedList("Groceries", role: "owner")
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, layout: nil)
        try await device.start()
        let script = Script()
        script.state = stateJSON(root: list.id, owner: Self.sam, myRole: "editor",
                                 members: [(Self.sam, "owner", "Sam", false), (scope, "editor", "Me", false)], successor: Self.sam, trip: false)
        install(script)
        await device.engine.probeMembershipIfNeeded()

        // A link this owner made, whose token the phone keeps for sending it again.
        let invite = try await device.engine.createInvite(for: list, role: "editor")
        InviteTokenStore.save("0123456789abcdef0123456789abcdef", forInvite: invite.id)
        defer { InviteTokenStore.remove(forInvite: invite.id) }
        #expect(InviteTokenStore.token(forInvite: invite.id) != nil)

        // Another device handed the list over; this device's next members refresh shows the new owner.
        try await device.engine.refreshMembers(listID: list.id)
        #expect(list.shareOwnerId == Self.sam && list.shareRole == "editor")
        #expect(InviteTokenStore.token(forInvite: invite.id) == nil, "The revoked link's token is forgotten")
    }

    // MARK: Becoming and losing the owner

    @Test func becomingOwnerFromMembersRefreshSeedsBaselines() async throws {
        let root = device.trip(role: "viewer", owner: Self.sam)
        device.server.put(root.id, name: "Italy", parent: nil, root: nil, owner: Self.sam)
        try await device.start()
        let script = Script()
        script.state = stateJSON(root: root.id, owner: scope, myRole: "owner",
                                 members: [(scope, "owner", "Me", false), (Self.sam, "editor", "Sam", false)], successor: Self.sam)
        install(script)
        await device.engine.probeMembershipIfNeeded()
        device.server.clearLog()

        try await device.engine.refreshMembers(listID: root.id)

        #expect(root.shareRole == "owner" && root.shareOwnerId == scope)
        #expect(root.isSharedRemotely && root.shareRole != "revoked")
        // Nothing is re-uploaded: no list or plan rows were written.
        #expect(device.server.writes.allSatisfy { $0.path.hasPrefix("/rest/v1/rpc/") || $0.path == "/rest/v1/list_shares" })
    }

    @Test func emptyListGetRevokesEvenACachedOwner() async throws {
        let root = device.trip()   // owner, but the server's row is hidden (the owner left on another device)
        try await device.start()
        await device.engine.reconcileUnit(root.id)
        #expect(root.shareRole == "revoked" && root.isArchived)
    }

    @Test func missingOwnMembershipWithAnotherOwnerRevokes() async throws {
        let list = device.sharedList("Groceries", role: "owner")
        // The list's own row names someone else; this account's membership is gone.
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, owner: Self.sam, layout: nil)
        device.server.members[lower(list.id)] = [device.membership("m-sam", user: Self.sam, role: "owner", name: "Sam", of: list.id)]
        try await device.start()
        try await device.engine.refreshMembers(listID: list.id)
        #expect(list.shareRole == "revoked")
    }

    @Test func legacyOwnerWithoutMembershipRowIsNotRevoked() async throws {
        let list = device.sharedList("Groceries", role: "owner")
        // An older list without an owner row: the list's own row still names this account.
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, layout: nil)
        device.server.members[lower(list.id)] = [device.membership("m-sam", user: Self.sam, role: "editor", name: "Sam", of: list.id)]
        try await device.start()
        try await device.engine.refreshMembers(listID: list.id)
        #expect(list.shareRole == "owner" && list.isSharedRemotely)
    }

    // MARK: Role changes and removals

    @Test func roleChangeAndRemovalUseRpcsAndApplyTheReply() async throws {
        let list = device.sharedList("Groceries", role: "owner")
        device.server.put(list.id, name: "Groceries", parent: nil, root: nil, layout: nil)
        try await device.start()
        let script = Script()
        install(script)
        await device.engine.probeMembershipIfNeeded()
        let ada = ListShareMember(id: "m", listId: lower(list.id), userId: "00000000-0000-4000-8000-0000000000A4", role: "editor", displayName: "Ada")

        script.state = stateJSON(root: list.id, owner: scope, myRole: "owner",
                                 members: [(scope, "owner", "Me", false), (ada.userId.lowercased(), "viewer", "Ada", false)],
                                 successor: ada.userId.lowercased(), trip: false)
        device.server.clearLog()
        try await device.engine.updateRole(of: ada, to: "viewer", in: list)
        let role = try #require(rpcWrites(MembershipWire.setRolePath).first)
        #expect(role["p_role"] as? String == "viewer" && role["p_member"] as? String == ada.userId.lowercased())
        #expect(device.server.count("PATCH /rest/v1/list_shares") == 0, "Not the §5.12 PATCH")
        #expect(device.engine.members(of: list.id).first { $0.userId == ada.userId.lowercased() }?.role == "viewer", "The reply is applied")

        script.state = stateJSON(root: list.id, owner: scope, myRole: "owner", members: [(scope, "owner", "Me", false)], successor: nil, trip: false)
        try await device.engine.removeMember(ada, from: list)
        let removal = try #require(rpcWrites(MembershipWire.removePath).first)
        #expect(removal["p_member"] as? String == ada.userId.lowercased())
        #expect(device.server.count("DELETE /rest/v1/list_shares") == 0, "Not the §5.12 DELETE")
        #expect(device.engine.members(of: list.id).map(\.userId) == [scope])

        // A refusal is worded, never retried: the members are read again instead.
        script.refusal = ("42501", "owner_only", 403)
        device.server.clearLog()
        do {
            try await device.engine.updateRole(of: ada, to: "editor", in: list)
            Issue.record("A refused role change must throw")
        } catch let error as MembershipError {
            #expect(error.message == "Only the owner can do that.")
        }
        #expect(rpcWrites(MembershipWire.setRolePath).count == 1, "Never retried")
        #expect(rpcWrites(MembershipWire.listMembersPath).count >= 1, "The members are refreshed after a refusal")
    }
}
