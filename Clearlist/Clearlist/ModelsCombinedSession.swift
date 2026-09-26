//
//  ModelsCombinedSession.swift
//  Clearlist
//
//  In-memory model for a combined shopping session that merges items
//  from multiple lists. Not persisted to SwiftData — exists only
//  during an active shopping session.
//

import Foundation
import SwiftUI

// MARK: - Combined Shopping Session

@Observable
final class CombinedShoppingSession: Identifiable {
    let id = UUID()
    let sourceLists: [ClearList]
    let startedAt = Date()

    /// All items from all source lists, deduplicated by name.
    private(set) var allItems: [CombinedItem]

    var totalCount: Int { allItems.count }
    var checkedCount: Int { allItems.filter(\.isChecked).count }
    var progress: Double {
        guard totalCount > 0 else { return 0 }
        return Double(checkedCount) / Double(totalCount)
    }
    var isComplete: Bool { checkedCount == totalCount }

    /// Combined display name for the session.
    var displayName: String {
        if sourceLists.count == 1 { return sourceLists[0].name }
        return "\(sourceLists.count) lists combined"
    }

    /// Combined emoji (first list's emoji or cart).
    var displayEmoji: String {
        sourceLists.first?.emoji ?? "🛒"
    }

    /// Accent colour hex from the primary list.
    var accentColorHex: String {
        sourceLists.first?.accentColorHex ?? "#007AFF"
    }

    init(lists: [ClearList]) {
        let editableLists = lists.filter { !$0.isSharedViewer }
        self.sourceLists = editableLists
        self.allItems = Self.mergeItems(from: editableLists)
    }

    // MARK: Actions

    /// Check off a combined item — propagates to all underlying source items.
    func checkItem(_ item: CombinedItem, userName: String? = nil) {
        guard let idx = allItems.firstIndex(where: { $0.id == item.id }),
              allItems[idx].canEdit else { return }
        for sourceItem in allItems[idx].sourceItems {
            if !sourceItem.isChecked {
                sourceItem.toggleChecked(by: userName)
                sourceItem.list?.markAsUpdated()
            }
        }
    }

    /// Uncheck a combined item — propagates to all underlying source items.
    func uncheckItem(_ item: CombinedItem) {
        guard let idx = allItems.firstIndex(where: { $0.id == item.id }),
              allItems[idx].canEdit else { return }
        for sourceItem in allItems[idx].sourceItems {
            if sourceItem.isChecked {
                sourceItem.toggleChecked()
                sourceItem.list?.markAsUpdated()
            }
        }
    }

    // MARK: Merge

    private static func mergeItems(from lists: [ClearList]) -> [CombinedItem] {
        var seen: [String: CombinedItem] = [:]  // key: lowercased name

        for list in lists {
            for item in list.items where !item.isChecked {
                let key = item.name.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
                if var existing = seen[key] {
                    // Same name + same unit → merge quantities
                    if existing.unit == item.unit {
                        existing.quantity += item.quantity
                        existing.sourceItems.append(item)
                        existing.sourceListNames.insert(list.name)
                        seen[key] = existing
                    } else {
                        // Different unit → keep as separate entry
                        let altKey = key + "_\(item.unit)"
                        if var altExisting = seen[altKey] {
                            altExisting.quantity += item.quantity
                            altExisting.sourceItems.append(item)
                            altExisting.sourceListNames.insert(list.name)
                            seen[altKey] = altExisting
                        } else {
                            seen[altKey] = CombinedItem(
                                name: item.name,
                                emoji: item.emoji,
                                quantity: item.quantity,
                                unit: item.unit,
                                category: item.category,
                                sourceItems: [item],
                                sourceListNames: [list.name]
                            )
                        }
                    }
                } else {
                    seen[key] = CombinedItem(
                        name: item.name,
                        emoji: item.emoji,
                        quantity: item.quantity,
                        unit: item.unit,
                        category: item.category,
                        sourceItems: [item],
                        sourceListNames: [list.name]
                    )
                }
            }
        }

        return Array(seen.values).sorted { a, b in
            if a.category.rawValue != b.category.rawValue {
                return a.category.rawValue < b.category.rawValue
            }
            return a.name.localizedCaseInsensitiveCompare(b.name) == .orderedAscending
        }
    }
}

// MARK: - Combined Item

struct CombinedItem: Identifiable {
    let id = UUID()
    var name: String
    var emoji: String
    var quantity: Double
    var unit: String
    var category: AisleCategory
    /// Derive state from the live source models, including collaborator updates.
    var isChecked: Bool { !sourceItems.isEmpty && sourceItems.allSatisfy(\.isChecked) }
    var canEdit: Bool {
        !sourceItems.isEmpty && sourceItems.allSatisfy { $0.list?.isSharedViewer == false }
    }
    /// The original ListItem(s) this was derived from.
    var sourceItems: [ListItem]
    /// Names of source lists this item came from.
    var sourceListNames: Set<String>

    var quantityText: String {
        if quantity == 1 && unit == "each" { return "" }
        let fmt = NumberFormatter()
        fmt.minimumFractionDigits = 0
        fmt.maximumFractionDigits = 2
        let qStr = fmt.string(from: NSNumber(value: quantity)) ?? "\(quantity)"
        return "\(qStr) \(unit)"
    }

    var sourceLabel: String {
        let names = sourceListNames.sorted()
        if names.count == 1 { return names[0] }
        return names.joined(separator: ", ")
    }
}
