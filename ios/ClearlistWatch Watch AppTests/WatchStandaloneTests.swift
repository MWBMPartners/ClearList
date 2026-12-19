//
//  WatchStandaloneTests.swift
//  ClearlistWatch Watch AppTests
//
//  Standalone mode (docs/widgets/DESIGN.md W36, W37, §8.6), built but off: the mode, the session, the client against a
//  fake network, the snapshots built from rows, and every answer the join-code RPC can give, `join_codes_off` included.
//

import Foundation
import Testing
@testable import ClearlistWatch_Watch_App

// MARK: - The mode

struct WatchModeTests {
    @Test func aWatchWithItsPhoneIsPaired() {
        #expect(WatchMode.resolve(isCompanionAppInstalled: true, standaloneEnabled: true) == .paired)
    }

    @Test func aWatchWithoutAPhoneIsStandaloneOnlyWhileTheSwitchIsOn() {
        #expect(WatchMode.resolve(isCompanionAppInstalled: false, standaloneEnabled: true) == .standalone)
        #expect(WatchMode.resolve(isCompanionAppInstalled: false, standaloneEnabled: false) == .paired,
                "off: today's 'Open ClearList on your iPhone to sync'")
    }

    @Test func theSwitchShipsOff() {
        #expect(WatchStandalone.isEnabled == false, "the owner hasn't decided on child accounts (DESIGN §13)")
    }
}

// MARK: - Join codes

struct WatchJoinCodeTests {
    @Test func theCodeIsNormalisedAsTheServerDoes() {
        #expect(WatchJoinCode.normalize("abcde-fghjk") == "ABCDEFGHJK")
        #expect(WatchJoinCode.normalize(" ab cde-FGHJK ") == "ABCDEFGHJK")
        #expect(WatchJoinCode.normalize("OIL0O") == "01100", "O is 0; I and L are 1")
    }

    @Test func tenSymbolsOfTheAlphabetAreWellFormed() {
        #expect(WatchJoinCode.isWellFormed("ABCDE-FGHJK"))
        #expect(WatchJoinCode.isWellFormed("abcdefghjk"))
        #expect(!WatchJoinCode.isWellFormed("ABCDE-FGHJ"), "nine")
        #expect(!WatchJoinCode.isWellFormed("ABCDE-FGHJKM"), "eleven")
        #expect(!WatchJoinCode.isWellFormed("ABCDE-FGHJU"), "U is not in the alphabet")
    }

    @Test func theCodeIsShownInTwoGroupsOfFive() {
        #expect(WatchJoinCode.display("abcdefg") == "ABCDE-FG")
        #expect(WatchJoinCode.display("abcde") == "ABCDE")
        #expect(WatchJoinCode.display("abcdefghjkmn") == "ABCDE-FGHJK")
    }

    @Test func theServersSwitchBeingOffIsHandledGracefully() {
        let off = WatchHTTPError(status: 400, body: Data(#"{"code":"0A000","message":"join codes are off","hint":"join_codes_off"}"#.utf8))
        #expect(WatchJoinCode.outcome(for: off) == .off)
        let hintOnly = WatchHTTPError(status: 403, body: Data(#"{"message":"x","hint":"join_codes_off"}"#.utf8))
        #expect(WatchJoinCode.outcome(for: hintOnly) == .off, "matched on the code or hint, not the status")
        let missing = WatchHTTPError(status: 404, body: Data(#"{"code":"PGRST202","message":"Could not find the function"}"#.utf8))
        #expect(WatchJoinCode.outcome(for: missing) == .off, "a server without the migration")
        #expect(WatchJoinCode.Outcome.off.message == "Joining with a code isn't available yet.")
    }

    @Test func everyOtherAnswerHasItsWords() {
        let limited = WatchHTTPError(status: 403, body: Data(#"{"code":"42501","message":"Too many tries","hint":"rate_limited"}"#.utf8))
        #expect(WatchJoinCode.outcome(for: limited) == .rateLimited)
        #expect(WatchJoinCode.Outcome.rateLimited.message == "Too many tries. Wait an hour.")
        let malformed = WatchHTTPError(status: 400, body: Data(#"{"code":"22023","message":"bad","hint":"invalid_code"}"#.utf8))
        #expect(WatchJoinCode.outcome(for: malformed) == .invalidCode)
        #expect(WatchJoinCode.Outcome.invalidCode.message == "That code didn't work. Ask for a new one.")
        #expect(WatchJoinCode.outcome(forReply: Data(#"{"error":"This code is not valid","code":"invalid_code"}"#.utf8)) == .invalidCode)
        #expect(WatchJoinCode.outcome(forReply: Data(#"{"error":"This invite has been revoked"}"#.utf8)) == .refused("This invite has been revoked"))
        #expect(WatchJoinCode.outcome(forReply: Data(#"{"success":true,"already_member":false,"role":"editor","list_id":"ABC-1"}"#.utf8)) == .joined(listID: "abc-1"))
        #expect(WatchJoinCode.outcome(forReply: Data("[]".utf8)) == .failed("Couldn't join. Try again."))
    }
}

// MARK: - A fake network

final class FakeWatchTransport: WatchTransport {
    var replies: [(status: Int, body: String)] = []
    private(set) var requests: [URLRequest] = []
    var delay: Duration = .zero
    var failuresBeforeReply = 0

    func send(_ request: URLRequest) async throws -> (data: Data, status: Int) {
        requests.append(request)
        if delay > .zero { try await Task.sleep(for: delay) }
        if failuresBeforeReply > 0 { failuresBeforeReply -= 1; throw URLError(.networkConnectionLost) }
        let reply = replies.isEmpty ? (status: 200, body: "{}") : replies.removeFirst()
        return (Data(reply.body.utf8), reply.status)
    }

    func body(_ index: Int) -> [String: Any]? {
        requests[index].httpBody.flatMap { (try? JSONSerialization.jsonObject(with: $0)) as? [String: Any] }
    }
}

@MainActor
struct WatchStandaloneClientTests {
    private func tokens(access: String = "access-2", refresh: String = "refresh-2", expires: Int = 3_600) -> String {
        #"{"access_token":"\#(access)","refresh_token":"\#(refresh)","expires_in":\#(expires),"user":{"id":"USER-1","email":null}}"#
    }

    private func signedIn(_ transport: FakeWatchTransport, expiresIn: TimeInterval = 3_600, now: @escaping () -> Date = { .now }) -> (WatchStandaloneClient, WatchMemorySessionStore) {
        let store = WatchMemorySessionStore(WatchSession(accessToken: "access-1", refreshToken: "refresh-1",
                                                         expiresAt: now().addingTimeInterval(expiresIn), userId: "user-1"))
        return (WatchStandaloneClient(transport: transport, store: store, now: now), store)
    }

    @Test func signInExchangesTheAppleTokenAndKeepsTheSession() async throws {
        let transport = FakeWatchTransport()
        transport.replies = [(200, tokens())]
        let store = WatchMemorySessionStore()
        let client = WatchStandaloneClient(transport: transport, store: store)
        let session = try await client.signIn(identityToken: "apple.jwt", rawNonce: "rawnonce")
        let request = transport.requests[0]
        #expect(request.url?.absoluteString == "https://awflqeelefizohkgcopn.supabase.co/auth/v1/token?grant_type=id_token")
        #expect(request.httpMethod == "POST")
        #expect(request.value(forHTTPHeaderField: "apikey") == WatchStandaloneClient.anonKey)
        let body = try #require(transport.body(0))
        #expect(body["provider"] as? String == "apple" && body["id_token"] as? String == "apple.jwt" && body["nonce"] as? String == "rawnonce")
        #expect(session.userId == "USER-1" && client.userID == "user-1")
        #expect(store.session == session, "kept in the keychain's place")
    }

    @Test func aRefusedSignInKeepsNothing() async {
        let transport = FakeWatchTransport()
        transport.replies = [(400, #"{"msg":"bad token"}"#)]
        let store = WatchMemorySessionStore()
        let client = WatchStandaloneClient(transport: transport, store: store)
        await #expect(throws: WatchHTTPError.self) { try await client.signIn(identityToken: "x", rawNonce: "y") }
        #expect(!client.isSignedIn && store.session == nil)
    }

    @Test func requestsCarryTheStandardHeaders() async throws {
        let transport = FakeWatchTransport()
        transport.replies = [(200, "[]")]
        let (client, _) = signedIn(transport)
        _ = try await client.send("GET", path: "/rest/v1/grocery_lists?select=id", prefer: "return=minimal")
        let request = transport.requests[0]
        #expect(request.value(forHTTPHeaderField: "apikey") == WatchStandaloneClient.anonKey)
        #expect(request.value(forHTTPHeaderField: "Authorization") == "Bearer access-1")
        #expect(request.value(forHTTPHeaderField: "Content-Type") == "application/json")
        #expect(request.value(forHTTPHeaderField: "Prefer") == "return=minimal")
    }

    @Test func anExpiringSessionRefreshesFirst() async throws {
        let transport = FakeWatchTransport()
        transport.replies = [(200, tokens()), (200, "[]")]
        let (client, store) = signedIn(transport, expiresIn: 30)
        _ = try await client.send("GET", path: "/rest/v1/list_items")
        #expect(transport.requests[0].url?.absoluteString.hasSuffix("grant_type=refresh_token") == true)
        #expect(try #require(transport.body(0))["refresh_token"] as? String == "refresh-1")
        #expect(transport.requests[1].value(forHTTPHeaderField: "Authorization") == "Bearer access-2")
        #expect(store.session?.refreshToken == "refresh-2")
    }

    @Test func callersShareOneRefresh() async throws {
        let transport = FakeWatchTransport()
        transport.delay = .milliseconds(100)
        transport.replies = [(200, tokens())]
        let (client, _) = signedIn(transport, expiresIn: 10)
        async let first = client.refresh()
        async let second = client.refresh()
        let (a, b) = try await (first, second)
        #expect(a == b)
        #expect(transport.requests.count == 1, "Supabase rotates the token, so only one call may use it")
    }

    @Test func aLostRefreshReplyIsTriedOnceMore() async throws {
        let transport = FakeWatchTransport()
        transport.failuresBeforeReply = 1
        transport.replies = [(200, tokens())]
        let (client, _) = signedIn(transport, expiresIn: 10)
        _ = try await client.refresh()
        #expect(transport.requests.count == 2)
    }

    @Test func aRevokedRefreshTokenSignsTheWatchOut() async {
        let transport = FakeWatchTransport()
        transport.replies = [(400, #"{"error":"invalid_grant"}"#)]
        let (client, store) = signedIn(transport, expiresIn: 10)
        await #expect(throws: WatchClientError.notSignedIn) { try await client.refresh() }
        #expect(!client.isSignedIn && store.session == nil)
    }

    @Test func aTickAsksForTheStoredStateBackAndReadsIt() async throws {
        let transport = FakeWatchTransport()
        transport.replies = [(200, #"[{"id":"i1","is_checked":false,"tick_pending_by":"user-1"}]"#),
                             (200, #"[{"id":"i1","is_checked":false,"tick_pending_by":null}]"#),
                             (200, #"[{"id":"i1","is_checked":true,"tick_pending_by":null}]"#),
                             (200, "[]")]
        let (client, _) = signedIn(transport)
        #expect(try await client.setTick(itemID: "I1", checked: true, checkedBy: "Sam") == .pending)
        #expect(try await client.setTick(itemID: "I1", checked: true, checkedBy: "Sam") == .refused)
        #expect(try await client.setTick(itemID: "I1", checked: true, checkedBy: "Sam") == .applied)
        #expect(try await client.setTick(itemID: "I1", checked: true, checkedBy: "Sam") == .gone)
        let request = transport.requests[0]
        #expect(request.httpMethod == "PATCH")
        #expect(request.url?.absoluteString.contains("/rest/v1/list_items?id=eq.i1&deleted_at=is.null&select=id,is_checked,tick_pending_by,crossed_out_at") == true)
        #expect(request.value(forHTTPHeaderField: "Prefer") == "return=representation")
        let body = try #require(transport.body(0))
        #expect(body["is_checked"] as? Bool == true && body["checked_by"] as? String == "Sam" && body["checked_at"] is String,
                "the check group goes together")
    }

    @Test func anAddIsAMinimalInsert() async throws {
        let transport = FakeWatchTransport()
        transport.replies = [(201, "")]
        let (client, _) = signedIn(transport)
        let id = UUID()
        try await client.addItem(listID: "LIST-1", name: "Eggs", sortOrder: 4, addedBy: nil, id: id)
        let request = transport.requests[0]
        #expect(request.httpMethod == "POST" && request.url?.path == "/rest/v1/list_items")
        #expect(request.value(forHTTPHeaderField: "Prefer") == "resolution=merge-duplicates,return=minimal")
        let bodyData = try #require(request.httpBody)
        let rows = try #require(try JSONSerialization.jsonObject(with: bodyData) as? [[String: Any]])
        let row = try #require(rows.first)
        #expect(row["id"] as? String == id.uuidString.lowercased() && row["list_id"] as? String == "list-1" && row["user_id"] as? String == "user-1")
        #expect(row["name"] as? String == "Eggs" && row["sort_order"] as? Int == 4 && row["source"] as? String == "manual")
    }

    @Test func aReviewCallsTheRpcThenTellsTheTickers() async throws {
        let transport = FakeWatchTransport()
        transport.replies = [(200, #"{"confirmed":["i1"]}"#), (200, #"{"sent":1}"#)]
        let (client, _) = signedIn(transport)
        try await client.review(listID: "LIST-1", itemIDs: ["I1"], action: "confirm")
        #expect(transport.requests[0].url?.path == "/rest/v1/rpc/clearlist_review_ticks")
        let body = try #require(transport.body(0))
        #expect(body["p_list"] as? String == "list-1" && body["p_items"] as? [String] == ["i1"] && body["p_action"] as? String == "confirm")
        #expect(transport.requests[1].url?.path == "/functions/v1/list-notify")
        #expect(transport.requests[1].value(forHTTPHeaderField: "apikey") == nil, "§0.2: the edge function takes the bearer alone")
        #expect(try #require(transport.body(1))["kind"] as? String == "reviewed")
    }

    // MARK: Join with a Code

    @Test func aGoodCodeJoinsTheInvitesList() async {
        let transport = FakeWatchTransport()
        transport.replies = [(200, #"{"success":true,"already_member":false,"role":"editor","list_id":"abc"}"#)]
        let (client, _) = signedIn(transport)
        #expect(await client.redeemJoinCode("abcde-fghjk") == .joined(listID: "abc"))
        #expect(transport.requests[0].url?.path == "/rest/v1/rpc/clearlist_redeem_join_code")
        #expect(transport.body(0)?["p_code"] as? String == "abcde-fghjk", "as typed; the server normalises")
    }

    @Test func aMalformedCodeNeverLeavesTheWatch() async {
        let transport = FakeWatchTransport()
        let (client, _) = signedIn(transport)
        #expect(await client.redeemJoinCode("ABC") == .invalidCode)
        #expect(transport.requests.isEmpty, "not counted as a try")
    }

    @Test func theSwitchBeingOffOnTheServerIsHandledGracefully() async {
        let transport = FakeWatchTransport()
        transport.replies = [(400, #"{"code":"0A000","message":"off","hint":"join_codes_off"}"#),
                             (404, #"{"code":"PGRST202","message":"Could not find the function"}"#)]
        let (client, _) = signedIn(transport)
        #expect(await client.redeemJoinCode("ABCDE-FGHJK") == .off)
        #expect(await client.redeemJoinCode("ABCDE-FGHJK") == .off)
    }

    @Test func aSpentUnknownOrRateLimitedCodeHasItsOwnAnswer() async {
        let transport = FakeWatchTransport()
        transport.replies = [(200, #"{"error":"This code is not valid","code":"invalid_code"}"#),
                             (403, #"{"code":"42501","message":"x","hint":"rate_limited"}"#),
                             (200, #"{"error":"This list already has 50 members"}"#)]
        let (client, _) = signedIn(transport)
        #expect(await client.redeemJoinCode("ABCDE-FGHJK") == .invalidCode)
        #expect(await client.redeemJoinCode("ABCDE-FGHJK") == .rateLimited)
        #expect(await client.redeemJoinCode("ABCDE-FGHJK") == .refused("This list already has 50 members"))
    }

    @Test func aSignedOutWatchSaysSo() async {
        let client = WatchStandaloneClient(transport: FakeWatchTransport(), store: WatchMemorySessionStore())
        #expect(await client.redeemJoinCode("ABCDE-FGHJK") == .failed("Sign in to join a list."))
    }
}

// MARK: - Snapshots from rows

struct WatchSnapshotBuilderTests {
    private let me = "11111111-1111-1111-1111-111111111111"
    private let other = "22222222-2222-2222-2222-222222222222"

    private func list(owner: String, approval: Bool = false, id: String = "l1") -> WatchRemoteList {
        WatchRemoteList(id: id, user_id: owner, name: "Chores", emoji: "🧹", list_type: "general", accent_color_hex: "#2DD4BF",
                        is_pinned: false, is_archived: false, deleted_at: nil, layout: nil, event_at: nil,
                        rule_members_add: true, rule_members_tick: true, rule_tick_approval: approval,
                        rule_members_clear: false, rule_members_delete_own: false)
    }

    private func item(_ id: String, checked: Bool = false, by: String? = nil, pendingBy: String? = nil, crossed: Bool = false,
                      deleted: Bool = false, sort: Int = 0) -> WatchRemoteItem {
        WatchRemoteItem(id: id, list_id: "l1", name: "Item \(id)", emoji: "🧽", quantity: 1, unit: "each", category: "other",
                        sort_order: sort, is_checked: checked, added_by: "Sam", user_id: by, assignee_id: nil, assignee_name: nil,
                        due_at: nil, deleted_at: deleted ? "2026-12-01T10:00:00Z" : nil,
                        crossed_out_at: crossed ? "2026-12-01T10:00:00Z" : nil, tick_pending_by: pendingBy,
                        tick_pending_at: pendingBy == nil ? nil : "2026-12-19T09:00:00.123456+00:00",
                        tick_pending_name: pendingBy == nil ? nil : "Sam Jones", removed_at: nil)
    }

    private func members(role: String, admin: Bool, count: Int = 3) -> WatchMembers {
        WatchMembers(myRole: role, canManageMembers: admin,
                     members: (0..<count).map { WatchMembers.Member(userId: "u\($0)", role: "editor", displayName: "M\($0)") })
    }

    @Test func aChildsTicksWaitForApprovalOnAnApprovalList() {
        let lists = WatchSnapshotBuilder.make(lists: [list(owner: other, approval: true)], items: ["l1": [item("a"), item("b", pendingBy: me)]],
                                              members: ["l1": members(role: "editor", admin: false)], me: me, scope: "s")
        let child = lists[0]
        #expect(child.items.map(\.tick) == ["pending", "pending"], "the rules hold ticks for approval")
        #expect(child.items[1].isPending == true && child.items[1].pendingMine == true && child.items[1].pendingBy == "Sam Jones")
        #expect(child.isAdmin == false && child.needsApproval == true && child.isShared == true && child.canAdd == true)
        #expect(WatchTick.isOffered(child.items[0]) && !WatchTick.isOffered(child.items[1]))
    }

    @Test func anAdminSeesWhoTickedAndMayApprove() {
        let lists = WatchSnapshotBuilder.make(lists: [list(owner: me, approval: true)], items: ["l1": [item("a", pendingBy: other)]],
                                              members: ["l1": members(role: "owner", admin: true)], me: me, scope: "s")
        let admin = lists[0]
        #expect(admin.isAdmin == true && admin.items[0].pendingBy == "Sam Jones" && admin.items[0].pendingMine == nil)
        #expect(ChoresModel.make(lists: lists, mode: .toApprove, now: .now).approvals.map(\.item.id) == ["a"])
    }

    @Test func aTickerOnlyAMemberMaySeeIsHiddenFromOtherMembers() {
        let lists = WatchSnapshotBuilder.make(lists: [list(owner: other, approval: true)], items: ["l1": [item("a", pendingBy: other)]],
                                              members: ["l1": members(role: "editor", admin: false)], me: me, scope: "s")
        #expect(lists[0].items[0].pendingBy == nil, "W12: the name goes only to an admin or the ticker")
    }

    @Test func aViewerCanTickNothingAndAddNothing() {
        let lists = WatchSnapshotBuilder.make(lists: [list(owner: other)], items: ["l1": [item("a")]],
                                              members: ["l1": members(role: "viewer", admin: false)], me: me, scope: "s")
        #expect(lists[0].isReadOnly == true && lists[0].canAdd == false && lists[0].items[0].tick == "refused")
    }

    @Test func aPersonalListIsTheOwnersToTick() {
        let lists = WatchSnapshotBuilder.make(lists: [list(owner: me)], items: ["l1": [item("a")]], members: [:], me: me, scope: "s")
        #expect(lists[0].isReadOnly == false && lists[0].canAdd == true && lists[0].isAdmin == true && lists[0].isShared == false)
        #expect(lists[0].items[0].tick == "allowed")
    }

    @Test func removedAndCrossedOutItemsAreLeftOutAndTheRestKeepTheirOrder() {
        let rows = [item("c", sort: 3), item("x", crossed: true), item("gone", deleted: true), item("a", sort: 1), item("b", checked: true, sort: 2)]
        let lists = WatchSnapshotBuilder.make(lists: [list(owner: me)], items: ["l1": rows], members: [:], me: me, scope: "s")
        #expect(lists[0].items.map(\.id) == ["a", "b", "c"])
    }

    @Test func archivedDeletedAndGroupRootsAreNotListed() {
        var archived = list(owner: me, id: "l2"); archived.is_archived = true
        var deleted = list(owner: me, id: "l3"); deleted.deleted_at = "2026-12-01T10:00:00Z"
        var root = list(owner: me, id: "l4"); root.layout = "group"
        let lists = WatchSnapshotBuilder.make(lists: [list(owner: me), archived, deleted, root], items: [:], members: [:], me: me, scope: "s")
        #expect(lists.map(\.id) == ["l1"])
    }

    @Test func theServersTimestampsParseWithMicrosecondsAndWithout() {
        #expect(WatchTimestamps.date("2026-12-19T09:00:00Z") == Date(timeIntervalSince1970: 1_797_670_800))
        #expect(WatchTimestamps.date("2026-12-19T09:00:00.123456+00:00") != nil)
        #expect(abs((WatchTimestamps.date("2026-12-19T09:00:00.500000+00:00")?.timeIntervalSince1970 ?? 0) - 1_797_670_800.5) < 0.01)
        #expect(WatchTimestamps.date(nil) == nil && WatchTimestamps.date("soon") == nil)
        #expect(WatchTimestamps.string(Date(timeIntervalSince1970: 1_797_670_800)) == "2026-12-19T09:00:00Z")
    }
}
