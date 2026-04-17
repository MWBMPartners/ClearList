//
//  ServicesClaudeReceiptService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 26/03/2026.
//
//  Receipt parsing pipeline:
//    Direct API path: sends the receipt image to Claude Vision for best accuracy —
//    Claude can see the full spatial layout (columns, alignment, multi-line items).
//    Apple Vision OCR runs in parallel and is included as supplementary context.
//
//    Supabase path (authenticated users): OCR text only — the edge function
//    constraint means we can't send raw image bytes through it.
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
    ///   - User's own Anthropic API key
    @MainActor static var isConfigured: Bool {
        SupabaseManager.shared.isAuthenticated || apiKey != nil
    }

    /// True when the user must sign in to use AI receipt scanning.
    /// Returns true only when the user is not authenticated with Supabase
    /// AND has no own API key.
    @MainActor static var requiresSignIn: Bool {
        !SupabaseManager.shared.isAuthenticated && apiKey == nil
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

    /// Parses a receipt image via Claude Vision (direct API) or Supabase Edge Function.
    ///
    /// Routing priority (most secure → least secure):
    ///  1. Supabase Edge Function — user is authenticated; sends OCR text (edge function constraint).
    ///  2. User's own Anthropic API key — sends image directly to Claude Vision for best accuracy.
    ///
    /// Throws `ClaudeReceiptError` (or bridged `SupabaseError`) on failure.
    /// The caller should catch and fall back to `ReceiptScannerService.parse(lines:)` (fully on-device).
    static func parse(image: UIImage) async throws -> ParsedReceipt {
        // Always run Vision OCR — needed for Supabase route and as supplementary context for Vision
        let ocrLines = await ReceiptScannerService.recogniseText(in: image)
        let ocrText = formatOCRLines(ocrLines)

        // Route 1: Supabase Edge Function (authenticated users) — sends image for full Vision quality
        if await SupabaseManager.shared.isAuthenticated {
            var result = try await parseViaSupabase(image: image, ocrText: ocrText)
            result.rawOCRText = ocrText
            return result
        }

        // Route 2: Direct Anthropic API — send image to Claude Vision for best accuracy
        guard let key = apiKey else { throw ClaudeReceiptError.noAPIKey }

        let bodyData = try buildImageRequestBody(image: image, ocrText: ocrText)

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

    /// Calls the Supabase Edge Function with the receipt image (+ OCR as context) and converts its response.
    private static func parseViaSupabase(image: UIImage, ocrText: String) async throws -> ParsedReceipt {
        let response = try await SupabaseManager.shared.parseReceipt(image: image, ocrText: ocrText)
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

    // MARK: - Request Builder (Image + OCR context)

    private static let receiptParsingPrompt = """
    You are a receipt parser. Look at the receipt image and extract all purchased items with their prices.

    CRITICAL RULES:
    1. Return ONLY a valid JSON object — no markdown, no code fences, no explanation.
    2. Include EVERY line item that has an associated price. Do not skip any products.
    3. For item names: use the FULL name as printed (e.g. "Tesco 2% Fat Greek Style Yogurt 500g").
    4. For normalizedName: strip weights, sizes, pack counts, and brand names to get the core item (e.g. "greek yogurt").
    5. For quantity: look for multipliers like "3 x", "x2", "QTY 3". Default to 1 if none shown.
    6. unitPrice = totalPrice / quantity (calculate it).
    7. Ignore loyalty points, VAT codes (A/B/D), EAN barcodes, cashier names, and store headers.
    8. Use null for fields genuinely absent — never 0 for missing totals.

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
          "normalizedName": "core item, no weight/size/brand",
          "quantity": integer,
          "unitPrice": decimal,
          "totalPrice": decimal
        }
      ]
    }
    """

    /// Builds a request body that sends the receipt image to Claude Vision.
    /// OCR text is included as supplementary context for any blurry/unclear regions.
    /// Falls back to text-only if the image cannot be encoded.
    private static func buildImageRequestBody(image: UIImage, ocrText: String) throws -> Data {
        let resized = resizeForVision(image)
        guard let jpegData = resized.jpegData(compressionQuality: 0.85) else {
            // Encoding failed — fall back to OCR text only
            return try buildTextRequestBody(ocrText: ocrText)
        }
        let base64 = jpegData.base64EncodedString()

        var contentParts: [[String: Any]] = [
            [
                "type": "image",
                "source": [
                    "type": "base64",
                    "media_type": "image/jpeg",
                    "data": base64
                ]
            ]
        ]

        if !ocrText.isEmpty {
            contentParts.append([
                "type": "text",
                "text": "Supplementary Apple Vision OCR text (use for any unclear regions):\n\n\(ocrText)"
            ])
        }

        let requestBody: [String: Any] = [
            "model": model,
            "max_tokens": 4096,
            "system": receiptParsingPrompt,
            "messages": [
                [
                    "role": "user",
                    "content": contentParts
                ]
            ]
        ]

        guard let data = try? JSONSerialization.data(withJSONObject: requestBody) else {
            throw ClaudeReceiptError.requestBuildFailed
        }
        return data
    }

    /// Text-only fallback used when image encoding fails or by the Supabase route.
    private static func buildTextRequestBody(ocrText: String) throws -> Data {
        let requestBody: [String: Any] = [
            "model": model,
            "max_tokens": 4096,
            "system": receiptParsingPrompt,
            "messages": [
                [
                    "role": "user",
                    "content": "Parse this receipt. OCR text lines extracted by Apple Vision:\n\n\(ocrText)"
                ]
            ]
        ]

        guard let data = try? JSONSerialization.data(withJSONObject: requestBody) else {
            throw ClaudeReceiptError.requestBuildFailed
        }
        return data
    }

    /// Resizes the image so its longest side is ≤ 1568px — Claude Vision's sweet spot for receipts.
    private static func resizeForVision(_ image: UIImage) -> UIImage {
        let maxDimension: CGFloat = 1568
        let size = image.size
        let longestSide = max(size.width, size.height)
        guard longestSide > maxDimension else { return image }

        let scale = maxDimension / longestSide
        let newSize = CGSize(width: size.width * scale, height: size.height * scale)
        let renderer = UIGraphicsImageRenderer(size: newSize)
        return renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: newSize))
        }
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
            confidence:     0.95,    // Claude Vision direct image parsing is highly reliable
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
