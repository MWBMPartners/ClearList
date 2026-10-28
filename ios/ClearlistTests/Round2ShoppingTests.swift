//
//  Round2ShoppingTests.swift
//  ClearlistTests
//
//  Round-2 shopping and receipt fixes: the Live Activity aisle and progress, merged
//  combined rows ticked from the island, id-safe receipt row edits, parse sanitising
//  (quantities, prices, future dates), the AI parse fallback, currency digits and the
//  thread-safe lookup cache, receipt-photo currency markers, purchase-line analytics,
//  one-pass price medians, Item Lookup matching, nutrition bounds and cache refresh.
//

import CoreGraphics
import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(
        for: Receipt.self, ReceiptItem.self, PurchaseHistory.self, NutritionCache.self, LoyaltyCard.self, ClearList.self,
        configurations: config
    )
    return (container, ModelContext(container))
}

@discardableResult
private func addReceipt(
    _ context: ModelContext,
    on receiptDate: Date = .now,
    total: Double? = nil,
    items: [(name: String, quantity: Int, unitPrice: Double, totalPrice: Double?)]
) -> Receipt {
    let receipt = Receipt(
        storeName: "Tesco",
        receiptDate: receiptDate,
        total: total ?? items.reduce(0) { $0 + ($1.totalPrice ?? Double($1.quantity) * $1.unitPrice) }
    )
    context.insert(receipt)
    for line in items {
        let item = ReceiptItem(name: line.name, normalizedName: line.name.lowercased(), category: .dairy,
                               quantity: line.quantity, unitPrice: line.unitPrice, totalPrice: line.totalPrice)
        context.insert(item)
        receipt.items.append(item)
    }
    return receipt
}

private func lines(_ texts: [String]) -> [(text: String, confidence: Float)] {
    texts.map { ($0, 0.99) }
}

// MARK: - Live Activity

@MainActor
@Suite struct Round2LiveActivityTests {
    @Test func flashingRowKeepsItsAisleOnScreenButNotOnTheIsland() {
        let milk = ListItem(name: "Milk", category: .dairy, isChecked: true)
        let bread = ListItem(name: "Bread", category: .bakery)
        let order: [AisleCategory] = [.dairy, .bakery]

        let screen = ShoppingItemOrdering.sections([milk, bread], recentlyChecked: [milk.id], preferred: order)
        #expect(screen.map(\.category) == [.dairy, .bakery])

        // The island moves straight on to the next aisle with something left to get.
        let island = ShoppingItemOrdering.sections([milk, bread], recentlyChecked: [], preferred: order)
        #expect(island.map(\.category) == [.bakery])
        #expect(island.first?.items.map(\.id) == [bread.id])
    }

    @Test func sectionsSortRowsWhenAskedAndKeepRouteOrder() {
        let b = ListItem(name: "B", category: .produce, sortOrder: 2)
        let a = ListItem(name: "A", category: .produce, sortOrder: 1)
        let c = ListItem(name: "C", category: .frozen)
        let sections = ShoppingItemOrdering.sections(
            [b, c, a], recentlyChecked: [], preferred: [.frozen, .produce], by: { $0.sortOrder < $1.sortOrder }
        )
        #expect(sections.map(\.category) == [.frozen, .produce])
        #expect(sections.last?.items.map(\.name) == ["A", "B"])
    }

    @Test func aisleProgressCountsOnlyFinishedAisles() {
        let items = [
            ListItem(name: "Milk", category: .dairy, isChecked: true),
            ListItem(name: "Cheese", category: .dairy),
            ListItem(name: "Bread", category: .bakery, isChecked: true),
            ListItem(name: "Peas", category: .frozen),
        ]
        #expect(ShoppingLiveActivity.completedAisles(items) == 1)
        #expect(ShoppingLiveActivity.completedAisles([ListItem]()) == 0)
    }

    @Test func mergedRowCompletesAfterOneIslandTapPerSource() throws {
        let (_, context) = try makeContext()
        let weekly = ClearList(name: "Weekly", listType: .grocery)
        let party = ClearList(name: "Party", listType: .grocery)
        context.insert(weekly)
        context.insert(party)
        for list in [weekly, party] {
            let milk = ListItem(name: "Milk")
            milk.list = list
            context.insert(milk)
        }
        let session = CombinedShoppingSession(lists: [weekly, party])

        func milkRow() throws -> CombinedItem { try #require(session.allItems.first { $0.name == "Milk" }) }
        /// What a Live Activity tap does: queue the opposite of the row's shown state for its target.
        func tapIsland() throws {
            let row = try milkRow()
            let ids = row.liveActivityIDs
            let target = try #require(row.sourceItems.first { $0.id.uuidString == ids.item })
            #expect(target.list?.id.uuidString == ids.list)
            let toggle = ToggleQueueItem(listID: ids.list, itemID: ids.item, targetChecked: !row.isChecked, requestedAt: .now)
            #expect(ExtensionItemMutation.apply(toggle, to: target))
        }

        try tapIsland()
        #expect(try milkRow().isChecked == false)
        #expect(try milkRow().sourceItems.filter(\.isChecked).count == 1)
        try tapIsland()
        #expect(try milkRow().isChecked)
        // Checked rows untick one source per tap, the reverse way.
        try tapIsland()
        #expect(try milkRow().isChecked == false)
    }
}

// MARK: - Receipt review rows

@MainActor
@Suite struct Round2ReceiptReviewTests {
    private func row(_ name: String, price: Double) -> EditableReceiptItem {
        EditableReceiptItem(name: name, unitPrice: price, confidence: 1, needsReview: false)
    }

    @Test func aWriteAfterRemovalIsDroppedNotMisdirected() {
        var items = [row("Milk", price: 1), row("Bread", price: 2), row("Eggs", price: 3)]
        let removed = items[1]
        var edited = removed
        edited.name = "Late keystroke"

        ReceiptReviewEditing.remove(&items, id: removed.id)
        // A focused field commits after its row is gone: nothing else may change.
        #expect(!ReceiptReviewEditing.update(&items, id: removed.id, to: edited))
        #expect(items.map(\.name) == ["Milk", "Eggs"])

        var eggs = items[1]
        eggs.quantity = 4
        #expect(ReceiptReviewEditing.update(&items, id: eggs.id, to: eggs))
        #expect(items[1].quantity == 4)
        #expect(items[0].quantity == 1)
    }

    @Test func priceDeltasNeedAFiniteMedianAndAFivePercentMove() {
        var milk = row("Milk", price: 1.10)
        milk.normalizedName = "milk"
        var bread = row("Bread", price: 1.02)
        bread.normalizedName = "bread"
        var broken = row("Broken", price: .infinity)
        broken.normalizedName = "broken"
        let deltas = ReceiptReviewEditing.priceDeltas(
            [milk, bread, broken], medians: ["milk": 1.00, "bread": 1.00, "broken": 1.00]
        )
        #expect(deltas.keys.sorted() == [milk.id])
        #expect(abs((deltas[milk.id] ?? 0) - 10) < 0.000_1)
        #expect(ReceiptReviewEditing.priceDeltas([milk], medians: ["milk": 0]).isEmpty)
    }
}

// MARK: - Receipt parsing

@MainActor
@Suite struct Round2ReceiptParsingTests {
    @Test func absurdQuantitiesAreClampedNotTrapped() {
        let receipt = ReceiptScannerService.parse(lines: lines([
            "99999999999999999999999 x MILK 2.00",   // beyond Int: parsed as 1
            "5000 x BREAD 5.00",
        ]))
        let quantities = Dictionary(uniqueKeysWithValues: receipt.items.map { ($0.name, $0.quantity) })
        #expect(quantities["MILK"] == 1)
        #expect(quantities["BREAD"] == ReceiptQuantity.range.upperBound)
        #expect(receipt.items.allSatisfy { ReceiptQuantity.range.contains($0.quantity) })
    }

    @Test func overlongPriceDigitsAreNotInfinite() {
        let digits = String(repeating: "9", count: 400)
        let receipt = ReceiptScannerService.parse(lines: lines(["MILK \(digits).00", "BREAD 1.20", "TOTAL \(digits).00"]))
        #expect(receipt.items.map(\.name) == ["BREAD"])
        #expect(receipt.total.map(\.isFinite) ?? true)
        #expect(receipt.items.allSatisfy { $0.totalPrice.isFinite && $0.unitPrice.isFinite })
    }

    @Test func futureDatesBecomeToday() {
        let receipt = ReceiptScannerService.parse(lines: lines(["TESCO", "01/02/2099", "MILK 1.00"]))
        #expect(receipt.receiptDate <= .now)

        let now = Date(timeIntervalSince1970: 1_800_000_000)
        #expect(ClaudeReceiptService.receiptDate(from: "2099-01-01", now: now) == now)
        #expect(ClaudeReceiptService.receiptDate(from: nil, now: now) == now)
        let past = ClaudeReceiptService.receiptDate(from: "2026-03-01", now: now)
        #expect(past < now)
        #expect(ReceiptDates.clamped(now.addingTimeInterval(60), now: now) == now)
    }

    @Test func aiJSONIsSanitisedBeforeReview() throws {
        let json = """
        {"storeName": "Tesco", "date": "2099-12-31", "total": 1e300, "subtotal": 3.5,
         "items": [
           {"name": "Milk", "quantity": 1000000000000, "unitPrice": 1.2, "totalPrice": 2.4, "confidence": 7},
           {"name": "Absurd", "quantity": 1, "totalPrice": 1e300},
           {"name": "Bread", "totalPrice": 1.1}
         ]}
        """
        let receipt = try ClaudeReceiptService.parseReceiptJSON(json)
        #expect(receipt.items.map(\.name) == ["Milk", "Bread"])
        #expect(receipt.items.first?.quantity == ReceiptQuantity.range.upperBound)
        #expect(receipt.items.first?.confidence == 1)
        #expect(receipt.receiptDate <= .now)
        #expect(receipt.subtotal == 3.5)
        // The absurd total is dropped and recomputed from the kept lines.
        #expect(receipt.total == 3.5)
    }

    @Test func personalKeyRetriesOnlyQuotaAndServerFailures() {
        #expect(ClaudeReceiptService.shouldRetryWithPersonalKey(after: SupabaseError.rateLimited("Daily limit")))
        #expect(ClaudeReceiptService.shouldRetryWithPersonalKey(after: SupabaseError.httpError(statusCode: 429, message: "")))
        #expect(ClaudeReceiptService.shouldRetryWithPersonalKey(after: SupabaseError.httpError(statusCode: 503, message: "")))
        #expect(!ClaudeReceiptService.shouldRetryWithPersonalKey(after: SupabaseError.httpError(statusCode: 401, message: "")))
        #expect(!ClaudeReceiptService.shouldRetryWithPersonalKey(after: SupabaseError.decodingFailed("bad")))
        #expect(!ClaudeReceiptService.shouldRetryWithPersonalKey(after: URLError(.notConnectedToInternet)))
    }

    @Test func pdfPagesRenderAtABoundedSize() {
        #expect(ReceiptPDF.renderScale(for: CGSize(width: 595, height: 842)) == 2)
        let poster = ReceiptPDF.renderScale(for: CGSize(width: 14_400, height: 14_400)) ?? 0
        #expect(poster * 14_400 <= ReceiptPDF.maxPixelDimension)
        #expect(ReceiptPDF.renderScale(for: .zero) == nil)
        #expect(ReceiptPDF.renderScale(for: CGSize(width: CGFloat.nan, height: 10)) == nil)
    }
}

// MARK: - Receipt photo detection

@MainActor
@Suite struct Round2ReceiptPhotoTests {
    @Test func theChosenCurrencyCountsAsACurrencyMarker() {
        let euro = ReceiptPhotoDetector.currencyMarkers(code: "EUR", symbol: "€")
        #expect(ReceiptPhotoDetector.looksLikeReceipt(["TOTAL €12.00", "VAT 2.00", "CARD PAYMENT"], currencyMarkers: euro))
        #expect(ReceiptPhotoDetector.looksLikeReceipt(["TOTAL 12.00 EUR", "VAT 2.00", "CARD"], currencyMarkers: euro))

        // "US$" is printed as a bare "$" on receipts.
        let dollar = ReceiptPhotoDetector.currencyMarkers(code: "USD", symbol: "US$")
        #expect(dollar.contains("$"))
        #expect(ReceiptPhotoDetector.looksLikeReceipt(["TOTAL $12.00", "TAX 1.00", "CARD"], currencyMarkers: dollar))

        // Pounds always count; text with no currency never does.
        #expect(ReceiptPhotoDetector.looksLikeReceipt(["TOTAL £12.00", "VAT 2.00", "CARD"], currencyMarkers: euro))
        #expect(!ReceiptPhotoDetector.looksLikeReceipt(["TOTAL 12.00", "VAT 2.00", "CARD"], currencyMarkers: euro))
        #expect(!ReceiptPhotoDetector.currencyMarkers(code: "CHF", symbol: "CHF").contains(""))
    }
}

// MARK: - Currency

@Suite struct Round2CurrencyTests {
    @Test func fractionDigitsFollowTheCurrency() async {
        await MainActor.run {
            #expect(CurrencyFormat.fractionDigits(for: "GBP") == 2)
            #expect(CurrencyFormat.fractionDigits(for: "JPY") == 0)
            #expect(CurrencyFormat.fractionDigits(for: "BHD") == 3)
            #expect(!CurrencyFormat.string(150, fractionDigits: CurrencyFormat.fractionDigits(for: "JPY"), code: "JPY")
                .contains(".00"))
        }
    }

    @Test func lookupCacheIsSafeUnderConcurrentUse() {
        let cache = CurrencyLookupCache<Int>()
        let computed = OneShotFlag()
        DispatchQueue.concurrentPerform(iterations: 2_000) { index in
            let key = "k\(index % 7)"
            let value = cache.value(for: key) { index % 7 }
            if value != index % 7 { _ = computed.claim() }
        }
        // Every reader got its key's value; nothing crashed or mixed keys up.
        #expect(computed.claim())
    }
}

// MARK: - Analytics

@MainActor
@Suite struct Round2AnalyticsTests {
    @Test func savingsLinesAreNotPurchasesButStillInTheTotal() throws {
        let (_, context) = try makeContext()
        let receipt = addReceipt(context, total: 2.50, items: [
            ("Milk", 1, 1.50, nil),
            ("Milk", 1, -0.50, -0.50),         // multibuy saving
            ("Coupon", 1, 0, 0),
            ("Bread", 1, 1.50, nil),
        ])
        try context.save()
        let receipts = [receipt]

        #expect(AnalyticsService.totalSpend(receipts) == 2.50)
        #expect(AnalyticsService.topItems(receipts).map(\.name).sorted() == ["bread", "milk"])
        let milk = try #require(AnalyticsService.itemStats(receipts, normalizedName: "milk"))
        #expect(milk.purchaseCount == 1)
        #expect(milk.minPrice == 1.50)
        #expect(AnalyticsService.categoryBreakdown(receipts).first?.amount == 3.00)
        #expect(AnalyticsService.itemStats(receipts, normalizedName: "coupon") == nil)
        #expect(BuyAgainSheet.newItems(from: receipt.items, excludingListNames: []).map(\.name).sorted() == ["Bread", "Milk"])
        #expect(BasketCost.latestPrices(in: receipts)["milk"]?.price == 1.50)
    }

    @Test func malformedSyncedValuesStayFiniteEverywhere() throws {
        let (_, context) = try makeContext()
        let receipt = addReceipt(context, total: .infinity, items: [
            ("Milk", Int.max, 1.00, 2.00),
            ("Bread", 1, .infinity, 1.00),
            ("Eggs", 1, 2.00, .infinity),
        ])
        try context.save()
        let receipts = [receipt]

        #expect(AnalyticsService.spendOverTime(receipts, interval: .day).allSatisfy { $0.amount.isFinite })
        #expect(AnalyticsService.storeComparison(receipts).allSatisfy { $0.totalSpend.isFinite })
        #expect(AnalyticsService.categoryBreakdown(receipts).allSatisfy { $0.percentage.isFinite && $0.amount.isFinite })
        let milk = try #require(AnalyticsService.itemStats(receipts, normalizedName: "milk"))
        #expect(milk.averageQuantity == Double(ReceiptQuantity.range.upperBound))
    }

    @Test func mediansForEveryNameComeFromOnePass() throws {
        let (_, context) = try makeContext()
        let now = Date.now
        addReceipt(context, on: now.addingTimeInterval(-86_400), items: [("Milk", 1, 1.00, nil), ("Bread", 1, 2.00, nil)])
        addReceipt(context, on: now.addingTimeInterval(-2 * 86_400), items: [("Milk", 1, 1.20, nil), ("Bread", 1, -1, -1)])
        addReceipt(context, on: now.addingTimeInterval(-3 * 86_400), items: [("Milk", 1, 1.40, nil)])
        // Older than six months: ignored.
        addReceipt(context, on: now.addingTimeInterval(-400 * 86_400), items: [("Bread", 1, 9.00, nil)])
        try context.save()

        let medians = AnalyticsService.recentMedianPrices(for: ["milk", "bread", "eggs"], in: context, now: now)
        #expect(medians == ["milk": 1.20])
        #expect(AnalyticsService.recentMedianPrice(for: "milk", in: context) == 1.20)
        #expect(AnalyticsService.recentMedianPrices(for: [], in: context).isEmpty)
    }

    @Test func itemLookupResolvesToTheBestContainingName() {
        let names = ["semi skimmed milk": 3, "milk chocolate": 1, "oat milk": 5, "chicken breast": 2]
        #expect(AnalyticsService.bestNameMatch(for: "Milk ", in: names) == "milk chocolate")    // starts with it
        #expect(AnalyticsService.bestNameMatch(for: "milk", in: names.merging(["milk": 1]) { $1 }) == "milk")
        #expect(AnalyticsService.bestNameMatch(for: "skimmed", in: names) == "semi skimmed milk")
        #expect(AnalyticsService.bestNameMatch(for: "chick", in: names) == "chicken breast")
        #expect(AnalyticsService.bestNameMatch(for: "lk", in: ["oat milk": 5, "semi skimmed milk": 3]) == "oat milk")
        #expect(AnalyticsService.bestNameMatch(for: "tofu", in: names) == nil)
        #expect(AnalyticsService.bestNameMatch(for: "  ", in: names) == nil)
    }

    @Test func checkOffNamesMatchByContainment() throws {
        let (_, context) = try makeContext()
        for name in ["semi skimmed milk", "semi skimmed milk", "oat milk", "bread"] {
            context.insert(PurchaseHistory(itemName: name, quantity: 1, unit: "each", listName: "Weekly"))
        }
        context.insert(PurchaseHistory(itemName: "milk powder", quantity: 1, unit: "each"))   // legacy receipt row
        try context.save()
        let counts = AnalyticsService.checkOffNameCounts(containing: "Milk", in: context)
        #expect(counts == ["semi skimmed milk": 2, "oat milk": 1])
    }

    @Test func allPeriodIncludesFutureDatedReceipts() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        #expect(TimePeriod.all.range(endingAt: now).end == .distantFuture)
        #expect(TimePeriod.oneMonth.range(endingAt: now).end == now)
    }

    @Test func budgetSuggestionIgnoresMalformedTotals() throws {
        let (_, context) = try makeContext()
        context.insert(Receipt(storeName: "A", receiptDate: .now, total: .infinity))
        context.insert(Receipt(storeName: "B", receiptDate: .now.addingTimeInterval(-60), total: 40))
        context.insert(Receipt(storeName: "C", receiptDate: .now.addingTimeInterval(-120), total: 50))
        try context.save()
        #expect(AnalyticsService.suggestedBudget(in: context) == 45)
    }

    @Test func loyaltyRatesRejectNonFiniteValues() {
        let card = LoyaltyCard(cardName: "Card", storeName: "Shop", pointsPerPound: .nan, pointValue: .infinity)
        #expect(card.estimatedPoints(for: 10) == 0)
        #expect(card.estimatedValue(for: 10) == 0)
        let normal = LoyaltyCard(cardName: "Card", storeName: "Shop", pointsPerPound: 2, pointValue: 0.5)
        #expect(normal.estimatedPoints(for: 10) == 20)
        #expect(normal.estimatedValue(for: 10) == 0.1)
        #expect(normal.estimatedPoints(for: .infinity) == 0)
    }

    @Test func purchaseHistoryIgnoresBrokenQuantities() throws {
        let (_, context) = try makeContext()
        for quantity in [2.0, .infinity, 1e300, 2.0, 2.0] {
            context.insert(PurchaseHistory(itemName: "milk", quantity: quantity, unit: "pints", listName: "Weekly"))
        }
        try context.save()
        let defaults = try #require(PurchaseHistoryService.resolvedDefaults(for: "Milk", in: context))
        #expect(defaults.quantity == 2)
        #expect(defaults.unit == "pints")
        #expect(PurchaseHistoryService.usableQuantity(.nan) == nil)
        #expect(PurchaseHistoryService.usableQuantity(-1) == nil)
    }

    @Test func nanQuantitiesNeverReachASuggestion() {
        let records = [Double.nan, .nan, 3, -.infinity].map {
            PurchaseHistory(itemName: "milk", quantity: $0, unit: "pints", listName: "Weekly")
        }
        #expect(PurchaseHistoryService.averageQuantity(records) == 3)
        #expect(PurchaseHistoryService.averageQuantity(Array(records.prefix(2))) == nil)
    }

    @Test func resolvedDefaultsAreFiniteWhenEveryQuantityIsNaN() throws {
        let (_, context) = try makeContext()
        for _ in 0..<4 {
            context.insert(PurchaseHistory(itemName: "eggs", quantity: .nan, unit: "box", listName: "Weekly"))
        }
        let defaults = try #require(PurchaseHistoryService.resolvedDefaults(for: "Eggs", in: context))
        #expect(defaults.quantity == 1)
        #expect(defaults.unit == "box")
        #expect(PurchaseHistoryService.suggestedQuantity(for: "Eggs", in: context) == nil)
    }
}

// MARK: - Nutrition

@MainActor
@Suite struct Round2NutritionTests {
    @Test func openFoodFactsNumbersAreBoundedAtDecode() throws {
        let json = """
        {"products": [{"product_name": "Odd", "nova_group": "9",
          "nutriments": {"energy-kcal_100g": "nan", "proteins_100g": "inf", "fat_100g": 1e308,
                         "carbohydrates_100g": -4, "sugars_100g": "12.5", "salt_100g": 0.3}}]}
        """
        let product = try #require(try JSONDecoder().decode(OpenFoodFactsSearchResponse.self, from: Data(json.utf8)).products.first)
        let n = try #require(product.nutriments)
        #expect(n.energyKcal100g == nil)
        #expect(n.proteins100g == nil)
        #expect(n.fat100g == nil)
        #expect(n.carbohydrates100g == nil)
        #expect(n.sugars100g == 12.5)
        #expect(n.salt100g == 0.3)
        #expect(product.novaGroup == nil)
    }

    @Test func nutritionTotalsStayIntConvertibleWithPoisonedRows() throws {
        let (_, context) = try makeContext()
        UserDefaults.standard.set(NutritionService.cacheVersion, forKey: NutritionService.cacheVersionKey)
        // Rows written before decode-time bounds existed.
        context.insert(NutritionCache(normalizedItemName: "milk", caloriesPer100g: 1e308, proteinPer100g: .infinity,
                                      fatPer100g: 3, carbsPer100g: -.infinity, nutriScore: .b))
        let receipt = addReceipt(context, items: [("Milk", Int.max, 1.00, 2.00)])
        try context.save()

        let report = try #require(AnalyticsService.nutritionReport([receipt], in: context))
        let summary = report.summary
        for value in [summary.avgCaloriesPerShop, summary.totalProtein, summary.totalCarbs, summary.totalFat] {
            #expect(value.isFinite)
            #expect(Int(exactly: value.rounded()) != nil)
        }
        #expect(summary.totalFat == 3 * 2 * Double(ReceiptQuantity.range.upperBound))
        #expect(report.categoryNutrition.allSatisfy { $0.caloriePercentage.isFinite })
        #expect(NutritionCache.plausible(.nan, max: 100) == nil)
        #expect(NutritionCache.plausible(50, max: 100) == 50)
    }

    @Test func expiredRowIsKeptUntilARefetchSucceeds() async throws {
        let (_, context) = try makeContext()
        UserDefaults.standard.set(NutritionService.cacheVersion, forKey: NutritionService.cacheVersionKey)
        let old = Date.now.addingTimeInterval(-40 * 86_400)
        context.insert(NutritionCache(normalizedItemName: "round2 oats", caloriesPer100g: 370, fetchedAt: old))
        try context.save()

        // Offline: the stale row is served and stays stored.
        let offline = await NutritionService.fetchNutrition(for: "Round2 Oats", in: context) { _ in
            throw URLError(.notConnectedToInternet)
        }
        #expect(offline?.caloriesPer100g == 370)
        #expect(try context.fetchCount(FetchDescriptor<NutritionCache>()) == 1)

        // A successful refetch replaces it: still exactly one row for the name.
        let body = #"{"products": [{"product_name": "Oats", "nutriments": {"energy-kcal_100g": 380}}]}"#
        let fresh = await NutritionService.fetchNutrition(for: "Round2 Oats", in: context) { url in
            (Data(body.utf8), HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }
        #expect(fresh?.caloriesPer100g == 380)
        let rows = try context.fetch(FetchDescriptor<NutritionCache>())
        #expect(rows.count == 1)
        #expect(rows.first?.caloriesPer100g == 380)
        #expect(rows.first?.isExpired == false)
    }
}

// MARK: - Layout

@MainActor
@Suite struct Round2LayoutTests {
    @Test func flowLayoutNeverUsesAnInfiniteSize() {
        let wide = FlowLayout.usableSize(CGSize(width: CGFloat.infinity, height: 30), maxWidth: 320)
        #expect(wide == CGSize(width: 320, height: 30))
        let nan = FlowLayout.usableSize(CGSize(width: CGFloat.nan, height: CGFloat.nan), maxWidth: .infinity)
        #expect(nan.width.isFinite && nan.height.isFinite)
        #expect(FlowLayout.usableSize(CGSize(width: 40, height: 20), maxWidth: 320) == CGSize(width: 40, height: 20))
    }
}
