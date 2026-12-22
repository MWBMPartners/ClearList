//
//  UtilitiesSameItem.swift
//  Clearlist
//
//  One item shown in several lists, counted and done once (ClearList V2 A12, UNI-04). An item's identity is
//  `sameItemID ?? id`; its main row is the one whose id is that. Android: `SameItem.kt`; both run SameItemVectors.json.
//

import Foundation

nonisolated enum SameItem {
    /// One row, from any list. Ids are compared as given (lower-case UUIDs).
    struct Row: Equatable, Sendable {
        var id: String
        /// `sameItemID`: the item this row shows; nil on an ordinary row.
        var same: String? = nil
        /// The row's list is shared: other people tick it, so it stays independent.
        var shared = false
        var done = false
        /// The row's list records purchases (an everyday grocery list).
        var records = false
        /// The row's own price or budget amount.
        var amount: Double? = nil
        /// Ticked since the reset being applied, so it belongs to the new cycle.
        var since = false

        var identity: String { same ?? id }
    }

    struct Combined: Equatable, Sendable {
        var total: Int
        var done: Int
        var left: Int
        /// One row for each item, the one shopping mode shows, in the order the items first appear.
        var shown: [String]
        var doneShown: [String]
        var amount: Double
    }

    struct Tick: Equatable, Sendable {
        /// The rows whose done state changes. Undo sets exactly these back.
        var changed: [String]
        /// "record", "remove" or nil.
        var purchase: String? = nil
        /// The row the purchase is recorded or removed as (its name and its list).
        var purchaseRow: String? = nil
    }

    private static func byID(_ rows: [Row]) -> [String: Row] {
        Dictionary(rows.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
    }

    /// Several lists added together: `counted` are the ids of the rows that would be counted, `all` every row, so a main
    /// row outside `counted` is still found.
    static func combined(_ all: [Row], counted: [String]) -> Combined {
        let byID = byID(all)
        var order: [String] = []
        var groups: [String: [Row]] = [:]
        for row in counted.compactMap({ byID[$0] }) {
            if groups[row.identity] == nil { order.append(row.identity) }
            groups[row.identity, default: []].append(row)
        }
        var result = Combined(total: order.count, done: 0, left: 0, shown: [], doneShown: [], amount: 0)
        for identity in order {
            let rows = groups[identity]!
            let main = byID[identity]
            let own = rows.filter { !$0.shared }
            let show = rows.first { $0.id == identity } ?? own.first ?? rows[0]
            result.shown.append(show.id)
            // Only shared copies counted: they are independent, and keep what they hold.
            let source = own.isEmpty && show.id != identity ? nil : main
            if (source ?? show).done {
                result.done += 1
                result.doneShown.append(show.id)
            }
            result.amount += (source.map { $0.amount } ?? rows.lazy.compactMap(\.amount).first) ?? 0
        }
        result.left = result.total - result.done
        return result
    }

    /// The row whose price or budget field `id` shows and edits: a linked row of one's own lists edits its item's.
    static func amountRow(_ all: [Row], id: String) -> String {
        guard let row = all.first(where: { $0.id == id }), !row.shared, let same = row.same,
              all.contains(where: { $0.id == same }) else { return id }
        return same
    }

    /// What `id` adds to its own list's total.
    static func amount(_ all: [Row], id: String) -> Double? {
        let source = amountRow(all, id: id)
        return all.first { $0.id == source }?.amount
    }

    /// Whether a row newly made to show an item starts done.
    static func startsDone(mainDone: Bool, sharedTarget: Bool) -> Bool { mainDone && !sharedTarget }

    /// Ticking or unticking `id`: on one of the person's own lists the item's other rows on their own lists follow; a row
    /// on a shared list changes alone. The purchase is recorded when the item becomes bought, and removed only when it no
    /// longer is.
    static func tick(_ all: [Row], id: String, done: Bool) -> Tick {
        guard let row = all.first(where: { $0.id == id }) else { return Tick(changed: []) }
        let changed = all.filter { $0.done != done && ($0.id == id || (!row.shared && !$0.shared && $0.identity == row.identity)) }
            .map(\.id)
        let after = all.map { old -> Row in
            var new = old
            if changed.contains(old.id) { new.done = done }
            return new
        }
        let before = bought(all, row.identity), now = bought(after, row.identity)
        if (before == nil) == (now == nil) { return Tick(changed: changed) }
        return now != nil ? Tick(changed: changed, purchase: "record", purchaseRow: now)
            : Tick(changed: changed, purchase: "remove", purchaseRow: before)
    }

    /// Undo of a tick: `changed` are the rows the tick changed and `done` what it made them. Those still as it left them go
    /// back; a row that already disagreed, or changed again since, is left as it is.
    static func undo(_ all: [Row], changed: [String], done: Bool) -> Tick {
        let back = all.filter { changed.contains($0.id) && $0.done == done }
        let after = all.map { old -> Row in
            var new = old
            if back.contains(where: { $0.id == old.id }) { new.done = !done }
            return new
        }
        var result = Tick(changed: back.map(\.id))
        guard let identity = back.first?.identity else { return result }
        let before = bought(all, identity), now = bought(after, identity)
        if (before == nil) != (now == nil) {
            (result.purchase, result.purchaseRow) = now != nil ? ("record", now) : ("remove", before)
        }
        return result
    }

    /// A scheduled reset unticked `unticked`: the same items' other rows on the person's own lists that were ticked before it
    /// follow. A shared list's row neither leads nor follows, and what was bought stays bought.
    static func reset(_ all: [Row], unticked: [String]) -> [String] {
        let identities = Set(all.filter { unticked.contains($0.id) && !$0.shared }.map(\.identity))
        return all.filter { !unticked.contains($0.id) && !$0.shared && $0.done && !$0.since && identities.contains($0.identity) }
            .map(\.id)
    }

    /// The row `identity` counts as bought by. When the main row's list records purchases it alone decides; otherwise any
    /// ticked row on a list that does.
    private static func bought(_ all: [Row], _ identity: String) -> String? {
        if let main = all.first(where: { $0.id == identity }), main.records { return main.done ? main.id : nil }
        return all.first { $0.identity == identity && $0.records && $0.done }?.id
    }
}
