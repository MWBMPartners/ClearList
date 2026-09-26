//
//  AppIntentsCheckOffItemIntent.swift
//  Clearlist
//
//  Siri Shortcut: "Check off milk from my grocery list"
//  Fuzzy-matches the item name and toggles it via the App Group queue.
//

import AppIntents
import Foundation

struct CheckOffItemIntent: AppIntent {

    static let title: LocalizedStringResource = "Check Off Item"
    static let description = IntentDescription(
        "Mark an item as checked on your grocery list.",
        categoryName: "Lists"
    )

    @Parameter(title: "Item Name", description: "The item to check off.")
    var itemName: String

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard AISettings.canCheckOff else {
            throw AISettings.permissionDeniedError(for: "Checking off items")
        }

        guard let snapshot = findGrocerySnapshot() else {
            throw GroceryIntentError.noGroceryList
        }

        let target = itemName.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        let unchecked = snapshot.items.filter { !$0.isChecked }

        // Exact match first, then prefix, then contains
        let match = unchecked.first(where: {
            $0.name.lowercased() == target
        }) ?? unchecked.first(where: {
            $0.name.lowercased().hasPrefix(target)
        }) ?? unchecked.first(where: {
            $0.name.localizedCaseInsensitiveContains(target)
        })

        guard let item = match else {
            return .result(dialog: "I couldn't find \"\(itemName)\" on your grocery list.")
        }

        guard snapshot.allowsChanges else { throw AppGroupInboxError.readOnly }
        guard let scope = snapshot.accountScope else { throw AppGroupInboxError.accountChanged }
        // Persist first; never report or display a successful change if the inbox fails.
        try AppGroupService.enqueueToggle(ToggleQueueItem(
            listID: snapshot.id, itemID: item.id, targetChecked: true, requestedAt: .now
        ), accountScope: scope)
        var snapshots = AppGroupService.readWidgetData()
        if let li = snapshots.firstIndex(where: { $0.id == snapshot.id }),
           let ii = snapshots[li].items.firstIndex(where: { $0.id == item.id }) {
            snapshots[li].items[ii].isChecked = true
            AppGroupService.writeWidgetData(snapshots, accountScope: scope)
        }

        return .result(dialog: "Checked off \(item.emoji) \(item.name).")
    }
}
