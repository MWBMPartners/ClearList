//
//  PurchaseHistoryService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import Combine
import SwiftData

// MARK: - Purchase History Service

/// Static service for recording and querying item purchase patterns.
/// All functions take an explicit `ModelContext` to stay threading-neutral.
struct PurchaseHistoryService {

    // MARK: Record

    /// Records a checked-off item as a purchase.
    /// Only call when transitioning unchecked → checked on a grocery list.
    static func record(_ item: ListItem, listName: String? = nil, in context: ModelContext) {
        let entry = PurchaseHistory(
            itemName: item.name,
            quantity: item.quantity,
            unit:     item.unit,
            listName: listName,
            emoji:    item.emoji,
            category: item.category.rawValue
        )
        context.insert(entry)
    }

    // MARK: Unit Memory (1+ purchases)

    /// Returns the most frequently used unit for an item after just 1 purchase.
    /// Returns nil if no records exist or the most-frequent unit is "each" (the default).
    static func suggestedUnit(for name: String, in context: ModelContext) -> String? {
        guard let records = fetchHistory(for: name, in: context), !records.isEmpty else { return nil }

        let groups = Dictionary(grouping: records, by: \.unit)
        guard let best = groups.max(by: { $0.value.count < $1.value.count }) else { return nil }

        // Don't bother suggesting "each" — it's the default anyway
        guard best.key != "each" else { return nil }
        return best.key
    }

    // MARK: Quantity Suggestion (3+ purchases)

    /// Returns the average quantity for an item once it has 3+ purchase records.
    /// Returns nil if fewer than 3 records or the average rounds to 1.
    static func suggestedQuantity(for name: String, in context: ModelContext) -> (quantity: Double, unit: String)? {
        guard let records = fetchHistory(for: name, in: context), records.count >= 3 else { return nil }
        return deriveQuantitySuggestion(from: records)
    }

    // MARK: Combined (for QuantitySuggestionBar UI)

    /// Returns both quantity and unit defaults for an item, merging the two thresholds.
    /// Unit kicks in at 1+ purchases, quantity at 3+. Used by the QuantitySuggestionBar.
    /// Single fetch — derives both unit and quantity from the same records.
    static func resolvedDefaults(for name: String, in context: ModelContext) -> (quantity: Double, unit: String)? {
        guard let records = fetchHistory(for: name, in: context), !records.isEmpty else { return nil }

        // Unit suggestion (1+ records)
        let unitGroups = Dictionary(grouping: records, by: \.unit)
        let bestUnit = unitGroups.max(by: { $0.value.count < $1.value.count })?.key ?? "each"
        let resolvedUnit = (bestUnit == "each") ? "each" : bestUnit

        // Quantity suggestion (3+ records)
        var resolvedQty: Double = 1
        if records.count >= 3 {
            let avg = records.map(\.quantity).reduce(0, +) / Double(records.count)
            let rounded = (avg * 2).rounded() / 2  // snap to 0.5 increments
            resolvedQty = max(rounded, 0.5)
        }

        // Nothing to suggest if it's just the default
        guard !(resolvedQty == 1 && resolvedUnit == "each") else { return nil }
        return (resolvedQty, resolvedUnit)
    }

    // MARK: Private

    private static func fetchHistory(for name: String, in context: ModelContext) -> [PurchaseHistory]? {
        let normalized = name.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty else { return nil }

        let descriptor = FetchDescriptor<PurchaseHistory>(
            predicate: #Predicate<PurchaseHistory> { $0.itemName == normalized }
        )
        return try? context.fetch(descriptor)
    }

    /// Derives quantity + unit from pre-fetched records (avoids re-fetching).
    private static func deriveQuantitySuggestion(from records: [PurchaseHistory]) -> (quantity: Double, unit: String)? {
        let avg = records.map(\.quantity).reduce(0, +) / Double(records.count)
        let rounded = (avg * 2).rounded() / 2
        let resolvedQty = max(rounded, 0.5)

        let unitGroups = Dictionary(grouping: records, by: \.unit)
        let bestUnit = unitGroups.max(by: { $0.value.count < $1.value.count })?.key ?? "each"

        guard !(resolvedQty == 1 && bestUnit == "each") else { return nil }
        return (resolvedQty, bestUnit)
    }

    // MARK: Frequent Items

    /// Returns up to `limit` most frequently purchased item names (by purchase count).
    /// Returns an empty array when fewer than 5 total records exist — not enough
    /// history yet to show personalised chips.
    /// Uses itemName grouping with a lightweight fetch (only itemName field needed).
    static func frequentItems(limit: Int = 8, in context: ModelContext) -> [String] {
        let descriptor = FetchDescriptor<PurchaseHistory>()
        guard let all = try? context.fetch(descriptor), all.count >= 5 else { return [] }

        // Group and count in a single pass
        var counts: [String: Int] = [:]
        for record in all {
            counts[record.itemName, default: 0] += 1
        }

        return Array(
            counts.sorted { $0.value > $1.value }
                .prefix(limit)
                .map { $0.key }
        )
    }

    // MARK: Suggested Items

    /// Returns items purchased at least twice in the last `lookbackDays` days
    /// that are not already in `currentItems`.
    /// Used to surface "you usually buy X" reminders on the current list.
    static func suggestedItems(
        excluding currentItems: Set<String>,
        in context: ModelContext,
        lookbackDays: Int = 56      // 8 weeks
    ) -> [String] {
        let cutoff = Calendar.current.date(byAdding: .day, value: -lookbackDays, to: .now) ?? .now
        let descriptor = FetchDescriptor<PurchaseHistory>(
            predicate: #Predicate<PurchaseHistory> { $0.purchasedAt >= cutoff }
        )
        guard let recent = try? context.fetch(descriptor) else { return [] }

        let currentNorm = Set(currentItems.map {
            $0.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        })

        // Group and count in a single pass
        var counts: [String: Int] = [:]
        for record in recent {
            counts[record.itemName, default: 0] += 1
        }

        return Array(
            counts.filter { $0.value >= 2 && !currentNorm.contains($0.key) }
                .sorted { $0.value > $1.value }
                .prefix(5)
                .map { $0.key }
        )
    }
}
