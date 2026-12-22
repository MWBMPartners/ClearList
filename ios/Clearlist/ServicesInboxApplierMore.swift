//
//  ServicesInboxApplierMore.swift
//  Clearlist
//
//  The Smart Inbox appliers for the remaining domains (S2-11; CONTRACT sections 8 and 17), written through the
//  modules the app already has:
//
//    • `expense.create`: a personal expense, as Add Expense saves one (`LocalBillStore.insertExpense`): a closed
//      bill with one line and only "You".
//    • `bill.draft_split`: an open personal bill, as Receipts > Split a Bill makes one from a scan
//      (`LocalBillStore.insertBill`). No list, no guests, nothing sent: it is private until the person shares it.
//    • `list.add_items`: items on the list the person picked (or the one the hint names), skipping a name already on
//      that list. With no list to go to, the row asks which one and nothing is written.
//
//  An expense and a draft split of one receipt share `new_ids.bill`: they are alternatives. Applying one dismisses
//  the other, and a device that finds that bill made by the other dismisses its own action and never acknowledges it.
//
//  The typed drafts (`budget.expense`, `place.save`, `reminder.suggest`) are not kinds here at all: `InboxApplier`
//  ignores them as `notApplicable`. Undo is by fingerprint, as for every kind.
//  Android: `core/data` (A-05 twin).
//

import Foundation
import SwiftData

// MARK: - Payloads (CONTRACT section 8)

nonisolated struct InboxExpensePayload: Equatable, Sendable {
    var billID: UUID
    var lineID: UUID
    var title: String
    var spentOn: String
    var currency: String
    var amountMinor: Int64
}

nonisolated struct InboxDraftSplitPayload: Equatable, Sendable {
    struct Line: Equatable, Sendable { var name: String; var quantity: Int64?; var totalMinor: Int64 }
    var billID: UUID
    var lineIDs: [UUID]
    var merchant: String
    var billedOn: String?
    var currency: String
    var lines: [Line]
    var serviceMinor: Int64?
    var tipMinor: Int64?
    var taxMinor: Int64?
    var discountMinor: Int64?
    var totalMinor: Int64?
}

nonisolated struct InboxItemsPayload: Equatable, Sendable {
    struct Item: Equatable, Sendable { var name: String; var quantity: Double?; var unit: String? }
    var itemIDs: [UUID]
    var items: [Item]
    var listHint: String?
}

nonisolated extension InboxPayloads {
    static let billExtraKeys = ["service_minor", "tip_minor", "tax_minor", "discount_minor", "total_minor"]
    static let maxBillMinor: Int64 = 1_000_000_000

    private static func currencyCode(_ json: InboxJSON?) -> String? {
        guard let value = json?.string, value.unicodeScalars.count == 3, value.unicodeScalars.allSatisfy({ $0.isASCII && $0.properties.isUppercase })
        else { return nil }
        return value
    }

    /// An optional amount of 0 to 1,000,000,000 minor units: absent is nil, anything else that isn't one is an error.
    private static func optionalBillMinor(_ json: InboxJSON?, _ key: String) throws -> Int64? {
        guard let json else { return nil }
        guard let value = json.int, (0...Int(maxBillMinor)).contains(value) else {
            throw InboxPayloadError(reason: "\(key) must be 0 to 1,000,000,000 minor units")
        }
        return Int64(value)
    }

    static func expense(_ payload: InboxJSON) throws -> InboxExpensePayload {
        try checkShape(.expenseCreate, payload)
        guard let ids = payload["new_ids"], let bill = uuid(ids["bill"]), let line = uuid(ids["line"]), bill != line
        else { throw InboxPayloadError(reason: "new_ids.bill and new_ids.line must be two different UUIDs") }
        guard let title = text(payload["title"], max: 200) else { throw InboxPayloadError(reason: "title is required") }
        guard let day = payload["spent_on"]?.string, isValidDay(day) else { throw InboxPayloadError(reason: "spent_on must be YYYY-MM-DD") }
        guard let currency = currencyCode(payload["currency"]) else { throw InboxPayloadError(reason: "currency must be an ISO 4217 code") }
        guard let amount = payload["amount_minor"]?.int, (1...Int(maxBillMinor)).contains(amount)
        else { throw InboxPayloadError(reason: "amount_minor must be 1 to 1,000,000,000 minor units") }
        return InboxExpensePayload(billID: bill, lineID: line, title: title, spentOn: day, currency: currency, amountMinor: Int64(amount))
    }

    static func draftSplit(_ payload: InboxJSON) throws -> InboxDraftSplitPayload {
        try checkShape(.billDraftSplit, payload)
        guard let ids = payload["new_ids"], let bill = uuid(ids["bill"]) else { throw InboxPayloadError(reason: "new_ids.bill must be a UUID") }
        guard let rows = payload["lines"]?.array, (1...200).contains(rows.count), let lineIDs = uuids(ids["lines"]),
              lineIDs.count == rows.count, !lineIDs.contains(bill)
        else { throw InboxPayloadError(reason: "new_ids.lines must be one distinct UUID per line") }
        guard let merchant = text(payload["merchant"], max: 200) else { throw InboxPayloadError(reason: "merchant is required") }
        guard let currency = currencyCode(payload["currency"]) else { throw InboxPayloadError(reason: "currency must be an ISO 4217 code") }
        var lines: [InboxDraftSplitPayload.Line] = []
        for row in rows {
            guard let name = text(row["name"], max: 200), let minor = row["total_minor"]?.int, (0...Int(maxBillMinor)).contains(minor)
            else { throw InboxPayloadError(reason: "a bill line is not valid") }
            var quantity: Int64?
            if let q = row["quantity"] {
                guard let whole = q.int, (1...999).contains(whole) else { throw InboxPayloadError(reason: "quantity must be a whole number from 1 to 999") }
                quantity = Int64(whole)
            }
            lines.append(.init(name: name, quantity: quantity, totalMinor: Int64(minor)))
        }
        return InboxDraftSplitPayload(
            billID: bill, lineIDs: lineIDs, merchant: merchant, billedOn: try optionalDay(payload["billed_on"]), currency: currency,
            lines: lines, serviceMinor: try optionalBillMinor(payload["service_minor"], "service_minor"),
            tipMinor: try optionalBillMinor(payload["tip_minor"], "tip_minor"), taxMinor: try optionalBillMinor(payload["tax_minor"], "tax_minor"),
            discountMinor: try optionalBillMinor(payload["discount_minor"], "discount_minor"),
            totalMinor: try optionalBillMinor(payload["total_minor"], "total_minor"))
    }

    static func items(_ payload: InboxJSON) throws -> InboxItemsPayload {
        try checkShape(.listAddItems, payload)
        guard let ids = payload["new_ids"], let rows = payload["items"]?.array, (1...100).contains(rows.count), let itemIDs = uuids(ids["items"]),
              itemIDs.count == rows.count else { throw InboxPayloadError(reason: "new_ids.items must be one distinct UUID per item") }
        var items: [InboxItemsPayload.Item] = []
        for row in rows {
            guard let name = text(row["name"], max: 200) else { throw InboxPayloadError(reason: "an item is not valid") }
            var quantity: Double?
            if let q = row["quantity"] {
                guard let value = q.double, value.isFinite, value > 0, value <= 9999 else {
                    throw InboxPayloadError(reason: "quantity must be more than 0 and at most 9999")
                }
                quantity = value
            }
            items.append(.init(name: name, quantity: quantity, unit: try optionalText(row["unit"], max: 20)))
        }
        return InboxItemsPayload(itemIDs: itemIDs, items: items, listHint: try optionalText(payload["list_hint"], max: 200))
    }
}

// MARK: - Fingerprints

extension InboxFingerprint {
    private static func opt(_ value: String?) -> String { value ?? "-" }

    /// A bill's editable fields, its lines, people and claims: any edit since insert changes it, so Undo keeps the bill.
    @MainActor static func bill(_ bill: Bill) -> String {
        var parts = ["bill", opt(bill.merchant), opt(bill.billDate), bill.currency, bill.source, bill.mode, bill.status,
                     String(bill.serviceMinor), bill.serviceSplit, String(bill.tipMinor), bill.tipSplit, String(bill.taxMinor), bill.taxSplit,
                     String(bill.discountMinor), bill.discountSplit, bill.receiptTotalMinor.map(String.init) ?? "-",
                     bill.payerParticipantID?.uuidString.lowercased() ?? "-"]
        for line in (bill.storedLines ?? []).sorted(by: { $0.id.uuidString < $1.id.uuidString }) {
            parts.append("L\(line.id.uuidString.lowercased())=\(line.name)|\(line.quantity)|\(line.unitPriceMinor.map(String.init) ?? "-")|\(line.totalMinor)")
        }
        for person in (bill.storedParticipants ?? []).sorted(by: { $0.id.uuidString < $1.id.uuidString }) {
            parts.append("P\(person.id.uuidString.lowercased())=\(person.isMe ? "me" : "guest")|\(opt(person.guestName))")
        }
        for claim in (bill.storedClaims ?? []).sorted(by: { $0.id.uuidString < $1.id.uuidString }) {
            parts.append("C\(claim.lineID?.uuidString.lowercased() ?? "-")|\(claim.participantID?.uuidString.lowercased() ?? "-")|\(claim.parts)|\(claim.hadNone)")
        }
        return make(parts)
    }

    @MainActor static func shoppingItem(_ item: ListItem) -> String {
        make(["item", item.name, String(item.quantity), item.unit, opt(item.notes)])
    }
}

// MARK: - Which list

/// The list the person picked for a `list.add_items` action, kept on this device against the action id (the row's
/// question). Read only when the hint alone can't decide.
nonisolated struct InboxListChoices: @unchecked Sendable {
    static let defaultsKey = "clearlist.inbox.listChoices"
    let defaults: UserDefaults

    private func load() -> [String: String] { defaults.dictionary(forKey: Self.defaultsKey) as? [String: String] ?? [:] }

    func choice(for action: UUID) -> UUID? { load()[action.uuidString.lowercased()].flatMap(UUID.init(uuidString:)) }

    func set(_ list: UUID, for action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = list.uuidString.lowercased()
        defaults.set(all, forKey: Self.defaultsKey)
    }

    func clear(_ action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = nil
        defaults.set(all, forKey: Self.defaultsKey)
    }
}

/// Where shopping items go: the picked list, else the one personal list the hint names, else nowhere yet.
@MainActor
enum InboxListMatcher {
    enum Resolution {
        case list(ClearList)
        /// No pick and no single list named: the review row asks.
        case needsAnswer
    }

    /// Personal everyday lists this account can add to (never a shared list, a trip, a template or another account's).
    static func candidates(in lists: [ClearList], scope: String) -> [ClearList] {
        let live = lists.filter { list in
            !list.isDeleted && list.isEverydayList && !list.isGroup && !list.isTemplate && !list.isSharedRemotely && !list.isItinerary
                && (list.backupAccountScope == nil || list.backupAccountScope == AccountDataMigration.unassignedBackup
                    || list.backupAccountScope == scope)
        }
        var seen: Set<UUID> = []
        return live.filter { seen.insert($0.id).inserted }
    }

    private static func named(_ hint: String?, in lists: [ClearList]) -> [ClearList] {
        guard let hint = hint.map(InboxTripMatcher.normalizedWords), !hint.isEmpty else { return [] }
        return lists.filter { InboxTripMatcher.normalizedWords($0.name) == hint }
    }

    static func resolve(_ payload: InboxItemsPayload, lists: [ClearList], scope: String, choice: UUID?) -> Resolution {
        let all = candidates(in: lists, scope: scope)
        if let choice, let picked = all.first(where: { $0.id == choice }) { return .list(picked) }
        let matches = named(payload.listHint, in: all)
        return matches.count == 1 ? .list(matches[0]) : .needsAnswer
    }

    /// The lists the question offers: the ones the hint names when several do, else every candidate, by name.
    static func options(for payload: InboxItemsPayload, lists: [ClearList], scope: String) -> [ClearList] {
        let all = candidates(in: lists, scope: scope)
        let matches = named(payload.listHint, in: all)
        return (matches.count > 1 ? matches : all).sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    /// A name with case, accents, punctuation and spacing set aside: "Crème  fraîche" is "creme fraiche".
    static func folded(_ name: String) -> String { InboxTripMatcher.normalizedWords(name) }
}

// MARK: - The appliers

extension InboxApplier {
    // MARK: Alternatives

    nonisolated static func billID(of row: InboxActionRow) -> UUID? { InboxPayloads.uuid(row.payload["new_ids"]?["bill"]) }

    static func billExists(_ id: UUID, in context: ModelContext) -> Bool {
        ((try? context.fetchCount(FetchDescriptor<Bill>(predicate: #Predicate { $0.id == id }))) ?? 0) > 0
    }

    /// A bill under this action's `new_ids.bill` that this action didn't make (its marker is checked before this):
    /// the other way to record the same payment.
    static func alternativeExists(for kind: InboxActionKind, payload: InboxJSON, in context: ModelContext) -> Bool {
        let id: UUID?
        switch kind {
        case .expenseCreate: id = (try? InboxPayloads.expense(payload))?.billID
        case .billDraftSplit: id = (try? InboxPayloads.draftSplit(payload))?.billID
        default: id = nil
        }
        return id.map { billExists($0, in: context) } ?? false
    }

    static func hasSettlements(billID id: UUID, in context: ModelContext) -> Bool {
        ((try? context.fetchCount(FetchDescriptor<BillSettlement>(predicate: #Predicate { $0.billID == id }))) ?? 0) > 0
    }

    /// Dismisses this action because its alternative was applied: nothing written, never acknowledged as applied.
    func dismissAlternative(_ id: UUID, version: Int,
                            done: (InboxApplyOutcome, InboxActionReply?) -> InboxApplyResult) async -> InboxApplyResult {
        do {
            let reply = try await api.decide(action: id, .dismiss, version: version)
            return done(.dismissedAlternative, reply)
        } catch { return done(.failed(InboxAPIError.from(thrown: error)), nil) }
    }

    /// After one way to record a payment was applied, dismisses the other (`inbox_decide` `dismiss`) where it still
    /// waits (proposed, or approved and not yet claimed).
    func dismissAlternatives(of row: InboxActionRow, among rows: [InboxActionRow]) async -> [InboxApplyResult] {
        guard let bill = Self.billID(of: row) else { return [] }
        var out: [InboxApplyResult] = []
        for other in rows where other.id != row.id && other.accountScope == row.accountScope
            && InboxActionKind(rawValue: other.kind)?.isBillAlternative == true && Self.billID(of: other) == bill
            && (other.state == "proposed" || other.state == "approved") {
            do {
                let reply = try await api.decide(action: other.id, .dismiss, version: other.version)
                out.append(InboxApplyResult(actionID: other.id, outcome: .dismissedAlternative, reply: reply))
            } catch {
                out.append(InboxApplyResult(actionID: other.id, outcome: .failed(InboxAPIError.from(thrown: error)), reply: nil))
            }
        }
        return out
    }

    // MARK: expense.create

    func writeExpense(_ payload: InboxExpensePayload, in context: ModelContext) throws -> Written {
        var written = Written()
        if Self.billExists(payload.billID, in: context) { throw WriteFailure.alternative }
        let expense = QuickExpense(name: payload.title, amountMinor: payload.amountMinor, currency: payload.currency, date: payload.spentOn,
                                   payer: .me, people: [.me], weights: nil, lineID: payload.lineID, billID: payload.billID)
        guard expense.validate().isEmpty else { throw InboxPayloadError(reason: "the expense is not valid") }
        let record: Bill
        do { record = try LocalBillStore(context: context).insertExpense(expense, listID: nil) }
        catch { throw InboxPayloadError(reason: "the expense is not valid") }
        written.created = 1
        written.fingerprints[record.id.uuidString.lowercased()] = InboxFingerprint.bill(record)
        return written
    }

    // MARK: bill.draft_split

    func writeDraftSplit(_ payload: InboxDraftSplitPayload, in context: ModelContext) throws -> Written {
        var written = Written()
        if Self.billExists(payload.billID, in: context) { throw WriteFailure.alternative }
        var draft = BillDraft(currency: payload.currency, source: .scan)
        draft.currencyFromReceipt = true
        draft.merchant = payload.merchant
        draft.billDate = payload.billedOn
        draft.lines = zip(payload.lineIDs, payload.lines).map { id, line in
            BillDraft.Line(id: id, name: line.name, quantity: line.quantity ?? 1, unitPriceMinor: nil, totalMinor: line.totalMinor)
        }
        draft.service = BillMath.Extra(amountMinor: payload.serviceMinor ?? 0, split: .proRata)
        draft.tip = BillMath.Extra(amountMinor: payload.tipMinor ?? 0, split: .proRata)
        draft.tax = BillMath.Extra(amountMinor: payload.taxMinor ?? 0, split: .proRata)
        draft.discount = BillMath.Extra(amountMinor: payload.discountMinor ?? 0, split: .proRata)
        draft.receiptTotalMinor = payload.totalMinor
        let record: Bill
        do {
            // No list and no guests: a private, open bill with only "You", under the ids the server allocated.
            record = try LocalBillStore(context: context).insertBill(
                draft: draft, listID: nil, people: [], payer: .me, mode: .onePaid, billID: payload.billID,
                meID: ExpenseForm.placeID(billID: payload.billID, person: .me))
        } catch { throw InboxPayloadError(reason: "the bill is not valid") }
        written.created = 1
        written.fingerprints[record.id.uuidString.lowercased()] = InboxFingerprint.bill(record)
        return written
    }

    // MARK: list.add_items

    func writeItems(_ payload: InboxItemsPayload, actionID: UUID, scope: String, in context: ModelContext) throws -> Written {
        var written = Written()
        let here = existingItemIDs(payload.itemIDs, in: context)
        if here.count == payload.itemIDs.count { written.duplicates = here.count; return written }
        let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        guard case .list(let target) = InboxListMatcher.resolve(payload, lists: lists, scope: scope,
                                                                choice: InboxListChoices(defaults: defaults).choice(for: actionID))
        else { throw WriteFailure.ambiguous }
        return writeItems(payload, to: target, in: context)
    }

    /// The items on `target`, skipping those already there.
    func writeItems(_ payload: InboxItemsPayload, to target: ClearList, in context: ModelContext) -> Written {
        var written = Written()
        let here = existingItemIDs(payload.itemIDs, in: context)
        var seen = Set(target.items.filter { !$0.isDeleted }.map { InboxListMatcher.folded($0.name) })
        for (index, item) in payload.items.enumerated() {
            let id = payload.itemIDs[index]
            let name = ServerBounds.text(item.name.trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.nameLength)
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let key = InboxListMatcher.folded(name)
            // Already here (a replay), or a name already on the list (case and accents aside): skipped, not acknowledged.
            guard !name.isEmpty, !here.contains(id), !seen.contains(key) else { written.duplicates += 1; continue }
            seen.insert(key)
            let unit = item.unit.map { ServerBounds.text($0.trimmingCharacters(in: .whitespacesAndNewlines), limit: 20) }
            let record = ListItem(id: id, name: name, emoji: "", quantity: item.quantity ?? 1,
                                  unit: (unit?.isEmpty ?? true) ? "each" : unit!, category: .other, sortOrder: target.nextSortOrder)
            context.insert(record)
            target.items.append(record)
            written.fingerprints[id.uuidString.lowercased()] = InboxFingerprint.shoppingItem(record)
            written.created += 1
        }
        if written.created > 0 { target.markAsUpdated() }
        return written
    }
}
