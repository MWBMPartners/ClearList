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

// MARK: - Barcode Product Result

struct BarcodeProductResult {
    let name: String
    let emoji: String
    let category: AisleCategory
}

// MARK: - Barcode Scanner Service

struct BarcodeScannerService {

    private static let baseURL = "https://world.openfoodfacts.org/api/v2/product"
    private static let fields  = "product_name,product_name_en,categories_tags"

    /// Fetches product info from Open Food Facts for the given EAN/UPC barcode.
    /// Throws `BarcodeScanError.productNotFound` if the barcode isn't in the database.
    static func lookup(barcode: String) async throws -> BarcodeProductResult {
        // Code 128 can carry any text: keep it to one path segment ("/", "?" or
        // "#" in a scanned code must not reshape the request URL).
        let code = barcode.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !code.isEmpty, code.count <= 64,
              let segment = code.addingPercentEncoding(withAllowedCharacters: .alphanumerics),
              var components = URLComponents(string: "\(baseURL)/\(segment).json") else {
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
        return try product(fromResponse: data)
    }

    /// Reads an Open Food Facts product response. Fields are type-checked, never
    /// force-cast: the response is external data.
    static func product(fromResponse data: Data) throws -> BarcodeProductResult {
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              (json["status"] as? NSNumber)?.intValue == 1,
              let product = json["product"] as? [String: Any] else {
            throw BarcodeScanError.productNotFound
        }

        // Product name — prefer English, fall back to the generic field. OFF often
        // sends an empty English name alongside a real generic one.
        func name(_ key: String) -> String? {
            guard let value = (product[key] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines),
                  !value.isEmpty else { return nil }
            return value
        }
        guard let rawName = name("product_name_en") ?? name("product_name") else {
            throw BarcodeScanError.productNotFound
        }

        // OFF's own category wins; the item catalog fills in the emoji and any missing aisle.
        let tags  = (product["categories_tags"] as? [Any])?.compactMap { $0 as? String } ?? []
        let match = CustomEmojiService.resolve(rawName, custom: nil, category: categoryFromOFFTags(tags))

        return BarcodeProductResult(name: rawName, emoji: match.emoji, category: match.category)
    }

    // MARK: - Category inference from Open Food Facts taxonomy tags

    /// Maps OFF `categories_tags` (e.g. "en:dairy-products") to the app's `AisleCategory`;
    /// nil when no tag is recognised.
    static func categoryFromOFFTags(_ tags: [String]) -> AisleCategory? {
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
        return nil
    }
}

// MARK: - Errors

enum BarcodeScanError: LocalizedError {
    case productNotFound
    case networkError

    var errorDescription: String? {
        switch self {
        case .productNotFound: return "Product not found. Try adding it by name instead."
        case .networkError:    return "Network error. Check your connection and try again."
        }
    }
}
