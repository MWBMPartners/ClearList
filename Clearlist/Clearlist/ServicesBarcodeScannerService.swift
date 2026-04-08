//
//  ServicesBarcodeScannerService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 26/03/2026.
//
//  Looks up EAN/UPC barcodes against the Open Food Facts API (free, no key).
//  Returns a lightweight result struct that ListDetailView uses to auto-fill
//  an item's name, emoji, and category.
//
//  Open Food Facts API: https://world.openfoodfacts.org/api/v2/product/{barcode}.json
//  Terms: Open Database License (ODbL). Attribution required in UI.

import Foundation
import Combine

// MARK: - Barcode Product Result

struct BarcodeProductResult {
    let barcode: String
    let name: String
    let emoji: String
    let category: AisleCategory
    let brand: String?
    let caloriesPer100g: Double?
    let nutriScore: String?
}

// MARK: - Barcode Scanner Service

struct BarcodeScannerService {

    private static let baseURL = "https://world.openfoodfacts.org/api/v2/product"
    private static let fields  = "product_name,product_name_en,brands,categories_tags,nutriscore_grade,nutriments"

    /// Fetches product info from Open Food Facts for the given EAN/UPC barcode.
    /// Throws `BarcodeScanError.productNotFound` if the barcode isn't in the database.
    static func lookup(barcode: String) async throws -> BarcodeProductResult {
        guard var components = URLComponents(string: "\(baseURL)/\(barcode).json") else {
            throw BarcodeScanError.productNotFound
        }
        components.queryItems = [URLQueryItem(name: "fields", value: fields)]
        guard let url = components.url else { throw BarcodeScanError.productNotFound }

        var request = URLRequest(url: url)
        // OFF requires a non-empty User-Agent so they can track app usage
        request.setValue("ClearList/1.0 (iOS; github.com/xm987/ClearList)", forHTTPHeaderField: "User-Agent")
        request.timeoutInterval = 10

        let (data, response): (Data, URLResponse)
        do {
            (data, response) = try await URLSession.shared.data(for: request)
        } catch {
            throw BarcodeScanError.networkError
        }

        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            throw BarcodeScanError.productNotFound
        }
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let status = json["status"] as? Int, status == 1,
              let product = json["product"] as? [String: Any] else {
            throw BarcodeScanError.productNotFound
        }

        // Product name — prefer English, fall back to generic field
        let rawName = (product["product_name_en"] as? String)?.trimmingCharacters(in: .whitespaces)
            ?? (product["product_name"] as? String)?.trimmingCharacters(in: .whitespaces)
            ?? ""
        guard !rawName.isEmpty else { throw BarcodeScanError.productNotFound }

        let brand       = (product["brands"] as? String)?.components(separatedBy: ",").first?.trimmingCharacters(in: .whitespaces)
        let nutriScore  = product["nutriscore_grade"] as? String
        let nutriments  = product["nutriments"] as? [String: Any]
        let calories    = nutriments?["energy-kcal_100g"] as? Double

        let tags     = product["categories_tags"] as? [String] ?? []
        let category = categoryFromOFFTags(tags, name: rawName)
        let emoji    = EmojiMatchingService.bestEmoji(for: rawName.lowercased())

        return BarcodeProductResult(
            barcode:        barcode,
            name:           rawName,
            emoji:          emoji,
            category:       category,
            brand:          brand,
            caloriesPer100g: calories,
            nutriScore:     nutriScore
        )
    }

    // MARK: - Category inference from Open Food Facts taxonomy tags

    /// Maps OFF `categories_tags` (e.g. "en:dairy-products") to the app's `AisleCategory`.
    private static func categoryFromOFFTags(_ tags: [String], name: String) -> AisleCategory {
        let flat = tags.joined(separator: " ").lowercased()

        if flat.contains("vegetable") || flat.contains("fresh-produce") || flat.contains("fruit") { return .produce }
        if flat.contains("meat") || flat.contains("fish") || flat.contains("seafood") || flat.contains("poultry") { return .meatSeafood }
        if flat.contains("dairy") || flat.contains("milk") || flat.contains("cheese") || flat.contains("yogurt") || flat.contains("butter") { return .dairy }
        if flat.contains("bread") || flat.contains("bakery") || flat.contains("pastry") || flat.contains("cake") { return .bakery }
        if flat.contains("frozen") { return .frozen }
        if flat.contains("beverage") || flat.contains("drink") || flat.contains("water") || flat.contains("juice") || flat.contains("soft-drink") { return .beverages }
        if flat.contains("snack") || flat.contains("chip") || flat.contains("biscuit") || flat.contains("chocolate") || flat.contains("crisp") { return .snacks }
        if flat.contains("canned") || flat.contains("pasta") || flat.contains("rice") || flat.contains("sauce") || flat.contains("condiment") || flat.contains("spice") { return .cannedPantry }
        if flat.contains("household") || flat.contains("cleaning") || flat.contains("laundry") { return .cleaning }
        if flat.contains("health") || flat.contains("supplement") || flat.contains("pharmacy") || flat.contains("vitamin") { return .healthPharmacy }

        // Fall back to name-based inference
        return EmojiMatchingService.bestCategory(for: name.lowercased())
    }
}

// MARK: - Errors

enum BarcodeScanError: LocalizedError {
    case productNotFound
    case networkError

    var errorDescription: String? {
        switch self {
        case .productNotFound: return "Product not found. Try searching by name instead."
        case .networkError:    return "Network error. Check your connection and try again."
        }
    }
}
