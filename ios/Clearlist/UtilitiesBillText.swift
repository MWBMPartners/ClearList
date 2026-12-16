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
nonisolated struct BillNames {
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
            return a.position != b.position ? a.position < b.position : a.id.sortsBefore(b.id)
        }
    }
}

private extension String {
    nonisolated var nonEmpty: String? { isEmpty ? nil : self }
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
        BillClaimIndex(bill).unclaimedParts(line: line)
    }

    /// Who has what of a line, in position order: "You 2 · Sam 1".
    static func claimers(_ bill: BillSnapshot, line: UUID, names: BillNames) -> String {
        BillRowContext(bill, names: names).claimers(line: line)
    }

    @MainActor static func unclaimed(_ parts: Int64) -> String { "\(units(parts)) unclaimed" }

    /// VoiceOver's value for a line (M7 §5.7): "You have 1 of 3, 2 unclaimed".
    static func lineValue(_ bill: BillSnapshot, line: BillSnapshot.Line, for participant: UUID?, names: BillNames) -> String {
        BillRowContext(bill, names: names).lineValue(line: line, for: participant)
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
            guard others > 0 else { return nil }
            // "you" only when the payer is the device's user; a manager looking at Sam's card reads it about Sam.
            return names.isMe(payer) ? "Everyone else owes you \(money(others, currency, locale))"
                : "Everyone else owes \(names.name(payer)) \(money(others, currency, locale))"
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
        for person in bill.participants.sorted(by: { $0.position != $1.position ? $0.position < $1.position : $0.id.sortsBefore($1.id) }) {
            let amount = result.shares[person.id]?.total ?? 0
            var row = "\(names.name(person)) \(money(amount, currency, locale))"
            if bill.mode == .payAtTable, let cash = BillMath.cashSuggestion(amount, step: cashStep(currency)) {
                row += " (put in \(money(cash, currency, locale)))"
            }
            rows.append(row)
        }
        if result.unclaimed.total != 0 { rows.append("Unclaimed \(money(result.unclaimed.total, currency, locale))") }
        var lines = [head, total, "", rows.joined(separator: "\n")]
        if let compliance = compliance(for: bill.source) { lines += ["", compliance] }
        return lines.joined(separator: "\n")
    }

    /// The one-line caution under a bill, by where its lines came from; nil for a quick expense or a recurring bill,
    /// which have no receipt and no lines to check.
    static func compliance(for source: BillSource) -> String? {
        switch source {
        case .scan: "Calculated from the receipt; check before paying."
        case .manual: "Calculated from the lines you entered; check before paying."
        case .expense, .recurring: nil
        }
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

    /// The first day a bill can have (`bills_bill_date_range`): 1 January 1970, in the device's zone.
    static var earliest: Date {
        calendar.date(from: DateComponents(year: 1970, month: 1, day: 1)) ?? Date(timeIntervalSince1970: 0)
    }

    /// Noon of the stored day in the device's zone, or nil when it isn't a real day.
    static func date(from stored: String) -> Date? {
        guard BillDraft.validDate(stored) != nil else { return nil }
        let parts = stored.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2], hour: 12))
    }

    /// "yyyy-MM-dd" for `date`'s day, or nil before 1970 / when it isn't a valid bill date.
    static func string(from date: Date) -> String? { string(from: date, calendar: calendar) }

    /// The same, for `date`'s day in `calendar`'s zone (a grocery split's tests pin a zone).
    static func string(from date: Date, calendar: Calendar) -> String? {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        guard let year = parts.year, let month = parts.month, let day = parts.day else { return nil }
        return BillDraft.validDate(String(format: "%04d-%02d-%02d", year, month, day))
    }
}

// MARK: - The pick banner

extension BillText {
    /// The newest open bill the device's user is on and has claimed nothing of and said "I didn't have any" to
    /// nothing of (M7 §5.2, M9.10), unless dismissed.
    /// Never a quick expense or a recurring bill (M8 §6): their shares are set, so nobody picks, even when
    /// a manager reopens one.
    static func billToPick(in bills: [BillSnapshot], myUserID: String?, dismissed: Set<UUID>) -> BillSnapshot? {
        let me = myUserID?.lowercased()
        let wanted = bills.filter { bill in
            guard bill.isOpen, bill.source != .expense, bill.source != .recurring, !dismissed.contains(bill.id),
                  let mine = bill.myParticipant(userID: me) else { return false }
            // Saying "I didn't have any" to a line counts as having looked (M9.10).
            let marked = BillMath.countedHadNone(bill.input).values.contains { $0.contains(mine.id) }
            return !bill.lines.isEmpty && !marked && !bill.claims.contains { $0.participantID == mine.id && $0.parts > 0 }
        }
        return wanted.max { ($0.createdAt ?? .distantPast) < ($1.createdAt ?? .distantPast) }
    }

    /// "Pick what you had at Dishoom", or "Pick what you had" with no merchant.
    static func pickText(merchant: String?) -> String {
        guard let merchant, !merchant.isEmpty else { return "Pick what you had" }
        return "Pick what you had at \(merchant)"
    }
}

// MARK: - The claim screen's rows, from one pass over the claims

/// The bill's counted claims, indexed once: parts by (line, participant), and each line's claimed total.
/// Same rules as `BillMath.countedClaims` (parts > 0, a known line, a known person, the largest of a
/// repeated pair), so a row costs a dictionary lookup instead of a pass over every claim.
nonisolated struct BillClaimIndex {
    private var parts: [UUID: [UUID: Int64]] = [:]
    private var claimed: [UUID: Int64] = [:]
    private var capacity: [UUID: Int64] = [:]
    private var overclaimed: Set<UUID> = []

    init(_ bill: BillSnapshot) {
        let people = Set(bill.participants.map(\.id))
        var known: Set<UUID> = []
        for line in bill.lines {
            known.insert(line.id)
            if (1...BillMath.maxQuantity).contains(line.quantity) { capacity[line.id] = line.quantity * BillMath.partsPerUnit }
        }
        for claim in bill.claims where claim.parts > 0 && known.contains(claim.lineID) && people.contains(claim.participantID) {
            parts[claim.lineID, default: [:]][claim.participantID] = max(parts[claim.lineID]?[claim.participantID] ?? 0, claim.parts)
        }
        for (line, byPerson) in parts {
            claimed[line] = byPerson.values.reduce(Int64(0)) { sum, value in
                let (added, overflow) = sum.addingReportingOverflow(value)
                return overflow ? .max : added
            }
            if let capacity = capacity[line], claimed[line, default: 0] > capacity { overclaimed.insert(line) }
        }
    }

    func parts(of participant: UUID, line: UUID) -> Int64 { parts[line]?[participant] ?? 0 }

    /// What nobody has claimed of `line`: all of it when overclaimed, 0 for a line with no valid quantity.
    func unclaimedParts(line: UUID) -> Int64 {
        guard let capacity = capacity[line] else { return 0 }
        if overclaimed.contains(line) { return capacity }
        return max(0, capacity - claimed[line, default: 0])
    }
}

/// What the claim screen's rows say, worked out once per redraw: the claims index, the people in order with
/// their names, and the sentences built from them.
nonisolated struct BillRowContext {
    let bill: BillSnapshot
    let names: BillNames
    let index: BillClaimIndex
    let people: [(id: UUID, name: String, isMe: Bool)]
    /// The "I didn't have any" marks that count (M9.10), line → people.
    let marks: [UUID: Set<UUID>]

    init(_ bill: BillSnapshot, names: BillNames) {
        self.bill = bill
        self.names = names
        index = BillClaimIndex(bill)
        marks = BillMath.countedHadNone(bill.input)
        people = names.ordered(bill).map { (id: $0.id, name: names.name($0), isMe: names.isMe($0)) }
    }

    func parts(of participant: UUID, line: UUID) -> Int64 { index.parts(of: participant, line: line) }
    func unclaimedParts(line: UUID) -> Int64 { index.unclaimedParts(line: line) }

    /// "You 2 · Sam 1".
    func claimers(line: UUID) -> String {
        people.compactMap { person -> String? in
            let parts = index.parts(of: person.id, line: line)
            return parts > 0 ? "\(person.name) \(BillText.units(parts))" : nil
        }.joined(separator: " · ")
    }

    func isMarked(_ participant: UUID, line: UUID) -> Bool { marks[line]?.contains(participant) ?? false }

    /// Who said they had none of the line (counted marks), in `names.ordered` order, "You" for me.
    func hadNoneNames(line: UUID) -> [String] {
        guard let marked = marks[line] else { return [] }
        return people.filter { marked.contains($0.id) }.map(\.name)
    }

    /// Every participant said they had none of the line.
    func allHadNone(line: UUID) -> Bool {
        !people.isEmpty && people.allSatisfy { isMarked($0.id, line: line) }
    }

    /// The row's caption under the claimers: "Didn't have any: Jo, You", or "Nobody had this" (a warning)
    /// when everyone did and parts are left.
    func hadNoneCaption(line: UUID) -> (text: String, isWarning: Bool)? {
        let who = hadNoneNames(line: line)
        guard !who.isEmpty else { return nil }
        if allHadNone(line: line), index.unclaimedParts(line: line) > 0 { return (BillText.nobodyHadThis, true) }
        return ("Didn't have any: \(who.joined(separator: ", "))", false)
    }

    /// What the line's "None" control and menu entries do for `participant` (nil: the device's user, not on
    /// the bill yet), or nil when they are not offered: the bill is open, `canMark` (the store's rule and the
    /// extras gate) and the person holds no parts of it. The capsule also needs parts left, or a mark to undo.
    struct NoneState: Equatable {
        var isOn: Bool
        var showsCapsule: Bool
        /// "I Didn't Have Any" / "<name> Didn't Have Any" / "Undo Didn't Have Any".
        var label: String
    }

    func noneState(line: BillSnapshot.Line, for participant: UUID?, canMark: Bool) -> NoneState? {
        guard canMark, bill.isOpen else { return nil }
        let held = participant.map { index.parts(of: $0, line: line.id) } ?? 0
        guard held == 0 else { return nil }
        let isOn = participant.map { isMarked($0, line: line.id) } ?? false
        let person = people.first { $0.id == participant }
        return NoneState(isOn: isOn, showsCapsule: isOn || index.unclaimedParts(line: line.id) > 0,
                         label: BillText.noneLabel(isOn: isOn, name: person.flatMap { $0.isMe ? nil : $0.name }))
    }

    /// VoiceOver's value for a line: "You have 1 of 3, 2 unclaimed"; for a person who had none of it,
    /// "You didn't have any, 2 unclaimed".
    func lineValue(line: BillSnapshot.Line, for participant: UUID?) -> String {
        let parts = participant.map { index.parts(of: $0, line: line.id) } ?? 0
        var value: String
        if let participant, isMarked(participant, line: line.id) {
            let person = people.first { $0.id == participant }
            value = person.map { $0.isMe ? "You didn't have any" : "\($0.name) didn't have any" } ?? "You didn't have any"
        } else if let participant, let person = people.first(where: { $0.id == participant }), !person.isMe {
            value = "\(person.name) has \(BillText.units(parts)) of \(line.quantity)"
        } else {
            value = "You have \(BillText.units(parts)) of \(line.quantity)"
        }
        let rest = index.unclaimedParts(line: line.id)
        if rest > 0 { value += ", \(BillText.units(rest)) unclaimed" }
        return value
    }
}

// MARK: - "I didn't have any" and Split the Rest (M9.10)

extension BillText {
    nonisolated static let nobodyHadThis = "Nobody had this"

    /// The menu entry and VoiceOver action: "I Didn't Have Any", "Jo Didn't Have Any" (a manager marking a
    /// guest), or "Undo Didn't Have Any". `name` is nil for the device's user.
    nonisolated static func noneLabel(isOn: Bool, name: String?) -> String {
        if isOn { return "Undo Didn't Have Any" }
        guard let name else { return "I Didn't Have Any" }
        return "\(name) Didn't Have Any"
    }

    /// Split the Rest Evenly is offered to managers of an open bill when it would change something.
    static func offersSplitTheRest(_ bill: BillSnapshot, manages: Bool) -> Bool {
        manages && bill.isOpen && !BillMath.splitTheRestEvenly(bill.input).isEmpty
    }

    /// The alert's message: what is shared, whether people who had none are left out, and what stays unclaimed.
    @MainActor static func splitRestMessage(_ bill: BillSnapshot, result: BillMath.Result?, locale: Locale = .current) -> String {
        let input = bill.input
        let before = result ?? BillMath.split(input)
        let after = BillMath.split(input.applying(BillMath.splitTheRestEvenly(input)))
        let shared = (before?.unclaimed.total ?? 0) - (after?.unclaimed.total ?? 0)
        let marks = BillMath.countedHadNone(input)
        let index = BillClaimIndex(bill)
        // A mark counts for the message when it sits on a line the action touches or skips (parts left).
        let leavesOut = bill.lines.contains { !(marks[$0.id] ?? []).isEmpty && index.unclaimedParts(line: $0.id) > 0 }
        let amount = money(shared, bill.currency, locale)
        var text = leavesOut
            ? "The unclaimed \(amount) is shared equally, leaving out anyone who didn't have a line."
            : "The unclaimed \(amount) is shared equally by everyone on the bill."
        if let left = after?.unclaimed.total, left > 0 {
            text += " \(money(left, bill.currency, locale)) that nobody had stays unclaimed."
        }
        return text
    }
}
