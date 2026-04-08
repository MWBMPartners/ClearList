//
//  ServicesSmartSuggestionsService.swift
//  Clearlist
//
//  Analyses purchase history to suggest items based on:
//    1. Day-of-week patterns (e.g. "You buy bread on Saturdays")
//    2. Time-of-month patterns (e.g. "Start-of-month big shop items")
//    3. Seasonal patterns (e.g. "Sunscreen peaks in summer")
//
//  All functions take an explicit ModelContext to stay threading-neutral.
//

import Foundation
import Combine
import SwiftData

// MARK: - Data Types

struct TimeSuggestion: Identifiable {
    let id = UUID()
    let itemName: String
    let emoji: String
    let category: String
    let reason: String
    let confidence: Double
    let lastPurchased: Date?
}

struct SeasonalItem: Identifiable {
    let id = UUID()
    let itemName: String
    let emoji: String
    let peakMonths: [Int]      // 1-12
    let currentlyInSeason: Bool
    let purchaseCount: Int
    let lastPurchased: Date?

    var peakMonthNames: String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_GB")
        return peakMonths.map { formatter.shortMonthSymbols[$0 - 1] }.joined(separator: ", ")
    }
}

// MARK: - Smart Suggestions Service

struct SmartSuggestionsService {

    // MARK: - Day/Time Suggestions

    /// Returns items the user typically buys on the current day of the week.
    /// Requires 3+ purchases on the same weekday to surface a suggestion.
    private static func dayOfWeekSuggestions(
        in context: ModelContext,
        existingItems: Set<String> = []
    ) -> [TimeSuggestion] {
        let calendar = Calendar.current
        let today = calendar.component(.weekday, from: Date())

        guard let allHistory = try? context.fetch(FetchDescriptor<PurchaseHistory>()) else { return [] }

        // Group by normalized item name
        let grouped = Dictionary(grouping: allHistory) {
            $0.itemName.lowercased().trimmingCharacters(in: .whitespaces)
        }

        var suggestions: [TimeSuggestion] = []

        for (name, records) in grouped {
            guard records.count >= 3 else { continue }
            guard !existingItems.contains(name) else { continue }

            // Count purchases by weekday
            var weekdayCounts = [Int: Int]()
            for record in records {
                let wd = calendar.component(.weekday, from: record.purchasedAt)
                weekdayCounts[wd, default: 0] += 1
            }

            // Check if today's weekday is the dominant purchase day
            guard let todayCount = weekdayCounts[today], todayCount >= 2 else { continue }
            let totalPurchases = records.count
            let dayRatio = Double(todayCount) / Double(totalPurchases)

            // Need at least 30% of purchases on this day to call it a pattern
            guard dayRatio >= 0.3 else { continue }

            let weekdayName = calendar.weekdaySymbols[today - 1]
            let latest = records.map(\.purchasedAt).max()
            let emoji = records.first?.emoji ?? "📦"

            suggestions.append(TimeSuggestion(
                itemName: records.first?.itemName ?? name,
                emoji: emoji,
                category: records.first?.category ?? "other",
                reason: "Usually bought on \(weekdayName)s",
                confidence: min(dayRatio + 0.2, 1.0),
                lastPurchased: latest
            ))
        }

        return suggestions
            .sorted { $0.confidence > $1.confidence }
            .prefix(10)
            .map { $0 }
    }

    /// Returns items typically bought at the start, middle, or end of the month.
    private static func timeOfMonthSuggestions(
        in context: ModelContext,
        existingItems: Set<String> = []
    ) -> [TimeSuggestion] {
        let calendar = Calendar.current
        let currentDay = calendar.component(.day, from: Date())
        let currentPeriod: String
        if currentDay <= 7 {
            currentPeriod = "start"
        } else if currentDay <= 21 {
            currentPeriod = "middle"
        } else {
            currentPeriod = "end"
        }

        guard let allHistory = try? context.fetch(FetchDescriptor<PurchaseHistory>()) else { return [] }

        let grouped = Dictionary(grouping: allHistory) {
            $0.itemName.lowercased().trimmingCharacters(in: .whitespaces)
        }

        var suggestions: [TimeSuggestion] = []

        for (name, records) in grouped {
            guard records.count >= 4 else { continue }
            guard !existingItems.contains(name) else { continue }

            var periodCounts = ["start": 0, "middle": 0, "end": 0]
            for record in records {
                let day = calendar.component(.day, from: record.purchasedAt)
                if day <= 7 {
                    periodCounts["start", default: 0] += 1
                } else if day <= 21 {
                    periodCounts["middle", default: 0] += 1
                } else {
                    periodCounts["end", default: 0] += 1
                }
            }

            guard let currentCount = periodCounts[currentPeriod], currentCount >= 2 else { continue }
            let ratio = Double(currentCount) / Double(records.count)
            guard ratio >= 0.4 else { continue }

            let periodLabel: String
            switch currentPeriod {
            case "start":  periodLabel = "start of the month"
            case "end":    periodLabel = "end of the month"
            default:       periodLabel = "mid-month"
            }

            suggestions.append(TimeSuggestion(
                itemName: records.first?.itemName ?? name,
                emoji: records.first?.emoji ?? "📦",
                category: records.first?.category ?? "other",
                reason: "Usually bought at the \(periodLabel)",
                confidence: min(ratio + 0.1, 1.0),
                lastPurchased: records.map(\.purchasedAt).max()
            ))
        }

        return suggestions
            .sorted { $0.confidence > $1.confidence }
            .prefix(8)
            .map { $0 }
    }

    /// Combined day + time-of-month suggestions, deduplicated.
    static func allTimeSuggestions(
        in context: ModelContext,
        existingItems: Set<String> = []
    ) -> [TimeSuggestion] {
        let daySuggestions = dayOfWeekSuggestions(in: context, existingItems: existingItems)
        let monthSuggestions = timeOfMonthSuggestions(in: context, existingItems: existingItems)

        var seen = Set<String>()
        var combined: [TimeSuggestion] = []
        for suggestion in (daySuggestions + monthSuggestions) {
            let key = suggestion.itemName.lowercased()
            if seen.insert(key).inserted {
                combined.append(suggestion)
            }
        }

        return combined
            .sorted { $0.confidence > $1.confidence }
            .prefix(12)
            .map { $0 }
    }

    // MARK: - Seasonal Suggestions

    /// Identifies items with seasonal purchase patterns.
    /// Returns items whose purchases cluster in specific months.
    static func seasonalItems(in context: ModelContext) -> [SeasonalItem] {
        guard let allHistory = try? context.fetch(FetchDescriptor<PurchaseHistory>()) else { return [] }

        let calendar = Calendar.current
        let currentMonth = calendar.component(.month, from: Date())

        let grouped = Dictionary(grouping: allHistory) {
            $0.itemName.lowercased().trimmingCharacters(in: .whitespaces)
        }

        var results: [SeasonalItem] = []

        for (_, records) in grouped {
            // Need purchases across at least 3 different months to detect seasonality
            guard records.count >= 5 else { continue }

            var monthCounts = [Int: Int]()
            for record in records {
                let month = calendar.component(.month, from: record.purchasedAt)
                monthCounts[month, default: 0] += 1
            }

            // Need data spanning at least 3 months
            guard monthCounts.count >= 3 else { continue }

            // Find peak months (months with above-average purchase frequency)
            let average = Double(records.count) / Double(monthCounts.count)
            let peakMonths = monthCounts
                .filter { Double($0.value) >= average * 1.5 }
                .map(\.key)
                .sorted()

            // Must have clear peaks (not evenly spread)
            guard !peakMonths.isEmpty, peakMonths.count <= 6 else { continue }

            // Check if it's evenly spread — if so, not seasonal
            let maxCount = monthCounts.values.max() ?? 0
            let minCount = monthCounts.values.min() ?? 0
            guard maxCount >= minCount * 2 else { continue }

            let isInSeason = peakMonths.contains(currentMonth)

            results.append(SeasonalItem(
                itemName: records.first?.itemName ?? "",
                emoji: records.first?.emoji ?? "📦",
                peakMonths: peakMonths,
                currentlyInSeason: isInSeason,
                purchaseCount: records.count,
                lastPurchased: records.map(\.purchasedAt).max()
            ))
        }

        // Sort: currently in-season first, then by purchase count
        return results
            .sorted {
                if $0.currentlyInSeason != $1.currentlyInSeason {
                    return $0.currentlyInSeason
                }
                return $0.purchaseCount > $1.purchaseCount
            }
    }
}
