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
    var id: UUID = UUID()
    var name: String = ""
    var emoji: String = "📝"
    var listType: ListType = ListType.general
    var accentColorHex: String = "#007AFF"
    var isPinned: Bool = false
    var isArchived: Bool = false
    var isPermanent: Bool = false
    var isSplit: Bool = false
    /// Reusable starting point (holiday packing, party shop). Hidden from the
    /// everyday lists; starting one copies its items into a fresh list.
    var isTemplate: Bool = false
    var createdAt: Date = Date()
    var updatedAt: Date = Date()

    // CloudKit requires to-many relationships to be optional. Call sites keep using
    // `items` / `recipes`, which read and write these stored relationships.
    @Relationship(deleteRule: .cascade, inverse: \ListItem.list)
    var storedItems: [ListItem]? = []

    var items: [ListItem] {
        get { storedItems ?? [] }
        set { storedItems = newValue }
        _modify {
            var copy = storedItems ?? []
            yield &copy
            storedItems = copy
        }
    }

    @Relationship(deleteRule: .cascade, inverse: \Recipe.list)
    var storedRecipes: [Recipe]? = []

    var recipes: [Recipe] {
        get { storedRecipes ?? [] }
        set { storedRecipes = newValue }
        _modify {
            var copy = storedRecipes ?? []
            yield &copy
            storedRecipes = copy
        }
    }
    
    var storeLayout: StoreLayout?

    /// CKShare recordName — set when this list is shared via CloudKit.
    /// Legacy Phase 1 path; superseded by Supabase cooperative sharing below.
    var cloudShareRecordName: String? = nil

    /// True when this list lives in Supabase as a cooperative (multi-user) list.
    /// SwiftData stays the local working copy; SharedListSyncEngine keeps it
    /// in sync with `grocery_lists` / `list_items` over Realtime.
    var isSharedRemotely: Bool = false

    /// Collaboration copies belong to one Supabase identity. Nil legacy copies
    /// remain quarantined until their owner can be established safely.
    var sharedAccountScope: String? = nil
    /// The account that first backed up this personal iCloud-owned list.
    var backupAccountScope: String? = nil
    var legacyRecoveryCompleted: Bool = false

    func isVisible(in scope: String) -> Bool {
        !isSharedRemotely || (scope != "guest" && sharedAccountScope == scope)
    }

    func isEligibleForBackup(in scope: String) -> Bool {
        scope != "guest" && !isSharedRemotely && backupAccountScope == scope
    }

    @MainActor var isVisibleToCurrentAccount: Bool {
        isVisible(in: SupabaseManager.shared.accountScope)
    }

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
        self.backupAccountScope = "unassigned"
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
        return prices.moneySum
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
        isSharedRemotely && (shareRole == "viewer" || shareRole == "revoked")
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
    
    /// Sort order that places a newly inserted item after every existing one.
    var nextSortOrder: Int {
        (items.map(\.sortOrder).max() ?? -1) + 1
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

// MARK: - Collected Items

/// The item waiting in an undo-delete window, persisted so a relaunch can
/// finish the delete if the app was killed first.
enum PendingItemDelete {
    private static let key = "clearlist.pendingItemDelete"

    static var recordedID: UUID? {
        UserDefaults.standard.string(forKey: key).flatMap(UUID.init(uuidString:))
    }

    static func record(_ id: UUID) {
        UserDefaults.standard.set(id.uuidString, forKey: key)
    }

    static func clear() {
        UserDefaults.standard.removeObject(forKey: key)
    }
}

extension ClearList {
    var collectedItems: [ListItem] { items.filter(\.isChecked) }
}

enum CollectedItems {
    /// Deletes every checked item. `beforeDelete` runs for each item while it
    /// still exists, so shared lists can send the delete to other members.
    @discardableResult
    static func clear(
        from list: ClearList,
        in context: ModelContext,
        beforeDelete: (ListItem) -> Void = { _ in }
    ) -> Int {
        let collected = list.collectedItems
        guard !collected.isEmpty else { return 0 }
        for item in collected {
            beforeDelete(item)
            list.removeItem(item)
            context.delete(item)
        }
        list.completedAt = nil
        list.markAsUpdated()
        return collected.count
    }
}

/// When a permanent list finishes a shop, keep a dated copy of what was bought
/// in the archive, then clear those items so the list is ready to refill.
@MainActor
enum PermanentListCycle {
    @discardableResult
    static func archiveTripAndClear(
        _ list: ClearList,
        in context: ModelContext,
        on date: Date = Date(),
        beforeDelete: (ListItem) -> Void = { _ in }
    ) -> Int {
        let checked = list.collectedItems
        guard !checked.isEmpty else { return 0 }

        let formatter = DateFormatter()
        formatter.dateStyle = .medium
        formatter.timeStyle = .none

        let archive = ClearList(
            name: "\(list.name) · \(formatter.string(from: date))",
            emoji: list.emoji,
            listType: list.listType,
            accentColorHex: list.accentColorHex
        )
        archive.isArchived = true
        archive.archiveReason = "Completed"
        AccountDataMigration.bindNewPersonalList(archive)
        context.insert(archive)

        for item in checked {
            let copy = ListTemplates.copy(of: item, keepChecked: true)
            copy.list = archive
            context.insert(copy)
        }
        return CollectedItems.clear(from: list, in: context, beforeDelete: beforeDelete)
    }
}

// MARK: - Templates

@MainActor
enum ListTemplates {
    /// Copies a template into a new everyday list with every item unchecked.
    @discardableResult
    static func startList(
        from template: ClearList,
        named name: String? = nil,
        in context: ModelContext
    ) -> ClearList {
        let trimmed = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let list = ClearList(
            name: trimmed.isEmpty ? template.name : trimmed,
            emoji: template.emoji,
            listType: template.listType,
            accentColorHex: template.accentColorHex
        )
        list.budget = template.budget
        list.storeLayout = template.storeLayout
        AccountDataMigration.bindNewPersonalList(list)
        context.insert(list)
        copyItems(from: template, to: list, in: context)
        return list
    }

    /// Saves a copy of `list` as a template and leaves the original untouched.
    @discardableResult
    static func saveAsTemplate(_ list: ClearList, in context: ModelContext) -> ClearList {
        let template = ClearList(
            name: list.name,
            emoji: list.emoji,
            listType: list.listType,
            accentColorHex: list.accentColorHex
        )
        template.isTemplate = true
        template.budget = list.budget
        template.storeLayout = list.storeLayout
        AccountDataMigration.bindNewPersonalList(template)
        context.insert(template)
        copyItems(from: list, to: template, in: context)
        return template
    }

    static func copy(of item: ListItem, keepChecked: Bool = false) -> ListItem {
        let copy = ListItem(
            name: item.name,
            emoji: item.emoji,
            quantity: item.quantity,
            unit: item.unit,
            category: item.category,
            isChecked: keepChecked && item.isChecked,
            notes: item.notes,
            estimatedPrice: item.estimatedPrice,
            isRecurring: item.isRecurring,
            recurringInterval: item.recurringInterval,
            recipeSource: item.recipeSource,
            sortOrder: item.sortOrder
        )
        if copy.isChecked {
            copy.checkedAt = item.checkedAt
            copy.checkedBy = item.checkedBy
        }
        return copy
    }

    private static func copyItems(from source: ClearList, to destination: ClearList, in context: ModelContext) {
        for item in source.items.sorted(by: { $0.sortOrder < $1.sortOrder }) {
            let copy = copy(of: item)
            copy.list = destination
            context.insert(copy)
        }
        destination.markAsUpdated()
    }
}

