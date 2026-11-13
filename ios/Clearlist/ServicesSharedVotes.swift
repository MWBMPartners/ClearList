//
//  ServicesSharedVotes.swift
//  Clearlist
//
//  Ideas board votes on shared trips (holiday plan M9.4, docs/plans/designs/M9c-votes-web-trip.md §A4): server
//  rows, not SwiftData, as shared bills are (M7 decision D6). A much smaller sibling of `SharedBills`: one
//  table, one op kind, no refusal texts, the same wire helpers (`BillWire.stamp`, `order`, `availability`).
//
//  • AVAILABILITY. Once per signed-in session, `GET plan_votes?select=id&id=eq.<zero uuid>`: a server without the
//    migration answers 404 PGRST205 (or 400 42P01), and the app shows no votes and joins no vote binding.
//  • PULL. `refresh(listIDs:)` replaces each list's rows with paged GETs (by id), keeping `voted = false` rows so
//    their stamps still order later events, then replays what arrived meanwhile by the echo rule, and caches the
//    raw rows in Library/Caches/votes/<list>.json so a stop shows its votes offline.
//  • OUTBOX. A tap shows at once and is queued in Application Support/vote-outbox.json: at most one waiting op
//    per plan, each this account's absolute value, sent through `clearlist_set_plan_vote` once its plan is on the
//    server. FIFO, one at a time; network trouble backs off; a refusal is dropped silently and the list pulled.
//    There's no barrier rule: each op is its own row's value, so ops for different plans never depend on each other.
//  • REALTIME. A trip's one channel carries `plan_votes` (`VoteWire.bindings`) once the probe says available;
//    rows go in by the server's stamp whoever wrote them (the echo rule), and a DELETE carries only `{id}`, so an
//    id this device doesn't hold is another trip's clean-up and is ignored.
//
//  What's shown = the server's rows ⊕ this account's unsent votes (`tallies`).
//

import Foundation
import Observation

/// One queued vote (M9c §A4.5): this account's absolute value for one plan. Persisted as
/// `{"id","listID","itemID","voted"}`.
nonisolated struct VoteOp: Equatable {
    var id = UUID()
    var listID: UUID
    var itemID: UUID
    var voted: Bool

    init(listID: UUID, itemID: UUID, voted: Bool) {
        self.listID = listID
        self.itemID = itemID
        self.voted = voted
    }

    var json: [String: Any] {
        ["id": id.uuidString.lowercased(), "listID": listID.uuidString.lowercased(), "itemID": itemID.uuidString.lowercased(),
         "voted": voted]
    }

    /// Nil for an op without its ids; `voted` defaults to false (an un-vote is always safe to send).
    init?(json: [String: Any]) {
        guard let listID = BillWire.uuid(json["listID"]), let itemID = BillWire.uuid(json["itemID"]) else { return nil }
        self.id = BillWire.uuid(json["id"]) ?? UUID()
        self.listID = listID
        self.itemID = itemID
        self.voted = json["voted"] as? Bool ?? false
    }
}

// MARK: - Wire (M9c §A4.1, §A4.3-§A4.5)

@MainActor
enum VoteWire {
    nonisolated static let table = "plan_votes"
    /// A primary-key lookup that matches nothing, so the server answers from the index whoever asks.
    nonisolated static let probePath = "/rest/v1/plan_votes?select=id&id=eq.00000000-0000-0000-0000-000000000000"
    nonisolated static let rpcPath = "/rest/v1/rpc/clearlist_set_plan_vote"
    nonisolated static let columns = "id,item_id,list_id,user_id,voted,updated_at"
    nonisolated static let pageSize = 500

    nonisolated static func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

    /// A held row's key: "<item_id>|<user_id>", lowercase (one row per plan and member).
    nonisolated static func key(_ row: [String: Any]) -> String? {
        guard let item = BillWire.lowerID(row["item_id"]), let user = BillWire.lowerID(row["user_id"]) else { return nil }
        return "\(item)|\(user)"
    }

    nonisolated static func voted(_ value: Any?) -> Bool? { value as? Bool }

    /// Whether a row from the server can be held: its ids and its flag (the stamp may be missing: unordered).
    nonisolated static func isRow(_ row: [String: Any]) -> Bool {
        BillWire.uuid(row["id"]) != nil && BillWire.uuid(row["list_id"]) != nil && key(row) != nil && voted(row["voted"]) != nil
    }

    /// `eq.<id>` for one list, else `in.(<ids>)`: lowercase, sorted, each once.
    nonisolated static func listFilter(_ listIDs: [UUID]) -> String {
        let ids = Array(Set(listIDs.map(lower))).sorted()
        return ids.count == 1 ? "eq.\(ids[0])" : "in.(\(ids.joined(separator: ",")))"
    }

    /// One page of a pull: every column the app reads, in id order, after `cursor` (the last id of the page before).
    nonisolated static func pullPath(listIDs: [UUID], after cursor: String? = nil) -> String {
        var path = "/rest/v1/plan_votes?list_id=\(listFilter(listIDs))&select=\(columns)&order=id.asc&limit=\(pageSize)"
        if let cursor { path += "&id=gt.\(cursor)" }
        return path
    }

    /// The RPC's body: exactly the list, the plan and the value (no user id, no timestamps; the server stamps both).
    nonisolated static func body(_ op: VoteOp) -> [String: Any] {
        ["p_list": lower(op.listID), "p_item": lower(op.itemID), "p_voted": op.voted]
    }

    /// The stored row the RPC returns (a JSON object).
    nonisolated static func row(_ data: Data) -> [String: Any]? {
        let object = try? JSONSerialization.jsonObject(with: data)
        return object as? [String: Any] ?? (object as? [[String: Any]])?.first
    }

    /// The binding a trip's channel adds when votes are available: one `list_id` filter over the trip's lists, the
    /// same set as the bills' (`BillWire.bindings`).
    static func bindings(listIDs: [UUID]) -> [RealtimePostgresBinding] {
        guard !listIDs.isEmpty else { return [] }
        return [RealtimePostgresBinding(event: "*", table: table, filter: "list_id=\(listFilter(listIDs))")]
    }
}

// MARK: - The store

@MainActor @Observable
final class SharedVotes {
    static let shared = SharedVotes()

    /// Whether the server has votes: nil until the probe answers (or after an inconclusive one).
    private(set) var isAvailable: Bool?
    /// Each list's tallies by plan: the server's rows with this account's unsent votes on top.
    private(set) var talliesByList: [UUID: [UUID: VoteTally]] = [:]
    /// Lists whose votes came from the cache this session (shown before the probe answers, §A4.1).
    private(set) var cachedListIDs: Set<UUID> = []

    /// The device user's role on a list ("owner", "editor", "viewer", "revoked"; a stop has its trip's). Set by
    /// `SharedListSyncEngine`.
    @ObservationIgnored var listRole: (UUID) -> String? = { _ in nil }
    /// Whether a plan is on the server (the engine holds its server baseline): a vote waits until it is.
    @ObservationIgnored var isItemOnServer: (UUID) -> Bool = { _ in false }
    /// Called when the probe finds votes available: the engine joins the vote binding on trip channels and pulls.
    @ObservationIgnored var onAvailable: (() -> Void)?

    @ObservationIgnored private let supabase: SupabaseManager
    @ObservationIgnored private let cacheDirectory: URL
    @ObservationIgnored private let outboxURL: URL
    @ObservationIgnored private let sleep: (Double) async -> Bool
    @ObservationIgnored private let now: () -> Date

    /// The server's rows per list, by "<item>|<user>" (pull, realtime, accepted writes), `voted = false` ones too.
    @ObservationIgnored private var serverRows: [UUID: [String: [String: Any]]] = [:]
    /// Unsent votes, oldest first (persisted): at most one waiting per plan, plus the one in flight.
    @ObservationIgnored private(set) var outbox: [VoteOp] = []
    @ObservationIgnored private var inFlightOpID: UUID?
    @ObservationIgnored private var flushTask: Task<Void, Never>?
    @ObservationIgnored private var retryTask: Task<Void, Never>?
    @ObservationIgnored private var failures = 0
    @ObservationIgnored private var probeTask: Task<Void, Never>?
    /// Realtime changes and accepted replies that arrived while each list's pull ran, replayed after it.
    @ObservationIgnored private var pullBuffers: [UUID: [RealtimePostgresChange]] = [:]
    /// The pull under way per list (its token): a list forgotten meanwhile isn't put back when it ends.
    @ObservationIgnored private var pullsRunning: [UUID: UUID] = [:]
    @ObservationIgnored private var pullsOwed: Set<UUID> = []
    /// Lists whose rows the stamp couldn't order, waiting for their pull to be launched.
    @ObservationIgnored private var pullsRequested: Set<UUID> = []
    /// Counts pulls as they start (`pullMark`); `pullStarts` is each list's latest.
    @ObservationIgnored private var pullCount = 0
    @ObservationIgnored private var pullStarts: [UUID: Int] = [:]
    @ObservationIgnored private var tasks: [UUID: Task<Void, Never>] = [:]
    /// UI tests only (`seedForUITests`): the account and role that stand in for the signed-in ones.
    @ObservationIgnored private var uiTestMe: String?
    @ObservationIgnored private var uiTestRole: String?

    private convenience init() {
        let files = FileManager.default
        let caches = files.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("votes", isDirectory: true)
        let support = files.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        self.init(supabase: .shared, cacheDirectory: caches, outboxURL: support.appendingPathComponent("vote-outbox.json"))
    }

    /// `sleep` waits a number of seconds and answers whether to go on (false once cancelled); tests pass their
    /// own, with `now`, to run the backoff without waiting.
    init(supabase: SupabaseManager, cacheDirectory: URL, outboxURL: URL,
         sleep: @escaping (Double) async -> Bool = { seconds in (try? await Task.sleep(for: .seconds(seconds))) != nil },
         now: @escaping () -> Date = Date.init) {
        self.supabase = supabase
        self.cacheDirectory = cacheDirectory
        self.outboxURL = outboxURL
        self.sleep = sleep
        self.now = now
        loadOutbox()
    }

    private var me: String? { uiTestMe ?? supabase.currentUserId?.lowercased() }
    private var scope: String { supabase.accountScope }
    /// Seeded for a UI test: nothing is probed, pulled, sent or written.
    private var isSeeded: Bool { uiTestMe != nil }

    private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

    private func isMember(_ listID: UUID) -> Bool {
        ["owner", "editor", "viewer"].contains(uiTestRole ?? listRole(listID))
    }

    // MARK: Reading

    /// Whether `listID`'s Idea cards show votes (§A4.1): this account is a member (viewers too; a personal or
    /// revoked trip has none), and the server has votes, or it's not known yet and the list's votes came from
    /// the cache (a launch offline). The screens add their own conditions (shared trip, not read-only).
    func showsVotes(listID: UUID) -> Bool {
        guard me != nil, isMember(listID) else { return false }
        return isAvailable == true || (isAvailable == nil && cachedListIDs.contains(listID))
    }

    /// The list's tallies by plan id (`IdeaOrder` reads them through `TripPlanEdits.ideas(of:days:tallies:)`).
    func tallies(listID: UUID) -> [UUID: VoteTally] { talliesByList[listID] ?? [:] }

    /// One plan's tally: no votes when nothing's held.
    func tally(itemID: UUID, listID: UUID) -> VoteTally { tallies(listID: listID)[itemID] ?? VoteTally(count: 0, mine: false) }

    /// The server's rows held for a list (tests).
    func heldRows(listID: UUID) -> [[String: Any]] { serverRows[listID].map { Array($0.values) } ?? [] }

    // MARK: Voting (§A4.5)

    /// This account's vote on a plan of `listID`: true to vote, false to take it back. Shows at once and is sent
    /// once the plan is on the server. A waiting vote for the plan takes the new value in its place; a vote back
    /// to what the server holds (a tap and its undo) is dropped, unless one for the plan is in flight. The one in
    /// flight is never changed: a tap meanwhile waits behind it, unless it's the value in flight (a double tap faster
    /// than the screen redraws, or a tap back and forth meanwhile), which has nothing to add.
    func setVote(_ voted: Bool, itemID: UUID, listID: UUID) {
        guard let me, isAvailable != false, isMember(listID) else { return }
        if let index = outbox.firstIndex(where: { $0.itemID == itemID && $0.id != inFlightOpID }) {
            outbox[index].voted = voted
        } else {
            outbox.append(VoteOp(listID: listID, itemID: itemID, voted: voted))
        }
        let held = serverRows[listID]?["\(lower(itemID))|\(me)"].flatMap { VoteWire.voted($0["voted"]) } ?? false
        if let inFlight = outbox.first(where: { $0.itemID == itemID && $0.id == inFlightOpID }) {
            // What's in flight is what the server will hold (it stays queued if the send fails): the same value waiting
            // behind it would only be sent twice (M9c T14).
            if voted == inFlight.voted { outbox.removeAll { $0.itemID == itemID && $0.id != inFlight.id } }
        } else if voted == held {
            outbox.removeAll { $0.itemID == itemID }
        }
        persistOutbox()
        recompute(listID)
        launch { [weak self] in await self?.flush() }
    }

    /// The engine uploaded these plans: a vote waiting for one goes now.
    func plansReachedServer(_ itemIDs: [UUID]) {
        let ids = Set(itemIDs)
        guard outbox.contains(where: { ids.contains($0.itemID) }) else { return }
        launch { [weak self] in await self?.flush() }
    }

    // MARK: Outbox: sending

    /// Sends the outbox in order, one op at a time, skipping ops whose plan isn't on the server yet, while signed
    /// in and available; network trouble backs off (1, 2, 4, 8, 16, 30 s, then 30 s) and is also retried on
    /// reconnect and foreground.
    func flush() async {
        if let flushTask { return await flushTask.value }
        // The run clears itself before it ends, so whoever awaits it next can start another.
        let task = Task { [weak self] in
            await self?.runFlush()
            self?.flushTask = nil
        }
        flushTask = task
        await task.value
    }

    /// A timer's flush: after the run that set it (which may still be ending), a run of its own.
    private func flushAfterCurrent() async {
        if let flushTask { await flushTask.value }
        await flush()
    }

    private enum Sent {
        /// Accepted: the stored row the RPC returned (nil when it can't be read).
        case accepted([String: Any]?)
        /// Not now: offline, a timeout, 5xx, 429, a 401 the refresh didn't cure.
        case later
        /// Refused for good (42501, 22023, P0002, 23514, anything else).
        case refused
    }

    private func runFlush() async {
        while !isSeeded, supabase.isAuthenticated, !supabase.hasPendingAccountDeletion, isAvailable == true, !Task.isCancelled {
            guard let op = outbox.first(where: { isItemOnServer($0.itemID) }) else { return }
            let lease = supabase.accountLease
            inFlightOpID = op.id
            let sent = await send(op)
            inFlightOpID = nil
            guard lease == supabase.accountLease else { return }
            switch sent {
            case .accepted(let row):
                failures = 0
                accept(op, row: row)
            case .later:
                failures += 1
                scheduleRetry()
                return
            case .refused:
                failures = 0
                await refuse(op)
                guard lease == supabase.accountLease else { return }
            }
        }
    }

    private func scheduleRetry() {
        let delays: [Double] = [1, 2, 4, 8, 16, 30]
        let delay = delays[min(max(failures - 1, 0), delays.count - 1)]
        retryTask?.cancel()
        retryTask = Task { [weak self] in
            guard let self, await self.sleep(delay), !Task.isCancelled else { return }
            self.retryTask = nil
            await self.flushAfterCurrent()
        }
    }

    /// One REST request, refreshing the session once on a 401.
    private func request(_ path: String, method: String, body: Any? = nil) async throws -> (status: Int, data: Data) {
        let reply = try await supabase.billRequest(path: path, method: method, body: body)
        guard reply.status == 401 else { return reply }
        _ = try await supabase.refreshSession()
        return try await supabase.billRequest(path: path, method: method, body: body)
    }

    private func send(_ op: VoteOp) async -> Sent {
        do {
            let reply = try await request(VoteWire.rpcPath, method: "POST", body: VoteWire.body(op))
            switch reply.status {
            case 200..<300: return .accepted(VoteWire.row(reply.data))
            case 401, 408, 425, 429, 500...599: return .later
            default: return .refused
            }
        } catch {
            return .later
        }
    }

    /// An accepted vote becomes the server's row, by the echo rule (and replayed over a pull under way). The op
    /// goes when its value is still what was sent; one made while it was in flight waits behind it and goes next.
    /// A reply the device can't read is pulled.
    private func accept(_ op: VoteOp, row: [String: Any]?) {
        guard let index = outbox.firstIndex(where: { $0.id == op.id }) else { return }   // its list was forgotten meanwhile
        if outbox[index].voted == op.voted { outbox.remove(at: index) }
        var pull = true
        if let row, VoteWire.isRow(row), BillWire.uuid(row["list_id"]) == op.listID, BillWire.uuid(row["item_id"]) == op.itemID {
            pullBuffers[op.listID]?.append(RealtimePostgresChange(kind: .update, table: VoteWire.table, record: row, oldRecord: [:]))
            pull = applyServerRow(row, listID: op.listID)
        }
        persistOutbox()
        recompute(op.listID)
        if pull { requestPull(op.listID) }
    }

    /// A refused vote is dropped and its list pulled, with no message (§A4.5): the plan was deleted, the person
    /// was removed (revocation handles that), or the trip stopped being a trip.
    private func refuse(_ op: VoteOp) async {
        guard outbox.contains(where: { $0.id == op.id }) else { return }   // its list was forgotten meanwhile
        outbox.removeAll { $0.id == op.id }
        persistOutbox()
        recompute(op.listID)
        await refresh(listIDs: [op.listID])
    }

    // MARK: Tallies

    /// Recomputes a list's tallies: its server rows with this account's unsent votes on top (`VoteTallies`).
    private func recompute(_ listID: UUID) {
        let rows = serverRows[listID]
        let pending = outbox.filter { $0.listID == listID }
        guard rows != nil || !pending.isEmpty || talliesByList[listID] != nil else { return }
        guard let me else {
            talliesByList[listID] = [:]
            return
        }
        var values: [String: Bool] = [:]
        for op in pending { values[lower(op.itemID)] = op.voted }   // the latest op for a plan wins
        let made = VoteTallies.make(rows: (rows ?? [:]).values.compactMap { row -> (item: String, user: String, voted: Bool)? in
            guard let item = BillWire.lowerID(row["item_id"]), let user = BillWire.lowerID(row["user_id"]),
                  let voted = VoteWire.voted(row["voted"]) else { return nil }
            return (item: item, user: user, voted: voted)
        }, pending: values, me: me)
        var tallies: [UUID: VoteTally] = [:]
        for (item, tally) in made { if let id = UUID(uuidString: item) { tallies[id] = tally } }
        if talliesByList[listID] != tallies { talliesByList[listID] = tallies }
    }

    // MARK: Availability (§A4.1)

    /// Asks the server once per signed-in session whether it has votes (again after an inconclusive answer).
    func probeIfNeeded() async {
        guard isAvailable == nil, !isSeeded, supabase.isAuthenticated, !supabase.hasPendingAccountDeletion else { return }
        if let probeTask { return await probeTask.value }
        let lease = supabase.accountLease
        let task = Task { [weak self] in
            guard let self else { return }
            guard let reply = try? await self.supabase.billRequest(path: VoteWire.probePath, method: "GET"),
                  lease == self.supabase.accountLease else { return }
            self.isAvailable = BillWire.availability(status: reply.status, data: reply.data)
        }
        probeTask = task
        await task.value
        probeTask = nil
        guard isAvailable == true, lease == supabase.accountLease else { return }
        for listID in Set(outbox.map(\.listID)) { recompute(listID) }
        onAvailable?()
        launch { [weak self] in await self?.flush() }
    }

    // MARK: Pull and cache (§A4.3)

    /// A stop's screen opened on `listIDs`: their cached votes show at once when nothing's in memory, then they're
    /// pulled, unless a pull of them has started since (the engine pulls a trip's votes as its channel opens: the
    /// screen asks for both, and one pull does), and the outbox is sent.
    func open(listIDs: [UUID]) {
        var seen: Set<UUID> = []
        let ids = listIDs.filter { seen.insert($0).inserted }
        guard !ids.isEmpty, !isSeeded else { return }
        for listID in ids where serverRows[listID] == nil {
            guard let cached = loadCache(listID) else { continue }
            serverRows[listID] = cached
            cachedListIDs.insert(listID)
            recompute(listID)
        }
        let mark = pullMark()
        launch { [weak self] in
            guard let self else { return }
            await self.probeIfNeeded()
            await self.refresh(listIDs: ids, unlessPulledAfter: mark)
            await self.flush()
        }
    }

    /// A point in the pulls' order: `refresh(listIDs:unlessPulledAfter:)` skips a list whose pull started after it.
    func pullMark() -> Int { pullCount }

    /// The list's rows the stamp couldn't order: one pull, launched once however many rows ask (and not at all
    /// for a list forgotten before it starts).
    private func requestPull(_ listID: UUID) {
        guard pullsRequested.insert(listID).inserted else { return }
        launch { [weak self] in
            guard let self, self.pullsRequested.remove(listID) != nil else { return }
            await self.refresh(listIDs: [listID])
        }
    }

    /// Replaces each list's rows with the server's (`voted = false` rows included), replays over them what
    /// arrived meanwhile (by the echo rule), then caches them. A list already being pulled is pulled once more
    /// after; with `mark`, a list whose pull started after it isn't pulled again (opening a stop pulls once).
    func refresh(listIDs: [UUID], unlessPulledAfter mark: Int? = nil) async {
        guard isAvailable == true, !isSeeded, supabase.isAuthenticated, !supabase.hasPendingAccountDeletion else { return }
        let wanted = Array(Set(listIDs)).filter { id in mark.map { (pullStarts[id] ?? Int.min) <= $0 } ?? true }
        let busy = wanted.filter { pullsRunning[$0] != nil }
        pullsOwed.formUnion(busy)
        let ids = wanted.filter { pullsRunning[$0] == nil }.sorted { lower($0) < lower($1) }
        guard !ids.isEmpty else { return }
        let token = UUID()
        pullCount += 1
        for id in ids {
            pullBuffers[id] = []
            pullsRunning[id] = token
            pullStarts[id] = pullCount
        }
        let lease = supabase.accountLease
        do {
            let fetched = try await fetchAll(ids)
            guard lease == supabase.accountLease else { throw CancellationError() }
            var byList = Dictionary(uniqueKeysWithValues: ids.map { ($0, [String: [String: Any]]()) })
            for row in fetched {
                guard VoteWire.isRow(row), let list = BillWire.uuid(row["list_id"]), byList[list] != nil,
                      let key = VoteWire.key(row) else { continue }
                if BillWire.order(row, over: byList[list]?[key]) != .older { byList[list]?[key] = row }
            }
            for id in ids where pullsRunning[id] == token {
                serverRows[id] = byList[id]
                cachedListIDs.remove(id)
                // What arrived while the pull ran, over it; a row the stamp can't order is applied as it came.
                for change in pullBuffers[id] ?? [] {
                    if change.kind == .delete {
                        guard let deleted = BillWire.lowerID(change.oldRecord["id"]) else { continue }
                        serverRows[id] = serverRows[id]?.filter { BillWire.lowerID($0.value["id"]) != deleted }
                    } else {
                        applyServerRow(change.record, listID: id)
                    }
                }
                writeCache(id)
            }
        } catch {
            // Offline or refused: what's shown stays; the next reconnect, foreground or screen pulls again.
        }
        // A list forgotten meanwhile (`forget`) stays forgotten, and one pulled again since keeps its new pull.
        let mine = ids.filter { pullsRunning[$0] == token }
        for id in mine {
            pullBuffers[id] = nil
            pullsRunning[id] = nil
            recompute(id)
        }
        let again = pullsOwed.intersection(mine)
        pullsOwed.subtract(again)
        if !again.isEmpty, lease == supabase.accountLease { await refresh(listIDs: Array(again)) }
    }

    /// Every vote of `listIDs`, in keyset pages ordered by id.
    private func fetchAll(_ listIDs: [UUID]) async throws -> [[String: Any]] {
        var rows: [[String: Any]] = []
        var cursor: String?
        for _ in 0..<2_000 {
            let reply = try await supabase.billRequest(path: VoteWire.pullPath(listIDs: listIDs, after: cursor), method: "GET")
            guard (200..<300).contains(reply.status),
                  let page = try JSONSerialization.jsonObject(with: reply.data) as? [[String: Any]] else {
                throw SupabaseError.httpError(statusCode: reply.status, message: "votes pull")
            }
            rows += page
            guard page.count >= VoteWire.pageSize, let last = page.last else { return rows }
            guard let next = BillWire.lowerID(last["id"]), next != cursor else {
                throw SupabaseError.decodingFailed("plan_votes paging made no progress")
            }
            cursor = next
        }
        throw SupabaseError.decodingFailed("plan_votes paging exceeded its pages")
    }

    private func cacheURL(_ listID: UUID) -> URL { cacheDirectory.appendingPathComponent("\(lower(listID)).json") }

    /// `{"v":1,"scope","fetchedAt","rows":[row]}`: the server's raw rows, never the unsent votes.
    private func writeCache(_ listID: UUID) {
        guard let rows = serverRows[listID], scope != "guest", !isSeeded else { return }
        let object: [String: Any] = ["v": 1, "scope": scope, "fetchedAt": Int(now().timeIntervalSince1970),
                                     "rows": rows.sorted { $0.key < $1.key }.map(\.value)]
        guard JSONSerialization.isValidJSONObject(object), let data = try? JSONSerialization.data(withJSONObject: object) else { return }
        try? FileManager.default.createDirectory(at: cacheDirectory, withIntermediateDirectories: true)
        try? data.write(to: cacheURL(listID), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// This account's cached rows of a list; another account's file, or another version's, is never read.
    private func loadCache(_ listID: UUID) -> [String: [String: Any]]? {
        guard let data = try? Data(contentsOf: cacheURL(listID)),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              BillWire.int64(object["v"]) == 1, object["scope"] as? String == scope, scope != "guest",
              let rows = object["rows"] as? [[String: Any]] else { return nil }
        var held: [String: [String: Any]] = [:]
        for row in rows where VoteWire.isRow(row) && BillWire.uuid(row["list_id"]) == listID {
            if let key = VoteWire.key(row) { held[key] = row }
        }
        return held
    }

    // MARK: Realtime (§A4.4)

    /// A `plan_votes` change from a trip's channel, into its list's rows by the echo rule (`BillWire.order`:
    /// unless the row held from the server is newer by `updated_at`, whoever wrote it; a row the stamp can't
    /// order is applied and the list pulled). A DELETE carries only `{id}` and removes the row with that id
    /// wherever it's held; an id nobody holds is another trip's clean-up, ignored. Rows of a list that isn't
    /// loaded wait for its pull; rows during a pull are also replayed after it.
    func apply(_ change: RealtimePostgresChange) {
        guard change.table == VoteWire.table else { return }
        if change.kind == .delete {
            guard let id = BillWire.lowerID(change.oldRecord["id"]) else { return }
            for listID in pullBuffers.keys { pullBuffers[listID]?.append(change) }
            let holders = serverRows.compactMap { listID, rows in
                rows.first { BillWire.lowerID($0.value["id"]) == id }.map { (listID, $0.key) }
            }
            for (listID, key) in holders {
                serverRows[listID]?[key] = nil
                recompute(listID)
            }
            return
        }
        guard VoteWire.isRow(change.record), let listID = BillWire.uuid(change.record["list_id"]) else {
            #if DEBUG
            print("SharedVotes: skipped an undecodable \(change.table) row")
            #endif
            return
        }
        if pullBuffers[listID] != nil { pullBuffers[listID]?.append(change) }
        guard serverRows[listID] != nil else { return }
        if applyServerRow(change.record, listID: listID) { requestPull(listID) }
        recompute(listID)
    }

    /// A row from the server into the list's rows by the echo rule (`BillWire.order`): `newer` replaces, `older`
    /// and `same` change nothing; true when the stamp couldn't order it (`tied`, `unordered`): pull the list.
    @discardableResult
    private func applyServerRow(_ row: [String: Any], listID: UUID) -> Bool {
        guard VoteWire.isRow(row), let key = VoteWire.key(row) else { return false }
        var rows = serverRows[listID] ?? [:]
        let order = BillWire.order(row, over: rows[key])
        guard order != .older, order != .same else { return false }
        rows[key] = row
        serverRows[listID] = rows
        return order == .tied || order == .unordered
    }

    // MARK: Outbox file (§A4.5)

    /// `{"v":1,"scope":"<user id>","ops":[…]}`, written atomically after each change.
    private func persistOutbox() {
        guard scope != "guest", !isSeeded else { return }
        let object: [String: Any] = ["v": 1, "scope": scope, "ops": outbox.map(\.json)]
        guard JSONSerialization.isValidJSONObject(object), let data = try? JSONSerialization.data(withJSONObject: object) else { return }
        try? FileManager.default.createDirectory(at: outboxURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: outboxURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// The signed-in account's outbox from disk; another account's, or another version's, is discarded.
    private func loadOutbox() {
        guard let data = try? Data(contentsOf: outboxURL),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              BillWire.int64(object["v"]) == 1, object["scope"] as? String == scope, scope != "guest" else { return }
        outbox = (object["ops"] as? [[String: Any]] ?? []).compactMap(VoteOp.init(json:))
    }

    // MARK: Account lifecycle (§A4.6)

    /// Stops sending (an account transition is starting).
    func suspend() {
        retryTask?.cancel(); retryTask = nil
        flushTask?.cancel()
        for task in tasks.values { task.cancel() }
        tasks = [:]
    }

    /// Sign-out or an account switch: the cache and the outbox go, nothing of the old account stays in memory,
    /// and the next account probes again.
    func resetForAccountTransition() {
        suspend()
        flushTask = nil
        probeTask?.cancel(); probeTask = nil
        isAvailable = nil
        serverRows = [:]; talliesByList = [:]; cachedListIDs = []
        outbox = []; inFlightOpID = nil; failures = 0; pullBuffers = [:]; pullsRunning = [:]; pullsOwed = []
        pullsRequested = []; pullStarts = [:]
        uiTestMe = nil; uiTestRole = nil
        try? FileManager.default.removeItem(at: cacheDirectory)
        try? FileManager.default.removeItem(at: outboxURL)
    }

    /// Lists the user is no longer on, or that left the device's synced set (revocation, leaving, a stop removed,
    /// Stop Sharing's old ids): their votes go from memory, the cache and the outbox. A pull or a send under way
    /// for them brings nothing back.
    func forget(listIDs: [UUID]) {
        let ids = Set(listIDs)
        guard !ids.isEmpty else { return }
        for id in ids {
            serverRows[id] = nil; talliesByList[id] = nil; cachedListIDs.remove(id)
            pullBuffers[id] = nil; pullsRunning[id] = nil; pullStarts[id] = nil
            try? FileManager.default.removeItem(at: cacheURL(id))
        }
        pullsOwed.subtract(ids)
        pullsRequested.subtract(ids)
        let count = outbox.count
        outbox.removeAll { ids.contains($0.listID) }
        if outbox.count != count { persistOutbox() }
    }

    /// The deleted account's cache and outbox, after account deletion (the server deleted its votes by cascade).
    func removeDeletedAccountData(scope deleted: String) {
        guard deleted == scope else { return }
        resetForAccountTransition()
    }

    #if DEBUG
    /// UI tests only (`-clearlist.uiTestSeedVotes`, M9c §A8.2): shows `rows` on their lists with no server. `me` stands
    /// in for the signed-in account and `role` for its role on every list; nothing is probed, pulled, sent, cached or
    /// written to disk, and a tap stays in memory as an unsent vote, which counts at once.
    func seedForUITests(me: String, role: String = "editor", rows: [(itemID: UUID, listID: UUID, userID: String, voted: Bool)]) {
        suspend()
        uiTestMe = me.lowercased()
        uiTestRole = role
        isAvailable = true
        outbox = []
        for (index, row) in rows.enumerated() {
            let raw: [String: Any] = ["id": lower(UUID()), "item_id": lower(row.itemID), "list_id": lower(row.listID),
                                      "user_id": row.userID.lowercased(), "voted": row.voted,
                                      "updated_at": String(format: "2026-11-13T10:00:%02d.000000+00:00", index % 60)]
            if let key = VoteWire.key(raw) { serverRows[row.listID, default: [:]][key] = raw }
        }
        for listID in Set(rows.map(\.listID)) { recompute(listID) }
    }
    #endif

    private func launch(_ work: @escaping @MainActor () async -> Void) {
        let id = UUID()
        tasks[id] = Task { [weak self] in
            await work()
            self?.tasks[id] = nil
        }
    }

    /// Waits until every launched pull, send, retry and probe has finished (tests).
    func settle() async {
        for _ in 0..<1_000 {
            if let task = tasks.values.first {
                await task.value
            } else if let flushTask {
                await flushTask.value
            } else if let retryTask {
                await retryTask.value
                // A retry the sleep called off ends without clearing itself.
                if self.retryTask == retryTask { self.retryTask = nil }
            } else if let probeTask {
                await probeTask.value
            } else {
                return
            }
        }
    }
}
