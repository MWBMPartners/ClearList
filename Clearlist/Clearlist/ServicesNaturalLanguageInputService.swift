//
//  ServicesNaturalLanguageInputService.swift
//  Clearlist
//
//  AI-powered natural language input: parses free-form text like
//  "stuff for tacos for 4 people" into categorized, quantified item lists.
//
//  Uses the same routing as ClaudeReceiptService:
//    1. Supabase Edge Function (authenticated)
//    2. User's own Anthropic API key (direct)
//
//  Falls back to simple comma/newline splitting if no AI is available.
//

import Foundation

// MARK: - Parsed NL Item

struct ParsedNLItem: Identifiable, Codable {
    var id = UUID()
    var name: String
    var quantity: Double
    var unit: String
    var category: String
    var emoji: String

    enum CodingKeys: String, CodingKey {
        case name, quantity, unit, category, emoji
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = UUID()
        self.name = try c.decode(String.self, forKey: .name)
        self.quantity = try c.decodeIfPresent(Double.self, forKey: .quantity) ?? 1
        self.unit = try c.decodeIfPresent(String.self, forKey: .unit) ?? "each"
        self.category = try c.decodeIfPresent(String.self, forKey: .category) ?? "other"
        self.emoji = try c.decodeIfPresent(String.self, forKey: .emoji) ?? "📦"
    }

    init(name: String, quantity: Double = 1, unit: String = "each", category: String = "other", emoji: String = "📦") {
        self.name = name
        self.quantity = quantity
        self.unit = unit
        self.category = category
        self.emoji = emoji
    }
}

struct ParsedNLResponse: Codable {
    let items: [ParsedNLItem]
    let listName: String?

    enum CodingKeys: String, CodingKey {
        case items
        case listName = "list_name"
    }
}

// MARK: - Natural Language Input Service

struct NaturalLanguageInputService {

    private static let endpoint = URL(string: "https://api.anthropic.com/v1/messages")!
    private static let model = "claude-sonnet-4-6"

    /// True when any AI path is available for NL parsing.
    static var isAvailable: Bool {
        SupabaseManager.shared.isAuthenticated || ClaudeReceiptService.apiKey != nil
    }

    // MARK: - Parse Natural Language

    /// Parses free-form text into structured grocery/list items using Claude.
    /// Falls back to simple splitting if no AI is available.
    static func parse(_ text: String) async throws -> ParsedNLResponse {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return ParsedNLResponse(items: [], listName: nil)
        }

        // Try AI parsing first
        if await SupabaseManager.shared.isAuthenticated {
            return try await parseViaSupabase(trimmed)
        }

        if let apiKey = ClaudeReceiptService.apiKey {
            return try await parseViaDirect(trimmed, apiKey: apiKey)
        }

        // Fallback: simple splitting
        return simpleParse(trimmed)
    }

    // MARK: - Direct API

    private static func parseViaDirect(_ text: String, apiKey: String) async throws -> ParsedNLResponse {
        let body = buildRequestBody(text: text)
        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else {
            return simpleParse(text)
        }

        var request = URLRequest(url: endpoint)
        request.httpMethod = "POST"
        request.setValue(apiKey, forHTTPHeaderField: "x-api-key")
        request.setValue("2023-06-01", forHTTPHeaderField: "anthropic-version")
        request.setValue("application/json", forHTTPHeaderField: "content-type")
        request.httpBody = bodyData
        request.timeoutInterval = 30

        let (data, response) = try await URLSession.shared.data(for: request)

        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            return simpleParse(text)
        }

        return try parseResponse(data) ?? simpleParse(text)
    }

    // MARK: - Supabase Route

    private static func parseViaSupabase(_ text: String) async throws -> ParsedNLResponse {
        guard let token = try? await SupabaseManager.shared.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.edgeFunctionURL)/parse-natural-language")
        else { return simpleParse(text) }

        let requestBody: [String: Any] = ["text": text]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: requestBody) else {
            return simpleParse(text)
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.timeoutInterval = 30

        let (data, response) = try await URLSession.shared.data(for: request)

        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            // Fall back to direct API if Supabase function doesn't exist yet
            if let apiKey = ClaudeReceiptService.apiKey {
                return try await parseViaDirect(text, apiKey: apiKey)
            }
            return simpleParse(text)
        }

        let decoder = JSONDecoder()
        if let parsed = try? decoder.decode(ParsedNLResponse.self, from: data) {
            return parsed
        }
        return simpleParse(text)
    }

    // MARK: - Request Building

    private static func buildRequestBody(text: String) -> [String: Any] {
        let systemPrompt = """
        You are a grocery and shopping list assistant. The user will describe what they need in natural language. \
        Parse their input into structured shopping list items.

        Return ONLY valid JSON with this exact structure:
        {
          "list_name": "optional suggested list name or null",
          "items": [
            {
              "name": "item name",
              "quantity": 1,
              "unit": "each",
              "category": "produce",
              "emoji": "🥑"
            }
          ]
        }

        Categories must be one of: produce, meatSeafood, dairy, bakery, cannedPantry, frozen, beverages, snacks, spicesCondiments, household, cleaning, healthPharmacy, other

        Rules:
        - Infer quantities from context (e.g., "for 4 people" means scale up)
        - Use appropriate units (kg, g, L, ml, pack, bunch, dozen, each)
        - Assign correct emoji for each item
        - Assign the correct grocery category
        - If the input mentions a recipe or meal, break it into individual ingredients
        - Keep item names concise (e.g., "chicken breast" not "boneless skinless chicken breast fillets")
        """

        return [
            "model": model,
            "max_tokens": 2048,
            "system": systemPrompt,
            "messages": [
                ["role": "user", "content": text]
            ]
        ]
    }

    // MARK: - Response Parsing

    private static func parseResponse(_ data: Data) throws -> ParsedNLResponse? {
        // Extract text content from Claude response
        guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let content = json["content"] as? [[String: Any]],
              let first = content.first,
              let text = first["text"] as? String
        else { return nil }

        // Find JSON in the response (Claude might wrap it in markdown)
        let jsonText = extractJSON(from: text)
        guard let jsonData = jsonText.data(using: .utf8) else { return nil }

        let decoder = JSONDecoder()
        return try? decoder.decode(ParsedNLResponse.self, from: jsonData)
    }

    private static func extractJSON(from text: String) -> String {
        // Try to find JSON between code fences
        if let start = text.range(of: "```json"),
           let end = text.range(of: "```", range: start.upperBound..<text.endIndex) {
            return String(text[start.upperBound..<end.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        if let start = text.range(of: "```"),
           let end = text.range(of: "```", range: start.upperBound..<text.endIndex) {
            return String(text[start.upperBound..<end.lowerBound]).trimmingCharacters(in: .whitespacesAndNewlines)
        }
        // Try to find raw JSON object
        if let start = text.firstIndex(of: "{"),
           let end = text.lastIndex(of: "}") {
            return String(text[start...end])
        }
        return text
    }

    // MARK: - Simple Fallback

    /// Splits text by commas, newlines, or "and" into basic items.
    static func simpleParse(_ text: String) -> ParsedNLResponse {
        let separators = CharacterSet(charactersIn: ",\n")
        let rawItems = text.components(separatedBy: separators)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        // Further split on " and " within each component
        let allItems = rawItems.flatMap { item -> [String] in
            item.components(separatedBy: " and ")
                .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                .filter { !$0.isEmpty }
        }

        let items = allItems.map { raw in
            // Try to extract quantity prefix like "2 onions", "3x milk"
            let (qty, name) = extractQuantity(from: raw)
            return ParsedNLItem(
                name: name,
                quantity: qty,
                unit: "each",
                category: EmojiMatchingService.bestCategory(for: name).rawValue,
                emoji: EmojiMatchingService.bestEmoji(for: name)
            )
        }

        return ParsedNLResponse(items: items, listName: nil)
    }

    private static func extractQuantity(from text: String) -> (Double, String) {
        // Match patterns like "2 onions", "3x milk", "1.5kg chicken"
        let pattern = #"^(\d+(?:\.\d+)?)\s*[xX]?\s+(.+)$"#
        guard let regex = try? NSRegularExpression(pattern: pattern),
              let match = regex.firstMatch(in: text, range: NSRange(text.startIndex..., in: text)),
              match.numberOfRanges == 3,
              let qtyRange = Range(match.range(at: 1), in: text),
              let nameRange = Range(match.range(at: 2), in: text),
              let qty = Double(text[qtyRange])
        else {
            return (1, text)
        }
        return (qty, String(text[nameRange]))
    }
}
