//
//  AppIntentsGroceryHelpers.swift
//  Clearlist
//
//  Shared helpers for all grocery-focused Siri intents.
//  Uses App Group data only — no SwiftData, no UIKit.
//

import Foundation

// MARK: - Grocery Snapshot Lookup

/// The grocery intents' list — see `WidgetListSnapshot.primary`. Writes pass
/// `writable: true` so they never target a list the user can only view.
func grocerySnapshot(writable: Bool = false) throws -> WidgetListSnapshot {
    let snapshots = AppGroupService.readWidgetData()
    guard let list = WidgetListSnapshot.primary(in: snapshots, groceryID: AppGroupService.readGroceryListID(), writable: writable) else {
        throw snapshots.isEmpty ? GroceryIntentError.noGroceryList : GroceryIntentError.noWritableList
    }
    return list
}

// MARK: - Grocery Intent Errors

enum GroceryIntentError: LocalizedError {
    case noGroceryList
    case noWritableList
    case noItems

    var errorDescription: String? {
        switch self {
        case .noGroceryList:
            return "No grocery list found. Open Clearlist first to sync your lists."
        case .noWritableList:
            return "Your lists are view-only, so nothing was changed. Open Clearlist to refresh your access."
        case .noItems:
            return "No item names were provided."
        }
    }
}
