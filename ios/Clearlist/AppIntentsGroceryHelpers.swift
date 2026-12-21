//
//  AppIntentsGroceryHelpers.swift
//  Clearlist
//
//  Shared helpers for the Siri / Shortcuts intents: list lookup, item-name parsing,
//  spoken lists, the AI export and the intents' errors.
//  Uses App Group data only — no SwiftData, no UIKit.
//

import Foundation

// MARK: - List Lookup

/// The grocery intents' list — see `WidgetListSnapshot.primary`. Writes pass
/// `writable: true` so they never target a list the user can only view.
func grocerySnapshot(writable: Bool = false) throws -> WidgetListSnapshot {
    let snapshots = AppGroupService.readWidgetData()
    guard let list = WidgetListSnapshot.primary(in: snapshots, groceryID: AppGroupService.readGroceryListID(), writable: writable) else {
        throw snapshots.isEmpty ? ClearlistIntentError.noGroceryList : ClearlistIntentError.noWritableList
    }
    return list
}

/// The list named `query`: a case-insensitive exact match first, then the first name
/// containing it. `writable` skips view-only lists, for intents that change the list.
func listSnapshot(named query: String, writable: Bool = false,
                  in snapshots: [WidgetListSnapshot] = AppGroupService.readWidgetData()) throws -> WidgetListSnapshot {
    let lists = writable ? snapshots.filter(\.allowsChanges) : snapshots
    guard let list = lists.first(where: { $0.name.localizedCaseInsensitiveCompare(query) == .orderedSame })
            ?? lists.first(where: { $0.name.localizedCaseInsensitiveContains(query) })
    else { throw ClearlistIntentError.listNotFound(query, available: lists.map { "\($0.emoji) \($0.name)" }) }
    return list
}

// MARK: - Parsing & Speech

/// Item names from a Siri / Shortcuts parameter, split by the same rule as in-app voice
/// input ("milk and eggs; bread, also jam" is four items), trimmed, blanks dropped.
func splitItemNames(_ text: String?) -> [String] {
    ItemNameSplitting.names(in: text ?? "")
}

/// Split names, refused whole when they are over the link caps. Nothing is truncated.
func cappedItemNames(_ text: String?) throws -> [String] {
    let names = splitItemNames(text)
    guard LinkConfirmationCopy.acceptableItemNames(names) else { throw ClearlistIntentError.tooManyItems }
    return names
}

/// A whole number to speak, rounded toward zero; never traps on NaN, infinity or
/// amounts beyond `Int` the way `Int(_:)` does (NaN reads as 0).
func spokenInt(_ value: Double) -> Int {
    guard value.isFinite else { return value.isNaN ? 0 : (value > 0 ? Int.max : Int.min) }
    return Int(exactly: value.rounded(.towardZero)) ?? (value > 0 ? Int.max : Int.min)
}

/// A count of items for a spoken reply: "1 item", "3 items", never "1 items" (house style 10; recommended change 1.10).
func spokenItems(_ count: Int) -> String {
    String(AttributedString(localized: "^[\(count) item](inflect: true)").characters)
}

/// Names for a spoken reply: all of them up to 10, otherwise the first 10 "and N more".
func spokenList(_ names: [String]) -> String {
    guard names.count > 10 else { return ListFormatter.localizedString(byJoining: names) }
    return "\(ListFormatter.localizedString(byJoining: Array(names.prefix(10)))), and \(names.count - 10) more"
}

/// The analytics blob the app exports for AI intents; nil until the app has synced one.
func aiExportBlob() -> AIExportBlob? {
    AppGroupService.readAIExport().flatMap { try? JSONDecoder().decode(AIExportBlob.self, from: $0) }
}

// MARK: - Errors

enum ClearlistIntentError: LocalizedError {
    case noGroceryList
    case noWritableList
    case noItems
    case tooManyItems
    case listNotFound(String, available: [String])

    var errorDescription: String? {
        switch self {
        case .noGroceryList:
            return "No grocery list found. Open ClearList first to sync your lists."
        case .noWritableList:
            return "Your lists are view-only, so nothing was changed. Open ClearList to refresh your access."
        case .noItems:
            return "No item names were provided."
        case .tooManyItems:
            return "That's too many items to change at once."
        case .listNotFound(let name, let available):
            let hint = available.isEmpty ? "Open ClearList first to sync your lists." : "Available: \(available.joined(separator: ", "))"
            return "No list named '\(name)' found. \(hint)"
        }
    }
}
