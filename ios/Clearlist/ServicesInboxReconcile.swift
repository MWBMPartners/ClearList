//
//  ServicesInboxReconcile.swift
//  Clearlist
//
//  The Smart Inbox actions that change what an earlier action made (CONTRACT section 8 "The reconciling kinds",
//  section 15; S2-04): `trip.update_plans`, `trip.cancel_plans` and `receipt.refund`.
//
//  • The guard rule (`InboxGuard`) is the Swift twin of `applyGuarded` and `compensateGuarded` in
//    `supabase/functions/_shared/inbox/reconcile.ts`. `InboxReconcileGuardCases.json` (identical to
//    `supabase/tests/inbox-reconcile-guard-cases.json`) holds the cases both sides pass.
//  • A change lands only where the record still holds `from`; where it holds `to` it is done; anywhere else the
//    person edited it, so it is kept and said so. A start (starts_at, start_date) and an end (ends_at, end_date)
//    each move together.
//  • A cancelled plan is a crossed-out plan (`ListItem.crossedOutAt`, the list's own "cancelled" mark). Nothing
//    is ever deleted.
//  • A refund adds one negative receipt line and applies the guarded total.
//  • Undo puts a field back to `from` only while it still holds `to`; un-crosses only plans this apply crossed
//    out; removes the refund line only while its fingerprint matches.
//  • A target that isn't on this device (no apply marker) leaves the action unclaimed. A target whose records
//    are all gone is sent to review with a note; nothing is recreated.
//
//  Logs hold no names or text. Android: `core/data` (A-05 twin).
//

import Foundation
import SwiftData

// MARK: - The guard rule

nonisolated enum InboxGuard {
    /// A field's value: text (a title, a timestamp, a day) or an amount in minor units. Unset is `nil`.
    enum Value: Equatable, Sendable {
        case text(String)
        case number(Int)
    }

    struct Change: Equatable, Sendable {
        var field: String
        var from: Value?
        var to: Value?
    }

    typealias Record = [String: Value]

    struct Applied: Equatable, Sendable {
        var record: Record
        var applied: [String]
        var already: [String]
        var kept: [String]
    }

    struct Compensated: Equatable, Sendable {
        var record: Record
        var restored: [String]
        var kept: [String]
    }

    /// A plan's start and end each change together: both guards hold or neither field changes.
    static let groups: [[String]] = [["starts_at", "start_date"], ["ends_at", "end_date"]]

    private static func grouped(_ changes: [Change]) -> [[Change]] {
        var out: [[Change]] = []
        for group in groups {
            let part = changes.filter { group.contains($0.field) }
            if !part.isEmpty { out.append(part) }
        }
        for change in changes where !groups.contains(where: { $0.contains(change.field) }) { out.append([change]) }
        return out
    }

    static func apply(_ record: Record, _ changes: [Change]) -> Applied {
        var out = record
        var applied: [String] = [], already: [String] = [], kept: [String] = []
        for group in grouped(changes) {
            if group.allSatisfy({ record[$0.field] == $0.to }) { already += group.map(\.field); continue }
            if !group.allSatisfy({ record[$0.field] == $0.from || record[$0.field] == $0.to }) { kept += group.map(\.field); continue }
            for change in group { out[change.field] = change.to }
            applied += group.map(\.field)
        }
        return Applied(record: out, applied: applied, already: already, kept: kept)
    }

    static func compensate(_ record: Record, _ changes: [Change]) -> Compensated {
        var out = record
        var restored: [String] = [], kept: [String] = []
        for group in grouped(changes) {
            if !group.allSatisfy({ record[$0.field] == $0.to }) { kept += group.map(\.field); continue }
            for change in group { out[change.field] = change.from }
            restored += group.map(\.field)
        }
        return Compensated(record: out, restored: restored, kept: kept)
    }
}

// MARK: - Payloads (mirror `validateActionPayload`)

nonisolated struct InboxPlanChange: Equatable, Sendable {
    var field: String
    var from: String?
    var to: String?
}

nonisolated struct InboxReconcilePayload: Equatable, Sendable {
    struct PlanUpdate: Equatable, Sendable { var id: UUID; var changes: [InboxPlanChange] }
    struct PlanCancel: Equatable, Sendable { var id: UUID; var title: String? }
    struct Refund: Equatable, Sendable {
        var line: UUID
        var receipt: UUID
        var currency: String
        var amountMinor: Int
        var refundedOn: String?
        var totalFrom: Int?
        var totalTo: Int?
    }

    enum Detail: Equatable, Sendable {
        case update([PlanUpdate])
        case cancel([PlanCancel], refundMinor: Int?, refundCurrency: String?)
        case refund(Refund)
    }

    /// The action whose apply made the records (`target.action`).
    var targetAction: UUID
    var detail: Detail

    /// Ids of the plans this action names (lower case), in order; empty for a refund.
    var planIDs: [UUID] {
        switch detail {
        case .update(let plans): return plans.map(\.id)
        case .cancel(let plans, _, _): return plans.map(\.id)
        case .refund: return []
        }
    }
}

nonisolated enum InboxReconcilePayloads {
    static let planFields = ["title", "starts_at", "ends_at", "start_date", "end_date", "place"]
    private static let ownerKeys: Set<String> = ["owner", "ownerid", "ownerref", "userid", "user", "uid", "accountid", "account",
                                                 "createdby", "sub", "tenant", "tenantid"]

    private static func fail(_ reason: String) -> InboxPayloadError { InboxPayloadError(reason: reason) }

    private static func hasOwnerField(_ json: InboxJSON, depth: Int = 0) -> Bool {
        guard depth <= 8 else { return false }
        switch json {
        case .array(let items): return items.contains { hasOwnerField($0, depth: depth + 1) }
        case .object(let object):
            return object.contains { key, value in
                ownerKeys.contains(key.lowercased().replacingOccurrences(of: "_", with: "").replacingOccurrences(of: "-", with: ""))
                    || hasOwnerField(value, depth: depth + 1)
            }
        default: return false
        }
    }

    private static func onlyKeys(_ json: InboxJSON?, _ allowed: [String]) -> Bool {
        guard let object = json?.object else { return false }
        return object.keys.allSatisfy(allowed.contains)
    }

    private static func uuid(_ json: InboxJSON?) -> UUID? { json?.string.flatMap { UUID(uuidString: $0) } }

    private static func length(_ value: String) -> Int { value.unicodeScalars.count }

    private static func isTimestamp(_ value: String) -> Bool {
        value.range(of: #"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,3})?(Z|[+-]\d{2}:\d{2})$"#, options: .regularExpression) != nil
            && InboxPayloads.timestamp(value) != nil
    }

    /// A plan field's value in a change: nil for `null`, else what `trip.add_plans` takes for that field.
    private static func planValue(_ field: String, _ json: InboxJSON) throws -> String? {
        if case .null = json { return nil }
        guard let value = json.string else { throw fail("a change value is not valid for its field") }
        switch field {
        case "title": guard (1...200).contains(length(value)) else { throw fail("a change value is not valid for its field") }
        case "place": guard (1...300).contains(length(value)) else { throw fail("a change value is not valid for its field") }
        case "start_date", "end_date": guard InboxPayloads.isValidDay(value) else { throw fail("a change value is not valid for its field") }
        default: guard isTimestamp(value) else { throw fail("a change value is not valid for its field") }
        }
        return value
    }

    private static func minor(_ json: InboxJSON?, positive: Bool = false) -> Int? {
        guard let value = json?.int, value >= (positive ? 1 : 0) else { return nil }
        return value
    }

    private static func currency(_ json: InboxJSON?) -> String? {
        guard let value = json?.string, value.count == 3, value.allSatisfy({ $0.isASCII && $0.isUppercase }) else { return nil }
        return value
    }

    /// `kind` is one of the three reconciling kinds; anything the server's `validateActionPayload` refuses, this refuses.
    static func parse(_ kind: InboxActionKind, _ payload: InboxJSON) throws -> InboxReconcilePayload {
        guard payload.object != nil else { throw fail("an action payload must be an object") }
        guard !hasOwnerField(payload) else { throw fail("an action payload must not name an owner") }
        guard let ids = payload["new_ids"], ids.object != nil else { throw fail("new_ids is required") }
        let targetKeys = kind == .receiptRefund ? ["action", "receipt"] : ["action"]
        guard onlyKeys(payload["target"], targetKeys), let action = uuid(payload["target"]?["action"]),
              kind != .receiptRefund || uuid(payload["target"]?["receipt"]) != nil
        else { throw fail("the target must name the action") }

        switch kind {
        case .tripUpdatePlans:
            guard onlyKeys(payload, ["new_ids", "target", "plans"]), onlyKeys(ids, []) else { throw fail("unknown field in trip.update_plans") }
            let rows = try planRows(payload["plans"], keys: ["id", "changes"])
            var plans: [InboxReconcilePayload.PlanUpdate] = []
            for (id, row) in rows {
                guard let list = row["changes"]?.array, (1...6).contains(list.count) else { throw fail("a plan holds 1 to 6 changes") }
                var seen: Set<String> = []
                var changes: [InboxPlanChange] = []
                for item in list {
                    guard onlyKeys(item, ["field", "from", "to"]), let from = item["from"], let to = item["to"],
                          let field = item["field"]?.string, planFields.contains(field)
                    else { throw fail("a change is {field, from, to}") }
                    guard seen.insert(field).inserted else { throw fail("a field changes once per plan") }
                    let before = try planValue(field, from), after = try planValue(field, to)
                    guard !(field == "title" && after == nil) else { throw fail("a plan keeps its title") }
                    guard before != after else { throw fail("a change must change the value") }
                    changes.append(InboxPlanChange(field: field, from: before, to: after))
                }
                func to(_ field: String) -> String? { changes.first { $0.field == field }?.to }
                guard !(to("starts_at") != nil && to("start_date") != nil), !(to("ends_at") != nil && to("end_date") != nil)
                else { throw fail("a plan has a time or a date, not both") }
                plans.append(.init(id: id, changes: changes))
            }
            return InboxReconcilePayload(targetAction: action, detail: .update(plans))

        case .tripCancelPlans:
            guard onlyKeys(payload, ["new_ids", "target", "plans", "refund"]), onlyKeys(ids, []) else { throw fail("unknown field in trip.cancel_plans") }
            let rows = try planRows(payload["plans"], keys: ["id", "title"])
            var plans: [InboxReconcilePayload.PlanCancel] = []
            for (id, row) in rows {
                var title: String?
                if let raw = row["title"] {
                    guard let text = raw.string, (1...200).contains(length(text)) else { throw fail("a plan title is not valid") }
                    title = text
                }
                plans.append(.init(id: id, title: title))
            }
            var refundMinor: Int?, refundCurrency: String?
            if let refund = payload["refund"] {
                guard onlyKeys(refund, ["amount_minor", "currency"]), let amount = minor(refund["amount_minor"], positive: true),
                      let code = currency(refund["currency"]) else { throw fail("refund is not valid") }
                refundMinor = amount
                refundCurrency = code
            }
            return InboxReconcilePayload(targetAction: action, detail: .cancel(plans, refundMinor: refundMinor, refundCurrency: refundCurrency))

        case .receiptRefund:
            guard onlyKeys(payload, ["new_ids", "target", "currency", "amount_minor", "refunded_on", "changes"]), onlyKeys(ids, ["line"])
            else { throw fail("unknown field in receipt.refund") }
            guard let line = uuid(ids["line"]), let receipt = uuid(payload["target"]?["receipt"]) else { throw fail("new_ids.line must be a UUID") }
            guard let code = currency(payload["currency"]) else { throw fail("currency must be an ISO 4217 code") }
            guard let amount = minor(payload["amount_minor"], positive: true) else { throw fail("amount_minor must be a positive integer") }
            var day: String?
            if let raw = payload["refunded_on"] {
                guard let text = raw.string, InboxPayloads.isValidDay(text) else { throw fail("refunded_on must be YYYY-MM-DD") }
                day = text
            }
            var totalFrom: Int?, totalTo: Int?
            if let raw = payload["changes"] {
                guard let list = raw.array, list.count <= 1 else { throw fail("changes is not valid") }
                if let item = list.first {
                    guard onlyKeys(item, ["field", "from", "to"]), item["field"]?.string == "total_minor",
                          let from = minor(item["from"]), let to = minor(item["to"]), from != to else { throw fail("changes is not valid") }
                    totalFrom = from
                    totalTo = to
                }
            }
            return InboxReconcilePayload(targetAction: action, detail: .refund(.init(
                line: line, receipt: receipt, currency: code, amountMinor: amount, refundedOn: day, totalFrom: totalFrom, totalTo: totalTo)))

        default:
            throw fail("not a reconciling action")
        }
    }

    /// 1 to 20 plans, each an object of `keys` with a distinct UUID `id`; the plan objects by id, in order.
    private static func planRows(_ json: InboxJSON?, keys: [String]) throws -> [(UUID, InboxJSON)] {
        guard let list = json?.array, (1...20).contains(list.count) else { throw fail("plans must hold 1 to 20 plans") }
        var seen: Set<UUID> = []
        var out: [(UUID, InboxJSON)] = []
        for item in list {
            guard onlyKeys(item, keys), let id = uuid(item["id"]), seen.insert(id).inserted else { throw fail("a plan needs a distinct id") }
            out.append((id, item))
        }
        return out
    }
}

// MARK: - What an apply did, kept on this device

/// What this device did for one reconciling action: the fields written, done, kept, the plans it crossed out. Undo
/// reads it so it puts back only what the apply changed; the row reads it to say what was kept.
nonisolated struct InboxReconcileReport: Codable, Equatable, Sendable {
    /// Plan id (lower case) -> contract fields this apply wrote.
    var applied: [String: [String]] = [:]
    /// Fields already holding the new value.
    var already: [String: [String]] = [:]
    /// Fields the person had edited ("cancelled" when a ticked plan wasn't crossed out).
    var kept: [String: [String]] = [:]
    /// Plans this apply crossed out (undo un-crosses only these).
    var cancelled: [String] = []
    var alreadyCancelled: [String] = []
    /// Plans (or the receipt) that weren't on this device.
    var missing: [String] = []
    /// A receipt total: "applied", "already" or "kept".
    var total: String?
    /// Why the action went back to review instead of applying.
    var review: String?

    var keptCount: Int { kept.count + (total == "kept" ? 1 : 0) }
}

nonisolated struct InboxReconcileReports: @unchecked Sendable {
    let defaults: UserDefaults
    let scope: String

    private var key: String { "clearlist.inbox.reconcileReports.\(scope)" }

    private func load() -> [String: InboxReconcileReport] {
        guard let data = defaults.data(forKey: key), let all = try? JSONDecoder().decode([String: InboxReconcileReport].self, from: data) else { return [:] }
        return all
    }

    private func save(_ all: [String: InboxReconcileReport]) {
        if let data = try? JSONEncoder().encode(all) { defaults.set(data, forKey: key) }
    }

    func report(for action: UUID) -> InboxReconcileReport? { load()[action.uuidString.lowercased()] }

    func set(_ report: InboxReconcileReport, for action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = report
        save(all)
    }

    func clear(_ action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = nil
        save(all)
    }

    static func removeAll(scope: String, defaults: UserDefaults) { defaults.removeObject(forKey: "clearlist.inbox.reconcileReports.\(scope)") }
}

// MARK: - Plans and receipts as guarded records

/// How a trip plan reads and writes through the contract's field names.
@MainActor
enum InboxPlanRecord {
    /// A date-only plan's end day is the note "Until <day>" that `trip.add_plans` writes.
    private static func untilDay(_ notes: String?) -> String? {
        guard let notes, notes.hasPrefix("Until ") else { return nil }
        let day = String(notes.dropFirst(6))
        return InboxPayloads.isValidDay(day) ? day : nil
    }

    static func stamp(_ epoch: Int) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter.string(from: ServerBounds.date(epochSeconds: epoch))
    }

    /// A change value in the form the record reads: a timestamp becomes its UTC instant, a title is trimmed and bounded.
    static func canonical(_ field: String, _ value: String?) -> InboxGuard.Value? {
        guard let value else { return nil }
        switch field {
        case "starts_at", "ends_at":
            guard let date = InboxPayloads.timestamp(value), let epoch = ServerBounds.epochSeconds(date) else { return .text(value) }
            return .text(stamp(epoch))
        case "title":
            return .text(ServerBounds.text(value.trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.nameLength)
                .trimmingCharacters(in: .whitespacesAndNewlines))
        case "place":
            return .text(ServerBounds.text(value, limit: ServerBounds.nameLength))
        default:
            return .text(value)
        }
    }

    static func record(_ item: ListItem) -> InboxGuard.Record {
        var record: InboxGuard.Record = ["title": .text(item.name)]
        if let start = item.startAt.flatMap(ServerBounds.epochSeconds) { record["starts_at"] = .text(stamp(start)) }
        else if let day = item.dayDate { record["start_date"] = .text(day) }
        if let end = item.endAt.flatMap(ServerBounds.epochSeconds) { record["ends_at"] = .text(stamp(end)) }
        else if let day = untilDay(item.notes) { record["end_date"] = .text(day) }
        if let place = item.placeName { record["place"] = .text(place) }
        return record
    }

    static func guardChanges(_ changes: [InboxPlanChange]) -> [InboxGuard.Change] {
        changes.map { InboxGuard.Change(field: $0.field, from: canonical($0.field, $0.from), to: canonical($0.field, $0.to)) }
    }

    /// An "end date" can only be written into a plan whose notes are empty or already that end-day note.
    private static func canWriteEndDay(_ item: ListItem) -> Bool { item.notes == nil || item.notes?.isEmpty == true || untilDay(item.notes) != nil }

    /// Writes the `fields` of `new` into `item`: only what the guard applied (or restored) is touched.
    static func write(_ new: InboxGuard.Record, fields: Set<String>, to item: ListItem, lists: [ClearList]) {
        let stop = item.list
        let zone = stop.map { TripTree.zone(of: $0, in: TripTree.tree(rootID: $0.treeRootID, in: lists)) } ?? .autoupdatingCurrent
        let oldDay = item.dayDate
        func text(_ field: String) -> String? { if case .text(let value)? = new[field] { return value }; return nil }

        if fields.contains("title"), let title = text("title"), item.name != title { item.name = title }
        if fields.contains("place") {
            let place = text("place")
            if item.placeName != place { item.placeName = place }
        }
        if !fields.isDisjoint(with: ["starts_at", "start_date"]) {
            if let start = text("starts_at").flatMap(InboxPayloads.timestamp) {
                item.startAt = start
                item.dayDate = ServerBounds.dayDate(TripTime.localDate(start, zone: zone))
            } else {
                item.startAt = nil
                item.dayDate = ServerBounds.dayDate(text("start_date"))
            }
        }
        if !fields.isDisjoint(with: ["ends_at", "end_date"]) {
            item.endAt = text("ends_at").flatMap(InboxPayloads.timestamp)
            if fields.contains("end_date") {
                if let day = text("end_date") { item.notes = "Until \(day)" }
                else if untilDay(item.notes) != nil { item.notes = nil }
            }
        }
        if !fields.isDisjoint(with: ["starts_at", "start_date", "ends_at", "end_date"]) {
            let times = ServerBounds.planTimes(start: item.startAt.flatMap(ServerBounds.epochSeconds),
                                               end: item.endAt.flatMap(ServerBounds.epochSeconds), duration: item.durationMinutes)
            item.startAt = times.start.map { ServerBounds.date(epochSeconds: $0) }
            item.endAt = times.end.map { ServerBounds.date(epochSeconds: $0) }
            if item.durationMinutes != times.duration { item.durationMinutes = times.duration }
        }
        guard let stop else { return }
        if item.dayDate != oldDay, let day = item.dayDate {
            let others = TripPlanEdits.plans(of: stop).filter { $0.dayDate == day && $0.id != item.id }
            item.sortOrder = (others.map(\.sortOrder).max() ?? -1) + 1
        }
        for day in Set([oldDay, item.dayDate].compactMap { $0 }) { TripPlanEdits.normalize(day: day, in: stop) }
        stop.markAsUpdated()
    }

    /// Applies a plan's changes under the guards. A plan whose notes the person wrote can't take an end day
    /// without overwriting them, so that end (the pair) is kept.
    static func apply(_ changes: [InboxPlanChange], to item: ListItem, lists: [ClearList]) -> (applied: [String], already: [String], kept: [String]) {
        var changes = changes
        var kept: [String] = []
        if let end = changes.first(where: { $0.field == "end_date" }), end.to != nil, !canWriteEndDay(item) {
            let group = InboxGuard.groups[1]
            kept += changes.filter { group.contains($0.field) }.map(\.field)
            changes.removeAll { group.contains($0.field) }
        }
        let result = InboxGuard.apply(record(item), guardChanges(changes))
        if !result.applied.isEmpty { write(result.record, fields: Set(result.applied), to: item, lists: lists) }
        return (result.applied, result.already, result.kept + kept)
    }

    /// Puts back only the `fields` this apply wrote, and only where the plan still holds the value it wrote.
    static func compensate(_ changes: [InboxPlanChange], fields: Set<String>, on item: ListItem, lists: [ClearList]) -> (restored: [String], kept: [String]) {
        let named = changes.filter { fields.contains($0.field) }
        guard !named.isEmpty else { return ([], []) }
        let result = InboxGuard.compensate(record(item), guardChanges(named))
        if !result.restored.isEmpty { write(result.record, fields: Set(result.restored), to: item, lists: lists) }
        return (result.restored, result.kept)
    }
}

// MARK: - The writer

@MainActor
struct InboxReconcileOutcome {
    var fingerprints: [String: String] = [:]
    var created = 0
    var already = 0
    var report = InboxReconcileReport()
}

@MainActor
enum InboxReconcileWriter {
    enum Readiness: Equatable {
        case ready
        /// The target action isn't applied on this device (yet): leave the action unclaimed.
        case waiting
        /// Nothing to change here any more: ask the person.
        case review(String)
    }

    static let plansGone = "These plans aren't on this device any more, so nothing was changed."
    static let notTheirs = "This change names records the original filing didn't make here, so nothing was changed."
    static let notPersonal = "These plans are on a trip that is shared or isn't yours alone, so they weren't changed automatically."
    static let receiptGone = "This receipt isn't on this device any more, so nothing was changed."

    // MARK: Lookups

    private static func item(_ id: UUID, in context: ModelContext) -> ListItem? {
        let found = (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id })))?.first
        return found.flatMap { $0.isDeleted ? nil : $0 }
    }

    private static func receipt(_ id: UUID, in context: ModelContext) -> Receipt? {
        let found = (try? context.fetch(FetchDescriptor<Receipt>(predicate: #Predicate { $0.id == id })))?.first
        return found.flatMap { $0.isDeleted ? nil : $0 }
    }

    private static func scale(_ currency: String) -> Double { pow(10.0, Double(CurrencyFormat.fractionDigits(for: currency))) }

    private static func minor(_ receipt: Receipt) -> Int { Int((receipt.total * scale(receipt.currency)).rounded()) }

    /// Whether plan [item] is on a personal trip of [scope]'s own: not shared, not deleted, and not another account's backup.
    /// A trip that was shared since the original filing is never changed without a person's decision (P1-L1).
    static func isPersonal(_ item: ListItem, scope: String, lists: [ClearList]) -> Bool {
        guard let list = item.list, !list.isDeleted, !list.isSharedRemotely else { return false }
        let root = lists.first { $0.id == list.treeRootID } ?? list
        return !root.isDeleted && !root.isSharedRemotely
            && (root.backupAccountScope == nil || root.backupAccountScope == AccountDataMigration.unassignedBackup || root.backupAccountScope == scope)
    }

    /// The ids the target action's own apply recorded on this device (`InboxAppliedLedger`, lower case); nil when this
    /// device never recorded it. Only these may be changed by an update, a cancellation or a refund (P1-L1).
    static func allowedIDs(_ payload: InboxReconcilePayload, defaults: UserDefaults, scope: String) -> Set<String>? {
        InboxAppliedLedger(defaults: defaults, scope: scope).recorded(for: payload.targetAction).map { Set($0.keys.map { $0.lowercased() }) }
    }

    /// [allowed] are the ids the target action made (see `allowedIDs`); a change naming any other id, or a plan on a trip
    /// that isn't personal, goes to review.
    static func readiness(_ payload: InboxReconcilePayload, targetApplied: Bool, allowed: Set<String>?, scope: String,
                          in context: ModelContext) -> Readiness {
        guard targetApplied else { return .waiting }
        guard let allowed else { return .review(notTheirs) }
        switch payload.detail {
        case .update, .cancel:
            guard payload.planIDs.allSatisfy({ allowed.contains($0.uuidString.lowercased()) }) else { return .review(notTheirs) }
            let present = payload.planIDs.compactMap { item($0, in: context) }
            guard !present.isEmpty else { return .review(plansGone) }
            let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
            return present.allSatisfy({ isPersonal($0, scope: scope, lists: lists) }) ? .ready : .review(notPersonal)
        case .refund(let refund):
            guard allowed.contains(refund.receipt.uuidString.lowercased()) else { return .review(notTheirs) }
            guard let target = receipt(refund.receipt, in: context) else { return .review(receiptGone) }
            if target.currency != refund.currency { return .review("This refund is in \(refund.currency) but the receipt is in \(target.currency), so nothing was changed.") }
            return .ready
        }
    }

    // MARK: Apply

    /// Writes the change into the context (the caller adds the marker and saves). Idempotent: a plan or line that
    /// already shows the result is counted as done.
    private static func permitted(_ id: UUID, allowed: Set<String>, scope: String, lists: [ClearList], in context: ModelContext) -> ListItem? {
        guard allowed.contains(id.uuidString.lowercased()), let found = item(id, in: context), isPersonal(found, scope: scope, lists: lists) else { return nil }
        return found
    }

    /// A plan or receipt outside [allowed] (the ids the target action made), or on a trip that isn't personal, is never
    /// touched, whatever the claimed payload says: it is counted as missing (P1-L1).
    static func write(_ payload: InboxReconcilePayload, allowed: Set<String>, scope: String, in context: ModelContext) -> InboxReconcileOutcome {
        var outcome = InboxReconcileOutcome()
        let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        switch payload.detail {
        case .update(let plans):
            for plan in plans {
                let key = plan.id.uuidString.lowercased()
                guard let target = permitted(plan.id, allowed: allowed, scope: scope, lists: lists, in: context) else { outcome.report.missing.append(key); continue }
                let result = InboxPlanRecord.apply(plan.changes, to: target, lists: lists)
                if !result.applied.isEmpty { outcome.report.applied[key] = result.applied }
                if !result.already.isEmpty { outcome.report.already[key] = result.already }
                if !result.kept.isEmpty { outcome.report.kept[key] = result.kept }
                outcome.already += result.already.isEmpty ? 0 : 1
            }
        case .cancel(let plans, _, _):
            for plan in plans {
                let key = plan.id.uuidString.lowercased()
                guard let target = permitted(plan.id, allowed: allowed, scope: scope, lists: lists, in: context) else { outcome.report.missing.append(key); continue }
                if target.crossedOutAt != nil { outcome.report.alreadyCancelled.append(key); outcome.already += 1; continue }
                // A ticked plan is done; ticking wins over crossing out, so crossing it out would show nothing.
                if target.isChecked { outcome.report.kept[key] = ["cancelled"]; continue }
                target.setCrossedOut(true, by: nil)
                target.list?.markAsUpdated()
                outcome.report.cancelled.append(key)
            }
        case .refund(let refund):
            guard allowed.contains(refund.receipt.uuidString.lowercased()), let target = receipt(refund.receipt, in: context)
            else { outcome.report.missing.append(refund.receipt.uuidString.lowercased()); break }
            let lineID = refund.line
            if (try? context.fetchCount(FetchDescriptor<ReceiptItem>(predicate: #Predicate { $0.id == lineID }))) ?? 0 > 0 {
                outcome.already = 1
                break
            }
            let amount = Double(refund.amountMinor) / scale(target.currency)
            let name = refund.refundedOn.map { "Refund on \($0)" } ?? "Refund"
            let line = ReceiptItem(name: ServerBounds.text(name, limit: ServerBounds.nameLength), quantity: 1, unitPrice: -amount, totalPrice: -amount)
            line.id = lineID
            context.insert(line)
            target.items.append(line)
            outcome.created = 1
            outcome.fingerprints[lineID.uuidString.lowercased()] = InboxFingerprint.line(line)
            if let from = refund.totalFrom, let to = refund.totalTo {
                let result = InboxGuard.apply(["total_minor": .number(minor(target))],
                                              [InboxGuard.Change(field: "total_minor", from: .number(from), to: .number(to))])
                if !result.applied.isEmpty { target.total = Double(to) / scale(target.currency); outcome.report.total = "applied" }
                else { outcome.report.total = result.already.isEmpty ? "kept" : "already" }
            }
        }
        return outcome
    }

    // MARK: Undo

    /// Compensates what `report` says the apply did, under the guards. `removed` and `kept` are record ids.
    static func compensate(_ payload: InboxReconcilePayload, report: InboxReconcileReport?, recorded: [String: String],
                           in context: ModelContext) -> InboxUndoReport {
        var result = InboxUndoReport()
        let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        switch payload.detail {
        case .update(let plans):
            for plan in plans {
                let key = plan.id.uuidString.lowercased()
                guard let target = item(plan.id, in: context) else { continue }
                // Without a report, nothing is known to have been written by this apply: leave it be.
                let fields = Set(report?.applied[key] ?? [])
                let outcome = InboxPlanRecord.compensate(plan.changes, fields: fields, on: target, lists: lists)
                if !outcome.kept.isEmpty { result.kept.append(plan.id) }
            }
        case .cancel(let plans, _, _):
            let crossed = Set(report?.cancelled ?? [])
            for plan in plans where crossed.contains(plan.id.uuidString.lowercased()) {
                guard let target = item(plan.id, in: context), target.crossedOutAt != nil else { continue }
                target.clearCrossOut()
                target.list?.markAsUpdated()
            }
        case .refund(let refund):
            let lineID = refund.line
            let key = lineID.uuidString.lowercased()
            if let line = (try? context.fetch(FetchDescriptor<ReceiptItem>(predicate: #Predicate { $0.id == lineID })))?.first {
                if let fingerprint = recorded[key], InboxFingerprint.line(line) == fingerprint { context.delete(line); result.removed.append(refund.line) }
                else { result.kept.append(refund.line) }
            }
            if report?.total == "applied", let from = refund.totalFrom, let to = refund.totalTo, let target = receipt(refund.receipt, in: context) {
                let back = InboxGuard.compensate(["total_minor": .number(minor(target))],
                                                 [InboxGuard.Change(field: "total_minor", from: .number(from), to: .number(to))])
                if !back.restored.isEmpty { target.total = Double(from) / scale(target.currency) }
                else { result.kept.append(refund.receipt) }
            }
        }
        return result
    }
}
