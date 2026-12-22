//
//  ServicesItemPlaces.swift
//  Clearlist
//
//  One item shown in several lists (ClearList V2 A12, UNI-04). The item lives in one place. Another list holds a plain row
//  that points to it (`ListItem.sameItemID`): the name and nothing that could be counted, billed or reminded twice. A
//  shared list gets a copy of the parts the person saw and approved. Removing one place leaves the others; when the one
//  with the details is removed, they move to another of the person's own rows. Also moving an item out of "Kept for later".
//  Android: `core/data` `ListExtras.kt`.
//

import Foundation
import SwiftData

@MainActor
enum ItemPlaces {
    struct Places: Equatable {
        /// The lists with a row for this item.
        var alsoIn: [String] = []
        /// For such a row: the list the item's details are in.
        var keptIn: String?

        var isEmpty: Bool { alsoIn.isEmpty && keptIn == nil }

        /// The list row's line. OWNER REVIEW.
        var line: String? {
            if let keptIn { return String(localized: "Details are kept in \(keptIn)") }
            return alsoIn.isEmpty ? nil : String(localized: "Also in \(alsoIn.formatted(.list(type: .and)))")
        }
    }

    /// Every row that points at another item and is on a list.
    static func rows(in context: ModelContext) -> [ListItem] {
        let found = (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.sameItemID != nil }))) ?? []
        return found.filter { !$0.isDeleted && $0.list?.isVisibleToCurrentAccount == true }
    }

    private static func item(_ id: UUID, in context: ModelContext) -> ListItem? {
        let found = (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id })))?.first
        return found.flatMap { !$0.isDeleted && $0.list != nil ? $0 : nil }
    }

    static func places(of item: ListItem, in context: ModelContext, rows: [ListItem]? = nil) -> Places {
        let rows = rows ?? self.rows(in: context)
        if let target = item.sameItemID {
            // The item it showed has gone: it is a plain row now.
            return Places(keptIn: Self.item(target, in: context)?.list?.name)
        }
        return Places(alsoIn: rows.filter { $0.sameItemID == item.id }.compactMap { $0.list?.name }.sorted())
    }

    /// Each row's line, for one list's items.
    static func lines(for items: [ListItem], in context: ModelContext) -> [UUID: String] {
        let rows = rows(in: context)
        guard !rows.isEmpty else { return [:] }
        let shown = Set(rows.compactMap(\.sameItemID))
        return Dictionary(items.filter { $0.sameItemID != nil || shown.contains($0.id) }.compactMap { item in
            places(of: item, in: context, rows: rows).line.map { (item.id, $0) }
        }, uniquingKeysWith: { first, _ in first })
    }

    /// Whether this person may add an item to `list`.
    static func canAdd(to list: ClearList) -> Bool {
        !list.isSharedViewer && list.shareRole != "revoked"
            && (!list.isSharedRemotely || ItemRules.canAdd(SharedListSyncEngine.shared.itemActor(for: list), list.rules))
    }

    /// The lists `item` can also be shown in, or moved to: ordinary lists and projects, the most recently used first.
    static func targets(for item: ListItem, in context: ModelContext,
                        canAdd: (ClearList) -> Bool = ItemPlaces.canAdd) -> [ClearList] {
        let holding = Set(rows(in: context).filter { $0.sameItemID == item.id }.compactMap { $0.list?.id })
        let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        return lists.filter {
            !$0.isDeleted && $0.id != item.list?.id && !holding.contains($0.id) && $0.isVisibleToCurrentAccount
                && !$0.isGroup && !$0.isItinerary && !$0.isTripNode && !$0.isTemplate && !$0.isArchived
                && !InboxKeptList.isKeptPrivate($0) && canAdd($0)
        }.sorted { $0.updatedAt > $1.updatedAt }
    }

    /// Shows `item` in `target` too. A shared list gets only the parts in `keep`, and never the notes, the photo, the
    /// price or where a photo was taken.
    @discardableResult
    static func show(_ item: ListItem, in target: ClearList, keep: Set<String> = [], context: ModelContext) -> ListItem? {
        guard item.sameItemID == nil, canAdd(to: target) else { return nil }
        let row = ListItem(name: item.name, emoji: item.emoji, sortOrder: target.nextSortOrder)
        row.sameItemID = item.id
        if target.isSharedRemotely { setShared(item.details.sharedCopy(keep: keep), on: row) }
        add(row, to: target, context: context)
        return row
    }

    private static func setShared(_ facts: ItemFacts, on row: ListItem) {
        if !facts.isEmpty { row.setDetails(facts) }
    }

    private static func add(_ row: ListItem, to list: ClearList, context: ModelContext) {
        context.insert(row)
        list.items.append(row)
        list.markAsUpdated()
        SharedListSyncEngine.shared.itemAdded(row, in: list)
    }

    /// Call just before `doomed` are really deleted. One that other rows show hands its details to the first of the
    /// person's own rows, so removing it from one list never loses it from the others.
    static func handOver(_ doomed: [ListItem], in context: ModelContext) {
        handingOver(doomed, in: context)()
    }

    /// The same for a delete that can fail: read now, while the items are here, and run the result once they have gone,
    /// so a failed delete leaves nothing twice.
    static func handingOver(_ doomed: [ListItem], in context: ModelContext) -> () -> Void {
        var rows: [ListItem]?
        let gone = Set(doomed.map(\.id))
        var handovers: [(details: ListItem, heir: ListItem, others: [ListItem])] = []
        for item in doomed where item.sameItemID == nil {
            let all = rows ?? self.rows(in: context)
            rows = all
            let others = all.filter { $0.sameItemID == item.id && !gone.contains($0.id) }
                .sorted { $0.createdAt < $1.createdAt }
            guard let heir = others.first(where: { $0.list?.isSharedRemotely == false }) else { continue }
            let details = ListItem(name: item.name)   // never inserted: it only holds the values
            take(from: item, into: details)
            handovers.append((details, heir, others.filter { $0.id != heir.id }))
        }
        return {
            for (details, heir, others) in handovers where !heir.isDeleted {
                take(from: details, into: heir)
                heir.sameItemID = nil
                for other in others where !other.isDeleted { other.sameItemID = heir.id }
                heir.list?.markAsUpdated()
            }
        }
    }

    private static func take(from item: ListItem, into heir: ListItem) {
        (heir.quantity, heir.unit, heir.category) = (item.quantity, item.unit, item.category)
        (heir.notes, heir.estimatedPrice, heir.costMinor, heir.currency) = (item.notes, item.estimatedPrice, item.costMinor, item.currency)
        (heir.link, heir.linkPriceBaseline) = (item.link, item.linkPriceBaseline)
        (heir.dueDate, heir.photoData, heir.factsJSON) = (item.dueDate, item.photoData, item.factsJSON)
    }

    /// What to say after removing `item` from its list, when it is still somewhere else. OWNER REVIEW.
    static func stillIn(_ item: ListItem, in context: ModelContext) -> String? {
        let places = places(of: item, in: context)
        let names = places.keptIn.map { [$0] } ?? places.alsoIn
        return names.isEmpty ? nil : String(localized: "Still in \(names.formatted(.list(type: .and)))")
    }

    /// A tick on a row that shows an item whose own list records purchases is counted there, once.
    static func countsElsewhere(_ item: ListItem, in context: ModelContext) -> Bool {
        guard let target = item.sameItemID, let list = Self.item(target, in: context)?.list else { return false }
        return ListDetailView.recordsPurchases(on: list)
    }

    // MARK: Moving out of "Kept for later"

    struct Move {
        var item: ListItem
        var from: ClearList
        /// In a shared list: the copy that was made, and the original, kept until Undo can no longer be asked for.
        var copy: ListItem?
        var place: String
        var sortOrder: Int
    }

    /// Moves `item` to `target`. A private list takes the item itself. A shared one takes a copy of the name and the parts
    /// in `keep`; the original stays here.
    static func move(_ item: ListItem, to target: ClearList, keep: Set<String> = [], context: ModelContext) -> Move? {
        guard let from = item.list, canAdd(to: target), from.id != target.id else { return nil }
        var move = Move(item: item, from: from, place: target.name, sortOrder: item.sortOrder)
        if target.isSharedRemotely {
            guard let copy = show(item, in: target, keep: keep, context: context) else { return nil }
            move.copy = copy
        } else {
            let order = target.nextSortOrder
            from.removeItem(item)
            item.sortOrder = order
            target.addItem(item)
        }
        return move
    }

    static func undo(_ move: Move, context: ModelContext) {
        if let copy = move.copy {
            guard !copy.isDeleted, let list = copy.list else { return }
            SharedListSyncEngine.shared.itemWillBeDeleted(copy, from: list)
            list.removeItem(copy)
            context.delete(copy)
        } else if !move.item.isDeleted, !move.from.isDeleted {
            move.item.list?.removeItem(move.item)
            move.item.sortOrder = move.sortOrder
            move.from.addItem(move.item)
        }
    }
}
