//
//  ViewsSharedSplitShoppingSheet.swift
//  Clearlist
//
//  Split shopping for shared lists — auto-assigns items to collaborators
//  by aisle zone so each person covers a different section of the store.
//  Shows filtered views per person with a toggle to see all items.
//

import SwiftUI
import Combine

// MARK: - Aisle Zone Grouping

private enum AisleZone: String, CaseIterable {
    case freshProduce = "Fresh & Produce"
    case dairyFrozen  = "Dairy & Frozen"
    case pantryDry    = "Pantry & Dry Goods"
    case household    = "Household & Other"

    var icon: String {
        switch self {
        case .freshProduce: return "leaf.fill"
        case .dairyFrozen:  return "snowflake"
        case .pantryDry:    return "takeoutbag.and.cup.and.straw.fill"
        case .household:    return "house.fill"
        }
    }

    static func zone(for category: String) -> AisleZone {
        let lower = category.lowercased()
        if ["produce", "bakery", "deli", "meat", "seafood"].contains(where: { lower.contains($0) }) {
            return .freshProduce
        }
        if ["dairy", "frozen", "refrigerated"].contains(where: { lower.contains($0) }) {
            return .dairyFrozen
        }
        if ["canned", "pantry", "snacks", "cereal", "baking", "spices", "condiments", "beverages", "pasta", "rice", "international"].contains(where: { lower.contains($0) }) {
            return .pantryDry
        }
        return .household
    }
}

// MARK: - Split Shopping Sheet

struct SharedSplitShoppingSheet: View {

    let items: [SharedListItem]
    let collaborators: [CollaboratorProfile]
    let currentUserName: String

    @Environment(\.dismiss) private var dismiss
    @State private var assignments: [AisleZone: String] = [:]  // zone → user name
    @State private var showAllItems = false

    private let accentColor = Color(hex: "#2DD4BF")

    /// All participants including the current user.
    private var allParticipants: [String] {
        [currentUserName] + collaborators.map(\.nameOrEmail)
    }

    /// Items grouped by aisle zone.
    private var groupedItems: [(zone: AisleZone, items: [SharedListItem])] {
        let grouped = Dictionary(grouping: items.filter { !$0.isChecked }) { item in
            AisleZone.zone(for: item.category)
        }
        return AisleZone.allCases.compactMap { zone in
            guard let zoneItems = grouped[zone], !zoneItems.isEmpty else { return nil }
            return (zone, zoneItems)
        }
    }

    /// Items assigned to the current user.
    private var myItems: [SharedListItem] {
        items.filter { item in
            let zone = AisleZone.zone(for: item.category)
            return assignments[zone] == currentUserName && !item.isChecked
        }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    // Assignment picker per zone
                    assignmentSection

                    Divider().padding(.horizontal)

                    // Toggle between my items and all items
                    Picker("View", selection: $showAllItems) {
                        Text("My Items (\(myItems.count))").tag(false)
                        Text("All Items (\(items.filter { !$0.isChecked }.count))").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .padding(.horizontal, 16)

                    // Item list
                    if showAllItems {
                        allItemsList
                    } else {
                        myItemsList
                    }
                }
                .padding(.top, 8)
            }
            .background(Color.systemGroupedBackground)
            .navigationTitle("Split Shopping")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
        }
        .onAppear { autoAssign() }
    }

    // MARK: - Assignment Section

    private var assignmentSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label("Assign Store Zones", systemImage: "person.2.fill")
                .font(.headline)
                .padding(.horizontal, 16)

            ForEach(groupedItems, id: \.zone.rawValue) { group in
                HStack {
                    Label {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(group.zone.rawValue)
                                .font(.system(size: 14, weight: .medium))
                            Text("\(group.items.count) items")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: group.zone.icon)
                            .foregroundStyle(accentColor)
                            .frame(width: 24)
                    }

                    Spacer()

                    Menu {
                        ForEach(allParticipants, id: \.self) { name in
                            Button(name) {
                                assignments[group.zone] = name
                            }
                        }
                    } label: {
                        HStack(spacing: 4) {
                            Text(assignments[group.zone] ?? "Unassigned")
                                .font(.system(size: 13, weight: .medium))
                                .foregroundStyle(assignments[group.zone] != nil ? accentColor : .secondary)
                            Image(systemName: "chevron.down")
                                .font(.system(size: 10))
                                .foregroundStyle(.secondary)
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 6)
                        .background(Color.secondarySystemBackground, in: Capsule())
                    }
                }
                .padding(.horizontal, 16)
            }
        }
    }

    // MARK: - Item Lists

    private var myItemsList: some View {
        LazyVStack(spacing: 8) {
            if myItems.isEmpty {
                VStack(spacing: 8) {
                    Image(systemName: "checkmark.circle")
                        .font(.system(size: 32))
                        .foregroundStyle(.secondary)
                    Text("No items assigned to you")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .padding(32)
            } else {
                ForEach(myItems) { item in
                    itemRow(item)
                }
            }
        }
        .padding(.horizontal, 16)
    }

    private var allItemsList: some View {
        LazyVStack(spacing: 16) {
            ForEach(groupedItems, id: \.zone.rawValue) { group in
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Image(systemName: group.zone.icon)
                            .foregroundStyle(accentColor)
                        Text(group.zone.rawValue)
                            .font(.system(size: 13, weight: .semibold))
                        Spacer()
                        if let assigned = assignments[group.zone] {
                            Text(assigned)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(.horizontal, 16)

                    ForEach(group.items) { item in
                        itemRow(item)
                    }
                }
            }
        }
        .padding(.horizontal, 16)
    }

    private func itemRow(_ item: SharedListItem) -> some View {
        HStack(spacing: 10) {
            Text(item.emoji)
                .font(.title3)
            Text(item.name)
                .font(.system(size: 15))
            if item.quantity > 1 {
                Text("x\(Int(item.quantity))")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }
            Spacer()
        }
        .padding(10)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 10))
    }

    // MARK: - Auto Assignment

    /// Automatically assign zones to participants in round-robin fashion,
    /// balancing the number of items per person.
    private func autoAssign() {
        guard allParticipants.count >= 2 else {
            // Only one person — assign everything to them
            for group in groupedItems {
                assignments[group.zone] = currentUserName
            }
            return
        }

        // Sort zones by item count (largest first) and assign round-robin
        let sorted = groupedItems.sorted { $0.items.count > $1.items.count }
        var counts: [String: Int] = [:]
        for name in allParticipants { counts[name] = 0 }

        for group in sorted {
            // Assign to person with fewest items
            let assignee = allParticipants.min { (counts[$0] ?? 0) < (counts[$1] ?? 0) } ?? currentUserName
            assignments[group.zone] = assignee
            counts[assignee, default: 0] += group.items.count
        }
    }
}
