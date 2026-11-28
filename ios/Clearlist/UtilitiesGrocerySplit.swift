//
//  UtilitiesGrocerySplit.swift
//  Clearlist
//
//  Grocery splits (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md
//  §1.3–1.4): a grocery receipt saved on a shared list becomes an ordinary M7 bill whose lines are
//  the receipt's and whose claims start from who each matched list item is for. These are the pure
//  values: the receipt → draft conversion, which list items each line matches, and who each line
//  goes to. Android ports them in core/data GrocerySplit.kt.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated enum GrocerySplit {
    // MARK: Receipt → bill draft (§1.3)

    /// A saved grocery receipt as values. Items in order: right after a scan, the order the review saved
    /// them; from Receipt details, `uniqueItems` sorted by (name, lowercase id).
    nonisolated struct Receipt: Hashable, Sendable {
        nonisolated struct Item: Hashable, Sendable {
            var id: UUID
            var name: String
            var normalizedName: String
            var quantity: Int
            var unitPrice: Double
            var totalPrice: Double
        }

        var id: UUID
        var storeName: String
        var receiptDate: Date
        /// The currency the receipt was reviewed in.
        var currency: String
        var total: Double
        var tax: Double?
        var items: [Item]
    }

    /// The receipt names one bill line was read from, which the matching reads (§1.4).
    nonisolated struct LineNames: Hashable, Sendable {
        var lineID: UUID
        var name: String
        var normalizedName: String
    }

    /// A receipt's bill draft, and the names behind each of its lines.
    nonisolated struct Draft: Hashable, Sendable {
        var bill: BillDraft
        /// One per line of `bill`, in the same order.
        var lines: [LineNames]

        /// The bill with each line pre-claimed for its people (`GrocerySplit.claimants`); a line with
        /// none stays unclaimed.
        func prefilled(_ claimants: [UUID: [BillPerson]]) -> BillDraft {
            var prefilled = bill
            for index in prefilled.lines.indices {
                prefilled.lines[index].claimants = claimants[prefilled.lines[index].id] ?? []
            }
            return prefilled
        }
    }

    /// The receipt as a bill draft (bounded), paid by the scanner (the editor's default payer, `.me`):
    /// - the receipt's currency when it's valid (else `deviceCurrency`, else GBP), and it was reviewed in
    ///   it, so `currencyFromReceipt`;
    /// - each item's total in minor units (`BillScanService.ocrMinor`; one that isn't a number is skipped):
    ///   a negative one (a saving or a coupon) is taken off as the bill's discount, shared by what each
    ///   person had; one of 0 (a bag, a points line) is dropped; the rest are lines, the quantity 1…999,
    ///   with a unit price only when there's more than one and unit × quantity is the total;
    /// - the tax is added on top (US sales tax) only when the printed total says so to within 1 minor unit
    ///   and the lines alone don't; otherwise it's VAT already in the prices (information only);
    /// - the printed total (so the editor flags a misread), the store unless it's unknown, the receipt's
    ///   day in the device's zone (`calendar`'s), and the receipt's id.
    static func draft(receipt: Receipt, deviceCurrency: String, calendar: Calendar = BillDates.calendar) -> Draft {
        let currency = BillDraft.validCurrency(receipt.currency) ?? BillDraft.validCurrency(deviceCurrency) ?? "GBP"
        var bill = BillDraft(currency: currency, source: .scan)
        bill.currencyFromReceipt = true
        bill.receiptID = receipt.id
        var names: [UUID: LineNames] = [:]
        var discount: Int64 = 0
        for item in receipt.items {
            guard let total = BillScanService.ocrMinor(item.totalPrice, code: currency) else { continue }
            if total < 0 {
                discount += -total
                continue
            }
            guard total > 0 else { continue }
            // ReceiptQuantity's 1…999, which is the bill's.
            let quantity = ServerBounds.billQuantity(Int64(item.quantity))
            let unit = quantity > 1
                ? BillScanService.ocrMinor(item.unitPrice, code: currency).flatMap { $0 * quantity == total ? $0 : nil }
                : nil
            let line = BillDraft.Line(name: item.name, quantity: quantity, unitPriceMinor: unit, totalMinor: total)
            bill.lines.append(line)
            names[line.id] = LineNames(lineID: line.id, name: item.name, normalizedName: item.normalizedName)
        }
        bill.discount = BillMath.Extra(amountMinor: discount, split: .proRata)

        let lines = bill.lines.reduce(Int64(0)) { $0 + $1.totalMinor }
        let printed = BillScanService.ocrMinor(receipt.total, code: currency).flatMap { $0 >= 0 ? $0 : nil }
        if let tax = receipt.tax.flatMap({ BillScanService.ocrMinor($0, code: currency) }), tax > 0 {
            if let printed, abs(lines - discount + tax - printed) <= taxTolerance, abs(lines - discount - printed) > taxTolerance {
                bill.tax = BillMath.Extra(amountMinor: tax, split: .proRata)
            } else {
                bill.taxIncludedMinor = tax
            }
        }
        bill.receiptTotalMinor = printed

        let store = receipt.storeName.trimmingCharacters(in: .whitespacesAndNewlines)
        bill.merchant = store.isEmpty || store == "Unknown Store" ? nil : store
        bill.billDate = BillDates.string(from: receipt.receiptDate, calendar: calendar)
        bill = bill.bounded()
        return Draft(bill: bill, lines: bill.lines.compactMap { names[$0.id] })
    }

    /// How far the printed total may be from the computed one, in minor units, for the tax to count as
    /// added on top (decision G5).
    static let taxTolerance: Int64 = 1

    // MARK: Matched items → people (§1.4)

    /// A live item of the receipt's target list, as the matching reads it.
    nonisolated struct Candidate: Hashable, Sendable {
        var id: UUID
        var name: String
        var sortOrder: Int
        var isChecked: Bool
        var checkedAt: Date?
        /// The assignee's name.
        var assignedTo: String?
        /// The assignee's account, when they have one.
        var assignedToUserID: String?
        /// The adder's display name.
        var addedBy: String?
    }

    /// A member of the list, the device's user included (as the M7 editor builds them).
    nonisolated struct Member: Hashable, Sendable {
        /// Lowercase.
        var userID: String
        var name: String
    }

    /// 00:00 of the day before the receipt's day in `calendar`'s zone (the device's): an item ticked since
    /// then still matches (a late shop scanned the next morning); one ticked before doesn't.
    static func cutoff(receiptDate: Date, calendar: Calendar = BillDates.calendar) -> Date {
        let day = calendar.startOfDay(for: receiptDate)
        return calendar.date(byAdding: .day, value: -1, to: day) ?? day.addingTimeInterval(-86_400)
    }

    /// Each line's matching list items, M(ℓ): those whose canonical name is one of the line's match keys
    /// and that are unticked, or ticked at or after the cutoff (a tick with no time is old). Crossed-out
    /// items count: someone bought it. In list order (sortOrder, then lowercase id); every line has an entry.
    static func matches(lines: [LineNames], candidates: [Candidate], receiptDate: Date,
                        calendar: Calendar = BillDates.calendar) -> [UUID: [Candidate]] {
        let since = cutoff(receiptDate: receiptDate, calendar: calendar)
        let eligible = candidates
            .filter { !$0.isChecked || ($0.checkedAt.map { $0 >= since } ?? false) }
            .sorted { ($0.sortOrder, $0.id.uuidString.lowercased()) < ($1.sortOrder, $1.id.uuidString.lowercased()) }
            .map { (item: $0, key: ProductName.canonical($0.name)) }
        var result: [UUID: [Candidate]] = [:]
        for line in lines {
            let keys = ReceiptScannerService.matchKeys(name: line.name, normalizedName: line.normalizedName)
            result[line.lineID] = eligible.filter { keys.contains($0.key) }.map { $0.item }
        }
        return result
    }

    /// The matched items whose adder only the server knows: those the assignee rules (§1.4 3.1–3.2) leave
    /// open, in line order then list order, each once. `SupabaseManager.itemAdders` fetches them (§1.6.4).
    static func itemsNeedingAdders(lines: [LineNames], candidates: [Candidate], members: [Member], me: String,
                                   receiptDate: Date, calendar: Calendar = BillDates.calendar) -> [UUID] {
        let roster = Roster(me: me, members: members)
        let matched = matches(lines: lines, candidates: candidates, receiptDate: receiptDate, calendar: calendar)
        var seen: Set<UUID> = []
        var ids: [UUID] = []
        for line in lines {
            for item in matched[line.lineID] ?? [] where assignee(of: item, roster) == nil && seen.insert(item.id).inserted {
                ids.append(item.id)
            }
        }
        return ids
    }

    /// Who each line is pre-claimed for, by line id (every line has an entry; empty: unclaimed). Each
    /// matched item resolves to at most one person, the first rule that answers:
    /// 1. its assignee's account, when they're a member (`.me` for the device's user);
    /// 2. its assignee's name: the one member of that name (case-insensitive), else a guest by it;
    /// 3. its adder: with `adders` (the server's `list_items.user_id`, by item), that member, or `.me` for an
    ///    item the server has no row of yet (added on this device); without (offline), the one member named
    ///    its `addedBy`;
    /// 4. nobody.
    /// A line's people are the distinct people of its items, in list order; a guest is one person by
    /// case-insensitive name, spelt as first met in line order.
    static func claimants(lines: [LineNames], candidates: [Candidate], members: [Member], me: String,
                          adders: [UUID: String]?, receiptDate: Date,
                          calendar: Calendar = BillDates.calendar) -> [UUID: [BillPerson]] {
        let roster = Roster(me: me, members: members)
        let matched = matches(lines: lines, candidates: candidates, receiptDate: receiptDate, calendar: calendar)
        var guestSpellings: [String] = []
        var result: [UUID: [BillPerson]] = [:]
        for line in lines {
            var people: [BillPerson] = []
            for item in matched[line.lineID] ?? [] {
                guard var person = assignee(of: item, roster) ?? adder(of: item, roster, adders) else { continue }
                if case let .guest(name) = person {
                    if let first = guestSpellings.first(where: { sameName($0, name) }) {
                        person = .guest(name: first)
                    } else {
                        guestSpellings.append(name)
                    }
                }
                if !people.contains(person) { people.append(person) }
            }
            result[line.lineID] = people
        }
        return result
    }

    /// The bill's people: the device's user, every other member (all included, as M7's editor does), then
    /// each guest the lines name, in first-appearance order.
    static func people(members: [Member], me: String, lines: [LineNames], claimants: [UUID: [BillPerson]]) -> [BillPerson] {
        let me = me.lowercased()
        var people: [BillPerson] = [.me]
        for member in members where member.userID.lowercased() != me {
            let person = BillPerson.member(userID: member.userID.lowercased())
            if !people.contains(person) { people.append(person) }
        }
        for line in lines {
            for person in claimants[line.lineID] ?? [] where !people.contains(person) {
                if case .guest = person { people.append(person) }
            }
        }
        return people
    }

    // MARK: Rules

    /// The list's members as the rules look them up.
    private nonisolated struct Roster {
        let me: String
        let members: [Member]

        init(me: String, members: [Member]) {
            self.me = me.lowercased()
            self.members = members
        }

        /// The person for an account: `.me` for the device's user, a member when they're on the list, else nil.
        func person(userID: String) -> BillPerson? {
            let id = userID.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            guard !id.isEmpty else { return nil }
            if id == me { return .me }
            return members.contains { $0.userID.lowercased() == id } ? .member(userID: id) : nil
        }

        /// The one member called `name` (case-insensitive), else nil (none, or several).
        func person(named name: String) -> BillPerson? {
            let named = members.filter { sameName($0.name.trimmingCharacters(in: .whitespacesAndNewlines), name) }
            guard named.count == 1 else { return nil }
            return person(userID: named[0].userID)
        }
    }

    /// Rules 3.1 and 3.2: the assignee, by account, then by name (a member, else a guest).
    private static func assignee(of item: Candidate, _ roster: Roster) -> BillPerson? {
        if let userID = item.assignedToUserID, let member = roster.person(userID: userID) { return member }
        guard let name = item.assignedTo?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return nil }
        if let member = roster.person(named: name) { return member }
        return ServerBounds.billText(name, limit: ServerBounds.billGuestNameLength).map { .guest(name: $0) }
    }

    /// Rule 3.3: the adder, from the server's rows, else (offline) by name.
    private static func adder(of item: Candidate, _ roster: Roster, _ adders: [UUID: String]?) -> BillPerson? {
        if let adders {
            // No row on the server: the item is still waiting to upload, so it was added on this device.
            guard let userID = adders[item.id] else { return .me }
            return roster.person(userID: userID)
        }
        guard let name = item.addedBy?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return nil }
        return roster.person(named: name)
    }

    /// Names compare case-insensitively (Android: `equals(ignoreCase = true)`).
    private static func sameName(_ first: String, _ second: String) -> Bool {
        first.caseInsensitiveCompare(second) == .orderedSame
    }
}
