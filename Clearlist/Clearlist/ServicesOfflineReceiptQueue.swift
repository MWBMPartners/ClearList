//
//  ServicesOfflineReceiptQueue.swift
//  Clearlist
//
//  Queues OCR-extracted receipt text when the device is offline or the API
//  is unreachable. Processes the queue automatically when connectivity returns.
//
//  Storage: UserDefaults (lightweight — only text, not images).
//  Processing: Called from ContentView on every foreground event.
//

#if canImport(UIKit)
import Foundation
import SwiftData
import Network

// MARK: - Queued Receipt Entry

struct QueuedReceiptEntry: Codable, Identifiable {
    let id: UUID
    let ocrText: String
    let capturedAt: Date
    var attemptCount: Int

    init(ocrText: String) {
        self.id = UUID()
        self.ocrText = ocrText
        self.capturedAt = Date()
        self.attemptCount = 0
    }
}

// MARK: - Offline Receipt Queue

final class OfflineReceiptQueue: @unchecked Sendable {

    static let shared = OfflineReceiptQueue()

    private let storageKey = "clearlist.offlineReceiptQueue"
    private let maxAttempts = 5
    private let monitor = NWPathMonitor()
    private let monitorQueue = DispatchQueue(label: "clearlist.networkMonitor")
    private var isConnected = true

    private init() {
        monitor.pathUpdateHandler = { [weak self] path in
            self?.isConnected = path.status == .satisfied
        }
        monitor.start(queue: monitorQueue)
    }

    // MARK: - Queue Management

    /// Adds OCR text to the offline queue for later processing.
    func enqueue(ocrText: String) {
        var queue = readQueue()
        queue.append(QueuedReceiptEntry(ocrText: ocrText))
        writeQueue(queue)
    }

    /// Returns the number of queued receipts.
    var pendingCount: Int {
        readQueue().count
    }

    /// Whether there are queued receipts waiting to be processed.
    var hasPending: Bool {
        !readQueue().isEmpty
    }

    /// Processes all queued receipts if the device is online.
    /// Saves successfully parsed receipts into SwiftData via the provided context.
    /// Returns the number of successfully processed receipts.
    @MainActor
    func processQueue(in context: ModelContext) async -> Int {
        guard isConnected else { return 0 }

        var queue = readQueue()
        guard !queue.isEmpty else { return 0 }

        var processed = 0
        var remaining: [QueuedReceiptEntry] = []

        for var entry in queue {
            entry.attemptCount += 1

            do {
                let parsed = try await parseOCRText(entry.ocrText)
                saveReceipt(parsed, in: context)
                processed += 1
            } catch {
                // Keep in queue if under max attempts
                if entry.attemptCount < maxAttempts {
                    remaining.append(entry)
                }
                // Otherwise silently drop — too many failures
            }
        }

        writeQueue(remaining)
        return processed
    }

    // MARK: - Parsing (reuses ClaudeReceiptService routes)

    /// Sends OCR text to Claude for semantic parsing using the same routing as
    /// ClaudeReceiptService but without needing a UIImage.
    private func parseOCRText(_ ocrText: String) async throws -> ParsedReceipt {
        #if canImport(UIKit)
        // Route 1: Supabase
        if await SupabaseManager.shared.isAuthenticated {
            let response = try await SupabaseManager.shared.parseReceipt(ocrText: ocrText)
            return convertSupabaseResponse(response)
        }

        // Route 2: Direct API
        guard let key = ClaudeReceiptService.apiKey else {
            throw ClaudeReceiptError.noAPIKey
        }

        let prompt = """
        You are a receipt parser. You will receive raw OCR text lines extracted from a receipt photo. \
        Parse them into structured JSON.

        Lines marked [low confidence] or [uncertain] may contain OCR errors — correct obvious mistakes.

        Return ONLY valid JSON with this structure:
        {"storeName":"string","date":"YYYY-MM-DD or null","paymentMethod":"string or null",\
        "subtotal":number or null,"tax":number or null,"total":number or null,\
        "items":[{"name":"string","normalizedName":"string","quantity":integer,"unitPrice":decimal,"totalPrice":decimal}]}
        """

        let requestBody: [String: Any] = [
            "model": "claude-sonnet-4-6",
            "max_tokens": 4096,
            "system": prompt,
            "messages": [["role": "user", "content": "OCR text from receipt:\n\n\(ocrText)"]]
        ]

        guard let bodyData = try? JSONSerialization.data(withJSONObject: requestBody) else {
            throw ClaudeReceiptError.requestBuildFailed
        }

        var request = URLRequest(url: URL(string: "https://api.anthropic.com/v1/messages")!)
        request.httpMethod = "POST"
        request.setValue(key,                forHTTPHeaderField: "x-api-key")
        request.setValue("2023-06-01",       forHTTPHeaderField: "anthropic-version")
        request.setValue("application/json", forHTTPHeaderField: "content-type")
        request.httpBody = bodyData
        request.timeoutInterval = 60

        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            throw ClaudeReceiptError.invalidResponse
        }

        guard let envelope = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let content = envelope["content"] as? [[String: Any]],
              let first = content.first,
              let text = first["text"] as? String else {
            throw ClaudeReceiptError.responseParsingFailed
        }

        return try parseJSON(text)
        #else
        throw ClaudeReceiptError.noAPIKey
        #endif
    }

    // MARK: - JSON Parsing

    private func parseJSON(_ json: String) throws -> ParsedReceipt {
        let cleaned = json
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "```json", with: "")
            .replacingOccurrences(of: "```", with: "")
            .trimmingCharacters(in: .whitespacesAndNewlines)

        guard let data = cleaned.data(using: .utf8),
              let dict = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw ClaudeReceiptError.jsonParseFailed
        }

        var receipt = ParsedReceipt()
        receipt.storeName = dict["storeName"] as? String ?? "Unknown Store"
        receipt.subtotal = dict["subtotal"] as? Double
        receipt.tax = dict["tax"] as? Double
        receipt.total = dict["total"] as? Double
        receipt.paymentMethod = dict["paymentMethod"] as? String

        if let dateStr = dict["date"] as? String {
            let fmt = DateFormatter()
            fmt.dateFormat = "yyyy-MM-dd"
            fmt.locale = Locale(identifier: "en_GB")
            receipt.receiptDate = fmt.date(from: dateStr) ?? .now
        }

        if let itemsArray = dict["items"] as? [[String: Any]] {
            receipt.items = itemsArray.compactMap { itemDict in
                guard let name = itemDict["name"] as? String,
                      let totalPrice = itemDict["totalPrice"] as? Double else { return nil }
                let rawNorm = itemDict["normalizedName"] as? String ?? ""
                let normName = rawNorm.isEmpty ? name.lowercased() : rawNorm.lowercased()
                let quantity = max((itemDict["quantity"] as? Int) ?? 1, 1)
                let unitPrice = (itemDict["unitPrice"] as? Double) ?? (totalPrice / Double(quantity))
                return ParsedReceiptItem(
                    name: name,
                    normalizedName: normName,
                    emoji: EmojiMatchingService.bestEmoji(for: normName),
                    category: EmojiMatchingService.bestCategory(for: normName),
                    quantity: quantity,
                    unitPrice: unitPrice,
                    totalPrice: totalPrice,
                    confidence: 0.95,
                    needsReview: false
                )
            }
        }

        if receipt.total == nil, !receipt.items.isEmpty {
            receipt.total = receipt.items.reduce(0) { $0 + $1.totalPrice }
        }

        return receipt
    }

    // MARK: - Save to SwiftData

    @MainActor
    private func saveReceipt(_ parsed: ParsedReceipt, in context: ModelContext) {
        let receipt = Receipt(
            storeName: parsed.storeName,
            receiptDate: parsed.receiptDate,
            total: parsed.total ?? parsed.items.reduce(0) { $0 + $1.totalPrice },
            subtotal: parsed.subtotal,
            tax: parsed.tax,
            paymentMethod: parsed.paymentMethod
        )
        context.insert(receipt)

        for item in parsed.items {
            let receiptItem = ReceiptItem(
                name: item.name,
                normalizedName: item.normalizedName,
                emoji: item.emoji,
                category: item.category,
                quantity: item.quantity,
                unitPrice: item.unitPrice,
                totalPrice: item.totalPrice,
                confidence: item.confidence,
                needsReview: item.needsReview
            )
            receiptItem.receipt = receipt
            context.insert(receiptItem)
        }
    }

    // MARK: - Supabase Response Conversion

    private func convertSupabaseResponse(_ response: SupabaseReceiptResponse) -> ParsedReceipt {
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
                name: item.name,
                normalizedName: item.normalizedName.isEmpty ? item.name.lowercased() : item.normalizedName,
                emoji: EmojiMatchingService.bestEmoji(for: item.normalizedName),
                category: EmojiMatchingService.bestCategory(for: item.normalizedName),
                quantity: item.quantity,
                unitPrice: item.unitPrice,
                totalPrice: item.totalPrice,
                confidence: item.confidence,
                needsReview: item.confidence < 0.85
            )
        }

        return ParsedReceipt(
            storeName: sr.storeName,
            receiptDate: receiptDate,
            items: items,
            subtotal: sr.subtotal,
            tax: sr.tax,
            total: sr.total ?? items.reduce(0) { $0 + $1.totalPrice },
            paymentMethod: sr.paymentMethod
        )
    }

    // MARK: - Storage

    private func readQueue() -> [QueuedReceiptEntry] {
        guard let data = UserDefaults.standard.data(forKey: storageKey) else { return [] }
        return (try? JSONDecoder().decode([QueuedReceiptEntry].self, from: data)) ?? []
    }

    private func writeQueue(_ queue: [QueuedReceiptEntry]) {
        let data = try? JSONEncoder().encode(queue)
        UserDefaults.standard.set(data, forKey: storageKey)
    }
}
#endif
