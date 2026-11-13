//
//  UtilitiesBalances.swift
//  Clearlist
//
//  Balances (holiday plan M8, docs/plans/designs/M8-balances.md §1–§2): who owes whom across a scope's
//  bills and settlements, per currency, and the fewest payments that clear it. A balance is never
//  stored: every phone derives it from the rows it already holds. Pure, and the same on Android
//  (`Balances.kt`); the shared vectors are ClearlistTests/BalanceVectors.json.
//
//  Only Foundation and CryptoKit: no SwiftUI, no SwiftData, no network.
//

import CryptoKit
import Foundation

// MARK: - Parties (§1.2)

/// A party's ASCII key. Keys order everything, on both platforms, by plain byte order
/// (`PartyKey.precedes`; Kotlin `compareTo` on the same ASCII strings).
nonisolated enum PartyKey {
    /// The device's user on personal bills and settlements.
    static let me = "me"
    /// Every former member (a deleted account), pooled.
    static let former = "f"

    /// "m:" + the lowercase user id.
    static func member(_ userID: String) -> String { "m:" + userID.lowercased() }

    /// "g:" + the lowercase hex SHA-256 of UTF-8(`guestNorm(name)`), so "Sam" and "sam" are one person.
    static func guest(_ name: String) -> String {
        let digest = SHA256.hash(data: Data(guestNorm(name).utf8))
        return "g:" + digest.map { String(format: "%02x", $0) }.joined()
    }

    /// NFC, then lowercase (Kotlin: `Normalizer.normalize(s, NFC).lowercase()`, `Locale.ROOT`), as
    /// `bill_settlements_guard` compares guests. Stored names are already trimmed and bounded.
    static func guestNorm(_ name: String) -> String { name.precomposedStringWithCanonicalMapping.lowercased() }

    /// A bill participant's key: a guest without a name (never produced) counts as a former member.
    static func of(_ participant: BillSnapshot.Participant) -> String {
        switch participant.kind {
        case .me: return me
        case let .member(userID): return member(userID)
        case .guest: return participant.name.flatMap { $0.isEmpty ? nil : guest($0) } ?? former
        case .former: return former
        }
    }

    /// A settlement party's key.
    static func of(_ party: BillSettlementSnapshot.Party) -> String {
        switch party {
        case .me: return me
        case let .member(userID): return member(userID)
        case let .guest(name): return name.isEmpty ? former : guest(name)
        case .former: return former
        }
    }

    /// The member's lowercase user id, for an "m:" key.
    static func userID(_ key: String) -> String? { key.hasPrefix("m:") ? String(key.dropFirst(2)) : nil }

    static func isGuest(_ key: String) -> Bool { key.hasPrefix("g:") }

    /// Byte order of the keys' UTF-8 (for ASCII keys, Kotlin's `compareTo`).
    static func precedes(_ first: String, _ second: String) -> Bool {
        first.utf8.lexicographicallyPrecedes(second.utf8)
    }
}

/// Who a party is, with the spelling to show.
nonisolated struct BalanceParty: Hashable, Sendable {
    nonisolated enum Kind: Hashable, Sendable {
        case me
        case member(userID: String)
        case guest
        case former
    }

    var key: String
    var kind: Kind
    /// A guest's spelling: the earliest bill in scope that names them (bills by `createdAt` ascending, nil
    /// first, then the id string; people by position, then id), else the earliest settlement's. A member's
    /// newest stamped participant name (the last in that order). Nil for "me" and former members.
    var name: String?
}

// MARK: - The ledger (§2.2)

/// "from owes to amount": one payment that clears part of a currency's nets.
nonisolated struct Transfer: Hashable, Sendable {
    var from: String
    var to: String
    /// Always > 0.
    var amount: Int64
}

/// A transfer with its currency: a row of the Balances screen (§2.4).
nonisolated struct BalanceRow: Hashable, Sendable {
    var currency: String
    var from: String
    var to: String
    var amount: Int64

    init(currency: String, from: String, to: String, amount: Int64) {
        self.currency = currency
        self.from = from
        self.to = to
        self.amount = amount
    }

    init(currency: String, _ transfer: Transfer) {
        self.init(currency: currency, from: transfer.from, to: transfer.to, amount: transfer.amount)
    }

    var transfer: Transfer { Transfer(from: from, to: to, amount: amount) }

    /// 0 = from `myKey`, 1 = to `myKey`, 2 = between others.
    func group(myKey: String) -> Int { from == myKey ? 0 : to == myKey ? 1 : 2 }
}

/// Payments their payer has sent and their recipient hasn't confirmed, for one pair and currency: "£23.40
/// sent, waiting for Sam to confirm". They don't net; the debt they'd settle stays in the transfers.
nonisolated struct PendingPayment: Hashable, Sendable {
    var currency: String
    /// Who said they've sent it.
    var from: String
    /// Who's to confirm it (always a member: a guest or a former member can't, so theirs are confirmed).
    var to: String
    /// Σ of the pending settlements' amounts.
    var amount: Int64
    /// The pending settlements, by id string.
    var settlementIDs: [UUID]
}

/// A scope's balances (§1.3–1.5). Positive nets are owed to the party.
nonisolated struct BalanceLedger: Hashable, Sendable {
    /// [currency: [key: net]], zero entries and empty currencies removed; each currency sums to 0.
    var nets: [String: [String: Int64]] = [:]
    /// `BalanceMath.simplify(nets[currency])` for each currency.
    var transfers: [String: [Transfer]] = [:]
    /// [currency: [key: amount]]: positive, former members owe that party; negative, it owes them.
    var former: [String: [String: Int64]] = [:]
    /// What nobody has claimed on counted bills, per currency (only > 0). Owed by nobody.
    var unclaimed: [String: Int64] = [:]
    /// `one_paid` bills without a payer (not counted).
    var noPayer = 0
    /// Bills `BillMath.split` refuses (not counted; impossible past the gross cap).
    var tooLarge = 0
    /// Everyone on a bill or a settlement in scope, by key.
    var parties: [String: BalanceParty] = [:]
    /// Pending settlements per (from, to, currency), by currency, then from, then to. Not in the nets.
    var pending: [PendingPayment] = []

    /// What `from` has sent `to` in `currency` that's waiting to be confirmed (0 when nothing is), so a
    /// screen doesn't offer to pay that debt a second time.
    func pendingAmount(from: String, to: String, currency: String) -> Int64 {
        pending.first { $0.from == from && $0.to == to && $0.currency == currency }?.amount ?? 0
    }

    /// `key`'s net per currency, only where it isn't 0.
    func position(of key: String) -> [String: Int64] {
        nets.compactMapValues { $0[key] }
    }

    /// Every currency's transfers, ordered by group (from me, to me, others), currency code, amount
    /// descending, then the from and to keys (§2.4).
    func rows(myKey: String) -> [BalanceRow] {
        transfers.flatMap { currency, list in list.map { BalanceRow(currency: currency, $0) } }
            .sorted { BalanceMath.rowPrecedes($0, $1, myKey: myKey) }
    }

    /// The former-member amounts that aren't 0, by currency then key.
    var formerRows: [(currency: String, key: String, amount: Int64)] {
        former.flatMap { currency, amounts in amounts.map { (currency: currency, key: $0.key, amount: $0.value) } }
            .sorted { ($0.currency, $0.key) < ($1.currency, $1.key) }
    }

    /// Nothing counted, nothing reported.
    var isEmpty: Bool {
        nets.isEmpty && former.isEmpty && unclaimed.isEmpty && noPayer == 0 && tooLarge == 0 && pending.isEmpty
    }
}

// MARK: - The maths

nonisolated enum BalanceMath {
    /// Up to this many non-zero parties in a currency, the transfers are exactly the fewest (§2.3).
    static let exactLimit = 15
    /// The largest settlement row (`bill_settlements.amount_minor`, `BillMath.maxMinor`).
    static let maxRow: Int64 = 1_000_000_000
    /// The most rows one payment chunks into (`ServerBounds.settlementMaxRows`).
    static let maxRows = 20

    // MARK: Ledger (§1.3–1.5, §2.2)

    /// The balances of `bills` and `settlements` (live ones; tombstones are already out). The result never
    /// depends on the order of either, or of the participants inside a bill.
    static func ledger(bills: [BillSnapshot], settlements: [BillSettlementSnapshot]) -> BalanceLedger {
        var ledger = BalanceLedger()
        var nets: [String: [String: Int64]] = [:]
        var former: [String: [String: Int64]] = [:]

        /// "debtor owes creditor amount" (§1.5). Wrapping sums, as Kotlin's `Long`; unreachable in practice.
        func book(debtor: String, creditor: String, _ amount: Int64, _ currency: String) {
            guard debtor != creditor, amount != 0 else { return }
            if debtor == PartyKey.former {
                former[currency, default: [:]][creditor, default: 0] &+= amount
            } else if creditor == PartyKey.former {
                former[currency, default: [:]][debtor, default: 0] &-= amount
            } else {
                nets[currency, default: [:]][creditor, default: 0] &+= amount
                nets[currency, default: [:]][debtor, default: 0] &-= amount
            }
        }

        let ordered = bills.sorted(by: billPrecedes)
        for bill in ordered {
            let people = uniquePeople(bill)
            noteParties(people, in: &ledger)
            // 1. Everyone paid their own share at the table.
            guard bill.mode == .onePaid else { continue }
            // 2. Nobody paid (or the payer isn't on the bill).
            guard let payerID = bill.payerParticipantID, let payer = people.first(where: { $0.id == payerID }) else {
                ledger.noPayer += 1
                continue
            }
            // 3. Too large to split.
            guard let result = BillMath.split(bill.input) else {
                ledger.tooLarge += 1
                continue
            }
            // 4. Everyone else owes the payer their share; a credit (an equal discount) makes the payer owe.
            let payerKey = PartyKey.of(payer)
            for person in people where person.id != payer.id {
                let share = result.shares[person.id]?.total ?? 0
                if share > 0 {
                    book(debtor: PartyKey.of(person), creditor: payerKey, share, bill.currency)
                } else if share < 0 {
                    book(debtor: payerKey, creditor: PartyKey.of(person), 0 &- share, bill.currency)
                }
            }
            // 5. Unclaimed money is owed by nobody; it's reported.
            if result.unclaimed.total > 0 { ledger.unclaimed[bill.currency, default: 0] &+= result.unclaimed.total }
        }

        // A confirmed "F paid T a" is booked as "T owes F a" (§1.4); a pending one is only reported.
        var pending: [PendingPayment] = []
        for settlement in settlements.sorted(by: settlementPrecedes) {
            noteParty(settlement.from, in: &ledger)
            noteParty(settlement.to, in: &ledger)
            let (from, to) = (PartyKey.of(settlement.from), PartyKey.of(settlement.to))
            if isPending(settlement) {
                if let index = pending.firstIndex(where: { $0.from == from && $0.to == to && $0.currency == settlement.currency }) {
                    pending[index].amount &+= settlement.amountMinor
                    pending[index].settlementIDs.append(settlement.id)
                } else {
                    pending.append(PendingPayment(currency: settlement.currency, from: from, to: to,
                                                  amount: settlement.amountMinor, settlementIDs: [settlement.id]))
                }
                continue
            }
            book(debtor: to, creditor: from, settlement.amountMinor, settlement.currency)
        }
        ledger.pending = pending.map { payment in
            var payment = payment
            payment.settlementIDs.sort { PartyKey.precedes($0.uuidString.lowercased(), $1.uuidString.lowercased()) }
            return payment
        }.sorted { first, second in
            if first.currency != second.currency { return PartyKey.precedes(first.currency, second.currency) }
            if first.from != second.from { return PartyKey.precedes(first.from, second.from) }
            return PartyKey.precedes(first.to, second.to)
        }

        ledger.nets = nets.mapValues { $0.filter { $0.value != 0 } }.filter { !$0.value.isEmpty }
        ledger.former = former.mapValues { $0.filter { $0.value != 0 } }.filter { !$0.value.isEmpty }
        ledger.transfers = ledger.nets.mapValues(simplify)
        return ledger
    }

    /// Whether a settlement waits for its recipient: pending, to a member. A guest, a former member or the
    /// device's user on a personal scope has no account to confirm with, so a payment to them is confirmed.
    static func isPending(_ settlement: BillSettlementSnapshot) -> Bool {
        settlement.status == .pending && PartyKey.userID(PartyKey.of(settlement.to)) != nil
    }

    /// Bills by `createdAt` ascending (nil first), then the lowercase id string.
    private static func billPrecedes(_ first: BillSnapshot, _ second: BillSnapshot) -> Bool {
        let (a, b) = (first.createdAt ?? .distantPast, second.createdAt ?? .distantPast)
        if a != b { return a < b }
        return PartyKey.precedes(first.id.uuidString.lowercased(), second.id.uuidString.lowercased())
    }

    private static func settlementPrecedes(_ first: BillSettlementSnapshot, _ second: BillSettlementSnapshot) -> Bool {
        let (a, b) = (first.createdAt ?? .distantPast, second.createdAt ?? .distantPast)
        if a != b { return a < b }
        return PartyKey.precedes(first.id.uuidString.lowercased(), second.id.uuidString.lowercased())
    }

    /// The bill's people by position, then id, each id once.
    private static func uniquePeople(_ bill: BillSnapshot) -> [BillSnapshot.Participant] {
        var seen: Set<UUID> = []
        return bill.participants
            .sorted { ($0.position, $0.id.uuidString.lowercased()) < ($1.position, $1.id.uuidString.lowercased()) }
            .filter { seen.insert($0.id).inserted }
    }

    /// Records the bill's people: a guest keeps the first spelling seen, a member the last stamped name.
    private static func noteParties(_ people: [BillSnapshot.Participant], in ledger: inout BalanceLedger) {
        for person in people {
            let key = PartyKey.of(person)
            switch person.kind {
            case .me: ledger.parties[key] = ledger.parties[key] ?? BalanceParty(key: key, kind: .me)
            case .former: ledger.parties[key] = ledger.parties[key] ?? BalanceParty(key: key, kind: .former)
            case let .member(userID):
                let stamped = person.name.flatMap { $0.isEmpty ? nil : $0 }
                let earlier = ledger.parties[key]?.name
                ledger.parties[key] = BalanceParty(key: key, kind: .member(userID: userID.lowercased()), name: stamped ?? earlier)
            case .guest:
                if key == PartyKey.former {
                    ledger.parties[key] = ledger.parties[key] ?? BalanceParty(key: key, kind: .former)
                } else if ledger.parties[key] == nil {
                    ledger.parties[key] = BalanceParty(key: key, kind: .guest, name: person.name)
                }
            }
        }
    }

    /// Records a settlement's party when no bill has (a settlement's guest spelling comes after any bill's).
    private static func noteParty(_ party: BillSettlementSnapshot.Party, in ledger: inout BalanceLedger) {
        let key = PartyKey.of(party)
        guard ledger.parties[key] == nil else { return }
        switch party {
        case .me: ledger.parties[key] = BalanceParty(key: key, kind: .me)
        case let .member(userID): ledger.parties[key] = BalanceParty(key: key, kind: .member(userID: userID.lowercased()))
        case let .guest(name):
            ledger.parties[key] = key == PartyKey.former ? BalanceParty(key: key, kind: .former)
                : BalanceParty(key: key, kind: .guest, name: name)
        case .former: ledger.parties[key] = BalanceParty(key: key, kind: .former)
        }
    }

    // MARK: Simplification (§2.3)

    /// The fewest transfers that clear one currency's nets (which sum to 0): exactly the fewest for up to
    /// `exactLimit` non-zero parties, the greedy match above that. Ordered by amount descending, then the
    /// from and to keys.
    static func simplify(_ nets: [String: Int64]) -> [Transfer] {
        let keys = nets.compactMap { $0.value != 0 ? $0.key : nil }.sorted(by: PartyKey.precedes)
        guard !keys.isEmpty else { return [] }
        let values = keys.map { nets[$0] ?? 0 }
        let groups = keys.count <= exactLimit ? maxZeroSumPartition(values) : [Array(keys.indices)]
        return groups.flatMap { group in greedyMatch(group.map { (keys[$0], values[$0]) }) }
            .sorted(by: transferPrecedes)
    }

    /// The greedy match alone over every non-zero party, in the order it pays (largest creditor and
    /// largest debtor first, ties by the smaller key).
    static func greedy(_ nets: [String: Int64]) -> [Transfer] {
        greedyMatch(nets.filter { $0.value != 0 }.map { ($0.key, $0.value) })
    }

    /// Amount descending, then from, then to.
    static func transferPrecedes(_ first: Transfer, _ second: Transfer) -> Bool {
        if first.amount != second.amount { return first.amount > second.amount }
        if first.from != second.from { return PartyKey.precedes(first.from, second.from) }
        return PartyKey.precedes(first.to, second.to)
    }

    /// §2.4: group (0 from me, 1 to me, 2 others), currency code, amount descending, from, to.
    static func rowPrecedes(_ first: BalanceRow, _ second: BalanceRow, myKey: String) -> Bool {
        let (g1, g2) = (first.group(myKey: myKey), second.group(myKey: myKey))
        if g1 != g2 { return g1 < g2 }
        if first.currency != second.currency { return PartyKey.precedes(first.currency, second.currency) }
        return transferPrecedes(first.transfer, second.transfer)
    }

    /// The most groups the parties (indices into `values`) split into with each group summing to 0, each
    /// group's indices in walking order. `values` are at most `exactLimit` non-zero nets.
    static func maxZeroSumPartition(_ values: [Int64]) -> [[Int]] {
        let count = values.count
        let full = (1 << count) - 1
        var sum = [Int64](repeating: 0, count: full + 1)
        for mask in stride(from: 1, through: full, by: 1) {
            let low = mask.trailingZeroBitCount
            sum[mask] = sum[mask ^ (1 << low)] &+ values[low]
        }
        // dp[mask]: the most zero-sum prefixes of the best order of adding mask's parties.
        var dp = [Int](repeating: 0, count: full + 1)
        for mask in stride(from: 1, through: full, by: 1) {
            var best = 0
            var rest = mask
            while rest != 0 {
                let index = rest.trailingZeroBitCount
                best = max(best, dp[mask ^ (1 << index)])
                rest &= rest - 1
            }
            dp[mask] = best + (sum[mask] == 0 ? 1 : 0)
        }
        // Walk back: each step removes the smallest index that keeps the best count.
        var order: [Int] = []
        var mask = full
        while mask != 0 {
            let zero = sum[mask] == 0 ? 1 : 0
            var rest = mask
            while rest != 0 {
                let index = rest.trailingZeroBitCount
                if dp[mask ^ (1 << index)] + zero == dp[mask] {
                    order.insert(index, at: 0)
                    mask ^= 1 << index
                    break
                }
                rest &= rest - 1
            }
        }
        var groups: [[Int]] = []
        var group: [Int] = []
        var running: Int64 = 0
        for index in order {
            group.append(index)
            running &+= values[index]
            if running == 0 {
                groups.append(group)
                group = []
            }
        }
        if !group.isEmpty { groups.append(group) }  // nets that don't sum to 0 (never from a ledger)
        return groups
    }

    /// Largest creditor pays from the largest debtor, ties by the smaller key, until nobody is owed.
    private static func greedyMatch(_ entries: [(String, Int64)]) -> [Transfer] {
        var amounts = Dictionary(entries, uniquingKeysWith: { first, _ in first })
        var transfers: [Transfer] = []
        while true {
            var creditor: (key: String, amount: Int64)?
            var debtor: (key: String, amount: Int64)?
            for (key, amount) in amounts {
                if amount > 0 {
                    if let best = creditor, best.amount > amount || (best.amount == amount && PartyKey.precedes(best.key, key)) {
                        continue
                    }
                    creditor = (key, amount)
                } else if amount < 0 {
                    if let best = debtor, best.amount < amount || (best.amount == amount && PartyKey.precedes(best.key, key)) {
                        continue
                    }
                    debtor = (key, amount)
                }
            }
            guard let creditor, let debtor else { return transfers }
            let amount = min(creditor.amount, -debtor.amount)
            transfers.append(Transfer(from: debtor.key, to: creditor.key, amount: amount))
            amounts[creditor.key] = creditor.amount - amount
            amounts[debtor.key] = debtor.amount + amount
        }
    }

    // MARK: Large amounts (§2.6)

    /// One payment as settlement rows of at most `maxRow`: [2,500,000,000] → [10⁹, 10⁹, 5×10⁸]. Nil when
    /// it's below 1 or would need more than `maxRows` rows ("This amount is too large to record.").
    static func chunks(_ amount: Int64) -> [Int64]? {
        guard amount >= 1, amount <= maxRow * Int64(maxRows) else { return nil }
        var rows = [Int64](repeating: maxRow, count: Int(amount / maxRow))
        if amount % maxRow > 0 { rows.append(amount % maxRow) }
        return rows
    }

    // MARK: History (§2.4)

    /// Settlements by `settledAt` descending (nil as `createdAt`), then `createdAt` descending, then the
    /// id string ascending.
    static func history(_ settlements: [BillSettlementSnapshot]) -> [BillSettlementSnapshot] {
        settlements.sorted { first, second in
            let (a, b) = (first.settledAt ?? first.createdAt ?? .distantPast, second.settledAt ?? second.createdAt ?? .distantPast)
            if a != b { return a > b }
            let (c, d) = (first.createdAt ?? .distantPast, second.createdAt ?? .distantPast)
            if c != d { return c > d }
            return PartyKey.precedes(first.id.uuidString.lowercased(), second.id.uuidString.lowercased())
        }
    }
}

// MARK: - Settle up (§2.6)

/// What the stores record: one settlement per row, sharing `groupID` (a converted or chunked payment) and,
/// for a converted one, what was paid.
nonisolated struct SettlementPlan: Hashable, Sendable {
    nonisolated struct Row: Hashable, Sendable {
        var from: BillSettlementSnapshot.Party
        var to: BillSettlementSnapshot.Party
        var amountMinor: Int64
        var currency: String
    }

    /// A converted settle-up: the amount paid in `currency`, at `fxDate`'s rates.
    nonisolated struct Paid: Hashable, Sendable {
        var minor: Int64
        var currency: String
        /// "yyyy-MM-dd".
        var fxDate: String
    }

    var rows: [Row]
    var groupID: UUID?
    var paid: Paid?
    /// Every row's status: pending while its recipient (a member who isn't the recorder) hasn't confirmed it.
    var status: BillSettlementStatus = .confirmed
}

/// "Settle Everything in <home>" between two parties (§2.6).
nonisolated struct ConvertedPlan: Hashable, Sendable {
    /// The two parties; `amounts` and `parts` are signed from `me`'s side.
    var me: String
    var other: String
    /// Per currency, in that currency: Σ me → other − Σ other → me.
    var amounts: [String: Int64]
    /// The same in the home currency, each rounded on its own.
    var parts: [String: Int64]
    /// Who pays: `me` when Σ parts > 0, else the other.
    var payer: String
    /// |Σ parts|, in `paidCurrency` (0 when the currencies cancel out).
    var paid: Int64
    var paidCurrency: String
    var fxDate: String
    /// Every transfer between the two in full, each in its own currency and direction.
    var rows: [BalanceRow]
}

nonisolated enum SettleUp {
    /// The converted plan between `me` and `other`, or nil when it isn't offered: their transfers span
    /// fewer than 2 currencies, a rate (or the home currency's) is missing, or a transfer or the net is
    /// above 10⁹.
    static func converted(me: String, other: String, transfers: [BalanceRow], home: String, table: FxTable) -> ConvertedPlan? {
        guard me != other else { return nil }
        let rows = transfers.filter { ($0.from == me && $0.to == other) || ($0.from == other && $0.to == me) }
        let currencies = Set(rows.map(\.currency))
        guard currencies.count >= 2, table.has(home), currencies.allSatisfy(table.has),
              rows.allSatisfy({ $0.amount <= BalanceMath.maxRow }) else { return nil }
        var amounts: [String: Int64] = [:]
        for row in rows { amounts[row.currency, default: 0] += row.from == me ? row.amount : -row.amount }
        var parts: [String: Int64] = [:]
        for (currency, amount) in amounts {
            guard let converted = FxMath.convert(amount, from: currency, to: home, table: table) else { return nil }
            parts[currency] = converted
        }
        let net = parts.values.reduce(Int64(0), +)
        guard net.magnitude <= UInt64(BalanceMath.maxRow) else { return nil }
        return ConvertedPlan(me: me, other: other, amounts: amounts, parts: parts, payer: net > 0 ? me : other,
                             paid: Int64(net.magnitude),
                             paidCurrency: home, fxDate: table.date, rows: rows)
    }

    /// The settlement party for a key: `m:<id>` a member, `me` the device's user, a guest by the party's
    /// spelling (the server matches it case-insensitively). Nil for former members, or a guest with no spelling.
    static func party(_ key: String, parties: [String: BalanceParty]) -> BillSettlementSnapshot.Party? {
        if key == PartyKey.me { return .me }
        if let userID = PartyKey.userID(key) { return .member(userID: userID) }
        if PartyKey.isGuest(key), let name = parties[key]?.name, !name.isEmpty { return .guest(name: name) }
        return nil
    }

    /// The status a payment to `recipient` is recorded with by `recorder` (the device user's key; nil on a
    /// personal scope): pending when the recipient is a member other than the recorder, who must confirm it;
    /// confirmed when the recipient records it, or has no account (a guest, a former member, "me").
    static func status(recipient: String, recorder: String?) -> BillSettlementStatus {
        guard let recorder, PartyKey.userID(recipient) != nil, recipient != recorder else { return .confirmed }
        return .pending
    }

    /// Settling a row "from owes to t" with `amount` (1…t; a partial payment leaves the rest owed): one
    /// settlement from → to, or chunked rows of one group above 10⁹, with `status(recipient:recorder:)`.
    /// Nil when the amount is out of range, too large to record, or a party can't be settled with.
    static func plan(_ row: BalanceRow, amount: Int64, parties: [String: BalanceParty], recorder: String? = nil,
                     groupID: UUID = UUID()) -> SettlementPlan? {
        guard amount >= 1, amount <= row.amount, let chunks = BalanceMath.chunks(amount),
              let from = party(row.from, parties: parties), let to = party(row.to, parties: parties) else { return nil }
        let rows = chunks.map { SettlementPlan.Row(from: from, to: to, amountMinor: $0, currency: row.currency) }
        return SettlementPlan(rows: rows, groupID: rows.count > 1 ? groupID : nil, paid: nil,
                              status: status(recipient: row.to, recorder: recorder))
    }

    /// A converted plan's settlements: every row in full, one group, the same paid fields on each, and one
    /// status for the group: pending whenever the other party is a member other than the recorder, whichever
    /// way the net goes (the server can't check the netting rates and stores no direction, so the recorder is
    /// never trusted as the net recipient); confirmed when the other is a guest, a former member or "me".
    static func plan(_ converted: ConvertedPlan, parties: [String: BalanceParty], recorder: String? = nil,
                     groupID: UUID = UUID()) -> SettlementPlan? {
        var rows: [SettlementPlan.Row] = []
        for row in converted.rows {
            guard let from = party(row.from, parties: parties), let to = party(row.to, parties: parties) else { return nil }
            rows.append(SettlementPlan.Row(from: from, to: to, amountMinor: row.amount, currency: row.currency))
        }
        guard !rows.isEmpty else { return nil }
        return SettlementPlan(rows: rows, groupID: groupID,
                              paid: SettlementPlan.Paid(minor: converted.paid, currency: converted.paidCurrency,
                                                        fxDate: converted.fxDate),
                              status: status(recipient: converted.other, recorder: recorder))
    }
}
