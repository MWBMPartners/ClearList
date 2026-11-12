//
//  SharedBillsTests.swift
//  ClearlistTests
//
//  Shared-list bills (holiday plan M7, docs/plans/designs/M7-bills.md §7, §8.2): `SharedBills` over a
//  scripted PostgREST (`BillServer`, through `SupabaseManager(transport:session:)`) and temporary
//  directories for the cache and the outbox, with a test clock and sleep (no waiting, no network). The
//  wire rows, the outbox's order, coalescing and refusals, the pull with pending ops on top, realtime
//  apply and echoes, the availability probe gating the engine's bindings, the announcement and the
//  account lifecycle. Android ports these under the same names (`core/data` `SharedBillsTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
private let unit = BillMath.partsPerUnit
/// Sam, another member of the list.
private let samUser = "00000000-0000-4000-8000-00000000005a"

/// PostgREST and the Edge functions as the bill store meets them, in memory: the five bill tables with
/// the server's stamps, the guards that matter to the client (a line's capacity, a closed bill, one place
/// per member, a payer on the bill) and scripted list-notify replies.
@MainActor
final class BillServer {
    struct Request {
        let method: String
        let path: String
        let query: String
        let prefer: String?
        let body: Any?
        let timeout: TimeInterval
    }

    let userID: String
    /// The probe's answer: true has the tables, false is a server without the migration, nil is a 503.
    var hasBills: Bool? = true
    var offline = false
    /// Writes fail with 503 (reads still work).
    var failsWrites = false
    /// list-notify's replies, in order; then 200 `{sent: 1}`.
    var notifyReplies: [(status: Int, body: [String: Any])] = []
    /// Rows by table, then key (`id`, or "<line>:<participant>").
    private(set) var tables: [String: [String: [String: Any]]] = [:]
    private(set) var log: [Request] = []
    private var tick = 0

    init(userID: String) { self.userID = userID }

    var writes: [Request] { log.filter { $0.method != "GET" } }
    func clearLog() { log = [] }
    func rows(_ table: String) -> [[String: Any]] { Array((tables[table] ?? [:]).values) }
    func row(_ table: String, _ key: String) -> [String: Any]? { tables[table]?[key] }

    private func stamp() -> String {
        tick += 1
        return String(format: "2026-11-12T10:%02d:%02d.123456+00:00", tick / 60, tick % 60)
    }

    /// Puts a row on the server as another member's write would (stamped, not logged).
    func put(_ table: String, _ row: [String: Any], by: String = samUser) {
        var row = row
        row["updated_at"] = stamp()
        row["last_modified_by"] = by
        if row["created_at"] == nil { row["created_at"] = stamp() }
        if table != "bill_claims", row["deleted_at"] == nil { row["deleted_at"] = NSNull() }
        if table == "bill_claims" || table == "bill_lines" || table == "bill_participants",
           let bill = row["bill_id"] as? String, let listID = tables["bills"]?[bill]?["list_id"] {
            row["list_id"] = listID
        }
        guard let key = BillTables.key(table: table, row: row) else { return }
        tables[table, default: [:]][key] = row
    }

    func handle(_ request: URLRequest) async throws -> (Data, URLResponse) {
        let url = request.url!
        let method = request.httpMethod ?? "GET"
        let query = url.query ?? ""
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) }
        log.append(Request(method: method, path: url.path, query: query, prefer: request.value(forHTTPHeaderField: "Prefer"),
                           body: body, timeout: request.timeoutInterval))
        if offline { throw URLError(.notConnectedToInternet) }
        if url.path == "/functions/v1/list-notify" {
            guard !notifyReplies.isEmpty else { return reply(200, ["sent": 1]) }
            let next = notifyReplies.removeFirst()
            return reply(next.status, next.body)
        }
        let table = url.path.replacingOccurrences(of: "/rest/v1/", with: "")
        let params = Dictionary(query.split(separator: "&").map { part -> (String, String) in
            let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
            return (pair[0], pair.count > 1 ? pair[1] : "")
        }, uniquingKeysWith: { first, _ in first })
        guard BillTables.names.contains(table) else {
            if table == "clearlist_profiles" { return reply(200, [["display_name": "Me"]]) }
            return reply(method == "GET" ? 200 : 201, [[String: Any]]())
        }
        if method != "GET", failsWrites { return reply(503, ["message": "unavailable"]) }
        switch method {
        case "GET": return get(table, params)
        case "POST": return post(table, params, body)
        case "PATCH": return patch(table, params, body as? [String: Any] ?? [:])
        default: return reply(405, [String: Any]())
        }
    }

    private func get(_ table: String, _ params: [String: String]) -> (Data, URLResponse) {
        if table == "bills", params["id"] == "eq.00000000-0000-0000-0000-000000000000", params["select"] == "id",
           params["limit"] == nil {
            switch hasBills {
            case true?: return reply(200, [[String: Any]]())
            case false?: return reply(404, ["code": "PGRST205", "message": "Could not find the table 'public.bills'"])
            case nil: return reply(503, ["message": "unavailable"])
            }
        }
        if let bill = params["bill_id"]?.dropFirst(3) {
            return reply(200, rows(table).filter { ($0["bill_id"] as? String) == String(bill) })
        }
        let filter = params["list_id"] ?? ""
        let lists: Set<String> = filter.hasPrefix("eq.")
            ? [String(filter.dropFirst(3))]
            : Set(filter.dropFirst(4).dropLast().split(separator: ",").map(String.init))
        let matching = rows(table).filter { row in
            guard let list = row["list_id"] as? String, lists.contains(list) else { return false }
            if params["deleted_at"] == "is.null", row["deleted_at"] is String { return false }
            if params["parts"] == "gt.0", ((row["parts"] as? NSNumber)?.int64Value ?? 0) <= 0 { return false }
            return true
        }
        return reply(200, matching)
    }

    private func post(_ table: String, _ params: [String: String], _ body: Any?) -> (Data, URLResponse) {
        if table == "bill_claims" {
            guard var claim = body as? [String: Any], let lineID = claim["line_id"] as? String,
                  let person = claim["participant_id"] as? String, let line = row("bill_lines", lineID),
                  let billID = line["bill_id"] as? String, let bill = row("bills", billID) else {
                return reply(400, ["code": "23514", "message": "The claim is for another bill"])
            }
            guard bill["status"] as? String == "open" else {
                return reply(403, ["code": "42501", "message": "new row violates row-level security policy"])
            }
            let parts = (claim["parts"] as? NSNumber)?.int64Value ?? 0
            let others = rows("bill_claims").filter { $0["line_id"] as? String == lineID && $0["participant_id"] as? String != person }
                .reduce(Int64(0)) { $0 + (($1["parts"] as? NSNumber)?.int64Value ?? 0) }
            let quantity = (line["quantity"] as? NSNumber)?.int64Value ?? 1
            if parts > 0, others + parts > quantity * unit {
                return reply(400, ["code": "23514", "message": "Someone already claimed the rest of this line"])
            }
            claim["bill_id"] = billID
            claim["list_id"] = bill["list_id"]
            claim["updated_at"] = stamp()
            claim["last_modified_by"] = userID
            tables[table, default: [:]]["\(lineID):\(person)"] = claim
            return reply(201, [[String: Any]]())
        }
        let incoming = (body as? [[String: Any]]) ?? [body as? [String: Any] ?? [:]]
        if table == "bill_participants" {
            for row in incoming {
                guard let user = row["user_id"] as? String, let bill = row["bill_id"] as? String else { continue }
                if rows(table).contains(where: { $0["user_id"] as? String == user && $0["bill_id"] as? String == bill
                                                 && $0["id"] as? String != row["id"] as? String }) {
                    return reply(409, ["code": "23505", "message": "duplicate key value violates unique constraint"])
                }
            }
        }
        for var row in incoming {
            guard let id = row["id"] as? String, tables[table]?[id] == nil else { continue }   // ignore-duplicates
            let now = stamp()
            row["created_at"] = now
            row["updated_at"] = now
            row["last_modified_by"] = userID
            if row["deleted_at"] == nil { row["deleted_at"] = NSNull() }
            switch table {
            case "bills":
                row["created_by"] = userID
                row["payer_participant_id"] = NSNull()   // set once that participant exists
                row["notified_at"] = NSNull()
                row["closed_at"] = NSNull()
            case "bill_participants":
                row["kind"] = row["user_id"] == nil ? "guest" : "member"
                if let user = row["user_id"] as? String { row["name"] = user == userID ? "Me" : user.capitalized }
                fallthrough
            case "bill_lines":
                row["list_id"] = (row["bill_id"] as? String).flatMap { self.row("bills", $0)?["list_id"] } ?? NSNull()
            default:
                row["created_by"] = userID
            }
            tables[table, default: [:]][id] = row
        }
        return reply(201, [[String: Any]]())
    }

    private func patch(_ table: String, _ params: [String: String], _ fields: [String: Any]) -> (Data, URLResponse) {
        guard let id = params["id"]?.dropFirst(3), var row = row(table, String(id)) else { return reply(200, [[String: Any]]()) }
        if table == "bills" {
            let changesContent = !Set(fields.keys).subtracting(["status", "deleted_at"]).isEmpty
            if row["status"] as? String == "closed", fields["status"] == nil, changesContent {
                return reply(400, ["code": "23514", "message": "Reopen the bill to change it"])
            }
            if let payer = fields["payer_participant_id"] as? String,
               self.row("bill_participants", payer)?["bill_id"] as? String != String(id) {
                return reply(400, ["code": "23514", "message": "The payer must be on the bill"])
            }
            if let status = fields["status"] as? String {
                row["closed_at"] = status == "closed" ? stamp() : NSNull()
                row["closed_by"] = status == "closed" ? userID : NSNull()
            }
        }
        for (key, value) in fields { row[key] = value }
        row["updated_at"] = stamp()
        row["last_modified_by"] = userID
        tables[table]?[String(id)] = row
        return reply(200, [row])
    }

    private func reply(_ status: Int, _ json: Any) -> (Data, URLResponse) {
        let data = (try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8)
        return (data, HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil,
                                      headerFields: nil)!)
    }
}

/// The test's clock and sleep: a sleep records its seconds and moves the clock; it says go on only while `retries`.
@MainActor
final class BillClock {
    var now = Date(timeIntervalSince1970: 1_794_480_000)   // 2026-11-12
    var delays: [Double] = []
    var retries = false
}

/// One device: a signed-in manager over the server, and a `SharedBills` on temporary files.
@MainActor
final class BillDevice {
    let server: BillServer
    let manager: SupabaseManager
    let clock: BillClock
    let directory: URL
    private(set) var bills: SharedBills
    var role = "owner"

    init(server: BillServer? = nil, directory: URL? = nil) {
        let server = server ?? BillServer(userID: UUID().uuidString.lowercased())
        self.server = server
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh",
                                      expiresAt: Date().addingTimeInterval(3600), userId: server.userID)
        manager = SupabaseManager(transport: { try await server.handle($0) }, session: session)
        clock = BillClock()
        self.directory = directory ?? FileManager.default.temporaryDirectory.appendingPathComponent("bills-\(UUID().uuidString)")
        bills = SharedBills(supabase: manager, cacheDirectory: self.directory.appendingPathComponent("cache"),
                            outboxURL: self.directory.appendingPathComponent("bill-outbox.json"))
        bills = makeBills()
    }

    var me: String { server.userID }
    var outboxURL: URL { directory.appendingPathComponent("bill-outbox.json") }
    var cacheDirectory: URL { directory.appendingPathComponent("cache") }

    /// A fresh store on the same files: the app launched again.
    func makeBills() -> SharedBills {
        let clock = clock
        let store = SharedBills(supabase: manager, cacheDirectory: cacheDirectory, outboxURL: outboxURL,
                                sleep: { seconds in
                                    clock.delays.append(seconds)
                                    clock.now = clock.now.addingTimeInterval(seconds)
                                    return clock.retries
                                }, now: { clock.now })
        store.listRole = { [weak self] _ in self?.role }
        return store
    }

    func restart() { bills = makeBills() }

    func start() async {
        await bills.probeIfNeeded()
        await bills.settle()
    }

    /// A bill this device creates on `list` and sends: Peroni (3 × £5.50) and Dal £8.95; You, Sam (a member)
    /// and Jo (a guest); You paid.
    @discardableResult
    func createBill(on list: UUID, members: [String] = [samUser], guests: [String] = ["Jo"], merchant: String? = nil,
                    payer: BillPerson? = .me) async throws -> BillSnapshot {
        var draft = BillDraft(currency: "GBP", source: .scan)
        draft.merchant = merchant
        draft.lines = [BillDraft.Line(name: "Peroni", quantity: 3, unitPriceMinor: 550, totalMinor: 1650),
                       BillDraft.Line(name: "Dal", quantity: 1, totalMinor: 895)]
        let people: [BillPerson] = [.me] + members.map { .member(userID: $0) } + guests.map { .guest(name: $0) }
        let bill = try bills.create(draft: draft, listID: list, people: people, payer: payer, mode: .onePaid)
        await bills.settle()
        return bill
    }

    func remove() { try? FileManager.default.removeItem(at: directory) }
}

private func body(_ request: BillServer.Request) -> [String: Any] { request.body as? [String: Any] ?? [:] }
private func bodies(_ request: BillServer.Request) -> [[String: Any]] {
    request.body as? [[String: Any]] ?? [request.body as? [String: Any] ?? [:]]
}
private func summary(_ requests: [BillServer.Request]) -> [String] {
    requests.map { "\($0.method) \($0.path.replacingOccurrences(of: "/rest/v1/", with: ""))" }
}

/// Server-owned columns a client never sends (M7 §7.2).
private let serverOwned: Set<String> = ["created_by", "created_at", "updated_at", "last_modified_by", "closed_at", "closed_by",
                                        "notified_at", "kind", "version"]

@MainActor
@Suite(.serialized) struct SharedBillsTests {
    @Test func insertsSendOnlySetColumnsAndNeverServerOwnedOnes() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list)

        let writes = device.server.writes
        #expect(summary(writes) == ["POST bills", "POST bill_participants", "POST bill_participants", "POST bill_lines",
                                    "POST bill_lines", "PATCH bills", "POST /functions/v1/list-notify"])
        let insert = body(writes[0])
        #expect(Set(insert.keys) == ["id", "list_id", "source", "mode", "currency", "service_minor", "service_split", "tip_minor",
                                     "tip_split", "tax_minor", "tax_split", "discount_minor", "discount_split", "status"],
                "Merchant, date and printed total stay out until they're set; never the payer")
        #expect(insert["id"] as? String == lower(bill.id) && insert["list_id"] as? String == lower(list))
        #expect(insert["source"] as? String == "scan" && insert["status"] as? String == "open")
        #expect(writes[0].prefer == "resolution=ignore-duplicates,return=minimal")
        // People by column group: members {id, bill_id, user_id, position}, guests {id, bill_id, name, position}.
        #expect(bodies(writes[1]).map { Set($0.keys) } == [["id", "bill_id", "user_id", "position"],
                                                           ["id", "bill_id", "user_id", "position"]])
        #expect(bodies(writes[1]).compactMap { $0["user_id"] as? String } == [device.me, samUser])
        #expect(bodies(writes[2]).map { Set($0.keys) } == [["id", "bill_id", "name", "position"]])
        #expect(bodies(writes[3]).map { Set($0.keys) } == [["id", "bill_id", "name", "quantity", "total_minor", "position",
                                                            "unit_price_minor"]])
        #expect(bodies(writes[4]).map { Set($0.keys) } == [["id", "bill_id", "name", "quantity", "total_minor", "position"]])
        #expect(writes[1...4].allSatisfy { $0.prefer == "resolution=ignore-duplicates,return=minimal" })
        // The payer goes after its participant, alone.
        #expect(writes[5].query == "id=eq.\(lower(bill.id))")
        #expect(Set(body(writes[5]).keys) == ["payer_participant_id"])
        for request in writes where request.path.hasPrefix("/rest/v1/") {
            for row in bodies(request) {
                #expect(serverOwned.isDisjoint(with: row.keys), "\(request.path) sent a server-owned column")
                if request.path != "/rest/v1/bills" { #expect(row["list_id"] == nil, "Children never send list_id") }
                for value in row.values { if let text = value as? String, UUID(uuidString: text) != nil { #expect(text == text.lowercased()) } }
            }
        }
        // The server's rows are what the device shows.
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.participants.map(\.kind) == [.member(userID: device.me), .member(userID: samUser), .guest])
        #expect(shown.payer?.userID == device.me && shown.createdBy == device.me)
        #expect(device.bills.outbox.isEmpty)

        // Set optional columns are sent.
        device.server.clearLog()
        var draft = BillDraft(currency: "EUR")
        draft.merchant = "Dishoom"
        draft.billDate = "2026-11-07"
        draft.receiptTotalMinor = 11070
        draft.lines = [BillDraft.Line(name: "Chai", totalMinor: 400)]
        _ = try device.bills.create(draft: draft, listID: list, people: [.me], payer: nil, mode: .payAtTable)
        await device.bills.settle()
        let second = body(device.server.writes[0])
        #expect(second["merchant"] as? String == "Dishoom" && second["bill_date"] as? String == "2026-11-07")
        #expect((second["receipt_total_minor"] as? NSNumber)?.int64Value == 11070 && second["mode"] as? String == "pay_at_table")
        #expect(!summary(device.server.writes).contains("PATCH bills"), "No payer, no payer PATCH")
    }

    @Test func editsPatchChangedFieldsAndClearWithNull() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list, merchant: "Dishoom")
        device.server.clearLog()

        var edited = try #require(device.bills.bill(id: bill.id))
        edited.merchant = nil
        edited.service = BillMath.Extra(amountMinor: 413, split: .proRata)
        try device.bills.update(bill: edited)
        await device.bills.settle()
        let patch = try #require(device.server.writes.first)
        #expect(patch.method == "PATCH" && patch.path == "/rest/v1/bills" && patch.query == "id=eq.\(lower(bill.id))")
        #expect(patch.prefer == "return=representation")
        #expect(Set(body(patch).keys) == ["merchant", "service_minor", "service_split"], "Only what changed, an extra with its split")
        #expect(body(patch)["merchant"] is NSNull, "Clearing a field sends an explicit null")
        #expect(device.server.row("bills", lower(bill.id))?["merchant"] is NSNull)

        device.server.clearLog()
        var peroni = try #require(device.bills.bill(id: bill.id)?.lines.first { $0.name == "Peroni" })
        peroni.unitPriceMinor = nil
        peroni.totalMinor = 1500
        try device.bills.updateLine(peroni, bill: bill.id)
        try device.bills.removeLine(try #require(device.bills.bill(id: bill.id)?.lines.first { $0.name == "Dal" }).id, bill: bill.id)
        try device.bills.close(bill: bill.id)
        await device.bills.settle()
        let writes = device.server.writes
        #expect(summary(writes) == ["PATCH bill_lines", "PATCH bill_lines", "PATCH bills"])
        #expect(Set(body(writes[0]).keys) == ["unit_price_minor", "total_minor"] && body(writes[0])["unit_price_minor"] is NSNull)
        let tombstone = try #require(body(writes[1])["deleted_at"] as? String)
        #expect(tombstone.range(of: #"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$"#, options: .regularExpression) != nil,
                "A tombstone is a whole-second UTC Z timestamp")
        #expect(Set(body(writes[1]).keys) == ["deleted_at"])
        #expect(body(writes[2]) as NSDictionary == ["status": "closed"])
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.lines.map(\.name) == ["Peroni"] && !shown.isOpen && shown.closedBy == device.me)
    }

    @Test func claimsUpsertOnLineAndParticipant() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        let peroni = bill.lines[0].id
        device.server.clearLog()

        try device.bills.setClaim(parts: unit, line: peroni, participant: me, bill: bill.id)
        await device.bills.settle()
        try device.bills.setClaim(parts: 2 * unit, line: peroni, participant: me, bill: bill.id)
        await device.bills.settle()
        let claims = device.server.writes
        #expect(claims.count == 2 && claims.allSatisfy {
            $0.method == "POST" && $0.path == "/rest/v1/bill_claims" && $0.query == "on_conflict=line_id,participant_id"
                && $0.prefer == "resolution=merge-duplicates,return=minimal"
        })
        #expect(Set(body(claims[1]).keys) == ["line_id", "participant_id", "parts"], "Never bill_id or list_id on a claim")
        #expect(device.server.rows("bill_claims").count == 1, "One row per line and participant: the value is absolute")
        #expect((device.server.rows("bill_claims")[0]["parts"] as? NSNumber)?.int64Value == 2 * unit)

        // An unclaim is an update to 0 (realtime sees it), and the claim disappears.
        try device.bills.setClaim(parts: 0, line: peroni, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect((device.server.rows("bill_claims")[0]["parts"] as? NSNumber)?.int64Value == 0)
        #expect(device.bills.bill(id: bill.id)?.claims.isEmpty == true)

        // An editor who isn't a manager claims only for themselves.
        let other = UUID()
        device.server.put("bills", ["id": lower(other), "list_id": lower(bill.listID!), "created_by": samUser, "status": "open",
                                    "currency": "GBP", "source": "manual", "mode": "one_paid"])
        let line = UUID(), mine = UUID(), samsPlace = UUID()
        device.server.put("bill_lines", ["id": lower(line), "bill_id": lower(other), "name": "Naan", "quantity": 2, "total_minor": 600])
        device.server.put("bill_participants", ["id": lower(mine), "bill_id": lower(other), "user_id": device.me, "kind": "member"])
        device.server.put("bill_participants", ["id": lower(samsPlace), "bill_id": lower(other), "user_id": samUser, "kind": "member"])
        device.role = "editor"
        await device.bills.refresh(listIDs: [bill.listID!])
        let samsBill = try #require(device.bills.bill(id: other))
        #expect(!device.bills.canManage(samsBill) && device.bills.canClaim(for: mine, in: samsBill))
        #expect(throws: BillStoreError.forbidden) { try device.bills.setClaim(parts: unit, line: line, participant: samsPlace, bill: other) }
        #expect(throws: BillStoreError.forbidden) { try device.bills.close(bill: other) }
        try device.bills.setClaim(parts: unit, line: line, participant: mine, bill: other)
        #expect(device.bills.bill(id: other)?.parts(of: mine, line: line) == unit, "Shown at once, before the upload")
    }

    @Test func outboxCoalescesAndKeepsOrder() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        device.server.offline = true
        let list = UUID()
        let bill = try await device.createBill(on: list, members: [], guests: ["Jo"])
        let me = try #require(device.bills.myParticipantID(in: bill))
        let jo = try #require(bill.participants.first { $0.isGuest }).id
        let peroni = bill.lines[0].id, dal = bill.lines[1].id

        // Rapid taps send one request, in the first tap's place.
        for parts in [unit, 2 * unit, 3 * unit] { try device.bills.setClaim(parts: parts, line: peroni, participant: me, bill: bill.id) }
        try device.bills.setClaim(parts: unit, line: dal, participant: jo, bill: bill.id)
        try device.bills.setClaim(parts: 0, line: peroni, participant: me, bill: bill.id)
        // A new line edited before it's sent goes as one insert; two edits of the bill as one PATCH.
        let naan = try device.bills.addLine(BillDraft.Line(name: "Naan", totalMinor: 300), bill: bill.id)
        var line = try #require(device.bills.bill(id: bill.id)?.line(naan))
        line.totalMinor = 350
        try device.bills.updateLine(line, bill: bill.id)
        var edited = try #require(device.bills.bill(id: bill.id))
        edited.merchant = "Dishoom"
        try device.bills.update(bill: edited)
        edited.tip = BillMath.Extra(amountMinor: 200, split: .equal)
        try device.bills.update(bill: edited)
        await device.bills.settle()

        let ops = device.bills.outbox
        #expect(ops.map { "\($0.kind.rawValue) \($0.table)" } == [
            "insert bills", "insertMany bill_participants", "insertMany bill_lines", "patch bills",
            "claim bill_claims", "claim bill_claims", "insertMany bill_lines", "patch bills",
        ])
        #expect(ops[4].rowID == "\(lower(peroni)):\(lower(me))" && (ops[4].body as? [String: Any])?["parts"] as? Int64 == 0,
                "The last tap wins, in the first one's place")
        #expect((ops[6].rows.first?["total_minor"] as? Int64) == 350, "An unsent insert takes the later edit")
        #expect(Set((ops[7].body as? [String: Any] ?? [:]).keys) == ["merchant", "tip_minor", "tip_split"])
        // What's shown already has all of it.
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.merchant == "Dishoom" && shown.line(naan)?.totalMinor == 350 && shown.parts(of: jo, line: dal) == unit)
        #expect(shown.parts(of: me, line: peroni) == 0)

        // Online, they're sent in order, one at a time.
        device.server.offline = false
        device.server.clearLog()
        await device.bills.flush()
        await device.bills.settle()
        #expect(summary(device.server.writes) == ["POST bills", "POST bill_participants", "POST bill_participants",
                                                  "POST bill_lines", "POST bill_lines", "PATCH bills", "POST bill_claims",
                                                  "POST bill_claims", "POST bill_lines", "PATCH bills"])
        #expect(device.bills.outbox.isEmpty)
        #expect(device.server.row("bills", lower(bill.id))?["merchant"] as? String == "Dishoom")
        #expect(device.clock.delays.first == 1, "The offline attempt backed off for a second")
    }

    @Test func offlineClaimsSurviveARestartAndReplayInOrder() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        await device.bills.refresh(listIDs: [bill.listID!])   // cached for offline viewing
        device.server.offline = true
        try device.bills.setClaim(parts: 2 * unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        try device.bills.setClaim(parts: unit, line: bill.lines[1].id, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(FileManager.default.fileExists(atPath: device.outboxURL.path))

        // The app is killed and launched again, still offline: the claims show from the cache and the outbox.
        device.restart()
        #expect(device.bills.outbox.map(\.kind) == [.claim, .claim])
        device.bills.open(listID: bill.listID!)
        await device.bills.settle()
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.parts(of: me, line: bill.lines[0].id) == 2 * unit && shown.parts(of: me, line: bill.lines[1].id) == unit)

        device.server.offline = false
        device.server.clearLog()
        await device.start()
        await device.bills.flush()
        await device.bills.settle()
        let claims = device.server.writes.filter { $0.path == "/rest/v1/bill_claims" }
        #expect(claims.map { body($0)["line_id"] as? String } == [lower(bill.lines[0].id), lower(bill.lines[1].id)])
        #expect(device.bills.outbox.isEmpty && device.server.rows("bill_claims").count == 2)
    }

    @Test func refreshReappliesPendingOps() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list)
        let me = try #require(device.bills.myParticipantID(in: bill))
        let sam = try #require(bill.participants.first { $0.userID == samUser }).id

        // My claim waits (writes fail) while Sam claims Dal and renames the bill on the server.
        device.server.failsWrites = true
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        await device.bills.settle()
        device.server.put("bill_claims", ["line_id": lower(bill.lines[1].id), "participant_id": lower(sam), "bill_id": lower(bill.id),
                                          "parts": unit])
        var row = try #require(device.server.row("bills", lower(bill.id)))
        row["merchant"] = "Dishoom"
        device.server.put("bills", row)

        await device.bills.refresh(listIDs: [list])
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.merchant == "Dishoom" && shown.parts(of: sam, line: bill.lines[1].id) == unit, "The server's rows replace the copy")
        #expect(shown.parts(of: me, line: bill.lines[0].id) == unit, "A refresh never undoes a claim waiting to upload")
        #expect(device.bills.outbox.count == 1)
    }

    @Test func aStaleCopyReconcilesWithTheServer() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list)
        let other = try await device.createBill(on: list, merchant: "Gone")
        // Meanwhile (no realtime): a manager removed a line and deleted the other bill, and Sam left.
        var dal = try #require(device.server.row("bill_lines", lower(bill.lines[1].id)))
        dal["deleted_at"] = "2026-11-12T10:00:00Z"
        device.server.put("bill_lines", dal)
        var gone = try #require(device.server.row("bills", lower(other.id)))
        gone["deleted_at"] = "2026-11-12T10:00:00Z"
        device.server.put("bills", gone)
        let samsPlace = try #require(bill.participants.first { $0.userID == samUser }).id
        var sam = try #require(device.server.row("bill_participants", lower(samsPlace)))
        sam["deleted_at"] = "2026-11-12T10:00:00Z"
        device.server.put("bill_participants", sam)

        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.bills(listID: list).map(\.id) == [bill.id])
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.lines.map(\.name) == ["Peroni"] && shown.participant(samsPlace) == nil)
    }

    @Test func aClosedBillRefusesEdits() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        try device.bills.close(bill: bill.id)
        await device.bills.settle()
        device.server.clearLog()

        #expect(throws: BillStoreError.closed) { try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id) }
        #expect(throws: BillStoreError.closed) { try device.bills.addLine(BillDraft.Line(name: "Chai", totalMinor: 300), bill: bill.id) }
        #expect(throws: BillStoreError.closed) { try device.bills.addParticipant(.guest(name: "Al"), bill: bill.id) }
        var edited = try #require(device.bills.bill(id: bill.id))
        edited.merchant = "Later"
        #expect(throws: BillStoreError.closed) { try device.bills.update(bill: edited) }
        #expect(!device.bills.canClaim(for: me, in: edited))
        #expect(device.server.writes.isEmpty, "Nothing was queued")

        try device.bills.reopen(bill: bill.id)
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(summary(device.server.writes) == ["PATCH bills", "POST bill_claims"])
        #expect(device.server.row("bills", lower(bill.id))?["status"] as? String == "open")
    }

    @Test func aRefusedClaimIsDroppedRefreshedAndExplained() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        let sam = try #require(bill.participants.first { $0.userID == samUser }).id
        let dal = bill.lines[1].id

        // Sam took the Dal a moment ago; this device hasn't heard yet.
        device.server.put("bill_claims", ["line_id": lower(dal), "participant_id": lower(sam), "bill_id": lower(bill.id), "parts": unit])
        try device.bills.setClaim(parts: unit, line: dal, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(device.bills.outbox.isEmpty, "A 23514 is dropped, not retried")
        #expect(device.bills.lastError?.message == "Someone already claimed the rest of Dal.")
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.parts(of: sam, line: dal) == unit && shown.parts(of: me, line: dal) == 0, "Pulled again: the server's claims")

        // Another manager closed the bill; this device's claim meets RLS.
        var row = try #require(device.server.row("bills", lower(bill.id)))
        row["status"] = "closed"
        device.server.put("bills", row)
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "This bill is closed.")
        #expect(device.bills.bill(id: bill.id)?.isOpen == false)
    }

    @Test func aDuplicateMemberIsRemapped() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID(), members: [])
        // Sam was added from another phone; this one hasn't heard and adds Sam again, then claims for them.
        let serverSam = UUID()
        device.server.put("bill_participants", ["id": lower(serverSam), "bill_id": lower(bill.id), "user_id": samUser, "kind": "member",
                                                "position": 5])
        device.server.failsWrites = true
        let localSam = try device.bills.addParticipant(.member(userID: samUser), bill: bill.id)
        try device.bills.setClaim(parts: unit, line: bill.lines[1].id, participant: localSam, bill: bill.id)
        await device.bills.settle()
        device.server.failsWrites = false
        await device.bills.flush()
        await device.bills.settle()

        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil)
        let claim = try #require(device.server.rows("bill_claims").first)
        #expect(claim["participant_id"] as? String == lower(serverSam), "The claim went to the server's place for Sam")
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.participants.filter { $0.userID == samUser }.map(\.id) == [serverSam])
        #expect(shown.parts(of: serverSam, line: bill.lines[1].id) == unit)
    }

    @Test func realtimeRowsApplyPerTableAndEchoesAreIgnored() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list)
        let sam = try #require(bill.participants.first { $0.userID == samUser }).id
        let peroni = bill.lines[0].id
        func change(_ kind: RealtimePostgresChange.Kind, _ table: String, _ record: [String: Any], old: [String: Any] = [:]) {
            device.bills.apply(RealtimePostgresChange(kind: kind, table: table, record: record, oldRecord: old))
        }
        let l = lower(list), b = lower(bill.id)

        // Sam's claim arrives as one bill_claims change; then they take one back.
        change(.insert, "bill_claims", ["line_id": lower(peroni), "participant_id": lower(sam), "bill_id": b, "list_id": l,
                                        "parts": 2 * unit, "last_modified_by": samUser])
        #expect(device.bills.bill(id: bill.id)?.parts(of: sam, line: peroni) == 2 * unit)
        change(.update, "bill_claims", ["line_id": lower(peroni), "participant_id": lower(sam), "bill_id": b, "list_id": l,
                                        "parts": 0, "last_modified_by": samUser])
        #expect(device.bills.bill(id: bill.id)?.claims.isEmpty == true, "A claim of 0 removes it")

        // A new line, a renamed bill, a guest, a settlement; a line's tombstone.
        let chai = UUID(), al = UUID(), settlement = UUID()
        change(.insert, "bill_lines", ["id": lower(chai), "bill_id": b, "list_id": l, "name": "Chai", "quantity": 2, "total_minor": 600,
                                       "position": 3, "last_modified_by": samUser])
        var row = try #require(device.server.row("bills", b))
        row["merchant"] = "Dishoom"
        row["last_modified_by"] = samUser
        change(.update, "bills", row)
        change(.insert, "bill_participants", ["id": lower(al), "bill_id": b, "list_id": l, "kind": "guest", "name": "Al", "position": 4,
                                              "last_modified_by": samUser])
        change(.insert, "bill_settlements", ["id": lower(settlement), "list_id": l, "bill_id": b, "from_user_id": samUser,
                                             "to_user_id": device.me, "amount_minor": 1200, "currency": "GBP", "last_modified_by": samUser])
        var shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.merchant == "Dishoom" && shown.line(chai)?.name == "Chai" && shown.participant(al)?.kind == .guest)
        #expect(device.bills.settlements(listID: list).map(\.from) == [.member(userID: samUser)])
        change(.update, "bill_lines", ["id": lower(chai), "bill_id": b, "list_id": l, "name": "Chai", "quantity": 2, "total_minor": 600,
                                       "deleted_at": "2026-11-12T10:00:00Z", "last_modified_by": samUser])
        #expect(device.bills.bill(id: bill.id)?.line(chai) == nil, "A tombstone removes the row")

        // This account's echo of a row it has is ignored: what it shows is as new.
        try device.bills.setClaim(parts: unit, line: peroni, participant: try #require(device.bills.myParticipantID(in: bill)),
                                  bill: bill.id)
        await device.bills.settle()
        var stale = try #require(device.server.row("bills", b))
        stale["merchant"] = "Old name"
        stale["last_modified_by"] = device.me
        change(.update, "bills", stale)
        shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.merchant == "Dishoom", "An echo never overwrites")

        // A hard delete (account deletion's cascade) carries only the key; an undecodable row is skipped.
        change(.delete, "bill_participants", [:], old: ["id": lower(al)])
        change(.insert, "bill_lines", ["id": "not-a-uuid", "name": "Broken"])
        #expect(device.bills.bill(id: bill.id)?.participant(al) == nil)
        #expect(device.bills.bill(id: bill.id)?.lines.count == 2)
    }

    @Test func bindingsWaitForAvailability() async throws {
        // The probe is an index lookup that matches nothing, never a scan (review S2), and its answers (M7 §7.1).
        #expect(BillWire.probePath == "/rest/v1/bills?select=id&id=eq.00000000-0000-0000-0000-000000000000")
        #expect(BillWire.availability(status: 200, data: Data("[]".utf8)) == true)
        #expect(BillWire.availability(status: 404, data: Data(#"{"code":"PGRST205"}"#.utf8)) == false)
        #expect(BillWire.availability(status: 400, data: Data(#"{"code":"42P01"}"#.utf8)) == false)
        #expect(BillWire.availability(status: 404, data: Data(#"{"code":"PGRST116"}"#.utf8)) == nil)
        #expect(BillWire.availability(status: 503, data: Data()) == nil)
        // A trip's one channel carries its stops' bills.
        let root = UUID(), stop = UUID()
        let tree = BillWire.bindings(listIDs: [stop, root, root])
        #expect(tree.map(\.table) == BillTables.names && tree.allSatisfy { $0.event == "*" })
        #expect(tree[0].filter == "list_id=in.(\([lower(root), lower(stop)].sorted().joined(separator: ",")))")
        #expect(BillWire.bindings(listIDs: [root]).map(\.filter) == Array(repeating: "list_id=eq.\(lower(root))", count: 5))

        // The engine joins the bill bindings only once the probe says the server has bills.
        let device = BillDevice()
        defer { device.remove(); TreeDevice.removeDefaults(scope: device.me) }
        device.server.hasBills = nil
        let realtime = RealtimeClient()
        let engine = SharedListSyncEngine(supabase: device.manager, realtime: realtime, connectsRealtime: false, bills: device.bills)
        let container = try ModelContainer(for: ClearList.self, ListItem.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let list = ClearList(name: "Dinner")
        list.isSharedRemotely = true
        list.sharedAccountScope = device.me
        list.shareRole = "owner"
        list.shareOwnerId = device.me
        context.insert(list)
        try context.save()
        engine.configure(context: context)
        await engine.settle()
        engine.subscribe(to: list)
        await engine.settle()
        #expect(device.bills.isAvailable == nil)
        #expect(engine.boundBindings(list.id)?.contains { $0.table.hasPrefix("bill") } == false)
        #expect(!device.bills.canCreate(listID: list.id), "No Scan Bill until the server is known to have bills")

        device.server.hasBills = true
        await device.bills.probeIfNeeded()
        await engine.settle()
        await device.bills.settle()
        let bound = try #require(engine.boundBindings(list.id))
        #expect(bound.filter { $0.table.hasPrefix("bill") } == BillWire.bindings(listIDs: [list.id]))
        #expect(device.bills.canCreate(listID: list.id))

        // A row on the channel reaches the bills (the list was pulled once the bindings joined).
        let billID = UUID()
        realtime.channel(topic: "realtime:coop:\(lower(list.id))").onPostgresChange?(RealtimePostgresChange(
            kind: .insert, table: "bills", record: ["id": lower(billID), "list_id": lower(list.id), "created_by": samUser, "currency": "GBP",
                                                    "status": "open", "source": "scan", "mode": "one_paid", "last_modified_by": samUser],
            oldRecord: [:]))
        #expect(device.bills.bills(listID: list.id).map(\.id) == [billID])
        engine.unsubscribe(from: list.id)

        // A server without the migration: no bindings, no shared bills.
        let old = BillDevice()
        defer { old.remove() }
        old.server.hasBills = false
        await old.bills.probeIfNeeded()
        #expect(old.bills.isAvailable == false && !old.bills.canCreate(listID: list.id))
        #expect(throws: BillStoreError.unavailable) {
            try old.bills.create(draft: BillDraft(), listID: list.id, people: [], payer: nil, mode: .onePaid)
        }
    }

    @Test func notifyRunsAfterTheInsertsAndRetriesOnce() async throws {
        // Who announces what (M7 §4.3): this account's open bill, not yet announced, with a line and another member.
        var bill = BillSnapshot(id: UUID())
        bill.createdBy = "me"
        bill.lines = [BillSnapshot.Line(id: UUID(), name: "Dal", quantity: 1, totalMinor: 895, position: 0)]
        bill.participants = [BillSnapshot.Participant(id: UUID(), kind: .member(userID: "me"), position: 0),
                             BillSnapshot.Participant(id: UUID(), kind: .guest, name: "Jo", position: 1)]
        #expect(!SharedBills.needsAnnouncement(bill, me: "me"), "Guests never hear it")
        bill.participants.append(BillSnapshot.Participant(id: UUID(), kind: .member(userID: samUser), position: 2))
        #expect(SharedBills.needsAnnouncement(bill, me: "ME"))
        #expect(!SharedBills.needsAnnouncement(bill, me: samUser), "Only its creator announces it")
        var closed = bill; closed.status = .closed
        var announced = bill; announced.notifiedAt = Date()
        var empty = bill; empty.lines = []
        #expect(![closed, announced, empty].contains { SharedBills.needsAnnouncement($0, me: "me") })

        // After the inserts; a 429 waits its retryAfter (at most 120 s) once.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        device.clock.retries = true
        device.server.notifyReplies = [(429, ["error": "Too soon", "retryAfter": 300]), (200, ["sent": 1])]
        let list = UUID()
        let created = try await device.createBill(on: list)
        await device.bills.settle()
        let writes = summary(device.server.writes)
        #expect(writes == ["POST bills", "POST bill_participants", "POST bill_participants", "POST bill_lines", "POST bill_lines",
                           "PATCH bills", "POST /functions/v1/list-notify", "POST /functions/v1/list-notify"])
        let notify = try #require(device.server.writes.last)
        #expect(body(notify) as NSDictionary == ["listId": lower(list), "kind": "bill", "billId": lower(created.id)])
        #expect(notify.timeout == 20)
        #expect(device.clock.delays.contains(120), "retryAfter is capped at 120 s")
        #expect(device.bills.outbox.isEmpty)

        // Twice too soon: dropped silently; so is a 403 or 503. A personal-only or guest-only bill never asks.
        device.server.clearLog()
        device.server.notifyReplies = [(429, ["retryAfter": 5]), (429, ["retryAfter": 5])]
        try await device.createBill(on: list)
        await device.bills.settle()
        #expect(device.server.writes.filter { $0.path.hasSuffix("list-notify") }.count == 2)
        device.server.clearLog()
        device.server.notifyReplies = [(503, ["error": "push_unconfigured"])]
        try await device.createBill(on: list)
        try await device.createBill(on: list, members: [])
        await device.bills.settle()
        #expect(device.server.writes.filter { $0.path.hasSuffix("list-notify") }.count == 1)
        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil)

        // A member added later announces a bill that had nobody to tell.
        device.server.clearLog()
        let quiet = try await device.createBill(on: list, members: [])
        try device.bills.addParticipant(.member(userID: samUser), bill: quiet.id)
        await device.bills.settle()
        #expect(summary(device.server.writes).suffix(2) == ["POST bill_participants", "POST /functions/v1/list-notify"])
    }

    @Test func signOutClearsCacheAndOutbox() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        try await device.createBill(on: list)
        await device.bills.refresh(listIDs: [list])
        device.server.offline = true
        let bill = try #require(device.bills.bills(listID: list).first)
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: try #require(device.bills.myParticipantID(in: bill)),
                                  bill: bill.id)
        await device.bills.settle()
        let cache = device.cacheDirectory.appendingPathComponent("\(lower(list)).json")
        #expect(FileManager.default.fileExists(atPath: cache.path) && FileManager.default.fileExists(atPath: device.outboxURL.path))

        // Another account's deletion leaves them; this account's removes them.
        device.bills.removeDeletedAccountData(scope: "someone-else")
        #expect(!device.bills.outbox.isEmpty)
        device.bills.resetForAccountTransition()
        #expect(!FileManager.default.fileExists(atPath: cache.path) && !FileManager.default.fileExists(atPath: device.outboxURL.path))
        #expect(device.bills.outbox.isEmpty && device.bills.bills(listID: list).isEmpty && device.bills.isAvailable == nil)

        // An outbox written for another account is never loaded.
        let object: [String: Any] = ["v": 1, "scope": "someone-else", "ops": [BillOp(kind: .notify, table: "bills", rowID: "x",
                                                                                    listID: list, billID: UUID(), body: [String: Any]()).json]]
        try FileManager.default.createDirectory(at: device.directory, withIntermediateDirectories: true)
        try JSONSerialization.data(withJSONObject: object).write(to: device.outboxURL)
        device.restart()
        #expect(device.bills.outbox.isEmpty)
    }

    @Test func offlineCacheRoundTrips() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list, merchant: "Dishoom")
        await device.bills.refresh(listIDs: [list])

        let data = try Data(contentsOf: device.cacheDirectory.appendingPathComponent("\(lower(list)).json"))
        let object = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        #expect(object["v"] as? Int == 1 && object["scope"] as? String == device.me && object["fetchedAt"] is NSNumber)
        let rows = try #require(object["rows"] as? [String: Any])
        #expect(Set(rows.keys) == Set(BillTables.names))
        #expect((rows["bill_lines"] as? [[String: Any]])?.count == 2, "The raw server rows")

        // Launched again offline: the bill opens from the cache.
        device.server.offline = true
        device.restart()
        #expect(device.bills.bill(id: bill.id) == nil)
        device.bills.open(listID: list)
        await device.bills.settle()
        let cached = try #require(device.bills.bill(id: bill.id))
        #expect(cached.merchant == "Dishoom" && cached.lines.map(\.name) == ["Peroni", "Dal"] && cached.participants.count == 3)
        #expect(cached == device.bills.bills(listID: list).first)
    }

    @Test func settlementsAreStoredWithoutUI() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list)
        device.server.clearLog()
        let id = try device.bills.addSettlement(from: .member(userID: samUser), to: .me, amountMinor: 1200, currency: "GBP",
                                                listID: list, billID: bill.id)
        let settledAt = Date(timeIntervalSince1970: 1_794_480_000)
        try device.bills.setSettled(id, at: settledAt, listID: list)
        await device.bills.settle()
        #expect(summary(device.server.writes) == ["POST bill_settlements", "PATCH bill_settlements"])
        let insert = body(device.server.writes[0])
        #expect(Set(insert.keys) == ["id", "list_id", "bill_id", "from_user_id", "to_user_id", "amount_minor", "currency"])
        #expect(body(device.server.writes[1]) as NSDictionary == ["settled_at": SupabaseTimestamp.string(from: settledAt)])
        let settlement = try #require(device.bills.settlements(listID: list).first)
        #expect(settlement.from == .member(userID: samUser) && settlement.to == .member(userID: device.me) && settlement.settledAt != nil)
    }
}
