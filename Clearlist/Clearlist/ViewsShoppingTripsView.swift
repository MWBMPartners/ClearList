//
//  ViewsShoppingTripsView.swift
//  Clearlist
//
//  Displays shopping trips (grouped receipts from same store/day) with
//  aggregate statistics. Accessed from the Analytics section.
//

import SwiftUI
import Combine
import SwiftData

// MARK: - Shopping Trips View

struct ShoppingTripsView: View {
    @Environment(\.modelContext) private var modelContext

    @State private var trips: [ShoppingTrip] = []
    @State private var stats: TripStats?

    var body: some View {
        List {
            if let stats, stats.totalTrips > 0 {
                statsSection(stats)
            }

            if trips.isEmpty {
                ContentUnavailableView(
                    "No Shopping Trips",
                    systemImage: "cart",
                    description: Text("Scan receipts to build your shopping trip history.")
                )
            } else {
                tripsSection
            }
        }
        .navigationTitle("Shopping Trips")
        .task {
            trips = TripMatchingService.allTrips(in: modelContext)
            stats = TripMatchingService.stats(in: modelContext)
        }
    }

    // MARK: - Stats Section

    private func statsSection(_ stats: TripStats) -> some View {
        Section("Trip Statistics") {
            statRow("Total trips", value: "\(stats.totalTrips)")
            statRow("Avg spend/trip", value: formatCurrency(stats.averageSpendPerTrip))
            statRow("Avg items/trip", value: String(format: "%.1f", stats.averageItemsPerTrip))

            if let store = stats.mostFrequentStore {
                statRow("Most visited", value: store)
            }
            if let day = stats.mostFrequentDay {
                statRow("Favourite day", value: day)
            }
            if let days = stats.averageDaysBetweenTrips {
                statRow("Avg days between", value: String(format: "%.0f days", days))
            }
        }
    }

    private func statRow(_ label: String, value: String) -> some View {
        HStack {
            Text(label)
                .font(.system(size: 14))
                .foregroundStyle(.secondary)
            Spacer()
            Text(value)
                .font(.system(size: 14, weight: .semibold))
        }
    }

    // MARK: - Trips Section

    private var tripsSection: some View {
        Section("Recent Trips") {
            ForEach(trips.prefix(50)) { trip in
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text(trip.receipts.first?.storeEmoji ?? "🧾")
                        Text(trip.storeName)
                            .font(.system(size: 15, weight: .semibold))
                        if trip.isMerged {
                            Text("\(trip.receiptCount) receipts")
                                .font(.system(size: 11))
                                .padding(.horizontal, 6)
                                .padding(.vertical, 2)
                                .background(Color.blue.opacity(0.1), in: Capsule())
                                .foregroundStyle(.blue)
                        }
                        Spacer()
                        Text(trip.formattedTotal)
                            .font(.system(size: 15, weight: .bold))
                    }

                    HStack {
                        Text(trip.date, style: .date)
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                        Spacer()
                        Text("\(trip.itemCount) items (\(trip.uniqueItemCount) unique)")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.vertical, 4)
            }
        }
    }

    // MARK: - Helpers

    private func formatCurrency(_ value: Double) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = "GBP"
        return formatter.string(from: NSNumber(value: value)) ?? "£\(String(format: "%.2f", value))"
    }
}
