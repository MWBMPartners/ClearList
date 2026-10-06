//
//  ModelsNutritionCache.swift
//  Clearlist
//
//  Caches nutritional data from Open Food Facts API.
//  Keyed by normalizedItemName for lookup from ListItem/ReceiptItem.
//

import Foundation
import SwiftData

@Model
final class NutritionCache {
    var id: UUID = UUID()

    /// Lowercase, trimmed item name used as the primary lookup key.
    var normalizedItemName: String = ""
    /// Open Food Facts product code of the matched product.
    var barcode: String?

    // Per-100g macros
    var caloriesPer100g: Double?
    var proteinPer100g: Double?
    var fatPer100g: Double?
    var saturatedFatPer100g: Double?
    var carbsPer100g: Double?
    var sugarsPer100g: Double?
    var fiberPer100g: Double?
    var saltPer100g: Double?

    // Scores (stored as raw values for #Predicate compatibility)
    var nutriScoreRaw: String = "unknown"
    var novaGroup: Int?

    // Product metadata
    var productName: String?
    var brandName: String?

    // Cache management
    var fetchedAt: Date = Date()
    /// If true, the API returned no usable data. Avoids re-fetching.
    var isEmptyResult: Bool = false

    // MARK: - Computed

    var nutriScore: NutriScore {
        NutriScore(rawValue: nutriScoreRaw) ?? .unknown
    }

    var nova: NOVAGroup? {
        novaGroup.flatMap { NOVAGroup(rawValue: $0) }
    }

    /// Cache expires after 30 days.
    var isExpired: Bool {
        Date.now.timeIntervalSince(fetchedAt) > 30 * 24 * 60 * 60
    }

    // MARK: - Plausible Values

    /// Food tops out near 900 kcal and 100 g of anything per 100 g. Values outside these
    /// bounds (or not finite) are misreads; they are dropped at decode and read as 0 here,
    /// so totals built from them stay finite whatever an older or synced row holds.
    static let maxCaloriesPer100g = 1_000.0
    static let maxGramsPer100g = 100.0

    static func plausible(_ value: Double?, max limit: Double) -> Double? {
        guard let value, value.isFinite, value >= 0, value <= limit else { return nil }
        return value
    }

    var plausibleCalories: Double { Self.plausible(caloriesPer100g, max: Self.maxCaloriesPer100g) ?? 0 }
    var plausibleProtein: Double { Self.plausible(proteinPer100g, max: Self.maxGramsPer100g) ?? 0 }
    var plausibleCarbs: Double { Self.plausible(carbsPer100g, max: Self.maxGramsPer100g) ?? 0 }
    var plausibleFat: Double { Self.plausible(fatPer100g, max: Self.maxGramsPer100g) ?? 0 }

    // MARK: - Init

    init(
        normalizedItemName: String,
        barcode: String? = nil,
        caloriesPer100g: Double? = nil,
        proteinPer100g: Double? = nil,
        fatPer100g: Double? = nil,
        saturatedFatPer100g: Double? = nil,
        carbsPer100g: Double? = nil,
        sugarsPer100g: Double? = nil,
        fiberPer100g: Double? = nil,
        saltPer100g: Double? = nil,
        nutriScore: NutriScore = .unknown,
        novaGroup: Int? = nil,
        productName: String? = nil,
        brandName: String? = nil,
        isEmptyResult: Bool = false,
        fetchedAt: Date = .now
    ) {
        self.id = UUID()
        self.normalizedItemName = normalizedItemName
        self.barcode = barcode
        self.caloriesPer100g = caloriesPer100g
        self.proteinPer100g = proteinPer100g
        self.fatPer100g = fatPer100g
        self.saturatedFatPer100g = saturatedFatPer100g
        self.carbsPer100g = carbsPer100g
        self.sugarsPer100g = sugarsPer100g
        self.fiberPer100g = fiberPer100g
        self.saltPer100g = saltPer100g
        self.nutriScoreRaw = nutriScore.rawValue
        self.novaGroup = novaGroup
        self.productName = productName
        self.brandName = brandName
        self.isEmptyResult = isEmptyResult
        self.fetchedAt = fetchedAt
    }
}
