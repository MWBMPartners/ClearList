//
//  AppIntentsGroceryHelpers.swift
//  Clearlist
//
//  Shared helpers for all grocery-focused Siri intents.
//  Uses App Group data only — no SwiftData, no UIKit.
//

import Foundation
import Combine

// MARK: - Grocery Snapshot Lookup

/// Finds the user's primary grocery list from App Group widget data.
/// Priority: stored grocery list ID → first pinned list → first list.
func findGrocerySnapshot() -> WidgetListSnapshot? {
    let allSnapshots = AppGroupService.readWidgetData()

    if let id = AppGroupService.readGroceryListID(),
       let snap = allSnapshots.first(where: { $0.id == id }) {
        return snap
    }

    return allSnapshots.first(where: { $0.isPinned }) ?? allSnapshots.first
}

// MARK: - Grocery Intent Errors

enum GroceryIntentError: LocalizedError {
    case noGroceryList
    case noItems

    var errorDescription: String? {
        switch self {
        case .noGroceryList:
            return "No grocery list found. Open Clearlist first to sync your lists."
        case .noItems:
            return "No item names were provided."
        }
    }
}
