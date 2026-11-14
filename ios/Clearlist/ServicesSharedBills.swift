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
//  M8 (docs/plans/designs/M8-balances.md §8): a second probe (`bill_recurrences`) says whether the server has
//  balances (`balancesAvailable`); only then are templates bound and pulled, declined payments pulled for 30
//  days, groups, converted plans and quick expenses written, and due recurring bills asked for. Payments go in
//  pending or confirmed as the server decides (both sides agree, §3.5): a group in one POST, an answer through
//  its RPC (op kind `answer`), a cancel, undo or restore of a group by one PATCH `?group_id=eq.<G>`, and the
//  `settlement` alert after a pending record or an answer.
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

/// "This payment is waiting for you to confirm it" (M8 §8.4, §9.10): instead of an error, the recipient's prompt
/// opens for that payment, which is already waiting for this user.
struct SettlementPromptRequest: Identifiable, Equatable {
    let id = UUID()
    let listID: UUID
    let settlementID: UUID
}

/// One queued write of the bill outbox (M7 §7.3). Persisted as
/// `{"id","kind","table","rowID","listID","billID","body","attempts","notBefore","byGroup"}`.
struct BillOp {
    /// `answer` (M8 §8.4): confirm or decline a payment through its RPC, body `{settlementID, confirm}`.
    enum Kind: String { case insert, insertMany, patch, claim, notify, answer }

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
    /// A patch of every row of a group, `?group_id=eq.<rowID>` (M8 §3.5.4: a payment is taken back whole).
    var byGroup = false

    var rows: [[String: Any]] { kind == .insertMany ? body as? [[String: Any]] ?? [] : [body as? [String: Any] ?? [:]] }

    var json: [String: Any] {
        var object: [String: Any] = ["id": id.uuidString.lowercased(), "kind": kind.rawValue, "table": table, "rowID": rowID,
                                     "listID": listID.uuidString.lowercased(), "body": body, "attempts": attempts]
        object["billID"] = billID?.uuidString.lowercased() ?? NSNull()
        if let notBefore { object["notBefore"] = Int(notBefore.timeIntervalSince1970.rounded(.up)) }
        if byGroup { object["byGroup"] = true }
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
              let table = json["table"] as? String, BillTables.allNames.contains(table) || kind == .notify,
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
        byGroup = json["byGroup"] as? Bool ?? false
    }
}

/// A list's raw bill rows by table and key (`id`, or "<line_id>:<participant_id>" for claims).
nonisolated struct BillTables {
    /// M7's five tables: bound and pulled whenever the server has bills.
    static let names = ["bills", "bill_lines", "bill_participants", "bill_claims", "bill_settlements"]
    /// M8's templates: held and cached with the bills, bound and pulled only once the balances probe says yes.
    static let recurrences = "bill_recurrences"
    static let allNames = names + [recurrences]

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

    /// Every M7 table, and the templates when there are any (the cache keeps `v: 1`: a missing key reads as none).
    var json: [String: Any] {
        let names = Self.names + ((tables[Self.recurrences] ?? [:]).isEmpty ? [] : [Self.recurrences])
        return Dictionary(uniqueKeysWithValues: names.map { name in
            (name, (tables[name] ?? [:]).sorted { $0.key < $1.key }.map(\.value) as Any)
        })
    }

    init() {}

    init(json: [String: Any]) {
        for name in Self.allNames {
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
    /// A JSON `true` (`bill_claims.had_none`, M9.10); absent (an older server's row), `false` or `null` read false.
    nonisolated static func isTrue(_ value: Any?) -> Bool {
        guard let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { return value as? Bool == true }
        return number.boolValue
    }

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

    /// The bills in `tables`, newest first: rows without a tombstone, their live lines and people, and on
    /// both the claims (rows with parts > 0) and the "I didn't have any" marks (M9.10 §2.4: rows with parts 0
    /// and `had_none` true; a row without the column reads false). An undecodable row is skipped (the next
    /// pull heals it).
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
        var marks: [UUID: [BillMath.LinePerson]] = [:]
        for row in tables.rows("bill_claims") {
            guard let line = uuid(row["line_id"]), let person = uuid(row["participant_id"]), let bill = uuid(row["bill_id"]),
                  let parts = int64(row["parts"]) else { continue }
            if parts > 0 {
                claims[bill, default: []].append(BillMath.Claim(lineID: line, participantID: person, parts: parts))
            } else if parts == 0, isTrue(row["had_none"]) {
                marks[bill, default: []].append(BillMath.LinePerson(lineID: line, participantID: person))
            }
        }
        var bills: [BillSnapshot] = []
        for row in tables.rows("bills") where !isTombstone(row) {
            guard let id = uuid(row["id"]) else { continue }
            var bill = BillSnapshot(id: id)
            bill.listID = uuid(row["list_id"])
            bill.createdBy = lowerID(row["created_by"])
            bill.source = BillSource(stored: string(row["source"]))
            bill.receiptID = uuid(row["receipt_id"])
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
            bill.hadNone = Set((marks[id] ?? []).filter { lineIDs.contains($0.lineID) && personIDs.contains($0.participantID) })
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

    /// The live settlements in `tables`, newest first. M8's columns (§8.2): the group fields (the paid
    /// ones only all together, with a group), `status` (missing, an M7 server's row: confirmed; a value
    /// this build doesn't know: pending), `confirmed_*`, `declined_at` and list-notify's marks.
    static func settlements(_ tables: BillTables) -> [BillSettlementSnapshot] {
        tables.rows("bill_settlements").filter { !isTombstone($0) }.compactMap(settlement)
            .sorted { ($0.createdAt ?? .distantFuture, $0.id.uuidString) > ($1.createdAt ?? .distantFuture, $1.id.uuidString) }
    }

    /// Payments their recipient declined ("I haven't received it": tombstoned with `declined_at`) on or
    /// after `since`, newest first: the payer's and recorder's phones say so for 30 days (§8.2).
    static func declinedSettlements(_ tables: BillTables, since: Date) -> [BillSettlementSnapshot] {
        tables.rows("bill_settlements").compactMap { row -> BillSettlementSnapshot? in
            guard isTombstone(row), let declined = date(row["declined_at"]), declined >= since else { return nil }
            return settlement(row)
        }.sorted { ($0.declinedAt ?? .distantPast, $0.id.uuidString) > ($1.declinedAt ?? .distantPast, $1.id.uuidString) }
    }

    /// One `bill_settlements` row, or nil when it can't be read.
    static func settlement(_ row: [String: Any]) -> BillSettlementSnapshot? {
        guard let id = uuid(row["id"]), let amount = int64(row["amount_minor"]) else { return nil }
        func party(_ side: String) -> BillSettlementSnapshot.Party {
            if let user = lowerID(row["\(side)_user_id"]) { return .member(userID: user) }
            if let guest = string(row["\(side)_guest"]) { return .guest(name: guest) }
            return .former
        }
        var settlement = BillSettlementSnapshot(id: id, listID: uuid(row["list_id"]), billID: uuid(row["bill_id"]), from: party("from"),
                                                to: party("to"), amountMinor: amount, currency: string(row["currency"]) ?? "GBP",
                                                settledAt: date(row["settled_at"]), createdBy: lowerID(row["created_by"]),
                                                createdAt: date(row["created_at"]))
        settlement.groupID = uuid(row["group_id"])
        if settlement.groupID != nil, let paid = int64(row["paid_minor"]), let code = string(row["paid_currency"]),
           let fxDate = string(row["fx_date"]) {
            settlement.paidMinor = paid
            settlement.paidCurrency = code
            settlement.fxDate = fxDate
        }
        settlement.status = BillSettlementStatus(stored: string(row["status"]))
        settlement.confirmedAt = date(row["confirmed_at"])
        settlement.confirmedBy = lowerID(row["confirmed_by"])
        settlement.declinedAt = date(row["declined_at"])
        settlement.notifiedAt = date(row["notified_at"])
        settlement.answerNotifiedAt = date(row["answer_notified_at"])
        return settlement
    }

    /// The live templates in `tables` (M8 §7), by name then id. An undecodable row is skipped.
    static func recurrences(_ tables: BillTables) -> [RecurrenceSnapshot] {
        tables.rows(BillTables.recurrences).filter { !isTombstone($0) }.compactMap { row -> RecurrenceSnapshot? in
            guard let id = uuid(row["id"]), let list = uuid(row["list_id"]), let name = string(row["name"]),
                  let amount = int64(row["amount_minor"]), let repeats = string(row["repeats"]),
                  let anchor = string(row["anchor_date"]) else { return nil }
            let payer: RecurrenceSnapshot.Payer? = lowerID(row["payer_user_id"]).map { .member(userID: $0) }
                ?? string(row["payer_guest"]).map { .guest(name: $0) }
            let shares = (row["shares"] as? [[String: Any]] ?? []).compactMap { share -> RecurrenceSnapshot.Share? in
                guard let weight = int64(share["weight"]), let parts = int64(share["parts"]) else { return nil }
                return RecurrenceSnapshot.Share(userID: lowerID(share["user_id"]), name: string(share["name"]), weight: weight, parts: parts)
            }
            let index = Int(clamping: int64(row["next_index"]) ?? 0)
            return RecurrenceSnapshot(id: id, listID: list, createdBy: lowerID(row["created_by"]), name: name,
                                      currency: string(row["currency"]) ?? "GBP", amountMinor: amount, repeats: repeats,
                                      anchorDate: anchor, payer: payer, shares: shares, paused: row["paused"] as? Bool ?? false,
                                      nextIndex: index,
                                      nextDue: string(row["next_due"]) ?? RecurrenceDates.date(anchor: anchor, repeats: repeats, index: index) ?? anchor,
                                      lastBillID: uuid(row["last_bill_id"]), updatedAt: date(row["updated_at"]))
        }.sorted { ($0.name, $0.id.uuidString) < ($1.name, $1.id.uuidString) }
    }

    /// The status the server will store a new settlement row with (§3.5.1), for the optimistic copy: pending
    /// when the one who confirms it (`clearlist_settlement_authority`: the recipient; for a converted
    /// settle-up the person who didn't record it) is a member other than the recorder; else confirmed. The
    /// stored row replaces the guess.
    nonisolated static func expectedStatus(_ row: [String: Any], recorder: String?) -> String {
        let from = lowerID(row["from_user_id"]), to = lowerID(row["to_user_id"])
        let confirmer = row["paid_minor"] == nil || row["paid_minor"] is NSNull || from == recorder ? to : from
        guard let confirmer, confirmer != recorder else { return BillSettlementStatus.confirmed.rawValue }
        return BillSettlementStatus.pending.rawValue
    }

    // MARK: Rows sent

    /// A new bill's insert: the required columns, plus merchant, bill_date, receipt_total_minor and a grocery
    /// split's receipt_id (M9.9 §1.5; it's fixed after the insert, so no PATCH or later row ever carries it) only
    /// when set. Never the payer (the server refuses one at insert; it's PATCHed after the people), nor any server
    /// column, nor a `source` of `recurring` (only the server makes those, M8 §8.4: such a draft goes as `manual`).
    static func billInsert(_ bill: BillSnapshot, listID: UUID) -> [String: Any] {
        let source = bill.source == .recurring ? BillSource.manual : bill.source
        var row: [String: Any] = ["id": lower(bill.id), "list_id": lower(listID), "source": source.rawValue,
                                  "mode": bill.mode.rawValue, "currency": bill.currency, "status": bill.status.rawValue]
        for (name, extra) in [("service", bill.service), ("tip", bill.tip), ("tax", bill.tax), ("discount", bill.discount)] {
            row["\(name)_minor"] = extra.amountMinor
            row["\(name)_split"] = extra.split.rawValue
        }
        if let merchant = bill.merchant { row["merchant"] = merchant }
        if let date = bill.billDate { row["bill_date"] = date }
        if let printed = bill.receiptTotalMinor { row["receipt_total_minor"] = printed }
        if let receipt = bill.receiptID { row["receipt_id"] = lower(receipt) }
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

    /// A claim or an unclaim: `{line_id, participant_id, parts}`, never `had_none` (the server clears a mark itself
    /// when parts > 0, and an unclaim must leave a mark alone, M9.10 §2.4).
    static func claimBody(_ claim: BillMath.Claim) -> [String: Any] {
        ["line_id": lower(claim.lineID), "participant_id": lower(claim.participantID), "parts": max(0, claim.parts)]
    }

    /// "I didn't have any" (M9.10 §2.4): the pair's claim upsert with no parts and the mark, set or cleared.
    static func markBody(line: UUID, participant: UUID, hadNone: Bool) -> [String: Any] {
        ["line_id": lower(line), "participant_id": lower(participant), "parts": 0, "had_none": hadNone]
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
    /// trip's lists' `in.(…)` (the trip's one channel carries its stops' bills). With `balances` (the M8
    /// probe said yes), `bill_recurrences` too (§8.3).
    static func bindings(listIDs: [UUID], balances: Bool = false) -> [RealtimePostgresBinding] {
        let ids = Array(Set(listIDs.map(lower))).sorted()
        guard !ids.isEmpty else { return [] }
        let filter = ids.count == 1 ? "list_id=eq.\(ids[0])" : "list_id=in.(\(ids.joined(separator: ",")))"
        let tables = balances ? BillTables.allNames : BillTables.names
        return tables.map { RealtimePostgresBinding(event: "*", table: $0, filter: filter) }
    }

    /// The availability probe: a primary-key lookup that matches nothing, so the server answers from the
    /// index whoever asks. `limit=1` made Postgres scan every bill, through the access helpers, for anyone
    /// who could see none (M7 backend review S2).
    nonisolated static let probePath = "/rest/v1/bills?select=id&id=eq.00000000-0000-0000-0000-000000000000"

    /// The balances probe (M8 §8.1): the same primary-key miss on `bill_recurrences`, which stands for the
    /// whole of `20261107170000` (read by `availability` too).
    nonisolated static let balancesProbePath = "/rest/v1/bill_recurrences?select=id&id=eq.00000000-0000-0000-0000-000000000000"

    /// The extras probe (M9d §1.6.3): the same primary-key miss on `bills`, asking for the column that stands for
    /// the whole of `20261107200000_bill_extras` (grocery splits and "I didn't have any").
    nonisolated static let extrasProbePath = "/rest/v1/bills?select=receipt_id&id=eq.00000000-0000-0000-0000-000000000000"

    /// What the extras probe's reply says: 2xx available; 400 `42703` (no such column: a server without
    /// `20261107200000`) unavailable; anything else unknown (nil, asked again).
    nonisolated static func extrasAvailability(status: Int, data: Data) -> Bool? {
        if (200..<300).contains(status) { return true }
        if status == 400, errorCode(data) == "42703" { return false }
        return nil
    }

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

    /// PostgREST's `hint` from an error body ("This payment is waiting for you to confirm it" names its row).
    nonisolated static func errorHint(_ data: Data) -> String? {
        (try? JSONSerialization.jsonObject(with: data) as? [String: Any])?["hint"] as? String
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
    /// Whether the server has M8's balances (`20261107170000`; the second probe, §8.1): nil until it answers.
    /// While it isn't true there are no templates, groups, converted plans, payment links or quick expenses
    /// on shared lists; once it's false, no shared Mark as Paid either (such a server would count it at once).
    private(set) var balancesAvailable: Bool?
    /// Whether the server has M9d's bill extras (`20261107200000_bill_extras`; the third probe, §1.6.3): nil until
    /// it answers. Grocery splits and "I didn't have any" wait for it to be true; marks already held still show.
    private(set) var extrasAvailable: Bool?
    /// Each list's live recurring templates (M8 §7), by name.
    private(set) var recurrencesByList: [UUID: [RecurrenceSnapshot]] = [:]
    /// Each list's payments declined in the last 30 days (§8.2), newest first.
    private(set) var declinedByList: [UUID: [BillSettlementSnapshot]] = [:]
    /// A payment to confirm instead of recording it again (§9.10), set after the refusal's pull.
    private(set) var confirmRequest: SettlementPromptRequest?
    /// Declined payments this account dismissed on this device ("Dismiss", §9.3).
    private(set) var dismissedDeclined: Set<UUID> = []
    /// Each list's latest successful pull this session ("Showing what this phone last saw.", §9.3).
    private(set) var lastPulled: [UUID: Date] = [:]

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
    /// The device's calendar: a template is due on the device's own date (§2.8).
    @ObservationIgnored private let calendar: Calendar
    @ObservationIgnored private let dismissedURL: URL
    /// What's shown per list (server rows with the unsent ops on top), for a payment's rows taken back.
    @ObservationIgnored private var shown: [UUID: BillTables] = [:]
    /// Recurring bills asked for this session, per template (`recurringPerSession`).
    @ObservationIgnored private var recurringAsks: [UUID: Int] = [:]
    /// The server has no `clearlist_add_recurring_bill` (404 PGRST202): nothing is asked this session.
    @ObservationIgnored private var recurringUnavailable = false
    @ObservationIgnored private var materializing: Set<UUID> = []
    @ObservationIgnored private var materializeOwed: Set<UUID> = []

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
         now: @escaping () -> Date = Date.init, calendar: Calendar = .current) {
        self.supabase = supabase
        self.cacheDirectory = cacheDirectory
        self.outboxURL = outboxURL
        self.sleep = sleep
        self.now = now
        self.calendar = calendar
        dismissedURL = outboxURL.deletingLastPathComponent().appendingPathComponent("bill-dismissed.json")
        loadOutbox()
        loadDismissed()
    }

    private var me: String? { uiTestMe ?? supabase.currentUserId?.lowercased() }
    private var scope: String { supabase.accountScope }
    /// The signed-in account (lowercase): who the device's user is on a bill, and in a grocery split's matching.
    var currentUserID: String? { me }
    /// UI tests only (`seedForUITests`): the account that stands in for the signed-in one.
    @ObservationIgnored private var uiTestMe: String?

    #if DEBUG
    /// UI tests only (`-ClearlistGallery receiptsplit`, M9d §1.7): the bills, balances and extras servers are taken as there,
    /// `me` stands in for the signed-in account and `role` for its role on `listID` (and on no other list: another UI test's
    /// seeded shared list on the same simulator, such as the votes seed's trip, must not become splittable). Nothing is
    /// probed, pulled or sent (signed out, the outbox stays in memory), so a bill made on the list shows from this phone's
    /// own changes.
    func seedForUITests(me: String, role: String = "editor", listID: UUID) {
        suspend()
        uiTestMe = me.lowercased()
        listRole = { $0 == listID ? role : nil }
        isAvailable = true
        balancesAvailable = true
        extrasAvailable = true
    }
    #endif

    // MARK: Reading

    func bills(listID: UUID) -> [BillSnapshot] { billsByList[listID] ?? [] }

    func bill(id: UUID) -> BillSnapshot? {
        for bills in billsByList.values { if let bill = bills.first(where: { $0.id == id }) { return bill } }
        return nil
    }

    func settlements(listID: UUID) -> [BillSettlementSnapshot] { settlementsByList[listID] ?? [] }

    /// `BillStore`'s: shared settlements always have a list.
    func settlements(listID: UUID?) -> [BillSettlementSnapshot] { listID.map { settlements(listID: $0) } ?? [] }

    func recurrences(listID: UUID) -> [RecurrenceSnapshot] { recurrencesByList[listID] ?? [] }

    func recurrence(id: UUID) -> RecurrenceSnapshot? {
        for list in recurrencesByList.values { if let template = list.first(where: { $0.id == id }) { return template } }
        return nil
    }

    /// The declined payments of the last 30 days that the device's user paid or recorded and hasn't dismissed
    /// (the payer and the recorder are told, §9.3).
    func declined(listID: UUID) -> [BillSettlementSnapshot] {
        guard let me else { return [] }
        return (declinedByList[listID] ?? []).filter { settlement in
            !dismissedDeclined.contains(settlement.id) && (BillSettlementSnapshot.userID(settlement.from) == me || settlement.createdBy == me)
        }
    }

    /// Whether a pull of the list's bills succeeded this session (else they're what this phone last saw).
    func hasPulled(listID: UUID) -> Bool { lastPulled[listID] != nil }

    /// Every row held of the payment `settlement` is part of (its group's, live or taken back, by id), or itself.
    func payment(of settlement: BillSettlementSnapshot) -> [BillSettlementSnapshot] {
        guard let group = settlement.groupID, let listID = settlement.listID, let tables = shown[listID] else { return [settlement] }
        let rows = tables.rows("bill_settlements").filter { BillWire.uuid($0["group_id"]) == group }.compactMap(BillWire.settlement)
        return rows.isEmpty ? [settlement] : rows.sorted { $0.id.uuidString.lowercased() < $1.id.uuidString.lowercased() }
    }

    /// The live pending payments on `listIDs` that the device's user is to confirm, one row per payment
    /// (a group's first by id), oldest first: the recipient's prompt (§9.10).
    func toConfirm(listIDs: [UUID]) -> [BillSettlementSnapshot] {
        var seen: Set<UUID> = []
        return listIDs.flatMap { settlements(listID: $0) }.filter(canAnswer)
            .sorted { ($0.createdAt ?? .distantPast, $0.id.uuidString) < ($1.createdAt ?? .distantPast, $1.id.uuidString) }
            .filter { seen.insert($0.groupID ?? $0.id).inserted }
    }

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

    /// On an extras server (§1.6.3), an open bill of a list the device's user is on: their own place, or as one
    /// of its managers a guest's or a former member's (never another member's, M9d §2.1).
    func canMarkHadNone(for participant: UUID, in bill: BillSnapshot) -> Bool {
        guard extrasAvailable == true, bill.isOpen, me != nil, isMember(bill.listID) else { return false }
        return BillRules.canMarkHadNone(participant, in: bill, mine: myParticipantID(in: bill), manages: canManage(bill))
    }

    /// Whether a grocery receipt can be split on the list (M9d §1.2 conditions 2–3): an extras server, and the
    /// device's user can start bills there.
    func canSplitReceipts(listID: UUID) -> Bool { extrasAvailable == true && canCreate(listID: listID) }

    /// The list's live bill splitting `receiptID` (M9d §1.2, "already split"), if it has one.
    func split(receiptID: UUID, listID: UUID) -> BillSnapshot? { bills(listID: listID).first { $0.receiptID == receiptID } }

    // MARK: Who may do what (M8 §3.4, §3.5)

    /// Quick expenses on a shared list wait for the M8 server (an M7 server's CHECK refuses `expense`).
    func canCreateExpense(listID: UUID) -> Bool { balancesAvailable == true && canCreate(listID: listID) }

    /// Whether the device's user may record "from paid to" on the list: they're on the list and one of the
    /// two, or the list's owner (M7's insert policy). Never once the server is known to lack M8 (§3.5.9).
    func canRecord(from: BillSettlementSnapshot.Party, to: BillSettlementSnapshot.Party, listID: UUID) -> Bool {
        guard let me, isMember(listID), isAvailable != false, balancesAvailable != false else { return false }
        let mine = [from, to].contains { $0 == .me || BillSettlementSnapshot.userID($0) == me }
        return mine || listRole(listID) == "owner"
    }

    /// Whether the device's user is the one who confirms this live pending payment (§3.5.2): its recipient,
    /// or for a converted settle-up the person who didn't record it.
    func canAnswer(_ settlement: BillSettlementSnapshot) -> Bool {
        guard let me, isMember(settlement.listID), settlement.status == .pending, settlement.declinedAt == nil else { return false }
        return settlement.confirmerID == me
    }

    /// Taking a payment back (§3.5.4), allowed on every row: a pending one only by its recorder (Cancel
    /// Payment); a confirmed one by its recipient, whoever confirmed it, or the list's owner (Remove
    /// Payment); a declined one by nobody. So the recorder of a converted settle-up the other person
    /// confirmed can't (she received one row only).
    func canRemove(_ settlements: [BillSettlementSnapshot]) -> Bool {
        guard let me, !settlements.isEmpty, isAvailable != false else { return false }
        return settlements.allSatisfy { settlement in
            guard isMember(settlement.listID), settlement.declinedAt == nil else { return false }
            switch settlement.status {
            case .pending: return settlement.createdBy == me
            case .confirmed:
                return BillSettlementSnapshot.userID(settlement.to) == me || settlement.confirmedBy == me
                    || settlement.listID.flatMap(listRole) == "owner"
            }
        }
    }

    /// Bringing a payment back (the toast's Undo): a pending one by its recorder; a confirmed one only by its
    /// recipient or whoever confirmed it, never by the owner in that role (D34); a declined one by nobody.
    func canRestore(_ settlements: [BillSettlementSnapshot]) -> Bool {
        guard let me, !settlements.isEmpty, isAvailable != false else { return false }
        return settlements.allSatisfy { settlement in
            guard isMember(settlement.listID), settlement.declinedAt == nil else { return false }
            switch settlement.status {
            case .pending: return settlement.createdBy == me
            case .confirmed: return BillSettlementSnapshot.userID(settlement.to) == me || settlement.confirmedBy == me
            }
        }
    }

    /// Templates are made by the list's owners and editors, on an M8 server.
    func canCreateRecurrence(listID: UUID) -> Bool { balancesAvailable == true && canCreate(listID: listID) }

    /// A template's managers: its creator, its paying member and the list's owner, while on the list.
    func canManage(_ recurrence: RecurrenceSnapshot) -> Bool {
        guard let me, isMember(recurrence.listID), balancesAvailable == true else { return false }
        return recurrence.createdBy == me || recurrence.payer == .member(userID: me) || listRole(recurrence.listID) == "owner"
    }

    // MARK: Changes (BillStore)

    /// In outbox order: the bill (a grocery split's with its `receipt_id`), its people, its lines, the payer, one
    /// claim per pre-filled claim (lines in step order, people in rank order: M9d §1.5; the creator manages the
    /// bill, so claims for others pass), then the announcement. A grocery split waits for the extras probe, and
    /// a receipt the list already has a live bill for is `.alreadySplit` (the server's index says so too, §1.6.2).
    @discardableResult
    func create(draft: BillDraft, listID: UUID?, people: [BillPerson], payer: BillPerson?, mode: BillMode) throws -> BillSnapshot {
        guard let listID, let me, isAvailable == true else { throw BillStoreError.unavailable }
        guard canCreate(listID: listID) else { throw BillStoreError.forbidden }
        if let receipt = draft.receiptID {
            guard extrasAvailable == true else { throw BillStoreError.unavailable }
            guard split(receiptID: receipt, listID: listID) == nil else { throw BillStoreError.alreadySplit }
        }
        let draft = draft.bounded()
        var bill = BillSnapshot(id: UUID())
        bill.listID = listID
        bill.createdBy = me
        bill.source = draft.source
        bill.receiptID = draft.receiptID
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
        let prefilled = try BillRules.prefilling(draft, into: bill) { person in
            switch person {
            case .me: return ids[.member(userID: me)]
            case .member(let user): return ids[.member(userID: user.lowercased())]
            case .guest(let name): return BillRules.guestName(name).flatMap { ids[.guest(name: $0)] }
            }
        }
        bill = prefilled.bill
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
        for claim in prefilled.claims {
            enqueue(BillOp(kind: .claim, table: "bill_claims", rowID: "\(lowerID(claim.lineID)):\(lowerID(claim.participantID))",
                           listID: listID, billID: bill.id, body: BillWire.claimBody(claim)))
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

    /// The mark op (M9d §2.4): a `claim` op on the pair whose body carries `had_none` (`BillWire.markBody`), so it
    /// coalesces with the pair's claims (the last one wins, in place). Waits for the extras probe. A mark refused
    /// for someone else's place (`42501` "Only they can say they had none") reads "You can't change this bill.".
    func setHadNone(_ hadNone: Bool, line: UUID, participant: UUID, bill id: UUID) throws {
        let bill = try existing(id)
        guard extrasAvailable == true else { throw BillStoreError.unavailable }
        try BillRules.requireOpen(bill)
        guard bill.line(line) != nil, bill.participant(participant) != nil, let listID = bill.listID else { throw BillStoreError.notFound }
        let allowed = hadNone ? canMarkHadNone(for: participant, in: bill) : canClaim(for: participant, in: bill)
        guard allowed else { throw BillStoreError.forbidden }
        guard !BillRules.hasHadNone(hadNone, line: line, participant: participant, in: bill) else { return }
        enqueue(BillOp(kind: .claim, table: "bill_claims", rowID: "\(lowerID(line)):\(lowerID(participant))", listID: listID,
                       billID: id, body: BillWire.markBody(line: line, participant: participant, hadNone: hadNone)))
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

    /// Marks a settlement settled (or not, with nil): M7's call, kept for its wire test. No screen calls it; an M8
    /// server keeps `settled_at` after insert. (M7's one-row delete went in the M8 milestone review: a payment is taken
    /// back whole, by its group, through `remove(settlements:)`.)
    func setSettled(_ id: UUID, at date: Date?, listID: UUID) throws {
        guard settlements(listID: listID).contains(where: { $0.id == id }) else { throw BillStoreError.notFound }
        enqueue(BillOp(kind: .patch, table: "bill_settlements", rowID: lowerID(id), listID: listID, billID: nil,
                       body: ["settled_at": date.map { SupabaseTimestamp.string(from: $0) as Any } ?? NSNull()]))
        changed(listID)
    }

    // MARK: Settle up (M8 §2.6, §3.5, §8.4)

    /// Records a plan on a shared list (a trip's on its root): one row `{id, list_id, amount_minor, currency,
    /// from_* , to_*, settled_at}`, or a group's rows in ONE POST, each with every party column (`null` where
    /// unset, so PostgREST sees one shape), the group id and, for a converted plan, the paid fields. Never a
    /// status: the server decides it, and its returned row replaces the guess shown meanwhile. While the
    /// balances probe hasn't answered, one row is queued as usual; a group needs the M8 server.
    @discardableResult
    func record(_ plan: SettlementPlan, listID: UUID?) throws -> [UUID] {
        guard let listID, let me, isAvailable != false, balancesAvailable != false else { throw BillStoreError.unavailable }
        let grouped = plan.rows.count > 1 || plan.paid != nil
        if grouped, balancesAvailable != true { throw BillStoreError.unavailable }
        try BillRules.requireRecordable(plan)
        guard isMember(listID) else { throw BillStoreError.paymentForbidden }
        for row in plan.rows where !canRecord(from: row.from, to: row.to, listID: listID) { throw BillStoreError.paymentForbidden }
        let group = grouped ? plan.groupID ?? UUID() : nil
        let settledAt = SupabaseTimestamp.string(from: now())
        var rows: [[String: Any]] = []
        for row in plan.rows {
            var body: [String: Any] = ["id": lowerID(UUID()), "list_id": lowerID(listID), "amount_minor": row.amountMinor,
                                       "currency": row.currency, "settled_at": settledAt]
            if let group {
                body["group_id"] = lowerID(group)
                for column in ["from_user_id", "from_guest", "to_user_id", "to_guest"] { body[column] = NSNull() }
                if let paid = plan.paid {
                    body["paid_minor"] = paid.minor
                    body["paid_currency"] = paid.currency
                    body["fx_date"] = paid.fxDate
                }
            }
            for (party, side) in [(row.from, "from"), (row.to, "to")] {
                switch party {
                case .me: body["\(side)_user_id"] = me
                case .member(let user): body["\(side)_user_id"] = user.lowercased()
                case .guest(let name):
                    guard let bounded = BillRules.guestName(name) else { throw BillStoreError.paymentRefused }
                    body["\(side)_guest"] = bounded
                case .former: throw BillStoreError.paymentRefused
                }
            }
            rows.append(body)
        }
        let ids = rows.compactMap { BillWire.uuid($0["id"]) }
        if group == nil {
            enqueue(BillOp(kind: .insert, table: "bill_settlements", rowID: lowerID(ids[0]), listID: listID, billID: nil, body: rows[0]))
        } else {
            enqueue(BillOp(kind: .insertMany, table: "bill_settlements", rowID: lowerID(ids[0]), listID: listID, billID: nil, body: rows))
        }
        changed(listID)
        return ids
    }

    /// Cancel (a pending one, its recorder) or undo (a confirmed one): `{deleted_at: now}`, by `group_id` for
    /// a group (one request, every row: the server refuses a group taken back in part).
    func remove(settlements: [BillSettlementSnapshot]) throws { try takeBack(settlements, restore: false) }

    /// The toast's Undo of a cancel or a removal: `{deleted_at: null}`, the same way.
    func restore(settlements: [BillSettlementSnapshot]) throws { try takeBack(settlements, restore: true) }

    private func takeBack(_ settlements: [BillSettlementSnapshot], restore: Bool) throws {
        guard isAvailable != false else { throw BillStoreError.unavailable }
        guard let first = settlements.first, let listID = first.listID else { throw BillStoreError.notFound }
        let group = first.groupID
        guard settlements.allSatisfy({ $0.groupID == group && $0.listID == listID }), group != nil || settlements.count == 1 else {
            throw BillStoreError.paymentForbidden
        }
        let rows = group == nil ? settlements : payment(of: first)
        guard restore ? canRestore(rows) : canRemove(rows) else { throw BillStoreError.paymentForbidden }
        var op = BillOp(kind: .patch, table: "bill_settlements", rowID: lowerID(group ?? first.id), listID: listID, billID: nil,
                        body: ["deleted_at": restore ? NSNull() as Any : SupabaseTimestamp.string(from: now()) as Any])
        op.byGroup = group != nil
        enqueue(op)
        changed(listID)
    }

    /// "Confirm" (§3.5.2): the `answer` op; the whole payment shows confirmed at once.
    func confirm(settlement: BillSettlementSnapshot) throws { try answer(settlement, confirm: true) }

    /// "I haven't received it" / "Not Yet": final; the whole payment goes at once.
    func decline(settlement: BillSettlementSnapshot) throws { try answer(settlement, confirm: false) }

    private func answer(_ settlement: BillSettlementSnapshot, confirm: Bool) throws {
        guard isAvailable != false, balancesAvailable != false else { throw BillStoreError.unavailable }
        guard let listID = settlement.listID, canAnswer(settlement) else { throw BillStoreError.paymentForbidden }
        enqueue(BillOp(kind: .answer, table: "bill_settlements", rowID: lowerID(settlement.id), listID: listID, billID: nil,
                       body: ["settlementID": lowerID(settlement.id), "confirm": confirm]))
        changed(listID)
    }

    /// The prompt asked for by a refusal is showing (or was put off).
    func clearConfirmRequest(_ request: SettlementPromptRequest) { if confirmRequest == request { confirmRequest = nil } }

    /// "Dismiss" on declined payments: kept per account on this device.
    func dismissDeclined(_ ids: [UUID]) {
        let before = dismissedDeclined.count
        dismissedDeclined.formUnion(ids)
        if dismissedDeclined.count != before { persistDismissed() }
    }

    // MARK: Recurring templates (M8 §7)

    /// The template row from a draft: its own columns (never a server-owned one), shares as
    /// `{"user_id"|"name", "weight", "parts"}` in order, "You" as the device's member, the payer's column
    /// (with `bothPayers`, the other as null too). `editing`: the template an in-place edit changes (its first date
    /// may be older than a new one's window).
    private func recurrenceColumns(_ draft: RecurrenceDraft, bothPayers: Bool, editing: RecurrenceSnapshot? = nil) throws -> [String: Any] {
        guard let me else { throw BillStoreError.unavailable }
        let today = RecurrenceDates.today(now(), calendar: calendar)
        guard draft.validate(today: today, editing: editing).isEmpty,
              let name = ServerBounds.billText(draft.name, limit: ServerBounds.billMerchantLength)
        else { throw BillStoreError.recurrenceForbidden }
        var shares: [[String: Any]] = []
        var seen: Set<String> = []
        let parts = draft.parts()
        for (index, person) in draft.people.enumerated() {
            var share: [String: Any] = ["weight": draft.weights?[index] ?? 1, "parts": parts[index]]
            switch person {
            case .me: share["user_id"] = me
            case .member(let user): share["user_id"] = user.lowercased()
            case .guest(let typed):
                guard let bounded = BillRules.guestName(typed) else { throw BillStoreError.recurrenceForbidden }
                share["name"] = bounded
            }
            let key = (share["user_id"] as? String).map { "m:" + $0 } ?? PartyKey.guestNorm(share["name"] as? String ?? "")
            guard seen.insert(key).inserted else { throw BillStoreError.recurrenceForbidden }
            shares.append(share)
        }
        var row: [String: Any] = ["name": name, "currency": draft.currency, "amount_minor": draft.amountMinor, "repeats": draft.repeats,
                                  "anchor_date": draft.anchorDate, "shares": shares, "paused": draft.paused]
        if bothPayers { row["payer_user_id"] = NSNull(); row["payer_guest"] = NSNull() }
        switch draft.payer {
        case .me?: row["payer_user_id"] = me
        case .member(let user)?: row["payer_user_id"] = user.lowercased()
        case .guest(let typed)?:
            guard let bounded = BillRules.guestName(typed) else { throw BillStoreError.recurrenceForbidden }
            row["payer_guest"] = bounded
        case nil: break
        }
        return row
    }

    /// A new template on a shared list (owners and editors): `{id, list_id, name, currency, amount_minor,
    /// repeats, anchor_date, shares, paused}` + the payer's column. Shown at once with its first date due.
    @discardableResult
    func createRecurrence(_ draft: RecurrenceDraft, listID: UUID) throws -> UUID {
        guard balancesAvailable == true else { throw BillStoreError.unavailable }
        guard canCreateRecurrence(listID: listID) else { throw BillStoreError.recurrenceForbidden }
        guard recurrences(listID: listID).count < ServerBounds.recurrenceMaxPerList else { throw BillStoreError.tooManyRecurrences }
        let id = UUID()
        var row = try recurrenceColumns(draft, bothPayers: false)
        row["id"] = lowerID(id)
        row["list_id"] = lowerID(listID)
        enqueue(BillOp(kind: .insert, table: BillTables.recurrences, rowID: lowerID(id), listID: listID, billID: nil, body: row))
        changed(listID)
        return id
    }

    /// Edits a template (its managers): only the changed columns, the payer's two together. A template's
    /// schedule (`repeats`, `anchor_date`) is never edited in place (a moved anchor would back-fill or skip
    /// bills: BACKEND_REVIEW residual risk 6): the template is replaced, the old one deleted and a new one
    /// made, whose id is returned. Bills already made stay.
    @discardableResult
    func updateRecurrence(_ draft: RecurrenceDraft, id: UUID) throws -> UUID {
        guard balancesAvailable == true else { throw BillStoreError.unavailable }
        guard let current = recurrence(id: id), canManage(current) else { throw BillStoreError.recurrenceForbidden }
        let listID = current.listID
        if draft.repeats != current.repeats || draft.anchorDate != current.anchorDate {
            guard canCreateRecurrence(listID: listID) else { throw BillStoreError.recurrenceForbidden }
            let new = UUID()
            var row = try recurrenceColumns(draft, bothPayers: false)
            row["id"] = lowerID(new)
            row["list_id"] = lowerID(listID)
            enqueue(BillOp(kind: .patch, table: BillTables.recurrences, rowID: lowerID(id), listID: listID, billID: nil,
                           body: ["deleted_at": SupabaseTimestamp.string(from: now())]))
            enqueue(BillOp(kind: .insert, table: BillTables.recurrences, rowID: lowerID(new), listID: listID, billID: nil, body: row))
            changed(listID)
            return new
        }
        let row = try recurrenceColumns(draft, bothPayers: true, editing: current)
        var patch: [String: Any] = [:]
        if (row["name"] as? String) != current.name { patch["name"] = row["name"] }
        if draft.currency != current.currency { patch["currency"] = draft.currency }
        if draft.amountMinor != current.amountMinor { patch["amount_minor"] = draft.amountMinor }
        if draft.paused != current.paused { patch["paused"] = draft.paused }
        let shares = (row["shares"] as? [[String: Any]] ?? []).map {
            RecurrenceSnapshot.Share(userID: $0["user_id"] as? String, name: $0["name"] as? String,
                                     weight: BillWire.int64($0["weight"]) ?? 0, parts: BillWire.int64($0["parts"]) ?? 0)
        }
        if shares != current.shares { patch["shares"] = row["shares"] }
        let payer: RecurrenceSnapshot.Payer? = (row["payer_user_id"] as? String).map { .member(userID: $0) }
            ?? (row["payer_guest"] as? String).map { .guest(name: $0) }
        if payer != current.payer {
            patch["payer_user_id"] = row["payer_user_id"]
            patch["payer_guest"] = row["payer_guest"]
        }
        guard !patch.isEmpty else { return id }
        enqueue(BillOp(kind: .patch, table: BillTables.recurrences, rowID: lowerID(id), listID: listID, billID: nil, body: patch))
        changed(listID)
        return id
    }

    /// Pause stops new bills; resuming skips the dates that passed meanwhile (the server moves on).
    func setPaused(_ paused: Bool, recurrence id: UUID) throws {
        guard balancesAvailable == true else { throw BillStoreError.unavailable }
        guard let current = recurrence(id: id), canManage(current) else { throw BillStoreError.recurrenceForbidden }
        guard current.paused != paused else { return }
        enqueue(BillOp(kind: .patch, table: BillTables.recurrences, rowID: lowerID(id), listID: current.listID, billID: nil,
                       body: ["paused": paused]))
        changed(current.listID)
    }

    /// A tombstone: no more bills; the ones made stay.
    func deleteRecurrence(_ id: UUID) throws {
        guard balancesAvailable == true else { throw BillStoreError.unavailable }
        guard let current = recurrence(id: id), canManage(current) else { throw BillStoreError.recurrenceForbidden }
        tombstone(BillTables.recurrences, rowID: lowerID(id), listID: current.listID, billID: nil)
    }

    // MARK: Quick expenses (M8 §6)

    /// How a shared bill keeps a person: a member by their lowercase id ("You" is the device's member), a
    /// guest by their bounded name.
    private func place(_ person: BillPerson) -> BillRules.Place? {
        guard let me else { return nil }
        switch person {
        case .me: return BillRules.Place(key: .member(userID: me), kind: .member(userID: me), name: nil)
        case .member(let user):
            let id = user.lowercased()
            return BillRules.Place(key: .member(userID: id), kind: .member(userID: id), name: nil)
        case .guest(let typed):
            guard let name = BillRules.guestName(typed) else { return nil }
            return BillRules.Place(key: .guest(name: name), kind: .guest, name: name)
        }
    }

    /// In outbox order: the bill (`status: "open"`, `source: "expense"`), its people, its one line, one claim
    /// per person with parts, the payer, then `{status: "closed"}` (a barrier). No announcement: it's
    /// closed, nobody picks. Waits for the M8 server (M7's CHECK refuses `expense`).
    @discardableResult
    func createExpense(_ expense: QuickExpense, listID: UUID?) throws -> BillSnapshot {
        guard let listID, let me, isAvailable == true, balancesAvailable == true else { throw BillStoreError.unavailable }
        guard canCreate(listID: listID) else { throw BillStoreError.forbidden }
        // Under the id the sheet previewed it with, unless a bill has it (then its pennies may differ by one).
        let id = expense.billID.flatMap { self.bill(id: $0) == nil ? $0 : nil } ?? UUID()
        var base = BillSnapshot(id: id)
        base.listID = listID
        base.createdBy = me
        var bill = try BillRules.expense(expense, over: base, place: place,
                                         placeID: id == expense.billID ? { ExpenseForm.placeID(billID: id, person: $0) } : nil)
        bill.status = .open
        try BillRules.requireWithinBounds(bill)
        let billID = lowerID(bill.id)
        enqueue(BillOp(kind: .insert, table: "bills", rowID: billID, listID: listID, billID: bill.id,
                       body: BillWire.billInsert(bill, listID: listID)))
        let people = bill.participants.map { BillWire.participantInsert($0, billID: bill.id) }
        enqueue(BillOp(kind: .insertMany, table: "bill_participants", rowID: people[0]["id"] as? String ?? billID,
                       listID: listID, billID: bill.id, body: people))
        let lines = bill.lines.map { BillWire.lineInsert($0, billID: bill.id) }
        enqueue(BillOp(kind: .insertMany, table: "bill_lines", rowID: lines[0]["id"] as? String ?? billID,
                       listID: listID, billID: bill.id, body: lines))
        for claim in bill.claims {
            enqueue(BillOp(kind: .claim, table: "bill_claims", rowID: "\(lowerID(claim.lineID)):\(lowerID(claim.participantID))",
                           listID: listID, billID: bill.id, body: BillWire.claimBody(claim)))
        }
        if let payer = bill.payerParticipantID {
            enqueue(BillOp(kind: .patch, table: "bills", rowID: billID, listID: listID, billID: bill.id,
                           body: ["payer_participant_id": lowerID(payer)]))
        }
        enqueue(BillOp(kind: .patch, table: "bills", rowID: billID, listID: listID, billID: bill.id, body: ["status": "closed"]))
        changed(listID)
        return self.bill(id: bill.id) ?? bill
    }

    /// Managers only: `{status: "open"}` (a barrier, when it's closed), the changed header and line fields,
    /// the people who join, absolute claims (0 for people taken out), the payer, the places that go (after
    /// the payer moves off them and their claims are 0: the server refuses either the other way round),
    /// then `{status: "closed"}` (a barrier).
    func updateExpense(_ expense: QuickExpense, bill id: UUID) throws {
        let bill = try managed(id)
        guard bill.source == .expense, let listID = bill.listID else { throw BillStoreError.forbidden }
        var updated = try BillRules.expense(expense, over: bill, place: place)
        updated.status = .closed
        try BillRules.requireWithinBounds(updated)
        let billID = lowerID(id)
        func queue(_ kind: BillOp.Kind, _ table: String, _ rowID: String, _ body: Any) {
            enqueue(BillOp(kind: kind, table: table, rowID: rowID, listID: listID, billID: id, body: body))
        }
        if !bill.isOpen { queue(.patch, "bills", billID, ["status": "open"]) }
        let header = BillWire.billPatch(from: bill, to: updated)
        if !header.isEmpty { queue(.patch, "bills", billID, header) }
        let line = updated.lines[0]
        if let old = bill.line(line.id) {
            let patch = BillWire.linePatch(from: old, to: line)
            if !patch.isEmpty { queue(.patch, "bill_lines", lowerID(line.id), patch) }
        } else {
            queue(.insertMany, "bill_lines", lowerID(line.id), [BillWire.lineInsert(line, billID: id)])
        }
        let joining = updated.participants.filter { bill.participant($0.id) == nil }.map { BillWire.participantInsert($0, billID: id) }
        if let first = joining.first?["id"] as? String { queue(.insertMany, "bill_participants", first, joining) }
        var pairs: [String: (claim: BillMath.Claim, old: Int64)] = [:]
        for claim in bill.claims {
            pairs["\(lowerID(claim.lineID)):\(lowerID(claim.participantID))"] = (BillMath.Claim(lineID: claim.lineID, participantID: claim.participantID, parts: 0), claim.parts)
        }
        for claim in updated.claims {
            let key = "\(lowerID(claim.lineID)):\(lowerID(claim.participantID))"
            pairs[key] = (claim, pairs[key]?.old ?? 0)
        }
        // What shrinks goes first, so no line is ever claimed past its whole on the way (`bill_claims_guard`).
        let ordered = pairs.sorted { ($0.value.claim.parts > $0.value.old ? 1 : 0, $0.key) < ($1.value.claim.parts > $1.value.old ? 1 : 0, $1.key) }
        for (key, pair) in ordered where pair.claim.parts != pair.old {
            guard updated.line(pair.claim.lineID) != nil else { continue }   // a line that goes takes its claims
            queue(.claim, "bill_claims", key, BillWire.claimBody(pair.claim))
        }
        if updated.payerParticipantID != bill.payerParticipantID {
            queue(.patch, "bills", billID, ["payer_participant_id": updated.payerParticipantID.map { self.lowerID($0) as Any } ?? NSNull()])
        }
        for person in bill.participants where updated.participant(person.id) == nil {
            queue(.patch, "bill_participants", lowerID(person.id), ["deleted_at": SupabaseTimestamp.string(from: now())])
        }
        for old in bill.lines where updated.line(old.id) == nil {
            queue(.patch, "bill_lines", lowerID(old.id), ["deleted_at": SupabaseTimestamp.string(from: now())])
        }
        queue(.patch, "bills", billID, ["status": "closed"])
        changed(listID)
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
        guard op.table == table, op.kind != .notify, op.kind != .answer, !op.byGroup else { return false }
        if op.kind == .insertMany { return op.rows.contains { BillWire.lowerID($0["id"]) == rowID } }
        return op.rowID == rowID
    }

    /// Whether `op` touches `line` (its claims, its row) — what a claim mustn't be moved ahead of.
    private static func touchesLine(_ op: BillOp, line: String) -> Bool {
        switch op.kind {
        case .claim: return op.rowID.hasPrefix(line + ":")
        case .notify, .answer: return false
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
        /// Refused for good (400, 403, 404, 409, or a PATCH that matched no row): `code`, `message` and
        /// `hint` are PostgREST's.
        case refused(code: String?, message: String?, hint: String?)
        /// The op was rewritten (a duplicate member remapped, a notify deferred): look again.
        case rewritten
        /// An answer's RPC replied (M8 §3.20): its `status` and the payment's rows as stored.
        case answered(status: String, rows: [[String: Any]])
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
            case .refused(let code, let message, let hint):
                failures = 0
                await refuse(op, code: code, message: message, hint: hint)
                guard lease == supabase.accountLease else { return }
            case .rewritten:
                continue
            case .answered(let status, let rows):
                failures = 0
                await answered(op, status: status, rows: rows)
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
        default: return .refused(code: BillWire.errorCode(data), message: BillWire.errorMessage(data), hint: BillWire.errorHint(data))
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
                // A payment's rows go in one request (the server refuses a group written by two, M8 §3.5.5).
                let groups = op.table == "bill_settlements" ? [op.rows] : SupabaseManager.columnGroups(op.rows)
                for group in groups {
                    let reply = try await request("/rest/v1/\(op.table)", method: "POST", body: group,
                                                  prefer: "resolution=ignore-duplicates,return=representation")
                    let outcome = Self.classify(reply.status, reply.data)
                    if case let .refused(code, _, _) = outcome, code == "23505", op.table == "bill_participants" {
                        return try await remapDuplicateMembers(op)
                    }
                    guard case let .accepted(returned) = outcome else { return outcome }
                    rows += returned
                }
                return .accepted(rows)
            case .patch:
                // A group's rows by its id, in one request (M8 §3.5.4: a payment is taken back whole).
                let column = op.byGroup ? "group_id" : "id"
                let reply = try await request("/rest/v1/\(op.table)?\(column)=eq.\(op.rowID)", method: "PATCH", body: op.body,
                                              prefer: "return=representation")
                guard case let .accepted(rows) = Self.classify(reply.status, reply.data) else { return Self.classify(reply.status, reply.data) }
                return rows.isEmpty ? .refused(code: nil, message: nil, hint: nil) : .accepted(rows)   // no row: RLS refused it
            case .claim:
                let reply = try await request("/rest/v1/bill_claims?on_conflict=line_id,participant_id", method: "POST", body: op.body,
                                              prefer: "resolution=merge-duplicates,return=representation")
                return Self.classify(reply.status, reply.data)
            case .notify:
                return try await sendNotify(op)
            case .answer:
                return try await sendAnswer(op)
            }
        } catch {
            return .later
        }
    }

    /// `rpc/clearlist_confirm_settlement` or `rpc/clearlist_decline_settlement` `{"p_settlement": id}` (§3.20):
    /// 2xx carries `{status, rows}`; anything else is read as any write's reply (404 PGRST202, an older
    /// server, is a refusal; network and 5xx retry).
    private func sendAnswer(_ op: BillOp) async throws -> Sent {
        let confirm = (op.body as? [String: Any])?["confirm"] as? Bool ?? false
        let name = confirm ? "clearlist_confirm_settlement" : "clearlist_decline_settlement"
        let reply = try await request("/rest/v1/rpc/\(name)", method: "POST", body: ["p_settlement": op.rowID])
        guard (200..<300).contains(reply.status) else { return Self.classify(reply.status, reply.data) }
        let object = (try? JSONSerialization.jsonObject(with: reply.data)) as? [String: Any]
        return .answered(status: object?["status"] as? String ?? "", rows: object?["rows"] as? [[String: Any]] ?? [])
    }

    /// An answer's reply (§8.4): `confirmed` / `declined` are done (the stored rows go in by the echo rule)
    /// and announced to the payer; `already` is done; decline's `confirmed` says "This payment was already
    /// confirmed."; `gone` says "This payment was cancelled." and pulls; `forbidden` (or a reply this build
    /// doesn't know) is refused: "You can't change this payment.", pulled.
    private func answered(_ op: BillOp, status: String, rows: [[String: Any]]) async {
        guard outbox.contains(where: { $0.id == op.id }) else { return }   // its list was forgotten meanwhile
        let confirm = (op.body as? [String: Any])?["confirm"] as? Bool ?? false
        if (status == "confirmed" && confirm) || (status == "declined" && !confirm) {
            accept(op, rows: rows)
            let listID = rows.compactMap { BillWire.uuid($0["list_id"]) }.first ?? op.listID
            queueSettlementNotify(op.rowID, listID: listID)
        } else if status == "already" {
            accept(op, rows: rows)
        } else if status == "confirmed" {
            accept(op, rows: rows)
            await explain(op, .paymentConfirmed, pull: false)
        } else if status == "gone" {
            accept(op, rows: rows)
            await explain(op, .paymentGone, pull: true)
        } else {
            await refuse(op, code: "42501", message: nil)
        }
    }

    /// Shows `error` for `op` (after pulling its list with `pull`), unless the account changed meanwhile.
    private func explain(_ op: BillOp, _ error: BillStoreError, pull: Bool) async {
        let lease = supabase.accountLease
        if pull { await refresh(listIDs: [op.listID]) }
        guard lease == supabase.accountLease else { return }
        lastError = BillSyncError(listID: op.listID, billID: op.billID, message: error.errorDescription ?? "")
    }

    /// The `settlement` alert (list-notify, §3.12) for the payment `settlementID` is part of, queued after
    /// everything else, once.
    private func queueSettlementNotify(_ settlementID: String, listID: UUID) {
        guard !outbox.contains(where: { $0.kind == .notify && $0.table == "bill_settlements" && $0.rowID == settlementID }) else { return }
        outbox.append(BillOp(kind: .notify, table: "bill_settlements", rowID: settlementID, listID: listID, billID: nil,
                             body: [String: Any]()))
        persistOutbox()
    }

    /// After a payment's insert: when its stored rows came back pending and not yet announced, its alert to
    /// the one who confirms it (a group once, by its first row's id). An ignored duplicate (its first send
    /// landed, the reply was lost) is judged by the row held.
    private func announcePaymentIfNeeded(_ op: BillOp, stored rows: [[String: Any]]) {
        let ids = Set(op.rows.compactMap { BillWire.lowerID($0["id"]) })
        let candidates = rows.isEmpty
            ? (serverRows[op.listID]?.rows("bill_settlements") ?? []).filter { BillWire.lowerID($0["id"]).map(ids.contains) == true }
            : rows
        let pending = candidates.filter {
            !BillWire.isTombstone($0) && BillSettlementStatus(stored: $0["status"] as? String) == .pending && !($0["notified_at"] is String)
        }.compactMap { BillWire.lowerID($0["id"]) }.sorted()
        guard let first = pending.first else { return }
        queueSettlementNotify(first, listID: op.listID)
    }

    /// list-notify (M7 §4.3): a 429 waits its `retryAfter` (at most 120 s) once; 403, 503 and any other
    /// answer drop it silently.
    private func sendNotify(_ op: BillOp) async throws -> Sent {
        let reply: (status: Int, data: Data)
        if op.table == "bill_settlements" {
            // A payment's step (M8 §3.5.6): `{listId, kind: "settlement", settlementId}`, the same replies.
            guard let settlementID = BillWire.uuid(op.rowID) else { return .accepted([]) }
            reply = try await supabase.notifySettlement(listID: op.listID, settlementID: settlementID)
        } else {
            guard let billID = op.billID else { return .accepted([]) }
            reply = try await supabase.notifyBill(listID: op.listID, billID: billID)
        }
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
        guard let billID = op.billID else { return .refused(code: "23505", message: nil, hint: nil) }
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
        if remaining.count == op.rows.count { return .refused(code: "23505", message: nil, hint: nil) }   // not a member duplicate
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
            // An answer's rows are the whole of it: its guess isn't kept.
            if op.kind != .answer, rows.isEmpty || op.kind == .insert || op.kind == .insertMany {
                var tables = serverRows[op.listID] ?? BillTables()
                Self.apply(op, to: &tables, me: me, now: now(), balances: balancesAvailable)
                serverRows[op.listID] = tables
            }
            if pull { requestPull(op.listID) }
            if op.table == "bill_settlements", op.kind == .insert || op.kind == .insertMany { announcePaymentIfNeeded(op, stored: rows) }
        }
        persistOutbox()
        rebuild(op.listID)
    }

    /// The guard's messages the refusals are told apart by (`20261107160000_bills.sql`).
    static let lineRemovedRefusal = "The line was removed"
    static let claimedRefusal = "Someone already claimed the rest of this line"
    static let quantityBelowClaimsRefusal = "More of this line is claimed than its quantity"
    /// M8's (`20261107170000_balances.sql`).
    static let tooLargeRefusal = "The bill is too large to split"
    static let confirmItRefusal = "This payment is waiting for you to confirm it"
    static let waitingRefusal = "This payment is waiting"
    static let tooManyRecurrencesRefusal = "A list can have at most 20 recurring bills"

    /// How a refused payment write is explained (§8.4, API_CONTRACT §5.21): a record's `23505` "…waiting to be
    /// confirmed" (or "…for you to confirm it" without a usable hint) → already waiting; another `23505`
    /// ("This payment was already recorded") → already recorded; a record's `23514` → couldn't be recorded;
    /// anything else (RLS, someone off the list, an empty PATCH, a group taken back in part, a restore of
    /// someone who's no longer a party, an answer that isn't theirs, an older server) → can't change it.
    static func paymentRefusal(_ op: BillOp, code: String?, message: String?) -> BillStoreError {
        guard op.kind == .insert || op.kind == .insertMany else { return .paymentForbidden }
        switch code {
        case "23505": return message?.hasPrefix(waitingRefusal) == true ? .alreadyPending : .alreadyRecorded
        case "23514": return .paymentRefused
        default: return .paymentForbidden
        }
    }

    /// A refused op is dropped (and, for a bill's insert, everything queued for that bill), the list is
    /// pulled again, and the reason is shown (a notify goes silently), unless the account changed meanwhile.
    /// - a claim's `23514`: "<line> was removed from the bill." when the guard says the line was removed or
    ///   the pull no longer has it; "Someone already claimed the rest of <line>." for the capacity refusal
    ///   (or a `23514` without a message); otherwise as below;
    /// - a line edit's `23514` "More of this line is claimed than its quantity": "Unclaim some of <line> first.";
    /// - a bill insert's `23505` when it carries a `receipt_id` (`bills_one_per_receipt`, M9d §1.6.2): "This receipt
    ///   is already split." (keyed on the code and the body, never on PostgREST's `details`; the pull shows the
    ///   split that's there);
    /// - otherwise "This bill is closed." when the pulled bill is closed, else "You can't change this bill." (a
    ///   mark's `42501` "Only they can say they had none" included).
    private func refuse(_ op: BillOp, code: String?, message refusal: String?, hint: String? = nil) async {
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
        } else if op.kind == .insert || op.kind == .insertMany, op.table == "bill_settlements" || op.table == BillTables.recurrences {
            // A refused record takes what was queued for it (its cancel, its answer) with it.
            let ids = Set(op.rows.compactMap { BillWire.lowerID($0["id"]) } + op.rows.compactMap { BillWire.lowerID($0["group_id"]) })
            outbox.removeAll { $0.id == op.id || ($0.table == op.table && ids.contains($0.rowID)) }
        } else {
            outbox.removeAll { $0.id == op.id }
        }
        persistOutbox()
        rebuild(op.listID)
        guard op.kind != .notify else { return }
        await refresh(listIDs: [op.listID])
        guard lease == supabase.accountLease else { return }
        if op.table == "bill_settlements" {
            // "Waiting for you to confirm it": no error; the prompt for the hinted row opens instead (§9.10).
            if op.kind == .insert || op.kind == .insertMany, code == "23505", refusal?.hasPrefix(Self.confirmItRefusal) == true,
               let settlementID = hint.flatMap(UUID.init(uuidString:)) {
                let listID = settlementsByList.first { $0.value.contains { $0.id == settlementID } }?.key ?? op.listID
                confirmRequest = SettlementPromptRequest(listID: listID, settlementID: settlementID)
                return
            }
            let error = Self.paymentRefusal(op, code: code, message: refusal)
            lastError = BillSyncError(listID: op.listID, billID: op.billID, message: error.errorDescription ?? "")
            return
        }
        if op.table == BillTables.recurrences {
            let error: BillStoreError = code == "23514" && refusal?.hasPrefix(Self.tooManyRecurrencesRefusal) == true
                ? .tooManyRecurrences : .recurrenceForbidden
            lastError = BillSyncError(listID: op.listID, billID: nil, message: error.errorDescription ?? "")
            return
        }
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
        } else if op.table == "bills" || op.table == "bill_lines", code == "23514", refusal?.hasPrefix(Self.tooLargeRefusal) == true {
            error = .tooLarge
        } else if op.kind == .insert, op.table == "bills", code == "23505", (op.body as? [String: Any])?["receipt_id"] != nil {
            error = .alreadySplit
        } else if closed {
            error = .closed
        } else {
            error = .forbidden
        }
        lastError = BillSyncError(listID: op.listID, billID: op.billID, message: error.errorDescription ?? "")
    }

    // MARK: Optimistic state

    /// `op` applied to `tables` as the server will apply it. `balances` is the M8 probe's answer: a payment is
    /// shown with the status the server will give it (§3.5.1), except on a server known to have none.
    static func apply(_ op: BillOp, to tables: inout BillTables, me: String?, now: Date, balances: Bool? = true) {
        let stamp = SupabaseTimestamp.string(from: now)
        let list = op.listID.uuidString.lowercased()
        let meValue: Any = me.map { $0 as Any } ?? NSNull()
        switch op.kind {
        case .insert, .insertMany:
            for var row in op.rows {
                guard let key = BillTables.key(table: op.table, row: row), tables.row(op.table, key: key) == nil else { continue }
                row["list_id"] = list
                row["created_at"] = stamp
                if ["bills", "bill_settlements", BillTables.recurrences].contains(op.table) { row["created_by"] = meValue }
                if op.table == "bill_participants" { row["kind"] = row["user_id"] == nil ? "guest" : "member" }
                if op.table == "bill_settlements", balances != false {
                    let status = BillWire.expectedStatus(row, recorder: me)
                    row["status"] = status
                    if status == BillSettlementStatus.confirmed.rawValue { row["confirmed_at"] = stamp; row["confirmed_by"] = meValue }
                }
                if op.table == BillTables.recurrences, let anchor = row["anchor_date"] as? String, let repeats = row["repeats"] as? String {
                    row["next_index"] = 0
                    row["next_due"] = RecurrenceDates.date(anchor: anchor, repeats: repeats, index: 0) ?? anchor
                }
                tables.upsert(row, table: op.table)
            }
        case .patch:
            guard let body = op.body as? [String: Any] else { return }
            // A group's patch is every row of it (M8 §3.5.4).
            let keys = op.byGroup
                ? tables.rows(op.table).filter { BillWire.lowerID($0["group_id"]) == op.rowID }.compactMap { BillTables.key(table: op.table, row: $0) }
                : [op.rowID]
            for key in keys {
                guard var row = tables.row(op.table, key: key) else { continue }
                row.merge(body) { _, new in new }
                if op.table == "bills", let status = body["status"] as? String {
                    row["closed_at"] = status == "closed" ? stamp : NSNull()
                    row["closed_by"] = status == "closed" ? meValue : NSNull()
                }
                // M8's rows stay held when taken back, so the toast's Undo can bring them back.
                if BillWire.isTombstone(row), op.table != "bill_settlements", op.table != BillTables.recurrences {
                    tables.remove(key, table: op.table)
                } else {
                    tables.upsert(row, table: op.table)
                }
            }
        case .claim:
            // As the server keeps the pair (M9d §2.2): a claim (parts > 0) replaces a mark; a plain unclaim, which
            // never names `had_none`, leaves the held row's mark; a mark op sets or clears it. Held while it's a
            // claim or a mark.
            guard var row = op.body as? [String: Any] else { return }
            row["bill_id"] = op.billID?.uuidString.lowercased()
            row["list_id"] = list
            let parts = BillWire.int64(row["parts"]) ?? 0
            if parts <= 0, row["had_none"] == nil, BillWire.isTrue(tables.row(op.table, key: op.rowID)?["had_none"]) {
                row["had_none"] = true
            }
            if parts > 0 || BillWire.isTrue(row["had_none"]) { tables.upsert(row, table: op.table) } else { tables.remove(op.rowID, table: op.table) }
        case .notify:
            break
        case .answer:
            // The whole payment: confirmed by me, or declined (tombstoned with `declined_at`), while it waits.
            guard let body = op.body as? [String: Any], let id = BillWire.lowerID(body["settlementID"]),
                  let row = tables.row("bill_settlements", key: id) else { return }
            let confirm = body["confirm"] as? Bool ?? false
            let keys = BillWire.lowerID(row["group_id"]).map { group in
                tables.rows("bill_settlements").filter { BillWire.lowerID($0["group_id"]) == group }.compactMap { BillWire.lowerID($0["id"]) }
            } ?? [id]
            for key in keys {
                guard var each = tables.row("bill_settlements", key: key), !BillWire.isTombstone(each),
                      BillSettlementStatus(stored: each["status"] as? String) == .pending else { continue }
                if confirm {
                    each["status"] = BillSettlementStatus.confirmed.rawValue
                    each["confirmed_at"] = stamp
                    each["confirmed_by"] = meValue
                } else {
                    each["deleted_at"] = stamp
                    each["declined_at"] = stamp
                }
                tables.upsert(each, table: "bill_settlements")
            }
        }
    }

    /// Declined payments are shown for this long (§8.2), and pulled for as long.
    static let declinedWindow: TimeInterval = 30 * 86_400

    /// Recomputes a list's bills, settlements and templates: its server rows with the unsent ops on top.
    private func rebuild(_ listID: UUID) {
        let pending = outbox.filter { $0.listID == listID }
        guard serverRows[listID] != nil || !pending.isEmpty || billsByList[listID] != nil else { return }
        var tables = serverRows[listID] ?? BillTables()
        let time = now()
        for op in pending { Self.apply(op, to: &tables, me: me, now: time, balances: balancesAvailable) }
        shown[listID] = tables
        billsByList[listID] = BillWire.snapshots(tables)
        settlementsByList[listID] = BillWire.settlements(tables)
        recurrencesByList[listID] = BillWire.recurrences(tables)
        declinedByList[listID] = BillWire.declinedSettlements(tables, since: time.addingTimeInterval(-Self.declinedWindow))
    }

    // MARK: Availability (M7 §7.1)

    /// Asks the server once per signed-in session whether it has bills, then whether it has M8's balances
    /// (the `bill_recurrences` probe, §8.1) and M9d's bill extras (the `bills.receipt_id` probe, M9d §1.6.3), each
    /// again after an inconclusive answer. When bills or balances turn available, the engine joins its channels
    /// again with the new bindings and pulls (`onAvailable`); the extras bind nothing new (whole rows).
    func probeIfNeeded() async {
        guard isAvailable == nil || (isAvailable == true && (balancesAvailable == nil || extrasAvailable == nil)), supabase.isAuthenticated,
              !supabase.hasPendingAccountDeletion else { return }
        if let probeTask { return await probeTask.value }
        let lease = supabase.accountLease
        let (hadBills, hadBalances) = (isAvailable == true, balancesAvailable == true)
        let task = Task { [weak self] in
            guard let self else { return }
            if self.isAvailable == nil {
                guard let reply = try? await self.supabase.billRequest(path: BillWire.probePath, method: "GET"),
                      lease == self.supabase.accountLease else { return }
                self.isAvailable = BillWire.availability(status: reply.status, data: reply.data)
            }
            // A server without bills has none of M8 or M9d either.
            if self.isAvailable == false { self.balancesAvailable = false; self.extrasAvailable = false }
            guard self.isAvailable == true else { return }
            if self.balancesAvailable == nil {
                guard let reply = try? await self.supabase.billRequest(path: BillWire.balancesProbePath, method: "GET"),
                      lease == self.supabase.accountLease else { return }
                self.balancesAvailable = BillWire.availability(status: reply.status, data: reply.data)
            }
            if self.extrasAvailable == nil {
                guard let reply = try? await self.supabase.billRequest(path: BillWire.extrasProbePath, method: "GET"),
                      lease == self.supabase.accountLease else { return }
                self.extrasAvailable = BillWire.extrasAvailability(status: reply.status, data: reply.data)
            }
        }
        probeTask = task
        await task.value
        probeTask = nil
        guard isAvailable == true, lease == supabase.accountLease, !hadBills || (!hadBalances && balancesAvailable == true) else { return }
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
        // M8 (§8.2): declined payments for 30 days, and the templates, only from a server with balances.
        let balances = balancesAvailable == true
        let since = SupabaseTimestamp.string(from: now().addingTimeInterval(-Self.declinedWindow))
        let settlementFilter = balances ? "list_id=\(filter)&or=(deleted_at.is.null,declined_at.gte.\(since))"
                                        : "list_id=\(filter)&deleted_at=is.null"
        var succeeded: [UUID] = []
        do {
            async let bills = fetchAll("bills", where: "list_id=\(filter)&deleted_at=is.null")
            async let lines = fetchAll("bill_lines", where: "list_id=\(filter)&deleted_at=is.null")
            async let people = fetchAll("bill_participants", where: "list_id=\(filter)&deleted_at=is.null")
            // Every claim row, unclaims and "I didn't have any" marks included (M9d §2.4, decision H4): a pull
            // replaces the held rows, so a `parts` filter would drop the marks. Works with and without the column.
            async let claims = fetchAll("bill_claims", where: "list_id=\(filter)")
            async let settlements = fetchAll("bill_settlements", where: settlementFilter)
            async let recurrences = fetchAll(BillTables.recurrences, where: "list_id=\(filter)&deleted_at=is.null", when: balances)
            let fetched = try await [("bills", bills), ("bill_lines", lines), ("bill_participants", people),
                                     ("bill_claims", claims), ("bill_settlements", settlements), (BillTables.recurrences, recurrences)]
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
                lastPulled[id] = now()
                succeeded.append(id)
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
        // After every successful pull, the recurring bills that are due (§7).
        if balances, !succeeded.isEmpty, lease == supabase.accountLease {
            launch { [weak self] in await self?.materializeDue(listIDs: succeeded) }
        }
        let again = pullsOwed.intersection(mine)
        pullsOwed.subtract(again)
        if !again.isEmpty, lease == supabase.accountLease { await refresh(listIDs: Array(again)) }
    }

    private static let pageSize = SupabaseManager.itemPageSize

    /// `fetchAll`, or nothing when `when` is false (a table this server doesn't have).
    private func fetchAll(_ table: String, where filter: String, when: Bool) async throws -> [[String: Any]] {
        guard when else { return [] }
        return try await fetchAll(table, where: filter)
    }

    // MARK: Recurring bills (M8 §7)

    /// At most this many bills per template per pull (a year of monthly rent after a long absence)…
    static let recurringPerPull = 12
    /// …and this many asks per template per session.
    static let recurringPerSession = 24

    /// Asks the server for each due recurring bill of `listIDs` (§7, §3.18), as the lists' owners and
    /// editors: every live, unpaused template whose next date has come on the device's own calendar, with
    /// `p_index = next_index`, one call at a time, again while it answers `created` and the next date is due
    /// too (at most `recurringPerPull` a pull, `recurringPerSession` asks a session); then pulls each list
    /// that made one or is out of date (`exists`, `stale`). `not_due`, `paused`, `gone` and `forbidden` skip
    /// the template; 404 PGRST202 (no RPC) stops for the session; network trouble and other answers stop
    /// (the next pull asks again). Offline, nothing is made.
    func materializeDue(listIDs: [UUID]) async {
        guard balancesAvailable == true, !recurringUnavailable, supabase.isAuthenticated, !supabase.hasPendingAccountDeletion
        else { return }
        let lease = supabase.accountLease
        let today = RecurrenceDates.today(now(), calendar: calendar)
        var pulls: [UUID] = []
        var passed: [UUID] = []
        defer { for id in pulls where lease == supabase.accountLease { requestPull(id) } }
        for listID in Set(listIDs).sorted(by: { $0.uuidString < $1.uuidString }) where ["owner", "editor"].contains(listRole(listID)) {
            guard materializing.insert(listID).inserted else {
                materializeOwed.insert(listID)
                continue
            }
            defer { materializing.remove(listID) }
            passed.append(listID)
            var pull = false
            defer { if pull { pulls.append(listID) } }
            // A template whose insert hasn't reached the server yet isn't asked for (it would answer forbidden).
            let unsent = Set(outbox.filter { $0.kind == .insert && $0.table == BillTables.recurrences }.map(\.rowID))
            templates: for template in recurrences(listID: listID) where template.isDue(today: today) && !unsent.contains(lowerID(template.id)) {
                var index = template.nextIndex, nextDue = template.nextDue, made = 0
                while made < Self.recurringPerPull, recurringAsks[template.id, default: 0] < Self.recurringPerSession,
                      RecurrenceDates.isDue(nextDue: nextDue, today: today) {
                    recurringAsks[template.id, default: 0] += 1
                    guard let reply = try? await request("/rest/v1/rpc/clearlist_add_recurring_bill", method: "POST",
                                                         body: ["p_recurrence": lowerID(template.id), "p_index": index]),
                          lease == supabase.accountLease else { return }
                    guard (200..<300).contains(reply.status) else {
                        if reply.status == 404, BillWire.errorCode(reply.data) == "PGRST202" { recurringUnavailable = true }
                        return
                    }
                    let object = (try? JSONSerialization.jsonObject(with: reply.data)) as? [String: Any]
                    switch object?["status"] as? String {
                    case "created":
                        made += 1
                        pull = true
                        index = BillWire.int64(object?["next_index"]).map { Int(clamping: $0) } ?? index + 1
                        nextDue = object?["next_due"] as? String ?? template.date(index: index) ?? nextDue
                    case "exists", "stale":
                        pull = true
                        continue templates
                    default:
                        continue templates
                    }
                }
            }
        }
        let again = materializeOwed.intersection(passed)
        materializeOwed.subtract(again)
        if !again.isEmpty { launch { [weak self] in await self?.materializeDue(listIDs: Array(again)) } }
    }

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

    static var tableNames: Set<String> { Set(BillTables.allNames) }

    /// A bill table's change from the list's channel, into its list's rows by the echo rule
    /// (`BillWire.order`: unless the row held from the server is newer by `updated_at`, whoever wrote it;
    /// a row the stamp can't order is applied and the list pulled). A tombstone or a claim of 0 is held
    /// like any row and hides it. A key-only DELETE removes the row wherever it's held. Rows of a list that
    /// isn't loaded wait for its pull; rows during a pull are also replayed after it.
    func apply(_ change: RealtimePostgresChange) {
        guard BillTables.allNames.contains(change.table) else { return }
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

    /// `{"v":1,"scope":"<user id>","ids":[…]}`: the declined payments this account dismissed here.
    private func persistDismissed() {
        guard scope != "guest" else { return }
        let object: [String: Any] = ["v": 1, "scope": scope, "ids": dismissedDeclined.map(lowerID).sorted()]
        guard let data = try? JSONSerialization.data(withJSONObject: object) else { return }
        try? FileManager.default.createDirectory(at: dismissedURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: dismissedURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    private func loadDismissed() {
        guard let data = try? Data(contentsOf: dismissedURL),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              BillWire.int64(object["v"]) == 1, object["scope"] as? String == scope, scope != "guest" else { return }
        dismissedDeclined = Set((object["ids"] as? [String] ?? []).compactMap(UUID.init(uuidString:)))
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
        // M8's: templates, declined payments and what was dismissed, the prompt, the session's asks.
        balancesAvailable = nil; recurrencesByList = [:]; declinedByList = [:]; confirmRequest = nil
        // M9d's extras probe, with the bills probe (§1.6.3).
        extrasAvailable = nil
        dismissedDeclined = []; lastPulled = [:]; shown = [:]
        recurringAsks = [:]; recurringUnavailable = false; materializing = []; materializeOwed = []
        // The prompt's "asked this session" is the old account's session too (T8 review).
        PaymentPromptMemory.reset()
        try? FileManager.default.removeItem(at: cacheDirectory)
        try? FileManager.default.removeItem(at: outboxURL)
        try? FileManager.default.removeItem(at: dismissedURL)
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
            recurrencesByList[id] = nil; declinedByList[id] = nil; lastPulled[id] = nil; shown[id] = nil
            try? FileManager.default.removeItem(at: cacheURL(id))
        }
        if let confirmRequest, ids.contains(confirmRequest.listID) { self.confirmRequest = nil }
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

// MARK: - Grocery splits: the offer (M9d §1.2)

extension GrocerySplit {
    /// Whether to offer splitting a grocery receipt on `target` (the receipt's list as check-off finds it,
    /// `ReceiptCheckOff.targetList`): a shared list that isn't a template, on a server with the bill extras, where
    /// the device's user can start bills (owners and editors), and the draft has a line with something to owe.
    /// Personal lists, viewers, signed-out users and older servers get no offer.
    @MainActor static func canOffer(target: ClearList?, draft: Draft) -> Bool {
        canOffer(target: target, draft: draft, bills: SharedBills.shared)
    }

    /// `canOffer(target:draft:)` against `bills` (tests).
    @MainActor static func canOffer(target: ClearList?, draft: Draft, bills: SharedBills) -> Bool {
        guard let target, target.isSharedRemotely, !target.isTemplate else { return false }
        return bills.canSplitReceipts(listID: target.id) && draft.bill.lines.contains { $0.totalMinor > 0 }
    }

    /// The live bill already splitting `receiptID` on `list` (after `open(listID:)`'s pull), which the offer then
    /// opens instead of a second split ("This receipt is already split.").
    @MainActor static func existingSplit(receiptID: UUID, in list: ClearList?) -> BillSnapshot? {
        existingSplit(receiptID: receiptID, in: list, bills: SharedBills.shared)
    }

    /// `existingSplit(receiptID:in:)` against `bills` (tests).
    @MainActor static func existingSplit(receiptID: UUID, in list: ClearList?, bills: SharedBills) -> BillSnapshot? {
        guard let list, list.isSharedRemotely else { return nil }
        return bills.split(receiptID: receiptID, listID: list.id)
    }
}
