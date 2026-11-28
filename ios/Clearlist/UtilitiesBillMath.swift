//
//  UtilitiesBillMath.swift
//  Clearlist
//
//  Splitting a bill (holiday plan M7): who owes what, in integer minor units,
//  from the lines, the claims on them and the extras. One pure function on
//  every tier, `BillMath.split`, the same on iOS and Android (`BillMath.kt`),
//  so a shared bill adds up to the same pennies on every phone. The rules are
//  docs/plans/designs/M7-bills.md §2, with M9's "I didn't have any" marks and
//  grocery splits' pre-filled claims
//  (docs/plans/designs/M9d-grocery-splits-optout-price.md §1.5, §2.3); the
//  shared vectors are ClearlistTests/BillVectors.json.
//
//  Only Foundation and CryptoKit: no SwiftUI, no SwiftData, no network.
//

import CryptoKit
import Foundation

// MARK: - Stored values (enums are stored as their raw strings)

/// Who pays (`bills.mode`): one person paid, or everyone pays their own share at the table.
nonisolated enum BillMode: String, CaseIterable, Sendable {
    case onePaid = "one_paid"
    case payAtTable = "pay_at_table"

    /// The stored text's mode; anything unknown reads as `.onePaid`.
    init(stored: String?) { self = stored.flatMap(Self.init(rawValue:)) ?? .onePaid }
}

/// How an extra is shared: by what each person had, or equally.
nonisolated enum BillSplit: String, CaseIterable, Sendable {
    case proRata = "pro_rata"
    case equal

    /// The stored text's split; anything unknown reads as `.proRata`.
    init(stored: String?) { self = stored.flatMap(Self.init(rawValue:)) ?? .proRata }
}

/// Whether a bill can still change.
nonisolated enum BillStatus: String, CaseIterable, Sendable {
    case open
    case closed

    /// The stored text's status. Anything unknown reads as `.closed`, which is
    /// read-only, so an old build never edits a status it doesn't know.
    init(stored: String?) { self = stored.flatMap(Self.init(rawValue:)) ?? .closed }
}

/// Where a bill came from.
nonisolated enum BillSource: String, CaseIterable, Sendable {
    case scan
    case manual
    /// A quick expense (M8 §6): one line, split equally or by shares.
    case expense
    /// Made by the server from a recurring template (M8 §7).
    case recurring

    /// The stored text's source; anything unknown reads as `.manual`.
    init(stored: String?) { self = stored.flatMap(Self.init(rawValue:)) ?? .manual }
}

// MARK: - The maths

/// The split of one bill (M7 §2). Every amount is an integer number of minor
/// units (pence, cents, yen) in the bill's one currency; never a Double.
nonisolated enum BillMath {
    /// One unit of a line, in parts: `BillMath.partsPerUnit = 720_720 = lcm(1…16)`.
    /// A unit shared by any group of up to 16 people is exact, and the largest
    /// claim, 999 × 720,720, fits a Postgres `integer`.
    static let partsPerUnit: Int64 = 720_720
    /// The largest amount, and the largest gross total, Σ lines + service + tip + tax
    /// (`ServerBounds.billMaxMinor`; M8 §2.9).
    static let maxMinor: Int64 = 1_000_000_000
    /// The largest quantity on a line (`ServerBounds.billMaxQuantity`).
    static let maxQuantity: Int64 = 999

    /// A line as the maths sees it: `totalMinor` is what's shared; `unitPriceMinor` is for display only.
    nonisolated struct Line: Hashable, Sendable {
        var id: UUID
        var position: Int
        var quantity: Int64
        var totalMinor: Int64
    }

    /// How much of one line one participant had, in parts (`quantity × partsPerUnit` is all of it).
    nonisolated struct Claim: Hashable, Sendable {
        var lineID: UUID
        var participantID: UUID
        var parts: Int64
    }

    /// One person's place on one line: the key of a claim, and of an "I didn't have any" mark (M9.10).
    nonisolated struct LinePerson: Hashable, Sendable {
        var lineID: UUID
        var participantID: UUID
    }

    /// Service, tip, tax added on top, or the discount.
    nonisolated struct Extra: Hashable, Sendable {
        var amountMinor: Int64
        var split: BillSplit

        /// Nothing added (or taken off).
        static let zero = Extra(amountMinor: 0, split: .proRata)
    }

    /// One bill's values: participants and lines that aren't deleted, in any order.
    nonisolated struct Input: Hashable, Sendable {
        var billID: UUID
        var participants: [UUID]
        var lines: [Line]
        var claims: [Claim]
        var service: Extra = .zero
        var tip: Extra = .zero
        var tax: Extra = .zero
        var discount: Extra = .zero
        /// The total printed on the receipt, for `.totalMismatch` only.
        var receiptTotalMinor: Int64? = nil
        /// "I didn't have any" marks (M9.10): Split the Rest Evenly leaves each marked person out of
        /// that line. Only marks without a claim on the pair count (`countedHadNone`); they never move money.
        var hadNone: Set<LinePerson> = []

        /// These claims written over the input's, as absolute parts per (line, participant);
        /// parts of 0 or less remove the claim. Claim actions return such claims. A claim (parts > 0)
        /// also clears the pair's mark, as the server does; removing a claim leaves a mark alone.
        func applying(_ changes: [Claim]) -> Input {
            var copy = self
            for change in changes {
                let index = copy.claims.firstIndex {
                    $0.lineID == change.lineID && $0.participantID == change.participantID
                }
                switch (index, change.parts > 0) {
                case let (index?, true): copy.claims[index].parts = change.parts
                case let (index?, false): copy.claims.remove(at: index)
                case (nil, true): copy.claims.append(change)
                case (nil, false): break
                }
                if change.parts > 0 {
                    _ = copy.hadNone.remove(LinePerson(lineID: change.lineID, participantID: change.participantID))
                }
            }
            return copy
        }
    }

    /// What's wrong with an input, in the order `problems` reports them.
    nonisolated enum Problem: Hashable, Sendable {
        /// An amount outside 0…`maxMinor`, a gross total (Σ lines + service + tip + tax) above
        /// `maxMinor`, or a quantity outside 1…`maxQuantity`. `split` returns nil; the editor won't save.
        case tooLarge
        /// The line's claims add up to more than all of it (stale local state). The maths
        /// treats the whole line as unclaimed until it's fixed.
        case overclaimed(lineID: UUID)
        /// The discount is more than the lines; the maths uses the lines' sum.
        case discountExceedsItems
        /// The receipt's printed total isn't the computed one (a warning only).
        case totalMismatch(printed: Int64, computed: Int64)
        /// Nobody is on the bill: everything stays unclaimed.
        case noParticipants
    }

    /// One bucket's amounts: a participant's, or the unclaimed bucket's.
    nonisolated struct Share: Hashable, Sendable {
        var items: Int64 = 0
        var service: Int64 = 0
        var tip: Int64 = 0
        var tax: Int64 = 0
        /// Positive: what comes off.
        var discount: Int64 = 0
        /// The bucket's amount of each line it was given more than 0 of.
        var lines: [UUID: Int64] = [:]

        /// items + service + tip + tax − discount. Negative only through an equal discount (a credit).
        var total: Int64 { items + service + tip + tax - discount }
    }

    /// A bill's split. Every participant's total plus the unclaimed total is exactly `total`.
    nonisolated struct Result: Hashable, Sendable {
        var shares: [UUID: Share]
        var unclaimed: Share
        /// The bill total: Σ lines + service + tip + tax − min(discount, Σ lines).
        var total: Int64

        var claimed: Int64 { total - unclaimed.total }
        /// The progress bar's fraction, claimed of total; 1 for a bill of 0.
        var claimedFraction: Double { total == 0 ? 1 : Double(claimed) / Double(total) }

        /// What everyone but `payer` owes them in `one_paid` (a negative share is the payer owing).
        func owed(to payer: UUID) -> Int64 {
            shares.reduce(Int64(0)) { $1.key == payer ? $0 : $0 + $1.value.total }
        }
    }

    // MARK: Validation (§2.2)

    /// Every problem with `input`, in the order of the `Problem` cases.
    static func problems(_ input: Input) -> [Problem] {
        var found: [Problem] = []
        let tooLarge = isTooLarge(input)
        if tooLarge { found.append(.tooLarge) }
        let claims = countedClaims(input)
        for line in stepOrder(input.lines) where hasValidQuantity(line) {
            if claimedParts(claims[line.id]) > capacity(of: line) { found.append(.overclaimed(lineID: line.id)) }
        }
        if input.discount.amountMinor > linesSum(input.lines) { found.append(.discountExceedsItems) }
        if !tooLarge, let printed = input.receiptTotalMinor, let computed = billTotal(input), printed != computed {
            found.append(.totalMismatch(printed: printed, computed: computed))
        }
        if input.participants.isEmpty { found.append(.noParticipants) }
        return found
    }

    /// Σ lines + service + tip + tax − min(discount, Σ lines), never below 0; nil when too large.
    static func billTotal(_ input: Input) -> Int64? {
        guard !isTooLarge(input) else { return nil }
        let items = linesSum(input.lines)
        return items + input.service.amountMinor + input.tip.amountMinor + input.tax.amountMinor
            - min(input.discount.amountMinor, items)
    }

    private static func isTooLarge(_ input: Input) -> Bool {
        let amounts = [input.service, input.tip, input.tax, input.discount].map(\.amountMinor)
            + [input.receiptTotalMinor].compactMap { $0 }
        if amounts.contains(where: { !(0...maxMinor).contains($0) }) { return true }
        var sum: Int64 = 0
        for line in input.lines {
            guard (0...maxMinor).contains(line.totalMinor), hasValidQuantity(line) else { return true }
            sum += line.totalMinor
            if sum > maxMinor { return true }
        }
        // The gross total (M8 §2.9): every share, and every one-bill debt, then fits a settlement row.
        // The discount doesn't count; each term is at most maxMinor here, so the sum can't overflow.
        return sum + input.service.amountMinor + input.tip.amountMinor + input.tax.amountMinor > maxMinor
    }

    private static func hasValidQuantity(_ line: Line) -> Bool { (1...maxQuantity).contains(line.quantity) }

    /// q × partsPerUnit; only for a quantity in 1…`maxQuantity`.
    private static func capacity(of line: Line) -> Int64 { line.quantity * partsPerUnit }

    /// Σ of the lines' totals, saturating instead of overflowing on input that's too large anyway.
    private static func linesSum(_ lines: [Line]) -> Int64 {
        lines.reduce(Int64(0)) { sum, line in
            let (added, overflow) = sum.addingReportingOverflow(line.totalMinor)
            return overflow ? (line.totalMinor > 0 ? .max : .min) : added
        }
    }

    /// The sum of one line's counted claims, saturating above any capacity.
    private static func claimedParts(_ claims: [UUID: Int64]?) -> Int64 {
        (claims ?? [:]).values.reduce(Int64(0)) { sum, parts in
            let (added, overflow) = sum.addingReportingOverflow(parts)
            return overflow ? .max : added
        }
    }

    /// The claims the maths counts, by line then participant: parts > 0, on a known line,
    /// by a known participant. A repeated pair (which the stores never produce) counts once,
    /// with its largest parts, so the order of the claims never matters.
    private static func countedClaims(_ input: Input) -> [UUID: [UUID: Int64]] {
        let lineIDs = Set(input.lines.map(\.id))
        let people = Set(input.participants)
        var counted: [UUID: [UUID: Int64]] = [:]
        for claim in input.claims
        where claim.parts > 0 && lineIDs.contains(claim.lineID) && people.contains(claim.participantID) {
            counted[claim.lineID, default: [:]][claim.participantID] =
                max(counted[claim.lineID]?[claim.participantID] ?? 0, claim.parts)
        }
        return counted
    }

    /// The "I didn't have any" marks that count (M9.10), as line → people: on a known line, by a known
    /// participant who holds no counted claim on it. A claim always wins, so a stale mark beside one is void.
    static func countedHadNone(_ input: Input) -> [UUID: Set<UUID>] {
        guard !input.hadNone.isEmpty else { return [:] }
        let lineIDs = Set(input.lines.map(\.id))
        let people = Set(input.participants)
        let claims = countedClaims(input)
        var counted: [UUID: Set<UUID>] = [:]
        for mark in input.hadNone
        where lineIDs.contains(mark.lineID) && people.contains(mark.participantID)
            && claims[mark.lineID]?[mark.participantID] == nil {
            counted[mark.lineID, default: []].insert(mark.participantID)
        }
        return counted
    }

    /// Lines in step order: position, then the id's lowercase string.
    static func stepOrder(_ lines: [Line]) -> [Line] {
        lines.sorted { $0.position != $1.position ? $0.position < $1.position : $0.id.sortsBefore($1.id) }
    }

    private static func idString(_ id: UUID) -> String { id.uuidString.lowercased() }

    // MARK: Ranks (§2.3, tie key 3)

    /// The participant's rank on this bill: the first 8 bytes of
    /// SHA-256(UTF-8("<billID>:<participantID>")), both ids lowercase, read as an unsigned
    /// big-endian integer. Lower ranks win ties; the bill id reshuffles them on every bill.
    static func rank(billID: UUID, participantID: UUID) -> UInt64 {
        let digest = SHA256.hash(data: Data("\(idString(billID)):\(idString(participantID))".utf8))
        return digest.prefix(8).reduce(UInt64(0)) { $0 << 8 | UInt64($1) }
    }

    /// `participants` in rank order on this bill (rank, then the id string).
    static func rankOrder(_ participants: [UUID], billID: UUID) -> [UUID] {
        let ranked = Set(participants).map { (id: $0, rank: rank(billID: billID, participantID: $0), key: idString($0)) }
        return ranked.sorted { ($0.rank, $0.key) < ($1.rank, $1.key) }.map(\.id)
    }

    // MARK: The split (§2.3, normative)

    private nonisolated enum Bucket: Hashable {
        case person(UUID)
        case unclaimed
    }

    private nonisolated enum StepKind {
        /// Lines, service, tip, tax: lower burden wins a tie, and a winner's burden goes up.
        case charge
        /// The discount: higher burden wins a tie, and a winner's burden goes down.
        case discount
    }

    /// The running state of one split: ranks, burdens and the buckets' amounts.
    private nonisolated struct Ledger {
        let ranks: [UUID: UInt64]
        var burden: [UUID: Int64] = [:]

        /// Shares `amount` among buckets with weights by the largest-remainder method, the
        /// leftover going one each in tie order, and updates the burdens. Weights of 0 take no part.
        mutating func allocate(_ amount: Int64, _ weights: [(Bucket, Int64)], _ kind: StepKind) -> [Bucket: Int64] {
            let taking = weights.filter { $0.1 > 0 }
            guard amount > 0, !taking.isEmpty else { return [:] }
            let whole = taking.reduce(Int64(0)) { $0 + $1.1 }
            var amounts: [Bucket: Int64] = [:]
            var remainders: [Bucket: Int64] = [:]
            var leftover = amount
            for (bucket, weight) in taking {
                // amount × weight ≤ 10⁹ × 999·720720 for lines and 10⁹ × 10⁹ for extras: below 2⁶³.
                let (floor, remainder) = (amount * weight).quotientAndRemainder(dividingBy: whole)
                amounts[bucket] = floor
                remainders[bucket] = remainder
                leftover -= floor
            }
            let order = taking.map(\.0).sorted { first, second in
                comesFirst(first, second, remainders: remainders, kind: kind)
            }
            for bucket in order.prefix(Int(leftover)) {
                amounts[bucket, default: 0] += 1
                if case let .person(id) = bucket { burden[id, default: 0] += kind == .charge ? 1 : -1 }
            }
            return amounts
        }

        /// Tie order: larger remainder; then burden (lower on charges, higher on the discount);
        /// then lower rank; then the id string. The unclaimed bucket comes after every
        /// participant at the keys after the remainder.
        private func comesFirst(_ first: Bucket, _ second: Bucket, remainders: [Bucket: Int64], kind: StepKind) -> Bool {
            let (r1, r2) = (remainders[first] ?? 0, remainders[second] ?? 0)
            if r1 != r2 { return r1 > r2 }
            switch (first, second) {
            case (.unclaimed, _): return false
            case (_, .unclaimed): return true
            case let (.person(p1), .person(p2)):
                let (b1, b2) = (burden[p1] ?? 0, burden[p2] ?? 0)
                if b1 != b2 { return kind == .charge ? b1 < b2 : b1 > b2 }
                let (k1, k2) = (ranks[p1] ?? 0, ranks[p2] ?? 0)
                if k1 != k2 { return k1 < k2 }
                return BillMath.idString(p1) < BillMath.idString(p2)
            }
        }
    }

    /// The bill's split, or nil when it's too large (`Problem.tooLarge`). Over-claimed lines
    /// count as unclaimed, and a discount above the lines comes off as the lines' sum.
    static func split(_ input: Input) -> Result? {
        guard let total = billTotal(input) else { return nil }
        let people = Array(Set(input.participants))
        var ledger = Ledger(ranks: Dictionary(uniqueKeysWithValues: people.map {
            ($0, rank(billID: input.billID, participantID: $0))
        }))
        var shares = Dictionary(uniqueKeysWithValues: people.map { ($0, Share()) })
        var unclaimed = Share()
        func update(_ bucket: Bucket, _ change: (inout Share) -> Void) {
            switch bucket {
            case let .person(id): change(&shares[id, default: Share()])
            case .unclaimed: change(&unclaimed)
            }
        }

        // 1. Lines, in step order. An over-claimed line is all unclaimed.
        let claims = countedClaims(input)
        for line in stepOrder(input.lines) {
            let whole = capacity(of: line)
            var lineClaims = claims[line.id] ?? [:]
            if claimedParts(lineClaims) > whole { lineClaims = [:] }
            let weights = lineClaims.map { (Bucket.person($0.key), $0.value) }
                + [(Bucket.unclaimed, whole - claimedParts(lineClaims))]
            for (bucket, amount) in ledger.allocate(line.totalMinor, weights, .charge) where amount > 0 {
                update(bucket) { $0.items += amount; $0.lines[line.id] = amount }
            }
        }

        // 2. Service, tip, tax; 3. the discount, at most the lines' sum.
        let itemsSum = linesSum(input.lines)
        func weights(_ split: BillSplit) -> [(Bucket, Int64)] {
            if split == .proRata && itemsSum > 0 {
                return shares.map { (Bucket.person($0.key), $0.value.items) } + [(Bucket.unclaimed, unclaimed.items)]
            }
            return people.isEmpty ? [(Bucket.unclaimed, Int64(1))] : people.map { (Bucket.person($0), Int64(1)) }
        }
        let extras: [(Extra, WritableKeyPath<Share, Int64>)] = [
            (input.service, \.service), (input.tip, \.tip), (input.tax, \.tax),
        ]
        for (extra, field) in extras where extra.amountMinor > 0 {
            for (bucket, amount) in ledger.allocate(extra.amountMinor, weights(extra.split), .charge) {
                update(bucket) { $0[keyPath: field] += amount }
            }
        }
        let discount = min(input.discount.amountMinor, itemsSum)
        if discount > 0 {
            for (bucket, amount) in ledger.allocate(discount, weights(input.discount.split), .discount) {
                update(bucket) { $0.discount += amount }
            }
        }
        return Result(shares: shares, unclaimed: unclaimed, total: total)
    }

    // MARK: Claim actions (§2.5): each returns new absolute parts

    /// The parts `participant` holds on the line (0 when none).
    static func parts(of participant: UUID, line lineID: UUID, in input: Input) -> Int64 {
        countedClaims(input)[lineID]?[participant] ?? 0
    }

    /// available(t) = q × partsPerUnit − the other participants' parts on the line, never below 0.
    static func available(for participant: UUID, line lineID: UUID, in input: Input) -> Int64 {
        guard let line = input.lines.first(where: { $0.id == lineID }), hasValidQuantity(line) else { return 0 }
        var others = countedClaims(input)[lineID] ?? [:]
        others[participant] = nil
        return max(0, capacity(of: line) - claimedParts(others))
    }

    /// A tap: up to the next whole unit while there's more available, else back to none.
    static func nextTapParts(current: Int64, available: Int64) -> Int64 {
        guard current < available else { return 0 }
        return min((current / partsPerUnit + 1) * partsPerUnit, available)
    }

    /// Claim All: everything the others haven't claimed.
    static func claimAllParts(available: Int64) -> Int64 { max(0, available) }

    /// Claim Part (½, ⅓, ¼ for `divisor` 2, 3, 4): one unit's share, at most what's available.
    static func claimPartParts(_ divisor: Int64, available: Int64) -> Int64 {
        min(partsPerUnit / max(1, divisor), max(0, available))
    }

    /// VoiceOver's increment: up to the next whole unit, never cycling back.
    static func nextWholeUnitParts(current: Int64, available: Int64) -> Int64 {
        current < available ? nextTapParts(current: current, available: available) : current
    }

    /// VoiceOver's decrement: down to the previous whole unit, or 0.
    static func previousWholeUnitParts(current: Int64) -> Int64 {
        current <= 0 ? 0 : (current - 1) / partsPerUnit * partsPerUnit
    }

    /// Share Among (managers): what the people outside `group` haven't claimed, shared evenly
    /// by the group, the leftover parts one each in rank order. Returns one claim per member of
    /// the group who's on the bill, in rank order, replacing theirs; everyone else keeps theirs.
    static func shareAmong(_ group: [UUID], line lineID: UUID, in input: Input) -> [Claim] {
        guard let line = input.lines.first(where: { $0.id == lineID }), hasValidQuantity(line) else { return [] }
        let members = rankOrder(group.filter(Set(input.participants).contains), billID: input.billID)
        guard !members.isEmpty else { return [] }
        let outside = (countedClaims(input)[lineID] ?? [:]).filter { !members.contains($0.key) }
        let pool = max(0, capacity(of: line) - claimedParts(outside))
        let count = Int64(members.count)
        return members.enumerated().map { index, member in
            Claim(lineID: lineID, participantID: member,
                  parts: pool / count + (Int64(index) < pool % count ? 1 : 0))
        }
    }

    /// Split the Rest Evenly (managers): on every line with parts left, each participant who didn't
    /// say they had none of it (`countedHadNone`) gets an even share of them, the leftover parts one
    /// each in rank order. A line every participant had none of is skipped: it stays unclaimed.
    /// Returns the claims that change, lines in step order and people in rank order. Running it
    /// again changes nothing.
    static func splitTheRestEvenly(_ input: Input) -> [Claim] {
        let people = rankOrder(input.participants, billID: input.billID)
        guard !people.isEmpty else { return [] }
        let claims = countedClaims(input)
        let marks = countedHadNone(input)
        var changes: [Claim] = []
        for line in stepOrder(input.lines) where hasValidQuantity(line) {
            let held = claims[line.id] ?? [:]
            let rest = capacity(of: line) - claimedParts(held)
            guard rest > 0 else { continue }
            let skipped = marks[line.id] ?? []
            let takers = people.filter { !skipped.contains($0) }
            guard !takers.isEmpty else { continue }
            let count = Int64(takers.count)
            for (index, person) in takers.enumerated() {
                let added = rest / count + (Int64(index) < rest % count ? 1 : 0)
                if added > 0 {
                    changes.append(Claim(lineID: line.id, participantID: person, parts: (held[person] ?? 0) + added))
                }
            }
        }
        return changes
    }

    /// A grocery split's pre-filled claims (M9.9): each line in `groups` is shared evenly by its group,
    /// as Share Among shares it. Lines in step order, people in rank order; a line or a person that isn't
    /// on the bill is left out.
    static func prefilledClaims(_ groups: [UUID: [UUID]], in input: Input) -> [Claim] {
        stepOrder(input.lines).flatMap { line in
            groups[line.id].map { shareAmong($0, line: line.id, in: input) } ?? []
        }
    }

    // MARK: Cash at the table (§2.4)

    /// The cash-friendly step for `code`: 50 for GBP, EUR and CHF; 100 for JPY, ISK and CLP;
    /// 1,000 for KRW, PYG and UGX; 10,000 for VND; otherwise one major unit, 10^`exponent`
    /// (pass `MinorUnits.exponent(code)`).
    static func cashStep(code: String, exponent: Int) -> Int64 {
        switch code.uppercased() {
        case "GBP", "EUR", "CHF": return 50
        case "JPY", "ISK", "CLP": return 100
        case "KRW", "PYG", "UGX": return 1000
        case "VND": return 10000
        default: return (0..<max(0, exponent)).reduce(Int64(1)) { value, _ in value * 10 }
        }
    }

    /// `amount` rounded up to a multiple of `step`; 0 for nothing owed or a credit.
    static func cash(_ amount: Int64, step: Int64) -> Int64 {
        amount <= 0 ? 0 : (amount + step - 1) / step * step
    }

    /// The "Put in" amount to show, or nil when there's nothing to suggest: a step of 1,
    /// nothing owed, or an amount that's already cash-friendly.
    static func cashSuggestion(_ amount: Int64, step: Int64) -> Int64? {
        let rounded = cash(amount, step: step)
        return step > 1 && amount > 0 && rounded != amount ? rounded : nil
    }

    /// "Rounded up for cash: x over the bill": Σ over the people of their cash amount minus Σ
    /// of their totals. With nothing unclaimed that's Σ cash − the bill total.
    static func cashOver(_ result: Result, step: Int64) -> Int64 {
        result.shares.values.reduce(Int64(0)) { $0 + cash($1.total, step: step) - $1.total }
    }
}

// MARK: - Amounts typed in the editor

extension MinorUnits {
    /// `text` as minor units of `code`, or nil when it isn't an amount.
    ///
    /// - The decimal mark is `locale`'s. Where that isn't ".", a "." is read as the decimal
    ///   mark too, when the locale's mark isn't in the text and "." isn't the locale's grouping
    ///   separator (plain-dot drafts, as `CurrencyFormat.parseInput` accepts).
    /// - The locale's grouping separator is accepted in the whole part, in groups of three
    ///   ("1,500"); spaces count as one where the locale groups with a space.
    /// - Only ASCII digits; no sign, symbol or exponent. Extra decimals round half up, and the
    ///   result is clamped to 0…`BillMath.maxMinor`, as the editor clamps.
    static func parse(_ text: String, code: String, locale: Locale = .current) -> Int64? {
        parseChecked(text, code: code, locale: locale)?.minor
    }

    /// `parse`, and whether the amount typed was past `BillMath.maxMinor` and so was clamped to it.
    static func parseChecked(_ text: String, code: String, locale: Locale = .current) -> (minor: Int64, clamped: Bool)? {
        let spaces: Set<Character> = [" ", "\u{00A0}", "\u{202F}"]
        let input = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let decimal = locale.decimalSeparator?.first ?? "."
        var grouping = locale.groupingSeparator.flatMap(\.first)
        if let mark = grouping, mark == decimal { grouping = nil }
        func isGrouping(_ character: Character) -> Bool {
            guard let grouping else { return false }
            return character == grouping || (spaces.contains(grouping) && spaces.contains(character))
        }
        var mark = decimal
        if decimal != ".", !input.contains(decimal), grouping != "." { mark = "." }

        let pieces = input.split(separator: mark, maxSplits: 2, omittingEmptySubsequences: false)
        guard !input.isEmpty, pieces.count <= 2 else { return nil }
        let whole = pieces[0]
        let fraction = pieces.count == 2 ? pieces[1] : ""
        let isDigit: (Character) -> Bool = { $0.isASCII && $0.isNumber }
        guard fraction.allSatisfy(isDigit) else { return nil }
        let groups = whole.split(omittingEmptySubsequences: false, whereSeparator: isGrouping)
        guard groups.allSatisfy({ $0.allSatisfy(isDigit) }) else { return nil }
        if groups.count > 1 {
            guard (1...3).contains(groups[0].count), groups.dropFirst().allSatisfy({ $0.count == 3 }) else { return nil }
        }
        let digits = groups.joined()
        guard !digits.isEmpty || !fraction.isEmpty else { return nil }

        // Whole × 10^e + the first e decimals, half up on the next; at most 10⁹.
        let places = Self.exponent(code)
        let decimals = Array(fraction)
        var minor: Int64 = 0
        for digit in Array(digits.drop(while: { $0 == "0" })) + decimals.prefix(places) {
            minor = minor * 10 + Int64(digit.wholeNumberValue ?? 0)
            if minor > BillMath.maxMinor { return (BillMath.maxMinor, true) }
        }
        for _ in decimals.count..<max(decimals.count, places) {
            minor *= 10
            if minor > BillMath.maxMinor { return (BillMath.maxMinor, true) }
        }
        if decimals.count > places, (decimals[places].wholeNumberValue ?? 0) >= 5 { minor += 1 }
        return (min(minor, BillMath.maxMinor), minor > BillMath.maxMinor)
    }
}

// MARK: - Bills as values (every tier)

/// One bill as both stores and every screen see it (M7 §1.1): a personal bill's SwiftData records
/// (`Bill.snapshot()`), or a shared bill's server rows (`SharedBills`). Lines are in step order and
/// participants in position order; only claims with parts > 0 are kept, and a pair with no parts whose
/// person said they had none is a mark in `hadNone` (M9.10).
nonisolated struct BillSnapshot: Hashable, Sendable, Identifiable {
    nonisolated struct Line: Hashable, Sendable, Identifiable {
        var id: UUID
        var name: String
        var quantity: Int64
        /// For display only; the maths shares `totalMinor`.
        var unitPriceMinor: Int64?
        var totalMinor: Int64
        var position: Int

        var mathLine: BillMath.Line { BillMath.Line(id: id, position: position, quantity: quantity, totalMinor: totalMinor) }
        /// The price of one: `unitPriceMinor`, else the total ÷ the quantity when it divides exactly.
        var displayUnitPriceMinor: Int64? {
            if let unitPriceMinor { return unitPriceMinor }
            return quantity > 0 && totalMinor % quantity == 0 ? totalMinor / quantity : nil
        }
    }

    nonisolated struct Participant: Hashable, Sendable, Identifiable {
        nonisolated enum Kind: Hashable, Sendable {
            /// The device's user, on a personal bill ("You").
            case me
            /// A member of the list (a lowercase user id); `name` is stamped from their profile by the server.
            case member(userID: String)
            /// Known only by the name whoever added them typed.
            case guest
            /// An account that was deleted: the place and its claims stay, unnamed ("Former member").
            case former
        }
        var id: UUID
        var kind: Kind
        /// A guest's name, or a member's profile name (prefer the list's member name when there is one).
        var name: String?
        var position: Int

        var userID: String? { if case let .member(userID) = kind { userID } else { nil } }
        var isGuest: Bool { kind == .guest }
    }

    var id: UUID
    /// The list it's on (shared) or was started from (personal); nil from Receipts ▸ Split a Bill.
    var listID: UUID?
    /// The creating member's lowercase user id (shared bills only).
    var createdBy: String?
    var source: BillSource = .manual
    /// The grocery receipt this bill splits (M9.9; shared bills only): set on insert, never changed.
    var receiptID: UUID? = nil
    var mode: BillMode = .onePaid
    var payerParticipantID: UUID?
    var currency: String = "GBP"
    var merchant: String?
    /// The day of the meal, "yyyy-MM-dd".
    var billDate: String?
    var service: BillMath.Extra = .zero
    var tip: BillMath.Extra = .zero
    var tax: BillMath.Extra = .zero
    var discount: BillMath.Extra = .zero
    var receiptTotalMinor: Int64?
    /// An unknown stored status reads as `.closed`: read-only.
    var status: BillStatus = .open
    var closedAt: Date?
    /// Who closed it (shared bills only).
    var closedBy: String?
    /// When `list-notify` announced it (shared bills only; set by the server).
    var notifiedAt: Date?
    var createdAt: Date?
    var updatedAt: Date?
    var lines: [Line] = []
    var participants: [Participant] = []
    var claims: [BillMath.Claim] = []
    /// "I didn't have any" marks (M9.10): (line, participant) pairs with no parts.
    var hadNone: Set<BillMath.LinePerson> = []

    var isOpen: Bool { status == .open }

    /// The maths' view of the bill.
    var input: BillMath.Input {
        BillMath.Input(billID: id, participants: participants.map(\.id), lines: lines.map(\.mathLine), claims: claims,
                       service: service, tip: tip, tax: tax, discount: discount, receiptTotalMinor: receiptTotalMinor,
                       hadNone: hadNone)
    }
    var problems: [BillMath.Problem] { BillMath.problems(input) }
    /// The split; nil when the bill is too large.
    var result: BillMath.Result? { BillMath.split(input) }

    func line(_ id: UUID) -> Line? { lines.first { $0.id == id } }
    func participant(_ id: UUID) -> Participant? { participants.first { $0.id == id } }
    var payer: Participant? { payerParticipantID.flatMap(participant) }

    /// The device user's place: `.me` on a personal bill, else the member with `userID` (lowercase compare).
    func myParticipant(userID: String?) -> Participant? {
        if let me = participants.first(where: { $0.kind == .me }) { return me }
        guard let userID = userID?.lowercased() else { return nil }
        return participants.first { $0.userID == userID }
    }

    /// The parts `participant` holds on `line` (0 when none).
    func parts(of participant: UUID, line: UUID) -> Int64 { BillMath.parts(of: participant, line: line, in: input) }
    /// What `participant` could hold on `line`: all of it minus the others' parts.
    func available(for participant: UUID, line: UUID) -> Int64 { BillMath.available(for: participant, line: line, in: input) }

    /// Lines in step order (`BillMath.stepOrder`): position, then the id's lowercase string.
    static func sortedLines(_ lines: [Line]) -> [Line] {
        lines.sorted { $0.position != $1.position ? $0.position < $1.position : $0.id.sortsBefore($1.id) }
    }
}

extension UUID {
    /// Whether this id sorts before `other` as their `uuidString`s do, upper or lower case alike (a hex digit sorts the
    /// same way in either, the digits before the letters, and the dashes fall in the same places), without building
    /// either string: their 16 bytes in order, the first most significant. The bills' sorts break their ties with it.
    nonisolated func sortsBefore(_ other: UUID) -> Bool {
        withUnsafeBytes(of: uuid) { mine in withUnsafeBytes(of: other.uuid) { theirs in mine.lexicographicallyPrecedes(theirs) } }
    }
}

/// A settlement: who paid whom (M7 §1.1; M8 builds balances and the UI on it). A party is a member, a
/// guest by name, the device's user on a personal settlement, or nobody: a former member.
nonisolated struct BillSettlementSnapshot: Hashable, Sendable, Identifiable {
    nonisolated enum Party: Hashable, Sendable {
        case me
        case member(userID: String)
        case guest(name: String)
        case former
    }
    var id: UUID
    var listID: UUID?
    var billID: UUID?
    var from: Party
    var to: Party
    var amountMinor: Int64
    var currency: String
    var settledAt: Date?
    var createdBy: String?
    var createdAt: Date?
    /// The rows of one converted settle-up, or of one payment past 10⁹, share a group (M8 §2.6).
    var groupID: UUID? = nil
    /// A converted settle-up: what was paid, in which currency, at which day's rates ("yyyy-MM-dd").
    /// All three or none, and only with a group.
    var paidMinor: Int64? = nil
    var paidCurrency: String? = nil
    var fxDate: String? = nil
    /// Pending until its recipient confirms it (M8, the owner's settlement status); M7 rows have none
    /// and read as confirmed. Balances net only confirmed settlements.
    var status: BillSettlementStatus = .confirmed
    /// Server-stamped (M8 §3.5): when and by whom it was confirmed (nil while pending, and on M7 rows).
    var confirmedAt: Date? = nil
    var confirmedBy: String? = nil
    /// Set with its tombstone when the one who confirms it said "I haven't received it"; final.
    var declinedAt: Date? = nil
    /// list-notify's marks: its pending alert, and its answer's.
    var notifiedAt: Date? = nil
    var answerNotifiedAt: Date? = nil

    /// The account that confirms it, as `clearlist_settlement_authority` decides: its recipient; for a
    /// converted settle-up (paid fields set) the person who didn't record it, whichever way its rows go.
    /// Nil when that side is a guest or a former member (nobody to ask: it counted at once).
    var confirmerID: String? {
        let fromID = Self.userID(from), toID = Self.userID(to)
        return paidMinor == nil || fromID == createdBy?.lowercased() ? toID : fromID
    }

    /// A party's lowercase account id (members only).
    static func userID(_ party: Party) -> String? {
        if case let .member(userID) = party { return userID.lowercased() }
        return nil
    }
}

/// A settlement's status (`bill_settlements.status`): the payer said "I've sent it" and the recipient hasn't
/// confirmed yet, or it's confirmed (the recipient confirmed or recorded it, or has no account to confirm with:
/// a guest or a former member).
nonisolated enum BillSettlementStatus: String, CaseIterable, Sendable {
    case pending
    case confirmed

    /// The stored text's status: none (an M7 row) reads as `.confirmed`; a value this build doesn't know reads
    /// as `.pending`, so it never nets a payment nobody confirmed.
    init(stored: String?) {
        guard let stored else { self = .confirmed; return }
        self = Self(rawValue: stored) ?? .pending
    }
}

/// A bill before it's saved: what a scan read, or what was typed (M7 §5.3, §5.4). `bounded()` makes it
/// what the server accepts; both stores save only bounded drafts.
nonisolated struct BillDraft: Hashable, Sendable {
    nonisolated struct Line: Hashable, Sendable, Identifiable {
        var id: UUID = UUID()
        var name: String = ""
        var quantity: Int64 = 1
        var unitPriceMinor: Int64? = nil
        var totalMinor: Int64 = 0
        /// Who it's pre-claimed for (a grocery split, M9.9), shared evenly; empty: unclaimed.
        var claimants: [BillPerson] = []
    }

    var source: BillSource = .manual
    /// The grocery receipt this draft splits (M9.9): a list has one live bill per receipt.
    var receiptID: UUID? = nil
    var currency: String
    /// False when the currency is a guess (the device's setting): the editor asks to check it.
    var currencyFromReceipt: Bool = false
    var merchant: String? = nil
    /// "yyyy-MM-dd".
    var billDate: String? = nil
    var lines: [Line] = []
    var service: BillMath.Extra = .zero
    var tip: BillMath.Extra = .zero
    var tax: BillMath.Extra = .zero
    var discount: BillMath.Extra = .zero
    /// VAT already in the prices, for information ("VAT of £16.40 is already in the prices.").
    var taxIncludedMinor: Int64? = nil
    /// The total printed on the receipt, for `.totalMismatch`.
    var receiptTotalMinor: Int64? = nil

    init(currency: String = "GBP", source: BillSource = .manual) {
        self.currency = currency
        self.source = source
    }

    /// Within the server's bounds (M7 §1.7, `ServerBounds`): text trimmed and cut, empty names and
    /// merchants dropped, quantities 1…999, amounts 0…1,000,000,000, at most 300 lines, a valid
    /// currency (else GBP) and a real date (else none). The receipt and each kept line's claimants stay;
    /// a dropped line takes its claimants with it.
    func bounded() -> BillDraft {
        var copy = self
        copy.currency = BillDraft.validCurrency(currency) ?? "GBP"
        copy.merchant = ServerBounds.billText(merchant, limit: ServerBounds.billMerchantLength)
        copy.billDate = BillDraft.validDate(billDate)
        copy.lines = lines.compactMap { line in
            guard let name = ServerBounds.billText(line.name, limit: ServerBounds.billLineNameLength) else { return nil }
            return Line(id: line.id, name: name, quantity: ServerBounds.billQuantity(line.quantity),
                        unitPriceMinor: line.unitPriceMinor.map(ServerBounds.billAmount),
                        totalMinor: ServerBounds.billAmount(line.totalMinor), claimants: line.claimants)
        }
        if copy.lines.count > ServerBounds.billMaxLines { copy.lines = Array(copy.lines.prefix(ServerBounds.billMaxLines)) }
        for path in [\BillDraft.service, \.tip, \.tax, \.discount] {
            copy[keyPath: path].amountMinor = ServerBounds.billAmount(copy[keyPath: path].amountMinor)
        }
        copy.taxIncludedMinor = taxIncludedMinor.map(ServerBounds.billAmount)
        copy.receiptTotalMinor = receiptTotalMinor.map(ServerBounds.billAmount)
        return copy
    }

    /// `code` uppercased when it's three letters A-Z, else nil.
    static func validCurrency(_ code: String?) -> String? {
        guard let code = code?.trimmingCharacters(in: .whitespaces).uppercased(), code.count == 3,
              code.unicodeScalars.allSatisfy({ ("A"..."Z").contains($0) }) else { return nil }
        return code
    }

    /// `text` when it's a real calendar date written "yyyy-MM-dd" in 1970…9999 (`bills_bill_date_range`), else nil.
    static func validDate(_ text: String?) -> String? {
        guard let text, text.count == 10 else { return nil }
        let parts = text.split(separator: "-", omittingEmptySubsequences: false)
        guard parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              parts.allSatisfy({ $0.allSatisfy { $0.isASCII && $0.isNumber } }),
              let year = Int(parts[0]), year >= 1970, let month = Int(parts[1]), let day = Int(parts[2]) else { return nil }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        let components = DateComponents(year: year, month: month, day: day)
        guard components.isValidDate(in: calendar) else { return nil }
        return text
    }
}
