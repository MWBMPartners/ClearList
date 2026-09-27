//
//  Cycle1AnalyticsTests.swift
//  ClearlistTests
//
//  Analytics aggregation, CSV export, EAN-13 encoding, packing list planning
//  and Open Food Facts request/cache handling.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private func makeContext() throws -> (ModelContainer, ModelContext) {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    let container = try ModelContainer(
        for: Receipt.self, ReceiptItem.self, PurchaseHistory.self, NutritionCache.self,
        configurations: config
    )
    return (container, ModelContext(container))
}

/// Local-time date; receipts are stored at local midnight unless a time is given.
private func date(_ year: Int, _ month: Int, _ day: Int, hour: Int = 0, minute: Int = 0) -> Date {
    Calendar.current.date(from: DateComponents(year: year, month: month, day: day, hour: hour, minute: minute))!
}

@discardableResult
private func addReceipt(
    _ context: ModelContext,
    store: String = "Tesco",
    on receiptDate: Date,
    items: [(name: String, quantity: Int, unitPrice: Double)]
) -> Receipt {
    let receipt = Receipt(
        storeName: store,
        receiptDate: receiptDate,
        total: items.reduce(0) { $0 + Double($1.quantity) * $1.unitPrice }
    )
    context.insert(receipt)
    for line in items {
        let item = ReceiptItem(
            name: line.name,
            normalizedName: ReceiptScannerService.publicNormalizeName(line.name),
            quantity: line.quantity,
            unitPrice: line.unitPrice
        )
        context.insert(item)
        receipt.items.append(item)
    }
    return receipt
}

// MARK: - Analytics aggregation

@MainActor
@Suite struct Cycle1AnalyticsServiceTests {

    @Test func receiptOnTheFirstBelongsOnlyToItsOwnMonth() throws {
        let (_, context) = try makeContext()
        addReceipt(context, on: date(2026, 3, 1), items: [("Milk", 1, 10)])
        addReceipt(context, on: date(2026, 2, 14), items: [("Bread", 1, 5)])
        try context.save()

        let february = AnalyticsService.totalSpend(AnalyticsService.fetchReceipts(from: date(2026, 2, 1), to: date(2026, 3, 1), in: context))
        let march = AnalyticsService.totalSpend(AnalyticsService.fetchReceipts(from: date(2026, 3, 1), to: date(2026, 4, 1), in: context))
        #expect(february == 5)
        #expect(march == 10)
    }

    @Test func itemStatsSumLineTotalsAndRankStoresByUnitPrice() throws {
        let (_, context) = try makeContext()
        // Tesco: 3 × £1.00 (line £3.00). Aldi: 1 × £1.20 (line £1.20).
        addReceipt(context, store: "Tesco", on: date(2026, 1, 5), items: [("Semi Skimmed Milk 2pt", 3, 1.00)])
        addReceipt(context, store: "Aldi", on: date(2026, 1, 12), items: [("Semi Skimmed Milk", 1, 1.20)])
        try context.save()

        let key = ReceiptScannerService.publicNormalizeName("semi skimmed milk 2pt")
        let stats = try #require(AnalyticsService.itemStats(normalizedName: key, in: context))
        #expect(abs(stats.totalSpend - 4.20) < 0.000_1)
        #expect(stats.purchaseCount == 2)
        #expect(stats.cheapestStore == "Tesco")
        #expect(AnalyticsService.itemStats(normalizedName: "oat milk", in: context) == nil)
    }

    @Test func allTimePriceChangesSplitAtTheReceiptsMidpoint() throws {
        let (_, context) = try makeContext()
        addReceipt(context, on: date(2025, 1, 10), items: [("Butter", 1, 2.00), ("Eggs", 1, 3.00)])
        addReceipt(context, on: date(2025, 6, 10), items: [("Butter", 1, 2.50), ("Eggs", 1, 3.05)])
        try context.save()

        let changes = AnalyticsService.priceChanges(AnalyticsService.fetchReceipts(from: .distantPast, to: .now, in: context))
        #expect(changes.map(\.name) == ["butter"])
        #expect(abs((changes.first?.changePercent ?? 0) - 25) < 0.000_1)
    }

    @Test func priceChangesNeedTwoDistinctDates() throws {
        let (_, context) = try makeContext()
        addReceipt(context, on: date(2025, 3, 3), items: [("Butter", 1, 2.00)])
        addReceipt(context, on: date(2025, 3, 3), items: [("Butter", 1, 3.00)])
        try context.save()

        #expect(AnalyticsService.priceChanges(AnalyticsService.fetchReceipts(from: .distantPast, to: .now, in: context)).isEmpty)
    }

    @Test func topItemsCountReceiptOccurrencesNotQuantities() throws {
        let (_, context) = try makeContext()
        addReceipt(context, on: date(2026, 1, 3), items: [("Bananas", 6, 0.20), ("Milk", 1, 1.10)])
        addReceipt(context, on: date(2026, 1, 10), items: [("Milk", 1, 1.10)])
        try context.save()

        let top = AnalyticsService.topItems(AnalyticsService.fetchReceipts(from: .distantPast, to: .now, in: context))
        #expect(top.map(\.name) == ["milk", "bananas"])
        #expect(top.map(\.count) == [2, 1])
        #expect(abs((top.last?.totalSpend ?? 0) - 1.20) < 0.000_1)
    }

    @Test func shoppingFrequencyIgnoresReceiptDerivedHistory() throws {
        let (_, context) = try makeContext()
        for day in [2, 9] {
            context.insert(PurchaseHistory(itemName: "Milk", quantity: 1, unit: "each",
                                           purchasedAt: date(2026, 1, day), listName: "Weekly Shop"))
        }
        for day in [2, 9, 16] {
            context.insert(PurchaseHistory(itemName: "Milk", quantity: 1, unit: "each",
                                           purchasedAt: date(2026, 1, day), listName: nil))
        }
        addReceipt(context, store: "Tesco", on: date(2026, 1, 2), items: [("Milk", 2, 1.10)])
        try context.save()

        let receipts = AnalyticsService.fetchReceipts(from: .distantPast, to: .now, in: context)
        let frequency = AnalyticsService.checkOffFrequency(receipts, from: .distantPast, to: .now, in: context)
        let milk = try #require(frequency.first)
        #expect(frequency.count == 1)
        #expect(milk.checkOffCount == 2)
        #expect(milk.averageDaysBetween == 7)
        #expect(milk.averagePrice == 1.10)
        #expect(milk.cheapestStore == "Tesco")

        let detail = try #require(AnalyticsService.checkOffItemDetail(normalizedName: "milk", receipts: receipts, in: context))
        #expect(detail.checkOffCount == 2)
    }

    @Test func loyaltyValueIsAlreadyInPounds() {
        let card = LoyaltyCard(cardName: "Clubcard", storeName: "Tesco", pointsPerPound: 1, pointValue: 1)
        #expect(card.estimatedPoints(for: 100) == 100)
        #expect(card.estimatedValue(for: 100) == 1.0)
    }
}

// MARK: - CSV export

@MainActor
@Suite struct Cycle1ExportTests {

    @Test func csvEscapeQuotesSeparatorsQuotesAndLineBreaks() {
        #expect(ExportService.csvEscape("Milk") == "Milk")
        #expect(ExportService.csvEscape("Milk, 2pt") == "\"Milk, 2pt\"")
        #expect(ExportService.csvEscape("6\" sub") == "\"6\"\" sub\"")
        #expect(ExportService.csvEscape("line\nbreak") == "\"line\nbreak\"")
        #expect(ExportService.csvEscape("carriage\rreturn") == "\"carriage\rreturn\"")
        #expect(ExportService.csvEscape("windows\r\nbreak") == "\"windows\r\nbreak\"")
    }

    @Test func csvDateUsesTheLocalCalendarDay() {
        #expect(ExportService.csvDate(date(2026, 6, 15)) == "2026-06-15")
        #expect(ExportService.csvDate(date(2026, 6, 15, hour: 23, minute: 59)) == "2026-06-15")
        #expect(ExportService.csvDate(date(2026, 12, 31)) == "2026-12-31")
    }

    @Test func dayRangeCoversWholeFirstAndLastDays() {
        let range = ExportService.dayRange(from: date(2026, 3, 1, hour: 14, minute: 30), to: date(2026, 3, 31, hour: 9))
        #expect(range.start == date(2026, 3, 1))
        #expect(range.end == date(2026, 4, 1))
    }

    @Test func exportIncludesReceiptsOnTheBoundaryDays() throws {
        let (_, context) = try makeContext()
        addReceipt(context, on: date(2026, 3, 1), items: [("First Day", 1, 1)])
        addReceipt(context, on: date(2026, 3, 31, hour: 20), items: [("Last Day", 1, 1)])
        addReceipt(context, on: date(2026, 4, 1), items: [("Next Month", 1, 1)])
        addReceipt(context, on: date(2026, 2, 28, hour: 23), items: [("Last Month", 1, 1)])
        try context.save()

        let data = ExportService.exportItemPrices(
            from: date(2026, 3, 1, hour: 14, minute: 30),
            to: date(2026, 3, 31, hour: 9),
            in: context
        )
        let rows = String(decoding: data, as: UTF8.self).split(separator: "\n").dropFirst()
        #expect(rows.count == 2)
        #expect(rows.contains { $0.hasPrefix("First Day,2026-03-01,") })
        #expect(rows.contains { $0.hasPrefix("Last Day,2026-03-31,") })
    }
}

// MARK: - EAN-13

@MainActor
@Suite struct Cycle1EAN13Tests {

    @Test func encodesKnownEAN13BitPattern() throws {
        let modules = try #require(EAN13.modules(for: "4006381333931"))
        let expected = "101"
            + "0001101" + "0100111" + "0101111" + "0111101" + "0001001" + "0110011"  // 0L 0G 6L 3L 8G 1G
            + "01010"
            + "1000010" + "1000010" + "1000010" + "1110100" + "1000010" + "1100110"  // 3 3 3 9 3 1 (R)
            + "101"
        #expect(modules.count == 95)
        #expect(modules.map { $0 ? "1" : "0" }.joined() == expected)
    }

    @Test func checkDigitMatchesTheStandard() {
        #expect(EAN13.checkDigit(for: [4, 0, 0, 6, 3, 8, 1, 3, 3, 3, 9, 3]) == 1)
        #expect(EAN13.checkDigit(for: [5, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 0]) == 0)
        #expect(EAN13.modules(for: "5012345678900")?.count == 95)
    }

    @Test func rejectsCodesThatAreNotValidEAN13() {
        #expect(EAN13.modules(for: "4006381333932") == nil)      // wrong check digit
        #expect(EAN13.modules(for: "400638133393") == nil)       // 12 digits
        #expect(EAN13.modules(for: "634004012345678901") == nil) // 18-digit member number
        #expect(EAN13.modules(for: "40063813339A1") == nil)
        #expect(EAN13.modules(for: "") == nil)
    }
}

// MARK: - Packing lists

@MainActor
@Suite struct Cycle1PackingListTests {

    private func quantity(_ name: String, in items: [PackingListGenerator.PackItem]) -> Double? {
        items.first { $0.name == name }?.quantity
    }

    @Test func overlappingGroupsListEachItemOnce() {
        let cruise = PackingListGenerator.items(days: 7, weather: .warm, tripType: .cruise)
        #expect(cruise.filter { $0.name == "Swimsuit" }.count == 1)

        let ski = PackingListGenerator.items(days: 4, weather: .arctic, tripType: .ski)
        #expect(ski.filter { $0.name == "Hand Warmers" }.count == 1)
        #expect(ski.filter { $0.name == "Neck Gaiter" }.count == 1)
        #expect(Set(ski.map { $0.name.lowercased() }).count == ski.count)
    }

    @Test func dedupeKeepsFirstNameWithLargestQuantity() {
        let items = PackingListGenerator.deduplicated([
            .init("Socks", quantity: 2), .init("Hat"), .init("socks", quantity: 5), .init("SOCKS", quantity: 1),
        ])
        #expect(items == [.init("Socks", quantity: 5), .init("Hat")])
    }

    @Test func underwearAndSocksScaleWithTripLength() {
        let weekend = PackingListGenerator.items(days: 2, weather: .mild, tripType: .city)
        #expect(quantity("Underwear", in: weekend) == 3)
        #expect(quantity("Socks", in: weekend) == 3)

        let fortnight = PackingListGenerator.items(days: 14, weather: .mild, tripType: .city)
        #expect(quantity("Underwear", in: fortnight) == 10)
        #expect(quantity("Laundry Bag", in: fortnight) == 1)
    }

    @Test func daysAreClampedToOneThroughSixty() {
        let huge = PackingListGenerator.items(days: 100_000, weather: .mild, tripType: .general)
        #expect(quantity("T-Shirts", in: huge) == 30)
        #expect(quantity("Pants", in: huge) == 20)

        let negative = PackingListGenerator.items(days: -3, weather: .mild, tripType: .general)
        #expect(quantity("T-Shirts", in: negative) == 2)
        #expect(quantity("Underwear", in: negative) == 2)
        #expect(quantity("Laundry Bag", in: negative) == nil)
    }
}

// MARK: - Open Food Facts

@MainActor
@Suite struct Cycle1NutritionServiceTests {

    @Test func searchUsesFullTextEndpointAndEncodesTheTerm() throws {
        let url = try #require(NutritionService.searchURL(for: "m&s semi skimmed milk"))
        let components = try #require(URLComponents(url: url, resolvingAgainstBaseURL: false))
        let query = Dictionary(uniqueKeysWithValues: (components.queryItems ?? []).map { ($0.name, $0.value ?? "") })
        #expect(components.path == "/cgi/search.pl")
        #expect(query["search_terms"] == "m&s semi skimmed milk")
        #expect(query["search_simple"] == "1")
        #expect(query["action"] == "process")
        #expect(query["json"] == "1")
        #expect(components.host == "uk.openfoodfacts.org")
        #expect(query["tagtype_0"] == nil)
        #expect(query["fields"]?.contains("nutriments") == true)
        #expect(url.absoluteString.contains("m%26s"))
    }

    @Test func stalePoisonedCacheIsPurgedOnce() throws {
        let (_, context) = try makeContext()
        let suiteName = "Cycle1NutritionServiceTests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }

        context.insert(NutritionCache(normalizedItemName: "banana", caloriesPer100g: 271, productName: "White Ciabattin"))
        context.insert(NutritionCache(normalizedItemName: "chicken", caloriesPer100g: 271, productName: "White Ciabattin"))
        try context.save()

        NutritionService.purgeStaleCacheIfNeeded(in: context, defaults: defaults)
        #expect(try context.fetchCount(FetchDescriptor<NutritionCache>()) == 0)
        #expect(defaults.integer(forKey: NutritionService.cacheVersionKey) == NutritionService.cacheVersion)

        context.insert(NutritionCache(normalizedItemName: "banana", caloriesPer100g: 89, productName: "Bananas"))
        NutritionService.purgeStaleCacheIfNeeded(in: context, defaults: defaults)
        #expect(try context.fetchCount(FetchDescriptor<NutritionCache>()) == 1)
    }

    @Test func receiptNutritionComesFromCacheAndSkipsDeletedReceipts() async throws {
        let (_, context) = try makeContext()
        // Mark the cache current so the one-time purge doesn't drop these rows.
        UserDefaults.standard.set(NutritionService.cacheVersion, forKey: NutritionService.cacheVersionKey)
        context.insert(NutritionCache(normalizedItemName: "bananas", caloriesPer100g: 90))
        context.insert(NutritionCache(normalizedItemName: "milk", isEmptyResult: true))
        let receipt = addReceipt(context, on: date(2026, 5, 1), items: [("Bananas", 2, 1.00), ("Milk", 1, 1.10)])
        let deleted = addReceipt(context, on: date(2026, 5, 2), items: [("Bananas", 1, 1.00)])
        try context.save()
        context.delete(deleted)
        try context.save()

        await NutritionService.fetchNutritionForReceipt(receipt, in: context)
        #expect(receipt.estimatedTotalCalories == 360)   // 90 kcal/100g × 200g × 2
        #expect(receipt.nutritionDataAvailable)

        await NutritionService.fetchNutritionForReceipt(deleted, in: context)
        #expect(try context.fetchCount(FetchDescriptor<Receipt>()) == 1)
    }

    @Test func searchResponseToleratesStringNumbersAndMissingFields() throws {
        let json = """
        {"count": "2", "products": [
          {"code": "1", "product_name": "Bananas", "nova_group": "1",
           "nutriments": {"energy-kcal_100g": "89", "proteins_100g": 1.1, "fat_100g": "n/a"}},
          {"product_name": "Unknown"}
        ]}
        """
        let response = try JSONDecoder().decode(OpenFoodFactsSearchResponse.self, from: Data(json.utf8))
        #expect(response.products.count == 2)
        let banana = response.products[0]
        #expect(banana.novaGroup == 1)
        #expect(banana.nutriments?.energyKcal100g == 89)
        #expect(banana.nutriments?.proteins100g == 1.1)
        #expect(banana.nutriments?.fat100g == nil)
        #expect(response.products[1].nutriments == nil)
    }
}
