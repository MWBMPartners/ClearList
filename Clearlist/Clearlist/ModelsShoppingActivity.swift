//
//  ModelsShoppingActivity.swift
//  Clearlist
//
//  ActivityAttributes for the Shopping Mode Live Activity.
//  This file is included in both the main app and ClearlistWidget targets.
//

#if canImport(ActivityKit) && os(iOS)
import ActivityKit
import Foundation

/// Pure values, shared with the widget extension and ActivityKit's nonisolated calls.
nonisolated struct ShoppingActivityAttributes: ActivityAttributes {

    // Static — set once when the activity starts
    let listID:         String
    let listName:       String
    let listEmoji:      String
    let totalItems:     Int
    let accentColorHex: String
    let mode:           ShoppingMode
    var accountScope: String? = nil

    enum ShoppingMode: String, Codable, Hashable {
        case solo           // Single-list shopping
        case combined       // Multiple lists combined
        case receiptScan    // Receipt scanning progress
    }

    // Dynamic — updated as items are checked
    struct ContentState: Codable, Hashable {
        var checkedCount: Int
        var currentAisle: String?   // e.g. "🥦 Produce"

        // Enhanced shopping fields
        var estimatedTotal: Double?     // Running total of checked items' prices
        var aisleProgress: Int?         // Number of completed aisles
        var totalAisles: Int?           // Total aisle count

        // Receipt scan mode
        var scanItemsFound: Int?        // Items detected so far
        var scanStoreName: String?      // Detected store name

        // Interactive items for expanded Dynamic Island (max 5 for 4KB limit)
        var currentAisleItems: [LiveActivityItem]?
        var totalItems: Int? = nil

        /// This state after a tap checked or unchecked one item, for when no shopping
        /// screen is running to recompute it: a shown item flips and the count follows,
        /// clamped to `0...total`. An item not shown only moves the count when
        /// `countsUnshownItem` (it belongs to the activity's single list). Nil when nothing changes.
        func reflectingTap(itemID: String, listID: String, checked: Bool, total: Int,
                           countsUnshownItem: Bool) -> Self? {
            var state = self
            if let index = currentAisleItems?.firstIndex(where: { $0.id == itemID && $0.listID == listID }) {
                guard state.currentAisleItems?[index].isChecked != checked else { return nil }
                state.currentAisleItems?[index].isChecked = checked
            } else if !countsUnshownItem {
                return nil
            }
            let total = max(total, 0)
            let current = min(max(checkedCount, 0), total)
            state.checkedCount = checked ? (current < total ? current + 1 : total) : max(current - 1, 0)
            return state
        }
    }
}

/// Represents a single item visible in the expanded Dynamic Island.
/// Keep this small — Live Activity ContentState has a 4KB limit.
nonisolated struct LiveActivityItem: Codable, Hashable {
    let id: String          // ListItem UUID string
    let listID: String      // ClearList UUID string
    let name: String
    let emoji: String
    var isChecked: Bool
}
#endif
