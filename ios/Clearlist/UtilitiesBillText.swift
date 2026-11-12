//
//  UtilitiesBillText.swift
//  Clearlist
//
//  Bill text that isn't a translated string (holiday plan M7): how much of a
//  line someone had, as a fraction ("½", "1⅔", "1/7"), and the sentences the bill screens
//  show (line titles, who has what, totals, the shared summary). Pure, and the same on
//  Android (`BillText.kt`); docs/plans/designs/M7-bills.md §2.6, §5.5, §5.7.
//

import Foundation

nonisolated enum BillText {
    /// The single-character fractions, keyed by reduced numerator and denominator.
    private static let glyphs: [Int64: [Int64: String]] = [
        2: [1: "½"],
        3: [1: "⅓", 2: "⅔"],
        4: [1: "¼", 3: "¾"],
        5: [1: "⅕", 2: "⅖", 3: "⅗", 4: "⅘"],
        6: [1: "⅙", 5: "⅚"],
        8: [1: "⅛", 3: "⅜", 5: "⅝", 7: "⅞"],
    ]

    /// `parts` as units of a line: "1", "½", "1½", "1/7", else the decimal to 2 places
    /// ("0.06"), rounded half up, with `locale`'s decimal mark and ASCII digits like the whole
    /// numbers beside it. Negative parts read as 0.
    static func units(_ parts: Int64, locale: Locale = .current) -> String {
        let unit = BillMath.partsPerUnit
        let parts = max(0, parts)
        let whole = parts / unit
        let rest = parts % unit
        guard rest > 0 else { return "\(whole)" }
        let divisor = gcd(rest, unit)
        let (numerator, denominator) = (rest / divisor, unit / divisor)
        if let glyph = glyphs[denominator]?[numerator] { return (whole > 0 ? "\(whole)" : "") + glyph }
        if denominator <= 16 { return (whole > 0 ? "\(whole) " : "") + "\(numerator)/\(denominator)" }
        let hundredths = (parts * 200 + unit) / (2 * unit)
        let cents = hundredths % 100
        return "\(hundredths / 100)\(locale.decimalSeparator ?? ".")\(cents < 10 ? "0" : "")\(cents)"
    }

    private static func gcd(_ a: Int64, _ b: Int64) -> Int64 { b == 0 ? a : gcd(b, a % b) }
}


// MARK: - Names

/// Who is who on a bill (M7 §5.5, "Everyone's Totals"): a member's name is the list's `display_name` when
/// there is one, else the name the server stamped on the place; "You" for the device's user; "Former member"
/// for a deleted account; a guest by the name typed.
struct BillNames {
    /// The list's members' names, by lowercase user id.
    var members: [String: String] = [:]
    /// The signed-in user's id, lowercase.
    var myUserID: String?

    init(members: [String: String] = [:], myUserID: String? = nil) {
        self.members = Dictionary(members.map { ($0.key.lowercased(), $0.value) }, uniquingKeysWith: { first, _ in first })
        self.myUserID = myUserID?.lowercased()
    }

    func isMe(_ person: BillSnapshot.Participant) -> Bool {
        switch person.kind {
        case .me: return true
        case .member(let userID): return userID.lowercased() == myUserID
        case .guest, .former: return false
        }
    }

    func name(_ person: BillSnapshot.Participant) -> String {
        if isMe(person) { return "You" }
        switch person.kind {
        case .me: return "You"
        case .former: return "Former member"
        case .guest: return person.name?.trimmingCharacters(in: .whitespacesAndNewlines).nonEmpty ?? "Guest"
        case .member(let userID):
            if let name = members[userID.lowercased()]?.trimmingCharacters(in: .whitespacesAndNewlines).nonEmpty { return name }
            return person.name?.trimmingCharacters(in: .whitespacesAndNewlines).nonEmpty ?? "Member"
        }
    }

    func name(of id: UUID, in bill: BillSnapshot) -> String {
        bill.participant(id).map(name) ?? "Former member"
    }

    /// The people to list, the device's user first, then by position.
    func ordered(_ bill: BillSnapshot) -> [BillSnapshot.Participant] {
        bill.participants.sorted { a, b in
            if isMe(a) != isMe(b) { return isMe(a) }
            return (a.position, a.id.uuidString) < (b.position, b.id.uuidString)
        }
    }
}

private extension String {
    var nonEmpty: String? { isEmpty ? nil : self }
}

// MARK: - Sentences

extension BillText {
    private static func money(_ minor: Int64, _ currency: String, _ locale: Locale) -> String {
        MinorUnits.text(minor, code: currency, locale: locale)
    }

    /// "3 × Peroni · £5.50", "3 × Peroni" (no unit price) or "Peroni" (one).
    @MainActor static func lineTitle(_ line: BillSnapshot.Line, currency: String, locale: Locale = .current) -> String {
        guard line.quantity > 1 else { return line.name }
        if let unit = line.displayUnitPriceMinor { return "\(line.quantity) × \(line.name) · \(money(unit, currency, locale))" }
        return "\(line.quantity) × \(line.name)"
    }

    /// The parts of `line` nobody has claimed (all of it for an overclaimed line, as the maths treats it).
    static func unclaimedParts(_ bill: BillSnapshot, line: UUID) -> Int64 {
        if bill.problems.contains(.overclaimed(lineID: line)) {
            return bill.line(line).map { $0.quantity * BillMath.partsPerUnit } ?? 0
        }
        // A person who isn't on the bill has nothing, so what's available to them is what nobody has.
        return BillMath.available(for: UUID(), line: line, in: bill.input)
    }

    /// Who has what of a line, in position order: "You 2 · Sam 1".
    static func claimers(_ bill: BillSnapshot, line: UUID, names: BillNames) -> String {
        names.ordered(bill).compactMap { person -> String? in
            let parts = bill.parts(of: person.id, line: line)
            return parts > 0 ? "\(names.name(person)) \(units(parts))" : nil
        }.joined(separator: " · ")
    }

    @MainActor static func unclaimed(_ parts: Int64) -> String { "\(units(parts)) unclaimed" }

    /// VoiceOver's value for a line (M7 §5.7): "You have 1 of 3, 2 unclaimed".
    static func lineValue(_ bill: BillSnapshot, line: BillSnapshot.Line, for participant: UUID?, names: BillNames) -> String {
        let parts = participant.map { bill.parts(of: $0, line: line.id) } ?? 0
        var value: String
        if let participant, let person = bill.participant(participant), !names.isMe(person) {
            value = "\(names.name(person)) has \(units(parts)) of \(line.quantity)"
        } else {
            value = "You have \(units(parts)) of \(line.quantity)"
        }
        let rest = unclaimedParts(bill, line: line.id)
        if rest > 0 { value += ", \(units(rest)) unclaimed" }
        return value
    }

    /// "£84.00 of £118.00 claimed".
    @MainActor static func progress(_ result: BillMath.Result, currency: String, locale: Locale = .current) -> String {
        "\(money(result.claimed, currency, locale)) of \(money(result.total, currency, locale)) claimed"
    }

    @MainActor static func cashStep(_ currency: String) -> Int64 {
        BillMath.cashStep(code: currency, exponent: MinorUnits.exponent(currency))
    }

    /// "Put in £24.50" when the cash-friendly amount differs from `amount`.
    @MainActor static func cashLine(_ amount: Int64, currency: String, locale: Locale = .current) -> String? {
        BillMath.cashSuggestion(amount, step: cashStep(currency)).map { "Put in \(money($0, currency, locale))" }
    }

    /// "Your total £31.20" / "Sam's total £31.20".
    @MainActor static func totalTitle(_ amount: Int64, currency: String, name: String?, locale: Locale = .current) -> String {
        guard let name else { return "Your total \(money(amount, currency, locale))" }
        return "\(name)'s total \(money(amount, currency, locale))"
    }

    /// What someone owes the payer, or what the payer is owed, in `one_paid`; nil otherwise or when nothing is owed.
    @MainActor static func oweLine(_ bill: BillSnapshot, result: BillMath.Result, person: UUID, names: BillNames,
                                   locale: Locale = .current) -> String? {
        guard bill.mode == .onePaid, let payer = bill.payer, let share = result.shares[person] else { return nil }
        let currency = bill.currency
        if payer.id == person {
            let others = result.owed(to: payer.id)
            return others > 0 ? "Everyone else owes you \(money(others, currency, locale))" : nil
        }
        guard share.total > 0 else { return nil }
        let amount = money(share.total, currency, locale)
        if let who = bill.participant(person), names.isMe(who) { return "You owe \(names.name(payer)) \(amount)" }
        return "\(names.name(of: person, in: bill)) owes \(names.name(payer)) \(amount)"
    }

    /// The bills list's second line, after the date and total: where the device's user stands.
    @MainActor static func position(_ bill: BillSnapshot, result: BillMath.Result?, me: UUID?, names: BillNames,
                                    locale: Locale = .current) -> String? {
        guard let result else { return nil }
        let currency = bill.currency
        if bill.mode == .onePaid, let payer = bill.payer, let me, let share = result.shares[me] {
            if payer.id != me, share.total > 0 { return "You owe \(names.name(payer)) \(money(share.total, currency, locale))" }
            if payer.id == me {
                let owed = result.owed(to: me)
                if owed > 0 { return "You're owed \(money(owed, currency, locale))" }
            }
        }
        if result.unclaimed.total > 0 { return "\(money(result.unclaimed.total, currency, locale)) unclaimed" }
        return "You're even"
    }

    /// "7 Nov 2026" for a stored "yyyy-MM-dd" (the day, not a moment).
    static func dateText(_ stored: String?, locale: Locale = .current) -> String? {
        guard let stored, let date = BillDates.date(from: stored) else { return nil }
        var style = Date.FormatStyle(date: .abbreviated, time: .omitted, locale: locale, calendar: BillDates.calendar,
                                     timeZone: BillDates.calendar.timeZone)
        style.locale = locale
        return date.formatted(style)
    }

    /// The text "Share as Text" sends (M7 §5.5).
    @MainActor static func summary(_ bill: BillSnapshot, result: BillMath.Result, names: BillNames,
                                   locale: Locale = .current) -> String {
        let currency = bill.currency
        var head = bill.merchant ?? "Bill"
        if let date = dateText(bill.billDate, locale: locale) { head += " · \(date)" }
        var total = "Total \(money(result.total, currency, locale))"
        if bill.mode == .onePaid, let payer = bill.payer { total += " · paid by \(names.name(payer))" }
        var rows: [String] = []
        for person in bill.participants.sorted(by: { ($0.position, $0.id.uuidString) < ($1.position, $1.id.uuidString) }) {
            let amount = result.shares[person.id]?.total ?? 0
            var row = "\(names.name(person)) \(money(amount, currency, locale))"
            if bill.mode == .payAtTable, let cash = BillMath.cashSuggestion(amount, step: cashStep(currency)) {
                row += " (put in \(money(cash, currency, locale)))"
            }
            rows.append(row)
        }
        if result.unclaimed.total != 0 { rows.append("Unclaimed \(money(result.unclaimed.total, currency, locale))") }
        return [head, total, "", rows.joined(separator: "\n"), "", "Calculated from the receipt; check before paying."]
            .joined(separator: "\n")
    }
}

// MARK: - Dates

/// A bill's day is a calendar date with no time zone ("yyyy-MM-dd"); the editor's date picker works in the
/// device's zone, so a picked day is the same day both ways.
nonisolated enum BillDates {
    static var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .current
        return calendar
    }

    /// Noon of the stored day in the device's zone, or nil when it isn't a real day.
    static func date(from stored: String) -> Date? {
        guard BillDraft.validDate(stored) != nil else { return nil }
        let parts = stored.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2], hour: 12))
    }

    /// "yyyy-MM-dd" for `date`'s day, or nil before 1970 / when it isn't a valid bill date.
    static func string(from date: Date) -> String? {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        guard let year = parts.year, let month = parts.month, let day = parts.day else { return nil }
        return BillDraft.validDate(String(format: "%04d-%02d-%02d", year, month, day))
    }
}

// MARK: - The pick banner

extension BillText {
    /// The newest open bill the device's user is on and has claimed nothing of (M7 §5.2), unless dismissed.
    static func billToPick(in bills: [BillSnapshot], myUserID: String?, dismissed: Set<UUID>) -> BillSnapshot? {
        let me = myUserID?.lowercased()
        let wanted = bills.filter { bill in
            guard bill.isOpen, !dismissed.contains(bill.id), let mine = bill.myParticipant(userID: me) else { return false }
            return !bill.lines.isEmpty && !bill.claims.contains { $0.participantID == mine.id && $0.parts > 0 }
        }
        return wanted.max { ($0.createdAt ?? .distantPast) < ($1.createdAt ?? .distantPast) }
    }

    /// "Pick what you had at Dishoom", or "Pick what you had" with no merchant.
    static func pickText(merchant: String?) -> String {
        guard let merchant, !merchant.isEmpty else { return "Pick what you had" }
        return "Pick what you had at \(merchant)"
    }
}
