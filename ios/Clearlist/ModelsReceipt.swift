//
//  ModelsReceipt.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import Foundation
import SwiftData

// MARK: - Receipt

@Model
final class Receipt {
    var id: UUID = UUID()
    var storeName: String = ""
    var storeAddress: String? = nil
    var receiptDate: Date = Date()
    /// Never written: a receipt keeps only what was read from it. Older builds stored the
    /// photo here; `ReceiptMaintenance` clears those.
    var receiptImageData: Data? = nil
    var subtotal: Double? = nil
    var tax: Double? = nil
    var total: Double = 0
    var currency: String = "GBP"
    var paymentMethod: String? = nil
    var isFullyVerified: Bool = false
    var notes: String? = nil
    var loyaltyCardId: UUID? = nil
    var householdMemberId: UUID? = nil
    var createdAt: Date = Date()

    // Nutrition summary (populated by background fetch after save)
    var estimatedTotalCalories: Double? = nil
    var nutritionDataAvailable: Bool = false

    @Relationship(deleteRule: .cascade, inverse: \ReceiptItem.receipt)
    var storedItems: [ReceiptItem]? = []

    var items: [ReceiptItem] {
        get { storedItems ?? [] }
        set { storedItems = newValue }
        _modify {
            var copy = storedItems ?? []
            yield &copy
            storedItems = copy
        }
    }

    init(
        storeName: String,
        receiptDate: Date = .now,
        total: Double,
        storeAddress: String? = nil,
        subtotal: Double? = nil,
        tax: Double? = nil,
        currency: String = "GBP",
        paymentMethod: String? = nil,
        isFullyVerified: Bool = false,
        notes: String? = nil,
        loyaltyCardId: UUID? = nil,
        householdMemberId: UUID? = nil,
        createdAt: Date = .now
    ) {
        self.id = UUID()
        self.storeName = storeName
        self.receiptDate = receiptDate
        self.total = total
        self.storeAddress = storeAddress
        self.subtotal = subtotal
        self.tax = tax
        self.currency = currency
        self.paymentMethod = paymentMethod
        self.isFullyVerified = isFullyVerified
        self.notes = notes
        self.loyaltyCardId = loyaltyCardId
        self.householdMemberId = householdMemberId
        self.createdAt = createdAt
    }
}

// MARK: - Computed Properties

extension Receipt {
    /// The lines to show: each id once (iCloud can briefly mirror a line twice, and a
    /// repeated id breaks `ForEach`) and none already deleted.
    var uniqueItems: [ReceiptItem] {
        var seen: Set<UUID> = []
        return items.filter { !$0.isDeleted && seen.insert($0.id).inserted }
    }

    var itemCount: Int { uniqueItems.count }

    /// As the page lists them: shelf by shelf, then by name (a stored relationship keeps no order).
    var orderedItems: [ReceiptItem] {
        let shelves = AisleCategory.allCases
        return uniqueItems.map { (shelves.firstIndex(of: $0.category) ?? shelves.count, $0) }
            .sorted { ($0.0, $0.1.name) < ($1.0, $1.1.name) }.map(\.1)
    }

    var storeEmoji: String {
        let lower = storeName.lowercased()
        if lower.contains("tesco")      { return "🏪" }
        if lower.contains("sainsbury")   { return "🏪" }
        if lower.contains("asda")        { return "🏪" }
        if lower.contains("aldi")        { return "🏪" }
        if lower.contains("lidl")        { return "🏪" }
        if lower.contains("morrisons")   { return "🏪" }
        if lower.contains("waitrose")    { return "🏪" }
        if lower.contains("co-op") || lower.contains("coop") { return "🏪" }
        if lower.contains("m&s") || lower.contains("marks") { return "🏪" }
        return "🧾"
    }

    /// Plain-text export of the receipt.
    var exportText: String {
        var lines: [String] = []
        lines.append("\(storeEmoji) \(storeName)")
        lines.append(receiptDate.formatted(date: .abbreviated, time: .omitted))
        lines.append("")
        for item in uniqueItems.sorted(by: { $0.category.rawValue < $1.category.rawValue }) {
            let qty = item.quantity > 1 ? "\(item.quantity)x " : ""
            lines.append("\(item.emoji) \(qty)\(item.name)  \(item.formattedPrice)")
        }
        lines.append("")
        if let sub = subtotal {
            lines.append("Subtotal: \(sub.asCurrency)")
        }
        if let t = tax {
            lines.append("Tax: \(t.asCurrency)")
        }
        lines.append("Total: \(total.asCurrency)")
        return lines.joined(separator: "\n")
    }
}

// MARK: - Receipt Item

@Model
final class ReceiptItem {
    var id: UUID = UUID()
    var name: String = ""
    var normalizedName: String = ""
    var emoji: String = "📦"
    var category: AisleCategory = AisleCategory.other
    var quantity: Int = 1
    var unitPrice: Double = 0
    var totalPrice: Double = 0
    var confidence: Double = 1.0
    var needsReview: Bool = false
    var isVerified: Bool = false

    var receipt: Receipt?

    init(
        name: String,
        normalizedName: String? = nil,
        emoji: String = "📦",
        category: AisleCategory = .other,
        quantity: Int = 1,
        unitPrice: Double,
        totalPrice: Double? = nil,
        confidence: Double = 1.0,
        needsReview: Bool = false,
        isVerified: Bool = false
    ) {
        self.id = UUID()
        self.name = name
        self.normalizedName = normalizedName ?? ProductName.canonical(name)
        self.emoji = emoji
        self.category = category
        self.quantity = quantity
        self.unitPrice = unitPrice
        self.totalPrice = totalPrice ?? (Double(quantity) * unitPrice)
        self.confidence = confidence
        self.needsReview = needsReview || confidence < 0.85
        self.isVerified = isVerified
    }
}

extension ReceiptItem {
    var formattedPrice: String {
        "\((totalPrice).asCurrency)"
    }

    var formattedUnitPrice: String {
        "\((unitPrice).asCurrency)"
    }

    /// A product bought: a finite, positive line. Savings, coupons and refunds (zero or
    /// negative lines) still count toward the receipt total, but not as purchases of an item.
    var isPurchaseLine: Bool {
        guard let total = ReceiptAmount.sanitized(totalPrice), total > 0 else { return false }
        return ReceiptAmount.sanitized(unitPrice) != nil
    }

    /// The quantity within `ReceiptQuantity.range`, whatever an old or synced row holds.
    var safeQuantity: Int { ReceiptQuantity.clamped(quantity) }
}

// MARK: - Parsing Limits

/// Quantities a receipt line can carry. Parsers and older rows can hold absurd counts
/// ("999999999 x MILK"); clamping keeps every sum and `+ 1` far from overflow.
enum ReceiptQuantity {
    static let range = 1...999

    static func clamped(_ quantity: Int) -> Int {
        min(max(quantity, range.lowerBound), range.upperBound)
    }
}

enum ReceiptDates {
    /// A receipt can't be from the future: a misread year or a future date becomes `now`.
    static func clamped(_ date: Date, now: Date = .now) -> Date {
        min(date, now)
    }
}

/// Money read from outside the app (OCR, AI, synced rows): finite or nothing.
enum ReceiptAmount {
    /// Largest amount kept; beyond this a value is a misread, and sums stay exact in cents.
    static let limit = 10_000_000.0

    static func sanitized(_ value: Double?) -> Double? {
        guard let value, value.isFinite, abs(value) <= limit else { return nil }
        return value
    }
}
