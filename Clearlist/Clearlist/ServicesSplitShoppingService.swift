//
//  ServicesSplitShoppingService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 27/02/2026.
//

import Foundation

// MARK: - Split Shopper

/// A lightweight value type representing a person participating in split shopping.
struct SplitShopper: Identifiable, Equatable {
    let id: UUID
    let name: String
    let emoji: String
    let colorHex: String
    let isCurrentUser: Bool

    init(from member: HouseholdMember) {
        self.id = member.id
        self.name = member.name
        self.emoji = member.emoji
        self.colorHex = member.colorHex
        self.isCurrentUser = member.isCurrentUser
    }
}

// MARK: - Split Assignment

/// Maps item IDs to shopper IDs. Used during setup preview before persisting.
struct SplitAssignment: Equatable {
    var assignments: [UUID: UUID]  // itemID → shopperID

    /// Returns item IDs assigned to a specific shopper.
    func itemIDs(for shopperID: UUID) -> [UUID] {
        assignments.filter { $0.value == shopperID }.map(\.key)
    }

    /// Returns the shopper ID assigned to a specific item.
    func shopper(for itemID: UUID) -> UUID? {
        assignments[itemID]
    }

    /// Reassign an item to a different shopper.
    mutating func assign(itemID: UUID, to shopperID: UUID) {
        assignments[itemID] = shopperID
    }

    /// Number of items assigned to a shopper.
    func count(for shopperID: UUID) -> Int {
        assignments.values.filter { $0 == shopperID }.count
    }
}

// MARK: - Split List Service

/// Handles the logic for dividing a list between multiple people.
struct SplitListService {

    // MARK: - Assign By Category

    /// Groups unchecked items by category and round-robins category groups
    /// across shoppers to balance the load.
    static func assignByCategory(
        items: [ListItem],
        shoppers: [SplitShopper],
        order: [AisleCategory]
    ) -> SplitAssignment {
        guard !shoppers.isEmpty else { return SplitAssignment(assignments: [:]) }
        guard shoppers.count > 1 else {
            let all = Dictionary(items.filter { !$0.isChecked }.map { ($0.id, shoppers[0].id) },
                                 uniquingKeysWith: { first, _ in first })
            return SplitAssignment(assignments: all)
        }

        let unchecked = items.filter { !$0.isChecked }
        let grouped = Dictionary(grouping: unchecked) { $0.category }

        let knownOrder = order.filter { grouped[$0] != nil }
        let extra = grouped.keys.filter { !order.contains($0) }.sorted { $0.rawValue < $1.rawValue }
        let orderedCategories = knownOrder + extra

        var assignments: [UUID: UUID] = [:]
        var shopperIndex = 0

        for category in orderedCategories {
            guard let categoryItems = grouped[category] else { continue }
            let shopperID = shoppers[shopperIndex % shoppers.count].id

            for item in categoryItems {
                assignments[item.id] = shopperID
            }

            shopperIndex += 1
        }

        return SplitAssignment(assignments: assignments)
    }

    // MARK: - Assign Even Split

    /// Distributes unchecked items one-by-one across shoppers in round-robin.
    static func assignEvenSplit(
        items: [ListItem],
        shoppers: [SplitShopper]
    ) -> SplitAssignment {
        guard !shoppers.isEmpty else { return SplitAssignment(assignments: [:]) }

        let unchecked = items.filter { !$0.isChecked }
        var assignments: [UUID: UUID] = [:]

        for (index, item) in unchecked.enumerated() {
            assignments[item.id] = shoppers[index % shoppers.count].id
        }

        return SplitAssignment(assignments: assignments)
    }

    // MARK: - Assign All to First (for Manual starting point)

    /// Creates an assignment with all unchecked items assigned to the first shopper.
    static func assignAllToFirst(
        items: [ListItem],
        shoppers: [SplitShopper]
    ) -> SplitAssignment {
        guard let first = shoppers.first else { return SplitAssignment(assignments: [:]) }
        let unchecked = items.filter { !$0.isChecked }
        let all = Dictionary(unchecked.map { ($0.id, first.id) }, uniquingKeysWith: { existing, _ in existing })
        return SplitAssignment(assignments: all)
    }

    // MARK: - Apply Assignment (Persist)

    /// Writes the in-memory assignment to `ListItem.assignedTo` and marks the list as split.
    static func applyAssignment(
        _ assignment: SplitAssignment,
        to list: ClearList,
        shoppers: [SplitShopper]
    ) {
        let shopperLookup = Dictionary(shoppers.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })

        for item in list.items where !item.isChecked {
            if let shopperID = assignment.assignments[item.id],
               let name = shopperLookup[shopperID] {
                item.assignedTo = name
            }
        }

        list.isSplit = true
        list.markAsUpdated()
    }

    // MARK: - Clear Assignments

    /// Removes all assignments and marks the list as no longer split.
    static func clearAssignments(for list: ClearList) {
        for item in list.items {
            item.assignedTo = nil
        }
        list.isSplit = false
        list.markAsUpdated()
    }

    // MARK: - Progress

    /// Calculates progress for a named assignee from persisted assignments.
    static func progress(
        for assigneeName: String,
        in list: ClearList
    ) -> (checked: Int, total: Int) {
        let assigned = list.items.filter { $0.assignedTo == assigneeName }
        let checked = assigned.filter(\.isChecked).count
        return (checked: checked, total: assigned.count)
    }

    /// Calculates a shopper's progress from an in-memory assignment (for preview).
    static func progress(
        for shopperID: UUID,
        assignment: SplitAssignment,
        items: [ListItem]
    ) -> (checked: Int, total: Int) {
        let assignedIDs = Set(assignment.itemIDs(for: shopperID))
        let assignedItems = items.filter { assignedIDs.contains($0.id) }
        let checked = assignedItems.filter(\.isChecked).count
        return (checked: checked, total: assignedItems.count)
    }

    // MARK: - Category Preview

    /// Returns a preview of which categories are assigned to which shopper.
    static func categoryPreview(
        assignment: SplitAssignment,
        items: [ListItem],
        shoppers: [SplitShopper]
    ) -> [(shopper: SplitShopper, categories: [AisleCategory])] {
        shoppers.map { shopper in
            let itemIDs = Set(assignment.itemIDs(for: shopper.id))
            let categories = Array(Set(
                items.filter { itemIDs.contains($0.id) }.map(\.category)
            )).sorted { $0.rawValue < $1.rawValue }
            return (shopper: shopper, categories: categories)
        }
    }
}

// MARK: - Legacy Alias

/// Temporary alias so existing references compile during migration.
typealias SplitShoppingService = SplitListService
