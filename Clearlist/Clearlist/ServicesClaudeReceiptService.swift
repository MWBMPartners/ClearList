//
//  ServicesClaudeReceiptService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 26/03/2026.
//
//  Parses receipt images using the Anthropic Messages API (Claude vision).
//  Claude understands receipt layout semantics — columns, fonts, alignment — far
//  better than a generic OCR + regex pipeline, producing near-perfect item/price
//  separation even on busy receipts (e.g. "300g Lamb Leg Steaks  £4.50 B").
//
//  Architecture note:
//  • The struct and its configuration properties (apiKey, isConfigured, keychainAccount)
//    are defined at the top level so SettingsView can reference them without a
//    canImport(UIKit) guard.
//  • The API key is stored in the iOS Keychain via KeychainService — never in UserDefaults.
//  • The image-parsing methods use UIKit types, so they live in an extension guarded
//    by #if canImport(UIKit).

import Foundation

// MARK: - Claude Receipt Service

struct ClaudeReceiptService {

    // MARK: Configuration

    /// Keychain account name for the stored Anthropic API key.
    static let keychainAccount = "anthropicAPIKey"

    static var apiKey: String? {
        KeychainService.get(account: keychainAccount)
    }

    /// True when any AI receipt path is available:
    ///   - Supabase auth session (Edge Function)
    ///   - Cloudflare Worker proxy
    ///   - User's own Anthropic API key
    static var isConfigured: Bool {
        SupabaseManager.shared.isAuthenticated || apiKey != nil || ReceiptProxyService.isAvailable
    }

    // MARK: Migration

    /// One-time migration: moves a previously UserDefaults-stored key into the Keychain.
    /// Safe to call on every launch — no-ops if nothing to migrate or already migrated.
    static func migrateAPIKeyFromUserDefaultsIfNeeded() {
        let legacyKey = "clearlist.anthropicAPIKey"
        guard let legacy = UserDefaults.standard.string(forKey: legacyKey),
              !legacy.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        // Only migrate if Keychain doesn't already have a value
        if KeychainService.get(account: keychainAccount) == nil {
            KeychainService.set(legacy, forAccount: keychainAccount)
        }
        UserDefaults.standard.removeObject(forKey: legacyKey)
    }
}

// MARK: - Receipt Parsing (UIKit only)

#if canImport(UIKit)
import UIKit

extension ClaudeReceiptService {

    private static let endpoint = URL(string: "https://api.anthropic.com/v1/messages")!
    private static let model    = "claude-sonnet-4-6"

    // MARK: - Parse Receipt Image

    /// Sends `image` to Claude vision and returns a structured `ParsedReceipt`.
    ///
    /// Routing priority (most secure → least secure):
    ///  1. Supabase Edge Function — user is authenticated; key lives in Supabase secrets.
    ///  2. Cloudflare Worker proxy — API key lives on the Cloudflare server.
    ///  3. User's own Anthropic API key stored in Keychain — direct call.
    ///
    /// Throws `ClaudeReceiptError` (or bridged `SupabaseError` / `ReceiptProxyError`) on failure.
    /// The caller should catch and fall back to `ReceiptScannerService` (on-device OCR).
    static func parse(image: UIImage) async throws -> ParsedReceipt {
        // ── Route 1: Supabase Edge Function (authenticated users) ───────────
        if await SupabaseManager.shared.isAuthenticated {
            return try await parseViaSupabase(image: image)
        }

        // ── Route 2: Cloudflare Worker proxy (distribution) ─────────────────
        if ReceiptProxyService.isAvailable {
            return try await ReceiptProxyService.parse(image: image)
        }

        // ── Route 3: Direct Anthropic API (user's own key) ──────────────────
        guard let key = apiKey else { throw ClaudeReceiptError.noAPIKey }

        // Compress for the API. Claude accepts up to ~5 MB base64 per image.
        guard let imageData = image.compressedJPEG(maxBytes: 4_194_304, initialQuality: 0.85) else {
            throw ClaudeReceiptError.imageEncodingFailed
        }

        let base64 = imageData.base64EncodedString()
        let bodyData = try buildRequestBody(base64: base64)

        var request = URLRequest(url: endpoint)
        request.httpMethod = "POST"
        request.setValue(key,                forHTTPHeaderField: "x-api-key")
        request.setValue("2023-06-01",       forHTTPHeaderField: "anthropic-version")
        request.setValue("application/json", forHTTPHeaderField: "content-type")
        request.httpBody = bodyData
        request.timeoutInterval = 90   // receipts can be large; give Claude time

        let (data, response) = try await URLSession.shared.data(for: request)

        guard let http = response as? HTTPURLResponse else {
            throw ClaudeReceiptError.invalidResponse
        }
        guard http.statusCode == 200 else {
            let body = String(data: data, encoding: .utf8) ?? ""
            throw ClaudeReceiptError.apiError(statusCode: http.statusCode, body: body)
        }

        let claudeText = try extractTextFromResponse(data: data)
        return try parseReceiptJSON(claudeText)
    }

    // MARK: - Supabase Route

    /// Calls the Supabase Edge Function and converts its response to a `ParsedReceipt`.
    private static func parseViaSupabase(image: UIImage) async throws -> ParsedReceipt {
        guard let imageData = image.compressedJPEG(maxBytes: 4_194_304, initialQuality: 0.85) else {
            throw ClaudeReceiptError.imageEncodingFailed
        }
        let base64 = imageData.base64EncodedString()

        let response = try await SupabaseManager.shared.parseReceipt(imageBase64: base64)
        let sr = response.receipt

        var receiptDate = Date()
        if let dateStr = sr.date {
            let fmt = DateFormatter()
            fmt.dateFormat = "yyyy-MM-dd"
            fmt.locale = Locale(identifier: "en_GB")
            receiptDate = fmt.date(from: dateStr) ?? .now
        }

        let items = sr.items.map { item in
            ParsedReceiptItem(
                name:           item.name,
                normalizedName: item.normalizedName.isEmpty
                    ? ReceiptScannerService.publicNormalizeName(item.name)
                    : item.normalizedName,
                emoji:          EmojiMatchingService.bestEmoji(for: item.normalizedName),
                category:       EmojiMatchingService.bestCategory(for: item.normalizedName),
                quantity:       item.quantity,
                unitPrice:      item.unitPrice,
                totalPrice:     item.totalPrice,
                confidence:     item.confidence,
                needsReview:    item.confidence < 0.85
            )
        }

        return ParsedReceipt(
            storeName:     sr.storeName,
            receiptDate:   receiptDate,
            subtotal:      sr.subtotal,
            tax:           sr.tax,
            total:         sr.total ?? items.reduce(0) { $0 + $1.totalPrice },
            paymentMethod: sr.paymentMethod ?? "unknown",
            items:         items
        )
    }

    // MARK: - Request Builder

    private static func buildRequestBody(base64: String) throws -> Data {
        // Structured prompt — explicitly requests JSON-only output and explains each field.
        // The column-awareness instruction is key: OCR pipelines confuse price columns
        // with item names on busy UK supermarket receipts.
        let prompt = """
        You are a receipt parser. Analyse this receipt image carefully and extract its contents as JSON.

        CRITICAL RULES:
        1. Return ONLY a valid JSON object — no markdown, no code fences, no explanation.
        2. Distinguish item names from prices. On UK receipts prices appear in the RIGHT column. Item names are in the LEFT/MIDDLE columns.
        3. Include EVERY line item that has a price. Do not skip any products.
        4. For item names: keep the FULL name exactly as printed (e.g. "Tesco 2% Fat Greek Style Yogurt 500g").
        5. For normalizedName: strip weights, sizes, pack counts, and brand names to get the core ingredient (e.g. "greek yogurt").
        6. If a quantity prefix exists like "3 x" or "QTY 3", capture it in the quantity field.
        7. unitPrice = totalPrice / quantity (calculate it).
        8. Ignore loyalty points lines, VAT-code letters (A/B/D), EAN barcodes, cashier names, and store headers.
        9. Use null for fields that are genuinely absent — never 0 for missing totals.
        10. confidence: your honest certainty (0.0–1.0) that BOTH the item name and its price are read correctly. Use 1.0 only for perfectly legible lines; use values below 0.85 for blurry, crumpled, cut-off, or ambiguous lines so they get flagged for review.

        Output this exact JSON structure:
        {
          "storeName": "string",
          "date": "YYYY-MM-DD or null",
          "paymentMethod": "string or null",
          "subtotal": number or null,
          "tax": number or null,
          "total": number or null,
          "items": [
            {
              "name": "Full name as printed on receipt",
              "normalizedName": "core ingredient, no weight/size/brand",
              "quantity": integer,
              "unitPrice": decimal,
              "totalPrice": decimal,
              "confidence": decimal between 0.0 and 1.0
            }
          ]
        }
        """

        let requestBody: [String: Any] = [
            "model": model,
            "max_tokens": 4096,
            "messages": [
                [
                    "role": "user",
                    "content": [
                        [
                            "type": "image",
                            "source": [
                                "type": "base64",
                                "media_type": "image/jpeg",
                                "data": base64
                            ]
                        ],
                        [
                            "type": "text",
                            "text": prompt
                        ]
                    ]
                ]
            ]
        ]

        guard let data = try? JSONSerialization.data(withJSONObject: requestBody) else {
            throw ClaudeReceiptError.requestBuildFailed
        }
        return data
    }

    // MARK: - Response Extraction

    private static func extractTextFromResponse(data: Data) throws -> String {
        guard let envelope = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let content  = envelope["content"] as? [[String: Any]],
              let first    = content.first,
              let text     = first["text"] as? String else {
            throw ClaudeReceiptError.responseParsingFailed
        }
        return text
    }

    // MARK: - JSON → ParsedReceipt

    private static func parseReceiptJSON(_ json: String) throws -> ParsedReceipt {
        // Strip any markdown fences Claude may have included despite instructions
        let cleaned = json
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "```json", with: "")
            .replacingOccurrences(of: "```",     with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)

        guard let data = cleaned.data(using: .utf8),
              let dict = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ClaudeReceiptError.jsonParseFailed
        }

        var receipt = ParsedReceipt()

        receipt.storeName     = dict["storeName"]     as? String ?? "Unknown Store"
        receipt.subtotal      = dict["subtotal"]      as? Double
        receipt.tax           = dict["tax"]           as? Double
        receipt.total         = dict["total"]         as? Double
        receipt.paymentMethod = dict["paymentMethod"] as? String

        if let dateStr = dict["date"] as? String {
            let fmt = DateFormatter()
            fmt.dateFormat = "yyyy-MM-dd"
            fmt.locale = Locale(identifier: "en_GB")
            receipt.receiptDate = fmt.date(from: dateStr) ?? .now
        }

        if let itemsArray = dict["items"] as? [[String: Any]] {
            receipt.items = itemsArray.compactMap { parseItem(from: $0) }
        }

        // If total is missing but items have prices, calculate from items
        if receipt.total == nil, !receipt.items.isEmpty {
            receipt.total = receipt.items.reduce(0) { $0 + $1.totalPrice }
        }

        return receipt
    }

    private static func parseItem(from dict: [String: Any]) -> ParsedReceiptItem? {
        guard let name       = dict["name"]       as? String,
              let totalPrice = dict["totalPrice"] as? Double else { return nil }

        let rawNorm   = dict["normalizedName"] as? String ?? ""
        let normName  = rawNorm.trimmingCharacters(in: .whitespaces).isEmpty
            ? ReceiptScannerService.publicNormalizeName(name)
            : rawNorm.lowercased().trimmingCharacters(in: .whitespaces)

        let quantity  = max((dict["quantity"] as? Int) ?? 1, 1)
        let unitPrice = (dict["unitPrice"] as? Double) ?? (totalPrice / Double(quantity))

        // Real model-reported confidence (clamped); conservative fallback when
        // omitted. Items under 0.85 get the orange "check me" treatment in
        // ReceiptReviewView instead of silently passing.
        let rawConfidence = dict["confidence"] as? Double ?? 0.9
        let confidence    = min(max(rawConfidence, 0), 1)

        return ParsedReceiptItem(
            name:           name,
            normalizedName: normName,
            emoji:          EmojiMatchingService.bestEmoji(for: normName),
            category:       EmojiMatchingService.bestCategory(for: normName),
            quantity:       quantity,
            unitPrice:      unitPrice,
            totalPrice:     totalPrice,
            confidence:     confidence,
            needsReview:    confidence < 0.85
        )
    }
}

// MARK: - Errors

enum ClaudeReceiptError: LocalizedError {
    case noAPIKey
    case imageEncodingFailed
    case requestBuildFailed
    case invalidResponse
    case apiError(statusCode: Int, body: String)
    case responseParsingFailed
    case jsonParseFailed

    var errorDescription: String? {
        switch self {
        case .noAPIKey:
            return "No Anthropic API key configured. Add one in Settings → Receipt AI."
        case .imageEncodingFailed:
            return "Could not compress the receipt image for upload."
        case .requestBuildFailed:
            return "Could not build the API request."
        case .invalidResponse:
            return "No valid response from the Anthropic API."
        case .apiError(let code, _):
            if code == 401 { return "Invalid API key (401). Check Settings → Receipt AI." }
            if code == 429 { return "Rate limited (429). Please wait a moment and try again." }
            return "API error \(code). Check your key and connection."
        case .responseParsingFailed:
            return "Could not read the API response structure."
        case .jsonParseFailed:
            return "Claude returned data that could not be parsed as a receipt."
        }
    }
}

#endif
