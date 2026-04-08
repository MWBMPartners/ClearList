//
//  ViewsSmartReorderSheet.swift
//  Clearlist
//
//  Smart Reorder sheet — shows frequency-based suggestions and last trip
//  reorder. Users can select items to add to a target list.
//

import SwiftUI
import Combine
import SwiftData

// MARK: - Smart Reorder Sheet

struct SmartReorderSheet: View {
    let targetList: ClearList

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var selectedTab = 0
    @State private var selectedItems: Set<String> = []
    @State private var addedCount = 0

    private let accentColor = Color(hex: "#2DD4BF")

    private var currentItemNames: Set<String> {
        Set(targetList.items.map { $0.name })
    }

    private var suggestions: [ReorderSuggestion] {
        SmartReorderService.frequencySuggestions(excluding: currentItemNames, in: modelContext)
    }

    private var overdueItems: [ReorderSuggestion] {
        SmartReorderService.overdueItems(excluding: currentItemNames, in: modelContext)
    }

    private var lastTrips: [LastTripSummary] {
        SmartReorderService.lastTrips(in: modelContext)
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                // Tab picker
                Picker("View", selection: $selectedTab) {
                    Text("Due Soon").tag(0)
                    Text("Last Trips").tag(1)
                    Text("Overdue").tag(2)
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 16)
                .padding(.vertical, 8)

                ScrollView {
                    LazyVStack(spacing: 8) {
                        switch selectedTab {
                        case 0:  dueSoonSection
                        case 1:  lastTripsSection
                        case 2:  overdueSection
                        default: EmptyView()
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 80)
                }
            }
            .background(Color.systemGroupedBackground)
            .navigationTitle("Smart Reorder")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                #if canImport(UIKit)
                ToolbarItem(placement: .topBarLeading) {
                    Button("Cancel") {
                        if selectedItems.isEmpty {
                            EngagementTracker.shared.record(.dismissed, for: .smartReorder)
                        }
                        dismiss()
                    }
                }
                ToolbarItem(placement: .topBarTrailing) {
                    if !selectedItems.isEmpty {
                        Button("Add \(selectedItems.count)") { addSelectedItems() }
                            .fontWeight(.semibold)
                    }
                }
                #else
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        if selectedItems.isEmpty {
                            EngagementTracker.shared.record(.dismissed, for: .smartReorder)
                        }
                        dismiss()
                    }
                }
                ToolbarItem(placement: .confirmationAction) {
                    if !selectedItems.isEmpty {
                        Button("Add \(selectedItems.count)") { addSelectedItems() }
                            .fontWeight(.semibold)
                    }
                }
                #endif
            }
            .overlay(alignment: .bottom) {
                if addedCount > 0 {
                    addedToast
                }
            }
        }
    }

    // MARK: Due Soon Section

    @ViewBuilder
    private var dueSoonSection: some View {
        if suggestions.isEmpty {
            emptyState(
                icon: "clock.arrow.circlepath",
                title: "No Patterns Yet",
                message: "Keep shopping and checking off items — ClearList will learn your buying patterns and suggest when to restock."
            )
        } else {
            ForEach(suggestions) { suggestion in
                reorderRow(suggestion)
            }
        }
    }

    // MARK: Overdue Section

    @ViewBuilder
    private var overdueSection: some View {
        if overdueItems.isEmpty {
            emptyState(
                icon: "checkmark.circle",
                title: "All Caught Up",
                message: "No items are past their usual reorder date."
            )
        } else {
            ForEach(overdueItems) { item in
                reorderRow(item)
            }
        }
    }

    // MARK: Last Trips Section

    @ViewBuilder
    private var lastTripsSection: some View {
        if lastTrips.isEmpty {
            emptyState(
                icon: "bag",
                title: "No Recent Trips",
                message: "Scan a receipt or check off items to build your shopping history."
            )
        } else {
            ForEach(lastTrips) { trip in
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text(trip.storeName)
                            .font(.headline)
                        Spacer()
                        Text(trip.date.formatted(date: .abbreviated, time: .omitted))
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    Button {
                        for item in trip.items {
                            selectedItems.insert(item.itemName)
                        }
                    } label: {
                        Label("Select All (\(trip.items.count))", systemImage: "plus.circle.fill")
                            .font(.system(size: 13, weight: .medium))
                            .foregroundStyle(accentColor)
                    }
                    .buttonStyle(.plain)

                    ForEach(trip.items) { item in
                        tripItemRow(item)
                    }
                }
                .padding(12)
                .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12))
            }
        }
    }

    // MARK: Row Views

    private func reorderRow(_ suggestion: ReorderSuggestion) -> some View {
        let isSelected = selectedItems.contains(suggestion.itemName)
        return Button {
            withAnimation(.spring(response: 0.2)) {
                if isSelected {
                    _ = selectedItems.remove(suggestion.itemName)
                } else {
                    _ = selectedItems.insert(suggestion.itemName)
                }
            }
        } label: {
            HStack(spacing: 12) {
                Text(suggestion.emoji)
                    .font(.title2)

                VStack(alignment: .leading, spacing: 2) {
                    Text(suggestion.itemName.capitalized)
                        .font(.system(size: 15, weight: .medium))
                        .foregroundStyle(.primary)

                    HStack(spacing: 8) {
                        Label("Every \(Int(suggestion.averageDaysBetween))d", systemImage: "repeat")
                        if suggestion.daysSinceLastPurchase > Int(suggestion.averageDaysBetween) {
                            Text("\(suggestion.daysSinceLastPurchase - Int(suggestion.averageDaysBetween))d overdue")
                                .foregroundStyle(.red)
                        } else {
                            Text("\(suggestion.daysSinceLastPurchase)d ago")
                        }
                    }
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                }

                Spacer()

                // Confidence indicator
                Circle()
                    .fill(confidenceColor(suggestion.confidence))
                    .frame(width: 8, height: 8)

                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(isSelected ? accentColor : .secondary)
            }
            .padding(12)
            .background(
                isSelected ? accentColor.opacity(0.08) : Color.secondarySystemBackground,
                in: RoundedRectangle(cornerRadius: 12)
            )
        }
        .buttonStyle(.plain)
    }

    private func tripItemRow(_ item: LastTripItem) -> some View {
        let isSelected = selectedItems.contains(item.itemName)
        return Button {
            withAnimation(.spring(response: 0.2)) {
                if isSelected {
                    _ = selectedItems.remove(item.itemName)
                } else {
                    _ = selectedItems.insert(item.itemName)
                }
            }
        } label: {
            HStack(spacing: 10) {
                Text(item.emoji)
                Text(item.itemName.capitalized)
                    .font(.system(size: 14))
                    .foregroundStyle(.primary)
                if item.quantity > 1 {
                    Text("x\(Int(item.quantity))")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                    .foregroundStyle(isSelected ? accentColor : .secondary)
            }
            .padding(.vertical, 4)
        }
        .buttonStyle(.plain)
    }

    // MARK: Helpers

    private func emptyState(icon: String, title: String, message: String) -> some View {
        VStack(spacing: 12) {
            Image(systemName: icon)
                .font(.system(size: 40))
                .foregroundStyle(.secondary)
            Text(title)
                .font(.headline)
            Text(message)
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(40)
    }

    private func confidenceColor(_ confidence: Double) -> Color {
        if confidence >= 0.7 { return .green }
        if confidence >= 0.4 { return .orange }
        return .red
    }

    private func addSelectedItems() {
        EngagementTracker.shared.record(.interacted, for: .smartReorder)
        for name in selectedItems {
            let existing = targetList.items.first {
                $0.name.lowercased() == name.lowercased()
            }
            guard existing == nil else { continue }

            let item = ListItem(
                name: name.capitalized,
                emoji: CustomEmojiService.bestEmoji(for: name, in: modelContext),
                category: EmojiMatchingService.bestCategory(for: name)
            )
            item.list = targetList
            modelContext.insert(item)
        }
        targetList.markAsUpdated()
        addedCount = selectedItems.count
        selectedItems.removeAll()

        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
            dismiss()
        }
    }

    private var addedToast: some View {
        Text("\(addedCount) item\(addedCount == 1 ? "" : "s") added")
            .font(.system(size: 14, weight: .semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 20)
            .padding(.vertical, 10)
            .background(accentColor, in: Capsule())
            .shadow(color: .black.opacity(0.15), radius: 8, y: 4)
            .padding(.bottom, 16)
            .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}
