//
//  ServicesReceiptScannerService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

#if canImport(UIKit)
import Foundation
import Vision
import UIKit

// MARK: - Parsed Receipt Result

struct ParsedReceipt {
    var storeName: String = "Unknown Store"
    var storeAddress: String?
    var receiptDate: Date = .now
    var items: [ParsedReceiptItem] = []
    var subtotal: Double?
    var tax: Double?
    var total: Double?
    var paymentMethod: String?
}

struct ParsedReceiptItem: Identifiable {
    let id = UUID()
    var name: String
    var normalizedName: String
    var emoji: String
    var category: AisleCategory
    var quantity: Int
    var unitPrice: Double
    var totalPrice: Double
    var confidence: Double
    var needsReview: Bool
}

// MARK: - Receipt Scanner Service

struct ReceiptScannerService {

    // MARK: OCR

    /// Runs Vision OCR off the main actor and returns recognised text lines with confidence scores.
    /// `.fast` suits quick classification; `.accurate` (with language correction) suits parsing.
    static func recogniseText(
        in image: UIImage,
        level: VNRequestTextRecognitionLevel = .accurate
    ) async -> [(text: String, confidence: Float)] {
        guard let cgImage = image.cgImage else { return [] }
        let orientation = CGImagePropertyOrientation(image.imageOrientation)

        return await Task.detached(priority: .userInitiated) {
            let request = VNRecognizeTextRequest()
            request.recognitionLevel = level
            request.usesLanguageCorrection = level == .accurate
            request.recognitionLanguages = ["en-GB", "en"]

            let handler = VNImageRequestHandler(cgImage: cgImage, orientation: orientation, options: [:])
            try? handler.perform([request])

            return (request.results ?? []).compactMap { observation in
                guard let candidate = observation.topCandidates(1).first else { return nil }
                return (text: candidate.string, confidence: candidate.confidence)
            }
        }.value
    }

    // MARK: Parse Receipt

    /// Parses OCR text lines into a structured receipt.
    static func parse(lines: [(text: String, confidence: Float)]) -> ParsedReceipt {
        var result = ParsedReceipt()
        let rawTexts = lines.map(\.text)

        // 1. Store name — usually first 1-2 non-empty lines, often uppercase
        result.storeName = extractStoreName(from: rawTexts)

        // 2. Date (a misread can land in the future; a receipt never does)
        if let date = extractDate(from: rawTexts) {
            result.receiptDate = ReceiptDates.clamped(date)
        }

        // 3. Payment method
        result.paymentMethod = extractPaymentMethod(from: rawTexts)

        // 4. Totals
        result.subtotal = extractAmount(from: rawTexts, keywords: ["subtotal", "sub total", "sub-total"])
        result.tax = extractAmount(from: rawTexts, keywords: ["vat", "tax"])
        result.total = extractAmount(from: rawTexts, keywords: ["total", "amount due", "balance", "to pay"])

        // 5. Line items
        result.items = extractItems(from: lines)

        // If no total found but we have items, sum them
        if result.total == nil && !result.items.isEmpty {
            result.total = result.items.map(\.totalPrice).moneySum
        }

        return result
    }

    // MARK: - Store Name

    private static func extractStoreName(from lines: [String]) -> String {
        let knownStores = [
            "tesco", "sainsbury", "asda", "aldi", "lidl", "morrisons",
            "waitrose", "co-op", "coop", "m&s", "marks & spencer",
            "iceland", "ocado", "amazon", "costco", "whole foods"
        ]

        // Check first 5 lines for a known store name
        for line in lines.prefix(5) {
            let lower = line.lowercased()
            for store in knownStores {
                if lower.contains(store) {
                    return line.trimmingCharacters(in: .whitespacesAndNewlines)
                }
            }
        }

        // Fall back to the first non-trivial line (likely the store header)
        for line in lines.prefix(3) {
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.count >= 3 && trimmed.count <= 40 {
                return trimmed
            }
        }

        return "Unknown Store"
    }

    // MARK: - Date Extraction

    private static let datePatterns: [(regex: String, format: String)] = [
        (#"\b(\d{2})/(\d{2})/(\d{4})\b"#, "dd/MM/yyyy"),
        (#"\b(\d{2})-(\d{2})-(\d{4})\b"#, "dd-MM-yyyy"),
        (#"\b(\d{2})/(\d{2})/(\d{2})\b"#, "dd/MM/yy"),
        (#"\b(\d{2})-(\d{2})-(\d{2})\b"#, "dd-MM-yy"),
        (#"\b(\d{1,2})\s+(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\w*\s+(\d{4})\b"#, ""),
        (#"\b(\d{4})-(\d{2})-(\d{2})\b"#, "yyyy-MM-dd"),
    ]

    private static func extractDate(from lines: [String]) -> Date? {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_GB")

        for line in lines {
            // Try standard date formats
            for pattern in datePatterns {
                if let range = line.range(of: pattern.regex, options: .regularExpression) {
                    let match = String(line[range])
                    if !pattern.format.isEmpty {
                        formatter.dateFormat = pattern.format
                        if let date = formatter.date(from: match) {
                            return date
                        }
                    }
                }
            }
            // Try natural language date
            let detector = try? NSDataDetector(types: NSTextCheckingResult.CheckingType.date.rawValue)
            let nsRange = NSRange(line.startIndex..., in: line)
            if let match = detector?.firstMatch(in: line, range: nsRange), let date = match.date {
                return date
            }
        }
        return nil
    }

    // MARK: - Payment Method

    private static func extractPaymentMethod(from lines: [String]) -> String? {
        let keywords: [(pattern: String, method: String)] = [
            ("apple pay", "Apple Pay"),
            ("contactless", "Contactless"),
            ("visa", "Card (Visa)"),
            ("mastercard", "Card (Mastercard)"),
            ("amex", "Card (Amex)"),
            ("debit", "Debit Card"),
            ("credit", "Credit Card"),
            ("card", "Card"),
            ("cash", "Cash"),
        ]

        for line in lines {
            let lower = line.lowercased()
            for kw in keywords {
                if lower.contains(kw.pattern) {
                    return kw.method
                }
            }
        }
        return nil
    }

    // MARK: - Amount Extraction

    private static func extractAmount(from lines: [String], keywords: [String]) -> Double? {
        // Match the LAST occurrence of a keyword line with a price — receipts often
        // have intermediate subtotals but the final one is the real total.
        var lastMatch: Double?

        for line in lines {
            let lower = line.lowercased()
            guard keywords.contains(where: { lower.contains($0) }) else { continue }
            // Totals are never negative; skip savings lines such as "TOTAL SAVINGS -1.50".
            if let price = extractPrice(from: line), price >= 0 {
                lastMatch = price
            }
        }
        return lastMatch
    }

    /// Extracts the last price-like number from a string (e.g. "£12.50", "12.50",
    /// or a discount such as "-£0.50" / "£-0.50", which stays negative).
    private static func extractPrice(from text: String) -> Double? {
        let pattern = #"(-)?[£$€]?\s*(-)?(\d+\.\d{2})"#
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return nil }
        let nsRange = NSRange(text.startIndex..., in: text)
        let matches = regex.matches(in: text, range: nsRange)

        // Take the last match — rightmost price on the line is typically the total
        // A long digit run parses as infinity: keep only real amounts.
        guard let last = matches.last,
              let range = Range(last.range(at: 3), in: text),
              let value = ReceiptAmount.sanitized(Double(text[range])) else { return nil }
        let isNegative = last.range(at: 1).location != NSNotFound || last.range(at: 2).location != NSNotFound
        return isNegative ? -value : value
    }

    // MARK: - Item Extraction

    private static func extractItems(from lines: [(text: String, confidence: Float)]) -> [ParsedReceiptItem] {
        var items: [ParsedReceiptItem] = []

        // Skip lines that are clearly headers, totals, or metadata
        let skipKeywords = Set([
            "subtotal", "sub total", "sub-total", "total", "amount due", "balance",
            "vat", "tax", "change", "cash", "card", "visa", "mastercard",
            "contactless", "apple pay", "points", "clubcard", "nectar",
            "thank you", "thank", "receipt", "tel:", "www.", "http",
            "served by", "cashier", "till", "transaction",
        ])

        for (text, confidence) in lines {
            let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
            let lower = trimmed.lowercased()

            // Skip empty, too short, or header/footer lines
            guard trimmed.count >= 3 else { continue }
            if skipKeywords.contains(where: { lower.contains($0) }) { continue }

            // Must contain a price pattern to be a line item
            guard let price = extractPrice(from: trimmed) else { continue }

            // Extract the item name (everything before the price)
            let nameRaw = extractItemName(from: trimmed)
            guard !nameRaw.isEmpty else { continue }

            // Extract quantity prefix ("2 x", "x2", "QTY 2")
            let (quantity, cleanName) = extractQuantity(from: nameRaw)

            let unitPrice = quantity > 1 ? price / Double(quantity) : price
            let normalizedName = normalizeName(cleanName)
            let match = CustomEmojiService.resolve(cleanName, custom: nil)

            let item = ParsedReceiptItem(
                name: cleanName,
                normalizedName: normalizedName,
                emoji: match.emoji,
                category: match.category,
                quantity: quantity,
                unitPrice: unitPrice,
                totalPrice: price,
                confidence: Double(confidence),
                needsReview: confidence < 0.85
            )
            items.append(item)
        }

        return items
    }

    /// Extracts the item name portion from a receipt line (before the price).
    private static func extractItemName(from line: String) -> String {
        // Remove price (and any discount minus sign) from the end
        let pricePattern = #"\s*-?\s*[£$€]?\s*-?\d+\.\d{2}\s*[A-Za-z]?\s*$"#
        let cleaned = line.replacingOccurrences(of: pricePattern, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)

        // Remove common receipt noise
        let noisePattern = #"^\d+\s+(?![xX×]\s)"# // leading product codes, not "2 x" quantities
        return cleaned.replacingOccurrences(of: noisePattern, with: "", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// Extracts quantity from markers like "2 x Milk", "Milk x2", "QTY 2 Milk" and returns
    /// (quantity, cleanedName). The marker must stand apart from the name, so a trailing
    /// pack size ("WEETABIX 24") or a leading size ("3XL TEE") is not read as a quantity.
    private static func extractQuantity(from name: String) -> (Int, String) {
        let patterns: [(regex: String, qtyGroup: Int)] = [
            (#"^(\d+)\s*[xX×]\s+(.+)$"#, 1),       // "2 x Milk"
            (#"^(.+?)\s+[xX×]\s*(\d+)$"#, 2),      // "Milk x 2"
            (#"^QTY\s*(\d+)\s+(.+)$"#, 1),          // "QTY 2 Milk"
        ]

        for pattern in patterns {
            guard let regex = try? NSRegularExpression(pattern: pattern.regex, options: .caseInsensitive) else { continue }
            let nsRange = NSRange(name.startIndex..., in: name)
            if let match = regex.firstMatch(in: name, range: nsRange),
               let qtyRange = Range(match.range(at: pattern.qtyGroup), in: name) {
                // Digits beyond Int's range don't parse; absurd counts are clamped.
                let qty = ReceiptQuantity.clamped(Int(name[qtyRange]) ?? 1)

                // The name is the other capture group
                let nameGroup = pattern.qtyGroup == 1 ? 2 : 1
                if let nameRange = Range(match.range(at: nameGroup), in: name) {
                    return (qty, String(name[nameRange]).trimmingCharacters(in: .whitespaces))
                }
            }
        }

        return (1, name)
    }

    /// Public wrapper so `ClaudeReceiptService` (and tests) can reuse the same normalisation logic.
    static func publicNormalizeName(_ name: String) -> String { normalizeName(name) }

    /// Names a receipt line can match a list item by (compare with the list item's
    /// `publicNormalizeName`): the parser's normalised name — an AI parse reduces it
    /// to the core product — and the normalised printed name.
    static func matchKeys(name: String, normalizedName: String) -> Set<String> {
        Set([normalizedName, normalizeName(name)].filter { !$0.isEmpty })
    }

    /// Normalizes a receipt item name for cross-receipt matching.
    private static func normalizeName(_ name: String) -> String {
        var normalized = name.lowercased()
            .trimmingCharacters(in: .whitespacesAndNewlines)

        // Strip common receipt shorthand
        let shorthandMap: [(pattern: String, replacement: String)] = [
            (#"s/s milk"#, "semi skimmed milk"),
            (#"w/s milk"#, "whole milk"),
            (#"sk milk"#, "skimmed milk"),
            (#"chkn"#, "chicken"),
            (#"org\b"#, "organic"),
            (#"f/r\b"#, "free range"),
        ]

        for entry in shorthandMap {
            normalized = normalized.replacingOccurrences(
                of: entry.pattern,
                with: entry.replacement,
                options: .regularExpression
            )
        }

        // Strip weight/size indicators (e.g., "2pt", "500g", "1.5l")
        normalized = normalized.replacingOccurrences(
            of: #"\b\d+\.?\d*\s*(pt|pint|ml|l|litre|liter|g|kg|oz|lb)\b"#,
            with: "",
            options: .regularExpression
        )

        // Strip brand codes and extra whitespace
        normalized = normalized.replacingOccurrences(
            of: #"\s{2,}"#,
            with: " ",
            options: .regularExpression
        ).trimmingCharacters(in: .whitespacesAndNewlines)

        return normalized
    }
}

extension CGImagePropertyOrientation {
    /// Vision reads raw pixel data, so pass the photo's orientation along with it.
    nonisolated init(_ orientation: UIImage.Orientation) {
        switch orientation {
        case .up:            self = .up
        case .upMirrored:    self = .upMirrored
        case .down:          self = .down
        case .downMirrored:  self = .downMirrored
        case .left:          self = .left
        case .leftMirrored:  self = .leftMirrored
        case .right:         self = .right
        case .rightMirrored: self = .rightMirrored
        @unknown default:    self = .up
        }
    }
}
#endif
