//
//  SharedVotesTests.swift
//  ClearlistTests
//
//  Ideas board votes (holiday plan M9.4, docs/plans/designs/M9c-votes-web-trip.md §A4, §A8.2): `SharedVotes` over a
//  scripted PostgREST (`VoteServer`, answering as `20261107190000_plan_votes.sql` does) and temporary directories for
//  the cache and the outbox, with a test clock and sleep (no waiting, no network); and the engine's glue (bindings,
//  pulls, plans before their votes, forgetting) over `TreeServer`. The wire body, the outbox's rules, the echo rule,
//  pulls that hold `voted = false` rows, the availability probe and the account lifecycle. Android ports these under
//  the same names (`core/data` `SharedVotesTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
/// Sam and Vera, other members of the trip.
private let samUser = "00000000-0000-4000-8000-00000000005a"
private let veraUser = "00000000-0000-4000-8000-0000000000e1"
private let tripOwner = "00000000-0000-4000-8000-0000000000aa"

/// PostgREST as the votes store meets it, in memory: `plan_votes` rows with the server's `clock_timestamp()` stamps,
/// the availability probe, keyset pulls, and `clearlist_set_plan_vote` with its checks in the migration's order (a
/// member of the list, a plan of the list, a vote needs a live plan of a trip; taking one back always works).
@MainActor
final class VoteServer {
    struct Request {
        let method: String
        let path: String
        let query: String
        let prefer: String?
        let body: Any?
    }

    let userID: String
    /// The probe's answer: true has the table, false is a server without the migration, nil is a 503.
    var hasVotes: Bool? = true
    var offline = false
    /// Answers a request before the server does (nil: the server answers, `respond`).
    var intercept: (@MainActor (URLRequest) async throws -> (Data, URLResponse)?)?
    /// Lists the caller is a member of (nil: every list).
    var memberLists: Set<String>?
    /// Plans the RPC knows, by lowercase id. A plan not here is a live plan of the trip list it's named with.
    var plans: [String: (list: String, trip: Bool, deleted: Bool)] = [:]
    /// Rows by id.
    private(set) var rows: [String: [String: Any]] = [:]
    private(set) var log: [Request] = []
    private var tick = 0

    init(userID: String) { self.userID = userID }

    var votes: [Request] { log.filter { $0.path == VoteWire.rpcPath } }
    var pulls: [Request] { log.filter { $0.method == "GET" && $0.query.hasPrefix("list_id=") } }
    func pulls(of list: UUID) -> Int { pulls.filter { $0.query.contains(lower(list)) }.count }
    func clearLog() { log = [] }

    /// The next server stamp (`updated_at`, microseconds), later than every one before it.
    func stamp() -> String {
        tick += 1
        return String(format: "2026-11-13T%02d:%02d:%02d.123456+00:00", 7 + tick / 3600, tick / 60 % 60, tick % 60)
    }

    func row(item: UUID, user: String) -> [String: Any]? {
        rows.values.first { $0["item_id"] as? String == lower(item) && $0["user_id"] as? String == user.lowercased() }
    }

    /// A member's vote as their RPC would store it (stamped, not logged): the same row for the same plan and member.
    @discardableResult
    func put(item: UUID, list: UUID, user: String, voted: Bool) -> [String: Any] {
        var row = self.row(item: item, user: user)
            ?? ["id": lower(UUID()), "item_id": lower(item), "list_id": lower(list), "user_id": user.lowercased()]
        row["voted"] = voted
        row["updated_at"] = stamp()
        rows[row["id"] as? String ?? ""] = row
        return row
    }

    /// A clean-up's delete (a member left, a list left its trip).
    func remove(id: Any?) { rows[id as? String ?? ""] = nil }

    func handle(_ request: URLRequest) async throws -> (Data, URLResponse) {
        let url = request.url!
        log.append(Request(method: request.httpMethod ?? "GET", path: url.path, query: url.query ?? "",
                           prefer: request.value(forHTTPHeaderField: "Prefer"),
                           body: request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) }))
        if offline { throw URLError(.notConnectedToInternet) }
        if let intercept, let answer = try await intercept(request) { return answer }
        return respond(request)
    }

    /// What the server answers (and does), without logging: an intercept that lets the request land calls it.
    func respond(_ request: URLRequest) -> (Data, URLResponse) {
        let url = request.url!
        let params = Dictionary((url.query ?? "").split(separator: "&").map { part -> (String, String) in
            let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
            return (pair[0], pair.count > 1 ? pair[1] : "")
        }, uniquingKeysWith: { first, _ in first })
        switch (request.httpMethod ?? "GET", url.path) {
        case ("GET", "/rest/v1/plan_votes"):
            switch hasVotes {
            case true?: break
            case false?: return reply(404, ["code": "PGRST205", "message": "Could not find the table 'public.plan_votes'"])
            case nil: return reply(503, ["message": "unavailable"])
            }
            if params["select"] == "id", params["id"] == "eq.00000000-0000-0000-0000-000000000000" { return reply(200, [[String: Any]]()) }
            let filter = params["list_id"] ?? ""
            let lists: Set<String> = filter.hasPrefix("eq.")
                ? [String(filter.dropFirst(3))]
                : Set(filter.dropFirst(4).dropLast().split(separator: ",").map(String.init))
            var matching = rows.values.filter { lists.contains($0["list_id"] as? String ?? "") }
                .sorted { ($0["id"] as? String ?? "") < ($1["id"] as? String ?? "") }
            if let after = params["id"], after.hasPrefix("gt.") {
                matching = matching.filter { ($0["id"] as? String ?? "") > String(after.dropFirst(3)) }
            }
            return reply(200, Array(matching.prefix(Int(params["limit"] ?? "") ?? matching.count)))
        case ("POST", VoteWire.rpcPath):
            return vote(request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any] ?? [:])
        default:
            return reply(404, ["code": "PGRST202", "message": "Not found"])
        }
    }

    /// `clearlist_set_plan_vote`: refuses a non-member before it reads the plan; returns the stored row.
    private func vote(_ body: [String: Any]) -> (Data, URLResponse) {
        guard let list = body["p_list"] as? String, memberLists?.contains(list) ?? true else {
            return reply(403, ["code": "42501", "message": "Not a member of this list"])
        }
        guard let item = body["p_item"] as? String, let voted = body["p_voted"] as? Bool else {
            return reply(400, ["code": "22023", "message": "Invalid vote"])
        }
        let plan = plans[item] ?? (list: list, trip: true, deleted: false)
        guard plan.list == list else { return reply(400, ["code": "P0002", "message": "No such plan on this list"]) }
        if voted, !plan.trip { return reply(400, ["code": "23514", "message": "Votes are for trips"]) }
        if voted, plan.deleted { return reply(400, ["code": "23514", "message": "The plan was deleted"]) }
        guard let itemID = UUID(uuidString: item), let listID = UUID(uuidString: list) else {
            return reply(400, ["code": "22P02", "message": "invalid input syntax for type uuid"])
        }
        return reply(200, put(item: itemID, list: listID, user: userID, voted: voted))
    }

    func reply(_ status: Int, _ json: Any) -> (Data, URLResponse) {
        let data = (try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8)
        return (data, HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
    }
}

/// One device: a signed-in manager over the server, and a `SharedVotes` on temporary files.
@MainActor
final class VoteDevice {
    let server: VoteServer
    let manager: SupabaseManager
    let clock = BillClock()
    let directory: URL
    private(set) var votes: SharedVotes
    /// The account's role on every list (nil: a personal trip).
    var role: String? = "editor"
    /// The plans the engine would say are on the server (nil: every plan).
    var onServer: Set<UUID>?

    init(server: VoteServer? = nil) {
        let server = server ?? VoteServer(userID: UUID().uuidString.lowercased())
        self.server = server
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh",
                                      expiresAt: Date().addingTimeInterval(3600), userId: server.userID)
        manager = SupabaseManager(transport: { try await server.handle($0) }, session: session)
        directory = FileManager.default.temporaryDirectory.appendingPathComponent("votes-\(UUID().uuidString)")
        votes = SharedVotes(supabase: manager, cacheDirectory: directory.appendingPathComponent("cache"),
                            outboxURL: directory.appendingPathComponent("vote-outbox.json"))
        votes = makeVotes()
    }

    var me: String { server.userID }
    var outboxURL: URL { directory.appendingPathComponent("vote-outbox.json") }
    var cacheDirectory: URL { directory.appendingPathComponent("cache") }
    func cacheFile(_ listID: UUID) -> URL { cacheDirectory.appendingPathComponent("\(lower(listID)).json") }

    /// A fresh store on the same files: the app launched again.
    func makeVotes() -> SharedVotes {
        let clock = clock
        let store = SharedVotes(supabase: manager, cacheDirectory: cacheDirectory, outboxURL: outboxURL,
                                sleep: { seconds in
                                    clock.delays.append(seconds)
                                    clock.now = clock.now.addingTimeInterval(seconds)
                                    return clock.retries
                                }, now: { clock.now })
        store.listRole = { [weak self] _ in self?.role }
        store.isItemOnServer = { [weak self] id in self?.onServer.map { $0.contains(id) } ?? true }
        return store
    }

    func restart() { votes = makeVotes() }

    func start() async {
        await votes.probeIfNeeded()
        await votes.settle()
    }

    func change(_ kind: RealtimePostgresChange.Kind, _ record: [String: Any], old: [String: Any] = [:]) {
        votes.apply(RealtimePostgresChange(kind: kind, table: "plan_votes", record: record, oldRecord: old))
    }

    func tally(_ item: UUID, _ list: UUID) -> VoteTally { votes.tally(itemID: item, listID: list) }

    func remove() { try? FileManager.default.removeItem(at: directory) }
}

/// Routes one manager's requests: votes to a `VoteServer`, bills to a `BillServer` when there is one, the rest to a
/// `TreeServer`; records their order, and can hold plan uploads (an upload under way) or fail everything (offline).
@MainActor
final class VoteRouter {
    let votes: VoteServer
    let tree: TreeServer
    let bills: BillServer?
    var offline = false
    /// Holds each `POST list_items` until it's cleared.
    var holdsPlanUploads = false
    private(set) var isHoldingPlanUpload = false
    /// "METHOD /path" of every request, in order.
    private(set) var order: [String] = []

    init(votes: VoteServer, tree: TreeServer, bills: BillServer?) {
        self.votes = votes
        self.tree = tree
        self.bills = bills
    }

    func clear() {
        order = []
        votes.clearLog()
        tree.clearLog()
        bills?.clearLog()
    }

    func handle(_ request: URLRequest) async throws -> (Data, URLResponse) {
        let path = request.url?.path ?? ""
        order.append("\(request.httpMethod ?? "GET") \(path)")
        if offline { throw URLError(.notConnectedToInternet) }
        if path == "/rest/v1/plan_votes" || path == VoteWire.rpcPath { return try await votes.handle(request) }
        if let bills, BillTables.allNames.contains(path.replacingOccurrences(of: "/rest/v1/", with: "")) || path == "/functions/v1/list-notify" {
            return try await bills.handle(request)
        }
        if holdsPlanUploads, request.httpMethod == "POST", path == "/rest/v1/list_items" {
            isHoldingPlanUpload = true
            while holdsPlanUploads { try? await Task.sleep(for: .milliseconds(2)) }
            isHoldingPlanUpload = false
        }
        return try await tree.handle(request)
    }
}

/// One signed-in device whose engine syncs trips (`TreeServer`) and their votes (`VoteServer`, through `SharedVotes`),
/// and, `withBills`, their bills (`BillServer`, through `SharedBills`).
@MainActor
final class TripVotesDevice {
    let router: VoteRouter
    let manager: SupabaseManager
    let realtime = RealtimeClient()
    let engine: SharedListSyncEngine
    let votes: SharedVotes
    let bills: SharedBills?
    let container: ModelContainer
    let context: ModelContext
    let directory: URL
    let me: String

    init(withBills: Bool = false) throws {
        me = UUID().uuidString.lowercased()
        let router = VoteRouter(votes: VoteServer(userID: me), tree: TreeServer(userID: me), bills: withBills ? BillServer(userID: me) : nil)
        self.router = router
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh", expiresAt: Date().addingTimeInterval(3600), userId: me)
        manager = SupabaseManager(transport: { try await router.handle($0) }, session: session)
        directory = FileManager.default.temporaryDirectory.appendingPathComponent("trip-votes-\(UUID().uuidString)")
        votes = SharedVotes(supabase: manager, cacheDirectory: directory.appendingPathComponent("votes"),
                            outboxURL: directory.appendingPathComponent("vote-outbox.json"))
        bills = withBills ? SharedBills(supabase: manager, cacheDirectory: directory.appendingPathComponent("bills"),
                                        outboxURL: directory.appendingPathComponent("bill-outbox.json")) : nil
        engine = SharedListSyncEngine(supabase: manager, realtime: realtime, connectsRealtime: false, bills: bills, votes: votes)
        container = try ModelContainer(for: ClearList.self, ListItem.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        context = ModelContext(container)
    }

    var voteServer: VoteServer { router.votes }
    var tree: TreeServer { router.tree }

    /// Votes (and bills) are available; the engine is configured with what's in the store, offline (nothing is
    /// pulled); then the logs are cleared.
    func start() async throws {
        try context.save()
        await votes.probeIfNeeded()
        await bills?.probeIfNeeded()
        router.offline = true
        engine.configure(context: context)
        await engine.settle()
        await votes.settle()
        router.offline = false
        router.clear()
    }

    func remove() {
        try? FileManager.default.removeItem(at: directory)
        TreeDevice.removeDefaults(scope: me)
    }

    /// A shared trip (or, `isTrip: false`, a plain shared list) on this device.
    func trip(role: String, owner: String? = nil, isTrip: Bool = true) -> ClearList {
        let list = ClearList(name: "Italy", emoji: "🧭", accentColorHex: "#2DD4BF")
        list.layout = isTrip ? TripLayout.itinerary : nil
        list.backupAccountScope = me
        list.isSharedRemotely = true
        list.sharedAccountScope = me
        list.shareRole = role
        list.shareOwnerId = owner ?? me
        context.insert(list)
        return list
    }

    func stop(_ name: String, under parent: ClearList, order: Int = 0) -> ClearList {
        let list = ClearList(name: name, emoji: "🧭")
        list.layout = TripLayout.itinerary
        list.parentListID = parent.id
        list.rootListID = parent.treeRootID
        list.sortOrderInParent = order
        list.fileUnderTrip()
        TripTreeEdits.inheritSharing(list, from: parent)
        context.insert(list)
        return list
    }

    func plan(_ name: String, in list: ClearList) -> ListItem {
        let item = ListItem(name: name)
        context.insert(item)
        item.list = list
        return item
    }

    func list(_ id: UUID) -> ClearList? {
        (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate<ClearList> { $0.id == id })))?.first
    }

    func channel(_ rootID: UUID) -> RealtimeChannel { realtime.channel(topic: "realtime:coop:\(lower(rootID))") }

    func cacheFile(_ listID: UUID) -> URL { directory.appendingPathComponent("votes").appendingPathComponent("\(lower(listID)).json") }

    func untilPlanUploadIsHeld() async {
        for _ in 0..<5_000 where !router.isHoldingPlanUpload { try? await Task.sleep(nanoseconds: 1_000_000) }
    }
}

private func body(_ request: VoteServer.Request) -> [String: Any] { request.body as? [String: Any] ?? [:] }
private func votedItems(_ requests: [VoteServer.Request]) -> [String] {
    requests.map { "\(body($0)["p_item"] as? String ?? "?"):\(body($0)["p_voted"] as? Bool ?? false)" }
}
private func exists(_ url: URL) -> Bool { FileManager.default.fileExists(atPath: url.path) }
private func json(_ url: URL) throws -> [String: Any] {
    try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as? [String: Any])
}

@MainActor
@Suite(.serialized) struct SharedVotesTests {
    @Test func votesSendTheRPCWithAbsoluteValues() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID()
        device.server.put(item: plan, list: stop, user: samUser, voted: true)
        await device.votes.refresh(listIDs: [stop])
        device.server.clearLog()

        device.votes.setVote(true, itemID: plan, listID: stop)
        #expect(device.tally(plan, stop) == VoteTally(count: 2, mine: true), "Shown at once")
        await device.votes.settle()
        let sent = try #require(device.server.votes.first)
        #expect(device.server.log.count == 1 && sent.method == "POST" && sent.path == "/rest/v1/rpc/clearlist_set_plan_vote")
        #expect(sent.query.isEmpty && sent.prefer == nil, "An RPC: no filter, no Prefer header")
        #expect(body(sent) as NSDictionary == ["p_list": lower(stop), "p_item": lower(plan), "p_voted": true],
                "Exactly the list, the plan and the value, lowercase: no user id, no timestamps")
        let stored = try #require(device.server.row(item: plan, user: device.me))
        #expect(stored["voted"] as? Bool == true && device.votes.outbox.isEmpty)
        #expect(device.tally(plan, stop) == VoteTally(count: 2, mine: true), "The stored row is what's shown")

        // Taking it back is the same row, false; voting again flips it back. One row per plan and member.
        device.votes.setVote(false, itemID: plan, listID: stop)
        await device.votes.settle()
        #expect(body(try #require(device.server.votes.last)) as NSDictionary == ["p_list": lower(stop), "p_item": lower(plan), "p_voted": false])
        #expect(device.server.row(item: plan, user: device.me)?["id"] as? String == stored["id"] as? String)
        #expect(device.server.row(item: plan, user: device.me)?["voted"] as? Bool == false)
        #expect(device.tally(plan, stop) == VoteTally(count: 1, mine: false))
        device.votes.setVote(true, itemID: plan, listID: stop)
        await device.votes.settle()
        #expect(device.server.rows.count == 2 && device.server.votes.count == 3)
        #expect(device.tally(plan, stop) == VoteTally(count: 2, mine: true) && device.votes.heldRows(listID: stop).count == 2)
    }

    @Test func aTapAndUndoOfflineSendNothing() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID(), held = UUID()
        device.server.put(item: held, list: stop, user: device.me, voted: true)
        await device.votes.refresh(listIDs: [stop])
        device.server.offline = true

        // A tap and its undo before anything is sent: nothing to send.
        device.votes.setVote(true, itemID: plan, listID: stop)
        device.votes.setVote(false, itemID: plan, listID: stop)
        #expect(device.votes.outbox.isEmpty && device.tally(plan, stop) == VoteTally(count: 0, mine: false))
        // After an attempt failed offline, the undo still cancels the waiting vote.
        device.votes.setVote(true, itemID: plan, listID: stop)
        await device.votes.settle()
        #expect(device.votes.outbox.count == 1)
        device.votes.setVote(false, itemID: plan, listID: stop)
        #expect(device.votes.outbox.isEmpty)
        // Taking back a vote the server holds, and making it again.
        device.votes.setVote(false, itemID: held, listID: stop)
        #expect(device.votes.outbox.map(\.voted) == [false] && device.tally(held, stop) == VoteTally(count: 0, mine: false))
        device.votes.setVote(true, itemID: held, listID: stop)
        #expect(device.votes.outbox.isEmpty && device.tally(held, stop) == VoteTally(count: 1, mine: true))
        let file = try json(device.outboxURL)
        #expect((file["ops"] as? [Any])?.isEmpty == true, "The outbox file is empty too")

        device.server.offline = false
        device.server.clearLog()
        await device.votes.flush()
        await device.votes.settle()
        #expect(device.server.log.isEmpty && device.server.rows.count == 1, "Nothing was ever sent")
    }

    @Test func aChangeWhileInFlightIsSentNext() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID()
        let holds = TestBox(true), holding = TestBox(false)
        device.server.intercept = { request in
            guard request.url?.path == VoteWire.rpcPath, holds.value else { return nil }
            holding.value = true
            while holds.value { try? await Task.sleep(for: .milliseconds(2)) }
            return nil
        }
        device.votes.setVote(true, itemID: plan, listID: stop)
        for _ in 0..<5_000 where !holding.value { try? await Task.sleep(nanoseconds: 1_000_000) }
        #expect(holding.value)
        device.votes.setVote(false, itemID: plan, listID: stop)
        #expect(device.votes.outbox.map(\.voted) == [true, false], "The vote in flight stays as sent; the change waits behind it")
        #expect(device.tally(plan, stop) == VoteTally(count: 0, mine: false), "The latest tap shows")
        // A tap back while the first is still in flight replaces the waiting one, and still goes: the server may hold neither.
        device.votes.setVote(true, itemID: plan, listID: stop)
        device.votes.setVote(false, itemID: plan, listID: stop)
        #expect(device.votes.outbox.map(\.voted) == [true, false])

        holds.value = false
        await device.votes.settle()
        #expect(votedItems(device.server.votes) == ["\(lower(plan)):true", "\(lower(plan)):false"], "Sent next, in order")
        #expect(device.server.row(item: plan, user: device.me)?["voted"] as? Bool == false)
        #expect(device.votes.outbox.isEmpty && device.tally(plan, stop) == VoteTally(count: 0, mine: false))
    }

    @Test func aDoubleTapSendsTheValueOnce() async throws {
        // Two taps faster than the screen redraws both send the opposite of what the button showed: the same value twice.
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID(), other = UUID()
        // While it waits (offline), the second tap takes the first one's place.
        device.server.offline = true
        device.votes.setVote(true, itemID: plan, listID: stop)
        device.votes.setVote(true, itemID: plan, listID: stop)
        #expect(device.votes.outbox.map(\.voted) == [true] && device.tally(plan, stop) == VoteTally(count: 1, mine: true))
        await device.votes.settle()
        device.server.offline = false
        device.server.clearLog()
        await device.votes.flush()
        await device.votes.settle()
        #expect(votedItems(device.server.votes) == ["\(lower(plan)):true"] && device.votes.outbox.isEmpty)

        // While the first is in flight, the second equals what's being sent: nothing waits behind it.
        let holds = TestBox(true), holding = TestBox(false)
        device.server.intercept = { request in
            guard request.url?.path == VoteWire.rpcPath, holds.value else { return nil }
            holding.value = true
            while holds.value { try? await Task.sleep(for: .milliseconds(2)) }
            return nil
        }
        device.server.clearLog()
        device.votes.setVote(true, itemID: other, listID: stop)
        for _ in 0..<5_000 where !holding.value { try? await Task.sleep(nanoseconds: 1_000_000) }
        #expect(holding.value)
        device.votes.setVote(true, itemID: other, listID: stop)
        #expect(device.votes.outbox.map(\.voted) == [true], "Nothing to add to the vote in flight")
        // A tap back and forth while it's out ends where it started: only the vote in flight.
        device.votes.setVote(false, itemID: other, listID: stop)
        device.votes.setVote(true, itemID: other, listID: stop)
        #expect(device.votes.outbox.map(\.voted) == [true] && device.tally(other, stop) == VoteTally(count: 1, mine: true))
        holds.value = false
        await device.votes.settle()
        #expect(votedItems(device.server.votes) == ["\(lower(other)):true"], "Sent once")
        #expect(device.votes.outbox.isEmpty && device.server.row(item: other, user: device.me)?["voted"] as? Bool == true)
    }

    @Test func opsWaitForTheirPlanToReachTheServer() async throws {
        // The store: an op whose plan isn't on the server is skipped, and the ones after it go.
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), uploading = UUID(), there = UUID()
        device.onServer = [there]
        device.server.clearLog()
        device.votes.setVote(true, itemID: uploading, listID: stop)
        device.votes.setVote(true, itemID: there, listID: stop)
        await device.votes.settle()
        #expect(votedItems(device.server.votes) == ["\(lower(there)):true"], "The plan on the server goes; the other waits")
        #expect(device.votes.outbox.map(\.itemID) == [uploading])
        #expect(device.tally(uploading, stop) == VoteTally(count: 1, mine: true), "Shown meanwhile")
        device.onServer = [there, uploading]
        device.votes.plansReachedServer([uploading])
        await device.votes.settle()
        #expect(votedItems(device.server.votes).last == "\(lower(uploading)):true" && device.votes.outbox.isEmpty)

        // The engine: a vote on a plan that's still uploading waits for it, then goes right after it.
        let trip = try TripVotesDevice()
        defer { trip.remove() }
        let root = trip.trip(role: "owner")
        let rome = trip.stop("Rome", under: root)
        trip.tree.put(root.id, name: "Italy", parent: nil, root: nil)
        trip.tree.put(rome.id, name: "Rome", parent: root.id, root: root.id)
        try await trip.start()
        let colosseum = trip.plan("Colosseum", in: rome)
        try trip.context.save()
        trip.router.holdsPlanUploads = true
        trip.engine.pushItem(colosseum, listID: rome.id)
        await trip.untilPlanUploadIsHeld()
        #expect(trip.router.isHoldingPlanUpload)
        trip.votes.setVote(true, itemID: colosseum.id, listID: rome.id)
        await trip.votes.settle()
        #expect(trip.voteServer.votes.isEmpty, "Not before its plan is on the server")
        trip.router.holdsPlanUploads = false
        await trip.engine.settle()
        await trip.votes.settle()
        let rpc = "POST \(VoteWire.rpcPath)"
        let sends = trip.router.order.filter { $0 == "POST /rest/v1/list_items" || $0 == rpc }
        #expect(sends.first == "POST /rest/v1/list_items" && sends.filter { $0 == rpc }.count == 1, "\(sends)")
        #expect(trip.votes.outbox.isEmpty && trip.voteServer.row(item: colosseum.id, user: trip.me)?["voted"] as? Bool == true)

        // A plan added offline and voted for: on the next foreground the plan goes up, then the vote.
        trip.tree.offline = true
        let trevi = trip.plan("Trevi", in: rome)
        try trip.context.save()
        trip.engine.pushItem(trevi, listID: rome.id)
        await trip.engine.settle()
        trip.votes.setVote(true, itemID: trevi.id, listID: rome.id)
        await trip.votes.settle()
        #expect(trip.voteServer.votes.count == 1 && trip.votes.outbox.map(\.itemID) == [trevi.id])
        trip.tree.offline = false
        trip.router.clear()
        trip.engine.handleScenePhaseActive()
        await trip.engine.settle()
        await trip.votes.settle()
        let replay = trip.router.order.filter { $0 == "POST /rest/v1/list_items" || $0 == rpc }
        #expect(replay.first == "POST /rest/v1/list_items" && replay.last == rpc && replay.filter { $0 == rpc }.count == 1, "\(replay)")
        #expect(trip.votes.outbox.isEmpty && trip.voteServer.row(item: trevi.id, user: trip.me)?["voted"] as? Bool == true)
    }

    @Test func repliesAndRealtimeRowsFollowTheEchoRule() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID()
        await device.votes.refresh(listIDs: [stop])
        let server = device.server
        server.clearLog()

        // Sam votes, then takes it back; the late, older vote never overwrites the newer row.
        let first = server.put(item: plan, list: stop, user: samUser, voted: true)
        device.change(.insert, first)
        #expect(device.tally(plan, stop) == VoteTally(count: 1, mine: false))
        let second = server.put(item: plan, list: stop, user: samUser, voted: false)
        device.change(.update, second)
        #expect(device.tally(plan, stop) == VoteTally(count: 0, mine: false))
        device.change(.update, first)
        #expect(device.tally(plan, stop) == VoteTally(count: 0, mine: false), "An older row never overwrites a newer one")
        // The same stamp and values (an echo): nothing, and no pull.
        device.change(.update, second)
        await device.votes.settle()
        #expect(server.pulls.isEmpty)
        // My other phone's newer row shows: who wrote a row isn't read.
        let other = server.put(item: plan, list: stop, user: device.me, voted: true)
        device.change(.insert, other)
        #expect(device.tally(plan, stop) == VoteTally(count: 1, mine: true), "Not dropped as an echo")

        // The same stamp, another value (tied): applied as it came, then pulled once, which settles it.
        var tied = second
        tied["voted"] = true
        device.change(.update, tied)
        device.change(.update, tied)
        #expect(device.tally(plan, stop) == VoteTally(count: 2, mine: true))
        await device.votes.settle()
        #expect(server.pulls.count == 1 && device.tally(plan, stop) == VoteTally(count: 1, mine: true))
        // No stamp (unordered): the same.
        var unstamped = second
        unstamped["updated_at"] = nil
        unstamped["voted"] = true
        device.change(.update, unstamped)
        #expect(device.tally(plan, stop) == VoteTally(count: 2, mine: true))
        await device.votes.settle()
        #expect(server.pulls.count == 2 && device.tally(plan, stop) == VoteTally(count: 1, mine: true))

        // Undecodable rows are skipped; a list that isn't loaded waits for its pull.
        device.change(.insert, ["id": "nope", "item_id": lower(plan), "list_id": lower(stop), "user_id": veraUser, "voted": true])
        device.change(.insert, ["id": lower(UUID()), "item_id": lower(plan), "list_id": lower(stop), "user_id": veraUser])
        #expect(device.tally(plan, stop) == VoteTally(count: 1, mine: true))
        let elsewhere = UUID()
        device.change(.insert, server.put(item: UUID(), list: elsewhere, user: veraUser, voted: true))
        #expect(device.votes.tallies(listID: elsewhere).isEmpty)

        // The RPC's reply goes by the same rule: my other phone's later un-vote arrives first, and the older reply loses.
        _ = server.put(item: plan, list: stop, user: device.me, voted: false)
        await device.votes.refresh(listIDs: [stop])
        let late = TestBox(false)
        server.intercept = { request in
            guard request.url?.path == VoteWire.rpcPath, !late.value else { return nil }
            late.value = true
            let answer = server.respond(request)   // my vote lands…
            let undone = server.put(item: plan, list: stop, user: device.me, voted: false)   // …then my other phone's un-vote
            device.change(.update, undone)
            return answer
        }
        server.clearLog()
        device.votes.setVote(true, itemID: plan, listID: stop)
        await device.votes.settle()
        #expect(late.value && server.row(item: plan, user: device.me)?["voted"] as? Bool == false)
        #expect(device.tally(plan, stop) == VoteTally(count: 0, mine: false), "The last commit wins on this phone too")
        #expect(server.pulls.isEmpty && device.votes.outbox.isEmpty, "An older reply is ignored, not pulled")
    }

    @Test func deletesRemoveTheHeldRowByID() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let a = UUID(), b = UUID(), plan = UUID(), other = UUID()
        let sam = device.server.put(item: plan, list: a, user: samUser, voted: true)
        device.server.put(item: plan, list: a, user: veraUser, voted: true)
        device.server.put(item: other, list: b, user: samUser, voted: true)
        await device.votes.refresh(listIDs: [a, b])
        #expect(device.tally(plan, a).count == 2 && device.tally(other, b).count == 1)
        device.server.clearLog()

        // A clean-up's DELETE carries only the id: the row with that id goes, wherever it's held.
        device.change(.delete, [:], old: ["id": try #require(sam["id"] as? String).uppercased()])
        #expect(device.tally(plan, a) == VoteTally(count: 1, mine: false) && device.votes.heldRows(listID: a).count == 1)
        #expect(device.tally(other, b).count == 1, "Sam's vote in the other list has another id")
        // Another trip's clean-up (an id nobody holds), or no id at all: ignored.
        device.change(.delete, [:], old: ["id": lower(UUID())])
        device.change(.delete, [:], old: [:])
        await device.votes.settle()
        #expect(device.votes.heldRows(listID: a).count == 1 && device.votes.heldRows(listID: b).count == 1)
        #expect(device.server.log.isEmpty, "Nothing is pulled")
    }

    @Test func pullsPageByIDOverATripsLists() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let root = UUID(), stop = UUID()
        for n in 0..<501 { device.server.put(item: UUID(), list: n.isMultiple(of: 2) ? root : stop, user: samUser, voted: n % 3 != 0) }
        device.server.clearLog()
        await device.votes.refresh(listIDs: [stop, root, stop])
        let pulls = device.server.pulls
        #expect(pulls.count == 2 && pulls.allSatisfy { $0.path == "/rest/v1/plan_votes" })
        let ids = [lower(root), lower(stop)].sorted().joined(separator: ",")
        #expect(pulls.first?.query == "list_id=in.(\(ids))&select=id,item_id,list_id,user_id,voted,updated_at&order=id.asc&limit=500")
        let last = device.server.rows.keys.sorted()[499]
        #expect(pulls.last?.query == "list_id=in.(\(ids))&select=id,item_id,list_id,user_id,voted,updated_at&order=id.asc&limit=500&id=gt.\(last)")
        #expect(device.votes.heldRows(listID: root).count == 251 && device.votes.heldRows(listID: stop).count == 250,
                "Every row, voted = false ones too")
        // One list: eq.
        device.server.clearLog()
        await device.votes.refresh(listIDs: [stop])
        #expect(device.server.pulls.map(\.query) == ["list_id=eq.\(lower(stop))&select=id,item_id,list_id,user_id,voted,updated_at&order=id.asc&limit=500"])
    }

    @Test func pullsReplaceAndReplayWhatArrivedMeanwhile() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let server = device.server
        let stop = UUID(), plan = UUID(), gone = UUID()
        let stale = server.put(item: gone, list: stop, user: samUser, voted: true)
        await device.votes.refresh(listIDs: [stop])
        #expect(device.tally(gone, stop).count == 1)
        server.remove(id: stale["id"])   // deleted on the server while this device missed the event
        server.put(item: plan, list: stop, user: veraUser, voted: true)
        let samVote = server.put(item: plan, list: stop, user: samUser, voted: true)

        // The pull reads its page, then is held while Vera's un-vote, Sam's row's DELETE and my accepted vote arrive.
        let read = TestBox(false), release = TestBox(false)
        server.intercept = { request in
            guard request.httpMethod == "GET", request.url?.query?.hasPrefix("list_id=") == true, !read.value else { return nil }
            let answer = server.respond(request)
            read.value = true
            while !release.value { try? await Task.sleep(for: .milliseconds(2)) }
            return answer
        }
        let votes = device.votes
        let pull = Task { await votes.refresh(listIDs: [stop]) }
        for _ in 0..<5_000 where !read.value { try? await Task.sleep(nanoseconds: 1_000_000) }
        #expect(read.value)
        device.change(.update, server.put(item: plan, list: stop, user: veraUser, voted: false))
        server.remove(id: samVote["id"])
        device.change(.delete, [:], old: ["id": samVote["id"] as Any])
        device.votes.setVote(true, itemID: plan, listID: stop)
        await device.votes.settle()
        #expect(server.row(item: plan, user: device.me)?["voted"] as? Bool == true)
        release.value = true
        await pull.value
        await device.votes.settle()

        #expect(device.tally(gone, stop).count == 0, "The pull replaced what was held")
        #expect(device.tally(plan, stop) == VoteTally(count: 1, mine: true), "…and what arrived meanwhile was replayed over it")
        #expect(Set(device.votes.heldRows(listID: stop).compactMap { $0["user_id"] as? String }) == [veraUser, device.me])
        let cached = try #require(try json(device.cacheFile(stop))["rows"] as? [[String: Any]])
        #expect(cached.count == 2, "The cache holds the replayed rows")
    }

    @Test func pullsHoldUnvotedRowsSoALateOlderVoteIsIgnored() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID()
        let vote = device.server.put(item: plan, list: stop, user: samUser, voted: true)
        device.server.put(item: plan, list: stop, user: samUser, voted: false)   // Sam took it back
        await device.votes.refresh(listIDs: [stop])
        let held = device.votes.heldRows(listID: stop)
        #expect(held.count == 1 && held.first?["voted"] as? Bool == false, "The taken-back row is held, with its stamp")
        #expect(device.tally(plan, stop) == VoteTally(count: 0, mine: false))
        // Sam's vote's event, delayed, arrives after the pull: its stamp is older than the held row's.
        device.change(.insert, vote)
        #expect(device.tally(plan, stop) == VoteTally(count: 0, mine: false), "Ignored")
        let cached = try #require(try json(device.cacheFile(stop))["rows"] as? [[String: Any]])
        #expect(cached.map { $0["voted"] as? Bool } == [false], "Cached too")
    }

    @Test func refusalsAreDroppedSilentlyAndPulled() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let server = device.server
        let stop = UUID(), plain = UUID(), other = UUID()
        let deleted = UUID(), elsewhere = UUID(), onPlain = UUID(), kept = UUID()
        server.plans[lower(deleted)] = (lower(stop), true, true)
        server.plans[lower(elsewhere)] = (lower(other), true, false)
        server.plans[lower(onPlain)] = (lower(plain), false, false)
        await device.votes.refresh(listIDs: [stop, plain])

        // The plan was deleted, isn't the list's, or the list isn't a trip: dropped, the list pulled, no retry.
        for (item, list, refusal) in [(deleted, stop, "The plan was deleted"), (elsewhere, stop, "No such plan on this list"),
                                      (onPlain, plain, "Votes are for trips")] {
            server.clearLog()
            device.votes.setVote(true, itemID: item, listID: list)
            await device.votes.settle()
            #expect(server.votes.count == 1 && device.votes.outbox.isEmpty, "\(refusal)")
            #expect(server.pulls.count == 1 && server.pulls(of: list) == 1, "\(refusal): pulled")
            #expect(device.tally(item, list) == VoteTally(count: 0, mine: false), "\(refusal): back to the server's")
        }
        // Removed from the trip (42501), an invalid vote (22023), an unexpected 409: the same.
        server.memberLists = [lower(stop)]
        server.clearLog()
        device.votes.setVote(true, itemID: UUID(), listID: other)
        await device.votes.settle()
        #expect(server.votes.count == 1 && server.pulls(of: other) == 1 && device.votes.outbox.isEmpty)
        server.memberLists = nil
        for status in [400, 409] {
            server.intercept = { request in
                guard request.url?.path == VoteWire.rpcPath else { return nil }
                return server.reply(status, ["code": status == 400 ? "22023" : "23505", "message": "Invalid vote"])
            }
            server.clearLog()
            device.votes.setVote(true, itemID: kept, listID: stop)
            await device.votes.settle()
            #expect(server.votes.count == 1 && server.pulls(of: stop) == 1 && device.votes.outbox.isEmpty, "\(status)")
        }
        server.intercept = nil
        #expect(device.clock.delays.isEmpty, "Never retried")

        // A refused vote doesn't hold up the next one.
        server.offline = true
        device.votes.setVote(true, itemID: deleted, listID: stop)
        device.votes.setVote(true, itemID: kept, listID: stop)
        await device.votes.settle()
        server.offline = false
        server.clearLog()
        await device.votes.flush()
        await device.votes.settle()
        #expect(votedItems(server.votes) == ["\(lower(deleted)):true", "\(lower(kept)):true"] && device.votes.outbox.isEmpty)
        #expect(device.tally(kept, stop) == VoteTally(count: 1, mine: true))
        // Taking a vote back always lands, even on a deleted plan.
        server.plans[lower(kept)] = (lower(stop), true, true)
        device.votes.setVote(false, itemID: kept, listID: stop)
        await device.votes.settle()
        #expect(server.row(item: kept, user: device.me)?["voted"] as? Bool == false && device.votes.outbox.isEmpty)
    }

    @Test func networkErrorsBackOffAndRetry() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID()
        let server = device.server
        let failures = TestBox([0, 408, 425, 429, 500, 503, 502])   // 0: no connection
        server.intercept = { request in
            guard request.url?.path == VoteWire.rpcPath, !failures.value.isEmpty else { return nil }
            let status = failures.value.removeFirst()
            if status == 0 { throw URLError(.notConnectedToInternet) }
            return server.reply(status, ["message": "try later"])
        }
        device.clock.retries = true
        device.votes.setVote(true, itemID: plan, listID: stop)
        await device.votes.settle()
        #expect(device.clock.delays == [1, 2, 4, 8, 16, 30, 30], "Backs off, then every 30 s")
        #expect(server.votes.count == 8 && device.votes.outbox.isEmpty)
        #expect(server.row(item: plan, user: device.me)?["voted"] as? Bool == true && server.pulls.isEmpty, "Landed; nothing dropped")
    }

    @Test func aReplyAfterAnAccountSwitchIsNeitherAppliedNorRetried() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID()
        await device.votes.refresh(listIDs: [stop])
        device.clock.retries = true
        let switched = TestBox(false)
        let manager = device.manager
        device.server.intercept = { request in
            guard request.url?.path == VoteWire.rpcPath, !switched.value else { return nil }
            switched.value = true
            manager.startNewAccountGenerationForTesting()   // the vote lands; its reply comes back to the next account
            return nil
        }
        device.server.clearLog()
        device.votes.setVote(true, itemID: plan, listID: stop)
        await device.votes.settle()
        for _ in 0..<50 { await Task.yield() }
        await device.votes.settle()
        #expect(switched.value && device.server.votes.count == 1, "Not sent again for the next account")
        #expect(device.clock.delays.isEmpty && device.server.pulls.isEmpty, "No backoff, no pull: the run stops")
        #expect(device.votes.heldRows(listID: stop).isEmpty && device.votes.outbox.count == 1, "The reply wasn't applied")
    }

    @Test func bindingsWaitForAvailabilityAndAreForTripsOnly() async throws {
        // The probe is a primary-key lookup that matches nothing; its answers (M9c §A4.1).
        #expect(VoteWire.probePath == "/rest/v1/plan_votes?select=id&id=eq.00000000-0000-0000-0000-000000000000")
        #expect(BillWire.availability(status: 200, data: Data("[]".utf8)) == true)
        #expect(BillWire.availability(status: 404, data: Data(#"{"code":"PGRST205"}"#.utf8)) == false)
        #expect(BillWire.availability(status: 400, data: Data(#"{"code":"42P01"}"#.utf8)) == false)
        #expect(BillWire.availability(status: 503, data: Data()) == nil)
        // One binding over the trip's lists, the bills' set: lowercase, sorted, once each.
        let a = UUID(), b = UUID()
        #expect(VoteWire.bindings(listIDs: [b, a, b]).map(\.payload).map { $0 as NSDictionary } == [
            ["event": "*", "schema": "public", "table": "plan_votes", "filter": "list_id=in.(\([lower(a), lower(b)].sorted().joined(separator: ",")))"]])
        #expect(VoteWire.bindings(listIDs: [a]).map(\.filter) == ["list_id=eq.\(lower(a))"])
        #expect(VoteWire.bindings(listIDs: []).isEmpty)

        // The engine joins it only once the probe says the server has votes, and only on a trip's channel.
        let device = try TripVotesDevice()
        defer { device.remove() }
        device.voteServer.hasVotes = nil
        let root = device.trip(role: "owner")
        let rome = device.stop("Rome", under: root)
        let dinner = device.trip(role: "owner", isTrip: false)
        device.tree.put(root.id, name: "Italy", parent: nil, root: nil)
        device.tree.put(rome.id, name: "Rome", parent: root.id, root: root.id)
        device.tree.put(dinner.id, name: "Dinner", parent: nil, root: nil, layout: nil)
        try await device.start()
        device.engine.subscribe(to: rome)
        device.engine.subscribe(to: dinner)
        await device.engine.settle()
        #expect(device.votes.isAvailable == nil)
        #expect(device.engine.boundBindings(root.id)?.contains { $0.table == "plan_votes" } == false)
        #expect(!device.votes.showsVotes(listID: rome.id) && device.voteServer.pulls.isEmpty)

        device.voteServer.hasVotes = true
        await device.votes.probeIfNeeded()
        await device.engine.settle()
        await device.votes.settle()
        let bound = try #require(device.engine.boundBindings(root.id))
        #expect(bound.last == VoteWire.bindings(listIDs: [root.id, rome.id]).first && bound.filter { $0.table == "plan_votes" }.count == 1)
        #expect(device.engine.boundBindings(dinner.id)?.contains { $0.table == "plan_votes" } == false, "Plain lists never bind it")
        #expect(device.voteServer.pulls(of: rome.id) == 1 && device.voteServer.pulls(of: dinner.id) == 0, "The trip's votes were pulled")
        #expect(device.votes.showsVotes(listID: rome.id))

        // A row on the trip's channel reaches the votes, keyed by its own list (a stop's).
        let plan = UUID()
        device.channel(root.id).onPostgresChange?(RealtimePostgresChange(
            kind: .insert, table: "plan_votes", record: device.voteServer.put(item: plan, list: rome.id, user: samUser, voted: true), oldRecord: [:]))
        #expect(device.votes.tally(itemID: plan, listID: rome.id) == VoteTally(count: 1, mine: false))
        device.engine.unsubscribe(from: rome.id)
        device.engine.unsubscribe(from: dinner.id)

        // A server without the migration: no binding, no votes shown, a tap does nothing.
        let old = VoteDevice()
        defer { old.remove() }
        old.server.hasVotes = false
        await old.start()
        #expect(old.votes.isAvailable == false && !old.votes.showsVotes(listID: rome.id))
        old.votes.setVote(true, itemID: plan, listID: rome.id)
        #expect(old.votes.outbox.isEmpty)
    }

    @Test func openingAStopPullsOnce() async throws {
        let device = try TripVotesDevice()
        defer { device.remove() }
        let root = device.trip(role: "owner")
        let rome = device.stop("Rome", under: root)
        device.tree.put(root.id, name: "Italy", parent: nil, root: nil)
        device.tree.put(rome.id, name: "Rome", parent: root.id, root: root.id)
        try await device.start()
        // The stop's screen holds its trip's channel (the engine pulls the trip's votes) and opens the stop's votes.
        device.engine.subscribe(to: rome)
        device.votes.open(listIDs: [rome.id])
        await device.engine.settle()
        await device.votes.settle()
        #expect(device.voteServer.pulls(of: rome.id) == 1, "One pull of the stop: \(device.voteServer.pulls.map(\.query))")
        #expect(device.voteServer.pulls(of: root.id) == 1)
        device.engine.unsubscribe(from: rome.id)

        // The screen opened again with the channel: still one pull of the stop, whichever starts first.
        device.router.clear()
        device.votes.open(listIDs: [rome.id])
        device.engine.subscribe(to: rome)
        await device.engine.settle()
        await device.votes.settle()
        #expect(device.voteServer.pulls(of: rome.id) == 1, "\(device.voteServer.pulls.map(\.query))")
        device.engine.unsubscribe(from: rome.id)

        // A screen opened later asks afresh.
        device.router.clear()
        device.votes.open(listIDs: [rome.id])
        await device.votes.settle()
        #expect(device.voteServer.pulls(of: rome.id) == 1)
        device.engine.unsubscribe(from: rome.id)
    }

    @Test func forgettingAListDropsItsVotesCacheAndOps() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let a = UUID(), b = UUID(), planA = UUID(), planB = UUID()
        device.server.put(item: planA, list: a, user: samUser, voted: true)
        device.server.put(item: planB, list: b, user: samUser, voted: true)
        await device.votes.refresh(listIDs: [a, b])
        device.onServer = []
        device.votes.setVote(true, itemID: planA, listID: a)
        device.votes.setVote(true, itemID: planB, listID: b)
        await device.votes.settle()
        #expect(exists(device.cacheFile(a)) && exists(device.cacheFile(b)) && device.votes.outbox.count == 2)

        device.votes.forget(listIDs: [a])
        #expect(device.votes.tallies(listID: a).isEmpty && device.votes.heldRows(listID: a).isEmpty && !exists(device.cacheFile(a)))
        #expect(device.votes.outbox.map(\.listID) == [b] && device.tally(planB, b) == VoteTally(count: 2, mine: true))
        device.restart()
        #expect(device.votes.outbox.map(\.listID) == [b], "Gone from the outbox file too")

        // A send under way as its list is forgotten brings nothing back.
        await device.start()
        await device.votes.refresh(listIDs: [b])
        let votes = device.votes
        device.server.intercept = { request in
            guard request.url?.path == VoteWire.rpcPath else { return nil }
            votes.forget(listIDs: [b])
            return nil
        }
        device.onServer = nil
        device.server.clearLog()
        await device.votes.flush()
        await device.votes.settle()
        #expect(device.server.votes.count == 1 && device.votes.outbox.isEmpty)
        #expect(device.votes.heldRows(listID: b).isEmpty && device.votes.tallies(listID: b).isEmpty && device.server.pulls.isEmpty)
        // A pull under way as its list is forgotten doesn't put it back.
        device.server.intercept = { request in
            guard request.httpMethod == "GET", request.url?.query?.hasPrefix("list_id=") == true else { return nil }
            votes.forget(listIDs: [a])
            return nil
        }
        await device.votes.refresh(listIDs: [a])
        await device.votes.settle()
        #expect(device.votes.heldRows(listID: a).isEmpty && device.votes.tallies(listID: a).isEmpty && !exists(device.cacheFile(a)))
    }

    @Test func leavingRemovalAndAStopRemovedForgetTheirVotes() async throws {
        let device = try TripVotesDevice()
        defer { device.remove() }
        let root = device.trip(role: "editor", owner: tripOwner)
        let rome = device.stop("Rome", under: root, order: 0)
        let naples = device.stop("Naples", under: root, order: 1)
        device.tree.put(root.id, name: "Italy", parent: nil, root: nil, owner: tripOwner)
        device.tree.put(rome.id, name: "Rome", parent: root.id, root: root.id, owner: tripOwner)
        device.tree.put(naples.id, name: "Naples", parent: root.id, root: root.id, owner: tripOwner)
        device.tree.members[lower(root.id)] = [["id": "m1", "list_id": lower(root.id), "user_id": device.me, "role": "editor"]]
        try await device.start()
        let rootID = root.id, romeID = rome.id, naplesID = naples.id
        let plans = [rootID: UUID(), romeID: UUID(), naplesID: UUID()]
        for (list, plan) in plans { device.voteServer.put(item: plan, list: list, user: samUser, voted: true) }
        await device.votes.refresh(listIDs: [rootID, romeID, naplesID])
        for (list, plan) in plans { device.votes.setVote(true, itemID: plan, listID: list) }   // waiting: not plans of this store
        await device.votes.settle()
        #expect(device.votes.outbox.count == 3 && [rootID, romeID, naplesID].allSatisfy { exists(device.cacheFile($0)) })

        // The owner moves Rome out of the trip: this member's next tree pull removes it, and its votes go.
        device.tree.lists[lower(romeID)] = nil
        await device.engine.reconcileUnit(rootID)
        await device.engine.settle()
        #expect(device.list(romeID) == nil)
        #expect(device.votes.tallies(listID: romeID).isEmpty && !exists(device.cacheFile(romeID)))
        #expect(Set(device.votes.outbox.map(\.listID)) == [rootID, naplesID])
        #expect(device.votes.tally(itemID: plans[naplesID]!, listID: naplesID).count == 2, "Naples's stay")

        // Removed from the trip (its row is hidden from this account): every list of the tree forgets its votes.
        device.tree.lists[lower(rootID)] = nil
        await device.engine.reconcileUnit(rootID)
        await device.engine.settle()
        #expect(root.shareRole == "revoked")
        #expect([rootID, naplesID].allSatisfy { device.votes.tallies(listID: $0).isEmpty && !exists(device.cacheFile($0)) })
        #expect(device.votes.outbox.isEmpty)

        // Leaving a trip forgets its votes too.
        let leaver = try TripVotesDevice()
        defer { leaver.remove() }
        let trip = leaver.trip(role: "viewer", owner: tripOwner)
        let stop = leaver.stop("Rome", under: trip)
        leaver.tree.put(trip.id, name: "Italy", parent: nil, root: nil, owner: tripOwner)
        leaver.tree.put(stop.id, name: "Rome", parent: trip.id, root: trip.id, owner: tripOwner)
        try await leaver.start()
        let tripID = trip.id, stopID = stop.id, plan = UUID()
        leaver.voteServer.put(item: plan, list: stopID, user: samUser, voted: true)
        await leaver.votes.refresh(listIDs: [tripID, stopID])
        leaver.votes.setVote(true, itemID: plan, listID: stopID)
        #expect(leaver.votes.tally(itemID: plan, listID: stopID) == VoteTally(count: 2, mine: true), "Viewers vote")
        try await leaver.engine.leaveList(trip)
        #expect(leaver.votes.tallies(listID: stopID).isEmpty && !exists(leaver.cacheFile(stopID)) && leaver.votes.outbox.isEmpty)

        // Stop Sharing (the owner): the old ids are forgotten; the server deleted the votes.
        let owner = try TripVotesDevice()
        defer { owner.remove() }
        let mine = owner.trip(role: "owner")
        let leg = owner.stop("Rome", under: mine)
        owner.tree.put(mine.id, name: "Italy", parent: nil, root: nil)
        owner.tree.put(leg.id, name: "Rome", parent: mine.id, root: mine.id)
        try await owner.start()
        let old = [mine.id, leg.id]
        owner.voteServer.put(item: UUID(), list: leg.id, user: samUser, voted: true)
        await owner.votes.refresh(listIDs: old)
        #expect(owner.votes.tallies(listID: leg.id).count == 1)
        try await owner.engine.stopSharing(mine)
        #expect(mine.id != old[0] && !mine.isSharedRemotely)
        #expect(old.allSatisfy { owner.votes.tallies(listID: $0).isEmpty && !exists(owner.cacheFile($0)) })
    }

    @Test func signOutClearsVotesCacheAndOutbox() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID()
        device.server.put(item: plan, list: stop, user: samUser, voted: true)
        func populate() async {
            await device.votes.probeIfNeeded()
            await device.votes.refresh(listIDs: [stop])
            device.server.offline = true
            device.votes.setVote(true, itemID: plan, listID: stop)
            await device.votes.settle()
            device.server.offline = false
        }
        await populate()
        #expect(exists(device.cacheFile(stop)) && exists(device.outboxURL) && device.votes.isAvailable == true)

        // Another account's deletion leaves them; this account's transition removes them.
        device.votes.removeDeletedAccountData(scope: "someone-else")
        #expect(device.votes.outbox.count == 1)
        device.votes.resetForAccountTransition()
        #expect(!exists(device.cacheFile(stop)) && !exists(device.outboxURL))
        #expect(device.votes.outbox.isEmpty && device.votes.tallies(listID: stop).isEmpty && device.votes.isAvailable == nil)

        // The engine's sign-out and account deletion clear them too.
        let engine = SharedListSyncEngine(supabase: device.manager, realtime: RealtimeClient(), connectsRealtime: false, votes: device.votes)
        await populate()
        #expect(exists(device.outboxURL))
        engine.resetForAccountTransition()
        #expect(!exists(device.cacheFile(stop)) && !exists(device.outboxURL) && device.votes.outbox.isEmpty)
        #expect(device.votes.tallies(listID: stop).isEmpty && device.votes.isAvailable == nil)
        await populate()
        device.votes.removeDeletedAccountData(scope: device.me)
        #expect(!exists(device.cacheFile(stop)) && !exists(device.outboxURL) && device.votes.outbox.isEmpty)

        // The engine's account deletion (configured, signed in) clears them too.
        let trip = try TripVotesDevice()
        defer { trip.remove() }
        let italy = trip.trip(role: "owner")
        trip.tree.put(italy.id, name: "Italy", parent: nil, root: nil)
        try await trip.start()
        let italyID = italy.id
        trip.voteServer.put(item: plan, list: italyID, user: samUser, voted: true)
        await trip.votes.refresh(listIDs: [italyID])
        trip.votes.setVote(true, itemID: plan, listID: italyID)   // waits: not a plan of this store
        #expect(exists(trip.cacheFile(italyID)) && trip.votes.outbox.count == 1)
        try trip.engine.removeDeletedAccountData(scope: trip.me)
        #expect(!exists(trip.cacheFile(italyID)) && trip.votes.outbox.isEmpty && trip.votes.tallies(listID: italyID).isEmpty)
    }

    @Test func outboxRoundTripsAndForeignScopesAreDiscarded() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), first = UUID(), second = UUID()
        device.server.offline = true
        device.votes.setVote(true, itemID: first, listID: stop)
        device.votes.setVote(true, itemID: second, listID: stop)
        await device.votes.settle()
        let object = try json(device.outboxURL)
        #expect(object["v"] as? Int == 1 && object["scope"] as? String == device.me)
        let ops = try #require(object["ops"] as? [[String: Any]])
        #expect(ops.map { Set($0.keys) } == [["id", "listID", "itemID", "voted"], ["id", "listID", "itemID", "voted"]])
        #expect(ops.map { $0["itemID"] as? String } == [lower(first), lower(second)] && ops.allSatisfy { $0["listID"] as? String == lower(stop) })
        #expect(ops.allSatisfy { op in (op["id"] as? String).map { id in id == id.lowercased() } == true && op["voted"] as? Bool == true })
        let before = device.votes.outbox
        device.restart()
        #expect(device.votes.outbox == before, "Read back as written")

        func write(_ object: [String: Any]) throws {
            try JSONSerialization.data(withJSONObject: object).write(to: device.outboxURL)
            device.restart()
        }
        try write(["v": 1, "scope": "someone-else", "ops": ops])
        #expect(device.votes.outbox.isEmpty, "Another account's outbox is never loaded")
        try write(["v": 2, "scope": device.me, "ops": ops])
        #expect(device.votes.outbox.isEmpty, "Nor another version's")
        try write(["v": 1, "scope": device.me, "ops": [["listID": lower(stop), "itemID": lower(first)], ["itemID": lower(second)]]])
        #expect(device.votes.outbox.map(\.itemID) == [first] && device.votes.outbox.first?.voted == false,
                "Missing fields read as their defaults; an op without its ids is skipped")
    }

    @Test func offlineVotesReplayInOrderAfterARestart() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), a = UUID(), b = UUID(), c = UUID()
        device.server.put(item: b, list: stop, user: device.me, voted: true)
        await device.votes.refresh(listIDs: [stop])
        device.server.offline = true
        device.votes.setVote(true, itemID: c, listID: stop)
        device.votes.setVote(false, itemID: b, listID: stop)
        device.votes.setVote(true, itemID: a, listID: stop)
        await device.votes.settle()
        #expect(device.votes.outbox.map(\.itemID) == [c, b, a])

        // Launched again, back online: the probe answers, and the votes go in the order they were made.
        device.server.offline = false
        device.restart()
        device.server.clearLog()
        await device.start()
        await device.votes.settle()
        #expect(votedItems(device.server.votes) == ["\(lower(c)):true", "\(lower(b)):false", "\(lower(a)):true"])
        let file = try json(device.outboxURL)
        #expect(device.votes.outbox.isEmpty && (file["ops"] as? [Any])?.isEmpty == true)
        await device.votes.refresh(listIDs: [stop])
        #expect(device.tally(a, stop).mine && !device.tally(b, stop).mine && device.tally(c, stop).mine)
    }

    @Test func offlineCacheShowsVotesBeforeTheProbe() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID()
        device.server.put(item: plan, list: stop, user: samUser, voted: true)
        device.server.put(item: plan, list: stop, user: veraUser, voted: false)
        await device.votes.refresh(listIDs: [stop])
        let object = try json(device.cacheFile(stop))
        #expect(object["v"] as? Int == 1 && object["scope"] as? String == device.me && object["fetchedAt"] is NSNumber)
        let rows = try #require(object["rows"] as? [[String: Any]])
        #expect(rows.count == 2 && rows.allSatisfy { Set($0.keys) == ["id", "item_id", "list_id", "user_id", "voted", "updated_at"] },
                "The raw server rows, the taken-back one too")

        // Launched again offline: nothing shows until the stop opens; then its cached votes show before the probe answers.
        device.server.offline = true
        device.restart()
        #expect(!device.votes.showsVotes(listID: stop) && device.votes.tallies(listID: stop).isEmpty)
        device.votes.open(listIDs: [stop])
        await device.votes.settle()
        #expect(device.votes.isAvailable == nil && device.votes.showsVotes(listID: stop))
        #expect(device.tally(plan, stop) == VoteTally(count: 1, mine: false))
        // A vote made now shows, and waits for the probe.
        device.votes.setVote(true, itemID: plan, listID: stop)
        #expect(device.tally(plan, stop) == VoteTally(count: 2, mine: true) && device.votes.outbox.count == 1)
        // Viewers see votes; a personal trip or a revoked one doesn't.
        device.role = "viewer"
        #expect(device.votes.showsVotes(listID: stop))
        device.role = nil
        #expect(!device.votes.showsVotes(listID: stop))
        device.role = "revoked"
        #expect(!device.votes.showsVotes(listID: stop))
        device.role = "editor"
        #expect(!device.votes.showsVotes(listID: UUID()), "A list with no cache waits for the probe")

        // Another account's cache is never read.
        var foreign = object
        foreign["scope"] = "someone-else"
        try JSONSerialization.data(withJSONObject: foreign).write(to: device.cacheFile(stop))
        device.restart()
        device.votes.open(listIDs: [stop])
        await device.votes.settle()
        #expect(!device.votes.showsVotes(listID: stop) && device.votes.tallies(listID: stop).isEmpty)

        // A server known to lack votes shows none, cache or not.
        try JSONSerialization.data(withJSONObject: object).write(to: device.cacheFile(stop))
        device.server.offline = false
        device.server.hasVotes = false
        device.restart()
        device.votes.open(listIDs: [stop])
        await device.votes.settle()
        #expect(device.votes.isAvailable == false && !device.votes.showsVotes(listID: stop))
    }

    @Test func talliesFeedTheIdeasOrder() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let container = try ModelContainer(for: ClearList.self, ListItem.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let stop = ClearList(name: "Rome", emoji: "🧭")
        stop.layout = TripLayout.itinerary
        context.insert(stop)
        let ideas = ["I1", "I2", "I3"].enumerated().map { index, name -> ListItem in
            let item = ListItem(name: name)
            item.sortOrder = index
            context.insert(item)
            item.list = stop
            return item
        }
        try context.save()
        device.server.put(item: ideas[2].id, list: stop.id, user: samUser, voted: true)
        device.server.put(item: ideas[2].id, list: stop.id, user: veraUser, voted: true)
        device.server.put(item: ideas[0].id, list: stop.id, user: samUser, voted: false)
        await device.votes.refresh(listIDs: [stop.id])
        func order() -> [String] { TripPlanEdits.ideas(of: stop, days: [], tallies: device.votes.tallies(listID: stop.id)).map(\.name) }

        #expect(order() == ["I3", "I1", "I2"], "Most votes first, then sort order")
        #expect(TripPlanEdits.ideas(of: stop, days: [], tallies: nil).map(\.name) == ["I1", "I2", "I3"], "Without votes: sort order")
        device.onServer = []
        device.votes.setVote(true, itemID: ideas[1].id, listID: stop.id)
        #expect(order() == ["I3", "I2", "I1"], "My unsent vote counts at once")
        ideas[2].crossedOutAt = Date()
        #expect(order() == ["I2", "I1", "I3"], "A crossed-out idea weighs nothing")
        #expect(VoteText.value(device.tally(ideas[2].id, stop.id)) == "2 votes" && VoteText.value(device.tally(ideas[1].id, stop.id)) == "Your vote")
    }

    #if DEBUG
    @Test func aUITestSeedShowsVotesWithoutTheServer() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        let stop = UUID(), idea = UUID(), me = UUID().uuidString.lowercased()
        device.role = nil
        device.votes.seedForUITests(me: me, rows: [(itemID: idea, listID: stop, userID: samUser, voted: true),
                                                   (itemID: idea, listID: stop, userID: veraUser, voted: true)])
        #expect(device.votes.isAvailable == true && device.votes.showsVotes(listID: stop))
        #expect(device.tally(idea, stop) == VoteTally(count: 2, mine: false))
        device.votes.setVote(true, itemID: idea, listID: stop)
        device.votes.open(listIDs: [stop])
        await device.votes.flush()
        await device.votes.settle()
        #expect(device.tally(idea, stop) == VoteTally(count: 3, mine: true), "A tap counts at once")
        #expect(device.server.log.isEmpty && !exists(device.outboxURL) && !exists(device.cacheDirectory), "Nothing is sent or written")
    }
    #endif
}

// MARK: - IOS-T26: a deleted account's clean-up leaves the signed-in account's votes

extension SharedVotesTests {
    /// Account deletion clears the deleted account's votes (the server deleted them by cascade): its cache and outbox.
    /// Asked for another account (one this phone isn't signed in as, or the signed-out "guest"), it touches nothing of
    /// the signed-in account's: the outbox and cache files keep their bytes, and the store keeps its unsent vote and its
    /// tallies. Asked for the signed-in account, it clears them.
    @Test func removeDeletedAccountDataIgnoresOtherScope() async throws {
        let device = VoteDevice()
        defer { device.remove() }
        await device.start()
        let stop = UUID(), plan = UUID(), idea = UUID()
        device.server.put(item: plan, list: stop, user: samUser, voted: true)
        await device.votes.refresh(listIDs: [stop])
        device.server.offline = true
        device.votes.setVote(true, itemID: idea, listID: stop)
        await device.votes.settle()
        let files = [device.outboxURL, device.cacheFile(stop)]
        let bytes = try files.map { try Data(contentsOf: $0) }
        let queued = device.votes.outbox
        let tallies = device.votes.tallies(listID: stop)
        #expect(queued.count == 1 && tallies[plan] == VoteTally(count: 1, mine: false) && tallies[idea] == VoteTally(count: 1, mine: true))

        for other in [UUID().uuidString.lowercased(), samUser, "guest"] {
            device.votes.removeDeletedAccountData(scope: other)
            #expect(try files.map { try Data(contentsOf: $0) } == bytes, "\(other)")
            #expect(device.votes.outbox == queued && device.votes.tallies(listID: stop) == tallies, "\(other)")
            #expect(device.votes.isAvailable == true, "\(other)")
        }

        device.votes.removeDeletedAccountData(scope: device.me)
        #expect(files.allSatisfy { !exists($0) })
        #expect(device.votes.outbox.isEmpty && device.votes.tallies(listID: stop).isEmpty && device.votes.isAvailable == nil)
    }
}
