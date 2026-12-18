//
//  ServicesNutritionService.swift
//  Clearlist
//
//  Fetches nutritional data from Open Food Facts API.
//  Caches results in NutritionCache (SwiftData) with a 30-day TTL.
//

import Foundation
import SwiftData

// MARK: - API Response Types

struct OpenFoodFactsSearchResponse: Decodable {
    let products: [OpenFoodFactsProduct]
}

struct OpenFoodFactsProduct: Decodable {
    let code: String?
    let productName: String?
    let brands: String?
    let nutriscoreGrade: String?
    let novaGroup: Int?
    let nutriments: OpenFoodFactsNutriments?

    enum CodingKeys: String, CodingKey {
        case code
        case productName = "product_name"
        case brands
        case nutriscoreGrade = "nutriscore_grade"
        case novaGroup = "nova_group"
        case nutriments
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        code = try? c.decodeIfPresent(String.self, forKey: .code)
        productName = try? c.decodeIfPresent(String.self, forKey: .productName)
        brands = try? c.decodeIfPresent(String.self, forKey: .brands)
        nutriscoreGrade = try? c.decodeIfPresent(String.self, forKey: .nutriscoreGrade)
        novaGroup = c.lenientDouble(forKey: .novaGroup, max: 4).flatMap { Int(exactly: $0) }
        nutriments = try? c.decodeIfPresent(OpenFoodFactsNutriments.self, forKey: .nutriments)
    }
}

struct OpenFoodFactsNutriments: Decodable {
    let energyKcal100g: Double?
    let proteins100g: Double?
    let fat100g: Double?
    let saturatedFat100g: Double?
    let carbohydrates100g: Double?
    let sugars100g: Double?
    let fiber100g: Double?
    let salt100g: Double?

    enum CodingKeys: String, CodingKey {
        case energyKcal100g = "energy-kcal_100g"
        case proteins100g = "proteins_100g"
        case fat100g = "fat_100g"
        case saturatedFat100g = "saturated-fat_100g"
        case carbohydrates100g = "carbohydrates_100g"
        case sugars100g = "sugars_100g"
        case fiber100g = "fiber_100g"
        case salt100g = "salt_100g"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let kcal = NutritionCache.maxCaloriesPer100g, grams = NutritionCache.maxGramsPer100g
        energyKcal100g = c.lenientDouble(forKey: .energyKcal100g, max: kcal)
        proteins100g = c.lenientDouble(forKey: .proteins100g, max: grams)
        fat100g = c.lenientDouble(forKey: .fat100g, max: grams)
        saturatedFat100g = c.lenientDouble(forKey: .saturatedFat100g, max: grams)
        carbohydrates100g = c.lenientDouble(forKey: .carbohydrates100g, max: grams)
        sugars100g = c.lenientDouble(forKey: .sugars100g, max: grams)
        fiber100g = c.lenientDouble(forKey: .fiber100g, max: grams)
        salt100g = c.lenientDouble(forKey: .salt100g, max: grams)
    }
}

private extension KeyedDecodingContainer {
    /// Open Food Facts returns some numeric fields as strings on older products ("nan" and
    /// "inf" included); one odd field must not fail the whole search response. Only finite
    /// values in `0...max` survive, so nothing derived from them can overflow or trap.
    func lenientDouble(forKey key: Key, max limit: Double) -> Double? {
        let value = (try? decodeIfPresent(Double.self, forKey: key))
            ?? (try? decodeIfPresent(String.self, forKey: key)).flatMap { Double($0) }
        return NutritionCache.plausible(value, max: limit)
    }
}

// MARK: - Rate Limiter

private actor RateLimiter {
    private var timestamps: [Date] = []
    private let maxRequests: Int
    private let window: TimeInterval

    init(maxRequests: Int = 10, windowSeconds: TimeInterval = 60) {
        self.maxRequests = maxRequests
        self.window = windowSeconds
    }

    /// Waits for a request slot; false when the waiting task was cancelled.
    @discardableResult
    func waitForSlot() async -> Bool {
        while true {
            let now = Date.now
            timestamps = timestamps.filter { now.timeIntervalSince($0) < window }
            guard let oldest = timestamps.first, timestamps.count >= maxRequests else {
                timestamps.append(now)
                return true
            }
            let waitTime = max(0.1, window - now.timeIntervalSince(oldest) + 0.1)
            // A cancelled sleep returns at once: without this check the loop would spin.
            do { try await Task.sleep(for: .seconds(waitTime)) } catch { return false }
        }
    }
}

// MARK: - Nutrition Service

struct NutritionService {

    /// The uk. subdomain scopes results to UK products; the anonymous API rejects
    /// explicit country tag filters (`tagtype_0=countries`) with HTTP 503.
    private static let searchEndpoint = "https://uk.openfoodfacts.org/cgi/search.pl"
    private static let rateLimiter = RateLimiter()

    /// Bumped when cached rows must be discarded. Version 2 drops rows fetched from the
    /// v2 search endpoint, which ignored `search_terms` and cached one product for every item.
    static let cacheVersion = 2
    static let cacheVersionKey = "clearlist.nutritionCacheVersion"

    private static let session: URLSession = {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 15
        config.httpAdditionalHeaders = [
            "User-Agent": "ClearList iOS App - github.com/clearlist"
        ]
        return URLSession(configuration: config)
    }()

    // MARK: - Public API

    /// Fetches nutrition data for an item name, checking cache first.
    static func fetchNutrition(for itemName: String, in context: ModelContext) async -> NutritionCache? {
        await fetchNutrition(for: itemName, in: context) { try await session.data(from: $0) }
    }

    /// `load` performs the search request (injected by tests).
    static func fetchNutrition(
        for itemName: String,
        in context: ModelContext,
        load: (URL) async throws -> (Data, URLResponse)
    ) async -> NutritionCache? {
        let normalized = itemName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty else { return nil }

        // Check cache. An expired row stays until a refetch succeeds: offline, the stale
        // figures are better than none (and the analytics never lose a row to a timeout).
        let expired: NutritionCache?
        if let cached = lookupCache(for: normalized, in: context) {
            if !cached.isExpired { return cached.isEmptyResult ? nil : cached }
            expired = cached
        } else {
            expired = nil
        }
        /// The expired row, if still stored after the awaits below, for a failed refetch.
        func fallback() -> NutritionCache? {
            guard let expired, ListViewSafety.isAvailable(expired, in: context), !expired.isEmptyResult else { return nil }
            return expired
        }

        // Rate limit then fetch
        // Open Food Facts gets the generic product name ("semi skimmed milk"), never the printed line ("TESCO FINEST SEMI SKIM 2L"):
        // a third party sees what the product is, not what a shop's till printed (GDPR sweep DEV-08). The cache stays keyed by the item name.
        let searchTerm = ProductName.canonical(normalized)
        guard await rateLimiter.waitForSlot(), let url = searchURL(for: searchTerm.isEmpty ? normalized : searchTerm) else { return fallback() }

        do {
            let (data, httpResponse) = try await load(url)
            // Server errors must not be cached as "no nutrition data".
            guard (httpResponse as? HTTPURLResponse)?.statusCode == 200 else { return fallback() }
            let response = try JSONDecoder().decode(OpenFoodFactsSearchResponse.self, from: data)

            // Pick the most relevant product that has calorie data
            let product = response.products.first { $0.nutriments?.energyKcal100g != nil }
            let fresh = product.map { mapProductToCache($0, normalizedItemName: normalized) }
                ?? NutritionCache(normalizedItemName: normalized, isEmptyResult: true)  // avoids re-fetching
            replaceCache(named: normalized, with: fresh, in: context)
            return fresh.isEmptyResult ? nil : fresh
        } catch {
            // Network or decoding error — keep what we had, allow retry
            return fallback()
        }
    }

    /// Swaps every stored row for `name` (the expired one, and any a concurrent lookup
    /// wrote meanwhile) for `fresh`, so one name never has two rows.
    private static func replaceCache(named name: String, with fresh: NutritionCache, in context: ModelContext) {
        let descriptor = FetchDescriptor<NutritionCache>(
            predicate: #Predicate<NutritionCache> { $0.normalizedItemName == name }
        )
        for row in (try? context.fetch(descriptor)) ?? [] { context.delete(row) }
        context.insert(fresh)
    }

    /// Fetches nutrition for all items on a receipt (background batch).
    /// The receipt can be deleted during the lookups, so its lines are read up front
    /// and the result is written only if it is still in the context.
    static func fetchNutritionForReceipt(_ receipt: Receipt, in context: ModelContext) async {
        guard ListViewSafety.isAvailable(receipt, in: context) else { return }
        let lines = receipt.items.filter(\.isPurchaseLine).map { (name: $0.normalizedName, quantity: $0.safeQuantity) }
        var totalCalories: Double = 0
        var hasAnyData = false

        for line in lines where !line.name.isEmpty {
            // Served from the cache when fresh; only misses reach the network.
            if let entry = await fetchNutrition(for: line.name, in: context), entry.caloriesPer100g != nil {
                // Estimate: 200g default serving × quantity (bounded figures keep it finite)
                totalCalories += entry.plausibleCalories * 2.0 * Double(line.quantity)
                hasAnyData = true
            }
        }

        guard hasAnyData, ListViewSafety.isAvailable(receipt, in: context) else { return }
        receipt.estimatedTotalCalories = totalCalories
        receipt.nutritionDataAvailable = true
    }

    // MARK: - Cache Lookup

    static func lookupCache(for normalizedName: String, in context: ModelContext) -> NutritionCache? {
        purgeStaleCacheIfNeeded(in: context)
        let descriptor = FetchDescriptor<NutritionCache>(
            predicate: #Predicate<NutritionCache> { $0.normalizedItemName == normalizedName }
        )
        return try? context.fetch(descriptor).first
    }

    /// Cached rows for `names`, keyed by name, in one fetch limited to those names.
    static func cachedEntries(for names: Set<String>, in context: ModelContext) -> [String: NutritionCache] {
        guard !names.isEmpty else { return [:] }
        purgeStaleCacheIfNeeded(in: context)
        let wanted = Array(names)
        let descriptor = FetchDescriptor<NutritionCache>(
            predicate: #Predicate<NutritionCache> { wanted.contains($0.normalizedItemName) }
        )
        let rows = (try? context.fetch(descriptor)) ?? []
        return Dictionary(rows.map { ($0.normalizedItemName, $0) }, uniquingKeysWith: { _, last in last })
    }

    /// Deletes every cached row once per device when `cacheVersion` changes.
    static func purgeStaleCacheIfNeeded(in context: ModelContext, defaults: UserDefaults = .standard) {
        guard defaults.integer(forKey: cacheVersionKey) < cacheVersion else { return }
        guard let rows = try? context.fetch(FetchDescriptor<NutritionCache>()) else { return }
        for row in rows { context.delete(row) }
        defaults.set(cacheVersion, forKey: cacheVersionKey)
    }

    // MARK: - Request

    /// Open Food Facts v1 full-text search (the v2 search endpoint ignores `search_terms`),
    /// limited to UK products and to the fields `mapProductToCache` reads.
    static func searchURL(for term: String) -> URL? {
        var components = URLComponents(string: searchEndpoint)
        components?.queryItems = [
            URLQueryItem(name: "search_terms", value: term),
            URLQueryItem(name: "search_simple", value: "1"),
            URLQueryItem(name: "action", value: "process"),
            URLQueryItem(name: "json", value: "1"),
            URLQueryItem(name: "page_size", value: "5"),
            URLQueryItem(name: "fields", value: "code,product_name,brands,nutriscore_grade,nova_group,nutriments"),
        ]
        return components?.url
    }

    // MARK: - Mapping

    private static func mapProductToCache(
        _ product: OpenFoodFactsProduct,
        normalizedItemName: String
    ) -> NutritionCache {
        let n = product.nutriments
        return NutritionCache(
            normalizedItemName: normalizedItemName,
            barcode: product.code,
            caloriesPer100g: n?.energyKcal100g,
            proteinPer100g: n?.proteins100g,
            fatPer100g: n?.fat100g,
            saturatedFatPer100g: n?.saturatedFat100g,
            carbsPer100g: n?.carbohydrates100g,
            sugarsPer100g: n?.sugars100g,
            fiberPer100g: n?.fiber100g,
            saltPer100g: n?.salt100g,
            nutriScore: NutriScore(fromAPI: product.nutriscoreGrade),
            novaGroup: product.novaGroup,
            productName: product.productName,
            brandName: product.brands
        )
    }
}
