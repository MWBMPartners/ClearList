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
/// the server's stamps, the guards that matter to the client, as `20261107160000_bills.sql` has them (a
/// line's capacity and a removed line for claims; a closed bill changes only in a write that reopens it,
/// and a delete of one changes nothing else; a closed or deleted bill's rows match no update; a quantity
/// below its claims; one place per member; a payer on the bill; a returning place's claims trimmed to
/// what's left), `return=representation`, and scripted list-notify replies.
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
    /// Whether the lists a test puts on the device are also on the server, with this device a member (RLS hides
    /// them from someone who was removed).
    var listsVisible = true
    var offline = false
    /// Writes fail with 503 (reads still work).
    var failsWrites = false
    /// list-notify's replies, in order; then 200 `{sent: 1}`.
    var notifyReplies: [(status: Int, body: [String: Any])] = []
    /// Answers a request before the server does (nil: the server answers, `respond`): a test's own
    /// refusal, a reply that's lost after the write landed, an account switch mid-request, a slow reply.
    var intercept: (@MainActor (URLRequest) async throws -> (Data, URLResponse)?)?
    // M8 (`SharedBillsBalancesTests.swift` answers for 20261107170000).
    /// The balances probe's answer: true has `20261107170000` (its settlement guard and update policy, the
    /// templates, the RPCs, the payment handles), false is a server without it (M7's tests run on one), nil a 503.
    var hasBalances: Bool? = false
    /// The caller's role on every list (the M8 update policies read it).
    var role = "owner"
    /// The guards' clock: `settled_at`, `created_at` and `confirmed_at` of payments, the 5-minute window, due dates.
    var clock = Date(timeIntervalSince1970: 1_794_480_000)
    /// Accounts that can't confirm (being deleted): a payment to them counts at once.
    var inactiveUsers: Set<String> = []
    /// M8 RPCs this server doesn't have (404 PGRST202).
    var missingRPCs: Set<String> = []
    /// Replies by path (an RPC, a function), in order, before the server's own.
    var scripted: [String: [(status: Int, body: Any)]] = [:]
    // M9d (`SharedBillsExtrasTests.swift`).
    /// The extras probe's answer: true has `20261107200000_bill_extras` (`bills.receipt_id` and its one-live-split
    /// index and pin, `bill_claims.had_none` and its trigger), false is a server without it (M7's and M8's tests run
    /// on one: 42703 to the probe, PGRST204 to a body naming the columns), nil a 503.
    var hasExtras: Bool? = false
    /// `clearlist_payment_links`' rows, and the caller's own profile handles.
    var paymentLinkRows: [[String: Any]] = []
    var profile: [String: Any] = ["pay_monzo": NSNull(), "pay_paypal": NSNull(), "pay_revolut": NSNull()]
    /// Rows by table, then key (`id`, or "<line>:<participant>").
    var tables: [String: [String: [String: Any]]] = [:]
    private(set) var log: [Request] = []
    private var tick = 0

    init(userID: String) { self.userID = userID }

    var writes: [Request] { log.filter { $0.method != "GET" } }
    func clearLog() { log = [] }
    func rows(_ table: String) -> [[String: Any]] { Array((tables[table] ?? [:]).values) }
    func row(_ table: String, _ key: String) -> [String: Any]? { tables[table]?[key] }

    /// The next server stamp (`updated_at`, microseconds), later than every one before it.
    func stamp() -> String {
        tick += 1
        return String(format: "2026-11-12T%02d:%02d:%02d.123456+00:00", 10 + tick / 3600, tick / 60 % 60, tick % 60)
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
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) }
        log.append(Request(method: request.httpMethod ?? "GET", path: url.path, query: url.query ?? "",
                           prefer: request.value(forHTTPHeaderField: "Prefer"), body: body, timeout: request.timeoutInterval))
        if offline { throw URLError(.notConnectedToInternet) }
        if let intercept, let answer = try await intercept(request) { return answer }
        return respond(request)
    }

    /// What the server answers (and does), without logging: an intercept that lets the write land calls it.
    func respond(_ request: URLRequest) -> (Data, URLResponse) {
        let url = request.url!
        let method = request.httpMethod ?? "GET"
        let query = url.query ?? ""
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) }
        let representation = request.value(forHTTPHeaderField: "Prefer")?.contains("return=representation") == true
        if url.path == "/functions/v1/list-notify" {
            guard !notifyReplies.isEmpty else { return reply(200, ["sent": 1]) }
            let next = notifyReplies.removeFirst()
            return reply(next.status, next.body)
        }
        if let answer = respondBalances(request) { return answer }
        let table = url.path.replacingOccurrences(of: "/rest/v1/", with: "")
        let params = Dictionary(query.split(separator: "&").map { part -> (String, String) in
            let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
            return (pair[0], pair.count > 1 ? pair[1] : "")
        }, uniquingKeysWith: { first, _ in first })
        if method == "GET", let answer = listAnswer(table, params) { return answer }
        guard BillTables.names.contains(table) else {
            if table == "clearlist_profiles" { return reply(200, [["display_name": "Me"]]) }
            return reply(method == "GET" ? 200 : 201, [[String: Any]]())
        }
        if method != "GET", failsWrites { return reply(503, ["message": "unavailable"]) }
        switch method {
        case "GET": return get(table, params)
        case "POST": return post(table, body, representation: representation)
        case "PATCH": return patch(table, params, body as? [String: Any] ?? [:], representation: representation)
        default: return reply(405, [String: Any]())
        }
    }

    /// The list a bills test puts on the device is on the server too, with this device a member in `role`: the
    /// engine revokes a shared copy whose list row or membership the server doesn't show.
    private func listAnswer(_ table: String, _ params: [String: String]) -> (Data, URLResponse)? {
        let id = params["id"]?.dropFirst(3) ?? params["list_id"]?.dropFirst(3)
        guard listsVisible, let id, UUID(uuidString: String(id)) != nil else { return nil }
        let owner = role == "owner" ? userID : samUser
        switch table {
        case "grocery_lists" where params["id"] != nil:
            return reply(200, [["id": String(id), "user_id": owner, "name": "Dinner", "emoji": "🍽️", "list_type": "general",
                                "accent_color_hex": "#2DD4BF", "updated_at": "2026-11-12T10:00:00.123456+00:00",
                                "last_modified_by": owner, "deleted_at": NSNull()] as [String: Any]])
        case "list_shares" where params["list_id"] != nil:
            var rows: [[String: Any]] = [["id": "m-me", "list_id": String(id), "user_id": userID, "role": role]]
            if role != "owner" { rows.append(["id": "m-owner", "list_id": String(id), "user_id": owner, "role": "owner"]) }
            return reply(200, rows)
        default: return nil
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
        if table == "bills", params["id"] == "eq.00000000-0000-0000-0000-000000000000", params["select"] == "receipt_id" {
            switch hasExtras {
            case true?: return reply(200, [[String: Any]]())
            case false?: return reply(400, ["code": "42703", "message": "column bills.receipt_id does not exist"])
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

    private func post(_ table: String, _ body: Any?, representation: Bool) -> (Data, URLResponse) {
        if table == "bill_claims" { return claim(body as? [String: Any] ?? [:], representation: representation) }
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
        if table == "bills", hasExtras != true, incoming.contains(where: { $0["receipt_id"] != nil }) {
            return reply(400, ["code": "PGRST204", "message": "Could not find the 'receipt_id' column of 'bills' in the schema cache"])
        }
        var inserted: [[String: Any]] = []
        for var row in incoming {
            guard let id = row["id"] as? String, tables[table]?[id] == nil else { continue }   // ignore-duplicates
            // `bills_one_per_receipt`: one live bill per receipt and list. ignore-duplicates is ON CONFLICT (id), so
            // another id for a split receipt is a unique violation, not ignored.
            if table == "bills", let receipt = row["receipt_id"] as? String,
               rows("bills").contains(where: { $0["receipt_id"] as? String == receipt && $0["list_id"] as? String == row["list_id"] as? String
                                               && Self.isLive($0) }) {
                return reply(409, ["code": "23505", "message": "duplicate key value violates unique constraint \"bills_one_per_receipt\"",
                                   "details": "Key (list_id, receipt_id)=(\(row["list_id"] ?? ""), \(receipt)) already exists."])
            }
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
                if hasExtras == true, row["receipt_id"] == nil { row["receipt_id"] = NSNull() }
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
            inserted.append(row)
        }
        return reply(201, representation ? inserted : [])
    }

    private static func int(_ value: Any?, or fallback: Int64 = 0) -> Int64 { (value as? NSNumber)?.int64Value ?? fallback }
    private static func isLive(_ row: [String: Any]?) -> Bool { row.map { !($0["deleted_at"] is String) } ?? false }

    /// The parts of `line` claimed by its other live places (`bill_claims_guard`, `bill_participants_guard`).
    private func others(on line: String, besides person: String) -> Int64 {
        rows("bill_claims").filter { claim in
            claim["line_id"] as? String == line && claim["participant_id"] as? String != person
                && Self.isLive((claim["participant_id"] as? String).flatMap { self.row("bill_participants", $0) })
        }.reduce(0) { $0 + Self.int($1["parts"]) }
    }

    /// An upsert on (line_id, participant_id), as `bill_claims_guard` and the claim policies judge it: the
    /// line and the place on one bill, an open live bill and a live place (else RLS), and only a claim that
    /// grows is checked against a removed line and the line's capacity. With the extras (M9d §2.2), then
    /// `bill_claims_had_none`: any parts clear the mark; setting a mark on another account's place is `42501`
    /// "Only they can say they had none"; a write that leaves `had_none` out keeps what's stored.
    private func claim(_ body: [String: Any], representation: Bool) -> (Data, URLResponse) {
        if body["had_none"] != nil, hasExtras != true {
            return reply(400, ["code": "PGRST204", "message": "Could not find the 'had_none' column of 'bill_claims' in the schema cache"])
        }
        guard let lineID = body["line_id"] as? String, let person = body["participant_id"] as? String,
              let line = row("bill_lines", lineID), let billID = line["bill_id"] as? String,
              let place = row("bill_participants", person), place["bill_id"] as? String == billID,
              let bill = row("bills", billID) else {
            return reply(400, ["code": "23514", "message": "The claim is for another bill"])
        }
        guard bill["status"] as? String == "open", Self.isLive(bill), Self.isLive(place) else {
            return reply(403, ["code": "42501", "message": "new row violates row-level security policy for table \"bill_claims\""])
        }
        let key = "\(lineID):\(person)"
        let parts = Self.int(body["parts"])
        if parts > 0, row("bill_claims", key).map({ parts > Self.int($0["parts"]) }) ?? true {
            if !Self.isLive(line) { return reply(400, ["code": "23514", "message": "The line was removed"]) }
            if others(on: lineID, besides: person) + parts > Self.int(line["quantity"], or: 1) * unit {
                return reply(400, ["code": "23514", "message": "Someone already claimed the rest of this line"])
            }
        }
        var claim = row("bill_claims", key) ?? ["line_id": lineID, "participant_id": person, "created_at": stamp()]
        if hasExtras == true {
            let stored = claim["had_none"] as? Bool ?? false
            var hadNone = body["had_none"] as? Bool ?? stored
            if parts > 0 { hadNone = false }   // a claim wins
            if hadNone, !stored, let owner = place["user_id"] as? String, owner != userID {
                return reply(403, ["code": "42501", "message": "Only they can say they had none"])
            }
            claim["had_none"] = hadNone
        }
        claim["parts"] = parts
        claim["bill_id"] = billID
        claim["list_id"] = bill["list_id"]
        claim["updated_at"] = stamp()
        claim["last_modified_by"] = userID
        tables["bill_claims", default: [:]][key] = claim
        return reply(201, representation ? [claim] : [])
    }

    /// `bills_guard`'s money and header columns: on a closed bill, a write that doesn't change its status
    /// mustn't change these.
    private static let billContent = ["source", "mode", "payer_participant_id", "currency", "merchant", "bill_date", "service_minor",
                                      "service_split", "tip_minor", "tip_split", "tax_minor", "tax_split", "discount_minor",
                                      "discount_split", "receipt_total_minor"]

    private static func same(_ a: Any?, _ b: Any?) -> Bool {
        let a = a is NSNull ? nil : a, b = b is NSNull ? nil : b
        if a == nil || b == nil { return a == nil && b == nil }
        if let x = a as? NSNumber, let y = b as? NSNumber { return x == y }
        return (a as? String) == (b as? String)
    }

    /// A PATCH as the update policies and guards judge it. No row matches (200 `[]`, RLS) on a deleted bill,
    /// or for a line or place of a bill that isn't open and live. `bills_guard`: a status change is a reopen
    /// or a close (then any edit in the same write passes); otherwise a closed bill refuses a changed money
    /// or header column (23514 "Reopen the bill to change it": also a delete that changes anything else);
    /// a payer must be a live place of the bill. `bill_lines_guard`: claims above the quantity refuse.
    /// `bill_participants_guard`: a returning place keeps only what nobody else claimed meanwhile, in the
    /// same statement (its claims are stamped with the restore's time and the restorer's id).
    private func patch(_ table: String, _ params: [String: String], _ fields: [String: Any],
                       representation: Bool) -> (Data, URLResponse) {
        let none = reply(200, [[String: Any]]())
        guard let id = params["id"].map({ String($0.dropFirst(3)) }), var row = row(table, id) else { return none }
        let now = stamp()
        let bill = self.row("bills", table == "bills" ? id : row["bill_id"] as? String ?? "")
        switch table {
        case "bills":
            guard Self.isLive(row) else { return none }
            if let status = fields["status"] as? String, status != row["status"] as? String {
                row["closed_at"] = status == "closed" ? now : NSNull()
                row["closed_by"] = status == "closed" ? userID : NSNull()
            } else if row["status"] as? String == "closed",
                      Self.billContent.contains(where: { key in fields.keys.contains(key) && !Self.same(fields[key], row[key]) }) {
                return reply(400, ["code": "23514", "message": "Reopen the bill to change it"])
            }
            if let payer = fields["payer_participant_id"] as? String, payer != row["payer_participant_id"] as? String {
                let place = self.row("bill_participants", payer)
                guard place?["bill_id"] as? String == id, Self.isLive(place) else {
                    return reply(400, ["code": "23514", "message": "The payer must be on the bill"])
                }
            }
        case "bill_lines", "bill_participants":
            guard Self.isLive(bill), bill?["status"] as? String == "open" else { return none }
            let staysLive = fields.keys.contains("deleted_at") ? fields["deleted_at"] is NSNull : Self.isLive(row)
            if table == "bill_lines", staysLive {
                let claimed = rows("bill_claims").filter { claim in
                    claim["line_id"] as? String == id
                        && Self.isLive((claim["participant_id"] as? String).flatMap { self.row("bill_participants", $0) })
                }.reduce(Int64(0)) { $0 + Self.int($1["parts"]) }
                if claimed > Self.int(fields["quantity"] ?? row["quantity"], or: 1) * unit {
                    return reply(400, ["code": "23514", "message": "More of this line is claimed than its quantity"])
                }
            }
            if table == "bill_participants", !Self.isLive(row), staysLive {
                for (key, claim) in tables["bill_claims"] ?? [:] where claim["participant_id"] as? String == id {
                    let parts = Self.int(claim["parts"])
                    guard parts > 0, let lineID = claim["line_id"] as? String, let line = self.row("bill_lines", lineID) else { continue }
                    let room = Self.int(line["quantity"], or: 1) * unit - others(on: lineID, besides: id)
                    guard parts > room else { continue }
                    var trimmed = claim
                    trimmed["parts"] = max(0, room)
                    trimmed["updated_at"] = now
                    trimmed["last_modified_by"] = userID
                    tables["bill_claims"]?[key] = trimmed
                }
            }
        default:
            break
        }
        // `bills_receipt_fixed`: the insert's receipt_id stays, whoever writes the row.
        for (key, value) in fields where !(table == "bills" && key == "receipt_id") { row[key] = value }
        row["updated_at"] = now
        row["last_modified_by"] = userID
        tables[table]?[id] = row
        return reply(200, representation ? [row] : [])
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
    /// The device's calendar in the tests: UTC, so "today" doesn't depend on the machine's zone.
    nonisolated static var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        return calendar
    }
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
    /// The device's role on every list, as its copies say and as the server's M8 policies read it.
    var role = "owner" { didSet { server.role = role } }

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
                                }, now: { clock.now }, calendar: BillClock.calendar)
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

private func int(_ value: Any?) -> Int64? { (value as? NSNumber)?.int64Value }

/// A reply a test's intercept gives instead of the server's.
private func stubReply(_ status: Int, _ json: Any) -> (Data, URLResponse) {
    ((try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8),
     HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
}

/// A value an intercept and its test share.
@MainActor final class TestBox<Value> {
    var value: Value
    init(_ value: Value) { self.value = value }
}

/// A shared list on the device for an engine test: its copy, in a fresh store.
@MainActor private func sharedList(_ device: BillDevice, role: String) throws -> (ModelContext, ClearList) {
    let container = try ModelContainer(for: ClearList.self, ListItem.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    let context = ModelContext(container)
    let list = ClearList(name: "Dinner")
    list.isSharedRemotely = true
    list.sharedAccountScope = device.me
    list.shareRole = role
    list.shareOwnerId = role == "owner" ? device.me : samUser
    context.insert(list)
    try context.save()
    return (context, list)
}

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
        #expect(writes[0].prefer == "resolution=ignore-duplicates,return=representation", "The stored row comes back, with its stamp")
        // People by column group: members {id, bill_id, user_id, position}, guests {id, bill_id, name, position}.
        #expect(bodies(writes[1]).map { Set($0.keys) } == [["id", "bill_id", "user_id", "position"],
                                                           ["id", "bill_id", "user_id", "position"]])
        #expect(bodies(writes[1]).compactMap { $0["user_id"] as? String } == [device.me, samUser])
        #expect(bodies(writes[2]).map { Set($0.keys) } == [["id", "bill_id", "name", "position"]])
        #expect(bodies(writes[3]).map { Set($0.keys) } == [["id", "bill_id", "name", "quantity", "total_minor", "position",
                                                            "unit_price_minor"]])
        #expect(bodies(writes[4]).map { Set($0.keys) } == [["id", "bill_id", "name", "quantity", "total_minor", "position"]])
        #expect(writes[1...4].allSatisfy { $0.prefer == "resolution=ignore-duplicates,return=representation" })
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
                && $0.prefer == "resolution=merge-duplicates,return=representation"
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

    @Test func realtimeRowsApplyPerTableByTheServersStamp() async throws {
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
        let stamp = { device.server.stamp() }   // each a later server stamp
        device.server.clearLog()

        // Sam's claim arrives as one bill_claims change; then they take one back.
        change(.insert, "bill_claims", ["line_id": lower(peroni), "participant_id": lower(sam), "bill_id": b, "list_id": l,
                                        "parts": 2 * unit, "last_modified_by": samUser, "updated_at": stamp()])
        #expect(device.bills.bill(id: bill.id)?.parts(of: sam, line: peroni) == 2 * unit)
        change(.update, "bill_claims", ["line_id": lower(peroni), "participant_id": lower(sam), "bill_id": b, "list_id": l,
                                        "parts": 0, "last_modified_by": samUser, "updated_at": stamp()])
        #expect(device.bills.bill(id: bill.id)?.claims.isEmpty == true, "A claim of 0 removes it")

        // A new line, a renamed bill, a guest, a settlement; a line's tombstone.
        let chai = UUID(), al = UUID(), settlement = UUID()
        change(.insert, "bill_lines", ["id": lower(chai), "bill_id": b, "list_id": l, "name": "Chai", "quantity": 2, "total_minor": 600,
                                       "position": 3, "last_modified_by": samUser, "updated_at": stamp()])
        var row = try #require(device.server.row("bills", b))
        row["merchant"] = "Dishoom"
        row["last_modified_by"] = samUser
        row["updated_at"] = stamp()
        change(.update, "bills", row)
        change(.insert, "bill_participants", ["id": lower(al), "bill_id": b, "list_id": l, "kind": "guest", "name": "Al", "position": 4,
                                              "last_modified_by": samUser, "updated_at": stamp()])
        change(.insert, "bill_settlements", ["id": lower(settlement), "list_id": l, "bill_id": b, "from_user_id": samUser,
                                             "to_user_id": device.me, "amount_minor": 1200, "currency": "GBP", "last_modified_by": samUser,
                                             "updated_at": stamp()])
        var shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.merchant == "Dishoom" && shown.line(chai)?.name == "Chai" && shown.participant(al)?.kind == .guest)
        #expect(device.bills.settlements(listID: list).map(\.from) == [.member(userID: samUser)])
        change(.update, "bill_lines", ["id": lower(chai), "bill_id": b, "list_id": l, "name": "Chai", "quantity": 2, "total_minor": 600,
                                       "deleted_at": "2026-11-12T10:00:00Z", "last_modified_by": samUser, "updated_at": stamp()])
        #expect(device.bills.bill(id: bill.id)?.line(chai) == nil, "A tombstone removes the row")
        change(.update, "bill_lines", ["id": lower(chai), "bill_id": b, "list_id": l, "name": "Chai", "quantity": 2, "total_minor": 600,
                                       "last_modified_by": samUser, "updated_at": "2026-11-12T09:00:00.000000+00:00"])
        #expect(device.bills.bill(id: bill.id)?.line(chai) == nil, "The tombstone's stamp keeps a late, older edit from bringing it back")

        // An older row never overwrites a newer one, whoever wrote it (the echo rule is the server's stamp).
        var late = row
        late["merchant"] = "Old name"
        late["updated_at"] = "2026-11-12T09:00:00.000000+00:00"
        change(.update, "bills", late)
        late["last_modified_by"] = device.me
        change(.update, "bills", late)
        #expect(device.bills.bill(id: bill.id)?.merchant == "Dishoom", "An older row never overwrites")
        // A newer row this account wrote (on its other phone) shows at once.
        late["merchant"] = "Dishoom Shoreditch"
        late["updated_at"] = stamp()
        change(.update, "bills", late)
        #expect(device.bills.bill(id: bill.id)?.merchant == "Dishoom Shoreditch", "Not dropped as an echo")

        // My own write's echo is the row it returned (the same stamp and values): nothing changes, nothing is pulled.
        let mine = try #require(device.bills.myParticipantID(in: bill))
        try device.bills.setClaim(parts: unit, line: peroni, participant: mine, bill: bill.id)
        await device.bills.settle()
        device.server.clearLog()
        change(.update, "bill_claims", try #require(device.server.row("bill_claims", "\(lower(peroni)):\(lower(mine))")))
        await device.bills.settle()
        shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.parts(of: mine, line: peroni) == unit && device.server.log.isEmpty)

        // A hard delete (account deletion's cascade) carries only the key; an undecodable row is skipped.
        change(.delete, "bill_participants", [:], old: ["id": lower(al)])
        change(.insert, "bill_lines", ["id": "not-a-uuid", "name": "Broken"])
        #expect(device.bills.bill(id: bill.id)?.participant(al) == nil)
        #expect(device.bills.bill(id: bill.id)?.lines.count == 2)
    }

    @Test func rowsTheStampCantOrderArePulled() async throws {
        // The echo rule's fallback (M7 review S2): no stamp on a side, or one stamp with other values. The row is
        // applied as it came, and the list is pulled (once), which settles it.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list, merchant: "Dishoom")
        let pulls = { device.server.log.filter { $0.method == "GET" && $0.path == "/rest/v1/bills" && $0.query.hasPrefix("list_id=") }.count }
        device.server.clearLog()
        var row = try #require(device.server.row("bills", lower(bill.id)))
        row["merchant"] = "Unstamped"
        row["updated_at"] = nil
        for _ in 0..<3 { device.bills.apply(RealtimePostgresChange(kind: .update, table: "bills", record: row, oldRecord: [:])) }
        #expect(device.bills.bill(id: bill.id)?.merchant == "Unstamped", "Applied as it came")
        await device.bills.settle()
        #expect(pulls() == 1, "…then pulled once")
        #expect(device.bills.bill(id: bill.id)?.merchant == "Dishoom", "The pull settles it")

        device.server.clearLog()
        row = try #require(device.server.row("bills", lower(bill.id)))
        row["merchant"] = "Same stamp"
        device.bills.apply(RealtimePostgresChange(kind: .update, table: "bills", record: row, oldRecord: [:]))
        #expect(device.bills.bill(id: bill.id)?.merchant == "Same stamp")
        await device.bills.settle()
        #expect(pulls() == 1 && device.bills.bill(id: bill.id)?.merchant == "Dishoom")
    }

    @Test func stampsReadToTheMicrosecond() {
        let base = BillWire.stamp("2026-11-12T10:00:01.000001+00:00")
        #expect(base == 1_794_477_601_000_001, "Microseconds since 1970, exactly")
        #expect(BillWire.stamp("2026-11-12T10:00:01.000002+00:00")! - base! == 1)
        #expect(BillWire.stamp("2026-11-12 10:00:01.5+00") == BillWire.stamp("2026-11-12T10:00:01.500000Z"))
        #expect(BillWire.stamp("2026-11-12T11:00:01.000001+01:00") == base && BillWire.stamp("2026-11-12T05:30:01.000001-0430") == base)
        #expect(BillWire.stamp("2026-11-12T10:00:01Z") == 1_794_477_601_000_000)
        #expect(BillWire.stamp("1969-12-31T23:59:59.999999Z") == -1)
        for bad in ["", "2026-11-12", "2026-13-12T10:00:01Z", "2026-11-12T10:00:01.Z", "2026-11-12T10:00:01+", "nope", "2026-11-12T10:00:01Zjunk"] {
            #expect(BillWire.stamp(bad) == nil, "\(bad)")
        }
        #expect(BillWire.stamp(1_794_477_601) == nil, "Only the server's text")
        // The order a row from the server takes against the one held.
        let held: [String: Any] = ["id": "a", "parts": 2, "updated_at": "2026-11-12T10:00:01.000001+00:00"]
        #expect(BillWire.order(held, over: nil) == .newer)
        #expect(BillWire.order(held.merging(["updated_at": "2026-11-12T10:00:01.000002+00:00"]) { $1 }, over: held) == .newer)
        #expect(BillWire.order(held.merging(["updated_at": "2026-11-12T10:00:01+00:00"]) { $1 }, over: held) == .older)
        #expect(BillWire.order(held.merging(["updated_at": "2026-11-12 10:00:01.000001+00"]) { $1 }, over: held) == .same,
                "The same instant written another way, the same values")
        #expect(BillWire.order(held.merging(["parts": 3]) { $1 }, over: held) == .tied)
        #expect(BillWire.order(held.merging(["updated_at": NSNull()]) { $1 }, over: held) == .unordered)
        #expect(BillWire.order(held, over: ["id": "a"]) == .unordered)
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
        // Through the screens' calls, on a server with M8's balances (`record` and `remove(settlements:)`; M7's
        // `addSettlement` and `setSettled` went in the B1 simplification): one insert of the set columns, then a patch
        // of the one column that changes.
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasBalances = true
        await device.start()
        let list = UUID()
        try await device.createBill(on: list)
        device.server.clearLog()
        let ids = try device.bills.record(SettlementPlan(rows: [SettlementPlan.Row(from: .member(userID: samUser), to: .me, amountMinor: 1200,
                                                                                   currency: "GBP")], groupID: nil, paid: nil), listID: list)
        await device.bills.settle()
        let settlement = try #require(device.bills.settlements(listID: list).first)
        #expect(settlement.id == ids[0] && settlement.from == .member(userID: samUser) && settlement.to == .member(userID: device.me))
        #expect(settlement.settledAt != nil)
        try device.bills.remove(settlements: [settlement])
        await device.bills.settle()
        #expect(summary(device.server.writes) == ["POST bill_settlements", "PATCH bill_settlements"])
        let insert = body(device.server.writes[0])
        #expect(Set(insert.keys) == ["id", "list_id", "from_user_id", "to_user_id", "amount_minor", "currency", "settled_at"])
        #expect(insert["settled_at"] as? String == SupabaseTimestamp.string(from: device.clock.now))
        #expect(device.server.writes[1].query == "id=eq.\(lower(ids[0]))")
        #expect(body(device.server.writes[1]) as NSDictionary == ["deleted_at": SupabaseTimestamp.string(from: device.clock.now)])
        #expect(device.bills.settlements(listID: list).isEmpty)
    }

    // MARK: The M7 client review's findings and mutation survivors (port to Android under these names)

    @Test func theServerStubRefusesAsTheBillsGuardDoes() async throws {
        // BillServer's closed-bill rule is bills_guard's (20261107160000_bills.sql:276-288), checked on the real guard
        // on PGlite: a closed bill changes only in a write that reopens it, and a delete of it changes nothing else.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID(), merchant: "Dishoom")
        try device.bills.close(bill: bill.id)
        await device.bills.settle()
        func patch(_ body: [String: Any]) async throws -> String {
            let reply = try await device.manager.billRequest(path: "/rest/v1/bills?id=eq.\(lower(bill.id))", method: "PATCH", body: body,
                                                             prefer: "return=representation")
            return "\(reply.status) \(BillWire.errorMessage(reply.data) ?? "\(BillWire.rows(reply.data).count) rows")"
        }
        let refused = "400 Reopen the bill to change it", tombstone = "2026-11-12T10:00:00Z"
        #expect(try await patch(["merchant": "Fixed"]) == refused)
        #expect(try await patch(["status": "closed", "merchant": "Fixed"]) == refused, "Closing a closed bill isn't a status change")
        #expect(try await patch(["deleted_at": tombstone, "merchant": "Fixed"]) == refused, "A delete of a closed bill changes nothing else")
        #expect(try await patch(["status": "closed", "merchant": "Fixed", "deleted_at": tombstone]) == refused)
        #expect(try await patch(["merchant": "Dishoom"]) == "200 1 rows", "An unchanged value isn't a change")
        #expect(try await patch(["status": "open", "merchant": "Fixed"]) == "200 1 rows", "A reopen in the same write: a reopen, then an edit")
        #expect(try await patch(["status": "closed"]) == "200 1 rows")
        #expect(try await patch(["deleted_at": tombstone]) == "200 1 rows", "A closed bill's delete alone")
        #expect(try await patch(["status": "open"]) == "200 0 rows", "A deleted bill matches no update (RLS)")
    }

    @Test func anOfflineReopenEditAndCloseKeepsTheEdit() async throws {
        // M7 review S1: with the reopen not yet sent (launched offline), Reopen → Edit → Close were coalesced into
        // {"status":"closed","merchant":…}, which bills_guard refuses on a closed bill: the edit was lost.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list, merchant: "Dishoom")
        try device.bills.close(bill: bill.id)
        await device.bills.settle()
        await device.bills.refresh(listIDs: [list])   // cached
        #expect(device.server.row("bills", lower(bill.id))?["status"] as? String == "closed")

        // Launched again with no signal: the bill opens from the cache and the probe can't answer.
        device.server.offline = true
        device.restart()
        device.bills.open(listID: list)
        await device.bills.settle()
        try device.bills.reopen(bill: bill.id)
        var edited = try #require(device.bills.bill(id: bill.id))
        edited.merchant = "Dishoom Shoreditch"
        try device.bills.update(bill: edited)
        try device.bills.close(bill: bill.id)
        #expect(device.bills.outbox.map { ($0.body as? [String: Any]).map { $0.keys.sorted() } ?? [] } == [["status"], ["merchant"], ["status"]],
                "A status change goes alone, in its place")

        device.server.offline = false
        device.server.clearLog()
        await device.start()
        await device.bills.settle()
        #expect(summary(device.server.writes) == ["PATCH bills", "PATCH bills", "PATCH bills"])
        let row = device.server.row("bills", lower(bill.id))
        #expect(row?["merchant"] as? String == "Dishoom Shoreditch" && row?["status"] as? String == "closed")
        #expect(device.bills.lastError == nil && device.bills.outbox.isEmpty, "\(device.bills.lastError?.message ?? "")")
        #expect(device.bills.bill(id: bill.id)?.merchant == "Dishoom Shoreditch" && device.bills.bill(id: bill.id)?.isOpen == false)
    }

    @Test func anOfflineReopenEditCloseAndDeleteDeletesTheBill() async throws {
        // M7 review S1: the delete merged in as well ({status, tip, deleted_at}), was refused, and the bill came back.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list, merchant: "Dishoom")
        try device.bills.close(bill: bill.id)
        await device.bills.settle()
        await device.bills.refresh(listIDs: [list])
        device.server.offline = true
        device.restart()
        device.bills.open(listID: list)
        await device.bills.settle()
        try device.bills.reopen(bill: bill.id)
        var edited = try #require(device.bills.bill(id: bill.id))
        edited.tip = BillMath.Extra(amountMinor: 500, split: .proRata)
        try device.bills.update(bill: edited)
        try device.bills.close(bill: bill.id)
        try device.bills.delete(bill: bill.id)
        #expect(device.bills.bill(id: bill.id) == nil, "Gone at once")
        #expect(device.bills.outbox.map { ($0.body as? [String: Any]).map { $0.keys.sorted() } ?? [] }
                == [["status"], ["tip_minor", "tip_split"], ["status"], ["deleted_at"]])

        device.server.offline = false
        await device.start()
        await device.bills.settle()
        let row = device.server.row("bills", lower(bill.id))
        #expect(row?["deleted_at"] is String && int(row?["tip_minor"]) == 500 && row?["status"] as? String == "closed")
        #expect(device.bills.bill(id: bill.id) == nil && device.bills.lastError == nil)
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.bill(id: bill.id) == nil, "…and a pull doesn't bring it back")
    }

    @Test func aReturningPlacesTrimmedClaimShowsWithoutAnotherPull() async throws {
        // M7 review S2 (a): bill_participants_guard trims a returning place's claims in its user's own statement, so the
        // trimmed row says last_modified_by = me. The old echo rule ignored it, and the remap's pull (sent alongside the
        // restore) read the claim untrimmed: shown 3, server 1, the line over-claimed.
        let device = BillDevice()
        defer { device.remove() }
        device.role = "editor"
        let me = device.me
        let list = UUID(), bill = UUID(), peroni = UUID(), myPlace = UUID(), samPlace = UUID()
        let l = lower(list), b = lower(bill)
        // Sam's bill. I had all 3 Peroni, was removed, and Sam took 2 while I was off it.
        device.server.put("bills", ["id": b, "list_id": l, "created_by": samUser, "status": "open", "currency": "GBP", "source": "manual",
                                    "mode": "pay_at_table"])
        device.server.put("bill_lines", ["id": lower(peroni), "bill_id": b, "name": "Peroni", "quantity": 3, "total_minor": 1650, "position": 0])
        device.server.put("bill_participants", ["id": lower(samPlace), "bill_id": b, "user_id": samUser, "kind": "member", "name": "Sam",
                                                "position": 0])
        device.server.put("bill_participants", ["id": lower(myPlace), "bill_id": b, "user_id": me, "kind": "member", "name": "Me",
                                                "position": 1, "deleted_at": "2026-11-12T09:00:00Z"])
        device.server.put("bill_claims", ["line_id": lower(peroni), "participant_id": lower(myPlace), "bill_id": b, "parts": 3 * unit], by: me)
        device.server.put("bill_claims", ["line_id": lower(peroni), "participant_id": lower(samPlace), "bill_id": b, "parts": 2 * unit])
        // The restore's reply is slow: a pull sent alongside it reads my claim untrimmed.
        let server = device.server
        server.intercept = { request in
            guard request.httpMethod == "PATCH", request.url?.path == "/rest/v1/bill_participants" else { return nil }
            try? await Task.sleep(for: .milliseconds(80))
            return server.respond(request)
        }
        await device.start()
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.bill(id: bill)?.participant(myPlace) == nil)

        // Tapping a line re-joins: a new local place, 409 23505, remapped to my old place and restored.
        _ = try device.bills.addParticipant(.me, bill: bill)
        await device.bills.settle()
        let key = "\(lower(peroni)):\(lower(myPlace))"
        #expect(int(server.row("bill_claims", key)?["parts"]) == unit, "The server trimmed my claim to what's left")
        var shown = try #require(device.bills.bill(id: bill))
        #expect(shown.participant(myPlace) != nil, "Restored")
        #expect(shown.parts(of: myPlace, line: peroni) == unit,
                "server: 1 unit; shown: \(Double(shown.parts(of: myPlace, line: peroni)) / Double(unit)) units; problems: \(shown.problems)")
        #expect(!shown.problems.contains(.overclaimed(lineID: peroni)))
        // The trim's own realtime row (the restore's stamp, my id) arriving afterwards changes nothing.
        device.bills.apply(RealtimePostgresChange(kind: .update, table: "bill_claims", record: try #require(server.row("bill_claims", key)),
                                                  oldRecord: [:]))
        shown = try #require(device.bills.bill(id: bill))
        #expect(shown.parts(of: myPlace, line: peroni) == unit && device.bills.lastError == nil)
    }

    @Test func aLateOlderWriteDoesntHideMyNewerClaim() async throws {
        // M7 review S2 (b): a manager set my Peroni to 1 just before I set it to 2 (absolute, last writer wins: the
        // server ends at 2). My reply comes back first; the manager's event, then my own echo, arrive later. The old
        // rule applied the manager's (not mine) and dropped my echo: shown 1.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let mine = try #require(device.bills.myParticipantID(in: bill))
        let peroni = bill.lines[0].id
        let theirs = device.server.stamp()   // the manager's write, just before mine
        try device.bills.setClaim(parts: 2 * unit, line: peroni, participant: mine, bill: bill.id)
        await device.bills.settle()
        let stored = try #require(device.server.row("bill_claims", "\(lower(peroni)):\(lower(mine))"))
        #expect(int(stored["parts"]) == 2 * unit)
        device.bills.apply(RealtimePostgresChange(kind: .update, table: "bill_claims", record: stored.merging(
            ["parts": unit, "last_modified_by": samUser, "updated_at": theirs]) { $1 }, oldRecord: [:]))
        #expect(device.bills.bill(id: bill.id)?.parts(of: mine, line: peroni) == 2 * unit, "An older event never overwrites a newer write")
        device.bills.apply(RealtimePostgresChange(kind: .update, table: "bill_claims", record: stored, oldRecord: [:]))
        #expect(device.bills.bill(id: bill.id)?.parts(of: mine, line: peroni) == 2 * unit,
                "server 2; shown \(Double(device.bills.bill(id: bill.id)?.parts(of: mine, line: peroni) ?? 0) / Double(unit))")
    }

    @Test func aWriteAcceptedDuringAPullStaysShown() async throws {
        // A pull replaces a list's rows; a write accepted while it ran is replayed over it (by the stamp), not lost.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list)
        let mine = try #require(device.bills.myParticipantID(in: bill))
        let peroni = bill.lines[0].id
        let server = device.server
        let read = TestBox(false)
        server.intercept = { request in
            guard request.httpMethod == "GET", request.url?.path == "/rest/v1/bill_claims", request.url?.query?.hasPrefix("list_id=") == true
            else { return nil }
            let answer = server.respond(request)   // read before the claim lands, answered after it's accepted
            read.value = true
            try? await Task.sleep(for: .milliseconds(80))
            return answer
        }
        async let pull: Void = device.bills.refresh(listIDs: [list])
        for _ in 0..<2_000 where !read.value { await Task.yield() }
        #expect(read.value)
        try device.bills.setClaim(parts: unit, line: peroni, participant: mine, bill: bill.id)
        await device.bills.settle()
        await pull
        await device.bills.settle()
        #expect(device.bills.outbox.isEmpty && int(server.row("bill_claims", "\(lower(peroni)):\(lower(mine))")?["parts"]) == unit)
        #expect(device.bills.bill(id: bill.id)?.parts(of: mine, line: peroni) == unit, "The accepted claim outlived the older pull")
    }

    @Test func anInsertsIgnoredRowsStayShown() async throws {
        // An insert's retry after a lost reply: the group that had landed is ignored as duplicates and not returned;
        // its rows stay shown (as the op wrote them) beside the rows the reply returned.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let server = device.server
        let lost = TestBox(false)
        server.intercept = { request in
            guard !lost.value, request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_participants" else { return nil }
            lost.value = true   // the members' group lands; its reply is lost
            _ = server.respond(request)
            throw URLError(.networkConnectionLost)
        }
        let bill = try await device.createBill(on: UUID())
        #expect(lost.value && server.rows("bill_participants").count == 2)
        await device.bills.flush()
        await device.bills.settle()
        #expect(device.bills.outbox.isEmpty && server.rows("bill_participants").count == 3 && device.bills.lastError == nil)
        let shown = try #require(device.bills.bill(id: bill.id))
        #expect(shown.participants.map(\.kind) == [.member(userID: device.me), .member(userID: samUser), .guest])
        #expect(device.bills.myParticipantID(in: shown) != nil)
    }

    @Test func aClaimOnARemovedLineSaysTheLineWasRemoved() async throws {
        // M7 review N1: the claim guard's 23514 "The line was removed" read "Someone already claimed the rest of Dal.".
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        let peroni = bill.lines[0], dal = bill.lines[1]
        var row = try #require(device.server.row("bill_lines", lower(dal.id)))
        row["deleted_at"] = "2026-11-12T10:00:00Z"
        device.server.put("bill_lines", row)   // a manager removed the Dal; this device hasn't heard
        try device.bills.setClaim(parts: unit, line: dal.id, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "Dal was removed from the bill.")
        #expect(device.bills.outbox.isEmpty && device.bills.bill(id: bill.id)?.line(dal.id) == nil, "Dropped, and pulled: the line is gone")

        // A refusal without the guard's message: the pull shows the line gone, so it's told the same way.
        row = try #require(device.server.row("bill_lines", lower(peroni.id)))
        row["deleted_at"] = "2026-11-12T10:00:00Z"
        device.server.put("bill_lines", row)
        device.server.intercept = { request in
            guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_claims" else { return nil }
            return stubReply(400, ["code": "23514"])
        }
        try device.bills.setClaim(parts: unit, line: peroni.id, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "Peroni was removed from the bill.")
    }

    @Test func aQuantityCutBelowTheClaimsSaysUnclaimFirst() async throws {
        // M7 review N2: bill_lines_guard's 23514 "More of this line is claimed than its quantity" read "You can't change this bill.".
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let sam = try #require(bill.participants.first { $0.userID == samUser }).id
        var peroni = bill.lines[0]
        device.server.put("bill_claims", ["line_id": lower(peroni.id), "participant_id": lower(sam), "bill_id": lower(bill.id),
                                          "parts": 3 * unit])   // Sam took all three; this device hasn't heard
        peroni.quantity = 2
        peroni.totalMinor = 1100
        try device.bills.updateLine(peroni, bill: bill.id)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "Unclaim some of Peroni first.")
        #expect(int(device.server.row("bill_lines", lower(peroni.id))?["quantity"]) == 3 && device.bills.outbox.isEmpty)
        #expect(device.bills.bill(id: bill.id)?.line(peroni.id)?.quantity == 3, "Pulled again")
    }

    @Test func aRefusalAfterAnAccountSwitchIsNotShown() async throws {
        // M7 review N5: the refusal's message was set after its awaited pull without asking whether the account changed.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        let sam = try #require(bill.participants.first { $0.userID == samUser }).id
        let dal = bill.lines[1].id
        device.server.put("bill_claims", ["line_id": lower(dal), "participant_id": lower(sam), "bill_id": lower(bill.id), "parts": unit])
        let switched = TestBox(false)
        let manager = device.manager
        device.server.intercept = { request in
            // The refusal's pull is under way when the account changes.
            guard !switched.value, request.httpMethod == "GET", request.url?.path == "/rest/v1/bills",
                  request.url?.query?.hasPrefix("list_id=") == true else { return nil }
            switched.value = true
            manager.startNewAccountGenerationForTesting()
            return nil
        }
        try device.bills.setClaim(parts: unit, line: dal, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(switched.value && device.bills.outbox.isEmpty, "Refused and dropped")
        #expect(device.bills.lastError == nil, "The old account's refusal never reaches the next one: \(device.bills.lastError?.message ?? "")")
    }

    @Test func aReplyAfterAnAccountSwitchIsDropped() async throws {
        // Mutation M9: a send's reply under a lease that's gone is neither applied nor retried.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        device.clock.retries = true
        let switched = TestBox(false)
        let manager = device.manager
        device.server.intercept = { request in
            guard !switched.value, request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_claims" else { return nil }
            switched.value = true
            manager.startNewAccountGenerationForTesting()   // the claim lands; its reply comes back to the next account
            return nil
        }
        device.server.clearLog()
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        await device.bills.settle()
        for _ in 0..<50 { await Task.yield() }
        await device.bills.settle()
        #expect(switched.value)
        #expect(summary(device.server.writes) == ["POST bill_claims"], "Not sent again for the next account")
        #expect(device.clock.delays.isEmpty, "No backoff either: the run stops")
        #expect(device.bills.outbox.count == 1 && device.bills.lastError == nil)
    }

    @Test func aRefusedBillInsertDropsItsOps() async throws {
        // Mutation M1: a refused bill insert takes its people, lines, payer and announcement with it.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        device.server.intercept = { request in
            guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bills" else { return nil }
            return stubReply(403, ["code": "42501", "message": "new row violates row-level security policy for table \"bills\""])
        }
        let bill = try await device.createBill(on: UUID())
        #expect(summary(device.server.writes) == ["POST bills"], "Nothing else of the bill was sent")
        #expect(device.bills.outbox.isEmpty && device.bills.bill(id: bill.id) == nil)
        #expect(device.server.rows("bill_participants").isEmpty && device.server.rows("bill_lines").isEmpty)
        #expect(device.bills.lastError?.message == "You can't change this bill.")
    }

    @Test func aClaimMovesPastAChangeToItsLine() async throws {
        // Mutation M2: a claim after a change to its line goes after that change, not in the earlier claim's place.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let me = try #require(device.bills.myParticipantID(in: bill))
        let peroni = bill.lines[0]
        device.server.offline = true
        try device.bills.setClaim(parts: 3 * unit, line: peroni.id, participant: me, bill: bill.id)
        var four = peroni
        four.quantity = 4
        four.totalMinor = 2200
        try device.bills.updateLine(four, bill: bill.id)
        try device.bills.setClaim(parts: 4 * unit, line: peroni.id, participant: me, bill: bill.id)   // needs the fourth
        #expect(device.bills.outbox.map { "\($0.kind.rawValue) \($0.table)" } == ["patch bill_lines", "claim bill_claims"],
                "The claim moved past its line's change; the earlier tap's op went")
        #expect(int((device.bills.outbox.last?.body as? [String: Any])?["parts"]) == 4 * unit)

        device.server.offline = false
        device.server.clearLog()
        await device.bills.flush()
        await device.bills.settle()
        #expect(summary(device.server.writes) == ["PATCH bill_lines", "POST bill_claims"])
        #expect(int(device.server.row("bill_claims", "\(lower(peroni.id)):\(lower(me))")?["parts"]) == 4 * unit)
        #expect(device.bills.lastError == nil && device.bills.outbox.isEmpty)
    }

    @Test func aSentOpIsNeverMergedInto() async throws {
        // Mutation M3: an insert that was sent may have landed (its reply lost); its retry is ignored as a duplicate, so
        // an edit merged into it would be lost. A later edit goes after it, as a PATCH.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let bill = try await device.createBill(on: UUID())
        let server = device.server
        let lost = TestBox(false)
        server.intercept = { request in
            guard !lost.value, request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_lines" else { return nil }
            lost.value = true
            _ = server.respond(request)
            throw URLError(.networkConnectionLost)
        }
        let naan = try device.bills.addLine(BillDraft.Line(name: "Naan", totalMinor: 300), bill: bill.id)
        await device.bills.settle()
        #expect(lost.value && server.row("bill_lines", lower(naan))?["name"] as? String == "Naan", "It landed")
        #expect(device.bills.outbox.map(\.attempts) == [1])
        var line = try #require(device.bills.bill(id: bill.id)?.line(naan))
        line.name = "Garlic Naan"
        try device.bills.updateLine(line, bill: bill.id)
        #expect(device.bills.outbox.map(\.kind) == [.insertMany, .patch])
        await device.bills.flush()
        await device.bills.settle()
        #expect(server.row("bill_lines", lower(naan))?["name"] as? String == "Garlic Naan" && device.bills.outbox.isEmpty)
        #expect(device.bills.bill(id: bill.id)?.line(naan)?.name == "Garlic Naan")
    }

    @Test func aMemberPayerManagesTheBill() async throws {
        // Mutation M5: the member who paid manages the bill in any role, a viewer included (design §1.1), while on the list.
        let device = BillDevice()
        defer { device.remove() }
        device.role = "viewer"
        let list = UUID(), bill = UUID(), myPlace = UUID(), samPlace = UUID(), line = UUID()
        let b = lower(bill)
        device.server.put("bills", ["id": b, "list_id": lower(list), "created_by": samUser, "status": "open", "currency": "GBP",
                                    "source": "manual", "mode": "one_paid", "payer_participant_id": lower(myPlace)])
        device.server.put("bill_lines", ["id": lower(line), "bill_id": b, "name": "Naan", "quantity": 1, "total_minor": 300])
        device.server.put("bill_participants", ["id": lower(myPlace), "bill_id": b, "user_id": device.me, "kind": "member"])
        device.server.put("bill_participants", ["id": lower(samPlace), "bill_id": b, "user_id": samUser, "kind": "member"])
        await device.start()
        await device.bills.refresh(listIDs: [list])
        let shown = try #require(device.bills.bill(id: bill))
        #expect(device.bills.canManage(shown) && device.bills.canClaim(for: samPlace, in: shown), "A viewer whose place paid manages it")
        #expect(!device.bills.canCreate(listID: list), "A viewer never creates")
        try device.bills.setClaim(parts: unit, line: line, participant: samPlace, bill: bill)
        try device.bills.close(bill: bill)
        await device.bills.settle()
        #expect(int(device.server.row("bill_claims", "\(lower(line)):\(lower(samPlace))")?["parts"]) == unit)
        #expect(device.server.row("bills", b)?["status"] as? String == "closed" && device.bills.lastError == nil)
        device.role = "revoked"
        let closed = try #require(device.bills.bill(id: bill))
        #expect(!device.bills.canManage(closed) && !device.bills.canClaim(for: myPlace, in: closed), "Off the list: nothing")
    }

    @Test func aRemovedPlaceIsRestored() async throws {
        // Mutation M10: joining a bill my removed place is still on brings that place back (deleted_at: null); a claim follows it.
        let device = BillDevice()
        defer { device.remove() }
        device.role = "editor"
        let list = UUID(), bill = UUID(), line = UUID(), myPlace = UUID(), samPlace = UUID()
        let b = lower(bill)
        device.server.put("bills", ["id": b, "list_id": lower(list), "created_by": samUser, "status": "open", "currency": "GBP",
                                    "source": "manual", "mode": "pay_at_table"])
        device.server.put("bill_lines", ["id": lower(line), "bill_id": b, "name": "Naan", "quantity": 2, "total_minor": 600])
        device.server.put("bill_participants", ["id": lower(samPlace), "bill_id": b, "user_id": samUser, "kind": "member"])
        device.server.put("bill_participants", ["id": lower(myPlace), "bill_id": b, "user_id": device.me, "kind": "member",
                                                "deleted_at": "2026-11-12T09:00:00Z"])
        await device.start()
        await device.bills.refresh(listIDs: [list])
        let place = try device.bills.addParticipant(.me, bill: bill)
        #expect(place != myPlace, "A new local place: this device doesn't know the removed one")
        try device.bills.setClaim(parts: unit, line: line, participant: place, bill: bill)
        await device.bills.settle()
        #expect(device.server.row("bill_participants", lower(myPlace))?["deleted_at"] is NSNull, "My place came back")
        #expect(int(device.server.row("bill_claims", "\(lower(line)):\(lower(myPlace))")?["parts"]) == unit, "…and the claim went to it")
        let shown = try #require(device.bills.bill(id: bill))
        #expect(shown.participants.filter { $0.userID == device.me }.map(\.id) == [myPlace] && shown.parts(of: myPlace, line: line) == unit)
        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil)
    }

    @Test func anotherAccountsCacheIsNeverRead() async throws {
        // Mutation M11: a cache file written for another account isn't shown.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list, merchant: "Dishoom")
        await device.bills.refresh(listIDs: [list])
        let cache = device.cacheDirectory.appendingPathComponent("\(lower(list)).json")
        var object = try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: cache)) as? [String: Any])
        object["scope"] = "someone-else"
        try JSONSerialization.data(withJSONObject: object).write(to: cache)
        device.server.offline = true
        device.restart()
        device.bills.open(listID: list)
        await device.bills.settle()
        #expect(device.bills.bills(listID: list).isEmpty, "Another account's cache is never shown")
        // Control: the same file in this account's scope opens.
        object["scope"] = device.me
        try JSONSerialization.data(withJSONObject: object).write(to: cache)
        device.restart()
        device.bills.open(listID: list)
        await device.bills.settle()
        #expect(device.bills.bills(listID: list).map(\.id) == [bill.id])
    }

    @Test func aServerWithoutBillsRefusesChanges() async throws {
        // Mutation M12: once the probe says the server has no bills, a known (cached) bill takes no change.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list)
        await device.bills.refresh(listIDs: [list])
        device.server.hasBills = false
        device.restart()
        await device.bills.probeIfNeeded()
        #expect(device.bills.isAvailable == false)
        device.bills.open(listID: list)
        await device.bills.settle()
        let cached = try #require(device.bills.bill(id: bill.id), "Still shown from the cache")
        let me = try #require(device.bills.myParticipantID(in: cached))
        #expect(throws: BillStoreError.unavailable) { try device.bills.setClaim(parts: unit, line: cached.lines[0].id, participant: me, bill: bill.id) }
        var edited = cached
        edited.merchant = "Later"
        #expect(throws: BillStoreError.unavailable) { try device.bills.update(bill: edited) }
        #expect(throws: BillStoreError.unavailable) { try device.bills.close(bill: bill.id) }
        #expect(throws: BillStoreError.unavailable) { try device.bills.delete(bill: bill.id) }
        #expect(device.bills.outbox.isEmpty)
    }

    @Test func signOutForgetsTheBillToOpen() throws {
        // M7 review N8: an account transition forgot the list a notification asked to open, not its bill.
        let suite = "bills-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        defaults.set(UUID().uuidString, forKey: "clearlist.openListID")
        defaults.set(UUID().uuidString, forKey: "clearlist.openBillID")
        SupabaseManager.forgetOpenRequests(in: defaults)
        #expect(defaults.string(forKey: "clearlist.openListID") == nil && defaults.string(forKey: "clearlist.openBillID") == nil)
    }

    @Test func aListImRemovedFromDropsItsBills() async throws {
        // M7 review N8: a list the user was removed from kept its bills in memory and in the cache until sign-out.
        let device = BillDevice()
        defer { device.remove(); TreeDevice.removeDefaults(scope: device.me) }
        await device.start()
        let (context, list) = try sharedList(device, role: "editor")
        device.role = "editor"
        let bill = try await device.createBill(on: list.id)
        let other = UUID()
        let kept = try await device.createBill(on: other)
        await device.bills.refresh(listIDs: [list.id, other])
        device.server.failsWrites = true
        for each in [bill, kept] {
            try device.bills.setClaim(parts: unit, line: each.lines[0].id, participant: try #require(device.bills.myParticipantID(in: each)),
                                      bill: each.id)
        }
        await device.bills.settle()
        let cache = device.cacheDirectory.appendingPathComponent("\(lower(list.id)).json")
        #expect(FileManager.default.fileExists(atPath: cache.path) && device.bills.outbox.count == 2)

        // The engine learns I'm off the list: its row is gone for me.
        device.server.listsVisible = false
        let engine = SharedListSyncEngine(supabase: device.manager, realtime: RealtimeClient(), connectsRealtime: false, bills: device.bills)
        engine.configure(context: context)
        await engine.settle()
        await device.bills.settle()
        #expect(list.shareRole == "revoked")
        #expect(device.bills.bills(listID: list.id).isEmpty && !FileManager.default.fileExists(atPath: cache.path))
        #expect(device.bills.outbox.map(\.listID) == [other], "Only the other list's claim still waits")
        #expect(device.bills.bills(listID: other).map(\.id) == [kept.id])
    }

    @Test func aListForgottenMidRequestStaysForgotten() async throws {
        // M7 review N8: what a send or a pull under way brings back for a list the user is no longer on is dropped.
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        let bill = try await device.createBill(on: list)
        await device.bills.refresh(listIDs: [list])
        let me = try #require(device.bills.myParticipantID(in: bill))
        let cache = device.cacheDirectory.appendingPathComponent("\(lower(list)).json")
        let bills = device.bills
        // A claim refused as the list is forgotten: no message, no pull.
        device.server.intercept = { request in
            guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_claims" else { return nil }
            bills.forget(listIDs: [list])
            return stubReply(400, ["code": "23514", "message": "Someone already claimed the rest of this line"])
        }
        device.server.clearLog()
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: me, bill: bill.id)
        await device.bills.settle()
        #expect(device.bills.lastError == nil && device.bills.outbox.isEmpty && device.bills.bills(listID: list).isEmpty)
        #expect(!device.server.log.contains { $0.method == "GET" }, "No pull for a list that's gone")
        // A pull under way as the list is forgotten doesn't bring it back.
        device.server.intercept = { request in
            guard request.httpMethod == "GET", request.url?.path == "/rest/v1/bills", request.url?.query?.hasPrefix("list_id=") == true
            else { return nil }
            bills.forget(listIDs: [list])
            return nil
        }
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.bills(listID: list).isEmpty && !FileManager.default.fileExists(atPath: cache.path))
    }

    @Test func openingASharedListPullsItsBillsOnce() async throws {
        // M7 review N9: the list's screen asks for its bills (`open`) while the engine pulls them as the channel opens.
        let device = BillDevice()
        defer { device.remove(); TreeDevice.removeDefaults(scope: device.me) }
        await device.start()
        let (context, list) = try sharedList(device, role: "owner")
        let engine = SharedListSyncEngine(supabase: device.manager, realtime: RealtimeClient(), connectsRealtime: false, bills: device.bills)
        engine.configure(context: context)
        await engine.settle()
        await device.bills.settle()
        let pulls = { device.server.log.filter { $0.method == "GET" && $0.path == "/rest/v1/bills" && $0.query.hasPrefix("list_id=") }.count }
        device.server.clearLog()
        engine.subscribe(to: list)
        device.bills.open(listID: list.id)
        await engine.settle()
        await device.bills.settle()
        #expect(pulls() == 1, "The engine's pull went first; the screen's open asked for none: \(summary(device.server.log))")
        engine.unsubscribe(from: list.id)

        // The channel's reconcile is slow (the network): the screen's pull goes first, and the engine's catch-up skips it.
        let server = device.server
        server.intercept = { request in
            guard request.url?.path == "/rest/v1/grocery_lists" else { return nil }
            try? await Task.sleep(for: .milliseconds(100))
            return server.respond(request)
        }
        server.clearLog()
        engine.subscribe(to: list)
        device.bills.open(listID: list.id)
        await engine.settle()
        await device.bills.settle()
        #expect(pulls() == 1, "The screen's pull went first; the engine's catch-up asked for none: \(summary(server.log))")
        server.intercept = nil

        // A bill screen opened later asks afresh.
        server.clearLog()
        device.bills.open(listID: list.id)
        await device.bills.settle()
        #expect(pulls() == 1)
        engine.unsubscribe(from: list.id)
    }
}

// MARK: - TB1 money tests (IOS-T02, IOS-T03): what a removed place and a paged pull do to the totals

/// A keyset pager over the server's rows, as PostgREST pages a bill pull: rows of `table` on the query's lists (live ones
/// when it asks for `deleted_at=is.null`), ordered by id (claims by line, then participant), after the query's cursor,
/// `limit` at a time. With `stuck`, every page is the first (a server that makes no progress).
@MainActor private func billPage(_ server: BillServer, _ request: URLRequest, stuck: Bool = false) -> (Data, URLResponse) {
    let url = request.url!
    let table = url.path.replacingOccurrences(of: "/rest/v1/", with: "")
    let query = url.query ?? ""
    var params: [String: String] = [:]
    for part in query.split(separator: "&") {
        let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
        params[pair[0]] = pair.count > 1 ? pair[1] : ""
    }
    let filter = params["list_id"] ?? ""
    let lists: Set<String> = filter.hasPrefix("eq.") ? [String(filter.dropFirst(3))]
        : Set(filter.dropFirst(4).dropLast().split(separator: ",").map(String.init))
    let isClaims = table == "bill_claims"
    func key(_ row: [String: Any]) -> (String, String) {
        isClaims ? (row["line_id"] as? String ?? "", row["participant_id"] as? String ?? "") : (row["id"] as? String ?? "", "")
    }
    var rows = server.rows(table).filter { row in
        guard let list = row["list_id"] as? String, lists.contains(list) else { return false }
        return params["deleted_at"] != "is.null" || !(row["deleted_at"] is String)
    }.sorted { key($0) < key($1) }
    if !stuck, let after = params["id"], after.hasPrefix("gt.") {
        let id = String(after.dropFirst(3))
        rows = rows.filter { key($0).0 > id }
    }
    if !stuck, let or = params["or"], or.hasPrefix("(line_id.gt.") {
        // "(line_id.gt.L,and(line_id.eq.L,participant_id.gt.P))"
        let line = String(or.dropFirst("(line_id.gt.".count).prefix { $0 != "," })
        let person = String(or.components(separatedBy: "participant_id.gt.").last?.dropLast(2) ?? "")
        rows = rows.filter { key($0) > (line, person) }
    }
    let limit = Int(params["limit"] ?? "") ?? rows.count
    return stubReply(200, Array(rows.prefix(limit)))
}

extension SharedBillsTests {
    /// IOS-T02 (`removeParticipant`, 0% before TB1): taking a place off a bill is one tombstone PATCH, nothing else on the
    /// wire. Their claims aren't sent as unclaims; the place goes, so its parts count as unclaimed again (not moved to the
    /// people left), and the line's remainder penny is dealt again among who's left. The payer can't be removed, and only a
    /// manager removes someone else's place.
    @Test func removingAParticipantUnclaimsTheirPartsAndSendsOneDelete() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID()
        var draft = BillDraft(currency: "GBP", source: .manual)
        draft.lines = [BillDraft.Line(name: "Pizza", quantity: 1, totalMinor: 1000),
                       BillDraft.Line(name: "Wine", quantity: 1, totalMinor: 895)]
        let created = try device.bills.create(draft: draft, listID: list, people: [.me, .member(userID: samUser), .guest(name: "Jo")],
                                              payer: .me, mode: .onePaid)
        await device.bills.settle()
        let me = try #require(device.bills.myParticipantID(in: created))
        let sam = try #require(created.participants.first { $0.userID == samUser }).id
        let jo = try #require(created.participants.first { $0.isGuest }).id
        let pizza = try #require(created.lines.first { $0.name == "Pizza" }).id
        let wine = try #require(created.lines.first { $0.name == "Wine" }).id
        // A third of the pizza each; Jo had the wine.
        try device.bills.setClaims([BillMath.Claim(lineID: pizza, participantID: me, parts: unit / 3),
                                    BillMath.Claim(lineID: pizza, participantID: sam, parts: unit / 3),
                                    BillMath.Claim(lineID: pizza, participantID: jo, parts: unit / 3),
                                    BillMath.Claim(lineID: wine, participantID: jo, parts: unit)], bill: created.id)
        await device.bills.settle()
        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil)

        // £10.00 three ways is 333p each and the remainder penny to the first of them in rank order (tie key 3).
        let ranked = BillMath.rankOrder([me, sam, jo], billID: created.id)
        func pizza3(_ id: UUID) -> Int64 { ranked.first == id ? 334 : 333 }
        let before = try #require(device.bills.bill(id: created.id))
        let split = try #require(before.result)
        #expect(before.currency == "GBP")
        #expect(split.total == 1895 && split.unclaimed.total == 0)
        #expect(split.shares[me]?.total == pizza3(me) && split.shares[sam]?.total == pizza3(sam))
        #expect(split.shares[jo]?.total == pizza3(jo) + 895)
        #expect(split.owed(to: me) == 1895 - pizza3(me), "Sam and Jo owe me everything but my third")

        // One request: the place's tombstone.
        device.server.clearLog()
        try device.bills.removeParticipant(jo, bill: created.id)
        #expect(device.bills.outbox.count == 1, "One op, however many claims the place held")
        await device.bills.settle()
        #expect(summary(device.server.writes) == ["PATCH bill_participants"])
        let patch = try #require(device.server.writes.first)
        #expect(patch.query == "id=eq.\(lower(jo))" && patch.prefer == "return=representation")
        #expect(Set(body(patch).keys) == ["deleted_at"])
        let stamp = try #require(body(patch)["deleted_at"] as? String)
        #expect(stamp.range(of: #"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$"#, options: .regularExpression) != nil)
        #expect(device.server.row("bill_participants", lower(jo))?["deleted_at"] is String)
        #expect(int(device.server.row("bill_claims", "\(lower(wine)):\(lower(jo))")?["parts"]) == unit,
                "The removed place's claims stay on the server; they stop counting")
        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil)

        // Jo's parts are unclaimed again: the pizza's third and all the wine. The penny goes to whichever of me and Sam
        // ranks first (the unclaimed bucket loses ties).
        let leftFirst = try #require(ranked.first { $0 != jo })
        func pizza2(_ id: UUID) -> Int64 { leftFirst == id ? 334 : 333 }
        func checkAfterRemoval(_ label: String) throws {
            let after = try #require(device.bills.bill(id: created.id), "\(label)")
            let split = try #require(after.result)
            #expect(after.participants.map(\.id) == [me, sam], "\(label)")
            #expect(after.claims.allSatisfy { $0.participantID != jo }, "\(label)")
            #expect(after.currency == "GBP" && split.total == 1895, "The bill's total doesn't move (\(label))")
            #expect(split.shares[me]?.total == pizza2(me) && split.shares[sam]?.total == pizza2(sam), "\(label)")
            #expect(split.shares[jo] == nil, "\(label)")
            #expect(split.unclaimed.total == 333 + 895 && split.unclaimed.lines == [pizza: 333, wine: 895], "\(label)")
            #expect(split.owed(to: me) == pizza2(sam), "Only Sam's third is owed now (\(label))")
        }
        try checkAfterRemoval("shown at once")
        // A pull brings Jo's claim rows back (claims are pulled whole), but a removed place's claims never count.
        await device.bills.refresh(listIDs: [list])
        try checkAfterRemoval("after a pull")

        // A single person left: their third rounds down and the larger remainder (the unclaimed two thirds) takes the penny.
        try device.bills.removeParticipant(sam, bill: created.id)
        await device.bills.settle()
        let single = try #require(device.bills.bill(id: created.id)?.result)
        #expect(single.shares.keys.sorted { $0.uuidString < $1.uuidString } == [me])
        #expect(single.shares[me]?.total == 333 && single.unclaimed.total == 667 + 895 && single.total == 1895)
        #expect(single.owed(to: me) == 0)

        // Refusals queue nothing: the payer (choose another payer first), a place that's gone, a closed bill.
        #expect(throws: BillStoreError.choosePayerFirst) { try device.bills.removeParticipant(me, bill: created.id) }
        #expect(throws: BillStoreError.notFound) { try device.bills.removeParticipant(jo, bill: created.id) }
        try device.bills.close(bill: created.id)
        await device.bills.settle()
        #expect(throws: BillStoreError.closed) { try device.bills.removeParticipant(me, bill: created.id) }
        #expect(device.bills.outbox.isEmpty)

        // An editor who doesn't manage Sam's bill takes only their own place off it.
        let other = UUID(), line = UUID(), mine = UUID(), samsPlace = UUID()
        device.server.put("bills", ["id": lower(other), "list_id": lower(list), "created_by": samUser, "status": "open",
                                    "currency": "GBP", "source": "manual", "mode": "pay_at_table"])
        device.server.put("bill_lines", ["id": lower(line), "bill_id": lower(other), "name": "Naan", "quantity": 1, "total_minor": 300])
        device.server.put("bill_participants", ["id": lower(mine), "bill_id": lower(other), "user_id": device.me, "kind": "member"])
        device.server.put("bill_participants", ["id": lower(samsPlace), "bill_id": lower(other), "user_id": samUser, "kind": "member"])
        device.role = "editor"
        await device.bills.refresh(listIDs: [list])
        #expect(throws: BillStoreError.forbidden) { try device.bills.removeParticipant(samsPlace, bill: other) }
        #expect(device.bills.outbox.isEmpty)
        device.server.clearLog()
        try device.bills.removeParticipant(mine, bill: other)
        await device.bills.settle()
        #expect(summary(device.server.writes) == ["PATCH bill_participants"])
        #expect(device.server.writes.first?.query == "id=eq.\(lower(mine))")
        #expect(device.bills.bill(id: other)?.participants.map(\.id) == [samsPlace] && device.bills.lastError == nil)
    }

    /// IOS-T03 (`fetchAll`, half covered before TB1): a pull reads every page, keyset by id (claims by line, then
    /// participant), so a bill with more lines and claims than one page (500) is whole: one line or claim short would
    /// put £1.00 in the wrong place. A page that makes no progress fails the pull, which then keeps what was shown, never a
    /// part of the new rows.
    @Test func billPullPagesByIdAndFailsWhenAPageMakesNoProgress() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.role = "editor"
        let list = UUID(), bill = UUID(), myPlace = UUID()
        let b = lower(bill)
        device.server.put("bills", ["id": b, "list_id": lower(list), "created_by": samUser, "status": "open", "currency": "GBP",
                                    "source": "manual", "mode": "pay_at_table"])
        device.server.put("bill_participants", ["id": lower(myPlace), "bill_id": b, "user_id": device.me, "kind": "member"])
        // A page and one: 501 lines of £1.00, every one all mine.
        let pageSize = SupabaseManager.itemPageSize
        #expect(pageSize == 500)
        var lines: [String] = []
        for index in 0...pageSize {
            let line = lower(UUID())
            lines.append(line)
            device.server.put("bill_lines", ["id": line, "bill_id": b, "name": "Item \(index)", "quantity": 1, "total_minor": 100,
                                             "position": index])
            device.server.put("bill_claims", ["line_id": line, "participant_id": lower(myPlace), "bill_id": b, "parts": unit])
        }
        lines.sort()
        let server = device.server
        let stuck = TestBox(false)
        server.intercept = { request in
            guard request.httpMethod == "GET", request.url?.query?.hasPrefix("list_id=") == true else { return nil }
            return billPage(server, request, stuck: stuck.value && request.url?.path == "/rest/v1/bill_lines")
        }
        await device.start()
        server.clearLog()
        await device.bills.refresh(listIDs: [list])
        func pulls(_ table: String) -> [String] { server.log.filter { $0.method == "GET" && $0.path == "/rest/v1/\(table)" }.map(\.query) }

        // Two pages each of lines and claims, the second after the first's last row; one each of the rest.
        let lineQueries = pulls("bill_lines")
        #expect(lineQueries == ["list_id=eq.\(lower(list))&deleted_at=is.null&select=*&order=id.asc&limit=500",
                                "list_id=eq.\(lower(list))&deleted_at=is.null&select=*&order=id.asc&limit=500&id=gt.\(lines[499])"])
        let claimQueries = pulls("bill_claims")
        #expect(claimQueries == [
            "list_id=eq.\(lower(list))&select=*&order=line_id.asc,participant_id.asc&limit=500",
            "list_id=eq.\(lower(list))&select=*&order=line_id.asc,participant_id.asc&limit=500"
                + "&or=(line_id.gt.\(lines[499]),and(line_id.eq.\(lines[499]),participant_id.gt.\(lower(myPlace))))",
        ])
        #expect(pulls("bills").count == 1 && pulls("bill_participants").count == 1 && pulls("bill_settlements").count == 1,
                "A short first page is the last")

        // Every line and claim counts: £501.00, all mine.
        let pulled = try #require(device.bills.bill(id: bill))
        let split = try #require(pulled.result)
        #expect(pulled.currency == "GBP" && pulled.lines.count == 501 && pulled.claims.count == 501)
        #expect(split.total == 50_100 && split.shares[myPlace]?.total == 50_100 && split.unclaimed.total == 0)
        #expect(device.bills.hasPulled(listID: list))

        // Another line arrives, and the server pages badly: the same first page again. The pull stops at that page (it
        // doesn't ask 2,000 times) and fails, so the bill stays as it was: not 500 lines, not a half-read 502.
        device.server.put("bill_lines", ["id": lower(UUID()), "bill_id": b, "name": "Late", "quantity": 1, "total_minor": 100,
                                         "position": 501])
        stuck.value = true
        server.clearLog()
        await device.bills.refresh(listIDs: [list])
        #expect(pulls("bill_lines").count == 2, "The second page repeats the first's cursor: no third request")
        let kept = try #require(device.bills.bill(id: bill))
        #expect(kept.lines.count == 501 && kept.result?.total == 50_100 && kept.result?.shares[myPlace]?.total == 50_100)

        // A store that never pulled shows nothing from a failed pull, and caches nothing.
        let fresh = BillDevice(server: server)
        defer { fresh.remove() }
        fresh.role = "editor"
        await fresh.start()
        await fresh.bills.refresh(listIDs: [list])
        #expect(fresh.bills.bills(listID: list).isEmpty && !fresh.bills.hasPulled(listID: list))
        #expect(!FileManager.default.fileExists(atPath: fresh.cacheDirectory.appendingPathComponent("\(lower(list)).json").path))

        // Paged properly again, the pull reads all 502.
        stuck.value = false
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.bill(id: bill)?.result?.total == 50_200 && device.bills.bill(id: bill)?.lines.count == 502)
        #expect(device.bills.bill(id: bill)?.result?.unclaimed.total == 100, "The late line has no claim")
    }
}

// MARK: - IOS-T26: a deleted account's clean-up leaves the signed-in account's bills

extension SharedBillsTests {
    /// Account deletion clears the deleted account's shared bills (its cache, outbox and dismissed payments). Asked for
    /// another account (one this phone isn't signed in as, or the signed-out "guest"), it touches nothing of the
    /// signed-in account's: the outbox, cache and dismissed files keep their bytes, and the store keeps its unsent
    /// changes, its bills and its dismissed payments. Asked for the signed-in account, it clears them.
    @Test func removeDeletedAccountDataIgnoresOtherScope() async throws {
        let device = BillDevice()
        defer { device.remove() }
        await device.start()
        let list = UUID(), declined = UUID()
        let bill = try await device.createBill(on: list, merchant: "Dishoom")
        await device.bills.refresh(listIDs: [list])
        device.server.offline = true
        try device.bills.setClaim(parts: unit, line: bill.lines[0].id, participant: try #require(device.bills.myParticipantID(in: bill)),
                                  bill: bill.id)
        await device.bills.settle()
        device.bills.dismissDeclined([declined])
        let cache = device.cacheDirectory.appendingPathComponent("\(lower(list)).json")
        let dismissed = device.outboxURL.deletingLastPathComponent().appendingPathComponent("bill-dismissed.json")
        let files = [device.outboxURL, cache, dismissed]
        let bytes = try files.map { try Data(contentsOf: $0) }
        let queued = device.bills.outbox.map(\.id)
        let available = device.bills.isAvailable
        #expect(queued.count == 1 && device.bills.bills(listID: list).map(\.id) == [bill.id])

        for other in [UUID().uuidString.lowercased(), samUser, "guest"] {
            device.bills.removeDeletedAccountData(scope: other)
            #expect(try files.map { try Data(contentsOf: $0) } == bytes, "\(other)")
            #expect(device.bills.outbox.map(\.id) == queued && device.bills.dismissedDeclined == [declined], "\(other)")
            #expect(device.bills.bills(listID: list).map(\.id) == [bill.id] && device.bills.isAvailable == available, "\(other)")
        }

        device.bills.removeDeletedAccountData(scope: device.me)
        #expect(files.allSatisfy { !FileManager.default.fileExists(atPath: $0.path) })
        #expect(device.bills.outbox.isEmpty && device.bills.dismissedDeclined.isEmpty && device.bills.bills(listID: list).isEmpty)
        #expect(device.bills.isAvailable == nil)
    }
}
