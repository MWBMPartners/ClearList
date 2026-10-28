//
//  ServicesClearlistAPI.swift
//  Clearlist
//
//  The App Group inbox writes shared by the App Intents. Reads go straight to
//  AppGroupService snapshots (see AppIntentsGroceryHelpers.swift).
//

import Foundation

struct ClearlistLocalAPI {
    private let capturedScope = try? AppGroupService.activeAccountScope()

    /// A write only lands in the account that was active when the intent started.
    private func mutationScope() throws -> String {
        guard let capturedScope, capturedScope == (try AppGroupService.activeAccountScope()) else { throw AppGroupInboxError.accountChanged }
        return capturedScope
    }

    func addItems(to listID: String, items: [ImportItem], recipeSource: String?) throws {
        let scope = try mutationScope()
        guard AppGroupService.readLists().contains(where: { $0.id == listID && $0.accountScope == scope }) else { throw AppGroupInboxError.accountChanged }
        try AppGroupService.enqueue(ImportQueueItem(
            listID: listID,
            items: items,
            recipeSource: recipeSource,
            addedAt: .now
        ), accountScope: scope)
        CompanionInbox.didEnqueue()
    }

    func createList(name: String, type: String, items: [String]) throws {
        let scope = try mutationScope()
        try AppGroupService.enqueueCreateList(CreateListQueueItem(
            name: name,
            listTypeRaw: type,
            emoji: nil,
            itemNames: items,
            requestedAt: .now
        ), accountScope: scope)
        CompanionInbox.didEnqueue()
    }

    /// Checks off the best unchecked match in `list` for each spoken name and returns
    /// the items matched, aligned with `names` (nil where nothing matched). An item
    /// taken by an earlier name is never matched twice.
    func checkOff(_ names: [String], in list: WidgetListSnapshot) throws -> [WidgetItemSnapshot?] {
        guard list.allowsChanges else { throw AppGroupInboxError.readOnly }
        let scope = try mutationScope()
        guard list.accountScope == scope else { throw AppGroupInboxError.accountChanged }
        var unchecked = list.items.filter { !$0.isChecked }
        return try names.map { name -> WidgetItemSnapshot? in
            guard let match = Self.bestMatch(for: name, in: unchecked) else { return nil }
            try CompanionInbox.enqueueToggle(listID: list.id, itemID: match.id, checked: true, accountScope: scope)
            unchecked.removeAll { $0.id == match.id }
            return match
        }
    }

    /// The item a spoken name means: case-insensitive exact name, then prefix, then
    /// contains. A blank name matches nothing.
    static func bestMatch(for name: String, in items: [WidgetItemSnapshot]) -> WidgetItemSnapshot? {
        let target = name.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        guard !target.isEmpty else { return nil }
        return items.first { $0.name.lowercased() == target }
            ?? items.first { $0.name.lowercased().hasPrefix(target) }
            ?? items.first { $0.name.localizedCaseInsensitiveContains(target) }
    }

    func generatePackingList(_ trip: TravelImportItem) throws {
        let scope = try mutationScope()
        try AppGroupService.enqueueTravelImport(trip, accountScope: scope)
        CompanionInbox.didEnqueue()
    }
}
