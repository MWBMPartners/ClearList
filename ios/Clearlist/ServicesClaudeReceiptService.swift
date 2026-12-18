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
    ///   - User's own Anthropic API key
    static var isConfigured: Bool {
        SupabaseManager.shared.isAuthenticated || apiKey != nil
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
    private static let model    = "claude-sonnet-5-5"

    // MARK: - Parse Receipt Image

    /// Sends `image` to Claude vision and returns a structured `ParsedReceipt`.
    ///
    /// Routing priority (most secure → least secure):
    ///  1. Supabase Edge Function — user is authenticated; key lives in Supabase secrets.
    ///  2. User's own Anthropic API key stored in Keychain — direct call, also used when
    ///     the Edge Function is rate limited or failing (429 / 5xx).
    ///
    /// Throws `ClaudeReceiptError` (or bridged `SupabaseError`) on failure; the caller
    /// falls back to `ReceiptScannerService` (on-device OCR). `ScanLimitError` means the
    /// account has used this month's AI scans and has no personal key.
    static func parse(image: UIImage) async throws -> ParsedReceipt {
        try await parseReporting(image: image).receipt
    }

    /// `parse`, also saying whether the person's own Anthropic key read it (the direct route, or the fallback
    /// from our server), so the result can say so (GDPR sweep DEV-04). Routing is unchanged.
    static func parseReporting(image: UIImage) async throws -> (receipt: ParsedReceipt, usedPersonalKey: Bool) {
        let viaSupabase = SupabaseManager.shared.isAuthenticated
        guard viaSupabase || apiKey != nil else { throw ClaudeReceiptError.noAPIKey }

        // ── Route 1: Supabase Edge Function (authenticated users) ───────────
        // The photo is painted over on the phone first (GDPR sweep DV-02): the unpainted bitmap is never
        // encoded or sent. When it can't be painted, `PhotoRedactionFailure` ends the AI read and the caller reads
        // the receipt on the device; the personal key isn't tried for it.
        if viaSupabase {
            let sent = SentPhoto()
            do {
                let receipt = try await PhotoRedaction.scan(image: image) { upload in
                    sent.jpeg = upload.jpeg
                    return try await parseViaSupabase(base64: upload.jpeg.base64EncodedString(), redaction: upload)
                }
                return (receipt, false)
            } catch {
                // A fallback to the personal key sends the same painted photo (no server, so no plan restore).
                guard !Task.isCancelled, let key = apiKey, let jpeg = sent.jpeg,
                      shouldRetryWithPersonalKey(after: error) else { throw error }
                return (try await parseDirect(base64: jpeg.base64EncodedString(), key: key), true)
            }
        }

        // ── Route 2: Direct Anthropic API (user's own key, signed out: no plan, so the photo as it is) ────
        guard let key = apiKey else { throw ClaudeReceiptError.noAPIKey }
        guard let imageData = await image.receiptUploadJPEG() else { throw ClaudeReceiptError.imageEncodingFailed }
        return (try await parseDirect(base64: imageData.base64EncodedString(), key: key), true)
    }

    /// The painted JPEG a scan sent, kept for a fallback to the personal key.
    private final class SentPhoto { var jpeg: Data? }

    /// The account's AI scans are used up (402), too many attempts failed (429) or the
    /// Edge Function is failing (5xx): a personal key, which the scan allowance doesn't
    /// cover, can still read the receipt. Auth, decoding and client errors can't be
    /// helped by retrying elsewhere.
    static func shouldRetryWithPersonalKey(after error: Error) -> Bool {
        switch error {
        case is ScanLimitError, SupabaseError.rateLimited:
            return true
        case SupabaseError.httpError(let status, _):
            return status == 429 || (500...599).contains(status)
        default:
            return false
        }
    }

    /// Calls the Anthropic Messages API with the user's own key.
    private static func parseDirect(base64: String, key: String) async throws -> ParsedReceipt {
        let bodyData = try buildRequestBody(base64: base64)

        var request = URLRequest(url: endpoint)
        request.httpMethod = "POST"
        request.setValue(key,                forHTTPHeaderField: "x-api-key")
        request.setValue("2023-06-01",       forHTTPHeaderField: "anthropic-version")
        request.setValue("server-side-fallback-2026-07-01", forHTTPHeaderField: "anthropic-beta")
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

    /// Calls the Supabase Edge Function and converts its response to a `ParsedReceipt`;
    /// the allowance it reports updates `ScanAllowance`.
    private static func parseViaSupabase(base64: String, redaction: RedactedUpload) async throws -> ParsedReceipt {
        let lease = SupabaseManager.shared.accountLease
        let response: SupabaseReceiptResponse
        do {
            response = try await SupabaseManager.shared.parseReceipt(imageBase64: base64, redaction: redaction)
        } catch let limit as ScanLimitError {
            ScanAllowance.shared.record(limit.balance, lease: lease)
            throw limit
        }
        if let balance = response.balance {
            ScanAllowance.shared.record(balance, lease: lease)
        } else {
            Task { await ScanAllowance.shared.refresh() }
        }
        let sr = response.receipt

        let items = sr.items.compactMap { item -> ParsedReceiptItem? in
            guard let totalPrice = ReceiptAmount.sanitized(item.totalPrice) else { return nil }
            let normalizedName = productKey(name: item.name, aiName: item.normalizedName)
            let match = CustomEmojiService.resolve(normalizedName, custom: nil)
            let quantity = ReceiptQuantity.clamped(item.quantity)
            let confidence = clampedConfidence(item.confidence)
            return ParsedReceiptItem(
                name:           item.name,
                normalizedName: normalizedName,
                emoji:          match.emoji,
                category:       match.category,
                quantity:       quantity,
                unitPrice:      ReceiptAmount.sanitized(item.unitPrice) ?? totalPrice / Double(quantity),
                totalPrice:     totalPrice,
                confidence:     confidence,
                needsReview:    confidence < 0.85
            )
        }

        return ParsedReceipt(
            storeName:     sr.storeName,
            receiptDate:   receiptDate(from: sr.date),
            items:         items,
            subtotal:      ReceiptAmount.sanitized(sr.subtotal),
            tax:           ReceiptAmount.sanitized(sr.tax),
            total:         ReceiptAmount.sanitized(sr.total) ?? items.map(\.totalPrice).moneySum,
            paymentMethod: sr.paymentMethod ?? "unknown"
        )
    }

    /// "YYYY-MM-DD" from the model, never later than today; today when missing or unreadable.
    static func receiptDate(from string: String?, now: Date = .now) -> Date {
        guard let string else { return now }
        let fmt = DateFormatter()
        fmt.dateFormat = "yyyy-MM-dd"
        fmt.locale = Locale(identifier: "en_GB")
        return ReceiptDates.clamped(fmt.date(from: string) ?? now, now: now)
    }

    /// The AI's generic name is always re-keyed on-device by the rule the OCR path uses, so
    /// lines compare across stores whichever prompt version (Edge Function or direct) read them.
    private static func productKey(name: String, aiName: String?) -> String {
        let aiName = aiName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        return ProductName.canonical(aiName.isEmpty ? name : aiName)
    }

    private static func clampedConfidence(_ value: Double) -> Double {
        value.isFinite ? min(max(value, 0), 1) : 0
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
        5. For normalizedName: the generic product a shopper would recognise in any store, in lowercase, so the same item compares across shops. Remove the store name, own-brand ranges (Finest, Taste the Difference, Extra Special, Specially Selected, Essential), manufacturer brands when an everyday generic name exists, marketing words (perfectly ripe, ripe & ready, fresh, loose, large, premium, British), weights, sizes, pack counts and prices. Keep words that change what the product is: semi skimmed vs whole, breast vs thighs, red vs green, smoked vs unsmoked, organic, free range, flavours. Examples:
           "Tesco Perfectly Ripe Mango" → "mango"
           "Sainsbury's Taste the Difference Mango" → "mango"
           "Mango Chutney 340g" → "mango chutney"
           "Tesco British Semi Skimmed Milk 2.272L" → "semi skimmed milk"
           "Hovis Soft White Bread 800g" → "white bread"
           "Free Range Eggs 12pk" → "free range eggs"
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
              "normalizedName": "generic product, lowercase, no store/brand/size/marketing words",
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
            // Sonnet 5.5 thinks adaptively; thinking counts toward max_tokens, so leave room.
            "max_tokens": 8000,
            "output_config": ["effort": "low"],
            "fallbacks": "default",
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
        // Branch on stop_reason first, then read the reply by block type: with adaptive
        // thinking the first block can be an (empty) thinking block.
        guard let envelope = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              envelope["stop_reason"] as? String == "end_turn",
              let content  = envelope["content"] as? [[String: Any]],
              let text     = content.first(where: { $0["type"] as? String == "text" })?["text"] as? String else {
            throw ClaudeReceiptError.responseParsingFailed
        }
        return text
    }

    // MARK: - JSON → ParsedReceipt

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
        receipt.subtotal      = ReceiptAmount.sanitized(dict["subtotal"] as? Double)
        receipt.tax           = ReceiptAmount.sanitized(dict["tax"] as? Double)
        receipt.total         = ReceiptAmount.sanitized(dict["total"] as? Double)
        receipt.paymentMethod = dict["paymentMethod"] as? String
        receipt.receiptDate   = receiptDate(from: dict["date"] as? String)

        if let itemsArray = dict["items"] as? [[String: Any]] {
            receipt.items = itemsArray.compactMap { parseItem(from: $0) }
        }

        // If total is missing but items have prices, calculate from items
        if receipt.total == nil, !receipt.items.isEmpty {
            receipt.total = receipt.items.map(\.totalPrice).moneySum
        }

        return receipt
    }

    private static func parseItem(from dict: [String: Any]) -> ParsedReceiptItem? {
        guard let name       = dict["name"]       as? String,
              let totalPrice = ReceiptAmount.sanitized(dict["totalPrice"] as? Double) else { return nil }

        let normName  = productKey(name: name, aiName: dict["normalizedName"] as? String)
        let quantity  = ReceiptQuantity.clamped((dict["quantity"] as? Int) ?? 1)
        let unitPrice = ReceiptAmount.sanitized(dict["unitPrice"] as? Double) ?? (totalPrice / Double(quantity))

        // Real model-reported confidence (clamped); conservative fallback when
        // omitted. Items under 0.85 get the orange "check me" treatment in
        // ReceiptReviewView instead of silently passing.
        let confidence    = clampedConfidence(dict["confidence"] as? Double ?? 0.9)
        let match         = CustomEmojiService.resolve(normName, custom: nil)

        return ParsedReceiptItem(
            name:           name,
            normalizedName: normName,
            emoji:          match.emoji,
            category:       match.category,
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
