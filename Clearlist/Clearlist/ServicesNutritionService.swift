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
    let count: Int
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
    private static let rateLimiter = RateLimiter()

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

        guard let encoded = normalized.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let url = URL(string: "\(baseURL)/search?search_terms=\(encoded)&countries_tags=united-kingdom&json=1&page_size=5")
        else { return nil }

        do {
            let (data, httpResponse) = try await session.data(from: url)
            // Server errors must not be cached as "no nutrition data".
            guard (httpResponse as? HTTPURLResponse)?.statusCode == 200 else { return nil }
            let response = try JSONDecoder().decode(OpenFoodFactsSearchResponse.self, from: data)

            // Pick first product that has nutriment data
            guard let product = response.products.first(where: { $0.nutriments != nil }) else {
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
    static func fetchNutritionForReceipt(_ receipt: Receipt, in context: ModelContext) async {
        var totalCalories: Double = 0
        var hasAnyData = false

        for item in receipt.items {
            let normalized = item.normalizedName
            guard !normalized.isEmpty else { continue }

            let cache: NutritionCache?
            if let existing = lookupCache(for: normalized, in: context), !existing.isExpired {
                cache = existing.isEmptyResult ? nil : existing
            } else {
                cache = await fetchNutrition(for: normalized, in: context)
            }

            if let cal = cache?.caloriesPer100g {
                // Estimate: 200g default serving × quantity
                totalCalories += cal * 2.0 * Double(item.quantity)
                hasAnyData = true
            }
        }

        if hasAnyData {
            receipt.estimatedTotalCalories = totalCalories
            receipt.nutritionDataAvailable = true
        }
    }

    // MARK: - Cache Lookup

    static func lookupCache(for normalizedName: String, in context: ModelContext) -> NutritionCache? {
        let descriptor = FetchDescriptor<NutritionCache>(
            predicate: #Predicate<NutritionCache> { $0.normalizedItemName == normalizedName }
        )
        return try? context.fetch(descriptor).first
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
