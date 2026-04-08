//
//  ServicesSmartReorderService.swift
//  Clearlist
//
//  Detects purchase patterns from PurchaseHistory and generates reorder
//  suggestions. Supports "reorder last trip" and frequency-based reminders.
//

import Foundation
import Combine
import SwiftData

// MARK: - Data Types

struct ReorderSuggestion: Identifiable {
    let id = UUID()
    let itemName: String
    let emoji: String
    let category: String?
    let averageDaysBetween: Double
    let daysSinceLastPurchase: Int
    let confidence: Double        // 0–1: how regular the pattern is
    let suggestedQuantity: Double
    let suggestedUnit: String
    let lastStoreName: String?
}

struct LastTripItem: Identifiable {
    let id = UUID()
    let itemName: String
    let emoji: String
    let category: AisleCategory
    let quantity: Double
    let unit: String
    let storeName: String
    let purchasedAt: Date
}

struct LastTripSummary: Identifiable {
    let id = UUID()
    let storeName: String
    let date: Date
    let items: [LastTripItem]
}

// MARK: - Smart Reorder Service

struct SmartReorderService {

    // MARK: Frequency-Based Suggestions

    /// Returns items that appear to be purchased on a regular cycle and are
    /// likely due for repurchase soon (within 20% of their average interval).
    /// Requires at least 3 purchases and a coefficient of variation < 0.6
    /// (i.e. the interval is fairly consistent, not random).
    static func frequencySuggestions(
        excluding currentItems: Set<String>,
        limit: Int = 15,
        in context: ModelContext
    ) -> [ReorderSuggestion] {
        let descriptor = FetchDescriptor<PurchaseHistory>(
            sortBy: [SortDescriptor(\PurchaseHistory.purchasedAt, order: .reverse)]
        )
        guard let all = try? context.fetch(descriptor), !all.isEmpty else { return [] }

        let currentNorm = Set(currentItems.map {
            $0.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        })

        // Group purchases by item name
        var grouped: [String: [PurchaseHistory]] = [:]
        for record in all {
            grouped[record.itemName, default: []].append(record)
        }

        var suggestions: [ReorderSuggestion] = []
        let calendar = Calendar.current

        for (name, records) in grouped {
            guard records.count >= 3, !currentNorm.contains(name) else { continue }

            let sorted = records.sorted { $0.purchasedAt < $1.purchasedAt }
            let intervals = Self.dayIntervals(from: sorted.map(\.purchasedAt))
            guard !intervals.isEmpty else { continue }

            let avgInterval = intervals.reduce(0.0, +) / Double(intervals.count)
            guard avgInterval > 0 else { continue }

            // Coefficient of variation: stddev / mean
            let variance = intervals.map { pow($0 - avgInterval, 2) }.reduce(0, +) / Double(intervals.count)
            let stddev = sqrt(variance)
            let cv = stddev / avgInterval

            // Skip items with highly irregular purchase patterns
            guard cv < 0.6 else { continue }

            let daysSinceLast = calendar.dateComponents(
                [.day], from: sorted.last!.purchasedAt, to: .now
            ).day ?? 0

            // Suggest if within 20% of the average interval (or overdue)
            let threshold = avgInterval * 0.8
            guard Double(daysSinceLast) >= threshold else { continue }

            // Confidence: higher for more purchases with lower variance
            let confidence = min(1.0, (1.0 - cv) * min(Double(records.count) / 10.0, 1.0))

            // Average quantity and most common unit
            let avgQty = records.map(\.quantity).reduce(0, +) / Double(records.count)
            let roundedQty = max(0.5, (avgQty * 2).rounded() / 2)

            let unitCounts = Dictionary(grouping: records, by: \.unit)
            let bestUnit = unitCounts.max(by: { $0.value.count < $1.value.count })?.key ?? "each"

            suggestions.append(ReorderSuggestion(
                itemName: name,
                emoji: records.last?.emoji ?? "📦",
                category: records.last?.category,
                averageDaysBetween: avgInterval,
                daysSinceLastPurchase: daysSinceLast,
                confidence: confidence,
                suggestedQuantity: roundedQty,
                suggestedUnit: bestUnit,
                lastStoreName: sorted.last?.storeName
            ))
        }

        return suggestions
            .sorted { $0.confidence > $1.confidence }
            .prefix(limit)
            .map { $0 }
    }

    // MARK: Last Trip Reorder

    /// Returns a summary of the most recent shopping trip(s) grouped by
    /// store/date, so the user can one-tap "reorder last week's groceries".
    static func lastTrips(
        limit: Int = 3,
        in context: ModelContext
    ) -> [LastTripSummary] {
        let receipts = fetchRecentReceipts(limit: limit * 2, in: context)
        guard !receipts.isEmpty else {
            // Fall back to PurchaseHistory if no receipts
            return lastTripsFromHistory(limit: limit, in: context)
        }

        var trips: [LastTripSummary] = []
        for receipt in receipts.prefix(limit) {
            let items = receipt.items.map { ri in
                LastTripItem(
                    itemName: ri.normalizedName,
                    emoji: ri.emoji,
                    category: ri.category,
                    quantity: Double(ri.quantity),
                    unit: "each",
                    storeName: receipt.storeName,
                    purchasedAt: receipt.receiptDate
                )
            }
            trips.append(LastTripSummary(
                storeName: receipt.storeName,
                date: receipt.receiptDate,
                items: items
            ))
        }
        return trips
    }

    // MARK: Overdue Items

    /// Items that are significantly past their predicted reorder date.
    /// Sorted by how overdue they are (most overdue first).
    static func overdueItems(
        excluding currentItems: Set<String>,
        in context: ModelContext
    ) -> [ReorderSuggestion] {
        frequencySuggestions(excluding: currentItems, limit: 50, in: context)
            .filter { Double($0.daysSinceLastPurchase) > $0.averageDaysBetween * 1.1 }
            .sorted { Double($0.daysSinceLastPurchase) / $0.averageDaysBetween >
                      Double($1.daysSinceLastPurchase) / $1.averageDaysBetween }
    }

    // MARK: - Private

    private static func dayIntervals(from sortedDates: [Date]) -> [Double] {
        guard sortedDates.count >= 2 else { return [] }
        let calendar = Calendar.current
        var intervals: [Double] = []
        for i in 1..<sortedDates.count {
            let days = calendar.dateComponents([.day], from: sortedDates[i-1], to: sortedDates[i]).day ?? 0
            intervals.append(Double(days))
        }
        return intervals
    }

    private static func fetchRecentReceipts(limit: Int, in context: ModelContext) -> [Receipt] {
        var descriptor = FetchDescriptor<Receipt>(
            sortBy: [SortDescriptor(\Receipt.receiptDate, order: .reverse)]
        )
        descriptor.fetchLimit = limit
        return (try? context.fetch(descriptor)) ?? []
    }

    private static func lastTripsFromHistory(limit: Int, in context: ModelContext) -> [LastTripSummary] {
        let cutoff = Calendar.current.date(byAdding: .day, value: -14, to: .now) ?? .now
        let descriptor = FetchDescriptor<PurchaseHistory>(
            predicate: #Predicate<PurchaseHistory> { $0.purchasedAt >= cutoff },
            sortBy: [SortDescriptor(\PurchaseHistory.purchasedAt, order: .reverse)]
        )
        guard let records = try? context.fetch(descriptor), !records.isEmpty else { return [] }

        // Group by date (calendar day)
        let calendar = Calendar.current
        var grouped: [Date: [PurchaseHistory]] = [:]
        for record in records {
            let dayStart = calendar.startOfDay(for: record.purchasedAt)
            grouped[dayStart, default: []].append(record)
        }

        return grouped.sorted { $0.key > $1.key }
            .prefix(limit)
            .map { date, records in
                let items = records.map { r in
                    LastTripItem(
                        itemName: r.itemName,
                        emoji: r.emoji ?? "📦",
                        category: AisleCategory(rawValue: r.category ?? "") ?? .other,
                        quantity: r.quantity,
                        unit: r.unit,
                        storeName: r.storeName ?? "Unknown",
                        purchasedAt: r.purchasedAt
                    )
                }
                return LastTripSummary(
                    storeName: records.first?.storeName ?? "Shopping Trip",
                    date: date,
                    items: items
                )
            }
    }
}
