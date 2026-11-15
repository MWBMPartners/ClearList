//
//  TrackedBasketPriceTests.swift
//  ClearlistTests
//
//  The basket tracker's price maths (`BasketCost`, TB1 IOS-T06): each tracked item's latest price and its store, as the
//  basket card and the items card show them, and the like-for-like cost over time the chart draws. Prices are the
//  receipts' unit prices (pounds, as `Receipt` keeps them); every sum is in whole pence (`moneySum`). The view's own
//  percentage figures are private to it and covered only by the UI smoke test (`AnalyticsUITests`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct TrackedBasketPriceTests {
    private let day: TimeInterval = 86_400

    private func store() throws -> (ModelContainer, ModelContext) {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: Receipt.self, ReceiptItem.self, TrackedBasket.self, TrackedBasketItem.self,
                                           configurations: config)
        return (container, ModelContext(container))
    }

    private func receipt(_ context: ModelContext, _ store: String, daysAgo: Double,
                         _ lines: [(key: String, quantity: Int, unit: Double, total: Double)]) -> Receipt {
        let receipt = Receipt(storeName: store, receiptDate: Date(timeIntervalSince1970: 1_790_000_000 - daysAgo * day),
                              total: lines.map(\.total).moneySum)
        context.insert(receipt)
        for line in lines {
            let item = ReceiptItem(name: line.key, normalizedName: line.key, quantity: line.quantity, unitPrice: line.unit,
                                   totalPrice: line.total)
            context.insert(item)
            item.receipt = receipt
        }
        return receipt
    }

    @Test func latestPricesTakeEachItemsNewestPurchaseAndItsStore() throws {
        let (_, context) = try store()
        let newer = receipt(context, "Lidl", daysAgo: 1, [
            ("milk", 3, 0.90, 2.70),          // a multibuy: the price of one
            ("bread", 1, -1.00, -1.00),       // a refund isn't bread's price
            ("eggs", 1, 20_000_000, 2.10),    // nor a misread unit price (over `ReceiptAmount.limit`)
            ("bags", 1, 0, 0),                // nor a free line
        ])
        let older = receipt(context, "Tesco", daysAgo: 30, [
            ("milk", 1, 1.05, 1.05), ("bread", 1, 1.40, 1.40), ("eggs", 1, 2.30, 2.30), ("bags", 1, 0.10, 0.10),
        ])
        try context.save()

        let latest = BasketCost.latestPrices(in: [newer, older])
        #expect(latest["milk"]?.price == 0.90 && latest["milk"]?.store == "Lidl")
        #expect(latest["bread"]?.price == 1.40 && latest["bread"]?.store == "Tesco")
        #expect(latest["eggs"]?.price == 2.30 && latest["eggs"]?.store == "Tesco")
        #expect(latest["bags"]?.price == 0.10 && latest["bags"]?.store == "Tesco")
        #expect(latest["butter"] == nil, "Never bought: no price (the card shows —)")
        // The order is the caller's: given oldest first, the oldest price wins. The list passes its newest-first query,
        // the detail its oldest-first one reversed.
        #expect(BasketCost.latestPrices(in: [older, newer])["milk"]?.price == 1.05)

        // The card's figure: the latest prices of the basket's items, each once, summed in pence.
        let basket = Set(["milk", "bread", "eggs", "butter"])
        #expect(basket.compactMap { latest[$0]?.price }.moneySum == 4.60)
    }

    @Test func basketCostFollowsTheFirstPricedItemsAndShowsAPriceChange() {
        // Five tracked: the basket is fixed once two (5 / 2) have a price.
        let tracked: Set<String> = ["milk", "bread", "eggs", "butter", "rice"]
        let start = Date(timeIntervalSince1970: 1_790_000_000)
        let series = BasketCost.series([
            (start, [("milk", 1.00)]),                                         // one priced: no point yet
            (start.addingTimeInterval(day), [("bread", 1.40), ("crisps", 0.80)]), // two: milk + bread
            (start.addingTimeInterval(2 * day), [("eggs", 2.30)]),             // not in the basket: no point
            (start.addingTimeInterval(3 * day), [("milk", 1.25), ("eggs", 2.50)]), // milk up 25p
            (start.addingTimeInterval(4 * day), [("bread", 1.20)]),           // bread down 20p
        ], trackedNames: tracked)
        #expect(series.map(\.cost) == [2.40, 2.65, 2.45])
        #expect(series.map(\.date) == [start.addingTimeInterval(day), start.addingTimeInterval(3 * day),
                                       start.addingTimeInterval(4 * day)])
        // First to last: up 5p on £2.40.
        #expect(Int(((series.last!.cost - series.first!.cost) * 100).rounded()) == 5)
    }

    @Test func basketCostRoundsEachPriceToThePenny() {
        // A 3-for-£1 offer's unit price is a third of a pound each: each counts as 33p, so the basket is 99p, not £1.00.
        let third = 1.00 / 3
        let offer = BasketCost.series([(Date(timeIntervalSince1970: 0), [("a", third), ("b", third), ("c", third)])],
                                      trackedNames: ["a", "b", "c"])
        #expect(offer.map(\.cost) == [0.99])
        // Half a penny rounds up, on each price: two at 12.5p are 26p.
        let halves = BasketCost.series([(Date(timeIntervalSince1970: 0), [("a", 0.125), ("b", 0.125)])], trackedNames: ["a", "b"])
        #expect(halves.map(\.cost) == [0.26])
    }

    @Test func aBasketOfOneOrNoneAndUntrackedPrices() {
        let start = Date(timeIntervalSince1970: 1_790_000_000)
        // One tracked item: its first price is a point (1 / 2 rounds down, and at least one is needed).
        let one = BasketCost.series([(start, [("milk", 1.05)]), (start.addingTimeInterval(day), [("milk", 1.15)])],
                                    trackedNames: ["milk"])
        #expect(one.map(\.cost) == [1.05, 1.15])
        // Nothing tracked, or only untracked prices: no points.
        #expect(BasketCost.series([(start, [("milk", 1.05)])], trackedNames: []).isEmpty)
        #expect(BasketCost.series([(start, [("crisps", 0.80)]), (start.addingTimeInterval(day), [])], trackedNames: ["milk"]).isEmpty)
        // A later price of the same item replaces the earlier one in that point.
        let twice = BasketCost.series([(start, [("milk", 1.05), ("milk", 0.99)])], trackedNames: ["milk"])
        #expect(twice.map(\.cost) == [0.99])
    }
}
