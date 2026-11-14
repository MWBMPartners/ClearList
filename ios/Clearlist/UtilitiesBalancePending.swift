//
//  UtilitiesBalancePending.swift
//  Clearlist
//
//  What the Balances screen shows of payments the two people haven't both agreed to yet (holiday plan M8,
//  docs/plans/designs/M8-balances.md §3.5, §9.3 "Waiting to Be Confirmed", §9.10): one row per payment (a
//  group's rows together), its words and actions by who the device's user is, the history of confirmed payments,
//  and the route a tapped alert takes. Pure (no SwiftUI), and the same on Android.
//

import Foundation

/// One payment under "Waiting to Be Confirmed": a pending payment (its rows together by group) or a declined one.
nonisolated struct PaymentRow: Identifiable, Hashable, Sendable {
    nonisolated enum Role: Int, Hashable, Sendable {
        /// The device's user is the one who confirms it: Confirm / I haven't received it.
        case toConfirm
        /// The device's user recorded it and waits: Cancel Payment.
        case waiting
        /// Declined: its payer or recorder is told, and can Dismiss.
        case declined
        /// Someone else's: no actions.
        case others
    }

    /// The payment's first row by id.
    var id: UUID
    /// Every row of the payment (the group's, else the one).
    var rows: [BillSettlementSnapshot]
    var role: Role
    /// A converted settle-up (the paid fields are set).
    var converted: Bool
    var text: String
    /// "Alex" (who gets told "I haven't received it") and "Sam" (who confirms it).
    var payerName: String
    var confirmerName: String
    var date: Date?

    var canConfirm: Bool { role == .toConfirm }
    var canDecline: Bool { role == .toConfirm }
    var canCancel: Bool { role == .waiting }
    var canDismiss: Bool { role == .declined }
    /// "I haven't received it", or "Not Yet" for a converted settle-up.
    var declineLabel: String { converted ? "Not Yet" : "I haven't received it" }
    /// The decline alert's title and confirming button (§9.3).
    var declineTitle: String { converted ? "Tell \(payerName) you're not settled up?" : "Tell \(payerName) you haven't received it?" }
    var declineButton: String { converted ? "Not Settled" : "I Haven't Received It" }
    /// The recipient's prompt (§9.10): its message.
    var promptMessage: String { converted ? "Confirm it if that's right." : "Confirm it once the money has arrived." }
}

nonisolated enum PaymentRows {
    /// The "Waiting to Be Confirmed" rows: the scope's live pending payments, and the declined ones the device's
    /// user paid or recorded (`declined`, already limited to 30 days and not dismissed), one per payment.
    /// Order: mine to answer first, then mine waiting, then declined, then others', each by date descending, then id.
    /// `me` is the device's lowercase user id; nil (a personal scope) has nothing to wait for.
    @MainActor static func rows(live: [BillSettlementSnapshot], declined: [BillSettlementSnapshot], me: String?,
                                names: BalanceNames, ledger: BalanceLedger, locale: Locale = .current) -> [PaymentRow] {
        guard let me = me?.lowercased() else { return [] }
        var rows: [PaymentRow] = []
        for payment in group(live.filter(BalanceMath.isPending)) {
            rows.append(row(payment, declined: false, me: me, names: names, ledger: ledger, locale: locale))
        }
        for payment in group(declined) {
            rows.append(row(payment, declined: true, me: me, names: names, ledger: ledger, locale: locale))
        }
        return rows.sorted { first, second in
            if first.role != second.role { return first.role.order < second.role.order }
            if first.date != second.date { return (first.date ?? .distantPast) > (second.date ?? .distantPast) }
            return first.id.uuidString.lowercased() < second.id.uuidString.lowercased()
        }
    }

    /// The rows by payment: a group's rows together (by id), else one each.
    static func group(_ settlements: [BillSettlementSnapshot]) -> [[BillSettlementSnapshot]] {
        var order: [UUID] = []
        var byKey: [UUID: [BillSettlementSnapshot]] = [:]
        for settlement in settlements.sorted(by: { $0.id.uuidString.lowercased() < $1.id.uuidString.lowercased() }) {
            let key = settlement.groupID ?? settlement.id
            if byKey[key] == nil { order.append(key) }
            byKey[key, default: []].append(settlement)
        }
        return order.compactMap { byKey[$0] }
    }

    /// The payment's amount: a converted group's paid total, else the rows added up.
    static func amount(_ payment: [BillSettlementSnapshot]) -> (minor: Int64, currency: String) {
        let first = payment[0]
        if let minor = first.paidMinor, let currency = first.paidCurrency { return (minor, currency) }
        var total: Int64 = 0
        for settlement in payment { total &+= settlement.amountMinor }
        return (total, first.currency)
    }

    @MainActor private static func row(_ payment: [BillSettlementSnapshot], declined: Bool, me: String, names: BalanceNames,
                                       ledger: BalanceLedger, locale: Locale) -> PaymentRow {
        let first = payment[0]
        let converted = first.paidMinor != nil
        let (minor, currency) = amount(payment)
        let amountText = MinorUnits.text(minor, code: currency, locale: locale)
        func name(_ id: String?) -> String { id.map { names.name(PartyKey.member($0), in: ledger) } ?? "Someone" }
        func partyName(_ party: BillSettlementSnapshot.Party) -> String { names.name(PartyKey.of(party), in: ledger) }
        let recorder = first.createdBy?.lowercased()
        let confirmer = first.confirmerID
        let payerID = BillSettlementSnapshot.userID(first.from)
        // The person who must answer, and the one who's told: a converted settle-up's other side is its recorder.
        let confirmerName = name(confirmer)
        let payerName = converted ? name(recorder) : partyName(first.from)
        let role: PaymentRow.Role
        let text: String
        if declined {
            role = .declined
            text = converted ? "\(confirmerName) hasn't agreed to your settle-up of \(amountText) yet"
                             : "\(confirmerName) hasn't received your \(amountText) yet"
        } else if confirmer == me {
            role = .toConfirm
            if converted {
                text = "\(name(recorder)) says you're settled up: \(amountText) in total"
            } else if recorder == payerID {
                text = "\(partyName(first.from)) says they paid you \(amountText)"
            } else {
                text = "\(name(recorder)) says \(partyName(first.from)) paid you \(amountText)"
            }
        } else if recorder == me {
            role = .waiting
            if converted {
                text = "Settled up as \(amountText), waiting for \(confirmerName) to confirm"
            } else if payerID == me {
                text = "\(amountText) sent, waiting for \(confirmerName) to confirm"
            } else {
                text = "\(partyName(first.from)) paid \(partyName(first.to)) \(amountText), waiting for \(partyName(first.to)) to confirm"
            }
        } else {
            role = .others
            text = "\(partyName(first.from)) paid \(partyName(first.to)) \(amountText), waiting to be confirmed"
        }
        return PaymentRow(id: first.id, rows: payment, role: role, converted: converted, text: text, payerName: payerName,
                          confirmerName: confirmerName, date: first.settledAt ?? first.createdAt)
    }
}

private extension PaymentRow.Role {
    /// Mine to answer, mine waiting, declined, others'.
    var order: Int {
        switch self {
        case .toConfirm: return 0
        case .waiting: return 1
        case .declined: return 2
        case .others: return 3
        }
    }
}

// MARK: - The confirmed history, and the Settle Up rows' pending line

nonisolated enum BalanceHistory {
    /// The payments that count (§2.4): live settlements that aren't waiting for their recipient, newest first.
    static func rows(_ settlements: [BillSettlementSnapshot]) -> [BillSettlementSnapshot] {
        BalanceMath.history(settlements.filter { !BalanceMath.isPending($0) })
    }

    /// Every row of the payment `settlement` is part of among `all` (its group, else itself).
    static func payment(of settlement: BillSettlementSnapshot, in all: [BillSettlementSnapshot]) -> [BillSettlementSnapshot] {
        guard let group = settlement.groupID else { return [settlement] }
        let rows = all.filter { $0.groupID == group }
        return rows.isEmpty ? [settlement] : rows.sorted { $0.id.uuidString.lowercased() < $1.id.uuidString.lowercased() }
    }
}

nonisolated enum BalanceRowState {
    /// What's left of a transfer to settle once the payment already waiting for its recipient is taken off.
    static func remaining(_ row: BalanceRow, in ledger: BalanceLedger) -> Int64 {
        max(0, row.amount - ledger.pendingAmount(from: row.from, to: row.to, currency: row.currency))
    }

    /// Whether a converted settle-up may be offered for this pair: not while a payment between them waits.
    static func pairHasPending(_ me: String, _ other: String, in ledger: BalanceLedger) -> Bool {
        ledger.pending.contains { ($0.from == me && $0.to == other) || ($0.from == other && $0.to == me) }
    }
}

extension BalanceText {
    /// "£10.00 waiting to be confirmed": a Settle Up row's second line when its payment is on its way.
    @MainActor static func rowPending(_ minor: Int64, currency: String, locale: Locale = .current) -> String {
        "\(MinorUnits.text(minor, code: currency, locale: locale)) waiting to be confirmed"
    }
}

// MARK: - A tapped alert (§9.10)

nonisolated enum SettlementAlertRoute {
    /// The payment a tapped alert's `clearlist.openSettlementID` names, among the scope's live and declined
    /// settlements: the row with that id, or any row of the group it's part of. Nil while it hasn't loaded.
    static func match(_ stored: String, in settlements: [BillSettlementSnapshot]) -> BillSettlementSnapshot? {
        guard let id = UUID(uuidString: stored.trimmingCharacters(in: .whitespacesAndNewlines)) else { return nil }
        return settlements.first { $0.id == id } ?? settlements.first { $0.groupID == id }
    }

    /// How waiting for a tapped alert's payment ended.
    enum Wait: Equatable {
        /// It loaded: open Balances focused on this payment (its group's id, else its own) and forget the key.
        case found(focus: UUID)
        /// It never loaded: forget the key.
        case gaveUp
        /// The screen went meanwhile: keep the key for the screen that comes next.
        case cancelled
    }

    /// The screen on top's wait for the payment `stored` names (`BalanceSheets`): `known` (its scope's live and declined
    /// settlements, read afresh each time) is looked at up to `attempts` times, with `pause` between (false once
    /// cancelled): 40 × 0.5 s, so 20 s while the list's payments load.
    @MainActor static func wait(for stored: String, attempts: Int = 40, known: () -> [BillSettlementSnapshot],
                                pause: () async -> Bool) async -> Wait {
        for _ in 0..<attempts {
            if let payment = match(stored, in: known()) { return .found(focus: payment.groupID ?? payment.id) }
            guard await pause() else { return .cancelled }
        }
        return .gaveUp
    }
}

/// What the recipient's prompt opens on the Balances screen now (§9.10).
enum PaymentPromptChoice: Equatable {
    /// The payment a refused record pointed at ("…waiting for you to confirm it"): open it and clear the request.
    case request(BillSettlementSnapshot, SettlementPromptRequest)
    /// That payment hasn't loaded yet: nothing now (the pull brings it).
    case waitingForRequest
    /// The payment a tapped alert named, which is mine to answer: open it even if it was asked about before.
    case focus(BillSettlementSnapshot)
    /// The first payment waiting for me that this session hasn't asked about.
    case next(BillSettlementSnapshot)
    case none

    /// In that order. `focus` is the alert's payment (a row's or a group's id) until its prompt has been considered
    /// (`focusConsidered`); `live` the scope's live settlements; `toConfirm` one row per payment waiting for me
    /// (`SharedBills.toConfirm`), oldest first; `asked` the payments asked about this session (by group, else id).
    static func choose(request: SettlementPromptRequest?, listIDs: [UUID], focus: UUID?, focusConsidered: Bool,
                       live: [BillSettlementSnapshot], canAnswer: (BillSettlementSnapshot) -> Bool,
                       toConfirm: [BillSettlementSnapshot], asked: Set<UUID>) -> PaymentPromptChoice {
        if let request, listIDs.contains(request.listID) {
            guard let settlement = live.first(where: { $0.id == request.settlementID }) else { return .waitingForRequest }
            return .request(settlement, request)
        }
        if let focus, !focusConsidered, let settlement = live.first(where: { $0.id == focus || $0.groupID == focus }),
           canAnswer(settlement) {
            return .focus(settlement)
        }
        if let next = toConfirm.first(where: { !asked.contains($0.groupID ?? $0.id) }) { return .next(next) }
        return .none
    }
}

/// The payments the recipient's prompt has already asked about this session (§9.10: once per payment).
@MainActor enum PaymentPromptMemory {
    private(set) static var asked: Set<UUID> = []

    /// The first payment of `candidates` (one row per payment, as `toConfirm` gives them) not asked about yet.
    /// Forgotten with the account (`SharedBills.resetForAccountTransition`).
    static func next(from candidates: [BillSettlementSnapshot]) -> BillSettlementSnapshot? {
        candidates.first { !asked.contains($0.groupID ?? $0.id) }
    }

    static func markAsked(_ settlement: BillSettlementSnapshot) { asked.insert(settlement.groupID ?? settlement.id) }

    static func reset() { asked = [] }
}
