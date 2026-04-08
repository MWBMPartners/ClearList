//
//  ModelsReceipt.swift
//  Clearlist
//
//  Created by Xavi Manasse on 25/02/2026.
//

import Foundation
import Combine
import SwiftData

// MARK: - Receipt

@Model
final class Receipt {
    var id: UUID
    var storeName: String
    var storeAddress: String? = nil
    var receiptDate: Date
    var receiptImageData: Data? = nil
    var subtotal: Double? = nil
    var tax: Double? = nil
    var total: Double
    var currency: String = "GBP"
    var paymentMethod: String? = nil
    var isFullyVerified: Bool = false
    var notes: String? = nil
    var loyaltyCardId: UUID? = nil
    var householdMemberId: UUID? = nil
    var createdAt: Date

    // Nutrition summary (populated by background fetch after save)
    var estimatedTotalCalories: Double? = nil
    var nutritionDataAvailable: Bool = false

    /// Raw OCR text extracted by Vision during receipt scanning.
    /// Stored so receipts can be re-parsed when the parsing prompt improves,
    /// without needing the original photo.
    var rawOCRText: String? = nil

    @Relationship(deleteRule: .cascade, inverse: \ReceiptItem.receipt)
    var items: [ReceiptItem] = []

    init(
        storeName: String,
        receiptDate: Date = .now,
        total: Double,
        receiptImageData: Data? = nil,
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
        self.receiptImageData = receiptImageData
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
    var itemCount: Int { items.count }

    var itemsTotal: Double {
        items.reduce(0) { $0 + $1.totalPrice }
    }

    var unverifiedCount: Int {
        items.filter { $0.needsReview && !$0.isVerified }.count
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

    /// Formatted total with currency symbol.
    var formattedTotal: String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = currency
        return formatter.string(from: NSNumber(value: total)) ?? "£\(String(format: "%.2f", total))"
    }

    /// Plain-text export of the receipt.
    var exportText: String {
        var lines: [String] = []
        lines.append("\(storeEmoji) \(storeName)")
        lines.append(receiptDate.formatted(date: .abbreviated, time: .omitted))
        lines.append("")
        for item in items.sorted(by: { $0.category.rawValue < $1.category.rawValue }) {
            let qty = item.quantity > 1 ? "\(item.quantity)x " : ""
            lines.append("\(item.emoji) \(qty)\(item.name)  \(item.formattedPrice)")
        }
        lines.append("")
        if let sub = subtotal {
            lines.append("Subtotal: \(formatCurrency(sub))")
        }
        if let t = tax {
            lines.append("Tax: \(formatCurrency(t))")
        }
        lines.append("Total: \(formattedTotal)")
        return lines.joined(separator: "\n")
    }

    private func formatCurrency(_ value: Double) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = currency
        return formatter.string(from: NSNumber(value: value)) ?? "£\(String(format: "%.2f", value))"
    }
}

// MARK: - Image Cleanup

extension Receipt {
    /// Fetches receipts in a date range, sorted by date descending.
    /// Shared helper used by analytics, export, inflation, and price comparison services.
    static func fetchInRange(from start: Date, to end: Date, in context: ModelContext) -> [Receipt] {
        let descriptor = FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> { $0.receiptDate >= start && $0.receiptDate <= end },
            sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]
        )
        return (try? context.fetch(descriptor)) ?? []
    }

    /// Strips `receiptImageData` from receipts older than 30 days that already have
    /// parsed items stored, freeing significant storage. The raw OCR text is kept
    /// so receipts can still be re-parsed if needed.
    static func cleanUpOldImages(in context: ModelContext) {
        let cutoff = Calendar.current.date(byAdding: .day, value: -30, to: .now) ?? .now
        let descriptor = FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> { $0.receiptDate < cutoff }
        )
        guard let oldReceipts = try? context.fetch(descriptor) else { return }
        var cleaned = 0
        for receipt in oldReceipts where receipt.receiptImageData != nil {
            receipt.receiptImageData = nil
            cleaned += 1
        }
        if cleaned > 0 {
            try? context.save()
        }
    }
}

// MARK: - Receipt Item

@Model
final class ReceiptItem {
    var id: UUID
    var name: String
    var normalizedName: String
    var emoji: String = "📦"
    var category: AisleCategory = AisleCategory.other
    var quantity: Int = 1
    var unitPrice: Double
    var totalPrice: Double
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
        self.normalizedName = normalizedName
            ?? name.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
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
        "£\(String(format: "%.2f", totalPrice))"
    }

    var formattedUnitPrice: String {
        "£\(String(format: "%.2f", unitPrice))"
    }
}
