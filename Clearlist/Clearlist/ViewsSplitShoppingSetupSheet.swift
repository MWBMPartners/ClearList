//
//  ViewsSplitShoppingSetupSheet.swift
//  Clearlist
//
//  Created by Xavi Manasse on 27/02/2026.
//

import SwiftUI
import SwiftData
import Combine

// MARK: - Split List Setup Sheet

struct SplitListSetupSheet: View {
    let list: ClearList

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @Query(sort: \HouseholdMember.createdAt)
    private var members: [HouseholdMember]

    @State private var selectedIDs: Set<UUID> = []
    @State private var strategy: SplitStrategy = .byCategory
    @State private var manualAssignment: SplitAssignment = SplitAssignment(assignments: [:])

    private var accentColor: Color { Color(hex: list.accentColorHex) }

    private var selectedShoppers: [SplitShopper] {
        members.filter { selectedIDs.contains($0.id) }.map { SplitShopper(from: $0) }
    }

    private var currentUserID: UUID? {
        members.first(where: \.isCurrentUser)?.id
    }

    private var canStart: Bool {
        selectedIDs.count >= 2
    }

    /// Each id once: CloudKit can briefly mirror a shared row twice.
    private var listItems: [ListItem] { ListViewSafety.uniqueByID(list.items) }

    private var uncheckedItems: [ListItem] {
        listItems.filter { !$0.isChecked }
    }

    // Current assignment based on strategy
    private var currentAssignment: SplitAssignment {
        let shoppers = selectedShoppers
        guard canStart else { return SplitAssignment(assignments: [:]) }
        switch strategy {
        case .byCategory:
            let order = list.storeLayout?.aisleOrder ?? AisleCategory.defaultOrder
            return SplitListService.assignByCategory(
                items: listItems,
                shoppers: shoppers,
                order: order
            )
        case .evenSplit:
            return SplitListService.assignEvenSplit(
                items: listItems,
                shoppers: shoppers
            )
        case .manual:
            return manualAssignment
        }
    }

    // Preview of category assignment
    private var categoryPreviewData: [(shopper: SplitShopper, categories: [AisleCategory])] {
        guard canStart else { return [] }
        return SplitListService.categoryPreview(
            assignment: currentAssignment,
            items: listItems,
            shoppers: selectedShoppers
        )
    }

    // MARK: Body

    var body: some View {
        Group {
            // iCloud or a sharer can delete the list while this sheet is open.
            if ListViewSafety.isAvailable(list, in: modelContext) {
                setupContent
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(list, in: modelContext) { dismiss() }
        }
    }

    private var setupContent: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 24) {
                    if list.isSplit {
                        alreadySplitBanner
                    }
                    headerCard
                    shopperSelectionSection
                    if canStart {
                        strategySection
                        if strategy == .manual {
                            manualAssignmentSection
                        } else {
                            previewSection
                        }
                    }
                    splitButton
                }
                .padding(20)
            }
            .background(Color.systemGroupedBackground)
            .navigationTitle("Do Together")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
            .onAppear {
                if let currentID = currentUserID {
                    selectedIDs.insert(currentID)
                }
                // If re-splitting, pre-select previously involved members
                if list.isSplit {
                    let assignedNames = Set(list.assigneeNames)
                    for member in members where assignedNames.contains(member.name) {
                        selectedIDs.insert(member.id)
                    }
                }
            }
            .onChange(of: selectedIDs) {
                if strategy == .manual {
                    initializeManualAssignment()
                }
            }
            .onChange(of: strategy) {
                if strategy == .manual {
                    initializeManualAssignment()
                }
            }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
    }

    // MARK: - Already Split Banner

    private var alreadySplitBanner: some View {
        HStack(spacing: 10) {
            Image(systemName: "info.circle.fill")
                .foregroundStyle(accentColor)
            VStack(alignment: .leading, spacing: 2) {
                Text("This list is already split")
                    .font(.system(size: 15, weight: .medium))
                Text("Splitting again will replace current assignments.")
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
            }
            Spacer()
        }
        .padding(14)
        .background(
            accentColor.opacity(0.08),
            in: RoundedRectangle(cornerRadius: 12, style: .continuous)
        )
    }

    // MARK: - Header

    private var headerCard: some View {
        VStack(spacing: 8) {
            Text(list.emoji)
                .font(.system(size: 48))
            Text("Split \"\(list.name)\"")
                .font(.system(size: 20, weight: .bold))
            Text("\(list.uncheckedCount) items to divide")
                .font(.subheadline)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 20)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
    }

    // MARK: - Shopper Selection

    private var shopperSelectionSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Who's participating?")
                .font(.system(size: 17, weight: .semibold))

            if members.count < 2 {
                HStack {
                    Image(systemName: "person.2.slash")
                        .foregroundStyle(.secondary)
                    Text("Add at least 2 household members in Settings to split a list.")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
                .padding()
                .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            } else {
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 90), spacing: 12)], spacing: 12) {
                    ForEach(members) { member in
                        shopperCard(member)
                    }
                }
            }

            if selectedIDs.count == 1 {
                Text("Select at least 2 people")
                    .font(.caption)
                    .foregroundStyle(.orange)
            }
        }
    }

    private func shopperCard(_ member: HouseholdMember) -> some View {
        let isSelected = selectedIDs.contains(member.id)
        return Button {
            if isSelected && member.isCurrentUser { return }
            if isSelected {
                selectedIDs.remove(member.id)
            } else {
                selectedIDs.insert(member.id)
            }
        } label: {
            VStack(spacing: 6) {
                Text(member.emoji)
                    .font(.system(size: 32))
                Text(member.name)
                    .font(.system(size: 13, weight: .medium))
                    .lineLimit(1)
                if member.isCurrentUser {
                    Text("You")
                        .font(.system(size: 10))
                        .foregroundStyle(.secondary)
                }
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .background(
                isSelected
                    ? Color(hex: member.colorHex).opacity(0.12)
                    : Color.systemBackground,
                in: RoundedRectangle(cornerRadius: 12, style: .continuous)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(
                        isSelected ? Color(hex: member.colorHex) : Color.systemGray4,
                        lineWidth: isSelected ? 2 : 1
                    )
            )
        }
        .buttonStyle(.plain)
    }

    // MARK: - Strategy

    private var strategySection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("How to split?")
                .font(.system(size: 17, weight: .semibold))

            HStack(spacing: 10) {
                ForEach(SplitStrategy.allCases) { s in
                    strategyChip(s)
                }
            }

            Text(strategy.description(for: list.listType))
                .font(.caption)
                .foregroundStyle(.secondary)
        }
    }

    private func strategyChip(_ s: SplitStrategy) -> some View {
        let isSelected = strategy == s
        return Button {
            withAnimation(.easeInOut(duration: 0.2)) {
                strategy = s
            }
        } label: {
            HStack(spacing: 5) {
                Image(systemName: s.icon)
                    .font(.system(size: 12, weight: .medium))
                Text(s.displayName(for: list.listType))
                    .font(.system(size: 13, weight: .medium))
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .background(
                isSelected ? accentColor.opacity(0.12) : Color.systemBackground,
                in: Capsule()
            )
            .overlay(
                Capsule().stroke(isSelected ? accentColor : Color.systemGray4, lineWidth: isSelected ? 1.5 : 1)
            )
            .foregroundStyle(isSelected ? accentColor : .primary)
        }
        .buttonStyle(.plain)
    }

    // MARK: - Preview (By Category / Even Split)

    private var previewSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Assignment Preview")
                .font(.system(size: 17, weight: .semibold))

            ForEach(categoryPreviewData, id: \.shopper.id) { entry in
                HStack(spacing: 10) {
                    Text(entry.shopper.emoji)
                        .font(.system(size: 24))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(entry.shopper.name)
                            .font(.system(size: 15, weight: .medium))
                        if !entry.categories.isEmpty {
                            Text(entry.categories.map(\.emoji).joined(separator: " "))
                                .font(.system(size: 13))
                        }
                    }
                    Spacer()
                    let count = currentAssignment.count(for: entry.shopper.id)
                    Text("\(count) items")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.secondary)
                }
                .padding(12)
                .background(
                    Color(hex: entry.shopper.colorHex).opacity(0.06),
                    in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                )
            }
        }
    }

    // MARK: - Manual Assignment

    private var manualAssignmentSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Assign Items")
                .font(.system(size: 17, weight: .semibold))

            // Summary per shopper
            ForEach(selectedShoppers) { shopper in
                let count = manualAssignment.count(for: shopper.id)
                HStack(spacing: 8) {
                    Circle()
                        .fill(Color(hex: shopper.colorHex))
                        .frame(width: 10, height: 10)
                    Text(shopper.emoji)
                        .font(.system(size: 16))
                    Text(shopper.name)
                        .font(.system(size: 14, weight: .medium))
                    Spacer()
                    Text("\(count) items")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.bottom, 4)

            // Item list with assignment menus
            ForEach(uncheckedItems, id: \.id) { item in
                manualItemRow(item)
            }
        }
    }

    private func manualItemRow(_ item: ListItem) -> some View {
        let assignedShopperID = manualAssignment.shopper(for: item.id)
        let assignedShopper = selectedShoppers.first { $0.id == assignedShopperID }

        return HStack(spacing: 10) {
            Text(item.emoji)
                .font(.system(size: 24))

            Text(item.name)
                .font(.system(size: 15))
                .lineLimit(1)

            Spacer()

            Menu {
                ForEach(selectedShoppers) { shopper in
                    Button {
                        manualAssignment.assign(itemID: item.id, to: shopper.id)
                    } label: {
                        Label {
                            Text(shopper.name)
                        } icon: {
                            Text(shopper.emoji)
                        }
                    }
                }
            } label: {
                HStack(spacing: 5) {
                    if let shopper = assignedShopper {
                        Circle()
                            .fill(Color(hex: shopper.colorHex))
                            .frame(width: 8, height: 8)
                        Text(shopper.name)
                            .font(.system(size: 13, weight: .medium))
                    } else {
                        Text("Assign")
                            .font(.system(size: 13))
                            .foregroundStyle(.secondary)
                    }
                    Image(systemName: "chevron.up.chevron.down")
                        .font(.system(size: 10))
                        .foregroundStyle(.secondary)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 6)
                .background(Color.secondarySystemBackground, in: Capsule())
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
    }

    // MARK: - Split Button

    private var splitButton: some View {
        Button {
            guard ListViewSafety.isAvailable(list, in: modelContext), !list.isSharedViewer else { dismiss(); return }
            let assignment = currentAssignment
            let shoppers = selectedShoppers
            SplitListService.applyAssignment(assignment, to: list, shoppers: shoppers)
            dismiss()
        } label: {
            Label("Split List", systemImage: "person.2.fill")
                .font(.system(size: 17, weight: .semibold))
                .foregroundStyle(.white)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 16)
                .background(
                    canStart ? accentColor : Color.systemGray4,
                    in: RoundedRectangle(cornerRadius: 14, style: .continuous)
                )
        }
        .buttonStyle(.plain)
        .disabled(!canStart)
    }

    // MARK: - Helpers

    private func initializeManualAssignment() {
        guard canStart else { return }
        // Start with all items assigned to the first selected shopper
        manualAssignment = SplitListService.assignAllToFirst(
            items: listItems,
            shoppers: selectedShoppers
        )
    }
}

// MARK: - Preview

#Preview("Split List Setup") {
    SplitListSetupSheet(
        list: ClearList(name: "Weekly Groceries", emoji: "🛒",
                        listType: .grocery, accentColorHex: "#34C759")
    )
    .modelContainer(.preview)
}
