//
//  ServicesSharedBills.swift
//  Clearlist
//
//  Shared-list bills (holiday plan M7, docs/plans/designs/M7-bills.md §7): server rows, not SwiftData
//  (decision D6), so other people's financial details stay out of the user's iCloud.
//
//  • AVAILABILITY. Once per signed-in session, `GET bills?select=id&id=eq.<zero uuid>`: a server without the
//    bills migration answers 404 PGRST205 (or 400 42P01) and the app hides shared bills and joins no
//    bill bindings, so a new build can't break an old server's list channel (decision D13).
//  • PULL. `refresh(listIDs:)` replaces each list's rows with five paged GETs, then puts the outbox's
//    unsent changes back on top; the raw rows are cached in Library/Caches/bills/<list>.json so a bill
//    opens offline. Realtime rows arriving during a pull are replayed after it.
//  • OUTBOX. Every change shows at once and is queued in Application Support/bill-outbox.json: inserts
//    (ignore-duplicates, so a retry after a lost reply does nothing), field-level PATCHes, claims
//    (absolute upserts keyed on line and participant) and the bill announcement. FIFO, one at a time;
//    network trouble backs off, a refusal is dropped, explained and pulled again. Every write asks for
//    the stored row back (`return=representation`), so the device holds the server's stamp of it.
//  • REALTIME. The list's channel (`SharedListSyncEngine`, the trip's root channel for a stop) carries
//    the five tables when bills are available; each row is upserted by key unless the row held from the
//    server is newer by the server's stamp (`BillWire.order`, the echo rule), whoever wrote it.
//
//  What's shown = the server's rows (pull, realtime, accepted writes) ⊕ the outbox's unsent ops.
//

import Foundation
import Observation

/// A refusal from the outbox, for the bill screens' toast (M7 §5.5 item 7).
struct BillSyncError: Identifiable, Equatable {
    let id = UUID()
    let listID: UUID
    let billID: UUID?
    let message: String
}

/// One queued write of the bill outbox (M7 §7.3). Persisted as
/// `{"id","kind","table","rowID","listID","billID","body","attempts","notBefore"}`.
struct BillOp {
    enum Kind: String { case insert, insertMany, patch, claim, notify }

    var id: UUID = UUID()
    var kind: Kind
    var table: String
    /// The row it writes: a lowercase id; "<line>:<participant>" for a claim; the bill's id for `notify`
    /// and the first row's id for `insertMany`.
    var rowID: String
    var listID: UUID
    var billID: UUID?
    /// The JSON body: an object, an array of objects (`insertMany`), or an empty object (`notify`).
    var body: Any
    /// Sends tried. An op that was ever sent isn't merged into: its insert may have landed.
    var attempts = 0
    /// A `notify` waiting out a 429's `retryAfter`.
    var notBefore: Date?

    var rows: [[String: Any]] { kind == .insertMany ? body as? [[String: Any]] ?? [] : [body as? [String: Any] ?? [:]] }

    var json: [String: Any] {
        var object: [String: Any] = ["id": id.uuidString.lowercased(), "kind": kind.rawValue, "table": table, "rowID": rowID,
                                     "listID": listID.uuidString.lowercased(), "body": body, "attempts": attempts]
        object["billID"] = billID?.uuidString.lowercased() ?? NSNull()
        if let notBefore { object["notBefore"] = Int(notBefore.timeIntervalSince1970.rounded(.up)) }
        return object
    }

    init(kind: Kind, table: String, rowID: String, listID: UUID, billID: UUID?, body: Any) {
        self.kind = kind
        self.table = table
        self.rowID = rowID
        self.listID = listID
        self.billID = billID
        self.body = body
    }

    init?(json: [String: Any]) {
        guard let id = BillWire.uuid(json["id"]), let kind = (json["kind"] as? String).flatMap(Kind.init(rawValue:)),
              let table = json["table"] as? String, BillTables.names.contains(table) || kind == .notify,
              let rowID = json["rowID"] as? String, let listID = BillWire.uuid(json["listID"]),
              let body = json["body"], body is [String: Any] || body is [[String: Any]] else { return nil }
        self.id = id
        self.kind = kind
        self.table = table
        self.rowID = rowID
        self.listID = listID
        self.billID = BillWire.uuid(json["billID"])
        self.body = body
        attempts = BillWire.int64(json["attempts"]).map { Int(clamping: $0) } ?? 0
        notBefore = BillWire.int64(json["notBefore"]).map { Date(timeIntervalSince1970: TimeInterval($0)) }
    }
}

/// A list's raw bill rows by table and key (`id`, or "<line_id>:<participant_id>" for claims).
nonisolated struct BillTables {
    static let names = ["bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements"]

    private(set) var tables: [String: [String: [String: Any]]] = [:]

    static func key(table: String, row: [String: Any]) -> String? {
        if table == "bill_claims" {
            guard let line = BillWire.lowerID(row["line_id"]), let person = BillWire.lowerID(row["participant_id"]) else { return nil }
            return "\(line):\(person)"
        }
        return BillWire.lowerID(row["id"])
    }

    func rows(_ table: String) -> [[String: Any]] { Array((tables[table] ?? [:]).values) }
    func row(_ table: String, key: String) -> [String: Any]? { tables[table]?[key] }

    mutating func upsert(_ row: [String: Any], table: String) {
        guard let key = Self.key(table: table, row: row) else { return }
        tables[table, default: [:]][key] = row
    }

    mutating func remove(_ key: String, table: String) { tables[table]?[key] = nil }

    var json: [String: Any] {
        Dictionary(uniqueKeysWithValues: Self.names.map { name in
            (name, (tables[name] ?? [:]).sorted { $0.key < $1.key }.map(\.value) as Any)
        })
    }

    init() {}

    init(json: [String: Any]) {
        for name in Self.names {
            for row in json[name] as? [[String: Any]] ?? [] { upsert(row, table: name) }
        }
    }
}

// MARK: - Wire rows (M7 §7.2)

@MainActor
enum BillWire {
    // MARK: Reading JSON values

    nonisolated static func string(_ value: Any?) -> String? { value as? String }
    nonisolated static func uuid(_ value: Any?) -> UUID? { (value as? String).flatMap(UUID.init(uuidString:)) }
    nonisolated static func lowerID(_ value: Any?) -> String? { uuid(value)?.uuidString.lowercased() }
    /// An integer from JSON: a number that's whole (never a Bool), or digits.
    nonisolated static func int64(_ value: Any?) -> Int64? {
        if let number = value as? NSNumber {
            guard CFGetTypeID(number) != CFBooleanGetTypeID() else { return nil }
            let double = number.doubleValue
            guard double.isFinite, double == double.rounded(), abs(double) < 9.0e18 else { return nil }
            return number.int64Value
        }
        if let text = value as? String { return Int64(text) }
        return nil
    }
    static func date(_ value: Any?) -> Date? { SupabaseTimestamp.parse(value as? String) }
    nonisolated static func isTombstone(_ row: [String: Any]) -> Bool { row["deleted_at"] is String }

    nonisolated static func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

    // MARK: The server's stamp and the echo rule (M7 review S2)

    /// A row's server stamp: `updated_at`, which every bill table's guard sets to `now()` (the writing
    /// transaction's start) on each insert and update, and which clients never send. In microseconds since
    /// 1970, exactly (`SupabaseTimestamp` keeps milliseconds): PostgREST's `2026-11-12T10:00:01.000001+00:00`,
    /// with a space for the T, fewer digits, `Z` or an offset of ±HH, ±HHMM or ±HH:MM. Nil when absent or unreadable.
    nonisolated static func stamp(_ value: Any?) -> Int64? {
        guard let text = value as? String else { return nil }
        let c = Array(text.utf8)
        func digits(_ start: Int, _ count: Int) -> Int? {
            guard start >= 0, start + count <= c.count else { return nil }
            var number = 0
            for index in start..<(start + count) {
                guard (48...57).contains(c[index]) else { return nil }
                number = number * 10 + Int(c[index]) - 48
            }
            return number
        }
        func at(_ index: Int, _ characters: String) -> Bool { index < c.count && characters.utf8.contains(c[index]) }
        guard let year = digits(0, 4), at(4, "-"), let month = digits(5, 2), at(7, "-"), let day = digits(8, 2), at(10, "Tt "),
              let hour = digits(11, 2), at(13, ":"), let minute = digits(14, 2), at(16, ":"), let second = digits(17, 2),
              (1...12).contains(month), (1...31).contains(day), hour < 24, minute < 60, second < 61 else { return nil }
        var index = 19
        var micros = 0
        if at(index, ".") {
            index += 1
            var places = 0
            while index < c.count, (48...57).contains(c[index]) {
                if places < 6 { micros = micros * 10 + Int(c[index]) - 48; places += 1 }
                index += 1
            }
            guard places > 0 else { return nil }
            for _ in places..<6 { micros *= 10 }
        }
        var offset = 0
        if at(index, "Zz") {
            index += 1
        } else if at(index, "+-") {
            let sign = c[index] == UInt8(ascii: "-") ? -1 : 1
            guard let hours = digits(index + 1, 2), hours < 24 else { return nil }
            index += 3
            if at(index, ":") { index += 1 }
            var minutes = 0
            if index < c.count {
                guard let value = digits(index, 2), value < 60 else { return nil }
                minutes = value
                index += 2
            }
            offset = sign * (hours * 3600 + minutes * 60)
        }
        guard index == c.count else { return nil }
        // Days from 1970-01-01 to the civil date (Howard Hinnant's algorithm).
        let y = month <= 2 ? year - 1 : year
        let era = (y >= 0 ? y : y - 399) / 400
        let yearOfEra = y - era * 400
        let dayOfYear = (153 * ((month + 9) % 12) + 2) / 5 + day - 1
        let dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear
        let days = Int64(era * 146_097 + dayOfEra - 719_468)
        let seconds = days * 86_400 + Int64(hour * 3600 + minute * 60 + second - offset)
        return seconds * 1_000_000 + Int64(micros)
    }

    /// How a row from the server stands against the row held from the server for the same key.
    nonisolated enum Order: Equatable {
        /// Nothing is held, or the incoming row's stamp is later: it replaces the held row.
        case newer
        /// The same stamp and the same values (an accepted write's own echo): nothing changes.
        case same
        /// The same stamp, other values: applied (realtime delivers one transaction's changes in order, and
        /// a pull reads its end), and the list is pulled to be sure.
        case tied
        /// An earlier stamp: a late row that the held one already supersedes. Ignored.
        case older
        /// A stamp is missing on either side (an insert's duplicate reply, an older build's cache): applied,
        /// and the list is pulled.
        case unordered
    }

    /// The echo rule (M7 review S2; SYNC_SPEC §12.6). It replaced "ignore a row this account last modified
    /// that the device already holds", which hid the server's own corrections (a returning place's claims,
    /// trimmed in its user's statement) and let a late, older event overwrite a newer write. Now a row
    /// from the server — a realtime change, a row replayed after a pull, an accepted write's returned
    /// row — is judged only by the server's stamp (`stamp`), whoever wrote it: it's applied unless the
    /// row held from the server is newer (`Order`). A pull itself replaces a list's rows (it is what heals
    /// anything else), and what reached the device while it ran is replayed over it by this rule. The
    /// unsent ops are then put back on top (`SharedBills.rebuild`). Tombstones and claims of 0 are held like
    /// any row (the snapshots skip them), so their stamp still orders what comes after them.
    ///
    /// Known limit: `now()` is the transaction's start, so two writes to one row whose transactions overlap
    /// can commit in the opposite order of their stamps; the device then keeps the earlier-started write
    /// until its next pull (reconnect, a bill screen, any refusal).
    nonisolated static func order(_ incoming: [String: Any], over held: [String: Any]?) -> Order {
        guard let held else { return .newer }
        guard let new = stamp(incoming["updated_at"]), let old = stamp(held["updated_at"]) else { return .unordered }
        if new != old { return new > old ? .newer : .older }
        return sameValues(incoming, held) ? .same : .tied
    }

    /// Whether two rows agree on every column both carry: numbers by value, timestamps by instant, ids
    /// in any case, null only with null.
    nonisolated static func sameValues(_ a: [String: Any], _ b: [String: Any]) -> Bool {
        func same(_ x: Any, _ y: Any) -> Bool {
            if x is NSNull || y is NSNull { return x is NSNull && y is NSNull }
            if let left = int64(x), let right = int64(y) { return left == right }
            if let left = x as? String, let right = y as? String {
                if left == right { return true }
                if let s = stamp(left), let t = stamp(right) { return s == t }
                if let u = uuid(left), let v = uuid(right) { return u == v }
                return false
            }
            if let left = x as? NSNumber, let right = y as? NSNumber { return left == right }
            return false
        }
        return a.allSatisfy { key, value in b[key].map { same(value, $0) } ?? true }
    }

    // MARK: Snapshots from rows

    /// The bills in `tables`, newest first: rows without a tombstone, their live lines and people, and
    /// claims with parts > 0 on both. An undecodable row is skipped (the next pull heals it).
    static func snapshots(_ tables: BillTables) -> [BillSnapshot] {
        var lines: [UUID: [BillSnapshot.Line]] = [:]
        for row in tables.rows("bill_lines") where !isTombstone(row) {
            guard let id = uuid(row["id"]), let bill = uuid(row["bill_id"]), let name = string(row["name"]),
                  let total = int64(row["total_minor"]) else { continue }
            lines[bill, default: []].append(BillSnapshot.Line(
                id: id, name: name, quantity: int64(row["quantity"]) ?? 1, unitPriceMinor: int64(row["unit_price_minor"]),
                totalMinor: total, position: Int(clamping: int64(row["position"]) ?? 0)))
        }
        var people: [UUID: [BillSnapshot.Participant]] = [:]
        for row in tables.rows("bill_participants") where !isTombstone(row) {
            guard let id = uuid(row["id"]), let bill = uuid(row["bill_id"]) else { continue }
            people[bill, default: []].append(BillSnapshot.Participant(
                id: id, kind: kind(row), name: string(row["name"]), position: Int(clamping: int64(row["position"]) ?? 0)))
        }
        var claims: [UUID: [BillMath.Claim]] = [:]
        for row in tables.rows("bill_claims") {
            guard let line = uuid(row["line_id"]), let person = uuid(row["participant_id"]), let bill = uuid(row["bill_id"]),
                  let parts = int64(row["parts"]), parts > 0 else { continue }
            claims[bill, default: []].append(BillMath.Claim(lineID: line, participantID: person, parts: parts))
        }
        var bills: [BillSnapshot] = []
        for row in tables.rows("bills") where !isTombstone(row) {
            guard let id = uuid(row["id"]) else { continue }
            var bill = BillSnapshot(id: id)
            bill.listID = uuid(row["list_id"])
            bill.createdBy = lowerID(row["created_by"])
            bill.source = BillSource(stored: string(row["source"]))
            bill.mode = BillMode(stored: string(row["mode"]))
            bill.payerParticipantID = uuid(row["payer_participant_id"])
            bill.currency = string(row["currency"]) ?? "GBP"
            bill.merchant = string(row["merchant"])
            bill.billDate = string(row["bill_date"])
            func extra(_ name: String) -> BillMath.Extra {
                BillMath.Extra(amountMinor: int64(row["\(name)_minor"]) ?? 0, split: BillSplit(stored: string(row["\(name)_split"])))
            }
            bill.service = extra("service")
            bill.tip = extra("tip")
            bill.tax = extra("tax")
            bill.discount = extra("discount")
            bill.receiptTotalMinor = int64(row["receipt_total_minor"])
            bill.status = BillStatus(stored: string(row["status"]))
            bill.closedAt = date(row["closed_at"])
            bill.closedBy = lowerID(row["closed_by"])
            bill.notifiedAt = date(row["notified_at"])
            bill.createdAt = date(row["created_at"])
            bill.updatedAt = date(row["updated_at"])
            bill.lines = BillSnapshot.sortedLines(lines[id] ?? [])
            bill.participants = (people[id] ?? []).sorted {
                ($0.position, $0.id.uuidString.lowercased()) < ($1.position, $1.id.uuidString.lowercased())
            }
            let lineIDs = Set(bill.lines.map(\.id)), personIDs = Set(bill.participants.map(\.id))
            bill.claims = (claims[id] ?? []).filter { lineIDs.contains($0.lineID) && personIDs.contains($0.participantID) }
                .sorted { ($0.lineID.uuidString, $0.participantID.uuidString) < ($1.lineID.uuidString, $1.participantID.uuidString) }
            bills.append(bill)
        }
        return bills.sorted { ($0.createdAt ?? .distantFuture, $0.id.uuidString) > ($1.createdAt ?? .distantFuture, $1.id.uuidString) }
    }

    /// A participant row's kind: the server's stamp, else (an optimistic row) a member when it has a user.
    private static func kind(_ row: [String: Any]) -> BillSnapshot.Participant.Kind {
        let user = lowerID(row["user_id"])
        switch string(row["kind"]) {
        case "member": return user.map { .member(userID: $0) } ?? .former
        case "guest": return .guest
        case "former": return .former
        default:
            if let user { return .member(userID: user) }
            return string(row["name"]) == nil ? .former : .guest
        }
    }

    static func settlements(_ tables: BillTables) -> [BillSettlementSnapshot] {
        tables.rows("bill_settlements").filter { !isTombstone($0) }.compactMap { row in
            guard let id = uuid(row["id"]), let amount = int64(row["amount_minor"]) else { return nil }
            func party(_ side: String) -> BillSettlementSnapshot.Party {
                if let user = lowerID(row["\(side)_user_id"]) { return .member(userID: user) }
                if let guest = string(row["\(side)_guest"]) { return .guest(name: guest) }
                return .former
            }
            return BillSettlementSnapshot(id: id, listID: uuid(row["list_id"]), billID: uuid(row["bill_id"]), from: party("from"),
                                          to: party("to"), amountMinor: amount, currency: string(row["currency"]) ?? "GBP",
                                          settledAt: date(row["settled_at"]), createdBy: lowerID(row["created_by"]),
                                          createdAt: date(row["created_at"]))
        }.sorted { ($0.createdAt ?? .distantFuture, $0.id.uuidString) > ($1.createdAt ?? .distantFuture, $1.id.uuidString) }
    }

    // MARK: Rows sent

    /// A new bill's insert: the required columns, plus merchant, bill_date and receipt_total_minor only when set.
    /// Never the payer (the server refuses one at insert; it's PATCHed after the people), nor any server column.
    static func billInsert(_ bill: BillSnapshot, listID: UUID) -> [String: Any] {
        var row: [String: Any] = ["id": lower(bill.id), "list_id": lower(listID), "source": bill.source.rawValue,
                                  "mode": bill.mode.rawValue, "currency": bill.currency, "status": bill.status.rawValue]
        for (name, extra) in [("service", bill.service), ("tip", bill.tip), ("tax", bill.tax), ("discount", bill.discount)] {
            row["\(name)_minor"] = extra.amountMinor
            row["\(name)_split"] = extra.split.rawValue
        }
        if let merchant = bill.merchant { row["merchant"] = merchant }
        if let date = bill.billDate { row["bill_date"] = date }
        if let printed = bill.receiptTotalMinor { row["receipt_total_minor"] = printed }
        return row
    }

    /// A member is `{id, bill_id, user_id, position}` (the server names them from their profile); a guest
    /// `{id, bill_id, name, position}`. Never `list_id` or `kind`.
    static func participantInsert(_ person: BillSnapshot.Participant, billID: UUID) -> [String: Any] {
        var row: [String: Any] = ["id": lower(person.id), "bill_id": lower(billID), "position": person.position]
        if let user = person.userID { row["user_id"] = user } else { row["name"] = person.name ?? "" }
        return row
    }

    /// `{id, bill_id, name, quantity, total_minor, position}`, plus `unit_price_minor` when set.
    static func lineInsert(_ line: BillSnapshot.Line, billID: UUID) -> [String: Any] {
        var row: [String: Any] = ["id": lower(line.id), "bill_id": lower(billID), "name": line.name, "quantity": line.quantity,
                                  "total_minor": line.totalMinor, "position": line.position]
        if let unit = line.unitPriceMinor { row["unit_price_minor"] = unit }
        return row
    }

    static func claimBody(_ claim: BillMath.Claim) -> [String: Any] {
        ["line_id": lower(claim.lineID), "participant_id": lower(claim.participantID), "parts": max(0, claim.parts)]
    }

    /// The bill's changed fields (never the payer, which goes alone after its participant), as merge
    /// groups: an extra's amount and split go together. A cleared field is an explicit null.
    static func billPatch(from old: BillSnapshot, to new: BillSnapshot) -> [String: Any] {
        var patch: [String: Any] = [:]
        if old.mode != new.mode { patch["mode"] = new.mode.rawValue }
        if old.currency != new.currency { patch["currency"] = new.currency }
        if old.merchant != new.merchant { patch["merchant"] = new.merchant ?? NSNull() }
        if old.billDate != new.billDate { patch["bill_date"] = new.billDate ?? NSNull() }
        if old.receiptTotalMinor != new.receiptTotalMinor { patch["receipt_total_minor"] = new.receiptTotalMinor ?? NSNull() }
        for (name, before, after) in [("service", old.service, new.service), ("tip", old.tip, new.tip),
                                      ("tax", old.tax, new.tax), ("discount", old.discount, new.discount)] where before != after {
            patch["\(name)_minor"] = after.amountMinor
            patch["\(name)_split"] = after.split.rawValue
        }
        return patch
    }

    /// A line's changed fields; a cleared unit price is an explicit null.
    static func linePatch(from old: BillSnapshot.Line, to new: BillSnapshot.Line) -> [String: Any] {
        var patch: [String: Any] = [:]
        if old.name != new.name { patch["name"] = new.name }
        if old.quantity != new.quantity { patch["quantity"] = new.quantity }
        if old.unitPriceMinor != new.unitPriceMinor { patch["unit_price_minor"] = new.unitPriceMinor ?? NSNull() }
        if old.totalMinor != new.totalMinor { patch["total_minor"] = new.totalMinor }
        if old.position != new.position { patch["position"] = new.position }
        return patch
    }

    /// The five bindings a list's channel adds when bills are available (M7 §7.4): one list's `eq`, or a
    /// trip's lists' `in.(…)` (the trip's one channel carries its stops' bills).
    static func bindings(listIDs: [UUID]) -> [RealtimePostgresBinding] {
        let ids = Array(Set(listIDs.map(lower))).sorted()
        guard !ids.isEmpty else { return [] }
        let filter = ids.count == 1 ? "list_id=eq.\(ids[0])" : "list_id=in.(\(ids.joined(separator: ",")))"
        return BillTables.names.map { RealtimePostgresBinding(event: "*", table: $0, filter: filter) }
    }

    /// The availability probe: a primary-key lookup that matches nothing, so the server answers from the
    /// index whoever asks. `limit=1` made Postgres scan every bill, through the access helpers, for anyone
    /// who could see none (M7 backend review S2).
    nonisolated static let probePath = "/rest/v1/bills?select=id&id=eq.00000000-0000-0000-0000-000000000000"

    /// What the availability probe's reply says (M7 §7.1): 2xx available; 404 `PGRST205` or 400 `42P01`
    /// (no such table: a server without the migration) unavailable; anything else unknown (nil).
    nonisolated static func availability(status: Int, data: Data) -> Bool? {
        if (200..<300).contains(status) { return true }
        let code = (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["code"] as? String
        if (status == 404 && code == "PGRST205") || (status == 400 && code == "42P01") { return false }
        return nil
    }

    /// PostgREST's SQLSTATE from an error body (`23514`, `42501`, `23505`, …).
    nonisolated static func errorCode(_ data: Data) -> String? {
        (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["code"] as? String
    }

    /// PostgREST's `message` from an error body: the guard's own text ("The line was removed", …).
    nonisolated static func errorMessage(_ data: Data) -> String? {
        (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["message"] as? String
    }

    /// The rows a write asked back with `return=representation` (none for an ignored duplicate).
    nonisolated static func rows(_ data: Data) -> [[String: Any]] {
        (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]] ?? []
    }
}

// MARK: - The store

@MainActor @Observable
final class SharedBills: BillStore {
    static let shared = SharedBills()

    /// Whether the server has bills: nil until the probe answers (or after an inconclusive one).
    private(set) var isAvailable: Bool?
    /// Each list's bills, newest first, with this device's unsent changes.
    private(set) var billsByList: [UUID: [BillSnapshot]] = [:]
    /// Each list's settlements (M8 builds their UI).
    private(set) var settlementsByList: [UUID: [BillSettlementSnapshot]] = [:]
    /// The outbox's latest refusal, explained.
    private(set) var lastError: BillSyncError?

    /// The device user's role on a list ("owner", "editor", "viewer", "revoked"), from its local copy
    /// (a stop has its trip's role). Set by `SharedListSyncEngine`.
    @ObservationIgnored var listRole: (UUID) -> String? = { _ in nil }
    /// Called when the probe finds bills available: the engine joins the bill bindings and pulls.
    @ObservationIgnored var onAvailable: (() -> Void)?

    @ObservationIgnored private let supabase: SupabaseManager
    @ObservationIgnored private let cacheDirectory: URL
    @ObservationIgnored private let outboxURL: URL
    @ObservationIgnored private let sleep: (Double) async -> Bool
    @ObservationIgnored private let now: () -> Date

    /// The server's rows per list (pull, realtime, accepted writes).
    @ObservationIgnored private var serverRows: [UUID: BillTables] = [:]
    /// Unsent writes, oldest first (persisted).
    @ObservationIgnored private(set) var outbox: [BillOp] = []
    @ObservationIgnored private var inFlightOpID: UUID?
    @ObservationIgnored private var flushTask: Task<Void, Never>?
    @ObservationIgnored private var retryTask: Task<Void, Never>?
    @ObservationIgnored private var failures = 0
    @ObservationIgnored private var probeTask: Task<Void, Never>?
    /// Realtime changes and accepted writes' rows that arrived while each list's pull ran, replayed after it.
    @ObservationIgnored private var pullBuffers: [UUID: [RealtimePostgresChange]] = [:]
    /// The pull under way per list (its token): a list forgotten meanwhile isn't put back when it ends.
    @ObservationIgnored private var pullsRunning: [UUID: UUID] = [:]
    @ObservationIgnored private var pullsOwed: Set<UUID> = []
    /// Lists whose rows the stamp couldn't order, waiting for their pull to be launched.
    @ObservationIgnored private var pullsRequested: Set<UUID> = []
    /// Counts pulls as they start (`pullMark`); `pullStarts` is each list's latest.
    @ObservationIgnored private var pullCount = 0
    @ObservationIgnored private var pullStarts: [UUID: Int] = [:]
    /// Bills this session asked list-notify to announce.
    @ObservationIgnored private var announced: Set<UUID> = []
    @ObservationIgnored private var tasks: [UUID: Task<Void, Never>] = [:]

    private convenience init() {
        let files = FileManager.default
        let caches = files.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("bills", isDirectory: true)
        let support = files.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        self.init(supabase: .shared, cacheDirectory: caches, outboxURL: support.appendingPathComponent("bill-outbox.json"))
    }

    /// `sleep` waits a number of seconds and answers whether to go on (false once cancelled); tests pass
    /// their own, with `now`, to run backoff and a 429's wait without waiting.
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

    private var me: String? { supabase.currentUserId?.lowercased() }
    private var scope: String { supabase.accountScope }

    // MARK: Reading

    func bills(listID: UUID) -> [BillSnapshot] { billsByList[listID] ?? [] }

    func bill(id: UUID) -> BillSnapshot? {
        for bills in billsByList.values { if let bill = bills.first(where: { $0.id == id }) { return bill } }
        return nil
    }

    func settlements(listID: UUID) -> [BillSettlementSnapshot] { settlementsByList[listID] ?? [] }

    /// Whether the device's user can start bills on the list: its owners and editors.
    func canCreate(listID: UUID) -> Bool {
        isAvailable == true && me != nil && ["owner", "editor"].contains(listRole(listID))
    }

    private func isMember(_ listID: UUID?) -> Bool {
        guard let listID else { return false }
        return ["owner", "editor", "viewer"].contains(listRole(listID))
    }

    /// Its creator, the member who paid and the list's owner manage a bill, while still on the list.
    func canManage(_ bill: BillSnapshot) -> Bool {
        guard let me, isMember(bill.listID) else { return false }
        return bill.createdBy == me || bill.payer?.userID == me || bill.listID.flatMap(listRole) == "owner"
    }

    func canClaim(for participant: UUID, in bill: BillSnapshot) -> Bool {
        guard bill.isOpen, let person = bill.participant(participant), let me, isMember(bill.listID) else { return false }
        return person.userID == me || canManage(bill)
    }

    func myParticipantID(in bill: BillSnapshot) -> UUID? { bill.myParticipant(userID: me)?.id }

    // MARK: Changes (BillStore)

    @discardableResult
    func create(draft: BillDraft, listID: UUID?, people: [BillPerson], payer: BillPerson?, mode: BillMode) throws -> BillSnapshot {
        guard let listID, let me, isAvailable == true else { throw BillStoreError.unavailable }
        guard canCreate(listID: listID) else { throw BillStoreError.forbidden }
        let draft = draft.bounded()
        var bill = BillSnapshot(id: UUID())
        bill.listID = listID
        bill.createdBy = me
        bill.source = draft.source
        bill.mode = mode
        bill.currency = draft.currency
        bill.merchant = draft.merchant
        bill.billDate = draft.billDate
        bill.service = draft.service
        bill.tip = draft.tip
        bill.tax = draft.tax
        bill.discount = draft.discount
        bill.receiptTotalMinor = draft.receiptTotalMinor
        bill.lines = draft.lines.enumerated().map {
            BillSnapshot.Line(id: $1.id, name: $1.name, quantity: $1.quantity, unitPriceMinor: $1.unitPriceMinor,
                              totalMinor: $1.totalMinor, position: $0)
        }
        var ids: [BillPerson: UUID] = [:]
        func add(_ person: BillPerson) {
            let key: BillPerson
            let kind: BillSnapshot.Participant.Kind
            var name: String?
            switch person {
            case .me, .member(userID: me): key = .member(userID: me); kind = .member(userID: me)
            case .member(let user): key = .member(userID: user.lowercased()); kind = .member(userID: user.lowercased())
            case .guest(let typed):
                guard let bounded = BillRules.guestName(typed) else { return }
                key = .guest(name: bounded); kind = .guest; name = bounded
            }
            guard ids[key] == nil else { return }
            let participant = BillSnapshot.Participant(id: UUID(), kind: kind, name: name, position: bill.participants.count)
            bill.participants.append(participant)
            ids[key] = participant.id
        }
        add(.me)
        people.forEach(add)
        switch payer {
        case .me?: bill.payerParticipantID = ids[.member(userID: me)]
        case .member(let user)?: bill.payerParticipantID = ids[.member(userID: user.lowercased())]
        case .guest(let name)?: bill.payerParticipantID = BillRules.guestName(name).flatMap { ids[.guest(name: $0)] }
        case nil: break
        }
        try BillRules.requireWithinBounds(bill)

        let billID = lowerID(bill.id)
        enqueue(BillOp(kind: .insert, table: "bills", rowID: billID, listID: listID, billID: bill.id,
                       body: BillWire.billInsert(bill, listID: listID)))
        let people = bill.participants.map { BillWire.participantInsert($0, billID: bill.id) }
        if !people.isEmpty {
            enqueue(BillOp(kind: .insertMany, table: "bill_participants", rowID: people[0]["id"] as? String ?? billID,
                           listID: listID, billID: bill.id, body: people))
        }
        let lines = bill.lines.map { BillWire.lineInsert($0, billID: bill.id) }
        if !lines.isEmpty {
            enqueue(BillOp(kind: .insertMany, table: "bill_lines", rowID: lines[0]["id"] as? String ?? billID,
                           listID: listID, billID: bill.id, body: lines))
        }
        if let payer = bill.payerParticipantID {
            enqueue(BillOp(kind: .patch, table: "bills", rowID: billID, listID: listID, billID: bill.id,
                           body: ["payer_participant_id": lowerID(payer)]))
        }
        changed(listID)
        announceIfNeeded(bill.id)
        return self.bill(id: bill.id) ?? bill
    }

    func setClaim(parts: Int64, line: UUID, participant: UUID, bill: UUID) throws {
        try setClaims([BillMath.Claim(lineID: line, participantID: participant, parts: parts)], bill: bill)
    }

    func setClaims(_ claims: [BillMath.Claim], bill id: UUID) throws {
        let bill = try existing(id)
        try BillRules.requireOpen(bill)
        for claim in claims where !canClaim(for: claim.participantID, in: bill) { throw BillStoreError.forbidden }
        _ = try BillRules.applyingClaims(claims, to: bill)
        guard let listID = bill.listID else { throw BillStoreError.notFound }
        for claim in claims {
            enqueue(BillOp(kind: .claim, table: "bill_claims", rowID: "\(lowerID(claim.lineID)):\(lowerID(claim.participantID))",
                           listID: listID, billID: id, body: BillWire.claimBody(claim)))
        }
        changed(listID)
    }

    func update(bill edited: BillSnapshot) throws {
        let bill = try managed(edited.id)
        try BillRules.requireOpen(bill)
        var updated = BillRules.header(edited, over: bill)
        if let payer = updated.payerParticipantID, updated.participant(payer) == nil { updated.payerParticipantID = bill.payerParticipantID }
        try BillRules.requireWithinBounds(updated)
        guard let listID = bill.listID else { throw BillStoreError.notFound }
        let patch = BillWire.billPatch(from: bill, to: updated)
        if !patch.isEmpty {
            enqueue(BillOp(kind: .patch, table: "bills", rowID: lowerID(bill.id), listID: listID, billID: bill.id, body: patch))
        }
        if updated.payerParticipantID != bill.payerParticipantID {
            enqueue(BillOp(kind: .patch, table: "bills", rowID: lowerID(bill.id), listID: listID, billID: bill.id,
                           body: ["payer_participant_id": updated.payerParticipantID.map { self.lowerID($0) as Any } ?? NSNull()]))
        }
        changed(listID)
    }

    @discardableResult
    func addParticipant(_ person: BillPerson, bill id: UUID) throws -> UUID {
        let bill = try existing(id)
        try BillRules.requireOpen(bill)
        guard let me, let listID = bill.listID, isMember(listID) else { throw BillStoreError.forbidden }
        let kind: BillSnapshot.Participant.Kind
        var name: String?
        switch person {
        case .me: kind = .member(userID: me)
        case .member(let user): kind = .member(userID: user.lowercased())
        case .guest(let typed):
            guard let bounded = BillRules.guestName(typed) else { throw BillStoreError.notFound }
            kind = .guest; name = bounded
        }
        if case let .member(user) = kind, let existing = bill.participants.first(where: { $0.userID == user }) { return existing.id }
        // Members join themselves; anyone else is added by a manager.
        guard kind == .member(userID: me) || canManage(bill) else { throw BillStoreError.forbidden }
        guard bill.participants.count < ServerBounds.billMaxPeople else { throw BillStoreError.tooManyPeople }
        let participant = BillSnapshot.Participant(id: UUID(), kind: kind, name: name,
                                                   position: BillRules.nextPosition(bill.participants.map(\.position)))
        let row = BillWire.participantInsert(participant, billID: id)
        enqueue(BillOp(kind: .insertMany, table: "bill_participants", rowID: lowerID(participant.id), listID: listID, billID: id,
                       body: [row]))
        changed(listID)
        announceIfNeeded(id)
        return participant.id
    }

    func removeParticipant(_ participant: UUID, bill id: UUID) throws {
        let bill = try existing(id)
        try BillRules.requireOpen(bill)
        guard let person = bill.participant(participant), let listID = bill.listID else { throw BillStoreError.notFound }
        guard (person.userID != nil && person.userID == me && isMember(listID)) || canManage(bill) else { throw BillStoreError.forbidden }
        guard bill.payerParticipantID != participant else { throw BillStoreError.choosePayerFirst }
        tombstone("bill_participants", rowID: lowerID(participant), listID: listID, billID: id)
    }

    @discardableResult
    func addLine(_ line: BillDraft.Line, bill id: UUID) throws -> UUID {
        let bill = try managed(id)
        try BillRules.requireOpen(bill)
        guard let listID = bill.listID else { throw BillStoreError.notFound }
        let new = BillSnapshot.Line(id: line.id, name: line.name, quantity: line.quantity, unitPriceMinor: line.unitPriceMinor,
                                    totalMinor: line.totalMinor, position: BillRules.nextPosition(bill.lines.map(\.position)))
        guard let bounded = BillRules.boundedLine(new) else { throw BillStoreError.notFound }
        var updated = bill
        updated.lines.append(bounded)
        try BillRules.requireWithinBounds(updated)
        enqueue(BillOp(kind: .insertMany, table: "bill_lines", rowID: lowerID(line.id), listID: listID, billID: id,
                       body: [BillWire.lineInsert(bounded, billID: id)]))
        changed(listID)
        announceIfNeeded(id)
        return line.id
    }

    func updateLine(_ line: BillSnapshot.Line, bill id: UUID) throws {
        let bill = try managed(id)
        try BillRules.requireOpen(bill)
        guard let current = bill.line(line.id), let listID = bill.listID, let bounded = BillRules.boundedLine(line) else {
            throw BillStoreError.notFound
        }
        try BillRules.requireQuantityHoldsClaims(bounded, in: bill)
        var updated = bill
        updated.lines = updated.lines.map { $0.id == line.id ? bounded : $0 }
        try BillRules.requireWithinBounds(updated)
        let patch = BillWire.linePatch(from: current, to: bounded)
        guard !patch.isEmpty else { return }
        enqueue(BillOp(kind: .patch, table: "bill_lines", rowID: lowerID(line.id), listID: listID, billID: id, body: patch))
        changed(listID)
    }

    func removeLine(_ line: UUID, bill id: UUID) throws {
        let bill = try managed(id)
        try BillRules.requireOpen(bill)
        guard bill.line(line) != nil, let listID = bill.listID else { throw BillStoreError.notFound }
        tombstone("bill_lines", rowID: lowerID(line), listID: listID, billID: id)
    }

    func close(bill id: UUID) throws {
        let bill = try managed(id)
        guard bill.isOpen, let listID = bill.listID else { return }
        enqueue(BillOp(kind: .patch, table: "bills", rowID: lowerID(id), listID: listID, billID: id, body: ["status": "closed"]))
        changed(listID)
    }

    func reopen(bill id: UUID) throws {
        let bill = try managed(id)
        guard !bill.isOpen, let listID = bill.listID else { return }
        enqueue(BillOp(kind: .patch, table: "bills", rowID: lowerID(id), listID: listID, billID: id, body: ["status": "open"]))
        changed(listID)
    }

    /// A soft delete: the bill goes for everyone on the list.
    func delete(bill id: UUID) throws {
        let bill = try managed(id)
        guard let listID = bill.listID else { throw BillStoreError.notFound }
        tombstone("bills", rowID: lowerID(id), listID: listID, billID: id)
    }

    // MARK: Settlements (M8 builds the UI)

    /// Records who paid whom on a list (`listID`: the list, or a trip's root). `.me` is this account.
    @discardableResult
    func addSettlement(from: BillSettlementSnapshot.Party, to: BillSettlementSnapshot.Party, amountMinor: Int64,
                       currency: String, listID: UUID, billID: UUID?, settledAt: Date? = nil) throws -> UUID {
        guard isAvailable == true, let me else { throw BillStoreError.unavailable }
        guard isMember(listID) else { throw BillStoreError.forbidden }
        guard (1...ServerBounds.billMaxMinor).contains(amountMinor) else { throw BillStoreError.tooLarge }
        let id = UUID()
        var row: [String: Any] = ["id": lowerID(id), "list_id": lowerID(listID), "amount_minor": amountMinor,
                                  "currency": BillDraft.validCurrency(currency) ?? "GBP"]
        func set(_ party: BillSettlementSnapshot.Party, _ side: String) throws {
            switch party {
            case .me: row["\(side)_user_id"] = me
            case .member(let user): row["\(side)_user_id"] = user.lowercased()
            case .guest(let name):
                guard let bounded = BillRules.guestName(name) else { throw BillStoreError.notFound }
                row["\(side)_guest"] = bounded
            case .former: throw BillStoreError.forbidden
            }
        }
        try set(from, "from")
        try set(to, "to")
        if let billID { row["bill_id"] = lowerID(billID) }
        if let settledAt { row["settled_at"] = SupabaseTimestamp.string(from: settledAt) }
        enqueue(BillOp(kind: .insert, table: "bill_settlements", rowID: lowerID(id), listID: listID, billID: billID, body: row))
        changed(listID)
        return id
    }

    /// Marks a settlement settled (or not, with nil).
    func setSettled(_ id: UUID, at date: Date?, listID: UUID) throws {
        guard settlements(listID: listID).contains(where: { $0.id == id }) else { throw BillStoreError.notFound }
        enqueue(BillOp(kind: .patch, table: "bill_settlements", rowID: lowerID(id), listID: listID, billID: nil,
                       body: ["settled_at": date.map { SupabaseTimestamp.string(from: $0) as Any } ?? NSNull()]))
        changed(listID)
    }

    func deleteSettlement(_ id: UUID, listID: UUID) throws {
        guard settlements(listID: listID).contains(where: { $0.id == id }) else { throw BillStoreError.notFound }
        tombstone("bill_settlements", rowID: lowerID(id), listID: listID, billID: nil)
    }

    // MARK: Change helpers

    private func lowerID(_ id: UUID) -> String { id.uuidString.lowercased() }

    /// A bill on screen. Known bills (from memory or the cache) can change offline before this session's
    /// probe has answered; only a server known to lack bills refuses.
    private func existing(_ id: UUID) throws -> BillSnapshot {
        guard isAvailable != false else { throw BillStoreError.unavailable }
        guard let bill = bill(id: id) else { throw BillStoreError.notFound }
        return bill
    }

    private func managed(_ id: UUID) throws -> BillSnapshot {
        let bill = try existing(id)
        guard canManage(bill) else { throw BillStoreError.forbidden }
        return bill
    }

    /// `{"deleted_at": now}`, whole seconds UTC.
    private func tombstone(_ table: String, rowID: String, listID: UUID, billID: UUID?) {
        enqueue(BillOp(kind: .patch, table: table, rowID: rowID, listID: listID, billID: billID,
                       body: ["deleted_at": SupabaseTimestamp.string(from: now())]))
        changed(listID)
    }

    /// Shows the change and sends it.
    private func changed(_ listID: UUID) {
        persistOutbox()
        rebuild(listID)
        launch { [weak self] in await self?.flush() }
    }

    // MARK: Announcing (M7 §4.3)

    /// Whether this device should ask list-notify to announce `bill`: it's this account's open bill, not
    /// announced yet, with at least one line and another member on it. Guests never count.
    static func needsAnnouncement(_ bill: BillSnapshot, me: String?) -> Bool {
        guard let me = me?.lowercased(), bill.createdBy == me, bill.isOpen, bill.notifiedAt == nil, !bill.lines.isEmpty else {
            return false
        }
        return bill.participants.contains { $0.userID != nil && $0.userID != me }
    }

    /// Queues the announcement after everything queued for the bill, once per bill per session.
    private func announceIfNeeded(_ id: UUID) {
        guard let bill = bill(id: id), let listID = bill.listID, Self.needsAnnouncement(bill, me: me),
              !announced.contains(id), !outbox.contains(where: { $0.kind == .notify && $0.billID == id }) else { return }
        announced.insert(id)
        outbox.append(BillOp(kind: .notify, table: "bills", rowID: lowerID(id), listID: listID, billID: id, body: [String: Any]()))
        persistOutbox()
        launch { [weak self] in await self?.flush() }
    }

    // MARK: Outbox: queueing and coalescing (M7 §7.3)

    /// Whether an op still waiting writes `rowID` of `table`.
    private static func writes(_ op: BillOp, table: String, rowID: String) -> Bool {
        guard op.table == table, op.kind != .notify else { return false }
        if op.kind == .insertMany { return op.rows.contains { BillWire.lowerID($0["id"]) == rowID } }
        return op.rowID == rowID
    }

    /// Whether `op` touches `line` (its claims, its row) — what a claim mustn't be moved ahead of.
    private static func touchesLine(_ op: BillOp, line: String) -> Bool {
        switch op.kind {
        case .claim: return op.rowID.hasPrefix(line + ":")
        case .notify: return false
        default: return op.table == "bill_lines" && writes(op, table: "bill_lines", rowID: line)
        }
    }

    /// A patch that changes a row's `status` or sets or clears its `deleted_at` (close, reopen, a delete, a
    /// restore). The server judges what else a write may change by these: a closed bill changes only in a
    /// write that reopens it, and a delete of a closed bill changes nothing else (`bills_guard`). So such a
    /// patch is a barrier, sent alone in its place: nothing merges into it and it merges into nothing
    /// (M7 review S1: Reopen → Edit → Close, coalesced, became one PATCH the guard refused).
    static func isBarrier(_ op: BillOp) -> Bool {
        guard op.kind == .patch, let body = op.body as? [String: Any] else { return false }
        return body["status"] != nil || body["deleted_at"] != nil
    }

    /// Adds `op` to the outbox, merging where that keeps the order safe:
    /// - a patch merges into the bill's last waiting op when that op is a patch or insert of the same row
    ///   that was never sent (later keys win), except that the payer never merges into an insert, and a
    ///   barrier (`isBarrier`) neither merges nor is merged into;
    /// - a claim replaces a waiting claim for the same line and participant in that op's place, unless an
    ///   op on that line came after it (then the old one goes and the new one is appended).
    private func enqueue(_ op: BillOp) {
        switch op.kind {
        case .patch:
            guard !Self.isBarrier(op), let body = op.body as? [String: Any],
                  let index = outbox.lastIndex(where: { $0.billID == op.billID && $0.listID == op.listID && $0.kind != .notify }),
                  outbox[index].id != inFlightOpID, outbox[index].attempts == 0,
                  !Self.isBarrier(outbox[index]),
                  Self.writes(outbox[index], table: op.table, rowID: op.rowID) else { break }
            var target = outbox[index]
            switch target.kind {
            case .patch:
                var merged = target.body as? [String: Any] ?? [:]
                merged.merge(body) { _, new in new }
                target.body = merged
            case .insert where body["payer_participant_id"] == nil:
                var merged = target.body as? [String: Any] ?? [:]
                for (key, value) in body { if value is NSNull { merged[key] = nil } else { merged[key] = value } }
                target.body = merged
            case .insertMany where body["payer_participant_id"] == nil:
                target.body = target.rows.map { row -> [String: Any] in
                    guard BillWire.lowerID(row["id"]) == op.rowID else { return row }
                    var merged = row
                    for (key, value) in body { if value is NSNull { merged[key] = nil } else { merged[key] = value } }
                    return merged
                }
            default:
                outbox.append(op)
                return
            }
            outbox[index] = target
            return
        case .claim:
            guard let index = outbox.firstIndex(where: { $0.kind == .claim && $0.rowID == op.rowID && $0.id != inFlightOpID }) else { break }
            let line = String(op.rowID.prefix { $0 != ":" })
            let movedPast = outbox[(index + 1)...].contains { Self.touchesLine($0, line: line) }
            if movedPast {
                outbox.remove(at: index)
                outbox.append(op)
            } else {
                outbox[index].body = op.body
                outbox[index].attempts = 0
            }
            return
        default:
            break
        }
        outbox.append(op)
    }

    // MARK: Outbox: sending

    /// Sends the outbox in order, one op at a time, while signed in; network trouble backs off (1, 2, 4,
    /// 8, 16, 30 s, then 30 s) and is also retried on reconnect and foreground.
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
        /// Accepted; the rows the write returned (`return=representation`; none for an ignored duplicate).
        case accepted([[String: Any]])
        /// Not now: offline, a timeout, 5xx, 429.
        case later
        /// Refused for good (400, 403, 404, 409, or a PATCH that matched no row): `code` and `message` are
        /// PostgREST's.
        case refused(code: String?, message: String?)
        /// The op was rewritten (a duplicate member remapped, a notify deferred): look again.
        case rewritten
    }

    private func runFlush() async {
        while supabase.isAuthenticated, !supabase.hasPendingAccountDeletion, isAvailable == true, !Task.isCancelled {
            let time = now()
            guard let op = outbox.first(where: { $0.notBefore.map { $0 <= time } ?? true }) else {
                wakeForDeferredNotify()
                return
            }
            let lease = supabase.accountLease
            inFlightOpID = op.id
            if let index = outbox.firstIndex(where: { $0.id == op.id }) { outbox[index].attempts += 1 }
            persistOutbox()
            let sent = await send(outbox.first { $0.id == op.id } ?? op)
            inFlightOpID = nil
            guard lease == supabase.accountLease else { return }
            switch sent {
            case .accepted(let rows):
                failures = 0
                accept(op, rows: rows)
            case .later:
                failures += 1
                scheduleRetry()
                return
            case .refused(let code, let message):
                failures = 0
                await refuse(op, code: code, message: message)
                guard lease == supabase.accountLease else { return }
            case .rewritten:
                continue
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

    /// A notify waiting out its 429 sends once its time comes.
    private func wakeForDeferredNotify() {
        guard let next = outbox.compactMap(\.notBefore).min() else { return }
        let delay = max(0, next.timeIntervalSince(now()))
        retryTask?.cancel()
        retryTask = Task { [weak self] in
            guard let self, await self.sleep(delay), !Task.isCancelled else { return }
            self.retryTask = nil
            await self.flushAfterCurrent()
        }
    }

    /// One REST request, refreshing the session once on a 401.
    private func request(_ path: String, method: String, body: Any? = nil, prefer: String? = nil) async throws -> (status: Int, data: Data) {
        let reply = try await supabase.billRequest(path: path, method: method, body: body, prefer: prefer)
        guard reply.status == 401 else { return reply }
        _ = try await supabase.refreshSession()
        return try await supabase.billRequest(path: path, method: method, body: body, prefer: prefer)
    }

    /// What a reply means for the op (M7 §7.3's table); an accepted reply carries the rows it returned.
    private static func classify(_ status: Int, _ data: Data) -> Sent {
        switch status {
        case 200..<300: return .accepted(BillWire.rows(data))
        case 401, 408, 425, 429, 500...599: return .later
        default: return .refused(code: BillWire.errorCode(data), message: BillWire.errorMessage(data))
        }
    }

    /// Every write asks for the stored row back (`return=representation`), so the device holds the
    /// server's stamp of what it wrote (the echo rule, `BillWire.order`). The member-read policy lets every
    /// writer read it: each write needs a role on the list.
    private func send(_ op: BillOp) async -> Sent {
        do {
            switch op.kind {
            case .insert:
                let reply = try await request("/rest/v1/\(op.table)", method: "POST", body: op.body,
                                              prefer: "resolution=ignore-duplicates,return=representation")
                return Self.classify(reply.status, reply.data)
            case .insertMany:
                var rows: [[String: Any]] = []
                for group in SupabaseManager.columnGroups(op.rows) {
                    let reply = try await request("/rest/v1/\(op.table)", method: "POST", body: group,
                                                  prefer: "resolution=ignore-duplicates,return=representation")
                    let outcome = Self.classify(reply.status, reply.data)
                    if case let .refused(code, _) = outcome, code == "23505", op.table == "bill_participants" {
                        return try await remapDuplicateMembers(op)
                    }
                    guard case let .accepted(returned) = outcome else { return outcome }
                    rows += returned
                }
                return .accepted(rows)
            case .patch:
                let reply = try await request("/rest/v1/\(op.table)?id=eq.\(op.rowID)", method: "PATCH", body: op.body,
                                              prefer: "return=representation")
                guard case let .accepted(rows) = Self.classify(reply.status, reply.data) else { return Self.classify(reply.status, reply.data) }
                return rows.isEmpty ? .refused(code: nil, message: nil) : .accepted(rows)   // no row: RLS refused it
            case .claim:
                let reply = try await request("/rest/v1/bill_claims?on_conflict=line_id,participant_id", method: "POST", body: op.body,
                                              prefer: "resolution=merge-duplicates,return=representation")
                return Self.classify(reply.status, reply.data)
            case .notify:
                return try await sendNotify(op)
            }
        } catch {
            return .later
        }
    }

    /// list-notify (M7 §4.3): a 429 waits its `retryAfter` (at most 120 s) once; 403, 503 and any other
    /// answer drop it silently.
    private func sendNotify(_ op: BillOp) async throws -> Sent {
        guard let billID = op.billID else { return .accepted([]) }
        let reply = try await supabase.notifyBill(listID: op.listID, billID: billID)
        guard reply.status == 429, op.attempts <= 1, let index = outbox.firstIndex(where: { $0.id == op.id }) else {
            return .accepted([])
        }
        let object = (try? JSONSerialization.jsonObject(with: reply.data)) as? [String: Any]
        let wait = min(max(Double(BillWire.int64(object?["retryAfter"]) ?? 60), 1), 120)
        outbox[index].notBefore = now().addingTimeInterval(wait)
        persistOutbox()
        return .rewritten
    }

    /// A duplicate member (`23505`: the same member added from two devices): the server's place is used
    /// instead of this device's, in the snapshot and every later op; a place that was removed comes back.
    private func remapDuplicateMembers(_ op: BillOp) async throws -> Sent {
        guard let billID = op.billID else { return .refused(code: "23505", message: nil) }
        let reply = try await request("/rest/v1/bill_participants?bill_id=eq.\(lowerID(billID))&select=id,user_id,deleted_at",
                                      method: "GET")
        guard (200..<300).contains(reply.status) else { return Self.classify(reply.status, reply.data) }
        let rows = (try? JSONSerialization.jsonObject(with: reply.data)) as? [[String: Any]] ?? []
        var server: [String: (id: String, deleted: Bool)] = [:]
        for row in rows {
            if let user = BillWire.lowerID(row["user_id"]), let id = BillWire.lowerID(row["id"]) { server[user] = (id, BillWire.isTombstone(row)) }
        }
        var remaining: [[String: Any]] = []
        var restores: [BillOp] = []
        for row in op.rows {
            guard let user = BillWire.lowerID(row["user_id"]), let local = BillWire.lowerID(row["id"]),
                  let match = server[user], match.id != local else {
                remaining.append(row)
                continue
            }
            remap(participant: local, to: match.id, billID: billID, after: op.id)
            if match.deleted {
                restores.append(BillOp(kind: .patch, table: "bill_participants", rowID: match.id, listID: op.listID,
                                       billID: billID, body: ["deleted_at": NSNull()]))
            }
        }
        guard let index = outbox.firstIndex(where: { $0.id == op.id }) else { return .rewritten }
        if remaining.count == op.rows.count { return .refused(code: "23505", message: nil) }   // not a member duplicate
        if remaining.isEmpty {
            outbox.replaceSubrange(index...index, with: restores)
        } else {
            outbox[index].body = remaining
            outbox[index].attempts = 0
            outbox.insert(contentsOf: restores, at: index + 1)
        }
        persistOutbox()
        rebuild(op.listID)
        // The server's places show after a pull. A restore trims the returning place's claims on the
        // server, so then the pull waits for the restore to be accepted (`accept`), or it reads them untrimmed.
        if restores.isEmpty { requestPull(op.listID) }
        return .rewritten
    }

    /// Replaces a participant id in the ops after `opID` (claims and the payer).
    private func remap(participant local: String, to server: String, billID: UUID, after opID: UUID) {
        guard let start = outbox.firstIndex(where: { $0.id == opID }) else { return }
        for index in outbox.indices where index > start && outbox[index].billID == billID {
            var op = outbox[index]
            switch op.kind {
            case .claim:
                guard var body = op.body as? [String: Any], BillWire.lowerID(body["participant_id"]) == local else { continue }
                body["participant_id"] = server
                op.body = body
                op.rowID = "\(BillWire.lowerID(body["line_id"]) ?? ""):\(server)"
            case .patch where op.table == "bills":
                guard var body = op.body as? [String: Any], BillWire.lowerID(body["payer_participant_id"]) == local else { continue }
                body["payer_participant_id"] = server
                op.body = body
            case .patch where op.table == "bill_participants" && op.rowID == local:
                op.rowID = server
            default:
                continue
            }
            outbox[index] = op
        }
    }

    /// A patch that brings a removed participant back (a re-join, or the remap's restore).
    private static func isRestore(_ op: BillOp) -> Bool {
        op.kind == .patch && op.table == "bill_participants" && (op.body as? [String: Any])?["deleted_at"] is NSNull
    }

    /// An accepted op becomes the server's state: the rows it returned, by the echo rule (`BillWire.order`),
    /// and the op itself for what the reply didn't carry (an insert's rows ignored as duplicates: already
    /// there; nothing held is overwritten). A pull under way replaces the list's rows, so the returned rows
    /// are replayed over it too. After a restore the list is pulled: the server trimmed the returning
    /// place's claims to what's left (`bill_participants_guard`), and those rows weren't returned.
    private func accept(_ op: BillOp, rows: [[String: Any]]) {
        guard outbox.contains(where: { $0.id == op.id }) else { return }   // its list was forgotten meanwhile
        outbox.removeAll { $0.id == op.id }
        if op.kind != .notify {
            var pull = Self.isRestore(op)
            for row in rows {
                if applyServerRow(row, table: op.table, listID: op.listID) { pull = true }
                pullBuffers[op.listID]?.append(RealtimePostgresChange(kind: .update, table: op.table, record: row, oldRecord: [:]))
            }
            if rows.isEmpty || op.kind == .insert || op.kind == .insertMany {
                var tables = serverRows[op.listID] ?? BillTables()
                Self.apply(op, to: &tables, me: me, now: now())
                serverRows[op.listID] = tables
            }
            if pull { requestPull(op.listID) }
        }
        persistOutbox()
        rebuild(op.listID)
    }

    /// The guard's messages the refusals are told apart by (`20261107160000_bills.sql`).
    static let lineRemovedRefusal = "The line was removed"
    static let claimedRefusal = "Someone already claimed the rest of this line"
    static let quantityBelowClaimsRefusal = "More of this line is claimed than its quantity"

    /// A refused op is dropped (and, for a bill's insert, everything queued for that bill), the list is
    /// pulled again, and the reason is shown (a notify goes silently), unless the account changed meanwhile.
    /// - a claim's `23514`: "<line> was removed from the bill." when the guard says the line was removed or
    ///   the pull no longer has it; "Someone already claimed the rest of <line>." for the capacity refusal
    ///   (or a `23514` without a message); otherwise as below;
    /// - a line edit's `23514` "More of this line is claimed than its quantity": "Unclaim some of <line> first.";
    /// - otherwise "This bill is closed." when the pulled bill is closed, else "You can't change this bill.".
    private func refuse(_ op: BillOp, code: String?, message refusal: String?) async {
        guard outbox.contains(where: { $0.id == op.id }) else { return }   // its list was forgotten meanwhile
        let lease = supabase.accountLease
        let lineID: UUID? = switch op.kind {
        case .claim: BillWire.uuid((op.body as? [String: Any])?["line_id"])
        case .patch where op.table == "bill_lines": BillWire.uuid(op.rowID)
        default: nil
        }
        // The line as the user last saw it, before the op is dropped and the list pulled.
        let lineName = lineID.flatMap { line in op.billID.flatMap(bill(id:))?.line(line)?.name }
        if op.kind == .insert && op.table == "bills", let billID = op.billID {
            outbox.removeAll { $0.billID == billID }
        } else {
            outbox.removeAll { $0.id == op.id }
        }
        persistOutbox()
        rebuild(op.listID)
        guard op.kind != .notify else { return }
        await refresh(listIDs: [op.listID])
        guard lease == supabase.accountLease else { return }
        let pulled = op.billID.flatMap(bill(id:))
        let closed = pulled.map { !$0.isOpen } ?? false
        let error: BillStoreError
        if op.kind == .claim, code == "23514",
           refusal?.hasPrefix(Self.lineRemovedRefusal) == true || lineID.map({ pulled?.line($0) == nil }) == true {
            error = .lineRemoved(line: lineName ?? "This line")
        } else if op.kind == .claim, code == "23514", refusal.map({ $0.hasPrefix(Self.claimedRefusal) }) ?? true {
            error = .claimed(line: lineName ?? "this line")
        } else if op.kind == .patch, op.table == "bill_lines", code == "23514", refusal?.hasPrefix(Self.quantityBelowClaimsRefusal) == true {
            error = .unclaimFirst(line: lineName ?? "this line")
        } else if closed {
            error = .closed
        } else {
            error = .forbidden
        }
        lastError = BillSyncError(listID: op.listID, billID: op.billID, message: error.errorDescription ?? "")
    }

    // MARK: Optimistic state

    /// `op` applied to `tables` as the server will apply it.
    static func apply(_ op: BillOp, to tables: inout BillTables, me: String?, now: Date) {
        let stamp = SupabaseTimestamp.string(from: now)
        let list = op.listID.uuidString.lowercased()
        switch op.kind {
        case .insert, .insertMany:
            for var row in op.rows {
                guard let key = BillTables.key(table: op.table, row: row), tables.row(op.table, key: key) == nil else { continue }
                row["list_id"] = list
                row["created_at"] = stamp
                if op.table == "bills" || op.table == "bill_settlements" { row["created_by"] = me.map { $0 as Any } ?? NSNull() }
                if op.table == "bill_participants" { row["kind"] = row["user_id"] == nil ? "guest" : "member" }
                tables.upsert(row, table: op.table)
            }
        case .patch:
            guard var row = tables.row(op.table, key: op.rowID), let body = op.body as? [String: Any] else { return }
            row.merge(body) { _, new in new }
            if op.table == "bills", let status = body["status"] as? String {
                row["closed_at"] = status == "closed" ? stamp : NSNull()
                row["closed_by"] = status == "closed" ? (me.map { $0 as Any } ?? NSNull()) : NSNull()
            }
            if BillWire.isTombstone(row) { tables.remove(op.rowID, table: op.table) } else { tables.upsert(row, table: op.table) }
        case .claim:
            guard var row = op.body as? [String: Any] else { return }
            row["bill_id"] = op.billID?.uuidString.lowercased()
            row["list_id"] = list
            if (BillWire.int64(row["parts"]) ?? 0) > 0 { tables.upsert(row, table: op.table) } else { tables.remove(op.rowID, table: op.table) }
        case .notify:
            break
        }
    }

    /// Recomputes a list's bills and settlements: its server rows with the unsent ops on top.
    private func rebuild(_ listID: UUID) {
        let pending = outbox.filter { $0.listID == listID }
        guard serverRows[listID] != nil || !pending.isEmpty || billsByList[listID] != nil else { return }
        var tables = serverRows[listID] ?? BillTables()
        let time = now()
        for op in pending { Self.apply(op, to: &tables, me: me, now: time) }
        billsByList[listID] = BillWire.snapshots(tables)
        settlementsByList[listID] = BillWire.settlements(tables)
    }

    // MARK: Availability (M7 §7.1)

    /// Asks the server once per signed-in session whether it has bills (again after an inconclusive answer).
    func probeIfNeeded() async {
        guard isAvailable == nil, supabase.isAuthenticated, !supabase.hasPendingAccountDeletion else { return }
        if let probeTask { return await probeTask.value }
        let lease = supabase.accountLease
        let task = Task { [weak self] in
            guard let self else { return }
            guard let reply = try? await self.supabase.billRequest(path: BillWire.probePath, method: "GET"),
                  lease == self.supabase.accountLease else { return }
            self.isAvailable = BillWire.availability(status: reply.status, data: reply.data)
        }
        probeTask = task
        await task.value
        probeTask = nil
        guard isAvailable == true, lease == supabase.accountLease else { return }
        for listID in Set(outbox.map(\.listID)) { rebuild(listID) }
        onAvailable?()
        launch { [weak self] in await self?.flush() }
    }

    // MARK: Pull and cache (M7 §7.1)

    /// A bill screen (or a shared list's screen) opened on `listID`: its cached bills show at once when
    /// nothing's in memory, then it's pulled, unless a pull of it has started since (the engine pulls a
    /// list's bills when its channel opens: the list's screen asks for both, and one pull does).
    func open(listID: UUID) { open(listIDs: [listID]) }

    /// `open(listID:)` for several lists in one pull: a trip's screen opens every list of its tree, since a stop's
    /// bills ride on the trip's channel (seams review S1).
    func open(listIDs: [UUID]) {
        var seen: Set<UUID> = []
        let ids = listIDs.filter { seen.insert($0).inserted }
        guard !ids.isEmpty else { return }
        for listID in ids where serverRows[listID] == nil {
            guard let cached = loadCache(listID) else { continue }
            serverRows[listID] = cached
            rebuild(listID)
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

    /// The list's rows the stamp couldn't order: one pull, launched once however many rows ask.
    private func requestPull(_ listID: UUID) {
        guard pullsRequested.insert(listID).inserted else { return }
        launch { [weak self] in
            guard let self else { return }
            self.pullsRequested.remove(listID)
            await self.refresh(listIDs: [listID])
        }
    }

    /// Replaces each list's rows with the server's (five paged GETs over all of them), replays over them
    /// what arrived meanwhile (by the echo rule), then puts the unsent ops back on top and caches the rows.
    /// A list already being pulled is pulled once more after; with `mark`, a list whose pull started after
    /// it isn't pulled again (N9: opening a list pulls its bills once).
    func refresh(listIDs: [UUID], unlessPulledAfter mark: Int? = nil) async {
        guard isAvailable == true, supabase.isAuthenticated, !supabase.hasPendingAccountDeletion else { return }
        let wanted = Array(Set(listIDs)).filter { id in mark.map { (pullStarts[id] ?? Int.min) <= $0 } ?? true }
        let busy = wanted.filter { pullsRunning[$0] != nil }
        pullsOwed.formUnion(busy)
        let ids = wanted.filter { pullsRunning[$0] == nil }.sorted { $0.uuidString < $1.uuidString }
        guard !ids.isEmpty else { return }
        let token = UUID()
        pullCount += 1
        for id in ids {
            pullBuffers[id] = []
            pullsRunning[id] = token
            pullStarts[id] = pullCount
        }
        let lease = supabase.accountLease
        let filter = ids.count == 1 ? "eq.\(lowerID(ids[0]))" : "in.(\(ids.map(lowerID).joined(separator: ",")))"
        do {
            async let bills = fetchAll("bills", where: "list_id=\(filter)&deleted_at=is.null")
            async let lines = fetchAll("bill_lines", where: "list_id=\(filter)&deleted_at=is.null")
            async let people = fetchAll("bill_participants", where: "list_id=\(filter)&deleted_at=is.null")
            async let claims = fetchAll("bill_claims", where: "list_id=\(filter)&parts=gt.0")
            async let settlements = fetchAll("bill_settlements", where: "list_id=\(filter)&deleted_at=is.null")
            let fetched = try await [("bills", bills), ("bill_lines", lines), ("bill_participants", people),
                                     ("bill_claims", claims), ("bill_settlements", settlements)]
            guard lease == supabase.accountLease else { throw CancellationError() }
            var byList = Dictionary(uniqueKeysWithValues: ids.map { ($0, BillTables()) })
            for (table, rows) in fetched {
                for row in rows {
                    guard let list = BillWire.uuid(row["list_id"]), byList[list] != nil else { continue }
                    byList[list]?.upsert(row, table: table)
                }
            }
            for id in ids where pullsRunning[id] == token {
                serverRows[id] = byList[id]
                // What arrived while the pull ran, over it; a row the stamp can't order is applied as it came.
                for change in pullBuffers[id] ?? [] {
                    if change.kind == .delete {
                        guard let key = BillTables.key(table: change.table, row: change.oldRecord) else { continue }
                        serverRows[id]?.remove(key, table: change.table)
                    } else {
                        applyServerRow(change.record, table: change.table, listID: id)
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
            rebuild(id)
        }
        let again = pullsOwed.intersection(mine)
        pullsOwed.subtract(again)
        if !again.isEmpty, lease == supabase.accountLease { await refresh(listIDs: Array(again)) }
    }

    private static let pageSize = SupabaseManager.itemPageSize

    /// Every matching row of `table`, in keyset pages ordered by id (claims by line, then participant).
    private func fetchAll(_ table: String, where filter: String) async throws -> [[String: Any]] {
        let isClaims = table == "bill_claims"
        let order = isClaims ? "line_id.asc,participant_id.asc" : "id.asc"
        var rows: [[String: Any]] = []
        var cursor: String?
        for _ in 0..<2_000 {
            var path = "/rest/v1/\(table)?\(filter)&select=*&order=\(order)&limit=\(Self.pageSize)"
            if let cursor { path += "&" + cursor }
            let reply = try await supabase.billRequest(path: path, method: "GET")
            guard (200..<300).contains(reply.status),
                  let page = try JSONSerialization.jsonObject(with: reply.data) as? [[String: Any]] else {
                throw SupabaseError.httpError(statusCode: reply.status, message: "bills pull")
            }
            rows += page
            guard page.count >= Self.pageSize, let last = page.last else { return rows }
            let next: String?
            if isClaims {
                next = BillWire.lowerID(last["line_id"]).flatMap { line in
                    BillWire.lowerID(last["participant_id"]).map {
                        "or=(line_id.gt.\(line),and(line_id.eq.\(line),participant_id.gt.\($0)))"
                    }
                }
            } else {
                next = BillWire.lowerID(last["id"]).map { "id=gt.\($0)" }
            }
            guard let next, next != cursor else { throw SupabaseError.decodingFailed("\(table) paging made no progress") }
            cursor = next
        }
        throw SupabaseError.decodingFailed("\(table) paging exceeded its pages")
    }

    private func cacheURL(_ listID: UUID) -> URL { cacheDirectory.appendingPathComponent("\(lowerID(listID)).json") }

    /// `{"v":1,"scope","fetchedAt","rows":{table: [row]}}`: the server's rows, never the unsent ops.
    private func writeCache(_ listID: UUID) {
        guard let tables = serverRows[listID], scope != "guest" else { return }
        let object: [String: Any] = ["v": 1, "scope": scope, "fetchedAt": Int(now().timeIntervalSince1970), "rows": tables.json]
        guard JSONSerialization.isValidJSONObject(object), let data = try? JSONSerialization.data(withJSONObject: object) else { return }
        try? FileManager.default.createDirectory(at: cacheDirectory, withIntermediateDirectories: true)
        try? data.write(to: cacheURL(listID), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    private func loadCache(_ listID: UUID) -> BillTables? {
        guard let data = try? Data(contentsOf: cacheURL(listID)),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              BillWire.int64(object["v"]) == 1, object["scope"] as? String == scope,
              let rows = object["rows"] as? [String: Any] else { return nil }
        return BillTables(json: rows)
    }

    // MARK: Realtime (M7 §7.4)

    static var tableNames: Set<String> { Set(BillTables.names) }

    /// A bill table's change from the list's channel, into its list's rows by the echo rule
    /// (`BillWire.order`: unless the row held from the server is newer by `updated_at`, whoever wrote it;
    /// a row the stamp can't order is applied and the list pulled). A tombstone or a claim of 0 is held
    /// like any row and hides it. A key-only DELETE removes the row wherever it's held. Rows of a list that
    /// isn't loaded wait for its pull; rows during a pull are also replayed after it.
    func apply(_ change: RealtimePostgresChange) {
        guard BillTables.names.contains(change.table) else { return }
        if change.kind == .delete {
            guard let key = BillTables.key(table: change.table, row: change.oldRecord) else { return }
            for listID in pullBuffers.keys { pullBuffers[listID]?.append(change) }
            for (listID, var tables) in serverRows where tables.row(change.table, key: key) != nil {
                tables.remove(key, table: change.table)
                serverRows[listID] = tables
                rebuild(listID)
            }
            return
        }
        guard let listID = BillWire.uuid(change.record["list_id"]), BillTables.key(table: change.table, row: change.record) != nil else {
            #if DEBUG
            print("SharedBills: skipped an undecodable \(change.table) row")
            #endif
            return
        }
        if pullBuffers[listID] != nil { pullBuffers[listID]?.append(change) }
        guard serverRows[listID] != nil else { return }
        if applyServerRow(change.record, table: change.table, listID: listID) { requestPull(listID) }
        rebuild(listID)
    }

    /// A row from the server into the list's server rows by the echo rule (`BillWire.order`); true when
    /// the stamp couldn't order it (`tied`, `unordered`), so the list should be pulled.
    @discardableResult
    private func applyServerRow(_ row: [String: Any], table: String, listID: UUID) -> Bool {
        guard let key = BillTables.key(table: table, row: row) else { return false }
        var tables = serverRows[listID] ?? BillTables()
        let order = BillWire.order(row, over: tables.row(table, key: key))
        guard order != .older else { return false }
        tables.upsert(row, table: table)
        serverRows[listID] = tables
        return order == .tied || order == .unordered
    }

    // MARK: Outbox file (M7 §7.3)

    /// `{"v":1,"scope":"<user id>","ops":[…]}`, written atomically after each change.
    private func persistOutbox() {
        guard scope != "guest" else { return }
        let object: [String: Any] = ["v": 1, "scope": scope, "ops": outbox.map(\.json)]
        guard JSONSerialization.isValidJSONObject(object), let data = try? JSONSerialization.data(withJSONObject: object) else { return }
        try? FileManager.default.createDirectory(at: outboxURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: outboxURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// The signed-in account's outbox from disk; another account's is ignored.
    private func loadOutbox() {
        guard let data = try? Data(contentsOf: outboxURL),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              BillWire.int64(object["v"]) == 1, object["scope"] as? String == scope, scope != "guest" else { return }
        outbox = (object["ops"] as? [[String: Any]] ?? []).compactMap(BillOp.init(json:))
        for op in outbox where op.kind == .notify { if let bill = op.billID { announced.insert(bill) } }
    }

    // MARK: Account lifecycle (SYNC_SPEC §2.12)

    /// Stops sending (an account transition is starting).
    func suspend() {
        retryTask?.cancel(); retryTask = nil
        flushTask?.cancel()
        for task in tasks.values { task.cancel() }
        tasks = [:]
    }

    /// Sign-out or an account switch: the cache and the outbox go (they're other people's financial
    /// details), and nothing of the old account stays in memory.
    func resetForAccountTransition() {
        suspend()
        flushTask = nil
        probeTask?.cancel(); probeTask = nil
        isAvailable = nil
        serverRows = [:]; billsByList = [:]; settlementsByList = [:]; lastError = nil
        outbox = []; inFlightOpID = nil; failures = 0; pullBuffers = [:]; pullsRunning = [:]; pullsOwed = []
        pullsRequested = []; pullStarts = [:]; announced = []
        try? FileManager.default.removeItem(at: cacheDirectory)
        try? FileManager.default.removeItem(at: outboxURL)
    }

    /// Lists the user is no longer on (removed from, or left; the engine's revocation and leave): their
    /// bills go from memory, from the cache and from the outbox, since they're other people's financial
    /// details (M7 review N8). A pull or a send under way for them doesn't put anything back.
    func forget(listIDs: [UUID]) {
        let ids = Set(listIDs)
        guard !ids.isEmpty else { return }
        for id in ids {
            serverRows[id] = nil; billsByList[id] = nil; settlementsByList[id] = nil
            pullBuffers[id] = nil; pullsRunning[id] = nil; pullStarts[id] = nil
            try? FileManager.default.removeItem(at: cacheURL(id))
        }
        pullsOwed.subtract(ids)
        let count = outbox.count
        outbox.removeAll { ids.contains($0.listID) }
        if outbox.count != count { persistOutbox() }
        if let lastError, ids.contains(lastError.listID) { self.lastError = nil }
    }

    /// The deleted account's cache and outbox, after account deletion. Personal bills aren't touched.
    func removeDeletedAccountData(scope deleted: String) {
        guard deleted == scope else { return }
        resetForAccountTransition()
    }

    /// Clears the toast's error once it's shown.
    func clearError(_ error: BillSyncError) { if lastError == error { lastError = nil } }

    private func launch(_ work: @escaping @MainActor () async -> Void) {
        let id = UUID()
        tasks[id] = Task { [weak self] in
            await work()
            self?.tasks[id] = nil
        }
    }

    /// Waits until every launched pull, send and probe has finished (tests).
    func settle() async {
        for _ in 0..<1_000 {
            if let task = tasks.values.first {
                await task.value
            } else if let flushTask {
                await flushTask.value
            } else {
                return
            }
        }
    }
}
