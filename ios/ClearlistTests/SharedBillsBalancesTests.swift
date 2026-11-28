//
//  SharedBillsBalancesTests.swift
//  ClearlistTests
//
//  M8's shared-store tests (docs/plans/designs/M8-balances.md §8, §11.2): `SharedBills` over `BillServer`
//  answering as a server with `20261107170000_balances.sql` (its settlement guard and "cancel, undo or
//  restore" policy, the group-whole rule, the answer RPCs, the templates and `clearlist_add_recurring_bill`,
//  the payment handles). Payments both sides agree to: recorded pending or confirmed as the server decides,
//  announced, answered, cancelled, undone and restored whole, refused and explained; the balances probe gating
//  the template bindings and pulls; an M7 server's behaviour. Android ports these under the same names
//  (`core/data` `SharedBillsTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func lowered(_ id: UUID) -> String { id.uuidString.lowercased() }
/// Sam and Alex, other members of the list.
private let sam = "00000000-0000-4000-8000-00000000005a"
private let alex = "00000000-0000-4000-8000-0000000000a1"
private let groupMessage = "A group is one payment between two people, recorded at once"

private func payload(_ request: BillServer.Request) -> [String: Any] { request.body as? [String: Any] ?? [:] }
private func payloads(_ request: BillServer.Request) -> [[String: Any]] {
    request.body as? [[String: Any]] ?? [request.body as? [String: Any] ?? [:]]
}
private func names(_ requests: [BillServer.Request]) -> [String] {
    requests.map { "\($0.method) \($0.path.replacingOccurrences(of: "/rest/v1/", with: ""))" }
}
private func number(_ value: Any?) -> Int64? { (value as? NSNumber)?.int64Value }
private func stub(_ status: Int, _ json: Any) -> (Data, URLResponse) {
    ((try? JSONSerialization.data(withJSONObject: json)) ?? Data("[]".utf8),
     HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
}

// MARK: - The server, as 20261107170000 has it

extension BillServer {
    private static let balancesRPCs: Set<String> = ["clearlist_confirm_settlement", "clearlist_decline_settlement",
                                                    "clearlist_add_recurring_bill", "clearlist_payment_links"]

    private func send(_ status: Int, _ json: Any) -> (Data, URLResponse) { stub(status, json) }

    private static func params(_ query: String) -> [String: String] {
        Dictionary(query.split(separator: "&").map { part -> (String, String) in
            let pair = part.split(separator: "=", maxSplits: 1).map(String.init)
            return (pair[0], pair.count > 1 ? pair[1] : "")
        }, uniquingKeysWith: { first, _ in first })
    }

    private static func lists(_ filter: String) -> Set<String> {
        filter.hasPrefix("eq.") ? [String(filter.dropFirst(3))] : Set(filter.dropFirst(4).dropLast().split(separator: ",").map(String.init))
    }

    /// A party as the guard compares them: an account, or a guest's NFC-lowercased name.
    private static func party(_ row: [String: Any], _ side: String) -> String? {
        if let user = row["\(side)_user_id"] as? String { return "m:" + user.lowercased() }
        if let guest = row["\(side)_guest"] as? String { return "g:" + guest.precomposedStringWithCanonicalMapping.lowercased() }
        return nil
    }

    /// `clearlist_settlement_authority`: its recipient; a converted settle-up's other person than its recorder.
    func authority(_ row: [String: Any]) -> String? {
        let from = row["from_user_id"] as? String, to = row["to_user_id"] as? String
        return row["paid_minor"] is NSNumber && from != row["created_by"] as? String ? from : to
    }

    private var clockText: String { SupabaseTimestamp.string(from: clock) }

    /// M8's answers (nil: M7's `respond` answers). Without the migration: no templates (PGRST205), no RPCs
    /// (PGRST202), no handle columns (42703).
    func respondBalances(_ request: URLRequest) -> (Data, URLResponse)? {
        let url = request.url!
        let method = request.httpMethod ?? "GET"
        let path = url.path
        let query = url.query ?? ""
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) }
        let representation = request.value(forHTTPHeaderField: "Prefer")?.contains("return=representation") == true
        if var replies = scripted[path], !replies.isEmpty {
            let next = replies.removeFirst()
            scripted[path] = replies
            return send(next.status, next.body)
        }
        let params = Self.params(query)
        if path == "/rest/v1/bill_recurrences", params["id"] == "eq.00000000-0000-0000-0000-000000000000", params["select"] == "id" {
            switch hasBalances {
            case true?: return send(200, [[String: Any]]())
            case false?: return send(404, ["code": "PGRST205", "message": "Could not find the table 'public.bill_recurrences'"])
            case nil: return send(503, ["message": "unavailable"])
            }
        }
        let rpc = path.hasPrefix("/rest/v1/rpc/") ? String(path.dropFirst("/rest/v1/rpc/".count)) : nil
        let handleWrite = (body as? [String: Any])?.keys.contains { $0.hasPrefix("pay_") } == true
        guard hasBalances == true else {
            if path == "/rest/v1/bill_recurrences" { return send(404, ["code": "PGRST205", "message": "Could not find the table"]) }
            if let rpc, Self.balancesRPCs.contains(rpc) { return send(404, ["code": "PGRST202", "message": "Could not find the function"]) }
            if path == "/rest/v1/clearlist_profiles", query.contains("pay_") || handleWrite {
                return send(400, ["code": "42703", "message": "column clearlist_profiles.pay_monzo does not exist"])
            }
            if path == "/functions/v1/fx" { return send(404, ["error": "Not found"]) }
            return nil
        }
        if let rpc, missingRPCs.contains(rpc) { return send(404, ["code": "PGRST202", "message": "Could not find the function"]) }
        if method != "GET", failsWrites, path.hasPrefix("/rest/v1/bill") || rpc != nil { return send(503, ["message": "unavailable"]) }
        let fields = body as? [String: Any] ?? [:]
        switch (method, path) {
        case ("GET", "/rest/v1/bill_settlements"): return getSettlements(params)
        case ("POST", "/rest/v1/bill_settlements"): return postSettlements(body, representation: representation)
        case ("PATCH", "/rest/v1/bill_settlements"): return patchSettlements(params, fields, representation: representation)
        case ("GET", "/rest/v1/bill_recurrences"): return getRecurrences(params)
        case ("POST", "/rest/v1/bill_recurrences"): return postRecurrence(fields, representation: representation)
        case ("PATCH", "/rest/v1/bill_recurrences"): return patchRecurrence(params, fields, representation: representation)
        case ("POST", "/rest/v1/rpc/clearlist_confirm_settlement"): return answer(fields, confirm: true)
        case ("POST", "/rest/v1/rpc/clearlist_decline_settlement"): return answer(fields, confirm: false)
        case ("POST", "/rest/v1/rpc/clearlist_add_recurring_bill"): return addRecurringBill(fields)
        case ("POST", "/rest/v1/rpc/clearlist_payment_links"):
            return role == "revoked" ? send(403, ["code": "42501", "message": "Not a member of this list"]) : send(200, paymentLinkRows)
        case ("GET", "/rest/v1/clearlist_profiles") where query.contains("pay_"):
            return send(200, params["id"] == "eq.\(userID)" ? [profile] : [])
        case ("PATCH", "/rest/v1/clearlist_profiles") where handleWrite:
            return patchProfile(params, fields)
        case ("POST", "/functions/v1/fx"): return send(500, ["error": "Not scripted"])
        default: return nil
        }
    }

    // MARK: Settlements (bill_settlements_guard, the update policy, bill_settlements_group_whole)

    private func getSettlements(_ params: [String: String]) -> (Data, URLResponse) {
        let lists = Self.lists(params["list_id"] ?? "")
        let since = params["or"].flatMap { or -> Date? in
            guard let range = or.range(of: "declined_at.gte.") else { return nil }
            return SupabaseTimestamp.parse(String(or[range.upperBound...].dropLast()))
        }
        let matching = rows("bill_settlements").filter { row in
            guard let list = row["list_id"] as? String, lists.contains(list) else { return false }
            let live = !(row["deleted_at"] is String)
            if params["deleted_at"] == "is.null" { return live }
            if let since { return live || (SupabaseTimestamp.parse(row["declined_at"] as? String).map { $0 >= since } ?? false) }
            return true
        }
        return send(200, matching)
    }

    /// At insert: the caller stamped; both people, different; the status; a group whole in this request, by
    /// one of its two people when converted, at most 20 rows; the same payment while one waits, or recorded
    /// or confirmed in the last 5 minutes. All of the request or none of it.
    private func postSettlements(_ body: Any?, representation: Bool) -> (Data, URLResponse) {
        guard role != "revoked" else { return send(403, ["code": "42501", "message": "Not a member of this list"]) }
        let incoming = (body as? [[String: Any]]) ?? [body as? [String: Any] ?? [:]]
        let before = tables["bill_settlements"] ?? [:]
        var staged = before
        var inserted: [[String: Any]] = []
        for var row in incoming {
            guard let id = row["id"] as? String else { continue }
            if before[id] != nil { continue }   // ignore-duplicates: a retry
            for column in ["from_user_id", "from_guest", "to_user_id", "to_guest", "group_id", "paid_minor", "paid_currency", "fx_date",
                           "bill_id", "deleted_at"] where row[column] == nil { row[column] = NSNull() }
            row["created_by"] = userID
            row["created_at"] = clockText
            row["updated_at"] = stamp()
            row["last_modified_by"] = userID
            if !(row["settled_at"] is String) { row["settled_at"] = clockText }
            guard let from = Self.party(row, "from"), let to = Self.party(row, "to"), from != to else {
                return send(400, ["code": "23514", "message": "A settlement is between two people on the list"])
            }
            if let confirmer = authority(row), confirmer != userID, !inactiveUsers.contains(confirmer) {
                row["status"] = "pending"; row["confirmed_at"] = NSNull(); row["confirmed_by"] = NSNull()
            } else {
                row["status"] = "confirmed"; row["confirmed_at"] = clockText; row["confirmed_by"] = userID
            }
            row["declined_at"] = NSNull(); row["notified_at"] = NSNull(); row["answer_notified_at"] = NSNull()
            let group = row["group_id"] as? String
            if let group {
                let earlier = before.values.contains { $0["group_id"] as? String == group }
                let byAParty = !(row["paid_minor"] is NSNumber) || row["from_user_id"] as? String == userID || row["to_user_id"] as? String == userID
                let count = staged.values.filter { $0["group_id"] as? String == group }.count
                if earlier || !byAParty || count >= 20 { return send(400, ["code": "23514", "message": groupMessage]) }
            }
            let same = before.values.filter { other in
                !(other["deleted_at"] is String) && Self.party(other, "from") == from && Self.party(other, "to") == to
                    && other["currency"] as? String == row["currency"] as? String && number(other["amount_minor"]) == number(row["amount_minor"])
                    && (group == nil || other["group_id"] as? String != group)
            }
            let waiting = same.filter { $0["status"] as? String == "pending" }
            if let mine = waiting.first(where: { authority($0) == userID }) {
                return send(409, ["code": "23505", "message": "This payment is waiting for you to confirm it", "hint": mine["id"] ?? ""])
            }
            if !waiting.isEmpty { return send(409, ["code": "23505", "message": "This payment is waiting to be confirmed"]) }
            let recent = same.contains { other in
                guard other["status"] as? String == "confirmed",
                      let at = SupabaseTimestamp.parse((other["confirmed_at"] as? String) ?? (other["created_at"] as? String)) else { return false }
                return clock.timeIntervalSince(at) < 300
            }
            if recent { return send(409, ["code": "23505", "message": "This payment was already recorded"]) }
            staged[id] = row
            inserted.append(row)
        }
        if let broken = groupBroken(staged, touched: inserted) { return broken }
        tables["bill_settlements"] = staged
        return send(201, representation ? inserted : [])
    }

    /// "cancel, undo or restore": only `deleted_at` changes; a pending one by its recorder, a confirmed one by
    /// its recipient, its confirmer, or the owner while live; a declined one by nobody. A restore of a group
    /// with a declined row, or a write that leaves a group part deleted, is refused whole.
    private func patchSettlements(_ params: [String: String], _ fields: [String: Any], representation: Bool) -> (Data, URLResponse) {
        let none = send(200, [[String: Any]]())
        guard role != "revoked" else { return none }
        let column: String, value: String
        if let id = params["id"] { column = "id"; value = String(id.dropFirst(3)) }
        else if let group = params["group_id"] { column = "group_id"; value = String(group.dropFirst(3)) }
        else { return none }
        var staged = tables["bill_settlements"] ?? [:]
        var changed: [[String: Any]] = []
        for (key, row) in staged where row[column] as? String == value {
            let live = !(row["deleted_at"] is String)
            let status = row["status"] as? String
            let allowed = !(row["declined_at"] is String)
                && ((status == "pending" && row["created_by"] as? String == userID)
                    || (status == "confirmed" && (row["to_user_id"] as? String == userID || row["confirmed_by"] as? String == userID
                                                  || (live && role == "owner"))))
            guard allowed else { continue }
            var new = row
            if fields.keys.contains("deleted_at") { new["deleted_at"] = fields["deleted_at"] }
            if !live, new["deleted_at"] is NSNull, let group = row["group_id"] as? String,
               staged.values.contains(where: { $0["group_id"] as? String == group && $0["declined_at"] is String }) {
                return send(400, ["code": "23514", "message": groupMessage])
            }
            new["updated_at"] = stamp()
            new["last_modified_by"] = userID
            staged[key] = new
            changed.append(new)
        }
        if let broken = groupBroken(staged, touched: changed) { return broken }
        tables["bill_settlements"] = staged
        return send(200, representation ? changed : [])
    }

    private func groupBroken(_ rows: [String: [String: Any]], touched: [[String: Any]]) -> (Data, URLResponse)? {
        for group in Set(touched.compactMap { $0["group_id"] as? String }) {
            let states = Set(rows.values.filter { $0["group_id"] as? String == group }.map { $0["deleted_at"] is String })
            if states.count > 1 { return send(400, ["code": "23514", "message": groupMessage]) }
        }
        return nil
    }

    /// `clearlist_answer_settlement`: the whole payment, only while every row is live and pending.
    private func answer(_ fields: [String: Any], confirm: Bool) -> (Data, URLResponse) {
        guard let id = fields["p_settlement"] as? String else { return send(403, ["code": "42501", "message": "Not allowed"]) }
        guard role != "revoked", let row = row("bill_settlements", id), authority(row) == userID else {
            return send(200, ["status": "forbidden"])
        }
        let group = row["group_id"] as? String
        var payment = group.map { group in rows("bill_settlements").filter { $0["group_id"] as? String == group } } ?? [row]
        let live = payment.filter { !($0["deleted_at"] is String) }
        let pending = live.filter { $0["status"] as? String == "pending" }.count
        let confirmed = live.filter { $0["status"] as? String == "confirmed" }.count
        let declined = payment.filter { $0["declined_at"] is String }.count
        let status: String
        if pending == payment.count { status = confirm ? "confirmed" : "declined" }
        else if confirmed == payment.count { status = confirm ? "already" : "confirmed" }
        else if declined == payment.count && !confirm { status = "already" }
        else { status = "gone" }
        if pending == payment.count {
            payment = payment.map { row in
                var row = row
                if confirm { row["status"] = "confirmed"; row["confirmed_at"] = clockText; row["confirmed_by"] = userID }
                else { row["deleted_at"] = clockText; row["declined_at"] = clockText }
                row["updated_at"] = stamp()
                row["last_modified_by"] = userID
                tables["bill_settlements"]?[row["id"] as? String ?? ""] = row
                return row
            }
        }
        return send(200, ["status": status, "rows": payment.sorted { ($0["id"] as? String ?? "") < ($1["id"] as? String ?? "") }])
    }

    // MARK: Templates (bill_recurrences_guard, its policies, clearlist_add_recurring_bill)

    private func getRecurrences(_ params: [String: String]) -> (Data, URLResponse) {
        let lists = Self.lists(params["list_id"] ?? "")
        return send(200, rows("bill_recurrences").filter { row in
            (row["list_id"] as? String).map(lists.contains) == true && !(params["deleted_at"] == "is.null" && row["deleted_at"] is String)
        })
    }

    private static let recurrenceServerOwned: Set<String> = ["id", "list_id", "created_by", "next_index", "next_due", "last_bill_id",
                                                             "created_at", "updated_at", "last_modified_by"]

    private func postRecurrence(_ body: [String: Any], representation: Bool) -> (Data, URLResponse) {
        guard ["owner", "editor"].contains(role) else {
            return send(403, ["code": "42501", "message": "new row violates row-level security policy for table \"bill_recurrences\""])
        }
        guard let id = body["id"] as? String, let list = body["list_id"] as? String else { return send(400, ["code": "23502"]) }
        guard row("bill_recurrences", id) == nil else { return send(201, [[String: Any]]()) }
        let live = rows("bill_recurrences").filter { $0["list_id"] as? String == list && !($0["deleted_at"] is String) }.count
        guard live < 20 else { return send(400, ["code": "23514", "message": "A list can have at most 20 recurring bills"]) }
        var row = body
        for key in Self.recurrenceServerOwned where key != "id" && key != "list_id" { row[key] = nil }
        row["created_by"] = userID
        row["created_at"] = stamp()
        row["updated_at"] = stamp()
        row["last_modified_by"] = userID
        row["deleted_at"] = NSNull()
        row["next_index"] = 0
        row["last_bill_id"] = NSNull()
        if row["paused"] == nil { row["paused"] = false }
        for column in ["payer_user_id", "payer_guest"] where row[column] == nil { row[column] = NSNull() }
        row["next_due"] = RecurrenceDates.date(anchor: row["anchor_date"] as? String ?? "", repeats: row["repeats"] as? String ?? "", index: 0)
        tables["bill_recurrences", default: [:]][id] = row
        return send(201, representation ? [row] : [])
    }

    private func patchRecurrence(_ params: [String: String], _ fields: [String: Any], representation: Bool) -> (Data, URLResponse) {
        let none = send(200, [[String: Any]]())
        guard let id = params["id"].map({ String($0.dropFirst(3)) }), var row = row("bill_recurrences", id), !(row["deleted_at"] is String),
              role != "revoked",
              row["created_by"] as? String == userID || row["payer_user_id"] as? String == userID || role == "owner" else { return none }
        for (key, value) in fields where !Self.recurrenceServerOwned.contains(key) { row[key] = value }
        row["next_due"] = RecurrenceDates.date(anchor: row["anchor_date"] as? String ?? "", repeats: row["repeats"] as? String ?? "",
                                               index: Int(number(row["next_index"]) ?? 0))
        row["updated_at"] = stamp()
        row["last_modified_by"] = userID
        tables["bill_recurrences"]?[id] = row
        return send(200, representation ? [row] : [])
    }

    /// Makes the template's `p_index`-th bill when it's due and next (closed, source `recurring`, one line, a
    /// place and claim per share, the payer), or says why not.
    private func addRecurringBill(_ fields: [String: Any]) -> (Data, URLResponse) {
        guard let id = fields["p_recurrence"] as? String, let index = number(fields["p_index"]) else {
            return send(403, ["code": "42501", "message": "Not allowed"])
        }
        guard ["owner", "editor"].contains(role), var template = row("bill_recurrences", id) else { return send(200, ["status": "forbidden"]) }
        if template["deleted_at"] is String { return send(200, ["status": "gone"]) }
        let next = number(template["next_index"]) ?? 0
        let due = template["next_due"] as? String ?? ""
        if index < next { return send(200, ["status": "exists", "bill_id": NSNull(), "next_index": next, "next_due": due]) }
        if index > next { return send(200, ["status": "stale", "next_index": next, "next_due": due]) }
        if template["paused"] as? Bool == true { return send(200, ["status": "paused", "next_index": next, "next_due": due]) }
        let tomorrow = RecurrenceDates.today(clock.addingTimeInterval(86_400), calendar: BillClock.calendar)
        if due > tomorrow { return send(200, ["status": "not_due", "next_index": next, "next_due": due]) }
        let list = template["list_id"] as? String ?? ""
        let bill = UUID().uuidString.lowercased(), line = UUID().uuidString.lowercased()
        func store(_ table: String, _ row: [String: Any]) {
            var row = row
            row["list_id"] = list
            row["created_at"] = stamp()
            row["updated_at"] = stamp()
            row["last_modified_by"] = userID
            if table != "bill_claims" { row["deleted_at"] = NSNull() }
            guard let key = BillTables.key(table: table, row: row) else { return }
            tables[table, default: [:]][key] = row
        }
        var payer: String?
        var places: [String: String] = [:]   // a share's user id or name → its place
        for (position, share) in (template["shares"] as? [[String: Any]] ?? []).enumerated() {
            let place = UUID().uuidString.lowercased()
            if let user = share["user_id"] as? String {
                store("bill_participants", ["id": place, "bill_id": bill, "user_id": user, "kind": "member", "name": user.capitalized,
                                            "position": position])
                places["m:" + user] = place
            } else if let name = share["name"] as? String {
                store("bill_participants", ["id": place, "bill_id": bill, "name": name, "kind": "guest", "position": position])
                places["g:" + name] = place
            }
            if let parts = number(share["parts"]), parts > 0 {
                store("bill_claims", ["line_id": line, "participant_id": place, "bill_id": bill, "parts": parts])
            }
        }
        if let user = template["payer_user_id"] as? String { payer = places["m:" + user] ?? {
            let place = UUID().uuidString.lowercased()
            store("bill_participants", ["id": place, "bill_id": bill, "user_id": user, "kind": "member", "position": places.count])
            return place
        }() }
        if let name = template["payer_guest"] as? String { payer = places["g:" + name] }
        store("bills", ["id": bill, "created_by": userID, "source": "recurring", "mode": "one_paid", "currency": template["currency"] ?? "GBP",
                        "merchant": template["name"] ?? "", "bill_date": due, "status": "closed", "closed_at": clockText, "closed_by": userID,
                        "notified_at": NSNull(), "payer_participant_id": payer ?? NSNull(), "recurrence_id": id, "recurrence_index": index,
                        "service_minor": 0, "tip_minor": 0, "tax_minor": 0, "discount_minor": 0])
        store("bill_lines", ["id": line, "bill_id": bill, "name": template["name"] ?? "", "quantity": 1,
                             "total_minor": template["amount_minor"] ?? 0, "position": 0])
        let after = Int(next) + 1
        let nextDue = RecurrenceDates.date(anchor: template["anchor_date"] as? String ?? "", repeats: template["repeats"] as? String ?? "",
                                           index: after) ?? due
        template["next_index"] = after
        template["next_due"] = nextDue
        template["last_bill_id"] = bill
        template["updated_at"] = stamp()
        tables["bill_recurrences"]?[id] = template
        return send(200, ["status": "created", "bill_id": bill, "next_index": after, "next_due": nextDue])
    }

    // MARK: Payment handles (the own-row policy and the format CHECKs)

    private func patchProfile(_ params: [String: String], _ fields: [String: Any]) -> (Data, URLResponse) {
        guard params["id"] == "eq.\(userID)" else { return send(200, [[String: Any]]()) }   // another's row: nothing matches
        for (key, value) in fields {
            guard let provider = PaymentProvider(rawValue: String(key.dropFirst(4))) else { continue }
            if let handle = value as? String, !provider.isValid(handle) {
                return send(400, ["code": "23514", "message": "new row for relation \"clearlist_profiles\" violates check constraint "
                                    + "\"clearlist_profiles_pay_\(provider.rawValue)_format\""])
            }
            profile[key] = value
        }
        return send(200, [profile])
    }

    // MARK: Test helpers

    /// A settlement as another phone's write left it (stamped now on the server's clock unless `at` is given).
    @discardableResult
    func putSettlement(list: UUID, id: UUID = UUID(), from: String? = nil, fromGuest: String? = nil, to: String? = nil,
                       toGuest: String? = nil, amount: Int64, currency: String = "GBP", status: String?, createdBy: String,
                       group: UUID? = nil, paid: (Int64, String, String)? = nil, confirmedBy: String? = nil, at: Date? = nil,
                       deleted: Date? = nil, declined: Date? = nil) -> UUID {
        let time = SupabaseTimestamp.string(from: at ?? clock)
        var row: [String: Any] = ["id": lowered(id), "list_id": lowered(list), "amount_minor": amount, "currency": currency,
                                  "from_user_id": from ?? NSNull(), "from_guest": fromGuest ?? NSNull(), "to_user_id": to ?? NSNull(),
                                  "to_guest": toGuest ?? NSNull(), "created_by": createdBy, "created_at": time, "settled_at": time,
                                  "group_id": group.map(lowered) ?? NSNull(), "paid_minor": paid?.0 ?? NSNull(),
                                  "paid_currency": paid?.1 ?? NSNull(), "fx_date": paid?.2 ?? NSNull(), "bill_id": NSNull()]
        if let status {
            row["status"] = status
            row["confirmed_by"] = status == "confirmed" ? confirmedBy ?? createdBy : NSNull()
            row["confirmed_at"] = status == "confirmed" ? time : NSNull()
            row["declined_at"] = declined.map { SupabaseTimestamp.string(from: $0) } ?? NSNull()
            row["notified_at"] = NSNull()
            row["answer_notified_at"] = NSNull()
        }
        if let deleted = deleted ?? declined { row["deleted_at"] = SupabaseTimestamp.string(from: deleted) }
        put("bill_settlements", row, by: createdBy)
        return id
    }

    /// Changes a stored settlement as another phone would (a new stamp, no realtime).
    func changeSettlement(_ id: UUID, _ change: (inout [String: Any]) -> Void) {
        guard var row = row("bill_settlements", lowered(id)) else { return }
        change(&row)
        put("bill_settlements", row)
    }
}

// MARK: - The tests

@MainActor private func balancesDevice(role: String = "owner") async -> BillDevice {
    let device = BillDevice()
    device.server.hasBalances = true
    device.role = role
    await device.start()
    return device
}

private func one(_ from: BillSettlementSnapshot.Party, _ to: BillSettlementSnapshot.Party, _ amount: Int64,
                 _ currency: String = "GBP") -> SettlementPlan {
    SettlementPlan(rows: [SettlementPlan.Row(from: from, to: to, amountMinor: amount, currency: currency)], groupID: nil, paid: nil)
}

/// A shared list on the device for an engine test.
@MainActor private func engineList(_ device: BillDevice) throws -> (ModelContext, ClearList) {
    let container = try ModelContainer(for: ClearList.self, ListItem.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    let context = ModelContext(container)
    let list = ClearList(name: "Flat")
    list.isSharedRemotely = true
    list.sharedAccountScope = device.me
    list.shareRole = "owner"
    list.shareOwnerId = device.me
    context.insert(list)
    try context.save()
    return (context, list)
}

extension SharedBillsTests {
    @Test func settlementStatusDecodesMissingAsConfirmedAndUnknownAsPending() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        let server = device.server
        let old = server.putSettlement(list: list, from: sam, to: device.me, amount: 100, status: nil, createdBy: sam)   // an M7 row
        let confirmed = server.putSettlement(list: list, from: sam, to: device.me, amount: 200, status: "confirmed", createdBy: sam,
                                             confirmedBy: device.me)
        let pending = server.putSettlement(list: list, from: sam, to: device.me, amount: 300, status: "pending", createdBy: sam)
        let odd = server.putSettlement(list: list, from: sam, to: device.me, amount: 400, status: "disputed", createdBy: sam)
        await device.bills.refresh(listIDs: [list])
        let shown = Dictionary(uniqueKeysWithValues: device.bills.settlements(listID: list).map { ($0.id, $0) })
        #expect(shown[old]?.status == .confirmed, "No status (an M7 server's row): it counts")
        #expect(shown[confirmed]?.status == .confirmed && shown[confirmed]?.confirmedBy == device.me && shown[confirmed]?.confirmedAt != nil)
        #expect(shown[pending]?.status == .pending && shown[pending]?.confirmedBy == nil)
        #expect(shown[odd]?.status == .pending, "A status this build doesn't know never counts")
        // Balances count the confirmed ones; the others wait, added up.
        let ledger = BalanceMath.ledger(bills: [], settlements: device.bills.settlements(listID: list))
        #expect(ledger.nets["GBP"]?[PartyKey.member(sam)] == 300)
        #expect(ledger.pending.map(\.amount) == [700] && ledger.pending.first?.from == PartyKey.member(sam))
        // The paid fields only all together, and only with a group.
        var row: [String: Any] = ["id": lowered(UUID()), "amount_minor": 5, "paid_minor": 10, "paid_currency": "GBP", "fx_date": "2026-11-12"]
        #expect(BillWire.settlement(row)?.paidMinor == nil)
        row["group_id"] = lowered(UUID())
        #expect(BillWire.settlement(row)?.paidMinor == 10 && BillWire.settlement(row)?.fxDate == "2026-11-12")
        row["fx_date"] = NSNull()
        #expect(BillWire.settlement(row)?.paidMinor == nil && BillWire.settlement(row)?.groupID != nil)
    }

    @Test func aPaymentToAMemberIsRecordedPendingAndAnnounced() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        device.server.offline = true
        let ids = try device.bills.record(one(.me, .member(userID: sam), 2340), listID: list)
        let shown = try #require(device.bills.settlements(listID: list).first)
        #expect(shown.id == ids[0] && shown.status == .pending && shown.createdBy == device.me, "Shown at once, waiting for Sam")
        #expect(BalanceMath.ledger(bills: [], settlements: device.bills.settlements(listID: list)).nets.isEmpty, "It doesn't count yet")

        device.server.offline = false
        device.server.clearLog()
        await device.bills.flush()
        await device.bills.settle()
        let writes = device.server.writes
        #expect(names(writes) == ["POST bill_settlements", "POST /functions/v1/list-notify"])
        let insert = payload(writes[0])
        #expect(Set(insert.keys) == ["id", "list_id", "amount_minor", "currency", "from_user_id", "to_user_id", "settled_at"],
                "Never the status or its columns: the server decides")
        #expect(insert["from_user_id"] as? String == device.me && insert["to_user_id"] as? String == sam)
        #expect(writes[0].prefer == "resolution=ignore-duplicates,return=representation")
        let settledAt = try #require(insert["settled_at"] as? String)
        #expect(settledAt.range(of: #"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$"#, options: .regularExpression) != nil)
        #expect(payload(writes[1]) as NSDictionary == ["listId": lowered(list), "kind": "settlement", "settlementId": lowered(ids[0])])
        #expect(writes[1].timeout == 20)
        #expect(device.server.row("bill_settlements", lowered(ids[0]))?["status"] as? String == "pending")
        #expect(device.bills.settlements(listID: list).first?.status == .pending && device.bills.outbox.isEmpty)

        // Received by me, or paid to a guest: it counts at once, and nobody's told.
        device.server.clearLog()
        try device.bills.record(one(.member(userID: sam), .me, 1000), listID: list)
        try device.bills.record(one(.me, .guest(name: "Jo"), 500), listID: list)
        #expect(device.bills.settlements(listID: list).filter { $0.status == .confirmed }.count == 2, "Confirmed at once")
        await device.bills.settle()
        #expect(names(device.server.writes) == ["POST bill_settlements", "POST bill_settlements"])

        // The stored row's status wins: a payment to an account being deleted counts at once.
        device.server.inactiveUsers = [alex]
        device.server.clearLog()
        let toAlex = try device.bills.record(one(.me, .member(userID: alex), 700), listID: list)[0]
        #expect(device.bills.settlements(listID: list).first { $0.id == toAlex }?.status == .pending, "The guess")
        await device.bills.settle()
        #expect(device.bills.settlements(listID: list).first { $0.id == toAlex }?.status == .confirmed, "The server's")
        #expect(names(device.server.writes) == ["POST bill_settlements"], "Nothing to announce")

        // A reply lost after the insert landed: the retry is an ignored duplicate, and the alert still goes once.
        let server = device.server
        let lost = TestBox(false)
        server.intercept = { request in
            guard !lost.value, request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_settlements" else { return nil }
            lost.value = true
            _ = server.respond(request)
            throw URLError(.networkConnectionLost)
        }
        device.clock.retries = true
        server.clearLog()
        let retried = try device.bills.record(one(.me, .member(userID: sam), 990), listID: list)[0]
        await device.bills.settle()
        for _ in 0..<20 { await Task.yield() }
        await device.bills.settle()
        #expect(names(server.writes) == ["POST bill_settlements", "POST bill_settlements", "POST /functions/v1/list-notify"])
        #expect(payload(server.writes[2])["settlementId"] as? String == lowered(retried) && device.bills.outbox.isEmpty)
    }

    @Test func aGroupGoesInOnePostWithUniformKeys() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID(), group = UUID()
        // Settle everything in pounds: I pay Sam £23.40, Sam pays me €10.00, £15.04 in total.
        let converted = SettlementPlan(rows: [SettlementPlan.Row(from: .me, to: .member(userID: sam), amountMinor: 2340, currency: "GBP"),
                                              SettlementPlan.Row(from: .member(userID: sam), to: .me, amountMinor: 1000, currency: "EUR")],
                                       groupID: group, paid: SettlementPlan.Paid(minor: 1504, currency: "GBP", fxDate: "2026-11-12"),
                                       status: .pending)
        device.server.clearLog()
        let ids = try device.bills.record(converted, listID: list)
        let guessed = device.bills.settlements(listID: list)
        #expect(guessed.count == 2 && guessed.allSatisfy { $0.status == .pending },
                "Shown waiting at once, both rows: the other person confirms a settle-up whichever way it went")
        await device.bills.settle()
        let posts = device.server.writes.filter { $0.path == "/rest/v1/bill_settlements" }
        #expect(posts.count == 1, "One request: a group written by two is refused")
        let rows = payloads(posts[0])
        let keys: Set<String> = ["id", "list_id", "amount_minor", "currency", "settled_at", "group_id", "paid_minor", "paid_currency", "fx_date",
                                 "from_user_id", "from_guest", "to_user_id", "to_guest"]
        #expect(rows.count == 2 && rows.allSatisfy { Set($0.keys) == keys }, "Every row the same keys: PostgREST refuses mixed ones")
        #expect(rows.allSatisfy { $0["group_id"] as? String == lowered(group) && number($0["paid_minor"]) == 1504
            && $0["paid_currency"] as? String == "GBP" && $0["fx_date"] as? String == "2026-11-12" }, "The paid fields together, on every row")
        #expect(rows[0]["from_guest"] is NSNull && rows[0]["to_guest"] is NSNull && rows[1]["from_guest"] is NSNull)
        // It waits for Sam whichever way the money went (the server can't check the rates), and Sam is told once.
        #expect(ids.allSatisfy { device.server.row("bill_settlements", lowered($0))?["status"] as? String == "pending" })
        let notifies = device.server.writes.filter { $0.path.hasSuffix("list-notify") }
        #expect(notifies.count == 1 && payload(notifies[0])["settlementId"] as? String == ids.map(lowered).sorted().first)
        let shown = device.bills.settlements(listID: list)
        #expect(shown.count == 2 && shown.allSatisfy { $0.groupID == group && $0.paidMinor == 1504 && $0.paidCurrency == "GBP" })

        // Past 10⁹: chunks of one group, no paid fields, one request.
        device.server.clearLog()
        let chunked = try #require(SettleUp.plan(BalanceRow(currency: "GBP", from: PartyKey.member(device.me), to: PartyKey.member(sam),
                                                            amount: 2_500_000_000), amount: 2_500_000_000, parties: [:],
                                                 recorder: PartyKey.member(device.me)))
        try device.bills.record(chunked, listID: list)
        await device.bills.settle()
        let chunkPosts = device.server.writes.filter { $0.path == "/rest/v1/bill_settlements" }
        #expect(chunkPosts.count == 1 && payloads(chunkPosts[0]).map { number($0["amount_minor"]) } == [1_000_000_000, 1_000_000_000, 500_000_000])
        #expect(payloads(chunkPosts[0]).allSatisfy { Set($0.keys) == keys.subtracting(["paid_minor", "paid_currency", "fx_date"]) })
        #expect(Set(payloads(chunkPosts[0]).compactMap { $0["group_id"] as? String }).count == 1)
        // More than 20 rows is too large to record, on the device.
        let huge = SettlementPlan(rows: Array(repeating: SettlementPlan.Row(from: .me, to: .member(userID: sam), amountMinor: 1, currency: "GBP"),
                                              count: 21), groupID: UUID(), paid: nil)
        #expect(throws: BillStoreError.paymentTooLarge) { try device.bills.record(huge, listID: list) }
    }

    @Test func settlementsSendGroupFieldsTogether() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        // One row: no group and nothing unset.
        device.server.clearLog()
        try device.bills.record(one(.member(userID: sam), .me, 1200), listID: list)
        await device.bills.settle()
        #expect(payload(device.server.writes[0])["group_id"] == nil && !payload(device.server.writes[0]).values.contains { $0 is NSNull })
        // The paid fields go only with a group, all three; a plan with them always gets one.
        device.server.clearLog()
        let plan = SettlementPlan(rows: [SettlementPlan.Row(from: .member(userID: sam), to: .me, amountMinor: 900, currency: "EUR")],
                                  groupID: nil, paid: SettlementPlan.Paid(minor: 770, currency: "GBP", fxDate: "2026-11-12"))
        let ids = try device.bills.record(plan, listID: list)
        await device.bills.settle()
        #expect(device.server.writes[0].body is [[String: Any]], "A group's insert: an array, in one request")
        let row = try #require(payloads(device.server.writes[0]).first)
        #expect(row["group_id"] is String && number(row["paid_minor"]) == 770 && row["paid_currency"] as? String == "GBP"
            && row["fx_date"] as? String == "2026-11-12")
        let stored = try #require(device.bills.settlements(listID: list).first { $0.id == ids[0] })
        #expect(stored.groupID != nil && stored.paidMinor == 770 && stored.fxDate == "2026-11-12")
        // Bad paid fields are refused on the device.
        let bad = SettlementPlan(rows: plan.rows, groupID: nil, paid: SettlementPlan.Paid(minor: 770, currency: "GBP", fxDate: "1998-12-31"))
        #expect(throws: BillStoreError.paymentRefused) { try device.bills.record(bad, listID: list) }
    }

    @Test func confirmAndDeclineAnswerTheWholeGroupAndAnnounceIt() async throws {
        let device = await balancesDevice(role: "editor")
        defer { device.remove() }
        let list = UUID(), group = UUID()
        let server = device.server
        // Sam recorded a settle-up in pounds with me: it waits for me, the one who didn't record it.
        let paid: (Int64, String, String) = (1504, "GBP", "2026-11-12")
        server.putSettlement(list: list, from: device.me, to: sam, amount: 2340, status: "pending", createdBy: sam, group: group, paid: paid)
        let second = server.putSettlement(list: list, from: sam, to: device.me, amount: 1000, currency: "EUR", status: "pending",
                                          createdBy: sam, group: group, paid: paid)
        await device.bills.refresh(listIDs: [list])
        let row = try #require(device.bills.settlements(listID: list).first { $0.id == second })
        #expect(device.bills.canAnswer(row) && !device.bills.canRemove(device.bills.payment(of: row)), "Answered, never cancelled, by me")
        #expect(device.bills.toConfirm(listIDs: [list]).count == 1, "One prompt for the whole payment")

        server.clearLog()
        server.offline = true
        try device.bills.confirm(settlement: row)
        #expect(device.bills.settlements(listID: list).allSatisfy { $0.status == .confirmed && $0.confirmedBy == device.me },
                "All of it, at once")
        #expect(device.bills.outbox.map(\.kind) == [.answer])
        server.offline = false
        await device.bills.flush()
        await device.bills.settle()
        #expect(names(server.writes) == ["POST rpc/clearlist_confirm_settlement", "POST /functions/v1/list-notify"])
        #expect(payload(server.writes[0]) as NSDictionary == ["p_settlement": lowered(second)] && server.writes[0].prefer == nil)
        #expect(payload(server.writes[1]) as NSDictionary == ["listId": lowered(list), "kind": "settlement", "settlementId": lowered(second)])
        #expect(server.rows("bill_settlements").allSatisfy { $0["status"] as? String == "confirmed" })
        #expect(device.bills.settlements(listID: list).allSatisfy { $0.status == .confirmed && $0.confirmedAt != nil })
        #expect(device.bills.toConfirm(listIDs: [list]).isEmpty && device.bills.outbox.isEmpty)

        // "I haven't received it": final; the payment goes, and Sam is told.
        let single = server.putSettlement(list: list, from: sam, to: device.me, amount: 700, status: "pending", createdBy: sam)
        await device.bills.refresh(listIDs: [list])
        server.clearLog()
        try device.bills.decline(settlement: try #require(device.bills.settlements(listID: list).first { $0.id == single }))
        #expect(!device.bills.settlements(listID: list).contains { $0.id == single }, "Gone at once")
        await device.bills.settle()
        #expect(names(server.writes) == ["POST rpc/clearlist_decline_settlement", "POST /functions/v1/list-notify"])
        let declined = try #require(server.row("bill_settlements", lowered(single)))
        #expect(declined["declined_at"] is String && declined["deleted_at"] is String && declined["status"] as? String == "pending")
        #expect(device.bills.heldDeclined(listID: list).map(\.id) == [single])
        #expect(device.bills.declined(listID: list).isEmpty, "Only its payer and recorder are told")
        // Someone else's to answer can't be.
        let notMine = server.putSettlement(list: list, from: device.me, to: sam, amount: 50, status: "pending", createdBy: device.me)
        await device.bills.refresh(listIDs: [list])
        let mine = try #require(device.bills.settlements(listID: list).first { $0.id == notMine })
        #expect(!device.bills.canAnswer(mine))
        #expect(throws: BillStoreError.paymentForbidden) { try device.bills.confirm(settlement: mine) }
    }

    @Test func answerRepliesAreExplained() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        let server = device.server
        func waiting(_ amount: Int64) async throws -> (UUID, BillSettlementSnapshot) {
            let id = server.putSettlement(list: list, from: sam, to: device.me, amount: amount, status: "pending", createdBy: sam)
            await device.bills.refresh(listIDs: [list])
            return (id, try #require(device.bills.settlements(listID: list).first { $0.id == id }))
        }
        func pulled() -> Bool { server.log.contains { $0.method == "GET" && $0.path == "/rest/v1/bill_settlements" } }

        // already: my other phone confirmed it. Done; nothing to announce.
        var (id, row) = try await waiting(100)
        server.changeSettlement(id) { $0["status"] = "confirmed"; $0["confirmed_by"] = device.me; $0["confirmed_at"] = "2026-11-12T10:00:00Z" }
        server.clearLog()
        try device.bills.confirm(settlement: row)
        await device.bills.settle()
        #expect(names(server.writes) == ["POST rpc/clearlist_confirm_settlement"] && device.bills.lastError == nil)
        #expect(device.bills.settlements(listID: list).first { $0.id == id }?.status == .confirmed && device.bills.outbox.isEmpty)

        // gone: Sam cancelled it meanwhile.
        (id, row) = try await waiting(200)
        server.changeSettlement(id) { $0["deleted_at"] = "2026-11-12T10:00:00Z" }
        server.clearLog()
        try device.bills.confirm(settlement: row)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "This payment was cancelled." && pulled())
        #expect(!device.bills.settlements(listID: list).contains { $0.id == id } && !names(server.writes).contains("POST /functions/v1/list-notify"))

        // decline's "confirmed": my other phone confirmed it first.
        (id, row) = try await waiting(300)
        server.changeSettlement(id) { $0["status"] = "confirmed"; $0["confirmed_by"] = device.me; $0["confirmed_at"] = "2026-11-12T10:00:00Z" }
        try device.bills.decline(settlement: row)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "This payment was already confirmed.")
        #expect(device.bills.settlements(listID: list).first { $0.id == id }?.status == .confirmed, "The stored rows")

        // forbidden: it isn't mine to answer after all (the server says).
        (id, row) = try await waiting(400)
        server.scripted["/rest/v1/rpc/clearlist_confirm_settlement"] = [(200, ["status": "forbidden"])]
        server.clearLog()
        try device.bills.confirm(settlement: row)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "You can't change this payment." && pulled() && device.bills.outbox.isEmpty)
        #expect(device.bills.settlements(listID: list).first { $0.id == id }?.status == .pending, "Pulled: as it is")

        // An older server (404 PGRST202): the same, and pulled.
        (id, row) = try await waiting(500)
        server.missingRPCs = ["clearlist_confirm_settlement"]
        device.bills.clearError(try #require(device.bills.lastError))
        server.clearLog()
        try device.bills.confirm(settlement: row)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "You can't change this payment." && pulled())
        server.missingRPCs = []

        // Network trouble and 5xx retry: the answer stays queued.
        (id, row) = try await waiting(600)
        server.scripted["/rest/v1/rpc/clearlist_confirm_settlement"] = [(503, ["message": "unavailable"])]
        device.bills.clearError(try #require(device.bills.lastError))
        try device.bills.confirm(settlement: row)
        await device.bills.settle()
        #expect(device.bills.outbox.map(\.kind) == [.answer] && device.bills.lastError == nil)
        await device.bills.flush()
        await device.bills.settle()
        #expect(device.bills.outbox.isEmpty && server.row("bill_settlements", lowered(id))?["status"] as? String == "confirmed")
    }

    /// Three 5xx back an answer off to 4 s; then the RPC answers (`already`: nothing more is sent, so no later success
    /// resets it): the next trouble starts again at a second, not 8 s (`runner.resetBackoff()` on `.answered`, review 3 S1).
    @Test func anAnswersReplyStartsTheBackoffAgainAtOneSecond() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        let server = device.server
        func waiting(_ amount: Int64) async throws -> BillSettlementSnapshot {
            let id = server.putSettlement(list: list, from: sam, to: device.me, amount: amount, status: "pending", createdBy: sam)
            await device.bills.refresh(listIDs: [list])
            return try #require(device.bills.settlements(listID: list).first { $0.id == id })
        }
        let first = try await waiting(100)
        let path = "/rest/v1/rpc/clearlist_confirm_settlement"
        server.scripted[path] = [(503, ["message": "unavailable"]), (503, ["message": "unavailable"]), (503, ["message": "unavailable"]),
                                 (200, ["status": "already", "rows": [[String: Any]]()])]
        server.clearLog()
        try device.bills.confirm(settlement: first)
        await device.bills.settle()
        await device.bills.flush()
        await device.bills.flush()
        #expect(device.clock.delays == [1, 2, 4] && device.bills.outbox.map(\.kind) == [.answer])
        await device.bills.flush()
        await device.bills.settle()
        #expect(names(server.writes) == Array(repeating: "POST rpc/clearlist_confirm_settlement", count: 4), "Answered; nothing else sent")
        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil && device.clock.delays == [1, 2, 4])
        let second = try await waiting(200)
        server.offline = true
        try device.bills.confirm(settlement: second)
        await device.bills.settle()
        #expect(device.clock.delays == [1, 2, 4, 1], "The next trouble waits a second")
    }

    @Test func waitingForYouToConfirmOpensThePromptForTheHintedRow() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        await device.bills.refresh(listIDs: [list])
        // Sam said they've sent me £23.40; this phone hasn't heard, and I record that I've received it.
        let samsRecord = device.server.putSettlement(list: list, from: sam, to: device.me, amount: 2340, status: "pending", createdBy: sam)
        device.server.clearLog()
        try device.bills.record(one(.member(userID: sam), .me, 2340), listID: list)
        await device.bills.settle()
        #expect(device.bills.lastError == nil, "Not an error")
        let request = try #require(device.bills.confirmRequest)
        #expect(request.settlementID == samsRecord && request.listID == list)
        #expect(device.bills.outbox.isEmpty && device.server.rows("bill_settlements").count == 1, "No second record")
        let row = try #require(device.bills.settlements(listID: list).first { $0.id == samsRecord }, "Pulled: the prompt's row is here")
        #expect(device.bills.canAnswer(row))
        device.bills.clearConfirmRequest(request)
        #expect(device.bills.confirmRequest == nil)
        // Without a usable hint, it reads as already waiting.
        device.server.intercept = { request in
            guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_settlements" else { return nil }
            return stub(409, ["code": "23505", "message": "This payment is waiting for you to confirm it"])
        }
        try device.bills.record(one(.member(userID: sam), .me, 2340), listID: list)
        await device.bills.settle()
        #expect(device.bills.confirmRequest == nil && device.bills.lastError?.message == "This payment is already waiting to be confirmed.")
    }

    @Test func aSecondPendingRecordIsExplained() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        // I said I've sent Sam £23.40; recording it again while Sam hasn't answered is refused.
        try device.bills.record(one(.me, .member(userID: sam), 2340), listID: list)
        await device.bills.settle()
        device.server.clearLog()
        try device.bills.record(one(.me, .member(userID: sam), 2340), listID: list)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "This payment is already waiting to be confirmed.")
        #expect(device.server.rows("bill_settlements").count == 1 && device.bills.settlements(listID: list).count == 1, "Dropped and pulled")
        #expect(device.bills.outbox.isEmpty && device.bills.confirmRequest == nil)
        // The list's owner recording a payment between two others that's already waiting: the same.
        device.server.putSettlement(list: list, from: alex, to: sam, amount: 900, status: "pending", createdBy: alex)
        #expect(device.bills.canRecord(from: .member(userID: alex), to: .member(userID: sam), listID: list))
        device.bills.clearError(try #require(device.bills.lastError))
        try device.bills.record(one(.member(userID: alex), .member(userID: sam), 900), listID: list)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "This payment is already waiting to be confirmed.")
    }

    @Test func aDuplicateSettlementIsDroppedPulledAndExplained() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        // Sam paid me £10.00 and my other phone recorded it a minute ago.
        device.server.putSettlement(list: list, from: sam, to: device.me, amount: 1000, status: "confirmed", createdBy: device.me,
                                    at: device.server.clock.addingTimeInterval(-60))
        device.server.clearLog()
        try device.bills.record(one(.member(userID: sam), .me, 1000), listID: list)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "Someone already recorded this payment.")
        #expect(device.bills.outbox.isEmpty && device.bills.settlements(listID: list).count == 1, "Dropped and pulled: one record")
        #expect(names(device.server.log).contains("GET bill_settlements"))
        // Five minutes on, the same amount again is another payment.
        device.server.clock = device.server.clock.addingTimeInterval(301)
        device.bills.clearError(try #require(device.bills.lastError))
        try device.bills.record(one(.member(userID: sam), .me, 1000), listID: list)
        await device.bills.settle()
        #expect(device.bills.lastError == nil && device.server.rows("bill_settlements").count == 2 && device.bills.outbox.isEmpty)
    }

    @Test func cancelAndUndoPatchAGroupByItsGroupID() async throws {
        let device = await balancesDevice(role: "editor")
        defer { device.remove() }
        let list = UUID()
        let chunked = try #require(SettleUp.plan(BalanceRow(currency: "GBP", from: PartyKey.member(device.me), to: PartyKey.member(sam),
                                                            amount: 2_500_000_000), amount: 2_500_000_000, parties: [:],
                                                 recorder: PartyKey.member(device.me)))
        try device.bills.record(chunked, listID: list)
        await device.bills.settle()
        let rows = device.bills.settlements(listID: list)
        let group = try #require(rows.first?.groupID)
        #expect(rows.count == 3 && device.bills.payment(of: rows[0]).count == 3 && device.bills.canRemove(rows))
        device.server.clearLog()
        try device.bills.remove(settlements: [rows[0]])   // any row: the whole payment
        #expect(device.bills.settlements(listID: list).isEmpty, "All of it, at once")
        await device.bills.settle()
        #expect(names(device.server.writes) == ["PATCH bill_settlements"])
        #expect(device.server.writes[0].query == "group_id=eq.\(lowered(group))" && Set(payload(device.server.writes[0]).keys) == ["deleted_at"])
        #expect(device.server.writes[0].prefer == "return=representation")
        #expect(device.server.rows("bill_settlements").allSatisfy { $0["deleted_at"] is String })
        // Undo: the same filter, deleted_at null.
        device.server.clearLog()
        #expect(device.bills.canRestore(rows))
        try device.bills.restore(settlements: rows)
        #expect(device.bills.settlements(listID: list).count == 3, "Back at once")
        await device.bills.settle()
        #expect(names(device.server.writes) == ["PATCH bill_settlements"] && device.server.writes[0].query == "group_id=eq.\(lowered(group))")
        #expect(payload(device.server.writes[0])["deleted_at"] is NSNull)
        #expect(device.server.rows("bill_settlements").allSatisfy { !($0["deleted_at"] is String) } && device.bills.lastError == nil)
        // One row of a group alone is refused at commit (the stub as the deferred trigger).
        let reply = try await device.manager.billRequest(path: "/rest/v1/bill_settlements?id=eq.\(lowered(rows[0].id))", method: "PATCH",
                                                         body: ["deleted_at": "2026-11-12T10:00:00Z"], prefer: "return=representation")
        #expect(reply.status == 400 && BillWire.errorMessage(reply.data) == groupMessage)
        // A payment of one row goes by its id.
        let single = try device.bills.record(one(.me, .member(userID: sam), 500), listID: list)[0]
        await device.bills.settle()
        device.server.clearLog()
        try device.bills.remove(settlements: [try #require(device.bills.settlements(listID: list).first { $0.id == single })])
        await device.bills.settle()
        #expect(device.server.writes.map(\.query) == ["id=eq.\(lowered(single))"])
        // Rows of two payments aren't one.
        #expect(throws: BillStoreError.paymentForbidden) { try device.bills.remove(settlements: Array(rows.prefix(1)) + [rows[1].with(group: nil)]) }
    }

    @Test func undoTombstonesEveryRowOfAGroupAndRestoreBringsThemBack() async throws {
        let device = await balancesDevice(role: "editor")
        defer { device.remove() }
        let list = UUID(), group = UUID()
        // Sam paid me in chunks, and I confirmed it: the balance moved.
        for amount: Int64 in [1_000_000_000, 1_000_000_000, 500_000_000] {
            device.server.putSettlement(list: list, from: sam, to: device.me, amount: amount, status: "confirmed", createdBy: sam, group: group,
                                        confirmedBy: device.me)
        }
        await device.bills.refresh(listIDs: [list])
        let rows = device.bills.settlements(listID: list)
        #expect(BalanceMath.ledger(bills: [], settlements: rows).nets["GBP"]?[PartyKey.member(sam)] == 2_500_000_000)
        #expect(device.bills.canRemove(rows) && device.bills.canRestore(rows), "Its recipient, on every row")
        try device.bills.remove(settlements: rows)
        #expect(BalanceMath.ledger(bills: [], settlements: device.bills.settlements(listID: list)).nets.isEmpty, "Balances go back")
        await device.bills.settle()
        #expect(device.server.rows("bill_settlements").allSatisfy { $0["deleted_at"] is String })
        #expect(device.bills.payment(of: rows[0]).count == 3, "Held while taken back, for the Undo")
        try device.bills.restore(settlements: rows)
        await device.bills.settle()
        #expect(device.server.rows("bill_settlements").allSatisfy { !($0["deleted_at"] is String) })
        #expect(BalanceMath.ledger(bills: [], settlements: device.bills.settlements(listID: list)).nets["GBP"]?[PartyKey.member(sam)] == 2_500_000_000)
    }

    @Test func aPendingPaymentIsCancelledOnlyByItsRecorder() async throws {
        let device = await balancesDevice(role: "owner")
        defer { device.remove() }
        let list = UUID()
        let server = device.server
        let mine = server.putSettlement(list: list, from: device.me, to: sam, amount: 100, status: "pending", createdBy: device.me)
        let samsToMe = server.putSettlement(list: list, from: sam, to: device.me, amount: 200, status: "pending", createdBy: sam)
        let others = server.putSettlement(list: list, from: alex, to: sam, amount: 300, status: "pending", createdBy: alex)
        await device.bills.refresh(listIDs: [list])
        func row(_ id: UUID) throws -> BillSettlementSnapshot { try #require(device.bills.settlements(listID: list).first { $0.id == id }) }
        let (myRow, samsRow, othersRow) = (try row(mine), try row(samsToMe), try row(others))
        #expect(device.bills.canRemove([myRow]) && device.bills.canRestore([myRow]), "Its recorder cancels it, and undoes that")
        #expect(!device.bills.canRemove([samsRow]) && device.bills.canAnswer(samsRow), "The one who confirms it declines")
        #expect(!device.bills.canRemove([othersRow]), "Not even the list's owner cancels someone else's")
        #expect(throws: BillStoreError.paymentForbidden) { try device.bills.remove(settlements: [try row(others)]) }
        #expect(device.bills.outbox.isEmpty)
        // The server agrees: someone else's pending record matches no row.
        let reply = try await device.manager.billRequest(path: "/rest/v1/bill_settlements?id=eq.\(lowered(others))", method: "PATCH",
                                                         body: ["deleted_at": "2026-11-12T10:00:00Z"], prefer: "return=representation")
        #expect(reply.status == 200 && BillWire.rows(reply.data).isEmpty)
        // Its recorder's cancel and undo.
        let cancelled = try row(mine)
        try device.bills.remove(settlements: [cancelled])
        await device.bills.settle()
        #expect(server.row("bill_settlements", lowered(mine))?["deleted_at"] is String)
        try device.bills.restore(settlements: [cancelled])
        await device.bills.settle()
        #expect(!(server.row("bill_settlements", lowered(mine))?["deleted_at"] is String) && device.bills.lastError == nil)
    }

    @Test func aConfirmedPaymentIsUndoneByItsRecipientConfirmerOrOwner() async throws {
        let device = await balancesDevice(role: "editor")
        defer { device.remove() }
        let list = UUID(), group = UUID()
        let server = device.server
        let toMe = server.putSettlement(list: list, from: sam, to: device.me, amount: 100, status: "confirmed", createdBy: sam,
                                        confirmedBy: device.me)
        let toGuest = server.putSettlement(list: list, from: device.me, toGuest: "Jo", amount: 200, status: "confirmed", createdBy: device.me)
        let paidBySam = server.putSettlement(list: list, from: device.me, to: sam, amount: 300, status: "confirmed", createdBy: device.me,
                                             confirmedBy: sam)
        let others = server.putSettlement(list: list, from: alex, to: sam, amount: 400, status: "confirmed", createdBy: alex, confirmedBy: sam)
        // A settle-up I recorded that Sam confirmed: I received one row of it only.
        let paid: (Int64, String, String) = (1504, "GBP", "2026-11-12")
        server.putSettlement(list: list, from: device.me, to: sam, amount: 2340, status: "confirmed", createdBy: device.me, group: group,
                             paid: paid, confirmedBy: sam)
        let half = server.putSettlement(list: list, from: sam, to: device.me, amount: 1000, currency: "EUR", status: "confirmed",
                                        createdBy: device.me, group: group, paid: paid, confirmedBy: sam)
        await device.bills.refresh(listIDs: [list])
        func row(_ id: UUID) throws -> [BillSettlementSnapshot] { [try #require(device.bills.settlements(listID: list).first { $0.id == id })] }
        let (toMeRow, toGuestRow, paidBySamRow, othersRow) = (try row(toMe), try row(toGuest), try row(paidBySam), try row(others))
        #expect(device.bills.canRemove(toMeRow) && device.bills.canRestore(toMeRow), "Its recipient")
        #expect(device.bills.canRemove(toGuestRow) && device.bills.canRestore(toGuestRow), "Whoever confirmed it (for a guest)")
        #expect(!device.bills.canRemove(paidBySamRow), "The payer named by someone else's confirmation can't erase it")
        #expect(!device.bills.canRemove(othersRow))
        let converted = device.bills.payment(of: try row(half)[0])
        #expect(converted.count == 2 && !device.bills.canRemove(converted), "Not when only one row is theirs")
        // The list's owner undoes a live confirmed one, but never brings one back they didn't receive or confirm.
        device.role = "owner"
        #expect(device.bills.canRemove(othersRow) && !device.bills.canRestore(othersRow))
        try device.bills.remove(settlements: othersRow)
        await device.bills.settle()
        #expect(server.row("bill_settlements", lowered(others))?["deleted_at"] is String && device.bills.lastError == nil)
        #expect(throws: BillStoreError.paymentForbidden) { try device.bills.restore(settlements: othersRow) }
        let reply = try await device.manager.billRequest(path: "/rest/v1/bill_settlements?id=eq.\(lowered(others))", method: "PATCH",
                                                         body: ["deleted_at": NSNull()], prefer: "return=representation")
        #expect(BillWire.rows(reply.data).isEmpty, "The server agrees (D34)")
    }

    @Test func aDeclinedPaymentCantBeRestored() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        let yesterday = device.server.clock.addingTimeInterval(-86_400)
        let id = device.server.putSettlement(list: list, from: device.me, to: sam, amount: 2340, status: "pending", createdBy: device.me,
                                             declined: yesterday)
        await device.bills.refresh(listIDs: [list])
        let declined = try #require(device.bills.declined(listID: list).first)
        #expect(declined.id == id && declined.declinedAt != nil)
        #expect(!device.bills.canRemove([declined]) && !device.bills.canRestore([declined]), "Nobody touches a declined one")
        #expect(throws: BillStoreError.paymentForbidden) { try device.bills.restore(settlements: [declined]) }
        let reply = try await device.manager.billRequest(path: "/rest/v1/bill_settlements?id=eq.\(lowered(id))", method: "PATCH",
                                                         body: ["deleted_at": NSNull()], prefer: "return=representation")
        #expect(BillWire.rows(reply.data).isEmpty, "The server agrees")
        // A group with a declined row can't come back, whoever asks.
        let group = UUID()
        let a = device.server.putSettlement(list: list, from: device.me, to: sam, amount: 1, status: "pending", createdBy: device.me,
                                            group: group, deleted: yesterday)
        device.server.putSettlement(list: list, from: device.me, to: sam, amount: 2, status: "pending", createdBy: device.me, group: group,
                                    declined: yesterday)
        let groupReply = try await device.manager.billRequest(path: "/rest/v1/bill_settlements?group_id=eq.\(lowered(group))", method: "PATCH",
                                                              body: ["deleted_at": NSNull()], prefer: "return=representation")
        #expect(groupReply.status == 400 && BillWire.errorMessage(groupReply.data) == groupMessage)
        #expect(device.server.row("bill_settlements", lowered(a))?["deleted_at"] is String)
    }

    @Test func declinedPaymentsArePulledForThirtyDaysAndDismissedLocally() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        let server = device.server
        let day: TimeInterval = 86_400
        let recent = server.putSettlement(list: list, from: device.me, to: sam, amount: 2340, status: "pending", createdBy: device.me,
                                          declined: server.clock.addingTimeInterval(-day))
        server.putSettlement(list: list, from: device.me, to: sam, amount: 100, status: "pending", createdBy: device.me,
                             declined: server.clock.addingTimeInterval(-31 * day))
        server.putSettlement(list: list, from: device.me, to: sam, amount: 200, status: "pending", createdBy: device.me,
                             deleted: server.clock.addingTimeInterval(-day))   // cancelled, not declined
        server.putSettlement(list: list, from: alex, to: sam, amount: 300, status: "pending", createdBy: alex,
                             declined: server.clock.addingTimeInterval(-day))  // not mine
        server.clearLog()
        await device.bills.refresh(listIDs: [list])
        let get = try #require(server.log.first { $0.method == "GET" && $0.path == "/rest/v1/bill_settlements" })
        let since = SupabaseTimestamp.string(from: device.clock.now.addingTimeInterval(-30 * day))
        #expect(get.query.contains("or=(deleted_at.is.null,declined_at.gte.\(since))") && !get.query.contains("deleted_at=is.null"))
        #expect(device.bills.declined(listID: list).map(\.id) == [recent], "Mine, declined in the last 30 days")
        #expect(device.bills.settlements(listID: list).isEmpty, "A declined payment never counts")
        device.bills.dismissDeclined([recent])
        #expect(device.bills.declined(listID: list).isEmpty)
        // Kept per account on this device, across launches.
        device.restart()
        await device.start()
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.declined(listID: list).isEmpty && device.bills.heldDeclined(listID: list).count == 2)
        // Another account's dismissals aren't read.
        let file = device.directory.appendingPathComponent("bill-dismissed.json")
        var object = try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
        #expect(object["ids"] as? [String] == [lowered(recent)] && object["scope"] as? String == device.me)
        object["scope"] = "someone-else"
        try JSONSerialization.data(withJSONObject: object).write(to: file)
        device.restart()
        await device.start()
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.declined(listID: list).map(\.id) == [recent])
        // Sign-out forgets them.
        device.bills.dismissDeclined([recent])
        #expect(FileManager.default.fileExists(atPath: file.path))
        device.bills.resetForAccountTransition()
        #expect(!FileManager.default.fileExists(atPath: file.path) && device.bills.dismissedDeclined.isEmpty)
        // An M7 server has no declined_at: the pull keeps M7's filter.
        let old = BillDevice()
        defer { old.remove() }
        await old.start()
        old.server.clearLog()
        await old.bills.refresh(listIDs: [list])
        let oldGet = try #require(old.server.log.first { $0.method == "GET" && $0.path == "/rest/v1/bill_settlements" })
        #expect(oldGet.query.hasPrefix("list_id=eq.\(lowered(list))&deleted_at=is.null") && !oldGet.query.contains("or="))
    }

    @Test func theSettlementAlertOpensTheBalancesPrompt() async throws {
        let suite = "settlement-alert-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let list = UUID().uuidString.lowercased(), settlement = UUID()
        let route = try #require(AlertRoute(userInfo: ["listID": list, "settlementID": settlement.uuidString.uppercased()]))
        route.store(in: defaults)
        #expect(defaults.string(forKey: "clearlist.openSettlementID") == lowered(settlement), "Stored lowercase")
        #expect(defaults.string(forKey: "clearlist.openListID") == list && defaults.string(forKey: "clearlist.openBillID") == nil)
        #expect(AlertRoute(userInfo: ["settlementID": lowered(settlement)]) == nil, "Nothing without a list")
        #expect(AlertRoute(userInfo: ["listID": list, "settlementID": "not-an-id"])?.settlementID == nil)
        // A bill's alert still names its bill.
        let bill = UUID()
        AlertRoute(userInfo: ["listID": list, "billID": bill.uuidString])?.store(in: defaults)
        #expect(defaults.string(forKey: "clearlist.openBillID") == lowered(bill))
        // An account transition forgets all three.
        SupabaseManager.forgetOpenRequests(in: defaults)
        #expect(["clearlist.openListID", "clearlist.openBillID", "clearlist.openSettlementID"].allSatisfy { defaults.string(forKey: $0) == nil })

        // The list's Balances screen asks which payments wait for me: the prompt's.
        let device = await balancesDevice()
        defer { device.remove() }
        let listID = UUID(), group = UUID()
        let paid: (Int64, String, String) = (1504, "GBP", "2026-11-12")
        device.server.putSettlement(list: listID, from: device.me, to: sam, amount: 2340, status: "pending", createdBy: sam, group: group, paid: paid)
        device.server.putSettlement(list: listID, from: sam, to: device.me, amount: 1000, currency: "EUR", status: "pending", createdBy: sam,
                                    group: group, paid: paid)
        let single = device.server.putSettlement(list: listID, from: sam, to: device.me, amount: 700, status: "pending", createdBy: sam,
                                                 at: device.server.clock.addingTimeInterval(60))
        device.server.putSettlement(list: listID, from: device.me, to: sam, amount: 50, status: "pending", createdBy: device.me)
        await device.bills.refresh(listIDs: [listID])
        let waiting = device.bills.toConfirm(listIDs: [listID])
        #expect(waiting.count == 2 && waiting.first?.groupID == group && waiting.last?.id == single, "One per payment, oldest first")
    }

    @Test func recurrenceBindingsWaitForTheBalancesProbe() async throws {
        #expect(BillWire.balancesProbePath == "/rest/v1/bill_recurrences?select=id&id=eq.00000000-0000-0000-0000-000000000000")
        let root = UUID(), stop = UUID()
        #expect(BillWire.bindings(listIDs: [root], balances: true).map(\.table) == BillTables.names + ["bill_recurrences"])
        #expect(BillWire.bindings(listIDs: [root], balances: true).last?.filter == "list_id=eq.\(lowered(root))")
        #expect(BillWire.bindings(listIDs: [root, stop], balances: true).last?.filter
            == "list_id=in.(\([lowered(root), lowered(stop)].sorted().joined(separator: ",")))")
        #expect(BillWire.bindings(listIDs: [root]).map(\.table) == BillTables.names)

        // The engine binds templates only once the second probe says the server has them.
        let device = BillDevice()
        defer { device.remove(); TreeDevice.removeDefaults(scope: device.me) }
        device.server.hasBalances = nil
        await device.start()
        #expect(device.bills.isAvailable == true && device.bills.balancesAvailable == nil)
        let (context, list) = try engineList(device)
        let engine = SharedListSyncEngine(supabase: device.manager, realtime: RealtimeClient(), connectsRealtime: false, bills: device.bills)
        engine.configure(context: context)
        await engine.settle()
        engine.subscribe(to: list)
        await engine.settle()
        await device.bills.settle()
        let templatePulls = { device.server.log.filter { $0.method == "GET" && $0.path == "/rest/v1/bill_recurrences" && $0.query.hasPrefix("list_id=") }.count }
        #expect(engine.boundBindings(list.id)?.filter { $0.table.hasPrefix("bill") } == BillWire.bindings(listIDs: [list.id]))
        #expect(templatePulls() == 0, "No template pull either")

        device.server.hasBalances = true
        await device.bills.probeIfNeeded()
        await engine.settle()
        await device.bills.settle()
        #expect(device.bills.balancesAvailable == true)
        #expect(engine.boundBindings(list.id)?.filter { $0.table.hasPrefix("bill") } == BillWire.bindings(listIDs: [list.id], balances: true))
        #expect(templatePulls() == 1, "Joined again and pulled")
        engine.unsubscribe(from: list.id)

        // A server without M8: no bindings, no pulls, ever.
        let old = BillDevice()
        defer { old.remove() }
        await old.start()
        #expect(old.bills.balancesAvailable == false)
        await old.bills.refresh(listIDs: [list.id])
        #expect(!old.server.log.contains { $0.path == "/rest/v1/bill_recurrences" && $0.query.hasPrefix("list_id=") })
    }

    @Test func recurrenceRowsApplyByTheEchoRule() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID(), id = UUID()
        await device.bills.refresh(listIDs: [list])
        func template(_ name: String, _ stamp: Any?, deleted: Bool = false) -> [String: Any] {
            var row: [String: Any] = ["id": lowered(id), "list_id": lowered(list), "created_by": sam, "name": name, "currency": "GBP",
                                      "amount_minor": 120_000, "repeats": "monthly", "anchor_date": "2026-11-01",
                                      "shares": [["user_id": device.me, "weight": 1, "parts": 360_360], ["user_id": sam, "weight": 1, "parts": 360_360]],
                                      "paused": false, "next_index": 1, "next_due": "2026-12-01", "payer_user_id": sam, "payer_guest": NSNull(),
                                      "deleted_at": deleted ? "2026-11-12T10:00:00Z" : NSNull()]
            row["updated_at"] = stamp
            return row
        }
        func change(_ kind: RealtimePostgresChange.Kind, _ row: [String: Any]) {
            device.bills.apply(RealtimePostgresChange(kind: kind, table: "bill_recurrences", record: row, oldRecord: [:]))
        }
        let first = device.server.stamp(), later = device.server.stamp(), latest = device.server.stamp(), last = device.server.stamp()
        change(.insert, template("Rent", later))
        let shown = try #require(device.bills.recurrences(listID: list).first)
        #expect(shown.name == "Rent" && shown.payer == .member(userID: sam) && shown.nextIndex == 1 && shown.nextDue == "2026-12-01")
        #expect(shown.shares.map(\.parts) == [360_360, 360_360] && shown.shares.first?.userID == device.me && !shown.paused)
        change(.update, template("Old name", first))
        #expect(device.bills.recurrences(listID: list).first?.name == "Rent", "An older stamp is ignored")
        change(.update, template("Rent (flat 2)", latest))
        #expect(device.bills.recurrences(listID: list).first?.name == "Rent (flat 2)")
        change(.update, template("Rent (flat 2)", last, deleted: true))
        #expect(device.bills.recurrences(listID: list).isEmpty, "A tombstone hides it")
        // A row the stamp can't order is applied, and the list pulled.
        device.server.clearLog()
        change(.update, template("Unstamped", nil))
        await device.bills.settle()
        #expect(names(device.server.log).contains("GET bill_recurrences"))
        #expect(SharedBills.tableNames.contains("bill_recurrences"), "The engine hands its changes over")
    }

    /// Through the engine (T8 review; the Android port's engine dropped them): a `bill_recurrences` change on the
    /// list's channel reaches the recurring bills, by the echo rule, and its tombstone hides the template.
    @Test func aTemplateChangeOnTheListsChannelReachesTheRecurringBills() async throws {
        let device = await balancesDevice()
        defer { device.remove(); TreeDevice.removeDefaults(scope: device.me) }
        let (context, list) = try engineList(device)
        let realtime = RealtimeClient()
        let engine = SharedListSyncEngine(supabase: device.manager, realtime: realtime, connectsRealtime: false, bills: device.bills)
        engine.configure(context: context)
        await engine.settle()
        engine.subscribe(to: list)
        await engine.settle()
        await device.bills.settle()
        #expect(engine.boundBindings(list.id)?.contains { $0.table == "bill_recurrences" } == true, "Bound on an M8 server")
        let id = UUID()
        var row: [String: Any] = ["id": lowered(id), "list_id": lowered(list.id), "created_by": sam, "name": "Rent", "currency": "GBP",
                                  "amount_minor": 120_000, "repeats": "monthly", "anchor_date": "2026-11-01",
                                  "shares": [["user_id": device.me, "weight": 1, "parts": 360_360], ["user_id": sam, "weight": 1, "parts": 360_360]],
                                  "paused": false, "next_index": 1, "next_due": "2026-12-01", "payer_user_id": sam, "payer_guest": NSNull(),
                                  "deleted_at": NSNull(), "updated_at": device.server.stamp()]
        let channel = realtime.channel(topic: "realtime:coop:\(lowered(list.id))")
        channel.onPostgresChange?(RealtimePostgresChange(kind: .insert, table: "bill_recurrences", record: row, oldRecord: [:]))
        #expect(device.bills.recurrences(listID: list.id).map(\.id) == [id], "Sam's template shows")
        #expect(device.bills.recurrence(id: id)?.nextDue == "2026-12-01")
        row["deleted_at"] = "2026-11-12T10:00:00Z"
        row["updated_at"] = device.server.stamp()
        channel.onPostgresChange?(RealtimePostgresChange(kind: .update, table: "bill_recurrences", record: row, oldRecord: [:]))
        #expect(device.bills.recurrences(listID: list.id).isEmpty, "Its tombstone hides it")
        engine.unsubscribe(from: list.id)
    }

    @Test func aServerWithoutM8KeepsBalancesButHidesItsFeatures() async throws {
        let device = BillDevice()   // M7's server: no 20261107170000
        defer { device.remove() }
        await device.start()
        #expect(device.bills.isAvailable == true && device.bills.balancesAvailable == false)
        let list = UUID()
        // Its settlements have no status: they count (M7 had no settlement UI, so none exist in practice).
        device.server.put("bill_settlements", ["id": lowered(UUID()), "list_id": lowered(list), "from_user_id": sam, "to_user_id": device.me,
                                               "amount_minor": 1000, "currency": "GBP", "created_by": sam])
        device.server.clearLog()
        await device.bills.refresh(listIDs: [list])
        #expect(!device.server.log.contains { $0.path == "/rest/v1/bill_recurrences" })
        #expect(BalanceMath.ledger(bills: [], settlements: device.bills.settlements(listID: list)).nets["GBP"]?[PartyKey.member(sam)] == 1000)
        // No shared Mark as Paid (it would count at once), groups, templates, quick expenses or payment links.
        #expect(!device.bills.canRecord(from: .me, to: .member(userID: sam), listID: list))
        #expect(throws: BillStoreError.unavailable) { try device.bills.record(one(.me, .member(userID: sam), 100), listID: list) }
        #expect(!device.bills.canCreateExpense(listID: list) && !device.bills.canCreateRecurrence(listID: list))
        let taxi = QuickExpense(name: "Taxi", amountMinor: 3000, currency: "GBP", date: "2026-11-12", payer: .me, people: [.me], weights: nil)
        #expect(throws: BillStoreError.unavailable) { try device.bills.createExpense(taxi, listID: list) }
        let rent = RecurrenceDraft(name: "Rent", amountMinor: 120_000, currency: "GBP", repeats: "monthly", anchorDate: "2026-11-12",
                                   payer: .me, people: [.me])
        #expect(throws: BillStoreError.unavailable) { try device.bills.createRecurrence(rent, listID: list) }
        let links = PaymentLinksService(supabase: device.manager, balancesAvailable: { device.bills.balancesAvailable })
        device.server.clearLog()
        let shownLinks = await links.links(listID: list)
        #expect(shownLinks == nil && device.server.log.isEmpty, "Not asked")
        #expect(device.bills.outbox.isEmpty)

        // While the probe hasn't answered, one row is queued as usual; a group waits for the M8 server.
        let unknown = BillDevice()
        defer { unknown.remove() }
        unknown.server.hasBalances = nil
        await unknown.start()
        #expect(unknown.bills.balancesAvailable == nil && unknown.bills.canRecord(from: .me, to: .member(userID: sam), listID: list))
        unknown.server.offline = true
        try unknown.bills.record(one(.me, .member(userID: sam), 100), listID: list)
        #expect(unknown.bills.outbox.count == 1)
        let group = SettlementPlan(rows: [SettlementPlan.Row(from: .me, to: .member(userID: sam), amountMinor: 1, currency: "GBP"),
                                          SettlementPlan.Row(from: .me, to: .member(userID: sam), amountMinor: 2, currency: "GBP")],
                                   groupID: UUID(), paid: nil)
        #expect(throws: BillStoreError.unavailable) { try unknown.bills.record(group, listID: list) }
    }

    @Test func settlementRowsApplyByTheEchoRule() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        let id = try device.bills.record(one(.me, .member(userID: sam), 2340), listID: list)[0]
        await device.bills.settle()
        let pending = try #require(device.server.row("bill_settlements", lowered(id)))
        func change(_ row: [String: Any]) {
            device.bills.apply(RealtimePostgresChange(kind: .update, table: "bill_settlements", record: row, oldRecord: [:]))
        }
        // Sam confirms on their phone: an UPDATE of the status, later by the stamp. The balance moves.
        var confirmed = pending
        confirmed["status"] = "confirmed"; confirmed["confirmed_by"] = sam; confirmed["confirmed_at"] = "2026-11-12T11:00:00Z"
        confirmed["updated_at"] = device.server.stamp()
        change(confirmed)
        #expect(device.bills.settlements(listID: list).first?.status == .confirmed)
        #expect(BalanceMath.ledger(bills: [], settlements: device.bills.settlements(listID: list)).nets["GBP"]?[PartyKey.member(device.me)] == 2340)
        // A late copy of the pending row is older: ignored.
        change(pending)
        #expect(device.bills.settlements(listID: list).first?.status == .confirmed)
        // list-notify's mark, later: nothing shown changes.
        var marked = confirmed
        marked["notified_at"] = "2026-11-12T11:00:01Z"
        marked["updated_at"] = device.server.stamp()
        let before = try #require(device.bills.settlements(listID: list).first)
        change(marked)
        var after = try #require(device.bills.settlements(listID: list).first)
        after.notifiedAt = nil
        #expect(after == before)
        // A decline from Sam's phone: a tombstone with declined_at. It goes from the balance and is told to me.
        let other = try device.bills.record(one(.me, .member(userID: sam), 990), listID: list)[0]
        await device.bills.settle()
        var declined = try #require(device.server.row("bill_settlements", lowered(other)))
        declined["deleted_at"] = SupabaseTimestamp.string(from: device.clock.now)
        declined["declined_at"] = SupabaseTimestamp.string(from: device.clock.now)
        declined["updated_at"] = device.server.stamp()
        change(declined)
        #expect(!device.bills.settlements(listID: list).contains { $0.id == other } && device.bills.declined(listID: list).map(\.id) == [other])
    }

    @Test func aCancelAndItsUndoAreSentAloneInOrder() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        device.server.offline = true
        let chunked = try #require(SettleUp.plan(BalanceRow(currency: "GBP", from: PartyKey.member(device.me), to: PartyKey.member(sam),
                                                            amount: 1_500_000_000), amount: 1_500_000_000, parties: [:],
                                                 recorder: PartyKey.member(device.me)))
        try device.bills.record(chunked, listID: list)
        let rows = device.bills.settlements(listID: list)
        try device.bills.remove(settlements: rows)
        #expect(device.bills.settlements(listID: list).isEmpty)
        try device.bills.restore(settlements: rows)
        #expect(device.bills.settlements(listID: list).count == 2, "Held, so the Undo shows at once offline")
        #expect(device.bills.outbox.map(\.kind) == [.insertMany, .patch, .patch], "Barriers: nothing merged")
        #expect(device.bills.outbox.dropFirst().allSatisfy { $0.byGroup })
        // Killed and launched again: the queue survives, groups and all.
        device.restart()
        #expect(device.bills.outbox.map(\.kind) == [.insertMany, .patch, .patch] && device.bills.outbox.dropFirst().allSatisfy { $0.byGroup })
        device.server.offline = false
        device.server.clearLog()
        await device.start()
        await device.bills.flush()
        await device.bills.settle()
        let group = try #require(rows.first?.groupID)
        #expect(names(device.server.writes) == ["POST bill_settlements", "PATCH bill_settlements", "PATCH bill_settlements",
                                                "POST /functions/v1/list-notify"])
        #expect(device.server.writes[1...2].allSatisfy { $0.query == "group_id=eq.\(lowered(group))" })
        #expect(device.server.rows("bill_settlements").allSatisfy { !($0["deleted_at"] is String) && $0["status"] as? String == "pending" })
        #expect(device.bills.outbox.isEmpty && device.bills.lastError == nil)

        // One row too (T8 review: a group's patches can't merge anyway, so the barrier went unchecked): its cancel and
        // undo merge neither into its unsent insert nor into each other.
        device.server.offline = true
        let single = try device.bills.record(one(.me, .member(userID: sam), 990), listID: list)[0]
        let row = try #require(device.bills.settlements(listID: list).first { $0.id == single })
        try device.bills.remove(settlements: [row])
        try device.bills.restore(settlements: [row])
        #expect(device.bills.outbox.map(\.kind) == [.insert, .patch, .patch] && !device.bills.outbox.contains { $0.byGroup })
        #expect((device.bills.outbox[0].body as? [String: Any])?["deleted_at"] == nil, "The insert stays as recorded")
        device.server.offline = false
        device.server.clearLog()
        await device.bills.flush()
        await device.bills.settle()
        #expect(Array(names(device.server.writes).prefix(3)) == ["POST bill_settlements", "PATCH bill_settlements", "PATCH bill_settlements"])
        #expect(device.server.writes.count >= 3 && device.server.writes[1...2].allSatisfy { $0.query == "id=eq.\(lowered(single))" })
        #expect(!(device.server.row("bill_settlements", lowered(single))?["deleted_at"] is String) && device.bills.lastError == nil)
    }

    /// A declined payment is told to its recorder as well as its payer (§9.3; T8 review: only the payer-recorder was tested).
    @Test func aDeclinedPaymentIsToldToItsRecorderToo() async throws {
        let device = await balancesDevice(role: "owner")
        defer { device.remove() }
        let list = UUID()
        let yesterday = device.server.clock.addingTimeInterval(-86_400)
        // The owner recorded Alex's payment to Sam, and Sam hasn't received it; Alex's own record of another isn't mine.
        let recorded = device.server.putSettlement(list: list, from: alex, to: sam, amount: 900, status: "pending", createdBy: device.me,
                                                   declined: yesterday)
        device.server.putSettlement(list: list, from: alex, to: sam, amount: 300, status: "pending", createdBy: alex, declined: yesterday)
        await device.bills.refresh(listIDs: [list])
        #expect(device.bills.heldDeclined(listID: list).count == 2)
        #expect(device.bills.declined(listID: list).map(\.id) == [recorded], "Its recorder is told, as its payer would be")
        let who = BalanceNames(myKey: PartyKey.member(device.me), members: [sam: "Sam", alex: "Alex"])
        let rows = PaymentRows.rows(live: [], declined: device.bills.declined(listID: list), me: device.me, names: who,
                                    ledger: BalanceMath.ledger(bills: [], settlements: []), locale: Locale(identifier: "en_GB"))
        #expect(rows.map(\.role) == [.declined] && rows.first?.canDismiss == true)
        #expect(rows.first?.text == "Sam hasn't received your £9.00 yet")
    }

    @Test func paymentRefusalsAreExplained() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        let server = device.server
        // A group that joins rows an earlier request wrote: refused (23514), "couldn't be recorded".
        let group = UUID()
        server.putSettlement(list: list, from: device.me, to: sam, amount: 5, status: "pending", createdBy: device.me, group: group)
        let plan = SettlementPlan(rows: [SettlementPlan.Row(from: .me, to: .member(userID: sam), amountMinor: 1, currency: "GBP"),
                                         SettlementPlan.Row(from: .me, to: .member(userID: sam), amountMinor: 2, currency: "GBP")],
                                  groupID: group, paid: nil)
        try device.bills.record(plan, listID: list)
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "This payment couldn't be recorded." && device.bills.outbox.isEmpty)
        // Someone who isn't on the list (the guard's 23514) and RLS (42501).
        func refusedWith(_ status: Int, _ code: String, _ message: String) async throws -> String? {
            server.intercept = { request in
                guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_settlements" else { return nil }
                return stub(status, ["code": code, "message": message])
            }
            defer { server.intercept = nil }
            try device.bills.record(one(.me, .member(userID: sam), Int64.random(in: 10...9_000)), listID: list)
            await device.bills.settle()
            return device.bills.lastError?.message
        }
        #expect(try await refusedWith(400, "23514", "A settlement is between two people on the list") == "This payment couldn't be recorded.")
        #expect(try await refusedWith(400, "23514", "A bill is settled in its own currency") == "This payment couldn't be recorded.")
        #expect(try await refusedWith(403, "42501", "Not a member of this list") == "You can't change this payment.")
        // A refused record takes its queued cancel with it.
        server.offline = true
        let id = try device.bills.record(one(.me, .member(userID: sam), 4321), listID: list)[0]
        try device.bills.remove(settlements: [try #require(device.bills.settlements(listID: list).first { $0.id == id })])
        server.offline = false
        server.intercept = { request in
            guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bill_settlements" else { return nil }
            return stub(400, ["code": "23514", "message": "A settlement is between two people on the list"])
        }
        server.clearLog()
        await device.bills.flush()
        await device.bills.settle()
        server.intercept = nil
        #expect(names(server.writes) == ["POST bill_settlements"] && device.bills.outbox.isEmpty)
        // A take-back that matches nothing, or a group in part (at commit): "You can't change this payment."
        let mine = try device.bills.record(one(.me, .member(userID: sam), 777), listID: list)[0]
        await device.bills.settle()
        server.changeSettlement(mine) { $0["created_by"] = alex }   // as if someone else had recorded it
        try device.bills.remove(settlements: [try #require(device.bills.settlements(listID: list).first { $0.id == mine })])
        await device.bills.settle()
        #expect(device.bills.lastError?.message == "You can't change this payment.")
        // A bill past the gross cap, refused by the server: "This bill is too large to split."
        server.intercept = { request in
            guard request.httpMethod == "POST", request.url?.path == "/rest/v1/bills" else { return nil }
            return stub(400, ["code": "23514", "message": "The bill is too large to split"])
        }
        try await device.createBill(on: list)
        server.intercept = nil
        #expect(device.bills.lastError?.message == "This bill is too large to split.")
    }

    @Test func signOutForgetsBalancesState() async throws {
        let device = await balancesDevice()
        defer { device.remove() }
        let list = UUID()
        let server = device.server
        server.putSettlement(list: list, from: device.me, to: sam, amount: 100, status: "pending", createdBy: device.me,
                             declined: server.clock.addingTimeInterval(-60))
        server.putSettlement(list: list, from: sam, to: device.me, amount: 2340, status: "pending", createdBy: sam)
        try device.bills.createRecurrence(RecurrenceDraft(name: "Rent", amountMinor: 120_000, currency: "GBP", repeats: "monthly",
                                                          anchorDate: "2026-11-20", payer: .me, people: [.me, .member(userID: sam)]),
                                          listID: list)
        await device.bills.settle()
        await device.bills.refresh(listIDs: [list])
        try device.bills.record(one(.member(userID: sam), .me, 2340), listID: list)   // waiting for me: the prompt
        await device.bills.settle()
        #expect(device.bills.confirmRequest != nil && !device.bills.recurrences(listID: list).isEmpty)
        #expect(!device.bills.declined(listID: list).isEmpty && device.bills.hasPulled(listID: list))
        // A list I'm no longer on: its templates, declined payments, prompt and pull mark go.
        device.bills.forget(listIDs: [list])
        #expect(device.bills.recurrences(listID: list).isEmpty && device.bills.declined(listID: list).isEmpty)
        #expect(device.bills.confirmRequest == nil && !device.bills.hasPulled(listID: list))
        // Sign-out: all of it, and the probe's answer.
        await device.bills.refresh(listIDs: [list])
        device.bills.dismissDeclined([UUID()])
        // The prompt asked about Sam's payment this session (T8 review: the old account's session ends too).
        PaymentPromptMemory.reset()
        defer { PaymentPromptMemory.reset() }
        let asked = try #require(device.bills.toConfirm(listIDs: [list]).first)
        PaymentPromptMemory.markAsked(asked)
        #expect(PaymentPromptMemory.next(from: [asked]) == nil)
        device.bills.resetForAccountTransition()
        #expect(device.bills.balancesAvailable == nil && device.bills.recurrences(listID: list).isEmpty && device.bills.heldDeclined(listID: list).isEmpty)
        #expect(device.bills.dismissedDeclined.isEmpty && device.bills.lastPulled.isEmpty)
        #expect(PaymentPromptMemory.next(from: [asked])?.id == asked.id, "Asked again in the next account's session")
        // The engine forgets co-members' payment links with the account, and a list's when the user leaves it; and the
        // account's exchange-rate back-off (the rates themselves are public and stay).
        let links = PaymentLinksService(supabase: device.manager, balancesAvailable: { true }, now: { device.clock.now })
        server.paymentLinkRows = [["user_id": sam, "monzo": "sam-smith", "paypal": NSNull(), "revolut": NSNull()]]
        let read = await links.links(listID: list)
        #expect(read?[sam]?.monzo == "sam-smith")
        let clock = device.clock
        let rates = FxRates(supabase: device.manager, cacheURL: device.directory.appendingPathComponent("fx-rates.json"), now: { clock.now })
        server.scripted["/functions/v1/fx"] = [(429, ["error": "Too soon", "code": "rate_limited", "retryAfter": 600])]
        await rates.refreshIfNeeded()
        #expect(rates.notBefore != nil && !rates.needsRefresh, "Backing off for this account")
        let engine = SharedListSyncEngine(supabase: device.manager, realtime: RealtimeClient(), connectsRealtime: false, bills: device.bills,
                                          paymentLinks: links, fxRates: rates)
        engine.resetForAccountTransition()
        #expect(links.cachedLinks(listID: list) == nil)
        #expect(rates.notBefore == nil)
    }
}

private extension BillSettlementSnapshot {
    func with(group: UUID?) -> BillSettlementSnapshot {
        var copy = self
        copy.groupID = group
        return copy
    }
}
