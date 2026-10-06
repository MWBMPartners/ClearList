//
//  ViewsBuyAgainSheet.swift
//  Clearlist
//
//  "Buy Again" sheet — shows recent receipt items as pre-selected
//  chips for quick re-shopping.
//

import SwiftUI
import SwiftData

// MARK: - Buy Again Sheet

struct BuyAgainSheet: View {
    let targetList: ClearList
    let accentColor: Color
    /// When non-nil, the sheet is pre-filtered to a specific receipt.
    var preselectedReceipt: Receipt? = nil

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @Query(sort: \Receipt.receiptDate, order: .reverse)
    private var allReceipts: [Receipt]

    @State private var selectedReceiptID: UUID?
    @State private var selectedItems: Set<String> = []  // normalizedName set
    @State private var addedCount = 0

    private var recentReceipts: [Receipt] {
        if let receipt = preselectedReceipt {
            return ListViewSafety.isAvailable(receipt, in: modelContext) ? [receipt] : []
        }
        return Array(allReceipts.prefix(5))
    }

    private var activeReceipt: Receipt? {
        if let id = selectedReceiptID {
            return recentReceipts.first { $0.id == id }
        }
        return recentReceipts.first
    }

    /// Deduplicated items from the active receipt, excluding items already on the target list.
    private var availableItems: [ReceiptItem] {
        guard let receipt = activeReceipt, ListViewSafety.isAvailable(targetList, in: modelContext) else { return [] }
        return Self.newItems(from: receipt.items, excludingListNames: targetList.items.map(\.name))
    }

    /// One line per product, skipping anything already on the list. Both sides are
    /// compared by normalised name, so a re-added "Tesco Milk 2pt" still counts as on the list.
    /// Savings, coupons and refunds (zero or negative lines) are not products to buy again.
    static func newItems(from receiptItems: [ReceiptItem], excludingListNames listNames: [String]) -> [ReceiptItem] {
        var taken = Set(listNames.map { ReceiptScannerService.publicNormalizeName($0) })
        return receiptItems.filter { item in
            guard item.isPurchaseLine else { return false }
            let keys = ReceiptScannerService.matchKeys(name: item.name, normalizedName: item.normalizedName)
            guard taken.isDisjoint(with: keys) else { return false }
            taken.formUnion(keys)
            return true
        }
    }

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if !ListViewSafety.isAvailable(targetList, in: modelContext) {
                    // The list was deleted while the sheet was open: never read it.
                    Color.clear.onAppear { dismiss() }
                } else if recentReceipts.isEmpty {
                    emptyState
                } else {
                    // Receipt picker
                    if preselectedReceipt == nil && recentReceipts.count > 1 {
                        receiptPicker
                    }

                    // Items
                    if availableItems.isEmpty {
                        alreadyOnListState
                    } else {
                        itemsList
                    }

                    // Add button
                    if !availableItems.isEmpty {
                        addButton
                    }
                }
            }
            .navigationTitle("Buy Again")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
            .onAppear {
                if let receipt = preselectedReceipt {
                    selectedReceiptID = receipt.id
                } else {
                    selectedReceiptID = recentReceipts.first?.id
                }
                // Pre-select all available items
                selectedItems = Set(availableItems.map(\.normalizedName))
            }
            .onChange(of: selectedReceiptID) {
                // Re-select all when switching receipts
                selectedItems = Set(availableItems.map(\.normalizedName))
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    // MARK: - Receipt Picker

    private var receiptPicker: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 10) {
                ForEach(recentReceipts, id: \.id) { receipt in
                    let isSelected = receipt.id == (selectedReceiptID ?? recentReceipts.first?.id)
                    Button {
                        selectedReceiptID = receipt.id
                    } label: {
                        VStack(spacing: 4) {
                            Text(receipt.storeEmoji)
                                .font(.system(size: 24))
                            Text(receipt.storeName)
                                .font(.system(size: 12, weight: .medium))
                                .lineLimit(1)
                            Text(receipt.receiptDate.formatted(date: .abbreviated, time: .omitted))
                                .font(.system(size: 10))
                                .foregroundStyle(.secondary)
                        }
                        .frame(width: 80)
                        .padding(.vertical, 8)
                        .background(
                            isSelected ? accentColor.opacity(0.12) : Color.secondarySystemBackground,
                            in: RoundedRectangle(cornerRadius: 10, style: .continuous)
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .stroke(isSelected ? accentColor : .clear, lineWidth: 1.5)
                        )
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
        }
    }

    // MARK: - Items List

    private var itemsList: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                ForEach(availableItems, id: \.id) { item in
                    let isSelected = selectedItems.contains(item.normalizedName)

                    Button {
                        withAnimation(.spring(response: 0.25, dampingFraction: 0.7)) {
                            if isSelected {
                                _ = selectedItems.remove(item.normalizedName)
                            } else {
                                _ = selectedItems.insert(item.normalizedName)
                            }
                        }
                    } label: {
                        HStack(spacing: 12) {
                            Text(item.emoji)
                                .font(.system(size: 28))
                                .frame(width: 36)

                            VStack(alignment: .leading, spacing: 2) {
                                Text(item.name)
                                    .font(.system(size: 16, weight: .medium))
                                    .foregroundStyle(.primary)
                                if item.quantity > 1 {
                                    Text("Qty: \(item.quantity)")
                                        .font(.system(size: 12))
                                        .foregroundStyle(.secondary)
                                }
                            }

                            Spacer()

                            Image(systemName: isSelected ? "checkmark.circle.fill" : "circle")
                                .font(.system(size: 22))
                                .foregroundStyle(isSelected ? accentColor : Color.systemGray4)
                        }
                        .padding(.horizontal, 16)
                        .padding(.vertical, 10)
                    }
                    .buttonStyle(.plain)

                    if item.id != availableItems.last?.id {
                        Divider().padding(.leading, 64)
                    }
                }
            }
        }
    }

    // MARK: - Add Button

    private var addButton: some View {
        VStack(spacing: 8) {
            if addedCount > 0 {
                Text("\(addedCount) item\(addedCount == 1 ? "" : "s") added")
                    .font(.system(size: 13))
                    .foregroundStyle(accentColor)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            Button {
                addSelectedItems()
            } label: {
                Text("Add \(selectedItems.count) Item\(selectedItems.count == 1 ? "" : "s") to List")
                    .font(.system(size: 17, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 14)
                    .background(
                        selectedItems.isEmpty ? Color.systemGray4 : accentColor,
                        in: RoundedRectangle(cornerRadius: 12, style: .continuous)
                    )
            }
            .buttonStyle(.plain)
            .disabled(selectedItems.isEmpty)
            .padding(.horizontal, 16)
            .padding(.bottom, 16)
        }
        .background(.regularMaterial)
        .animation(.easeInOut(duration: 0.2), value: addedCount)
    }

    // MARK: - Empty States

    private var emptyState: some View {
        VStack(spacing: 12) {
            Spacer()
            Text("🧾")
                .font(.system(size: 48))
            Text("No Receipts Yet")
                .font(.system(size: 18, weight: .semibold))
            Text("Scan a receipt to start building\nyour Buy Again suggestions.")
                .font(.system(size: 14))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
            Spacer()
        }
        .frame(maxWidth: .infinity)
    }

    private var alreadyOnListState: some View {
        VStack(spacing: 12) {
            Spacer()
            Text("✅")
                .font(.system(size: 48))
            Text("All items already on list")
                .font(.system(size: 16, weight: .medium))
                .foregroundStyle(.secondary)
            Spacer()
        }
        .frame(maxWidth: .infinity)
    }

    // MARK: - Logic

    private func addSelectedItems() {
        guard ListViewSafety.isAvailable(targetList, in: modelContext), !targetList.isSharedViewer else { return }
        var count = 0

        for receiptItem in availableItems where selectedItems.contains(receiptItem.normalizedName) {
            let listItem = ListItem(
                name: receiptItem.name,
                emoji: receiptItem.emoji,
                quantity: Double(receiptItem.safeQuantity),
                unit: "each",
                category: receiptItem.category,
                sortOrder: targetList.nextSortOrder
            )
            modelContext.insert(listItem)
            targetList.items.append(listItem)
            // Collaborators on a shared list get the new items like any other add.
            SharedListSyncEngine.shared.itemAdded(listItem, in: targetList)
            count += 1
        }

        targetList.markAsUpdated()
        addedCount = count
        selectedItems.removeAll()

        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif

        // Auto-dismiss after short delay
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) {
            dismiss()
        }
    }
}
