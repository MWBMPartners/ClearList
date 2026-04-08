//
//  ViewsSmartSuggestionsSheet.swift
//  Clearlist
//
//  Shows time-based and seasonal item suggestions when opening a grocery list.
//  "It's Saturday — last 4 Saturdays you bought bread, eggs, and milk."
//

import SwiftUI
import Combine
import SwiftData

// MARK: - Smart Suggestions Banner

/// Inline banner shown at the top of ListDetailView when there are time-based suggestions.
struct SmartSuggestionsBanner: View {
    let suggestions: [TimeSuggestion]
    let onAdd: (TimeSuggestion) -> Void
    let onDismiss: () -> Void

    private let engagement = EngagementTracker.shared

    var body: some View {
        if !suggestions.isEmpty && engagement.shouldShow(.timeSuggestions) {
            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Image(systemName: "lightbulb.fill")
                        .foregroundStyle(.yellow)
                    Text(bannerTitle)
                        .font(.system(size: 14, weight: .semibold))
                    Spacer()
                    Button {
                        engagement.record(.dismissed, for: .timeSuggestions)
                        onDismiss()
                    } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                    }
                    .buttonStyle(.plain)
                }

                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(suggestions.prefix(engagement.isFullProminence(.timeSuggestions) ? 6 : 3)) { suggestion in
                            Button {
                                engagement.record(.interacted, for: .timeSuggestions)
                                onAdd(suggestion)
                            } label: {
                                HStack(spacing: 4) {
                                    Text(suggestion.emoji)
                                        .font(.system(size: 14))
                                    Text(suggestion.itemName)
                                        .font(.system(size: 13, weight: .medium))
                                    Image(systemName: "plus.circle.fill")
                                        .font(.system(size: 12))
                                        .foregroundStyle(.blue)
                                }
                                .padding(.horizontal, 10)
                                .padding(.vertical, 6)
                                .background(Color.secondarySystemBackground, in: Capsule())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                if let reason = suggestions.first?.reason {
                    Text(reason)
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }
            .padding(12)
            .background(Color.systemBackground)
            .clipShape(RoundedRectangle(cornerRadius: 12))
            .shadow(color: .black.opacity(0.05), radius: 4, y: 2)
        }
    }

    private var bannerTitle: String {
        let calendar = Calendar.current
        let weekday = calendar.weekdaySymbols[calendar.component(.weekday, from: Date()) - 1]
        return "It's \(weekday) — you might need:"
    }
}

// MARK: - Seasonal Items View

/// Full view for browsing seasonal item patterns. Accessed from Analytics.
struct SeasonalItemsView: View {
    @Environment(\.modelContext) private var modelContext
    @State private var seasonalItems: [SeasonalItem] = []

    var body: some View {
        List {
            if seasonalItems.isEmpty {
                ContentUnavailableView(
                    "No Seasonal Patterns Yet",
                    systemImage: "leaf.circle",
                    description: Text("Keep scanning receipts — seasonal trends will appear after a few months of data.")
                )
            } else {
                inSeasonSection
                outOfSeasonSection
            }
        }
        .navigationTitle("Seasonal Items")
        .task {
            seasonalItems = SmartSuggestionsService.seasonalItems(in: modelContext)
        }
    }

    @ViewBuilder
    private var inSeasonSection: some View {
        let inSeason = seasonalItems.filter(\.currentlyInSeason)
        if !inSeason.isEmpty {
            Section("In Season Now") {
                ForEach(inSeason) { item in
                    seasonalRow(item)
                }
            }
        }
    }

    @ViewBuilder
    private var outOfSeasonSection: some View {
        let outOfSeason = seasonalItems.filter { !$0.currentlyInSeason }
        if !outOfSeason.isEmpty {
            Section("Other Seasonal Items") {
                ForEach(outOfSeason) { item in
                    seasonalRow(item)
                }
            }
        }
    }

    private func seasonalRow(_ item: SeasonalItem) -> some View {
        HStack {
            Text(item.emoji)
                .font(.title3)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.itemName)
                    .font(.system(size: 15, weight: .medium))
                Text("Peak: \(item.peakMonthNames)")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
            }
            Spacer()
            VStack(alignment: .trailing, spacing: 2) {
                if item.currentlyInSeason {
                    Label("In Season", systemImage: "leaf.fill")
                        .font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(.green)
                }
                Text("\(item.purchaseCount) purchases")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
            }
        }
    }
}
