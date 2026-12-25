//
//  ModelsTrip.swift
//  Clearlist
//
//  Trips (holiday plan M5, docs/plans/designs/M5-trips.md §0, §1.1-1.3): a trip
//  is an ordinary list whose `layout` is "itinerary". It holds stops (lists whose
//  `parentListID` is the trip) and sub-stops (whose parent is a stop): at most 3
//  levels and 50 lists, one owner, and only that owner shapes the tree. Every list
//  below the top is stored filed under the trip (`isArchived`, "In a trip"), so
//  every surface that doesn't know trips, in this build and older ones, skips it;
//  new builds never read a stop's archive flags. Items in trips are plans.
//
//  `TripTree` is pure queries over fetched arrays (tests pass arrays);
//  `TripTreeEdits` makes the edits, each refusing what the server would refuse.
//  Android: `core/features-logic` `TripTree.kt`, `core/data` `TripRepository.kt`.
//

import Foundation
import SwiftData

nonisolated enum TripLayout {
    /// `layout` of a trip or a stop.
    static let itinerary = "itinerary"
    /// The archive reason a stop is filed with (older iPhones print it in their Archive).
    static let filedReason = "In a trip"
    /// A root, its stops and their sub-stops.
    static let maxDepth = 3
    /// The root and 49 more (`too_many`); a realtime `in` filter takes them all.
    static let maxLists = 50
}

extension ClearList {
    /// A trip or a stop. Any other `layout` reads as a plain list.
    var isItinerary: Bool { layout == TripLayout.itinerary }
    /// Shown as part of a trip: an itinerary, or a list in one (a child with an unknown layout is still a stop).
    var isTripNode: Bool { isItinerary || parentListID != nil }
    /// Below the top of a trip.
    var isStop: Bool { parentListID != nil }
    /// The trip at the top of this list's tree (itself at the top level).
    var treeRootID: UUID { rootListID ?? id }

    /// Whether this device may shape the list's tree (create, move, reorder, delete stops, change the
    /// layout): a personal list, or the owner's copy of a shared one. The server keeps the old shape for
    /// anyone else (`grocery_lists_tree_guard`).
    var canShapeTree: Bool { !isSharedRemotely || shareRole == "owner" }

    /// Whether "Make This a Trip" can turn it into one: the server refuses a trip in a folder it shares (docs/groups/DESIGN.md D46).
    var canBecomeTrip: Bool { canShapeTree && !isTemplate && !(isSharedRemotely && groupID != nil) }

    /// An everyday list: not archived, and not below a trip. Every surface that lists lists outside the trip
    /// screens (Home, widgets, the Watch, Siri, reminders, pickers) uses this, not `isArchived` alone: a stop
    /// that an older iPhone restored from its Archive is un-archived but still a stop (§3.3). In a SwiftData
    /// predicate, write it as `$0.isArchived == false && $0.parentListID == nil`.
    var isEverydayList: Bool { !isArchived && parentListID == nil }

    /// Files a list under its trip (invariant 7), writing only what changes.
    func fileUnderTrip() {
        if !isArchived { isArchived = true }
        if archiveReason != TripLayout.filedReason { archiveReason = TripLayout.filedReason }
    }

    /// A list that left its trip is an everyday list again, writing only what changes.
    func unfileFromTrip() {
        if isArchived { isArchived = false }
        if archiveReason != nil { archiveReason = nil }
    }
}

extension ListItem: PlaceFields {
    /// An item of a trip or a stop.
    var isPlan: Bool { list?.isTripNode == true }

    /// The plan's end: `endAt`, else start + duration, else the start (M6 uses the same rule).
    var planEnd: Date? {
        if let endAt { return endAt }
        guard let startAt else { return nil }
        guard let durationMinutes else { return startAt }
        return startAt.addingTimeInterval(TimeInterval(durationMinutes) * 60)
    }
}

/// Pure queries over a fetched array of lists (no SwiftData fetches inside, so tests pass arrays). Lists
/// deleted from their context are skipped, and of CloudKit duplicates (one id twice) the first is used.
enum TripTree {
    /// The live children of `id`, by (`sortOrderInParent ?? 0`, `eventDate ?? .distantFuture`, id).
    static func children(of id: UUID, in lists: [ClearList]) -> [ClearList] {
        unique(lists.filter { !$0.isDeleted && $0.parentListID == id && $0.id != id })
            .sorted {
                let (firstOrder, secondOrder) = ($0.sortOrderInParent ?? 0, $1.sortOrderInParent ?? 0)
                if firstOrder != secondOrder { return firstOrder < secondOrder }
                let (firstDate, secondDate) = ($0.eventDate ?? .distantFuture, $1.eventDate ?? .distantFuture)
                return firstDate != secondDate ? firstDate < secondDate : $0.id.sortsBefore($1.id)
            }
    }

    /// Every live list below `id`, breadth first: depth 2 before depth 3, each level in `children` order.
    static func descendants(of id: UUID, in lists: [ClearList]) -> [ClearList] {
        var result: [ClearList] = []
        var seen: Set<UUID> = [id]
        var level = [id]
        while !level.isEmpty, result.count < TripLayout.maxLists * 2 {
            var next: [UUID] = []
            for parent in level {
                for child in children(of: parent, in: lists) where seen.insert(child.id).inserted {
                    result.append(child)
                    next.append(child.id)
                }
            }
            level = next
        }
        return result
    }

    /// 1 for a root, 2 for a stop, 3 for a sub-stop. A missing parent counts as a root above.
    static func depth(of list: ClearList, in lists: [ClearList]) -> Int {
        let byID = index(lists)
        var depth = 1
        var current = list
        while let parentID = current.parentListID, depth < TripLayout.maxDepth {
            depth += 1
            guard let parent = byID[parentID], parent.id != current.id else { break }
            current = parent
        }
        return depth
    }

    /// The root first (when present), then its descendants by depth.
    static func tree(rootID: UUID, in lists: [ClearList]) -> [ClearList] {
        (index(lists)[rootID].map { [$0] } ?? []) + descendants(of: rootID, in: lists)
    }

    /// The list at the top of `list`'s tree, when it's on this device.
    static func root(of list: ClearList, in lists: [ClearList]) -> ClearList? {
        list.rootListID == nil ? list : index(lists)[list.treeRootID]
    }

    /// Lists whose root (or parent) isn't on this device: CloudKit not there yet, or deleted by an older build.
    /// They show in the Archive as ordinary archived lists (§3.3).
    static func orphans(in lists: [ClearList]) -> [ClearList] {
        let byID = index(lists)
        return unique(lists.filter { list in
            guard !list.isDeleted, let parent = list.parentListID else { return false }
            return byID[parent] == nil || byID[list.rootListID ?? parent] == nil
        })
    }

    /// What the Archive lists from its archived lists (§3.3): the top-level ones (stops are filed there by
    /// convention, never shown as such) plus every orphan, so it can be restored or deleted.
    static func archiveShown(_ archived: [ClearList], allLists lists: [ClearList]) -> [ClearList] {
        unique(archived.filter { !$0.isDeleted && $0.parentListID == nil } + orphans(in: lists))
    }

    /// Whether a stop can go under `parent`: a trip node at depth 1 or 2, whose tree has room.
    static func canAddChild(to parent: ClearList, in lists: [ClearList]) -> Bool {
        !parent.isDeleted && parent.isTripNode && depth(of: parent, in: lists) < TripLayout.maxDepth
            && tree(rootID: parent.treeRootID, in: lists).count < TripLayout.maxLists
    }

    /// The zone a node's days and times read in (§5): its own zone (`ownZone`) when it has one, else its
    /// parent's, up to the root, else the device's (a trip without any place).
    static func zone(of node: ClearList, in lists: [ClearList]) -> TimeZone {
        let byID = index(lists)
        var current: ClearList? = node
        for _ in 0..<TripLayout.maxDepth {
            guard let list = current else { break }
            if let zone = ownZone(of: list) { return zone }
            current = list.parentListID.flatMap { byID[$0] }
        }
        return .autoupdatingCurrent
    }

    /// The zone of a node's own stored place, nil when it has none (its zone is then inherited). The stored
    /// place, not `effectivePlace`: an older build that edits the place's text leaves the place fields behind,
    /// and the node's noons and plan times were written in that zone, so its days and times don't shift under
    /// it. (On a shared trip the server clears those fields at that edit, 20261107140000, and the node then
    /// inherits its parent's zone; documented in SYNC_SPEC §11.1.) Use it to tell which sub-stops inherit a
    /// changed zone.
    static func ownZone(of node: ClearList) -> TimeZone? {
        ServerBounds.place(node.place)?.timeZoneID.flatMap(TimeZone.init(identifier:))
    }

    /// A node's local days (§5): its range in its zone, at most `TripTime.dayLimit`; none without a start.
    static func days(of node: ClearList, in lists: [ClearList]) -> [String] {
        TripTime.days(start: node.eventDate, end: node.effectiveEventEnd ?? node.eventDate, zone: zone(of: node, in: lists))
    }

    /// The trip's days: the union of every node's (a trip without stops: the root's own).
    static func tripDays(rootID: UUID, in lists: [ClearList]) -> [String] {
        TripTime.tripDays(tree(rootID: rootID, in: lists).map { days(of: $0, in: lists) })
    }

    static func index(_ lists: [ClearList]) -> [UUID: ClearList] {
        Dictionary(lists.filter { !$0.isDeleted }.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
    }

    private static func unique(_ lists: [ClearList]) -> [ClearList] {
        var seen: Set<UUID> = []
        return lists.filter { seen.insert($0.id).inserted }
    }
}

/// The edits that shape a tree. Each returns nil/false, changing nothing, for what the server would refuse:
/// a non-owner's copy, a 4th level, a 51st list, a list with stops moving, a shared list moving in. The sync
/// engine's hooks follow them for shared trees (`SharedListSyncEngine.treeListAdded`,
/// `treeListsWillBeDeleted`, `moveStopOutOfSharedTrip`).
@MainActor
enum TripTreeEdits {
    /// Makes `list` a trip (an edit of `layout`, owner-only on the server). Its event dates, if any, become
    /// its days: each is stored again at local noon of the day it reads as, in the trip's zone (§5), so the
    /// trip reads as the same days on every phone.
    @discardableResult
    static func makeTrip(_ list: ClearList) -> Bool {
        guard list.canBecomeTrip else { return false }
        if !list.isSharedRemotely { list.keepsOwnFolder() }
        if list.layout != TripLayout.itinerary { list.layout = TripLayout.itinerary }
        let zone = TripTree.zone(of: list, in: [list])
        func noon(_ date: Date?) -> Date? {
            date.flatMap { TripTime.noon(day: TripTime.localDate($0, zone: zone), zone: zone) }
        }
        if let start = noon(list.eventDate), start != list.eventDate { list.eventDate = start }
        if let end = noon(list.eventEndDate), end != list.eventEndDate { list.eventEndDate = end }
        list.markAsUpdated()
        return true
    }

    /// A trip without live stops becomes a plain list again; its plans keep their fields.
    @discardableResult
    static func turnBackIntoList(_ list: ClearList, in lists: [ClearList]) -> Bool {
        guard list.canShapeTree, list.parentListID == nil, list.isItinerary,
              TripTree.children(of: list.id, in: lists).isEmpty else { return false }
        list.layout = nil
        list.markAsUpdated()
        return true
    }

    /// A new stop under `parent`: the name (else the place's), the place (both `eventPlace` and `place`, M4
    /// §4.1), the first and last day at local noon in the stop's zone (§5; nil for a stop without dates),
    /// the itinerary layout, parent and root ids, `sortOrderInParent` = max(siblings) + 1, filed, and the
    /// root's `backupAccountScope` and sharing fields. Nil when this device can't shape the tree or the
    /// parent can't take a stop. Call `SharedListSyncEngine.treeListAdded(_:)` after saving.
    @discardableResult
    static func addStop(named name: String, place: Place?, firstDay: String?, lastDay: String?, under parent: ClearList,
                        lists: [ClearList], in context: ModelContext) -> ClearList? {
        guard parent.canShapeTree, TripTree.canAddChild(to: parent, in: lists) else { return nil }
        let root = TripTree.root(of: parent, in: lists) ?? parent
        let bounded = ServerBounds.place(place)
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let stop = ClearList(name: trimmed.isEmpty ? (bounded?.name ?? trimmed) : trimmed, emoji: parent.emoji,
                             listType: parent.listType, accentColorHex: parent.accentColorHex)
        if let bounded {
            stop.eventPlace = bounded.name
            stop.place = bounded
        }
        let zone = bounded?.timeZoneID.flatMap(TimeZone.init(identifier:)) ?? TripTree.zone(of: parent, in: lists)
        if let first = ServerBounds.dayDate(firstDay), let start = TripTime.noon(day: first, zone: zone) {
            stop.eventDate = start
            if let last = ServerBounds.dayDate(lastDay), last >= first { stop.eventEndDate = TripTime.noon(day: last, zone: zone) }
        }
        join(stop, under: parent, root: root, lists: lists)
        context.insert(stop)
        return stop
    }

    /// A new trip, as the New List sheet's Trip kind makes it (M5 §6.2, extracted for M9b's "Add to ▸ New Trip"): a
    /// personal list of the kind's emoji, type and colour (unless given), bound to the signed-in account's backup
    /// scope, with the itinerary layout. Inserted, not saved.
    @discardableResult
    static func newTrip(named name: String, emoji: String? = nil, listType: ListType? = nil, accentColorHex: String? = nil,
                        in context: ModelContext) -> ClearList {
        let kind = ListKind.all.first { $0.id == "trip" }
        let trip = ClearList(name: name, emoji: emoji ?? kind?.emoji ?? "🧭", listType: listType ?? kind?.type ?? .general,
                             accentColorHex: accentColorHex ?? kind?.colorHex ?? "#2DD4BF")
        AccountDataMigration.bindNewPersonalList(trip)
        context.insert(trip)
        trip.layout = TripLayout.itinerary
        return trip
    }

    /// Moves an existing top-level, personal, childless list into a tree of the same owner (invariants 4, 5).
    /// Call `SharedListSyncEngine.treeListAdded(_:)` after saving: on a shared trip it uploads the list.
    @discardableResult
    static func moveIntoTrip(_ list: ClearList, under parent: ClearList, lists: [ClearList]) -> Bool {
        let root = TripTree.root(of: parent, in: lists) ?? parent
        guard list.id != parent.id, list.id != parent.treeRootID, !list.isDeleted, list.parentListID == nil,
              !list.isSharedRemotely, !list.isTemplate, TripTree.children(of: list.id, in: lists).isEmpty,
              parent.canShapeTree, TripTree.canAddChild(to: parent, in: lists),
              !root.isSharedRemotely || list.backupAccountScope == AccountDataMigration.unassignedBackup
                || list.backupAccountScope == root.sharedAccountScope else { return false }
        join(list, under: parent, root: root, lists: lists)
        list.markAsUpdated()
        return true
    }

    /// A leaf goes to the top level: parent, root and order nil, no longer filed. On a shared trip the
    /// engine does this online (`moveStopOutOfSharedTrip`), then detaches the copy.
    @discardableResult
    static func moveOutOfTrip(_ list: ClearList, lists: [ClearList]) -> Bool {
        guard list.canShapeTree, list.parentListID != nil, TripTree.children(of: list.id, in: lists).isEmpty else { return false }
        list.parentListID = nil
        list.rootListID = nil
        list.sortOrderInParent = nil
        list.unfileFromTrip()
        list.markAsUpdated()
        return true
    }

    /// Writes `sortOrderInParent` = 0…n−1 over `ordered` (siblings of one parent), only where it reads
    /// differently (§4.8; nil reads as 0).
    @discardableResult
    static func reorder(_ ordered: [ClearList]) -> Bool {
        guard let parent = ordered.first?.parentListID,
              ordered.allSatisfy({ $0.parentListID == parent && $0.canShapeTree }) else { return false }
        for (index, list) in ordered.enumerated() where (list.sortOrderInParent ?? 0) != index {
            list.sortOrderInParent = index
            list.markAsUpdated()
        }
        return true
    }

    /// "Move Up" / "Move Down" among the stop's siblings.
    @discardableResult
    static func move(_ stop: ClearList, up: Bool, in lists: [ClearList]) -> Bool {
        guard let parent = stop.parentListID else { return false }
        var siblings = TripTree.children(of: parent, in: lists)
        guard let index = siblings.firstIndex(where: { $0.id == stop.id }) else { return false }
        let target = up ? index - 1 : index + 1
        guard siblings.indices.contains(target) else { return false }
        siblings.swapAt(index, target)
        return reorder(siblings)
    }

    /// The list and every descendant, deepest first (what a delete removes).
    static func subtree(of list: ClearList, in lists: [ClearList]) -> [ClearList] {
        ([list] + TripTree.descendants(of: list.id, in: lists)).reversed()
    }

    /// New ids for a whole tree and its items, with parent and root rewritten through the same map (Stop
    /// Sharing, §4.7: the detached copies must not collide with the server's rows). Returns old → new, lists
    /// and items. The lists' personal bills (`Bill.listID`) follow them to their new ids in the same save
    /// (seams review S5), so a stop's "Bills (n)" still finds them.
    /// `using` makes each new id from the old (random by default; `TripTreeSync.readoptedID` where every device
    /// must reach the same ids).
    @discardableResult
    static func reidentify(_ tree: [ClearList], using newID: (UUID) -> UUID = { _ in UUID() }) -> [UUID: UUID] {
        var map: [UUID: UUID] = [:]
        var listMap: [UUID: UUID] = [:]
        let context = tree.lazy.compactMap(\.modelContext).first
        for list in tree {
            let new = newID(list.id)
            map[list.id] = new
            listMap[list.id] = new
            list.id = new
            for item in list.items {
                let newItem = newID(item.id)
                map[item.id] = newItem
                item.id = newItem
            }
        }
        for list in tree {
            if let parent = list.parentListID, let new = map[parent] { list.parentListID = new }
            if let root = list.rootListID, let new = map[root] { list.rootListID = new }
        }
        repointBills(listMap, in: context)
        repointProjectLinks(listMap, in: context)
        return map
    }

    /// Re-points the personal bills of lists that took new ids (`old → new`). A store without bills (an older
    /// schema, a test's) is left alone.
    static func repointBills(_ listMap: [UUID: UUID], in context: ModelContext?) {
        guard let context, !listMap.isEmpty,
              context.container.schema.entities.contains(where: { $0.name == String(describing: Bill.self) }) else { return }
        for (old, new) in listMap where old != new {
            let id: UUID? = old
            let descriptor = FetchDescriptor<Bill>(predicate: #Predicate<Bill> { $0.listID == id })
            for bill in (try? context.fetch(descriptor)) ?? [] where bill.listID == old { bill.listID = new }
        }
    }

    /// Re-points the links that projects keep on this device to lists that took new ids (`old → new`).
    static func repointProjectLinks(_ listMap: [UUID: UUID], in context: ModelContext?) {
        guard let context, !listMap.isEmpty else { return }
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate { $0.projectLinksData != nil })
        for project in (try? context.fetch(descriptor)) ?? [] where !project.isDeleted {
            project.localProjectLinks = project.localProjectLinks.map { link in
                var link = link
                if link.kind == .list, let new = listMap[link.target] { link.target = new }
                return link
            }
        }
    }

    /// Moves a plan to another stop as a copy plus a delete (`list_id` never changes on the wire, §4.8):
    /// the copy keeps every field (the plan groups, check, cross-out, due date, assignee, link, adder) with
    /// `day` (nil = Ideas) and the stop's next sort order. A timed plan keeps its local time of day, read in
    /// its old stop's zone and written on `day` in the new stop's (`TripTime.moveTime`; the end moves with it);
    /// one sent to Ideas keeps its times (§1.2). `lists` (the trip's lists, required: without them an inherited
    /// zone would silently read as the device's) resolves both zones (`TripTree.zone`). Shared trips pass the
    /// engine's hooks: `added: { syncEngine.itemAdded($0, in: $1) }`, `beforeDelete: { syncEngine.itemWillBeDeleted($0) }`.
    @discardableResult
    static func movePlan(_ item: ListItem, to stop: ClearList, day: String?, lists: [ClearList], in context: ModelContext,
                         added: (ListItem, ClearList) -> Void = { _, _ in },
                         beforeDelete: (ListItem) -> Void = { _ in }) -> ListItem {
        let copy = ListTemplates.copy(of: item, keepChecked: true)
        copy.crossedOutAt = item.crossedOutAt
        copy.crossedOutBy = item.crossedOutBy
        copy.dueDate = item.dueDate
        copy.addedBy = item.addedBy
        copy.photoData = item.photoData
        copy.dayDate = ServerBounds.dayDate(day)
        if let day = copy.dayDate, let start = item.startAt {
            let from = item.list.map { TripTree.zone(of: $0, in: lists) } ?? .current
            if let moved = TripTime.moveTime(start, from: from, toDay: day, in: TripTree.zone(of: stop, in: lists)) {
                copy.startAt = moved
                copy.endAt = item.endAt.map { moved.addingTimeInterval($0.timeIntervalSince(start)) }
            }
        }
        copy.sortOrder = stop.nextSortOrder
        copy.list = stop
        context.insert(copy)
        stop.markAsUpdated()
        added(copy, stop)
        beforeDelete(item)
        item.list?.removeItem(item)
        context.delete(item)
        return copy
    }

    // MARK: Helpers

    /// The tree fields of a list joining `parent`'s tree, filed, with the root's sharing.
    private static func join(_ list: ClearList, under parent: ClearList, root: ClearList, lists: [ClearList]) {
        list.layout = TripLayout.itinerary
        list.parentListID = parent.id
        list.rootListID = parent.treeRootID
        let orders = TripTree.children(of: parent.id, in: lists).filter { $0.id != list.id }.map { $0.sortOrderInParent ?? 0 }
        list.sortOrderInParent = ServerBounds.sortOrderInParent((orders.max() ?? -1) + 1)
        list.fileUnderTrip()
        list.leaveFolder()
        inheritSharing(list, from: root)
    }

    /// The root's backup scope and sharing fields (a shared tree's stops are shared copies like the root).
    static func inheritSharing(_ list: ClearList, from root: ClearList) {
        list.backupAccountScope = root.backupAccountScope
        list.isSharedRemotely = root.isSharedRemotely
        list.sharedAccountScope = root.sharedAccountScope
        list.shareRole = root.shareRole
        list.shareOwnerId = root.shareOwnerId
    }

}
