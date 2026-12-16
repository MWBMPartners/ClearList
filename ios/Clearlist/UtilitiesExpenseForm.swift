//
//  UtilitiesExpenseForm.swift
//  Clearlist
//
//  The Add Expense and recurring-bill editors' form state (holiday plan M8, docs/plans/designs/M8-balances.md
//  §9.5, §9.7): who's in the split with their shares, who paid, what each owes, and the value the stores save.
//  Pure (no SwiftUI), and the same on Android.
//

import CryptoKit
import Foundation

struct ExpenseForm: Equatable {
    struct Person: Identifiable, Hashable {
        var key: BillPerson
        var name: String
        var included = true
        /// 1–99 ("By Shares").
        var shares: Int64 = 1
        var id: BillPerson { key }
        var isGuest: Bool { if case .guest = key { true } else { false } }
    }

    var name = ""
    var amountText = ""
    var currency: String
    /// "yyyy-MM-dd".
    var date: String
    var payer: BillPerson = .me
    var people: [Person]
    var byShares = false
    /// Guests the user added in this form (they can be removed again).
    var addedGuests: Set<BillPerson> = []
    /// An edited expense's places, by person: they keep their ids, so their pennies preview as they'll be stored.
    var heldPlaces: [BillPerson: UUID] = [:]

    init(currency: String, date: String, people: [Person]) {
        self.currency = currency
        self.date = date
        self.people = people
    }

    /// Everyone included, in order.
    var included: [Person] { people.filter(\.included) }

    /// The amount typed, in minor units of the currency (nil when it isn't an amount).
    var amountMinor: Int64? { MinorUnits.parse(amountText, code: currency) }

    /// The value the stores save; nil while the amount isn't one.
    func expense() -> QuickExpense? {
        guard let amountMinor else { return nil }
        let split = included
        return QuickExpense(name: name, amountMinor: amountMinor, currency: currency, date: date, payer: effectivePayer,
                            people: split.map(\.key), weights: byShares ? split.map(\.shares) : nil)
    }

    /// What stops it saving: the expense's problems, or a missing amount.
    func problems() -> [QuickExpense.Problem] {
        guard let expense = expense() else { return [.amount] + (included.isEmpty ? [.people] : []) }
        return expense.validate()
    }

    /// The payer to save: the chosen one when they're on the form, else the device's user.
    var effectivePayer: BillPerson? {
        people.contains { $0.key == payer } ? payer : (people.first { $0.key == .me }?.key ?? people.first?.key)
    }

    /// Adds a guest (bounded as every guest name); someone with that name already there is included instead.
    @discardableResult
    mutating func addGuest(_ name: String) -> Bool {
        guard let name = ServerBounds.billText(name, limit: ServerBounds.billGuestNameLength) else { return false }
        if let index = people.firstIndex(where: { $0.isGuest && $0.name.caseInsensitiveCompare(name) == .orderedSame }) {
            people[index].included = true
            return false
        }
        people.append(Person(key: .guest(name: name), name: name))
        addedGuests.insert(.guest(name: name))
        return true
    }

    /// Each included person's amount, as the split of the saved bill with `billID` shares it out (§9.5): with
    /// the places' ids the stores will give them (an edited expense's own; a new one's `placeID`), so a tied
    /// penny shows on the person it will be stored on. (The M8 milestone review: the form's made-up ids let a
    /// tied penny show on one person and be stored on another.) A person an edit adds gets a fresh place, so a
    /// tie with them can still land on someone else.
    func amounts(billID: UUID) -> [BillPerson: Int64] {
        guard let expense = expense(), !included.isEmpty, (1...BillMath.maxMinor).contains(expense.amountMinor) else { return [:] }
        let split = included
        let places = split.map { heldPlaces[$0.key] ?? Self.placeID(billID: billID, person: $0.key) }
        let line = BillMath.Line(id: expense.lineID, position: 0, quantity: 1, totalMinor: expense.amountMinor)
        let claims = zip(places, expense.parts()).map { BillMath.Claim(lineID: line.id, participantID: $0, parts: $1) }
        guard let result = BillMath.split(BillMath.Input(billID: billID, participants: places, lines: [line], claims: claims)) else {
            return [:]
        }
        var amounts: [BillPerson: Int64] = [:]
        for (index, person) in split.enumerated() { amounts[person.key] = result.shares[places[index]]?.total ?? 0 }
        return amounts
    }

    /// A new expense's place for `person` on the bill `billID`: the first 16 bytes of SHA-256 of
    /// "expense-place|<bill id, lowercase>|<person>" as a version-4 UUID ("me", "m:<user id, lowercase>",
    /// "g:<name>"). The preview and the stores derive it alike, and Android the same way (`ExpenseForm.placeId`).
    nonisolated static func placeID(billID: UUID, person: BillPerson) -> UUID {
        let key = switch person {
        case .me: "me"
        case .member(let user): "m:" + user.lowercased()
        case .guest(let name): "g:" + name
        }
        var bytes = Array(SHA256.hash(data: Data("expense-place|\(billID.uuidString.lowercased())|\(key)".utf8)).prefix(16))
        bytes[6] = (bytes[6] & 0x0F) | 0x40
        bytes[8] = (bytes[8] & 0x3F) | 0x80
        return UUID(uuid: (bytes[0], bytes[1], bytes[2], bytes[3], bytes[4], bytes[5], bytes[6], bytes[7],
                           bytes[8], bytes[9], bytes[10], bytes[11], bytes[12], bytes[13], bytes[14], bytes[15]))
    }

    /// "Everyone in the split owes you their share." / "…owes Sam their share." / "Choose who it's split between."
    func footer(names: (BillPerson) -> String) -> String {
        if included.isEmpty { return "Choose who it's split between." }
        guard let payer = effectivePayer, payer != .me else { return "Everyone in the split owes you their share." }
        return "Everyone in the split owes \(names(payer)) their share."
    }

    /// Why Save is off for a name or an amount, shown under the field once it has been visited.
    static let nameHint = "Add a name."
    static func amountHint(currency: String, locale: Locale = .current) -> String {
        "Enter an amount above 0 and up to \(MinorUnits.text(BillMath.maxMinor, code: currency, locale: locale))."
    }

    /// "1 share" / "3 shares".
    static func sharesText(_ shares: Int64) -> String {
        String(AttributedString(localized: "^[\(shares) share](inflect: true)").characters)
    }

    /// The form for an expense being edited: its one line's name and total, who's in the split (those with
    /// claims) and their shares when they aren't equal, and who paid.
    init(editing bill: BillSnapshot, names: BillNames, others: [Person], today: String) {
        self.init(currency: bill.currency, date: bill.billDate ?? today, people: [])
        name = bill.merchant ?? bill.lines.first?.name ?? ""
        let total = bill.lines.first?.totalMinor ?? 0
        amountText = PaymentLinks.amountText(total, code: bill.currency)
        var parts: [Int64] = []
        var known: [BillPerson] = []
        func person(_ place: BillSnapshot.Participant) -> BillPerson? {
            switch place.kind {
            case .me: return .me
            case .member(let userID): return names.isMe(place) ? .me : .member(userID: userID)
            case .guest: return place.name.map { .guest(name: $0) }
            case .former: return nil
            }
        }
        let line = bill.lines.first?.id
        for place in names.ordered(bill) {
            guard let key = person(place), !known.contains(key) else { continue }
            let claimed = bill.claims.filter { $0.lineID == line && $0.participantID == place.id }.reduce(Int64(0)) { $0 + $1.parts }
            known.append(key)
            heldPlaces[key] = place.id
            people.append(Person(key: key, name: names.name(place), included: claimed > 0))
            parts.append(claimed)
        }
        for other in others where !known.contains(other.key) { people.append(other) }
        let claimed = parts.filter { $0 > 0 }
        if let weights = Self.weights(recovering: claimed), Set(weights).count > 1 {
            byShares = true
            var next = weights.makeIterator()
            for index in people.indices where people[index].included { people[index].shares = next.next() ?? 1 }
        }
        if let payerPlace = bill.payer, let payer = person(payerPlace) { self.payer = payer }
    }

    /// The smallest shares (1–99 each) whose `QuickSplit.parts` are exactly `parts`, or nil when no editor's shares
    /// make them. Each share for the smallest part is tried in turn, 1…99, the others in proportion, rounded, and
    /// kept only when they give back exactly those parts. (T8 review: dividing by the parts' common factor lost shares
    /// whose sum doesn't divide 720,720, such as 10 and 7, so the expense came back "Equally" and was saved equal.)
    static func weights(recovering parts: [Int64]) -> [Int64]? {
        guard parts.count > 1, let smallest = parts.min(), smallest > 0,
              parts.allSatisfy({ $0 <= Int64(BillMath.partsPerUnit) }) else { return nil }
        for base in 1...QuickExpense.maxShares {
            let weights = parts.map { ($0 * base * 2 + smallest) / (smallest * 2) }
            guard weights.allSatisfy({ (1...QuickExpense.maxShares).contains($0) }) else { continue }
            if QuickSplit.parts(weights: weights) == parts { return weights }
        }
        return nil
    }
}
