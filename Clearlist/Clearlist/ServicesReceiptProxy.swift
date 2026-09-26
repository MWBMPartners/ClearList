//
//  ServicesReceiptProxy.swift
//  Clearlist
//
//  SECURITY MODEL
//  --------------
//  For App Store distribution the Anthropic API key must never ship in the
//  app binary. This service routes receipt-image requests through a
//  Cloudflare Worker proxy (proxy/cloudflare-worker.js) that holds the key
//  in an environment variable on the server side.
//
//  The app sends:
//    • The JPEG-compressed image as base64
//    • A per-install device token (UUID stored in Keychain — used for
//      server-side rate limiting only; cannot authenticate as a user)
//
//  The proxy returns the same JSON structure that ClaudeReceiptService would
//  produce from a direct API call, so the rest of the app is unaffected.
//
//  CONFIGURATION
//  -------------
//  Settings → Receipt AI lets the user choose:
//    [○] Shared AI  → app uses the built-in proxy URL
//    [○] My API key → direct Anthropic call (existing behaviour)
//
//  The proxy URL is stored in UserDefaults under `ReceiptProxyService.proxyURLKey`.
//  A default URL can be baked in at build time via `defaultProxyURL`.
//

import Foundation
#if canImport(UIKit)
import UIKit

// MARK: - Receipt Proxy Service

struct ReceiptProxyService {

    // MARK: - Keys & Configuration

    /// UserDefaults key for the proxy URL entered in Settings.
    static let proxyURLKey = "clearlist.receiptProxyURL"

    /// UserDefaults key for the per-device token sent to the proxy for rate limiting.
    static let deviceTokenKey = "clearlist.receiptProxyDeviceToken"

    /// Keychain account for the device token (persists across re-installs until
    /// the user explicitly deletes the app; prevents easy rate-limit reset).
    private static let keychainAccount = "receiptProxyDeviceToken"

    /// Default proxy URL shipped in the binary (obfuscated — not secret).
    /// Override in Settings for staging/dev. Empty = no shared proxy.
    static let defaultProxyURL: String = ""  // Set this to your deployed Worker URL

    // MARK: - Public API

    /// The currently active proxy URL, or nil if none is configured.
    static var proxyURL: String? {
        let stored = UserDefaults.standard.string(forKey: proxyURLKey) ?? ""
        let active = stored.isEmpty ? defaultProxyURL : stored
        return active.isEmpty ? nil : active
    }

    /// Whether the proxy (shared AI) path is available.
    static var isAvailable: Bool { proxyURL != nil }

    /// A stable per-install UUID used by the proxy for rate limiting.
    /// Stored in Keychain so it survives app updates but not fresh installs.
    static var deviceToken: String {
        // Try Keychain first
        if let stored = KeychainService.get(account: keychainAccount) {
            return stored
        }
        // Try UserDefaults migration
        if let legacy = UserDefaults.standard.string(forKey: deviceTokenKey),
           !legacy.isEmpty {
            KeychainService.set(legacy, forAccount: keychainAccount)
            return legacy
        }
        // Generate a new token
        let token = UUID().uuidString
        KeychainService.set(token, forAccount: keychainAccount)
        UserDefaults.standard.set(token, forKey: deviceTokenKey)
        return token
    }

    // MARK: - Parse via Proxy

    /// Sends `image` to the proxy and returns a ParsedReceipt.
    /// Throws `ReceiptProxyError` on failure.
    static func parse(image: UIImage) async throws -> ParsedReceipt {
        guard let urlString = proxyURL, let url = URL(string: urlString + "/scan-receipt") else {
            throw ReceiptProxyError.notConfigured
        }

        // Compress the image to max 4 MB JPEG
        guard let imageData = await image.receiptUploadJPEG(maxBytes: 4_000_000) else {
            throw ReceiptProxyError.imageCompressionFailed
        }
        let base64 = imageData.base64EncodedString()

        // Build request body
        let payload: [String: Any] = [
            "imageBase64": base64,
            "mimeType":    "image/jpeg",
            "deviceToken": deviceToken
        ]
        guard let bodyData = try? JSONSerialization.data(withJSONObject: payload) else {
            throw ReceiptProxyError.encodingFailed
        }

        var request = URLRequest(url: url, timeoutInterval: 60)
        request.httpMethod  = "POST"
        request.httpBody    = bodyData
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")

        let (data, response) = try await URLSession.shared.data(for: request)

        guard let http = response as? HTTPURLResponse else {
            throw ReceiptProxyError.invalidResponse
        }

        switch http.statusCode {
        case 200:
            break
        case 429:
            let msg = (try? JSONDecoder().decode(ProxyErrorBody.self, from: data))?.error ?? "Daily limit reached"
            throw ReceiptProxyError.rateLimited(msg)
        case 400...499:
            let msg = (try? JSONDecoder().decode(ProxyErrorBody.self, from: data))?.error ?? "Bad request"
            throw ReceiptProxyError.clientError(msg)
        default:
            throw ReceiptProxyError.serverError(http.statusCode)
        }

        // Decode the proxy's response envelope
        struct ProxyResponse: Decodable {
            let receipt: ProxyReceipt
            let scansUsed: Int?
            let scansRemaining: Int?
        }
        struct ProxyReceipt: Decodable {
            let storeName: String?
            let receiptDate: String?
            let subtotal: Double?
            let tax: Double?
            let total: Double
            let paymentMethod: String?
            let items: [ProxyItem]
        }
        struct ProxyItem: Decodable {
            let name: String
            let quantity: Int?
            let unitPrice: Double
            let totalPrice: Double
            let confidence: Double?
        }

        guard let envelope = try? JSONDecoder().decode(ProxyResponse.self, from: data) else {
            throw ReceiptProxyError.decodingFailed
        }

        let pr = envelope.receipt

        // Convert date string to Date
        var receiptDate = Date()
        if let dateStr = pr.receiptDate {
            let formatter = DateFormatter()
            formatter.dateFormat = "yyyy-MM-dd"
            receiptDate = formatter.date(from: dateStr) ?? Date()
        }

        // Build ParsedReceipt (same struct ClaudeReceiptService returns)
        let parsedItems = pr.items.map { item in
            let confidence = item.confidence ?? 0.9
            let normalized = ReceiptScannerService.publicNormalizeName(item.name)
            return ParsedReceiptItem(
                name:           item.name,
                normalizedName: normalized,
                emoji:          EmojiMatchingService.bestEmoji(for: normalized),
                category:       EmojiMatchingService.bestCategory(for: normalized),
                quantity:       item.quantity ?? 1,
                unitPrice:      item.unitPrice,
                totalPrice:     item.totalPrice,
                confidence:     confidence,
                needsReview:    confidence < 0.85
            )
        }

        return ParsedReceipt(
            storeName:     pr.storeName ?? "Unknown Store",
            receiptDate:   receiptDate,
            items:         parsedItems,
            subtotal:      pr.subtotal,
            tax:           pr.tax,
            total:         pr.total,
            paymentMethod: pr.paymentMethod ?? "unknown"
        )
    }
}

// MARK: - Error Types

enum ReceiptProxyError: LocalizedError {
    case notConfigured
    case imageCompressionFailed
    case encodingFailed
    case invalidResponse
    case rateLimited(String)
    case clientError(String)
    case serverError(Int)
    case decodingFailed

    var errorDescription: String? {
        switch self {
        case .notConfigured:            return "Receipt proxy is not configured."
        case .imageCompressionFailed:   return "Could not compress the receipt image."
        case .encodingFailed:           return "Failed to encode the request."
        case .invalidResponse:          return "Invalid response from the receipt proxy."
        case .rateLimited(let msg):     return msg
        case .clientError(let msg):     return msg
        case .serverError(let code):    return "Receipt proxy returned error \(code)."
        case .decodingFailed:           return "Could not read the proxy response."
        }
    }
}

// MARK: - Private Helpers

private struct ProxyErrorBody: Decodable {
    let error: String
}

#endif
