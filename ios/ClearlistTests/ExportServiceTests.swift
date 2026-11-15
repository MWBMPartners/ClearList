//
//  ExportServiceTests.swift
//  ClearlistTests
//
//  The receipts export (Analytics ▸ Export, `ExportService`), TB1 IOS-T04: the money figures a user takes away. The all
//  receipts CSV (a row per line, the receipt's figures repeated on each), and the monthly summary (spend, trips, the
//  average, the top store and category), from receipts in an in-memory store on the device's own calendar days and
//  months. Amounts are written as plain "%.2f" text with no currency: the exports are in the app's one currency.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct ExportServiceTests {
    /// The store and a context on it (the container has to outlive the test's fetches).
    private func store() throws -> (ModelContainer, ModelContext) {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: Receipt.self, ReceiptItem.self, LoyaltyCard.self, HouseholdMember.self,
                                           configurations: config)
        return (container, ModelContext(container))
    }

    /// A local date and time.
    private func local(_ year: Int, _ month: Int, _ day: Int, _ hour: Int = 12, _ minute: Int = 0) -> Date {
        Calendar.current.date(from: DateComponents(year: year, month: month, day: day, hour: hour, minute: minute))!
    }

    @discardableResult
    private func receipt(_ context: ModelContext, _ store: String, on date: Date, total: Double, payment: String? = nil,
                         member: UUID? = nil, card: UUID? = nil,
                         lines: [(name: String, category: AisleCategory, quantity: Int, unit: Double, total: Double)]) -> Receipt {
        let receipt = Receipt(storeName: store, receiptDate: date, total: total, paymentMethod: payment, loyaltyCardId: card,
                              householdMemberId: member)
        context.insert(receipt)
        for line in lines {
            let item = ReceiptItem(name: line.name, category: line.category, quantity: line.quantity, unitPrice: line.unit,
                                   totalPrice: line.total)
            context.insert(item)
            item.receipt = receipt
        }
        return receipt
    }

    /// The export's header and lines, without the BOM.
    private func rows(_ data: Data) -> (header: String, rows: [String]) {
        let bom = Data([0xEF, 0xBB, 0xBF])
        let text = String(decoding: data.starts(with: bom) ? data.dropFirst(3) : data, as: UTF8.self)
        var lines = text.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
        if lines.last == "" { lines.removeLast() }
        let header = lines.isEmpty ? "" : lines.removeFirst()
        return (header, lines)
    }

    @Test func csvTotalsMatchReceiptsAndEscapeCommasQuotes() throws {
        let (_, context) = try store()
        let sam = HouseholdMember(name: "Sam")
        let sparks = LoyaltyCard(cardName: "Sparks", storeName: "M&S", pointsPerPound: 2, pointValue: 1)
        context.insert(sam)
        context.insert(sparks)
        // £12.40 at a store with a comma, paid by a method with quotes: 2 × £1.20, a "6"" sub", a 50p coupon, wine.
        receipt(context, "Marks, Spencer", on: local(2026, 10, 14, 9, 5), total: 12.40, payment: "Visa \"Debit\"", member: sam.id,
                card: sparks.id, lines: [("Milk, 2 pints", .dairy, 2, 1.20, 2.40), ("6\" sub", .bakery, 1, 3.50, 3.50),
                                         ("Coupon", .other, 1, -0.50, -0.50), ("Wine", .beverages, 1, 7.00, 7.00)])
        // £3.33 with nobody, no card and no payment method: 3 × 37p and £2.22.
        receipt(context, "Lidl", on: local(2026, 10, 31, 23, 59), total: 3.33,
                lines: [("Bananas", .produce, 3, 0.37, 1.11), ("Bread", .bakery, 1, 2.22, 2.22)])
        // Outside the days asked for: the evening before and the midnight after.
        receipt(context, "Before", on: local(2026, 10, 13, 23, 59), total: 1, lines: [("Early", .other, 1, 1, 1)])
        receipt(context, "After", on: local(2026, 11, 1, 0, 0), total: 1, lines: [("Late", .other, 1, 1, 1)])
        try context.save()

        let data = ExportService.exportAllReceipts(from: local(2026, 10, 14, 18), to: local(2026, 10, 31, 6), loyaltyCards: [sparks],
                                                   householdMembers: [sam], in: context)
        #expect(data.starts(with: Data([0xEF, 0xBB, 0xBF])), "A UTF-8 BOM, for Excel")
        let csv = rows(data)
        #expect(csv.header == "Receipt Date,Store,Payment Method,Shopped By,Item Name,Category,Quantity,Unit Price,"
                + "Total Price,Receipt Total,Loyalty Card,Estimated Points")
        // Newest receipt first; a receipt's lines in any order (a relationship has none). Points: £12.40 × 2 = 24.8 → "25".
        let mands = "2026-10-14,\"Marks, Spencer\",\"Visa \"\"Debit\"\"\",Sam,"
        let lidl = "2026-10-31,Lidl,,,"
        #expect(Array(csv.rows.prefix(2)).sorted() == [lidl + "Bananas,Produce,3,0.37,1.11,3.33,,0",
                                                        lidl + "Bread,Bakery,1,2.22,2.22,3.33,,0"])
        #expect(Array(csv.rows.dropFirst(2)).sorted() == [
            mands + "\"6\"\" sub\",Bakery,1,3.50,3.50,12.40,Sparks,25",
            mands + "\"Milk, 2 pints\",Dairy & Eggs,2,1.20,2.40,12.40,Sparks,25",
            mands + "Coupon,Other,1,-0.50,-0.50,12.40,Sparks,25",
            mands + "Wine,Beverages,1,7.00,7.00,12.40,Sparks,25",
        ])
    }

    @Test func summaryGroupsByLocalMonth() throws {
        let (_, context) = try store()
        // October: Tesco £10.00 late on the 31st (milk £4.00, steak £6.00) and Lidl £2.50 (bread).
        receipt(context, "Tesco", on: local(2026, 10, 31, 23, 30), total: 10.00,
                lines: [("Milk", .dairy, 1, 4.00, 4.00), ("Steak", .meatSeafood, 1, 6.00, 6.00)])
        receipt(context, "Lidl", on: local(2026, 10, 5), total: 2.50, lines: [("Bread", .bakery, 1, 2.50, 2.50)])
        // November, from a quarter past midnight on the 1st: £10.00 over three trips (£3.33 a trip), Aldi's £7.00 the most;
        // dairy £7.00 beats produce £4.00, and the £1.00 coupon isn't a category's spend.
        receipt(context, "Aldi", on: local(2026, 11, 1, 0, 15), total: 4.00, lines: [("Apples", .produce, 4, 1.00, 4.00)])
        receipt(context, "Aldi", on: local(2026, 11, 2), total: 3.00,
                lines: [("Coupon", .other, 1, -1.00, -1.00), ("Cheese", .dairy, 1, 4.00, 4.00)])
        receipt(context, "Tesco", on: local(2026, 11, 3), total: 3.00, lines: [("Milk", .dairy, 1, 3.00, 3.00)])
        // December: one empty receipt (£0.00): a trip, no average, no category.
        receipt(context, "Corner Shop", on: local(2026, 12, 1), total: 0, lines: [])
        try context.save()

        let data = ExportService.exportSummary(from: local(2026, 10, 1), to: local(2026, 12, 31), in: context)
        let csv = rows(data)
        #expect(data.starts(with: Data([0xEF, 0xBB, 0xBF])))
        #expect(csv.header == "Month,Total Spend,Trip Count,Average Per Trip,Top Store,Top Category")
        func month(_ month: Int) -> String {
            ExportService.csvEscape(local(2026, month, 1, 0).formatted(.dateTime.year().month()))
        }
        #expect(csv.rows == [
            "\(month(10)),12.50,2,6.25,Tesco,Meat & Seafood",
            "\(month(11)),10.00,3,3.33,Aldi,Dairy & Eggs",
            "\(month(12)),0.00,1,0.00,Corner Shop,",
        ])
    }

    @Test func summaryRoundsEachTotalToThePennyFirst() throws {
        let (_, context) = try store()
        // Each total is rounded to the penny before it's added (`moneySum`, half a penny up): two receipts of 12.5p are
        // 26p, not 25p, and their average is 13p.
        receipt(context, "Tesco", on: local(2026, 3, 2), total: 0.125, lines: [])
        receipt(context, "Tesco", on: local(2026, 3, 3), total: 0.125, lines: [])
        try context.save()
        let csv = rows(ExportService.exportSummary(from: local(2026, 3, 1), to: local(2026, 3, 31), in: context))
        let march = ExportService.csvEscape(local(2026, 3, 1, 0).formatted(.dateTime.year().month()))
        #expect(csv.rows == ["\(march),0.26,2,0.13,Tesco,"])
    }
}
