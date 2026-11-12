//
//  UtilitiesBillEditorForm.swift
//  Clearlist
//
//  What the bill editor holds while it is open (holiday plan M7, docs/plans/designs/M7-bills.md §5.4): the
//  amounts as the text typed, the people as toggles. Pure, so the editor's rules (which amounts parse, the
//  totals under the lines, who is on the bill and who paid) are tested without a screen. `draft(locale:)`
//  turns it back into the `BillDraft` the stores save.
//

import Foundation

/// Amounts as editable text: the digits and the locale's decimal mark, no grouping.
enum BillAmountText {
    /// `minor` of `code` as typed ("12.50", "1500" for yen); empty for 0 when `blankZero`.
    static func plain(_ minor: Int64, code: String, locale: Locale = .current, blankZero: Bool = false) -> String {
        if minor == 0, blankZero { return "" }
        let places = MinorUnits.exponent(code)
        guard places > 0 else { return String(minor) }
        var scale: Int64 = 1
        for _ in 0..<places { scale *= 10 }
        let fraction = String(minor % scale)
        let padded = String(repeating: "0", count: places - fraction.count) + fraction
        return "\(minor / scale)\(locale.decimalSeparator ?? ".")\(padded)"
    }
}

/// Save Bill's latch: once a bill is saved the editor is only waiting to close (a new bill's sheet slides away, an edit's note
/// is being read), and a second tap would save the same lines again as another bill. Android's editor had this hole (M7 review B1).
struct BillSaveLatch: Equatable {
    private(set) var saved = false

    /// Whether Save Bill is on: the form can be saved and it hasn't been already.
    func allows(_ form: BillEditorForm, locale: Locale = .current) -> Bool { !saved && form.canSave(locale: locale) }

    /// The save went through.
    mutating func landed() { saved = true }
}

struct BillEditorForm: Equatable {
    struct Line: Identifiable, Equatable {
        var id = UUID()
        var name = ""
        var quantity = 1
        var totalText = ""
        /// The price of one from the scan, kept while it still agrees with the total.
        var unitPriceMinor: Int64?
    }

    struct Person: Identifiable, Equatable {
        enum Key: Hashable {
            case me
            case member(String)
            case guest(String)
            /// A place already on the bill that has no account any more.
            case place(UUID)
        }
        var key: Key
        var name: String
        var included = true
        /// The place on the bill, when it is already saved.
        var participantID: UUID?
        var hasClaims = false
        /// A guest already on the bill: keyed by its place, so two guests with one name stay two people.
        var isSavedGuest = false
        var id: Key { key }
        var isGuest: Bool { if case .guest = key { true } else { isSavedGuest } }
        var isMe: Bool { key == .me }

        /// The store's name for this person; nil for a place that no longer has an account.
        var person: BillPerson? {
            switch key {
            case .me: return .me
            case .member(let id): return .member(userID: id)
            case .guest(let name): return .guest(name: name)
            case .place: return nil
            }
        }
    }

    var source: BillSource = .manual
    var merchant = ""
    var date: Date?
    var currency = "GBP"
    var currencyFromReceipt = false
    var lines: [Line] = []
    var serviceText = ""
    var tipText = ""
    var taxText = ""
    var discountText = ""
    var serviceSplit = BillSplit.proRata
    var tipSplit = BillSplit.proRata
    var taxSplit = BillSplit.proRata
    var discountSplit = BillSplit.proRata
    var taxIncludedMinor: Int64?
    var receiptTotalMinor: Int64?
    var mode = BillMode.onePaid
    var payer: Person.Key = .me
    var people: [Person] = []
    /// A saved bill as this form was loaded from it: what "the user's own changes" are measured against.
    var baseline: Baseline?

    struct Baseline: Equatable {
        var bill: BillSnapshot
        /// The key each of the bill's places has in `people`.
        var keys: [UUID: Person.Key]
        /// Who the form showed as the payer when it was loaded (nil: everyone pays at the table).
        var payerKey: Person.Key?
    }

    init() {}

    /// The form for a scan's (or an empty) draft.
    init(draft: BillDraft, people: [Person] = [], locale: Locale = .current) {
        source = draft.source
        merchant = draft.merchant ?? ""
        date = draft.billDate.flatMap(BillDates.date(from:))
        currency = draft.currency
        currencyFromReceipt = draft.currencyFromReceipt
        lines = draft.lines.map {
            Line(id: $0.id, name: $0.name, quantity: Int($0.quantity),
                 totalText: BillAmountText.plain($0.totalMinor, code: draft.currency, locale: locale),
                 unitPriceMinor: $0.unitPriceMinor)
        }
        serviceText = BillAmountText.plain(draft.service.amountMinor, code: draft.currency, locale: locale, blankZero: true)
        tipText = BillAmountText.plain(draft.tip.amountMinor, code: draft.currency, locale: locale, blankZero: true)
        taxText = BillAmountText.plain(draft.tax.amountMinor, code: draft.currency, locale: locale, blankZero: true)
        discountText = BillAmountText.plain(draft.discount.amountMinor, code: draft.currency, locale: locale, blankZero: true)
        serviceSplit = draft.service.split
        tipSplit = draft.tip.split
        taxSplit = draft.tax.split
        discountSplit = draft.discount.split
        taxIncludedMinor = draft.taxIncludedMinor
        receiptTotalMinor = draft.receiptTotalMinor
        self.people = people
    }

    /// The form for a saved bill (edit mode): its lines, its people, and `others` (list members not on it, off).
    init(bill: BillSnapshot, names: BillNames, others: [Person] = [], locale: Locale = .current) {
        source = bill.source
        merchant = bill.merchant ?? ""
        date = bill.billDate.flatMap(BillDates.date(from:))
        currency = bill.currency
        currencyFromReceipt = true
        lines = BillSnapshot.sortedLines(bill.lines).map {
            Line(id: $0.id, name: $0.name, quantity: Int($0.quantity),
                 totalText: BillAmountText.plain($0.totalMinor, code: bill.currency, locale: locale),
                 unitPriceMinor: $0.unitPriceMinor)
        }
        serviceText = BillAmountText.plain(bill.service.amountMinor, code: bill.currency, locale: locale, blankZero: true)
        tipText = BillAmountText.plain(bill.tip.amountMinor, code: bill.currency, locale: locale, blankZero: true)
        taxText = BillAmountText.plain(bill.tax.amountMinor, code: bill.currency, locale: locale, blankZero: true)
        discountText = BillAmountText.plain(bill.discount.amountMinor, code: bill.currency, locale: locale, blankZero: true)
        serviceSplit = bill.service.split
        tipSplit = bill.tip.split
        taxSplit = bill.tax.split
        discountSplit = bill.discount.split
        receiptTotalMinor = bill.receiptTotalMinor
        mode = bill.mode
        var existing = names.ordered(bill).map { place -> Person in
            let key: Person.Key
            switch place.kind {
            case .me: key = .me
            case .member(let id): key = names.isMe(place) ? .me : .member(id)
            case .guest: key = .place(place.id)
            case .former: key = .place(place.id)
            }
            return Person(key: key, name: names.name(place), included: true, participantID: place.id,
                          hasClaims: bill.claims.contains { $0.participantID == place.id && $0.parts > 0 },
                          isSavedGuest: place.kind == .guest)
        }
        let present = Set(existing.map(\.key))
        existing += others.filter { !present.contains($0.key) }.map { person in
            var off = person
            off.included = false
            return off
        }
        people = existing
        payer = bill.payerParticipantID.flatMap { id in existing.first { $0.participantID == id }?.key } ?? .me
        var keys: [UUID: Person.Key] = [:]
        for person in existing { if let id = person.participantID { keys[id] = person.key } }
        baseline = Baseline(bill: bill, keys: keys, payerKey: mode == .onePaid ? effectivePayer : nil)
    }

    // MARK: Amounts

    /// `text` as minor units; empty is 0, and text that is not an amount is nil.
    func minor(_ text: String, locale: Locale = .current) -> Int64? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? 0 : MinorUnits.parse(trimmed, code: currency, locale: locale)
    }

    /// Whether every amount typed is an amount.
    func amountsParse(locale: Locale = .current) -> Bool {
        ([serviceText, tipText, taxText, discountText] + lines.map(\.totalText)).allSatisfy { minor($0, locale: locale) != nil }
    }

    /// The lines that count: the ones with a name.
    var namedLines: [Line] { lines.filter { !$0.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } }

    /// The maths' view of the form (nobody on it): for the totals under the lines and their warnings.
    func input(locale: Locale = .current) -> BillMath.Input {
        BillMath.Input(
            billID: UUID(), participants: [],
            lines: namedLines.enumerated().map {
                BillMath.Line(id: $1.id, position: $0, quantity: Int64($1.quantity), totalMinor: minor($1.totalText, locale: locale) ?? 0)
            },
            claims: [],
            service: BillMath.Extra(amountMinor: minor(serviceText, locale: locale) ?? 0, split: serviceSplit),
            tip: BillMath.Extra(amountMinor: minor(tipText, locale: locale) ?? 0, split: tipSplit),
            tax: BillMath.Extra(amountMinor: minor(taxText, locale: locale) ?? 0, split: taxSplit),
            discount: BillMath.Extra(amountMinor: minor(discountText, locale: locale) ?? 0, split: discountSplit),
            receiptTotalMinor: receiptTotalMinor)
    }

    /// The problems worth showing in the editor (nobody being on the bill is shown by the people section).
    func problems(locale: Locale = .current) -> [BillMath.Problem] {
        BillMath.problems(input(locale: locale)).filter { $0 != .noParticipants }
    }

    func linesTotal(locale: Locale = .current) -> Int64 {
        input(locale: locale).lines.reduce(0) { $0 + $1.totalMinor }
    }

    /// Σ lines + extras − the discount (at most the lines); nil when too large.
    func billTotal(locale: Locale = .current) -> Int64? { BillMath.billTotal(input(locale: locale)) }

    /// Whether Save Bill is on: at least one named line, every amount an amount, nothing too large.
    func canSave(locale: Locale = .current) -> Bool {
        !namedLines.isEmpty && !hasTooManyLines && amountsParse(locale: locale) && !problems(locale: locale).contains(.tooLarge)
    }

    /// More named lines than a bill can have (typing never cuts them silently; the editor says so).
    var hasTooManyLines: Bool { namedLines.count > ServerBounds.billMaxLines }

    /// Replaces any amount typed past the bound by the bound itself, so the field shows what is used.
    mutating func clampOversizedAmounts(locale: Locale = .current) {
        func clamp(_ text: inout String) {
            guard let parsed = MinorUnits.parseChecked(text.trimmingCharacters(in: .whitespacesAndNewlines), code: currency, locale: locale),
                  parsed.clamped else { return }
            text = BillAmountText.plain(parsed.minor, code: currency, locale: locale)
        }
        clamp(&serviceText); clamp(&tipText); clamp(&taxText); clamp(&discountText)
        for index in lines.indices { clamp(&lines[index].totalText) }
    }

    // MARK: Out

    /// The draft to save (the store bounds it again).
    func draft(locale: Locale = .current) -> BillDraft {
        var draft = BillDraft(currency: currency, source: source)
        draft.currencyFromReceipt = currencyFromReceipt
        draft.merchant = merchant
        draft.billDate = date.flatMap(BillDates.string(from:))
        draft.lines = namedLines.map { line in
            let total = minor(line.totalText, locale: locale) ?? 0
            let quantity = Int64(line.quantity)
            // The scan's price of one stays only while it still adds up to the total.
            let unit = line.unitPriceMinor.flatMap { $0 * quantity == total ? $0 : nil }
            return BillDraft.Line(id: line.id, name: line.name, quantity: quantity, unitPriceMinor: unit, totalMinor: total)
        }
        draft.service = BillMath.Extra(amountMinor: minor(serviceText, locale: locale) ?? 0, split: serviceSplit)
        draft.tip = BillMath.Extra(amountMinor: minor(tipText, locale: locale) ?? 0, split: tipSplit)
        draft.tax = BillMath.Extra(amountMinor: minor(taxText, locale: locale) ?? 0, split: taxSplit)
        draft.discount = BillMath.Extra(amountMinor: minor(discountText, locale: locale) ?? 0, split: discountSplit)
        draft.taxIncludedMinor = taxIncludedMinor
        draft.receiptTotalMinor = receiptTotalMinor
        return draft
    }

    // MARK: People

    var included: [Person] { people.filter(\.included) }

    /// The people to save a new bill with. The device's user is always on it.
    var billPeople: [BillPerson] { included.compactMap(\.person) }

    /// Adds a guest by name (bounded), unless someone by that name is already there. Returns whether it was added.
    @discardableResult
    mutating func addGuest(_ name: String) -> Bool {
        guard let name = ServerBounds.billText(name, limit: ServerBounds.billGuestNameLength) else { return false }
        if let index = people.firstIndex(where: { $0.isGuest && $0.name.caseInsensitiveCompare(name) == .orderedSame }) {
            people[index].included = true
            return false
        }
        people.append(Person(key: .guest(name), name: name))
        return true
    }

    /// The payer to save: the chosen one if they are on the bill, else the device's user.
    var effectivePayer: Person.Key {
        included.contains { $0.key == payer } ? payer : (included.first { $0.isMe }?.key ?? included.first?.key ?? .me)
    }
}
