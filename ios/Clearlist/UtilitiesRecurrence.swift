//
//  UtilitiesRecurrence.swift
//  Clearlist
//
//  Quick expenses and recurring shared bills (holiday plan M8, docs/plans/designs/M8-balances.md §2.7,
//  §2.8, §6, §7): shares as parts of one unit, the dates a template's bills fall on, and the value types.
//  Pure, and the same on Android (`Recurrence.kt`).
//

import Foundation

// MARK: - Shares as parts (§2.7)

nonisolated enum QuickSplit {
    /// One unit (`BillMath.partsPerUnit = 720_720`) shared by `weights` with the largest-remainder method,
    /// the leftover parts one each to the largest remainders, ties to the lower position. The parts add up
    /// to exactly one unit, so nothing is left unclaimed. Weights of 0 or less take no part; with none
    /// above 0, every part is 0. Equal shares are weights of 1.
    static func parts(weights: [Int64]) -> [Int64] {
        let unit = Int128(BillMath.partsPerUnit)
        let counted = weights.map { Int128(max(0, $0)) }
        let whole = counted.reduce(Int128(0), +)
        guard whole > 0 else { return weights.map { _ in 0 } }
        var parts = counted.map { $0 * unit / whole }
        let remainders = counted.map { $0 * unit % whole }
        let leftover = Int(unit - parts.reduce(Int128(0), +))
        let order = counted.indices.filter { counted[$0] > 0 }
            .sorted { remainders[$0] != remainders[$1] ? remainders[$0] > remainders[$1] : $0 < $1 }
        for index in order.prefix(leftover) { parts[index] += 1 }
        return parts.map { Int64($0) }
    }
}

// MARK: - Recurrence dates (§2.8)

nonisolated enum RecurrenceDates {
    /// `RecurringInterval`'s raw values (`ModelsEnums.swift`); no case is ever added.
    static let repeatsValues = ["weekly", "biweekly", "monthly"]

    /// The `index`-th date of a template ("yyyy-MM-dd"): weekly + 7·index days, biweekly + 14·index,
    /// monthly + index months, always counted from the anchor and clamped to the month's last day (31 Jan,
    /// 28 Feb, 31 Mar), as Postgres `anchor + make_interval(months => index)` and Kotlin `plusMonths` do.
    /// Nil for a date that isn't real, an unknown `repeats` or a negative index.
    static func date(anchor: String, repeats: String, index: Int) -> String? {
        guard index >= 0, let start = day(anchor) else { return nil }
        let next: Date?
        switch repeats {
        case "weekly": next = calendar.date(byAdding: .day, value: 7 * index, to: start)
        case "biweekly": next = calendar.date(byAdding: .day, value: 14 * index, to: start)
        case "monthly": next = calendar.date(byAdding: .month, value: index, to: start)
        default: return nil
        }
        return next.flatMap(string)
    }

    /// Whether a bill dated `nextDue` is due on the device's own calendar date `today`: today ≥ nextDue.
    static func isDue(nextDue: String, today: String) -> Bool {
        guard day(nextDue) != nil, day(today) != nil else { return false }
        return today >= nextDue
    }

    /// The device's own calendar date, "yyyy-MM-dd".
    static func today(_ now: Date = Date(), calendar local: Calendar = .current) -> String {
        let parts = local.dateComponents([.year, .month, .day], from: now)
        return String(format: "%04d-%02d-%02d", parts.year ?? 1970, parts.month ?? 1, parts.day ?? 1)
    }

    /// The proleptic Gregorian calendar in UTC: a template's dates are days, not moments.
    static var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC") ?? .gmt
        return calendar
    }

    private static func day(_ text: String) -> Date? {
        guard BillDraft.validDate(text) != nil else { return nil }
        let parts = text.split(separator: "-").compactMap { Int($0) }
        return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
    }

    private static func string(_ date: Date) -> String? {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        guard let year = parts.year, let month = parts.month, let day = parts.day, year <= 9999 else { return nil }
        return String(format: "%04d-%02d-%02d", year, month, day)
    }
}

// MARK: - Quick expense (§6)

/// "I paid £40 for the taxi, split between Sam, Alex and me": a bill with one line, split equally or by
/// shares, created closed.
struct QuickExpense: Hashable, Sendable {
    nonisolated enum Problem: Hashable, Sendable {
        /// The name is empty once bounded (1–200).
        case name
        /// The amount isn't 1…1,000,000,000.
        case amount
        /// Nobody is in the split.
        case people
        /// Nobody paid.
        case payer
        /// A share isn't 1–99, or there isn't one per person.
        case shares
    }

    /// The editor's share steps (`ServerBounds.expenseMaxShares`).
    static let maxShares: Int64 = 99

    var name: String
    var amountMinor: Int64
    var currency: String
    /// The day, "yyyy-MM-dd".
    var date: String
    var payer: BillPerson?
    /// The split, in order.
    var people: [BillPerson]
    /// One weight per person (1–99), or nil to split equally.
    var weights: [Int64]?
    /// The one line's id, so the same expense always makes the same draft.
    var lineID = UUID()

    /// Each person's parts of the line, in `people`'s order (`QuickSplit.parts`).
    func parts() -> [Int64] {
        QuickSplit.parts(weights: weights ?? people.map { _ in 1 })
    }

    /// The bill as a bounded draft: source `expense`, the name as its merchant and its one line (quantity
    /// 1, total = the amount), no extras.
    func draft() -> BillDraft {
        var draft = BillDraft(currency: currency, source: .expense)
        draft.merchant = name
        draft.billDate = date
        draft.lines = [BillDraft.Line(id: lineID, name: name, quantity: 1, unitPriceMinor: nil, totalMinor: amountMinor)]
        return draft.bounded()
    }

    /// What stops it being saved, in the order of the `Problem` cases.
    func validate() -> [Problem] {
        var problems: [Problem] = []
        if ServerBounds.billText(name, limit: ServerBounds.billMerchantLength) == nil { problems.append(.name) }
        if !(1...BillMath.maxMinor).contains(amountMinor) { problems.append(.amount) }
        if people.isEmpty { problems.append(.people) }
        if payer == nil { problems.append(.payer) }
        if let weights, weights.count != people.count || weights.contains(where: { !(1...Self.maxShares).contains($0) }) {
            problems.append(.shares)
        }
        return problems
    }
}

// MARK: - Recurring templates (§7)

/// A `bill_recurrences` row as the device holds it.
nonisolated struct RecurrenceSnapshot: Hashable, Sendable, Identifiable {
    nonisolated struct Share: Hashable, Sendable {
        /// A member's lowercase user id, or nil for a guest.
        var userID: String?
        /// A guest's name, or nil for a member.
        var name: String?
        /// 1–1000 (the editor offers 1–99).
        var weight: Int64
        /// `QuickSplit.parts` of the weights; the shares' parts add up to 720,720.
        var parts: Int64
    }

    nonisolated enum Payer: Hashable, Sendable {
        case member(userID: String)
        case guest(name: String)
    }

    var id: UUID
    var listID: UUID
    var createdBy: String?
    var name: String
    var currency: String
    var amountMinor: Int64
    /// `RecurringInterval`'s raw value: weekly, biweekly or monthly.
    var repeats: String
    /// The first bill's date, "yyyy-MM-dd".
    var anchorDate: String
    var payer: Payer?
    var shares: [Share]
    var paused: Bool = false
    /// Server-owned: how many bills it has made, and the next one's date.
    var nextIndex: Int = 0
    var nextDue: String
    var lastBillID: UUID?
    var updatedAt: Date?

    /// The `index`-th bill's date.
    func date(index: Int) -> String? { RecurrenceDates.date(anchor: anchorDate, repeats: repeats, index: index) }

    /// Whether its next bill is due on the device's date `today` (never while paused).
    func isDue(today: String) -> Bool { !paused && RecurrenceDates.isDue(nextDue: nextDue, today: today) }
}
