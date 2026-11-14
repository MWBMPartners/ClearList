//
//  GrocerySplitTests.swift
//  ClearlistTests
//
//  Grocery splits' pure values (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md
//  §1.3–1.4): a saved receipt becomes a bill draft in minor units (vectors R1–R6), each line goes to whoever
//  its matched list items are for, and the pre-filled claims add up exactly (the money vector of §1.4). The
//  offer and "already split" (§1.2) run over the shared store's stub server (`BillDevice`).
//  Android's GrocerySplitTest ports these names.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private typealias Item = GrocerySplit.Receipt.Item
private typealias Candidate = GrocerySplit.Candidate

private let london: Calendar = {
    var calendar = Calendar(identifier: .gregorian)
    calendar.timeZone = TimeZone(identifier: "Europe/London")!
    return calendar
}()

private func date(_ year: Int, _ month: Int, _ day: Int, _ hour: Int = 0, _ minute: Int = 0, _ second: Int = 0) -> Date {
    london.date(from: DateComponents(year: year, month: month, day: day, hour: hour, minute: minute, second: second))!
}

private func item(_ name: String, _ normalized: String? = nil, quantity: Int = 1, unit: Double? = nil, total: Double) -> Item {
    Item(id: UUID(), name: name, normalizedName: normalized ?? name.lowercased(), quantity: quantity,
         unitPrice: unit ?? total, totalPrice: total)
}

private func receipt(_ items: [Item], currency: String = "GBP", total: Double, tax: Double? = nil, store: String = "Tesco",
                     on day: Date = date(2026, 11, 12, 10, 30)) -> GrocerySplit.Receipt {
    GrocerySplit.Receipt(id: UUID(), storeName: store, receiptDate: day, currency: currency, total: total, tax: tax, items: items)
}

/// A draft line as the vectors read it.
private struct Row: Equatable, CustomStringConvertible {
    var name: String
    var quantity: Int64 = 1
    var unit: Int64? = nil
    var total: Int64

    var description: String { "\(name) q\(quantity) \(unit.map { String($0) } ?? "-") \(total)" }
}

private func rows(_ draft: GrocerySplit.Draft) -> [Row] {
    draft.bill.lines.map { Row(name: $0.name, quantity: $0.quantity, unit: $0.unitPriceMinor, total: $0.totalMinor) }
}

/// The draft as the maths sees it, nobody on it yet.
private func input(_ draft: BillDraft, billID: UUID = UUID(), participants: [UUID] = []) -> BillMath.Input {
    BillMath.Input(billID: billID, participants: participants,
                   lines: draft.lines.enumerated().map {
                       BillMath.Line(id: $1.id, position: $0, quantity: $1.quantity, totalMinor: $1.totalMinor)
                   },
                   claims: [], service: draft.service, tip: draft.tip, tax: draft.tax, discount: draft.discount,
                   receiptTotalMinor: draft.receiptTotalMinor)
}

// The members of §1.4's vectors: me (A), Sam (B) and Jo (C).
private let meID = "00000000-0000-4000-8000-0000000000a1"
private let samID = "00000000-0000-4000-8000-0000000000a2"
private let joID = "00000000-0000-4000-8000-0000000000a3"
private let members = [GrocerySplit.Member(userID: meID, name: "Xav"), GrocerySplit.Member(userID: samID, name: "Sam"),
                       GrocerySplit.Member(userID: joID, name: "Jo")]
private let sam = BillPerson.member(userID: samID)
private let jo = BillPerson.member(userID: joID)

private func line(_ name: String, _ normalized: String) -> GrocerySplit.LineNames {
    GrocerySplit.LineNames(lineID: UUID(), name: name, normalizedName: normalized)
}

private func candidate(_ name: String, order: Int = 0, checkedAt: Date? = nil, checked: Bool? = nil, assignedTo: String? = nil,
                       account: String? = nil, addedBy: String? = nil, id: UUID = UUID()) -> Candidate {
    Candidate(id: id, name: name, sortOrder: order, isChecked: checked ?? (checkedAt != nil), checkedAt: checkedAt,
              assignedTo: assignedTo, assignedToUserID: account, addedBy: addedBy)
}

private let receiptDay = date(2026, 11, 12, 10, 30)

private func claimants(_ lines: [GrocerySplit.LineNames], _ candidates: [Candidate], members: [GrocerySplit.Member] = members,
                       adders: [UUID: String]?, on day: Date = receiptDay) -> [UUID: [BillPerson]] {
    GrocerySplit.claimants(lines: lines, candidates: candidates, members: members, me: meID, adders: adders,
                           receiptDate: day, calendar: london)
}

@MainActor
@Suite struct GrocerySplitTests {
    // MARK: Receipt → bill draft (§1.3)

    @Test func receiptLinesBecomeBillLinesInMinorUnits() throws {
        // R1 (GBP, VAT included).
        let r1 = receipt([item("Milk", total: 1.75), item("Bread", quantity: 2, unit: 1.40, total: 2.80),
                          item("Clubcard Price Saving", total: -0.50), item("Bag for life", total: 0.00),
                          item("Eggs", total: 3.25)], total: 7.30, tax: 0.83, store: "  Tesco Extra ")
        let draft = GrocerySplit.draft(receipt: r1, deviceCurrency: "EUR")
        #expect(rows(draft) == [Row(name: "Milk", total: 175), Row(name: "Bread", quantity: 2, unit: 140, total: 280),
                                Row(name: "Eggs", total: 325)])
        #expect(draft.bill.discount == BillMath.Extra(amountMinor: 50, split: .proRata))
        #expect(draft.bill.taxIncludedMinor == 83 && draft.bill.tax == .zero)
        #expect(draft.bill.service == .zero && draft.bill.tip == .zero)
        #expect(draft.bill.receiptTotalMinor == 730)
        #expect(BillMath.billTotal(input(draft.bill)) == 730)
        #expect(BillMath.problems(input(draft.bill)) == [.noParticipants], "No mismatch")
        // The receipt's currency, which it was reviewed in; the scan, its id, the store and its day.
        #expect(draft.bill.currency == "GBP" && draft.bill.currencyFromReceipt)
        #expect(draft.bill.source == .scan && draft.bill.receiptID == r1.id)
        #expect(draft.bill.merchant == "Tesco Extra")
        #expect(draft.bill.billDate != nil && draft.bill.billDate == BillDates.string(from: r1.receiptDate))
        #expect(draft.bill == draft.bill.bounded())
        // The names behind each line, for the matching, line for line.
        #expect(draft.lines.map(\.lineID) == draft.bill.lines.map(\.id))
        #expect(draft.lines.map(\.name) == ["Milk", "Bread", "Eggs"])
        #expect(draft.lines.map(\.normalizedName) == ["milk", "bread", "eggs"])
        #expect(draft.bill.lines.allSatisfy { $0.claimants.isEmpty })

        // R4 (JPY, no minor unit).
        let r4 = GrocerySplit.draft(receipt: receipt([item("卵", total: 298)], currency: "JPY", total: 298), deviceCurrency: "GBP")
        #expect(r4.bill.currency == "JPY")
        #expect(rows(r4) == [Row(name: "卵", total: 298)])
        #expect(r4.bill.receiptTotalMinor == 298)

        // R6: an absurd quantity is 999, and a unit price that no longer multiplies out is dropped.
        let r6 = GrocerySplit.draft(receipt: receipt([item("Pegs", quantity: 5000, unit: 0.10, total: 500)], total: 500),
                                    deviceCurrency: "GBP")
        #expect(rows(r6) == [Row(name: "Pegs", quantity: 999, unit: nil, total: 50000)])
        // A unit price that doesn't make the total is dropped too; one item has none.
        let odd = GrocerySplit.draft(receipt: receipt([item("Wine", quantity: 2, unit: 7.00, total: 13.00),
                                                       item("Cheese", total: 4.00)], total: 17.00), deviceCurrency: "GBP")
        #expect(rows(odd) == [Row(name: "Wine", quantity: 2, unit: nil, total: 1300), Row(name: "Cheese", total: 400)])
    }

    @Test func negativeLinesBecomeTheDiscountAndZeroLinesGo() {
        let draft = GrocerySplit.draft(receipt: receipt([
            item("Milk", total: 1.75), item("Saving", total: -0.50), item("Bag", total: 0.00),
            item("Coupon", total: -1.25), item("Points", total: 0.004), item("Bread", total: 1.45),
            item("Misread", total: .nan), item("Huge", total: .infinity),
        ], total: 1.45), deviceCurrency: "GBP")
        // Every saving (and coupon) is the bill's discount, shared by what each person had; nothing to owe is dropped.
        #expect(rows(draft) == [Row(name: "Milk", total: 175), Row(name: "Bread", total: 145)])
        #expect(draft.bill.discount == BillMath.Extra(amountMinor: 175, split: .proRata))
        #expect(draft.bill.lines.allSatisfy { $0.totalMinor > 0 })
        #expect(BillMath.billTotal(input(draft.bill)) == 145)
        // No savings: no discount.
        let plain = GrocerySplit.draft(receipt: receipt([item("Milk", total: 1.75)], total: 1.75), deviceCurrency: "GBP")
        #expect(plain.bill.discount == .zero)
        // A saving larger than the lines is kept as read; the maths takes off at most the lines (M7 §2.2).
        let big = GrocerySplit.draft(receipt: receipt([item("Milk", total: 1.00), item("Voucher", total: -5.00)], total: 0),
                                     deviceCurrency: "GBP")
        #expect(big.bill.discount.amountMinor == 500)
        #expect(BillMath.billTotal(input(big.bill)) == 0)
    }

    @Test func taxIsAddedOnTopOnlyWhenTheTotalSaysSo() {
        let items = [item("Milk", total: 3.49), item("Bread", total: 2.99)]
        func draft(total: Double, tax: Double?) -> BillDraft {
            GrocerySplit.draft(receipt: receipt(items, currency: "USD", total: total, tax: tax), deviceCurrency: "GBP").bill
        }
        // R2 (USD, sales tax on top): the total is the lines plus the tax.
        let r2 = draft(total: 7.00, tax: 0.52)
        #expect(r2.lines.map(\.totalMinor) == [349, 299])
        #expect(r2.tax == BillMath.Extra(amountMinor: 52, split: .proRata) && r2.taxIncludedMinor == nil)
        #expect(BillMath.billTotal(input(r2)) == 700)
        #expect(BillMath.problems(input(r2)) == [.noParticipants])
        // R3 (a misread total): the tax is taken as included, and the editor flags the total.
        let r3 = draft(total: 9.99, tax: 0.52)
        #expect(r3.tax == .zero && r3.taxIncludedMinor == 52)
        #expect(BillMath.problems(input(r3)) == [.totalMismatch(printed: 999, computed: 648), .noParticipants])
        // Within one minor unit counts; two doesn't.
        #expect(draft(total: 6.99, tax: 0.52).tax.amountMinor == 52)
        #expect(draft(total: 7.01, tax: 0.52).tax.amountMinor == 52)
        #expect(draft(total: 6.98, tax: 0.52).tax == .zero)
        #expect(draft(total: 7.02, tax: 0.52).taxIncludedMinor == 52)
        // When the lines alone already make the total (to within one), it's VAT in the prices.
        let included = draft(total: 6.49, tax: 0.01)
        #expect(included.tax == .zero && included.taxIncludedMinor == 1)
        #expect(draft(total: 6.48, tax: 0.52).taxIncludedMinor == 52)
        // The savings come off before comparing.
        let saved = GrocerySplit.draft(receipt: receipt(items + [item("Saving", total: -0.48)], currency: "USD",
                                                        total: 6.52, tax: 0.52), deviceCurrency: "GBP").bill
        #expect(saved.tax.amountMinor == 52 && saved.discount.amountMinor == 48)
        // No tax, a tax of 0, or no printed total: nothing is added.
        #expect(draft(total: 6.48, tax: nil).tax == .zero && draft(total: 6.48, tax: nil).taxIncludedMinor == nil)
        #expect(draft(total: 6.48, tax: 0).taxIncludedMinor == nil)
        let unprinted = draft(total: -1, tax: 0.52)
        #expect(unprinted.receiptTotalMinor == nil && unprinted.tax == .zero && unprinted.taxIncludedMinor == 52)
    }

    @Test func onlySavingsIsNothingToSplit() {
        // R5: a receipt of savings only has no lines (so there's no split to offer).
        let r5 = GrocerySplit.draft(receipt: receipt([item("Saving", total: -0.50)], total: 0), deviceCurrency: "GBP")
        #expect(r5.bill.lines.isEmpty && r5.lines.isEmpty)
        #expect(r5.bill.discount.amountMinor == 50)
        for items in [[item("Bag for life", total: 0)], [], [item("   ", total: 2.00)], [item("Misread", total: .nan)]] {
            let draft = GrocerySplit.draft(receipt: receipt(items, total: 2.00), deviceCurrency: "GBP")
            #expect(draft.bill.lines.isEmpty && draft.lines.isEmpty, "\(items.map(\.name))")
        }
    }

    @Test func theCurrencyTheMerchantAndTheDayComeFromTheReceipt() {
        let milk = [item("Milk", total: 1.00)]
        #expect(GrocerySplit.draft(receipt: receipt(milk, currency: "eur", total: 1), deviceCurrency: "GBP").bill.currency == "EUR")
        let guessed = GrocerySplit.draft(receipt: receipt(milk, currency: "", total: 1), deviceCurrency: "usd").bill
        #expect(guessed.currency == "USD" && guessed.currencyFromReceipt)
        #expect(GrocerySplit.draft(receipt: receipt(milk, currency: "€", total: 1), deviceCurrency: "pounds").bill.currency == "GBP")
        // Minor units follow the receipt's currency's exponent (KWD 3).
        #expect(GrocerySplit.draft(receipt: receipt([item("Milk", total: 1.2346)], currency: "KWD", total: 1.2346),
                                   deviceCurrency: "GBP").bill.lines.first?.totalMinor == 1235)
        for store in ["Unknown Store", "  ", "", " Unknown Store "] {
            #expect(GrocerySplit.draft(receipt: receipt(milk, total: 1, store: store), deviceCurrency: "GBP").bill.merchant == nil, "\(store)")
        }
        let long = String(repeating: "S", count: 250)
        #expect(GrocerySplit.draft(receipt: receipt(milk, total: 1, store: long), deviceCurrency: "GBP").bill.merchant?.count
            == ServerBounds.billMerchantLength)
        let lateNight = date(2026, 11, 12, 23, 59)
        #expect(GrocerySplit.draft(receipt: receipt(milk, total: 1, on: lateNight), deviceCurrency: "GBP").bill.billDate
            == BillDates.string(from: lateNight))
        // The receipt's day where the phone is, not in UTC: half past eleven at night in Los Angeles is already the 13th in
        // UTC, and seven in the morning in Tokyo still the 11th.
        func zone(_ identifier: String) -> Calendar {
            var calendar = Calendar(identifier: .gregorian)
            calendar.timeZone = TimeZone(identifier: identifier)!
            return calendar
        }
        let losAngeles = zone("America/Los_Angeles"), tokyo = zone("Asia/Tokyo")
        let evening = losAngeles.date(from: DateComponents(year: 2026, month: 11, day: 12, hour: 23, minute: 30))!
        let morning = tokyo.date(from: DateComponents(year: 2026, month: 11, day: 12, hour: 7))!
        #expect(GrocerySplit.draft(receipt: receipt(milk, total: 1, on: evening), deviceCurrency: "USD", calendar: losAngeles).bill.billDate
            == "2026-11-12")
        #expect(GrocerySplit.draft(receipt: receipt(milk, total: 1, on: morning), deviceCurrency: "JPY", calendar: tokyo).bill.billDate
            == "2026-11-12")
    }

    // MARK: Matched items → people (§1.4)

    @Test func assigneesWinThenAddersThenNobody() {
        let milk = line("Milk", "milk"), bread = line("Hovis White Bread", "white bread"), eggs = line("Free Range Eggs", "free range eggs")
        let bananas = line("Bananas", "bananas"), yogurt = line("Greek Yogurt", "greek yogurt")
        let cheese = line("Cathedral City Cheddar", "cheddar"), ham = line("Ham", "ham"), apples = line("Apples", "apples")
        let lines = [milk, bread, eggs, bananas, yogurt, cheese, ham, apples]
        let milkItem = candidate("Milk", order: 0, assignedTo: "Sam", account: samID.uppercased())
        let breadItem = candidate("white bread", order: 1)
        let eggsSam = candidate("free range eggs", order: 2, assignedTo: "Sam", account: samID)
        let eggsJo = candidate("free range eggs", order: 3, addedBy: "Jo")
        let yogurtItem = candidate("greek yogurt", order: 4, assignedTo: "Tom")
        let cheeseItem = candidate("cheddar", order: 5, assignedTo: "jo")
        let hamItem = candidate("ham", order: 6, checkedAt: date(2026, 11, 9, 18))
        let appleItem = candidate("apples", order: 7)
        let unrelated = candidate("washing up liquid", order: 8, assignedTo: "Sam", account: samID)
        let candidates = [milkItem, breadItem, eggsSam, eggsJo, yogurtItem, cheeseItem, hamItem, appleItem, unrelated]
        // The server's adders. Milk's and the yogurt's are there too, to show an assignee beats an adder; the
        // apples have no row yet.
        let adders = [breadItem.id: meID, eggsJo.id: joID, milkItem.id: meID, yogurtItem.id: samID, hamItem.id: samID]

        let result = claimants(lines, candidates, adders: adders)
        #expect(result[milk.lineID] == [sam], "Assignee with an account")
        #expect(result[bread.lineID] == [.me], "Adder: me, on the server")
        #expect(result[eggs.lineID] == [sam, jo], "Two items: the assignee, then the adder")
        #expect(result[bananas.lineID] == [], "No list item")
        #expect(result[yogurt.lineID] == [.guest(name: "Tom")], "An assignee by name only, who isn't a member")
        #expect(result[cheese.lineID] == [jo], "An assignee by name, who is the one member called that")
        #expect(result[ham.lineID] == [], "Ticked before the cutoff")
        #expect(result[apples.lineID] == [.me], "Not uploaded yet")
        #expect(Set(result.keys) == Set(lines.map(\.lineID)))

        // Only the items the assignee rules leave open need their adders, each once, in line then list order.
        #expect(GrocerySplit.itemsNeedingAdders(lines: lines + [bread], candidates: candidates, members: members, me: meID,
                                                receiptDate: receiptDay, calendar: london)
            == [breadItem.id, eggsJo.id, appleItem.id])
        // The bill's people: me, every other member, then the guests.
        #expect(GrocerySplit.people(members: members, me: meID, lines: lines, claimants: result)
            == [.me, sam, jo, .guest(name: "Tom")])
        // Six of the eight lines matched the list.
        let matched = GrocerySplit.matches(lines: lines, candidates: candidates, receiptDate: receiptDay, calendar: london)
        #expect(lines.filter { !(matched[$0.lineID] ?? []).isEmpty }.count == 6)
        #expect(matched[eggs.lineID]?.map(\.id) == [eggsSam.id, eggsJo.id])

        // The draft carries each line's people.
        var bill = BillDraft(currency: "GBP", source: .scan)
        bill.lines = lines.map { BillDraft.Line(id: $0.lineID, name: $0.name, totalMinor: 100) }
        let prefilled = GrocerySplit.Draft(bill: bill, lines: lines).prefilled(result)
        #expect(prefilled.lines.map(\.claimants) == lines.map { result[$0.lineID] ?? [] })
        #expect(prefilled.lines.map(\.id) == bill.lines.map(\.id))
    }

    @Test func nameOnlyAssigneesBecomeGuestsUnlessTheyNameOneMember() {
        let milk = line("Milk", "milk")
        func who(_ item: Candidate, members: [GrocerySplit.Member] = members) -> [BillPerson]? {
            claimants([milk], [item], members: members, adders: [:])[milk.lineID]
        }
        #expect(who(candidate("milk", assignedTo: "jo")) == [jo])
        #expect(who(candidate("milk", assignedTo: "  JO  ")) == [jo])
        #expect(who(candidate("milk", assignedTo: " Tom ")) == [.guest(name: "Tom")])
        #expect(who(candidate("milk", assignedTo: "xav")) == [.me], "My own name is me")
        #expect(who(candidate("milk", assignedTo: "Sam", account: meID)) == [.me], "My account is me, whatever the name")
        // Two members of that name: a guest (rule 3.2's "exactly one").
        let twoSams = members + [GrocerySplit.Member(userID: "00000000-0000-4000-8000-0000000000a4", name: " sam")]
        #expect(who(candidate("milk", assignedTo: "Sam"), members: twoSams) == [.guest(name: "Sam")])
        // An account that isn't on the list (someone who left) falls back to the name.
        let gone = "00000000-0000-4000-8000-0000000000a9"
        #expect(who(candidate("milk", assignedTo: "Alex", account: gone)) == [.guest(name: "Alex")])
        #expect(who(candidate("milk", assignedTo: "Jo", account: gone)) == [jo])
        // A guest's name is bounded as a guest's is (60 characters).
        let long = String(repeating: "T", count: 70)
        #expect(who(candidate("milk", assignedTo: long)) == [.guest(name: String(repeating: "T", count: ServerBounds.billGuestNameLength))])
        // A blank assignee isn't one: the adder decides.
        #expect(who(candidate("milk", assignedTo: "   ")) == [.me])
        #expect(GrocerySplit.people(members: members, me: meID, lines: [milk], claimants: [milk.lineID: [.guest(name: "Tom")]])
            == [.me, sam, jo, .guest(name: "Tom")])
    }

    @Test func severalPeopleOnOneLineShareIt() {
        let eggs = line("Eggs", "eggs"), milk = line("Milk", "milk")
        let first = UUID(uuidString: "00000000-0000-4000-8000-000000000001")!
        let second = UUID(uuidString: "00000000-0000-4000-8000-000000000002")!
        // In list order (sortOrder, then lowercase id), each person once.
        let candidates = [
            candidate("eggs", order: 5, assignedTo: "Jo", account: joID),
            candidate("eggs", order: 1, assignedTo: "Tom", id: second),
            candidate("eggs", order: 1, assignedTo: "Sam", account: samID, id: first),
            candidate("eggs", order: 2, assignedTo: "tom"),
            candidate("eggs", order: 3, assignedTo: "Sam", account: samID),
            candidate("milk", order: 0, assignedTo: "TOM"),
        ]
        let result = claimants([eggs, milk], candidates, adders: [:])
        #expect(result[eggs.lineID] == [sam, .guest(name: "Tom"), jo], "Guests are one person by name, first spelling kept")
        #expect(result[milk.lineID] == [.guest(name: "Tom")], "The same guest on another line")
        #expect(GrocerySplit.people(members: members, me: meID, lines: [eggs, milk], claimants: result)
            == [.me, sam, jo, .guest(name: "Tom")])
    }

    @Test func oldTicksDontMatchButLastNightsDo() throws {
        // Receipt 2026-11-12: the cutoff is 2026-11-11 00:00 in the device's zone.
        #expect(GrocerySplit.cutoff(receiptDate: receiptDay, calendar: london) == date(2026, 11, 11))
        #expect(GrocerySplit.cutoff(receiptDate: date(2026, 11, 12, 0, 0), calendar: london) == date(2026, 11, 11))
        #expect(GrocerySplit.cutoff(receiptDate: date(2026, 11, 12, 23, 59, 59), calendar: london) == date(2026, 11, 11))
        // Across the clocks going forward (29 March 2026 in London): a calendar day, not 24 hours.
        #expect(GrocerySplit.cutoff(receiptDate: date(2026, 3, 30, 8), calendar: london) == date(2026, 3, 29))
        #expect(GrocerySplit.cutoff(receiptDate: date(2026, 3, 30, 8), calendar: london)
            == Date(timeIntervalSince1970: 1_774_742_400), "2026-03-29T00:00:00Z")
        #expect(GrocerySplit.cutoff(receiptDate: receiptDay) == GrocerySplit.cutoff(receiptDate: receiptDay, calendar: BillDates.calendar))

        let milk = line("Milk", "milk")
        func matches(_ item: Candidate, on day: Date = receiptDay) -> Bool {
            !(GrocerySplit.matches(lines: [milk], candidates: [item], receiptDate: day, calendar: london)[milk.lineID] ?? []).isEmpty
        }
        #expect(matches(candidate("milk")), "Unticked")
        #expect(matches(candidate("milk", checkedAt: date(2026, 11, 11))), "Ticked at the cutoff")
        #expect(matches(candidate("milk", checkedAt: date(2026, 11, 11, 21, 40))), "Last night's late shop")
        #expect(matches(candidate("milk", checkedAt: date(2026, 11, 12, 10))), "Ticked while shopping")
        #expect(!matches(candidate("milk", checkedAt: date(2026, 11, 10, 23, 59, 59))), "A second before")
        #expect(!matches(candidate("milk", checkedAt: date(2026, 11, 9, 18))), "Ham, ticked days ago")
        #expect(!matches(candidate("milk", checked: true)), "Ticked, and when isn't known")
        #expect(matches(candidate("milk", checkedAt: date(2026, 10, 1), checked: false)), "Unticked since")
        #expect(!matches(candidate("milk", checkedAt: date(2026, 3, 28, 23, 30)), on: date(2026, 3, 30, 8)))
        #expect(matches(candidate("milk", checkedAt: date(2026, 3, 29, 0, 30)), on: date(2026, 3, 30, 8)))
        // Matching is by canonical name, as check-off's: the printed name or the parser's.
        #expect(matches(candidate("Semi Skimmed Milk")) == ReceiptScannerService.matchKeys(name: "Milk", normalizedName: "milk")
            .contains(ProductName.canonical("Semi Skimmed Milk")))
        #expect(!matches(candidate("bread")))
    }

    @Test func offlineAddersFallBackToNames() {
        let coffee = line("Coffee", "coffee"), tea = line("Tea", "tea"), bread = line("Bread", "bread"), jam = line("Jam", "jam")
        let candidates = [candidate("coffee", addedBy: "Sam"), candidate("tea", addedBy: "Alex"),
                          candidate("bread", addedBy: " xav "), candidate("jam")]
        let offline = claimants([coffee, tea, bread, jam], candidates, adders: nil)
        #expect(offline[coffee.lineID] == [sam])
        #expect(offline[tea.lineID] == [], "Not a member")
        #expect(offline[bread.lineID] == [.me])
        #expect(offline[jam.lineID] == [], "No adder's name, and offline nothing is known to be mine")
        // Two members of that name: nobody.
        let twoSams = members + [GrocerySplit.Member(userID: "00000000-0000-4000-8000-0000000000a4", name: "SAM")]
        #expect(claimants([coffee], candidates, members: twoSams, adders: nil)[coffee.lineID] == [])
        // Online, the server's adder counts and the name doesn't.
        let online = claimants([coffee, tea], candidates, adders: [candidates[0].id: joID, candidates[1].id: samID])
        #expect(online[coffee.lineID] == [jo] && online[tea.lineID] == [sam])
    }

    @Test func itemsNotYetUploadedAreMine() {
        let apples = line("Apples", "apples"), pears = line("Pears", "pears"), plums = line("Plums", "plums")
        let candidates = [candidate("apples", addedBy: "Sam"), candidate("pears"), candidate("plums")]
        let gone = "00000000-0000-4000-8000-0000000000a9"
        let result = claimants([apples, pears, plums], candidates,
                               adders: [candidates[1].id: gone, candidates[2].id: samID.uppercased()])
        #expect(result[apples.lineID] == [.me], "No row on the server: added on this device, whatever its name says")
        #expect(result[pears.lineID] == [], "Added by someone who's left the list")
        #expect(result[plums.lineID] == [sam])
        #expect(GrocerySplit.itemsNeedingAdders(lines: [apples, pears, plums], candidates: candidates, members: members, me: meID,
                                                receiptDate: receiptDay, calendar: london) == candidates.map(\.id))
    }

    @Test func prefilledClaimsSplitExactly() throws {
        // The money vector of §1.4: Milk q2 2.50 → Sam; Bread 1.45 → me (the adder); Eggs 3.00 → Sam and Jo; Bananas
        // 0.82 → nobody; a saving of 0.50. Bill b1 with A, B, C as M7 §2.7, so the rank order is B, C, A.
        let shop = receipt([item("Milk", quantity: 2, unit: 1.25, total: 2.50), item("Bread", total: 1.45),
                            item("Eggs", total: 3.00), item("Bananas", total: 0.82), item("Saving", total: -0.50)],
                           total: 7.27)
        let draft = GrocerySplit.draft(receipt: shop, deviceCurrency: "GBP")
        let breadItem = candidate("bread", order: 1)
        let candidates = [candidate("milk", order: 0, assignedTo: "Sam", account: samID), breadItem,
                          candidate("eggs", order: 2, assignedTo: "Sam", account: samID),
                          candidate("eggs", order: 3, assignedTo: "Jo", account: joID)]
        let people = claimants(draft.lines, candidates, adders: [breadItem.id: meID])
        #expect(draft.lines.map { people[$0.lineID] ?? [] } == [[sam], [.me], [sam, jo], []])
        let bill = draft.prefilled(people)

        let ids = ["a1", "a2", "a3"].map { UUID(uuidString: "00000000-0000-4000-8000-0000000000\($0)")! }
        let participant: [BillPerson: UUID] = [.me: ids[0], sam: ids[1], jo: ids[2]]
        let b1 = UUID(uuidString: "00000000-0000-4000-8000-0000000000b1")!
        let base = input(bill, billID: b1, participants: ids)
        let groups = Dictionary(uniqueKeysWithValues: bill.lines.map { line in (line.id, line.claimants.compactMap { participant[$0] }) })
        let claims = BillMath.prefilledClaims(groups, in: base)
        let (milk, bread, eggs) = (bill.lines[0].id, bill.lines[1].id, bill.lines[2].id)
        #expect(claims == [BillMath.Claim(lineID: milk, participantID: ids[1], parts: 2 * BillMath.partsPerUnit),
                           BillMath.Claim(lineID: bread, participantID: ids[0], parts: BillMath.partsPerUnit),
                           BillMath.Claim(lineID: eggs, participantID: ids[1], parts: 360_360),
                           BillMath.Claim(lineID: eggs, participantID: ids[2], parts: 360_360)])

        let filled = base.applying(claims)
        #expect(BillMath.problems(filled) == [])
        let result = try #require(BillMath.split(filled))
        #expect(ids.map { result.shares[$0]?.total } == [136, 374, 140])
        #expect(result.unclaimed.total == 77)
        #expect(ids.map { result.shares[$0]?.discount } == [9, 26, 10])
        #expect(result.unclaimed.discount == 5 && result.unclaimed.items == 82)
        #expect(result.total == 727 && ids.reduce(result.unclaimed.total) { $0 + (result.shares[$1]?.total ?? 0) } == 727)
    }
}

// MARK: - The offer and "already split" (§1.2), over the shared store

/// A list on this device, in a fresh store (the caller keeps the context).
@MainActor private func groceryList(shared: Bool = true, template: Bool = false) throws -> (ModelContext, ClearList) {
    let container = try ModelContainer(for: ClearList.self, ListItem.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    let context = ModelContext(container)
    let list = ClearList(name: "Groceries")
    list.isSharedRemotely = shared
    list.isTemplate = template
    context.insert(list)
    try context.save()
    return (context, list)
}

extension GrocerySplitTests {
    @Test func theOfferNeedsASharedListYouCanBillAndTheExtras() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasExtras = true
        await device.start()
        let draft = GrocerySplit.draft(receipt: receipt([item("Milk", total: 1.75)], total: 1.75), deviceCurrency: "GBP")
        let (context, shared) = try groceryList()
        #expect(GrocerySplit.canOffer(target: shared, draft: draft, bills: device.bills))
        // A personal list, a template, no list: no offer.
        let (personalContext, personal) = try groceryList(shared: false)
        let (templateContext, template) = try groceryList(template: true)
        #expect(!GrocerySplit.canOffer(target: personal, draft: draft, bills: device.bills))
        #expect(!GrocerySplit.canOffer(target: template, draft: draft, bills: device.bills))
        #expect(!GrocerySplit.canOffer(target: nil, draft: draft, bills: device.bills))
        // Only savings (R5): nothing to split.
        let savings = GrocerySplit.draft(receipt: receipt([item("Saving", total: -0.50)], total: 0), deviceCurrency: "GBP")
        #expect(savings.bill.lines.isEmpty && !GrocerySplit.canOffer(target: shared, draft: savings, bills: device.bills))
        // Viewers can't start bills; editors can.
        device.role = "viewer"
        #expect(!GrocerySplit.canOffer(target: shared, draft: draft, bills: device.bills))
        device.role = "editor"
        #expect(GrocerySplit.canOffer(target: shared, draft: draft, bills: device.bills))
        // A server without the extras, or one that hasn't said yet; signed out (the probe forgotten).
        let old = BillDevice()
        defer { old.remove() }
        await old.start()
        #expect(old.bills.extrasAvailable == false && !GrocerySplit.canOffer(target: shared, draft: draft, bills: old.bills))
        let unknown = BillDevice()
        defer { unknown.remove() }
        unknown.server.hasExtras = nil
        await unknown.start()
        #expect(unknown.bills.canCreate(listID: shared.id) && !GrocerySplit.canOffer(target: shared, draft: draft, bills: unknown.bills))
        device.bills.resetForAccountTransition()
        #expect(!GrocerySplit.canOffer(target: shared, draft: draft, bills: device.bills))
        _ = (context, personalContext, templateContext)
    }

    @Test func aSplitReceiptOpensItsBillInsteadOfASecond() async throws {
        let device = BillDevice()
        defer { device.remove() }
        device.server.hasExtras = true
        await device.start()
        let (context, list) = try groceryList()
        let shop = receipt([item("Milk", total: 1.75), item("Bread", total: 1.40)], total: 3.15)
        let draft = GrocerySplit.draft(receipt: shop, deviceCurrency: "GBP")
        #expect(draft.bill.receiptID == shop.id)
        #expect(GrocerySplit.existingSplit(receiptID: shop.id, in: list, bills: device.bills) == nil)
        let split = try device.bills.create(draft: draft.prefilled([:]), listID: list.id, people: [.me], payer: .me, mode: .onePaid)
        await device.bills.settle()
        // The offer becomes "already split", whose Open Split opens this bill; a second split is refused.
        #expect(GrocerySplit.existingSplit(receiptID: shop.id, in: list, bills: device.bills)?.id == split.id)
        #expect(throws: BillStoreError.alreadySplit) {
            try device.bills.create(draft: draft.prefilled([:]), listID: list.id, people: [.me], payer: .me, mode: .onePaid)
        }
        // Another phone that hasn't pulled the list yet: the server refuses its split, and its pull shows the one there.
        let phone = BillDevice(server: device.server)
        defer { phone.remove() }
        await phone.start()
        let again = GrocerySplit.draft(receipt: shop, deviceCurrency: "GBP")
        _ = try phone.bills.create(draft: again.prefilled([:]), listID: list.id, people: [.me], payer: .me, mode: .onePaid)
        await phone.bills.settle()
        #expect(phone.bills.lastError?.message == "This receipt is already split.")
        #expect(GrocerySplit.existingSplit(receiptID: shop.id, in: list, bills: phone.bills)?.id == split.id)
        // Not on another list, nor on a personal one; a deleted split frees the receipt.
        let (otherContext, other) = try groceryList()
        #expect(GrocerySplit.existingSplit(receiptID: shop.id, in: other, bills: device.bills) == nil)
        let (personalContext, personal) = try groceryList(shared: false)
        #expect(GrocerySplit.existingSplit(receiptID: shop.id, in: personal, bills: device.bills) == nil)
        try device.bills.delete(bill: split.id)
        await device.bills.settle()
        #expect(GrocerySplit.existingSplit(receiptID: shop.id, in: list, bills: device.bills) == nil)
        _ = (context, otherContext, personalContext)
    }
}
