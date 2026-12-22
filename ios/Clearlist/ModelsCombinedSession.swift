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
import SwiftData

// MARK: - Combined Shopping Session

@Observable
final class CombinedShoppingSession: Identifiable {
    let id = UUID()
    private let selectedLists: [ClearList]
    private let originallySharedListIDs: Set<UUID>
    private let originallyPersistedLists: Set<ObjectIdentifier>
    private var participatingItemIDs: Set<UUID>

    /// Re-evaluate membership and access against the live source models.
    var sourceLists: [ClearList] {
        selectedLists.filter { list in
            guard !list.isDeleted,
                  !originallyPersistedLists.contains(ObjectIdentifier(list)) || list.modelContext != nil else { return false }
            return !list.isArchived && !list.isSharedViewer
                && (!originallySharedListIDs.contains(list.id) || list.isSharedRemotely)
        }
    }

    /// All items from all source lists, deduplicated by name.
    var allItems: [CombinedItem] {
        Self.mergeItems(from: sourceLists, participatingIDs: participatingItemIDs)
    }

    var totalCount: Int { allItems.count }
    var checkedCount: Int { allItems.filter(\.isChecked).count }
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
        self.selectedLists = editableLists
        self.originallyPersistedLists = Set(editableLists.filter { $0.modelContext != nil }.map(ObjectIdentifier.init))
        self.originallySharedListIDs = Set(editableLists.filter(\.isSharedRemotely).map(\.id))
        self.participatingItemIDs = Set(editableLists.flatMap(\.items).filter(\.isOpen).map(\.id))
    }

    /// Reading this value observes relationship, permission and item changes in
    /// SwiftUI. The view records new participants before the next remote check.
    var membershipFingerprint: [String] {
        sourceLists.flatMap { list in
            [list.id.uuidString + list.name] + list.items.filter { !$0.isDeleted }.map { item in
                "\(item.id)|\(item.name)|\(item.unit)|\(item.quantity)|\(item.isChecked)|\(item.isCrossedOut)|\(item.category.rawValue)"
            }
        }
    }

    func refreshMembership() {
        let liveItems = sourceLists.flatMap(\.items).filter { !$0.isDeleted }
        participatingItemIDs.formIntersection(Set(liveItems.map(\.id)))
        participatingItemIDs.formUnion(liveItems.filter(\.isOpen).map(\.id))
    }

    // MARK: Actions

    /// Check off a combined item — propagates to all underlying source items.
    @discardableResult
    func checkItem(_ item: CombinedItem, userName: String? = nil) -> [ListItem] {
        refreshMembership()
        guard let current = allItems.first(where: { $0.id == item.id }), current.canEdit else { return [] }
        let changed = current.sourceItems.filter { !$0.isChecked }
        for sourceItem in changed {
            sourceItem.toggleChecked(by: userName)
            sourceItem.list?.markAsUpdated()
        }
        return changed
    }

    /// Uncheck a combined item — propagates to all current source items.
    @discardableResult
    func uncheckItem(_ item: CombinedItem) -> [ListItem] {
        refreshMembership()
        guard let current = allItems.first(where: { $0.id == item.id }), current.canEdit else { return [] }
        let changed = current.sourceItems.filter(\.isChecked)
        for sourceItem in changed {
            sourceItem.toggleChecked()
            sourceItem.list?.markAsUpdated()
        }
        return changed
    }

    // MARK: Merge

    private static func mergeItems(from lists: [ClearList], participatingIDs: Set<UUID>) -> [CombinedItem] {
        var seen: [String: CombinedItem] = [:]
        // Each id once: CloudKit can briefly mirror a shared row twice. Crossed-out
        // items are left out (decision D4): a merged row can't show a partial cross-out.
        let rows = lists.flatMap { list in
            ListViewSafety.uniqueByID(list.items)
                .filter { !$0.isCrossedOut && (!$0.isChecked || participatingIDs.contains($0.id)) }
                .map { (list: list, item: $0) }
        }
        // An item shown in two of these lists is one thing to get (V2 A12): its main row first, so it is the one shown.
        var placed: [UUID: String] = [:]
        for (list, item) in rows.filter({ $0.item.sameItemID == nil }) + rows.filter({ $0.item.sameItemID != nil }) {
            let identity = ItemPlaces.identity(item)
            if let key = placed[identity], var existing = seen[key] {
                // A shared list's row stays as it is; the person's own rows are got together.
                if !list.isSharedRemotely {
                    existing.sourceItems.append(item)
                    existing.sourceListNames.insert(list.name)
                    seen[key] = existing
                }
                continue
            }
            let name = item.name.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
            // Length-prefixing keeps names/units containing separators distinct.
            let key = "\(name.utf8.count):\(name)\(item.unit)"
            placed[identity] = key
            if var existing = seen[key] {
                existing.quantity += item.quantity
                existing.sourceItems.append(item)
                existing.sourceListNames.insert(list.name)
                seen[key] = existing
            } else {
                seen[key] = CombinedItem(id: key, name: item.name, emoji: item.emoji,
                    quantity: item.quantity, unit: item.unit, category: item.category,
                    sourceItems: [item], sourceListNames: [list.name])
            }
        }
        return Array(seen.values).sorted { a, b in
            if a.category.rawValue != b.category.rawValue { return a.category.rawValue < b.category.rawValue }
            return a.name.localizedCaseInsensitiveCompare(b.name) == .orderedAscending
        }
    }
}

// MARK: - Combined Item

struct CombinedItem: Identifiable {
    let id: String
    var name: String
    var emoji: String
    var quantity: Double
    var unit: String
    var category: AisleCategory
    /// Derive state from the live source models, including collaborator updates.
    var isChecked: Bool { !sourceItems.isEmpty && sourceItems.allSatisfy(\.isChecked) }
    /// Never: crossed-out source items aren't merged in (decision D4).
    var isCrossedOut: Bool { false }
    var canEdit: Bool {
        !sourceItems.isEmpty && sourceItems.allSatisfy { $0.isDeleted == false && $0.list?.isSharedViewer == false }
    }
    /// The original ListItem(s) this was derived from.
    var sourceItems: [ListItem]
    /// Names of source lists this item came from.
    var sourceListNames: Set<String>

    var quantityText: String { QuantityFormat.text(quantity, unit: unit) }

    var sourceLabel: String { sourceListNames.sorted().joined(separator: ", ") }
}
