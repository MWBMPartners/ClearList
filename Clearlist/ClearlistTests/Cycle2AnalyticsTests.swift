//
//  Cycle2AnalyticsTests.swift
//  ClearlistTests
//
//  Analytics aggregations over one shared receipt array, name-filtered nutrition
//  cache reads, the save filter behind the Analytics refresh token, aisle-route
//  learning and recipe JSON-LD parsing, plus a benchmark of the analytics refreshes.
//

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

private func date(_ year: Int, _ month: Int, _ day: Int, hour: Int = 0) -> Date {
    Calendar.current.date(from: DateComponents(year: year, month: month, day: day, hour: hour))!
}

@discardableResult
private func addReceipt(
    _ context: ModelContext,
    store: String = "Tesco",
    on receiptDate: Date,
    card: UUID? = nil,
    items: [(name: String, quantity: Int, unitPrice: Double)]
) -> Receipt {
    let receipt = Receipt(
        storeName: store,
        receiptDate: receiptDate,
        total: items.reduce(0) { $0 + Double($1.quantity) * $1.unitPrice },
        loyaltyCardId: card
    )
    context.insert(receipt)
    for line in items {
        let item = ReceiptItem(name: line.name, normalizedName: line.name.lowercased(),
                               category: line.name == "Chicken" ? .meatSeafood : .produce,
                               quantity: line.quantity, unitPrice: line.unitPrice)
        context.insert(item)
        receipt.items.append(item)
    }
    return receipt
}

private final class SaveRecorder: @unchecked Sendable {
    var touched: [Bool] = []
}

// MARK: - Aggregations over one receipt array

@MainActor
@Suite struct Cycle2AnalyticsAggregationTests {

    @Test func overviewSlicesOneArrayIntoMonthLastMonthToDateAndYear() throws {
        let (_, context) = try makeContext()
        let card = LoyaltyCard(cardName: "Clubcard", storeName: "Tesco", pointsPerPound: 2)
        context.insert(card)
        addReceipt(context, on: date(2026, 3, 2), card: card.id, items: [("Milk", 1, 10)])   // this month
        addReceipt(context, on: date(2026, 3, 20), items: [("Milk", 1, 99)])                 // after "now"
        addReceipt(context, on: date(2026, 2, 3), items: [("Milk", 1, 4)])                   // last month, to date
        addReceipt(context, on: date(2026, 2, 20), items: [("Milk", 1, 7)])                  // last month, later
        addReceipt(context, on: date(2026, 1, 15), items: [("Milk", 1, 30)])                 // this year
        addReceipt(context, on: date(2025, 12, 31), items: [("Milk", 1, 50)])                // last year
        try context.save()

        let receipts = AnalyticsService.fetchReceipts(from: .distantPast, to: .distantFuture, in: context)
        let overview = AnalyticsService.overview(receipts, cards: [card], now: date(2026, 3, 10, hour: 12))
        #expect(overview.monthTotal == 10)
        #expect(overview.monthTrips == 1)
        #expect(overview.lastMonthToDateTotal == 4)
        #expect(overview.yearTotal == 51)
        #expect(overview.monthsThisYear == 3)
        #expect(overview.topMonth?.amount == 30)
        #expect(overview.monthlyLoyaltyPoints == 20)
    }

    @Test func inMemoryRangeMatchesTheFetchedHalfOpenRange() throws {
        let (_, context) = try makeContext()
        addReceipt(context, on: date(2026, 3, 1), items: [("Milk", 1, 1)])
        addReceipt(context, on: date(2026, 3, 31, hour: 23), items: [("Milk", 1, 2)])
        addReceipt(context, on: date(2026, 4, 1), items: [("Milk", 1, 4)])
        addReceipt(context, on: date(2026, 2, 28, hour: 23), items: [("Milk", 1, 8)])
        try context.save()

        let all = AnalyticsService.fetchReceipts(from: .distantPast, to: .distantFuture, in: context)
        let sliced = AnalyticsService.receipts(all, from: date(2026, 3, 1), to: date(2026, 4, 1))
        let fetched = AnalyticsService.fetchReceipts(from: date(2026, 3, 1), to: date(2026, 4, 1), in: context)
        #expect(sliced.map(\.total) == [2, 1])
        #expect(sliced.map(\.id) == fetched.map(\.id))
    }

    @Test func nutritionReportMatchesPerFigureRulesAndReadsOnlyNeededCacheRows() throws {
        let (_, context) = try makeContext()
        UserDefaults.standard.set(NutritionService.cacheVersion, forKey: NutritionService.cacheVersionKey)
        context.insert(NutritionCache(normalizedItemName: "apples", caloriesPer100g: 50, proteinPer100g: 1,
                                      fatPer100g: 0, carbsPer100g: 12, nutriScore: .a, novaGroup: 1))
        context.insert(NutritionCache(normalizedItemName: "chicken", caloriesPer100g: 200, proteinPer100g: 25,
                                      fatPer100g: 10, carbsPer100g: 0, nutriScore: .d))
        context.insert(NutritionCache(normalizedItemName: "crisps", isEmptyResult: true))
        context.insert(NutritionCache(normalizedItemName: "unrelated", caloriesPer100g: 999, nutriScore: .e))
        addReceipt(context, on: date(2026, 1, 1), items: [("Apples", 2, 1), ("Chicken", 1, 4), ("Crisps", 1, 1)])
        addReceipt(context, on: date(2026, 1, 8), items: [("Apples", 1, 1)])
        try context.save()

        let entries = NutritionService.cachedEntries(for: ["apples", "crisps", "missing"], in: context)
        #expect(Set(entries.keys) == ["apples", "crisps"])

        let receipts = AnalyticsService.fetchReceipts(from: .distantPast, to: .now, in: context)
        let report = try #require(AnalyticsService.nutritionReport(receipts, in: context))
        // Apples 3 units × 200 g × 50 kcal/100g = 300; chicken 1 × 200 g × 200 = 400.
        #expect(report.summary.avgCaloriesPerShop == 350)
        #expect(report.summary.totalProtein == 3 * 2 + 50)
        #expect(report.summary.nutriScoreDistribution == [.a: 2, .d: 1])
        #expect(report.summary.novaDistribution == [.group1: 2])
        #expect(report.categoryNutrition.map(\.category) == [.meatSeafood, .produce])
        #expect(abs((report.categoryNutrition.first?.caloriePercentage ?? 0) - 400.0 / 7) < 0.000_1)
        #expect(report.leaderboard.best.map(\.name) == ["apples"])
        #expect(report.leaderboard.best.first?.purchaseCount == 3)
        #expect(report.leaderboard.watch.map(\.name) == ["chicken"])
        #expect(AnalyticsService.nutritionReport([], in: context) == nil)
    }

    @Test func checkOffFrequencyRanksBeforeCrossReferencing() throws {
        let (_, context) = try makeContext()
        for (name, count) in [("milk", 3), ("eggs", 2), ("bread", 1)] {
            for day in 0..<count {
                context.insert(PurchaseHistory(itemName: name, quantity: 1, unit: "each",
                                               purchasedAt: date(2026, 1, 1 + day * 7), listName: "Weekly"))
            }
        }
        addReceipt(context, store: "Aldi", on: date(2026, 1, 8), items: [("Milk", 1, 0.90), ("Eggs", 1, 2)])
        addReceipt(context, store: "Tesco", on: date(2026, 1, 15), items: [("Milk", 1, 1.20)])
        try context.save()

        let receipts = AnalyticsService.fetchReceipts(from: .distantPast, to: .now, in: context)
        let top = AnalyticsService.checkOffFrequency(receipts, limit: 2, from: .distantPast, to: .now, in: context)
        #expect(top.map(\.name) == ["milk", "eggs"])
        #expect(top[0].checkOffCount == 3)
        #expect(abs((top[0].averagePrice ?? 0) - 1.05) < 0.000_1)
        #expect(top[0].cheapestStore == "Aldi")
        #expect(top[1].averagePrice == 2)
    }

    @Test func onlySavesOfAnalyticsModelsRefreshTheScreen() throws {
        let (_, context) = try makeContext()
        let recorder = SaveRecorder()
        // queue nil: the block runs synchronously on the saving (main) thread.
        let token = NotificationCenter.default.addObserver(forName: ModelContext.didSave, object: context, queue: nil) { note in
            MainActor.assumeIsolated { recorder.touched.append(AnalyticsService.touchesAnalyticsData(note)) }
        }
        defer { NotificationCenter.default.removeObserver(token) }

        context.insert(ClearList(name: "Weekly"))
        try context.save()
        addReceipt(context, on: date(2026, 1, 1), items: [("Milk", 1, 1)])
        try context.save()

        #expect(recorder.touched == [false, true])
    }
}

// MARK: - Aisle routes and recipes

@MainActor
@Suite struct Cycle2AisleAndRecipeTests {

    @Test func learnedRouteFollowsMajorityOrderWithAverageEdgeStrength() throws {
        let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
        let container = try ModelContainer(for: ShoppingPathRecord.self, LearnedStoreLayout.self, configurations: config)
        let context = ModelContext(container)
        for sequence in [["produce", "dairy", "bakery"], ["produce", "dairy", "bakery"], ["produce", "bakery", "dairy"]] {
            AisleMemoryService.recordPath(storeName: "Weekly Shop", categorySequence: sequence, itemCount: 5, in: context)
        }

        let layout = try #require(AisleMemoryService.learnedLayout(for: "weekly shop", in: context))
        #expect(Array(layout.learnedOrder.prefix(3)) == ["produce", "dairy", "bakery"])
        #expect(Set(layout.learnedOrder) == Set(AisleCategory.defaultOrder.map(\.rawValue)))
        #expect(abs(layout.confidence - (2.0 / 3 + 1 + 1) / 3) < 0.000_1)
        #expect(layout.tripCount == 3)
    }

    @Test func jsonLDRecipeIsFoundAtTopLevelInArraysAndInGraphs() {
        let recipe = #"{"@type": "Recipe", "name": "Soup", "recipeIngredient": ["Leeks", "Stock"]}"#
        let graph = #"{"@context": "https://schema.org", "@graph": [{"@type": "WebPage"}, \#(recipe)]}"#
        let array = #"[{"@type": "Organization"}, {"@graph": [\#(recipe)]}]"#

        for block in [recipe, graph, array] {
            let parsed = RecipeImportService.parseRecipeFromJSONLD(block, sourceURL: "https://example.com")
            #expect(parsed?.name == "Soup")
            #expect(parsed?.ingredients == ["Leeks", "Stock"])
        }
        #expect(RecipeImportService.parseRecipeFromJSONLD(#"{"@type": "Recipe", "name": "Empty"}"#, sourceURL: "") == nil)
        #expect(RecipeImportService.parseRecipeFromJSONLD("not json", sourceURL: "") == nil)
    }
}

// MARK: - Benchmark (500 receipts × 20 items, 100 KB image each)

private let benchNames = (0..<300).map { "item \($0)" }

private func seededContainer() throws -> ModelContainer {
    let (container, context) = try makeContext()
    let calendar = Calendar.current
    let today = calendar.startOfDay(for: .now)
    let card = LoyaltyCard(cardName: "Clubcard", storeName: "Tesco")
    context.insert(card)
    for r in 0..<500 {
        let receipt = Receipt(storeName: ["Tesco", "Aldi", "Lidl"][r % 3],
                              receiptDate: calendar.date(byAdding: .day, value: -(r % 400), to: today)!, total: 0,
                              receiptImageData: Data(repeating: 1, count: 100_000),
                              loyaltyCardId: r.isMultiple(of: 3) ? card.id : nil)
        context.insert(receipt)
        var total = 0.0
        for i in 0..<20 {
            let name = benchNames[(r * 7 + i * 13) % benchNames.count]
            let item = ReceiptItem(name: name, normalizedName: name, quantity: 1 + i % 3,
                                   unitPrice: Double(50 + (r + i) % 200) / 100)
            context.insert(item)
            receipt.items.append(item)
            total += item.totalPrice
        }
        receipt.total = total
    }
    for i in 0..<2000 {
        context.insert(NutritionCache(normalizedItemName: i < 300 ? benchNames[i] : "other \(i)",
                                      caloriesPer100g: Double(i % 400), proteinPer100g: 3, fatPer100g: 2,
                                      carbsPer100g: 10, nutriScore: [.a, .b, .c, .d, .e][i % 5], novaGroup: 1 + i % 4))
        context.insert(PurchaseHistory(itemName: benchNames[i % 200], quantity: 1, unit: "each",
                                       purchasedAt: calendar.date(byAdding: .day, value: -(i % 400), to: today)!,
                                       listName: "Weekly"))
    }
    UserDefaults.standard.set(NutritionService.cacheVersion, forKey: NutritionService.cacheVersionKey)
    try context.save()
    return container
}

/// Best of `runs`, each in a fresh context so every run pays for fetching and faulting.
@MainActor
private func bench(_ label: String, _ container: ModelContainer, runs: Int = 5, _ body: (ModelContext) -> Void) -> Duration {
    let clock = ContinuousClock()
    var best = Duration.seconds(3600)
    for _ in 0..<runs {
        let context = ModelContext(container)
        best = min(best, clock.measure { body(context) })
    }
    print("[bench] \(label): \(best)")
    return best
}

@MainActor
@Suite(.serialized) struct Cycle2AnalyticsBenchmark {
    /// Each refresh below includes one receipt fetch; in AnalyticsView the array is the
    /// view's `@Query` result, so a refresh performs no receipt fetch at all.
    @Test func refreshesUseOneReceiptArray() throws {
        let container = try seededContainer()
        let now = Date.now
        let yearAgo = Calendar.current.date(byAdding: .year, value: -1, to: now)!
        let cards = try ModelContext(container).fetch(FetchDescriptor<LoyaltyCard>())

        let overview = bench("overview (1 fetch)", container) { context in
            let receipts = AnalyticsService.fetchReceipts(from: .distantPast, to: now, in: context)
            _ = AnalyticsService.overview(receipts, cards: cards, now: now)
        }
        let nutrition = bench("nutrition 1Y (1 receipt + 2 filtered cache fetches)", container) { context in
            let receipts = AnalyticsService.fetchReceipts(from: yearAgo, to: now, in: context)
            _ = AnalyticsService.nutritionReport(receipts, in: context)
            _ = AnalyticsService.nutriScoreTrend(receipts, interval: .weekOfYear, in: context)
        }
        let items = bench("items 1Y (1 receipt + 1 history fetch)", container) { context in
            let receipts = AnalyticsService.fetchReceipts(from: yearAgo, to: now, in: context)
            _ = AnalyticsService.topItems(receipts, limit: 10)
            _ = AnalyticsService.checkOffFrequency(receipts, limit: 10, from: yearAgo, to: now, in: context)
        }

        let context = ModelContext(container)
        let all = AnalyticsService.fetchReceipts(from: .distantPast, to: .distantFuture, in: context)
        _ = AnalyticsService.itemStats(all, normalizedName: "item 1")   // fault once, as the @Query array is
        let lookup = bench("item lookup keystroke (0 receipt + 1 history fetch)", container) { _ in
            let stats = AnalyticsService.itemStats(all, normalizedName: "item 5")
            _ = stats.map { AnalyticsService.itemPriceHistory(AnalyticsService.receipts(all, from: yearAgo, to: now), normalizedName: $0.name) }
            _ = AnalyticsService.checkOffItemDetail(normalizedName: "item 5", receipts: all, in: context)
        }

        // Before (same data, old code): overview 0.209 s, nutrition 2.792 s, items 1.302 s,
        // lookup keystroke 1.313 s. Loose bounds keep this meaningful but not flaky.
        #expect(overview < .milliseconds(209))
        #expect(nutrition < .milliseconds(2792))
        #expect(items < .milliseconds(1302))
        #expect(lookup < .milliseconds(1313))
    }
}
