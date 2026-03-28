//
//  ServicesTripMatchingService.swift
//  Clearlist
//
//  Groups receipts from the same store on the same day into "shopping trips"
//  for better analytics. Currently each receipt is independent — this service
//  provides a trip-level aggregation layer.
//

import Foundation
import SwiftData

// MARK: - Shopping Trip

struct ShoppingTrip: Identifiable {
    let id: String   // "storeName|yyyy-MM-dd"
    let storeName: String
    let date: Date
    let receipts: [Receipt]

    var total: Double {
        receipts.reduce(0) { $0 + $1.total }
    }

    var itemCount: Int {
        receipts.reduce(0) { $0 + $1.items.count }
    }

    var uniqueItemCount: Int {
        Set(receipts.flatMap(\.items).map { $0.normalizedName }).count
    }

    var formattedTotal: String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = receipts.first?.currency ?? "GBP"
        return formatter.string(from: NSNumber(value: total)) ?? "£\(String(format: "%.2f", total))"
    }

    var receiptCount: Int { receipts.count }
    var isMerged: Bool { receipts.count > 1 }
}

// MARK: - Trip Stats

struct TripStats {
    let totalTrips: Int
    let averageSpendPerTrip: Double
    let averageItemsPerTrip: Double
    let mostFrequentStore: String?
    let mostFrequentDay: String?
    let averageDaysBetweenTrips: Double?
}

// MARK: - Trip Matching Service

struct TripMatchingService {

    /// Groups all receipts into shopping trips (same store + same day = one trip).
    static func allTrips(in context: ModelContext) -> [ShoppingTrip] {
        let descriptor = FetchDescriptor<Receipt>(sort: [SortDescriptor(\.receiptDate, order: .reverse)])
        guard let receipts = try? context.fetch(descriptor) else { return [] }
        return groupIntoTrips(receipts)
    }

    /// Returns trips within a date range.
    static func trips(from start: Date, to end: Date, in context: ModelContext) -> [ShoppingTrip] {
        let descriptor = FetchDescriptor<Receipt>(
            predicate: #Predicate<Receipt> {
                $0.receiptDate >= start && $0.receiptDate <= end
            },
            sortBy: [SortDescriptor(\.receiptDate, order: .reverse)]
        )
        guard let receipts = try? context.fetch(descriptor) else { return [] }
        return groupIntoTrips(receipts)
    }

    /// Returns trips for a specific store.
    static func trips(forStore storeName: String, in context: ModelContext) -> [ShoppingTrip] {
        let lowerStore = storeName.lowercased()
        let all = allTrips(in: context)
        return all.filter { $0.storeName.lowercased().contains(lowerStore) }
    }

    /// Computes aggregate trip statistics.
    static func stats(in context: ModelContext) -> TripStats {
        let trips = allTrips(in: context)
        guard !trips.isEmpty else {
            return TripStats(
                totalTrips: 0,
                averageSpendPerTrip: 0,
                averageItemsPerTrip: 0,
                mostFrequentStore: nil,
                mostFrequentDay: nil,
                averageDaysBetweenTrips: nil
            )
        }

        let totalSpend = trips.reduce(0.0) { $0 + $1.total }
        let totalItems = trips.reduce(0) { $0 + $1.itemCount }

        // Most frequent store
        let storeCounts = Dictionary(grouping: trips, by: { $0.storeName.lowercased() })
        let topStore = storeCounts.max(by: { $0.value.count < $1.value.count })

        // Most frequent day of week
        let calendar = Calendar.current
        var dayCounts = [Int: Int]()
        for trip in trips {
            let wd = calendar.component(.weekday, from: trip.date)
            dayCounts[wd, default: 0] += 1
        }
        let topDay = dayCounts.max(by: { $0.value < $1.value })
        let topDayName = topDay.map { calendar.weekdaySymbols[$0.key - 1] }

        // Average days between trips
        let sortedDates = trips.map(\.date).sorted()
        var avgDaysBetween: Double?
        if sortedDates.count >= 2 {
            var totalDays = 0.0
            for i in 1..<sortedDates.count {
                totalDays += sortedDates[i].timeIntervalSince(sortedDates[i-1]) / 86400
            }
            avgDaysBetween = totalDays / Double(sortedDates.count - 1)
        }

        return TripStats(
            totalTrips: trips.count,
            averageSpendPerTrip: totalSpend / Double(trips.count),
            averageItemsPerTrip: Double(totalItems) / Double(trips.count),
            mostFrequentStore: topStore?.value.first?.storeName,
            mostFrequentDay: topDayName,
            averageDaysBetweenTrips: avgDaysBetween
        )
    }

    // MARK: - Grouping

    private static func groupIntoTrips(_ receipts: [Receipt]) -> [ShoppingTrip] {
        let calendar = Calendar.current
        let dateFormatter = DateFormatter()
        dateFormatter.dateFormat = "yyyy-MM-dd"

        // Group by store name (lowercased) + date
        var groups = [String: [Receipt]]()
        for receipt in receipts {
            let dateStr = dateFormatter.string(from: receipt.receiptDate)
            let storeLower = receipt.storeName.lowercased()
                .trimmingCharacters(in: .whitespacesAndNewlines)
            let key = "\(storeLower)|\(dateStr)"
            groups[key, default: []].append(receipt)
        }

        return groups.map { key, receipts in
            let sorted = receipts.sorted { $0.receiptDate < $1.receiptDate }
            return ShoppingTrip(
                id: key,
                storeName: sorted.first?.storeName ?? "Unknown",
                date: sorted.first?.receiptDate ?? .now,
                receipts: sorted
            )
        }
        .sorted { $0.date > $1.date }
    }
}
