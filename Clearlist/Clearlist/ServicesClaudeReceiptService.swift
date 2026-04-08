//
//  ServicesClaudeReceiptService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 26/03/2026.
//
//  Two-stage receipt parsing pipeline:
//    Stage 1: Apple Vision framework (VNRecognizeTextRequest) extracts raw text lines
//             from the receipt image — fast, free, on-device.
//    Stage 2: The extracted text is sent to Claude (text-only, no image) for semantic
//             parsing — item/price differentiation, quantity extraction, normalization.
//
//  This approach is superior to single-stage Claude Vision because:
//    • Vision excels at OCR — accurate text extraction from receipts with varied fonts,
//      crumpled paper, and poor lighting.
//    • Claude excels at semantic understanding — parsing columns, matching names to
//      prices, handling multi-line items, and normalizing shorthand.
//    • Text tokens are ~100× cheaper and faster than image tokens.
//
//  Architecture note:
//  • The struct and its configuration properties (apiKey, isConfigured, keychainAccount)
//    are defined at the top level so SettingsView can reference them without a
//    canImport(UIKit) guard.
//  • The API key is stored in the iOS Keychain via KeychainService — never in UserDefaults.
//  • The image-parsing methods use UIKit types, so they live in an extension guarded
//    by #if canImport(UIKit).

import Foundation
import Combine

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
    @MainActor static var isConfigured: Bool {
        SupabaseManager.shared.isAuthenticated || apiKey != nil || ReceiptProxyService.isAvailable
    }

    /// True when the user must sign in to use AI receipt scanning.
    /// Returns true only when no other AI path (own API key, Cloudflare proxy) is available
    /// AND the user is not authenticated with Supabase.
    @MainActor static var requiresSignIn: Bool {
        !SupabaseManager.shared.isAuthenticated && apiKey == nil && !ReceiptProxyService.isAvailable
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

    // MARK: - Parse Receipt Image (Two-Stage Pipeline)

    /// Parses a receipt image using a two-stage pipeline:
    ///   Stage 1: Apple Vision OCR extracts raw text lines from the image (on-device).
    ///   Stage 2: The OCR text is sent to Claude (text-only) for semantic parsing.
    ///
    /// Routing priority for Stage 2 (most secure → least secure):
    ///  1. Supabase Edge Function — user is authenticated; key lives in Supabase secrets.
    ///  2. Cloudflare Worker proxy — API key lives on the Cloudflare server.
    ///  3. User's own Anthropic API key stored in Keychain — direct call.
    ///
    /// Throws `ClaudeReceiptError` (or bridged `SupabaseError` / `ReceiptProxyError`) on failure.
    /// The caller should catch and fall back to `ReceiptScannerService.parse(lines:)` (fully on-device).
    static func parse(image: UIImage) async throws -> ParsedReceipt {
        // ── Stage 1: On-device Vision OCR ───────────────────────────────────
        let ocrLines = await ReceiptScannerService.recogniseText(in: image)
        guard !ocrLines.isEmpty else {
            throw ClaudeReceiptError.ocrFailed
        }

        // Format OCR lines for Claude — include confidence so it can weigh uncertain lines
        let ocrText = formatOCRLines(ocrLines)

        // ── Stage 2: Send extracted text to Claude for semantic parsing ──────
        // Route 1: Supabase Edge Function (authenticated users)
        if await SupabaseManager.shared.isAuthenticated {
            var result = try await parseViaSupabase(ocrText: ocrText)
            result.rawOCRText = ocrText
            return result
        }

        // Route 2: Cloudflare Worker proxy (distribution)
        if ReceiptProxyService.isAvailable {
            var result = try await ReceiptProxyService.parseText(ocrText: ocrText)
            result.rawOCRText = ocrText
            return result
        }

        // Route 3: Direct Anthropic API (user's own key)
        guard let key = apiKey else { throw ClaudeReceiptError.noAPIKey }

        let bodyData = try buildTextRequestBody(ocrText: ocrText)

        var request = URLRequest(url: endpoint)
        request.httpMethod = "POST"
        request.setValue(key,                forHTTPHeaderField: "x-api-key")
        request.setValue("2023-06-01",       forHTTPHeaderField: "anthropic-version")
        request.setValue("application/json", forHTTPHeaderField: "content-type")
        request.httpBody = bodyData
        request.timeoutInterval = 60

        let (data, response) = try await URLSession.shared.data(for: request)

        guard let http = response as? HTTPURLResponse else {
            throw ClaudeReceiptError.invalidResponse
        }
        guard http.statusCode == 200 else {
            let body = String(data: data, encoding: .utf8) ?? ""
            throw ClaudeReceiptError.apiError(statusCode: http.statusCode, body: body)
        }

        let claudeText = try extractTextFromResponse(data: data)
        var result = try parseReceiptJSON(claudeText)
        result.rawOCRText = ocrText
        return result
    }

    /// Formats OCR lines into a structured text block for Claude.
    /// Each line includes a confidence indicator so Claude can weigh uncertain readings.
    private static func formatOCRLines(_ lines: [(text: String, confidence: Float)]) -> String {
        var result = ""
        for (text, confidence) in lines {
            if confidence < 0.5 {
                result += "[low confidence] \(text)\n"
            } else if confidence < 0.8 {
                result += "[uncertain] \(text)\n"
            } else {
                result += "\(text)\n"
            }
        }
        return result
    }

    // MARK: - Supabase Route

    /// Calls the Supabase Edge Function with OCR text and converts its response to a `ParsedReceipt`.
    private static func parseViaSupabase(ocrText: String) async throws -> ParsedReceipt {
        let response = try await SupabaseManager.shared.parseReceipt(ocrText: ocrText)
        return convertSupabaseResponse(response)
    }

    /// Converts a SupabaseReceiptResponse into a ParsedReceipt.
    /// Also used by OfflineReceiptQueue.
    static func convertSupabaseResponse(_ response: SupabaseReceiptResponse) -> ParsedReceipt {
        let sr = response.receipt

        var receiptDate = Date()
        if let dateStr = sr.date {
            receiptDate = DateFormatter.yyyyMMdd.date(from: dateStr) ?? .now
        }

        let items = sr.items.map { item in
            let normName = item.normalizedName.isEmpty
                ? ReceiptScannerService.publicNormalizeName(item.name)
                : item.normalizedName
            return ParsedReceiptItem(
                name:           item.name,
                normalizedName: normName,
                emoji:          EmojiMatchingService.bestEmoji(for: normName),
                category:       EmojiMatchingService.bestCategory(for: normName),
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
            items:         items,
            subtotal:      sr.subtotal,
            tax:           sr.tax,
            total:         sr.total ?? items.reduce(0) { $0 + $1.totalPrice },
            paymentMethod: sr.paymentMethod ?? "unknown"
        )
    }

    // MARK: - Request Builder (Text-Only)

    /// The prompt for Stage 2: Claude receives raw OCR text lines (not an image) and
    /// must parse them into structured receipt JSON. This is more reliable than image
    /// parsing because Vision has already handled the hard OCR work — Claude only needs
    /// to understand the semantic structure.
    private static let receiptParsingPrompt = """
    You are a receipt parser. You will receive raw OCR text lines extracted from a receipt photo by Apple Vision. \
    Your job is to understand the receipt structure and extract structured data.

    Lines marked [low confidence] or [uncertain] may contain OCR errors — use context to correct obvious mistakes \
    (e.g. "Mi1k" → "Milk", "£4.5O" → "£4.50").

    CRITICAL RULES:
    1. Return ONLY a valid JSON object — no markdown, no code fences, no explanation.
    2. Receipt lines typically follow the pattern: ITEM NAME ... PRICE. The price is usually the last number on a line.
    3. On UK receipts, prices appear at the end of the line (right-aligned). Item names are everything before the price.
    4. Include EVERY line item that has an associated price. Do not skip any products.
    5. For item names: reconstruct the FULL name from the OCR text (e.g. "Tesco 2% Fat Greek Style Yogurt 500g").
    6. For normalizedName: strip weights, sizes, pack counts, and brand names to get the core ingredient (e.g. "greek yogurt").
    7. If a quantity prefix exists like "3 x", "x2", or "QTY 3", capture it in the quantity field.
    8. unitPrice = totalPrice / quantity (calculate it).
    9. Watch for multi-line items where the description wraps to a second line before the price.
    10. Ignore loyalty points lines, VAT-code letters (A/B/D), EAN barcodes, cashier names, and store headers.
    11. Use null for fields that are genuinely absent — never 0 for missing totals.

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
          "totalPrice": decimal
        }
      ]
    }
    """

    private static func buildTextRequestBody(ocrText: String) throws -> Data {
        let userMessage = "Here are the OCR text lines from a receipt photo:\n\n\(ocrText)"

        let requestBody: [String: Any] = [
            "model": model,
            "max_tokens": 4096,
            "system": receiptParsingPrompt,
            "messages": [
                [
                    "role": "user",
                    "content": userMessage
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

    /// Parses a JSON string (from Claude's response) into a ParsedReceipt.
    /// Also used by OfflineReceiptQueue to avoid duplicating the same logic.
    static func parseReceiptJSON(_ json: String) throws -> ParsedReceipt {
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
            receipt.receiptDate = DateFormatter.yyyyMMdd.date(from: dateStr) ?? .now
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

        return ParsedReceiptItem(
            name:           name,
            normalizedName: normName,
            emoji:          EmojiMatchingService.bestEmoji(for: normName),
            category:       EmojiMatchingService.bestCategory(for: normName),
            quantity:       quantity,
            unitPrice:      unitPrice,
            totalPrice:     totalPrice,
            confidence:     0.95,    // Vision OCR + Claude text parsing is highly reliable
            needsReview:    false
        )
    }
}

// MARK: - Errors

enum ClaudeReceiptError: LocalizedError {
    case noAPIKey
    case ocrFailed
    case requestBuildFailed
    case invalidResponse
    case apiError(statusCode: Int, body: String)
    case responseParsingFailed
    case jsonParseFailed

    var errorDescription: String? {
        switch self {
        case .noAPIKey:
            return "No Anthropic API key configured. Add one in Settings → Receipt AI."
        case .ocrFailed:
            return "Could not read any text from the receipt image. Try a clearer photo."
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
