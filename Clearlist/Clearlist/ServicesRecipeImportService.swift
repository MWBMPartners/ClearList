//
//  ServicesRecipeImportService.swift
//  Clearlist
//
//  Fetches recipe URLs and parses Schema.org Recipe JSON-LD
//  structured data. No third-party dependencies.
//

import Foundation

// MARK: - Parsed Recipe Result

struct ParsedRecipe {
    let name: String
    let imageURL: String?
    let servings: String?
    let prepTime: String?
    let cookTime: String?
    let ingredients: [String]
    let instructions: [String]
    let sourceURL: String
}

// MARK: - Import Error

enum RecipeImportError: LocalizedError {
    case invalidURL
    case fetchFailed(Error)
    case noRecipeFound
    case parsingFailed

    var errorDescription: String? {
        switch self {
        case .invalidURL:         return "The URL is not valid."
        case .fetchFailed(let e): return "Could not fetch the page: \(e.localizedDescription)"
        case .noRecipeFound:      return "No recipe data found on this page."
        case .parsingFailed:      return "Could not parse the recipe data."
        }
    }
}

// MARK: - Recipe Import Service

struct RecipeImportService {

    /// Cached compiled regex for JSON-LD extraction — compiled once, reused across imports.
    private static let jsonLDRegex: NSRegularExpression? = {
        let pattern = #"<script[^>]*type\s*=\s*["']application/ld\+json["'][^>]*>([\s\S]*?)</script>"#
        return try? NSRegularExpression(pattern: pattern, options: .caseInsensitive)
    }()

    /// Fetch a URL and extract Schema.org Recipe JSON-LD data.
    static func importRecipe(from urlString: String) async throws -> ParsedRecipe {
        guard let url = URL(string: urlString) else {
            throw RecipeImportError.invalidURL
        }

        var request = URLRequest(url: url, timeoutInterval: 20)
        request.setValue(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1",
            forHTTPHeaderField: "User-Agent"
        )

        let (data, _): (Data, URLResponse)
        do {
            (data, _) = try await URLSession.shared.data(for: request)
        } catch {
            throw RecipeImportError.fetchFailed(error)
        }

        guard let html = String(data: data, encoding: .utf8) else {
            throw RecipeImportError.parsingFailed
        }

        let jsonLDBlocks = extractJSONLD(from: html)

        for block in jsonLDBlocks {
            if let recipe = parseRecipeFromJSONLD(block, sourceURL: urlString) {
                return recipe
            }
        }

        throw RecipeImportError.noRecipeFound
    }

    // MARK: - JSON-LD Extraction

    private static func extractJSONLD(from html: String) -> [String] {
        guard let regex = jsonLDRegex else { return [] }

        var blocks: [String] = []
        let nsString = html as NSString
        let results = regex.matches(in: html, range: NSRange(location: 0, length: nsString.length))

        for match in results {
            if match.numberOfRanges >= 2 {
                let content = nsString.substring(with: match.range(at: 1))
                    .trimmingCharacters(in: .whitespacesAndNewlines)
                if !content.isEmpty {
                    blocks.append(content)
                }
            }
        }

        return blocks
    }

    // MARK: - JSON-LD Parsing

    private static func parseRecipeFromJSONLD(_ jsonString: String, sourceURL: String) -> ParsedRecipe? {
        guard let data = jsonString.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) else {
            return nil
        }

        // Handle direct Recipe object
        if let dict = json as? [String: Any] {
            if let recipe = extractRecipe(from: dict, sourceURL: sourceURL) {
                return recipe
            }
            // Handle @graph array
            if let graph = dict["@graph"] as? [[String: Any]] {
                for node in graph {
                    if let recipe = extractRecipe(from: node, sourceURL: sourceURL) {
                        return recipe
                    }
                }
            }
        }

        // Handle top-level array
        if let array = json as? [[String: Any]] {
            for dict in array {
                if let recipe = extractRecipe(from: dict, sourceURL: sourceURL) {
                    return recipe
                }
                if let graph = dict["@graph"] as? [[String: Any]] {
                    for node in graph {
                        if let recipe = extractRecipe(from: node, sourceURL: sourceURL) {
                            return recipe
                        }
                    }
                }
            }
        }

        return nil
    }

    private static func extractRecipe(from dict: [String: Any], sourceURL: String) -> ParsedRecipe? {
        guard let type = dict["@type"] else { return nil }

        let isRecipe: Bool
        if let typeString = type as? String {
            isRecipe = typeString == "Recipe"
        } else if let typeArray = type as? [String] {
            isRecipe = typeArray.contains("Recipe")
        } else {
            isRecipe = false
        }

        guard isRecipe else { return nil }
        guard let name = dict["name"] as? String else { return nil }

        let ingredients = (dict["recipeIngredient"] as? [String]) ?? []
        guard !ingredients.isEmpty else { return nil }

        let instructions = parseInstructions(dict["recipeInstructions"])

        let imageURL: String? = {
            if let str = dict["image"] as? String { return str }
            if let obj = dict["image"] as? [String: Any] { return obj["url"] as? String }
            if let arr = dict["image"] as? [Any] {
                if let first = arr.first as? String { return first }
                if let first = arr.first as? [String: Any] { return first["url"] as? String }
            }
            return nil
        }()

        let servings: String? = {
            if let str = dict["recipeYield"] as? String { return str }
            if let arr = dict["recipeYield"] as? [String] { return arr.first }
            if let num = dict["recipeYield"] as? Int { return "\(num)" }
            return nil
        }()

        return ParsedRecipe(
            name: name,
            imageURL: imageURL,
            servings: servings,
            prepTime: formatISODuration(dict["prepTime"] as? String),
            cookTime: formatISODuration(dict["cookTime"] as? String),
            ingredients: ingredients,
            instructions: instructions,
            sourceURL: sourceURL
        )
    }

    // MARK: - Helpers

    private static func parseInstructions(_ value: Any?) -> [String] {
        if let arr = value as? [String] { return arr }
        if let str = value as? String { return [str] }
        if let steps = value as? [[String: Any]] {
            return steps.compactMap { step in
                if let text = step["text"] as? String { return text }
                if let name = step["name"] as? String { return name }
                return nil
            }
        }
        return []
    }

    /// Convert ISO 8601 duration (e.g., "PT30M", "PT1H15M") to human-readable string.
    private static func formatISODuration(_ iso: String?) -> String? {
        guard let iso = iso, iso.hasPrefix("PT") else { return iso }
        let str = String(iso.dropFirst(2))

        var hours = 0
        var minutes = 0

        if let hRange = str.range(of: #"(\d+)H"#, options: .regularExpression) {
            let numStr = str[hRange].dropLast()
            hours = Int(numStr) ?? 0
        }
        if let mRange = str.range(of: #"(\d+)M"#, options: .regularExpression) {
            let numStr = str[mRange].dropLast()
            minutes = Int(numStr) ?? 0
        }

        if hours > 0 && minutes > 0 { return "\(hours)h \(minutes)m" }
        if hours > 0 { return "\(hours)h" }
        if minutes > 0 { return "\(minutes)m" }
        return nil
    }
}
