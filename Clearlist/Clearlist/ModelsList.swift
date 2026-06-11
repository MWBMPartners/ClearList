//
//  ClearList.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import SwiftData

@Model
final class ClearList {
    var id: UUID
    var name: String
    var emoji: String
    var listType: ListType
    var accentColorHex: String
    var isPinned: Bool
    var isArchived: Bool
    var isPermanent: Bool = false
    var isSplit: Bool = false
    var createdAt: Date
    var updatedAt: Date
    
    // Relationships
    @Relationship(deleteRule: .cascade, inverse: \ListItem.list)
    var items: [ListItem]

    @Relationship(deleteRule: .cascade, inverse: \Recipe.list)
    var recipes: [Recipe] = []
    
    var storeLayout: StoreLayout?

    /// CKShare recordName — set when this list is shared via CloudKit.
    /// Legacy Phase 1 path; superseded by Supabase cooperative sharing below.
    var cloudShareRecordName: String? = nil

    /// True when this list lives in Supabase as a cooperative (multi-user) list.
    /// SwiftData stays the local working copy; SharedListSyncEngine keeps it
    /// in sync with `grocery_lists` / `list_items` over Realtime.
    var isSharedRemotely: Bool = false

    /// The current user's role on this shared list: "owner" | "editor" | "viewer".
    var shareRole: String? = nil

    /// Supabase user id of the list owner. Nil for local-only lists.
    var shareOwnerId: String? = nil

    /// Optional budget in the user's local currency. When set, shown as a
    /// spending-vs-budget bar in ListCard and a warning inside ListDetailView.
    var budget: Double? = nil

    /// Optional reason why the list was archived. One of the preset strings from
    /// `ClearList.archiveReasons` or a custom value. Shown in ArchivedListsView.
    var archiveReason: String? = nil

    /// Set when all items on this list are checked off. Used to trigger the
    /// auto-archive nudge after the list has been 100% complete for 30+ minutes.
    var completedAt: Date? = nil

    /// For permanent (recurring) lists: the start of the current weekly budget window.
    /// When the current week has advanced past this date, budgetCarryover is updated.
    var weeklyBudgetResetDate: Date? = nil

    /// Running carryover balance for permanent lists.
    /// Positive = cumulative savings; negative = cumulative overspend.
    /// Reset to nil when the user manually resets or changes the budget.
    var budgetCarryover: Double? = nil

    static let archiveReasons = ["Completed", "Seasonal", "On Hold", "Replaced"]

    init(
        id: UUID = UUID(),
        name: String,
        emoji: String? = nil,
        listType: ListType = .general,
        accentColorHex: String = "#007AFF",
        isPinned: Bool = false,
        isArchived: Bool = false,
        isPermanent: Bool = false,
        createdAt: Date = Date(),
        updatedAt: Date = Date(),
        items: [ListItem] = [],
        storeLayout: StoreLayout? = nil
    ) {
        self.id = id
        self.name = name
        self.emoji = emoji ?? listType.defaultEmoji
        self.listType = listType
        self.accentColorHex = accentColorHex
        self.isPinned = isPinned
        self.isArchived = isArchived
        self.isPermanent = isPermanent
        self.createdAt = createdAt
        self.updatedAt = updatedAt
        self.items = items
        self.storeLayout = storeLayout
    }
}
// MARK: - Computed Properties

extension ClearList {
    /// Number of unchecked items
    var uncheckedCount: Int {
        items.filter { !$0.isChecked }.count
    }
    
    /// Number of checked items
    var checkedCount: Int {
        items.filter { $0.isChecked }.count
    }
    
    /// Progress as a value between 0 and 1
    var progress: Double {
        guard !items.isEmpty else { return 0 }
        return Double(checkedCount) / Double(items.count)
    }
    
    /// Total number of items
    var totalCount: Int {
        items.count
    }
    
    /// Estimated total price of all items
    var estimatedTotal: Double? {
        let prices = items.compactMap { $0.estimatedPrice }
        guard !prices.isEmpty else { return nil }
        return prices.reduce(0, +)
    }

    /// How far the estimated spend is toward the budget (0.0 – 1.0+).
    /// Returns nil when either budget or estimatedTotal is unset.
    var budgetUsageRatio: Double? {
        guard let b = budget, b > 0, let spent = estimatedTotal else { return nil }
        return spent / b
    }

    /// Semantic colour for the budget bar: green → orange → red as spend climbs.
    var budgetStatusColor: String {
        guard let ratio = budgetUsageRatio else { return "#34C759" }
        if ratio >= 1.0 { return "#FF3B30" }
        if ratio >= 0.8 { return "#FF9500" }
        return "#34C759"
    }

    /// True when the current user can only view (not edit) this shared list.
    var isSharedViewer: Bool {
        isSharedRemotely && shareRole == "viewer"
    }

    /// Unique sorted assignee names across all items
    var assigneeNames: [String] {
        Array(Set(items.compactMap(\.assignedTo))).sorted()
    }

    /// Unchecked items assigned to a specific person
    func uncheckedItems(for assignee: String) -> [ListItem] {
        items.filter { !$0.isChecked && $0.assignedTo == assignee }
    }

    /// Checked items assigned to a specific person
    func checkedItems(for assignee: String) -> [ListItem] {
        items.filter { $0.isChecked && $0.assignedTo == assignee }
    }

    /// Items with no assignee
    var unassignedItems: [ListItem] {
        items.filter { $0.assignedTo == nil }
    }
}

// MARK: - Helper Methods

extension ClearList {
    /// Update the updatedAt timestamp
    func markAsUpdated() {
        updatedAt = Date()
    }
    
    /// Add a new item to the list
    func addItem(_ item: ListItem) {
        items.append(item)
        markAsUpdated()
    }
    
    /// Remove an item from the list
    func removeItem(_ item: ListItem) {
        items.removeAll { $0.id == item.id }
        markAsUpdated()
    }
    
    /// Sort items by aisle category using store layout if available
    func sortedItems() -> [ListItem] {
        if let layout = storeLayout {
            return items.sorted { item1, item2 in
                let index1 = layout.aisleOrder.firstIndex(of: item1.category) ?? Int.max
                let index2 = layout.aisleOrder.firstIndex(of: item2.category) ?? Int.max
                
                if index1 != index2 {
                    return index1 < index2
                } else {
                    return item1.sortOrder < item2.sortOrder
                }
            }
        } else {
            return items.sorted { $0.sortOrder < $1.sortOrder }
        }
    }
    
    /// Group items by category
    func itemsByCategory() -> [AisleCategory: [ListItem]] {
        Dictionary(grouping: items) { $0.category }
    }
}

