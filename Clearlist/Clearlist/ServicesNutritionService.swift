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

struct OpenFoodFactsProductResponse: Decodable {
    let status: Int
    let product: OpenFoodFactsProduct?
}

struct OpenFoodFactsProduct: Decodable {
    let code: String?
    let productName: String?
    let brands: String?
    let nutriscoreGrade: String?
    let novaGroup: Int?
    let nutriments: OpenFoodFactsNutriments?
    let imageSmallUrl: String?

    enum CodingKeys: String, CodingKey {
        case code
        case productName = "product_name"
        case brands
        case nutriscoreGrade = "nutriscore_grade"
        case novaGroup = "nova_group"
        case nutriments
        case imageSmallUrl = "image_small_url"
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        code = try? c.decodeIfPresent(String.self, forKey: .code)
        productName = try? c.decodeIfPresent(String.self, forKey: .productName)
        brands = try? c.decodeIfPresent(String.self, forKey: .brands)
        nutriscoreGrade = try? c.decodeIfPresent(String.self, forKey: .nutriscoreGrade)
        novaGroup = c.lenientDouble(forKey: .novaGroup).flatMap { Int(exactly: $0) }
        nutriments = try? c.decodeIfPresent(OpenFoodFactsNutriments.self, forKey: .nutriments)
        imageSmallUrl = try? c.decodeIfPresent(String.self, forKey: .imageSmallUrl)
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
        energyKcal100g = c.lenientDouble(forKey: .energyKcal100g)
        proteins100g = c.lenientDouble(forKey: .proteins100g)
        fat100g = c.lenientDouble(forKey: .fat100g)
        saturatedFat100g = c.lenientDouble(forKey: .saturatedFat100g)
        carbohydrates100g = c.lenientDouble(forKey: .carbohydrates100g)
        sugars100g = c.lenientDouble(forKey: .sugars100g)
        fiber100g = c.lenientDouble(forKey: .fiber100g)
        salt100g = c.lenientDouble(forKey: .salt100g)
    }
}

private extension KeyedDecodingContainer {
    /// Open Food Facts returns some numeric fields as strings on older products;
    /// one odd field must not fail the whole search response.
    func lenientDouble(forKey key: Key) -> Double? {
        let value = (try? decodeIfPresent(Double.self, forKey: key))
            ?? (try? decodeIfPresent(String.self, forKey: key)).flatMap { Double($0) }
        return value.flatMap { $0.isFinite ? $0 : nil }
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

    func waitForSlot() async {
        while true {
            let now = Date.now
            timestamps = timestamps.filter { now.timeIntervalSince($0) < window }
            if timestamps.count < maxRequests {
                timestamps.append(now)
                return
            }
            let oldest = timestamps.first!
            let waitTime = window - now.timeIntervalSince(oldest) + 0.1
            try? await Task.sleep(for: .seconds(waitTime))
        }
    }
}

// MARK: - Nutrition Service

struct NutritionService {

    private static let baseURL = "https://world.openfoodfacts.org/api/v2"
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
            "User-Agent": "Clearlist iOS App - github.com/clearlist"
        ]
        return URLSession(configuration: config)
    }()

    // MARK: - Public API

    /// Fetches nutrition data for an item name, checking cache first.
    static func fetchNutrition(for itemName: String, in context: ModelContext) async -> NutritionCache? {
        let normalized = itemName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty else { return nil }

        // Check cache
        if let cached = lookupCache(for: normalized, in: context) {
            if !cached.isExpired { return cached.isEmptyResult ? nil : cached }
            context.delete(cached)
        }

        // Rate limit then fetch
        await rateLimiter.waitForSlot()

        guard let url = searchURL(for: normalized) else { return nil }

        do {
            let (data, httpResponse) = try await session.data(from: url)
            // Server errors must not be cached as "no nutrition data".
            guard (httpResponse as? HTTPURLResponse)?.statusCode == 200 else { return nil }
            let response = try JSONDecoder().decode(OpenFoodFactsSearchResponse.self, from: data)

            // Pick the most relevant product that has calorie data
            guard let product = response.products.first(where: { $0.nutriments?.energyKcal100g != nil }) else {
                // Cache empty result to avoid re-fetching
                let empty = NutritionCache(normalizedItemName: normalized, isEmptyResult: true)
                context.insert(empty)
                return nil
            }

            let cache = mapProductToCache(product, normalizedItemName: normalized)
            context.insert(cache)
            return cache
        } catch {
            // Network error — don't cache, allow retry
            return nil
        }
    }

    /// Fetches nutrition data by barcode.
    static func fetchNutritionByBarcode(_ barcode: String, in context: ModelContext) async -> NutritionCache? {
        let trimmed = barcode.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        purgeStaleCacheIfNeeded(in: context)

        // Check cache by barcode
        let descriptor = FetchDescriptor<NutritionCache>(
            predicate: #Predicate<NutritionCache> { $0.barcode == trimmed }
        )
        if let cached = try? context.fetch(descriptor).first {
            if !cached.isExpired { return cached.isEmptyResult ? nil : cached }
            context.delete(cached)
        }

        await rateLimiter.waitForSlot()

        guard let url = URL(string: "\(baseURL)/product/\(trimmed).json") else { return nil }

        do {
            let (data, httpResponse) = try await session.data(from: url)
            // Server errors must not be cached as "no nutrition data".
            guard (httpResponse as? HTTPURLResponse)?.statusCode == 200 else { return nil }
            let response = try JSONDecoder().decode(OpenFoodFactsProductResponse.self, from: data)

            guard let product = response.product, product.nutriments != nil else {
                let empty = NutritionCache(
                    normalizedItemName: trimmed,
                    barcode: trimmed,
                    isEmptyResult: true
                )
                context.insert(empty)
                return nil
            }

            let name = product.productName?.lowercased().trimmingCharacters(in: .whitespacesAndNewlines) ?? trimmed
            let cache = mapProductToCache(product, normalizedItemName: name)
            cache.barcode = trimmed
            context.insert(cache)
            return cache
        } catch {
            return nil
        }
    }

    /// Fetches nutrition for all items on a receipt (background batch).
    /// The receipt can be deleted during the lookups, so its lines are read up front
    /// and the result is written only if it is still in the context.
    static func fetchNutritionForReceipt(_ receipt: Receipt, in context: ModelContext) async {
        guard ListViewSafety.isAvailable(receipt, in: context) else { return }
        let lines = receipt.items.map { (name: $0.normalizedName, quantity: $0.quantity) }
        var totalCalories: Double = 0
        var hasAnyData = false

        for line in lines where !line.name.isEmpty {
            let calories: Double?
            if let existing = lookupCache(for: line.name, in: context), !existing.isExpired {
                calories = existing.isEmptyResult ? nil : existing.caloriesPer100g
            } else {
                calories = await fetchNutrition(for: line.name, in: context)?.caloriesPer100g
            }

            if let calories {
                // Estimate: 200g default serving × quantity
                totalCalories += calories * 2.0 * Double(line.quantity)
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
