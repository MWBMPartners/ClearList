//
//  WatchModels.swift
//  ClearlistWatch
//
//  What the Watch's screens decide, without SwiftUI (docs/widgets/DESIGN.md W35, §8.1, §8.4, §8.5): whether a tap does
//  anything under the List Rules, which item "Tick next" and Shopping mode offer, and what Home lists. The phone
//  works the rules out and sends them in each item's `tick` (W10); the Watch only follows it.
//

import Foundation

// MARK: - Adding

/// What one "Add Item" entry becomes (S53).
enum WatchAdd {
    static let maxNames = 20
    static let maxNameLength = 200

    /// The names in what was said or typed: split as everywhere else (`ItemNameSplitting`), at most 20, each cut to 200.
    static func names(in text: String) -> [String] {
        ItemNameSplitting.names(in: text).prefix(maxNames).map { String($0.prefix(maxNameLength)) }
    }
}

// MARK: - Ticking

/// What a tap on an item does, from the snapshot's `tick`.
enum WatchTick {
    /// How a row's marker draws (§8.1): a button, the clock while the tick waits for approval, or the bullet where the
    /// rules refuse the tap.
    enum Marker: Equatable { case button, clock, bullet }

    /// Whether a tap on `item` does anything (W10, W16): `tick` is `allowed`, or `pending` on an unticked item that
    /// isn't already waiting. A waiting item has no tap target. A snapshot from a phone before v2 has no `tick`, and
    /// the Watch behaves as it always did (the phone applies the rules when it takes the tick).
    static func isOffered(_ item: WidgetItemSnapshot) -> Bool {
        switch item.tick {
        case "allowed": return true
        case "pending": return !item.isChecked && item.isPending != true
        case nil: return item.isPending != true
        default: return false
        }
    }

    static func marker(_ item: WidgetItemSnapshot) -> Marker {
        if item.isPending == true { return .clock }
        return isOffered(item) ? .button : .bullet
    }

    /// The "Tick next" item (W35): the first, in snapshot order, that is unticked and whose tap is offered. Nil when the
    /// list can't be changed or there is none, and the button is then hidden.
    static func next(in list: WidgetListSnapshot) -> WidgetItemSnapshot? {
        guard list.allowsChanges else { return nil }
        return list.items.first { !$0.isChecked && isOffered($0) }
    }

    /// Whether the rules let this person add to `list` (the toolbar's "+"). It needs the phone to say so: a phone from
    /// before v2 sends no `canAdd`, and wouldn't read an `add` message either.
    static func canAdd(_ list: WidgetListSnapshot) -> Bool {
        list.allowsChanges && list.canAdd == true
    }
}

/// An item as a tick leaves it before the phone answers.
enum WatchToggle {
    /// A tick the rules make wait for approval (`tick == "pending"`) shows the clock at once; any other tap shows the
    /// item ticked or unticked.
    static func shown(_ item: WidgetItemSnapshot, targetChecked: Bool) -> WidgetItemSnapshot {
        var item = item
        if targetChecked && item.tick == "pending" {
            item.isChecked = false
            item.isPending = true
            item.pendingMine = true
        } else {
            item.isChecked = targetChecked
        }
        return item
    }
}

// MARK: - Home

/// What Home lists, in order (§8.1): To Approve, My Chores, the featured list, Next, then the other lists.
struct WatchHomeModel: Equatable {
    var approvals: Int
    /// The person's chores that are left; nil when they have none.
    var choresLeft: Int?
    var featured: WidgetListSnapshot?
    var next: NowNextEntry?
    var others: [WidgetListSnapshot]

    var isEmpty: Bool { featured == nil && others.isEmpty }

    static func make(lists: [WidgetListSnapshot], groceryID: String, nowNext: [NowNextEntry], now: Date) -> WatchHomeModel {
        let chores = ChoresModel.make(lists: lists, mode: .automatic, now: now)
        let featured = WidgetListSnapshot.primary(in: lists, groceryID: groceryID)
        return WatchHomeModel(
            approvals: chores.approvals.count,
            choresLeft: chores.mine.isEmpty ? nil : chores.left,
            featured: featured,
            next: NowNextPhase.current(nowNext, at: now),
            others: lists.filter { $0.id != featured?.id })
    }
}

// MARK: - Shopping mode

/// The lists' rows as Shopping mode shows them (§8.4).
struct WatchShoppingModel: Equatable {
    let list: WidgetListSnapshot
    /// Items to get, in snapshot order: unticked, not waiting, and offered.
    let toGet: [WidgetItemSnapshot]
    /// Ticks waiting for approval. They go to the end with a clock and don't count as left.
    let waiting: [WidgetItemSnapshot]

    init(_ list: WidgetListSnapshot) {
        self.list = list
        toGet = list.items.filter { !$0.isChecked && $0.isPending != true && WatchTick.isOffered($0) }
        waiting = list.items.filter { !$0.isChecked && $0.isPending == true }
    }

    var left: Int { toGet.count }
    var ticked: Int { list.items.filter(\.isChecked).count }
    var total: Int { list.items.count }
    /// The ring: ticked of all.
    var progress: Double { total == 0 ? 0 : Double(ticked) / Double(total) }
    /// Done when nothing is left to get (and the list had something).
    var isDone: Bool { total > 0 && toGet.isEmpty }

    /// The item the big button ticks: the first to get that wasn't skipped. When every one was skipped, the skips are
    /// forgotten and the first comes round again.
    func current(skipping skipped: Set<String>) -> WidgetItemSnapshot? {
        toGet.first { !skipped.contains($0.id) } ?? toGet.first
    }

    /// The rows below the current item: the rest to get, then those waiting.
    func rest(after current: WidgetItemSnapshot?) -> [WidgetItemSnapshot] {
        toGet.filter { $0.id != current?.id } + waiting
    }

    /// Whether someone else ticked something: an item left the to-get set between two contexts and wasn't this
    /// Watch's own tick (the `.selection` haptic).
    static func someoneElseTicked(before: Set<String>, after: Set<String>, own: Set<String>) -> Bool {
        !before.subtracting(after).subtracting(own).isEmpty
    }
}

// MARK: - Complication relevance

/// How strongly the Smart Stack should bring a complication forward (§8.3).
enum WatchRelevance {
    /// The list complication's rectangular card: 60 while items are left and the list is the primary grocery list, else 10.
    static func list(left: Int, isPrimary: Bool) -> Double { left > 0 && isPrimary ? 60 : 10 }

    /// The next stop: 100 within the hour before leaving (or starting), else 60 (`NowNextActivityPlanner.relevance`, which
    /// lives in the iPhone app). It lasts until the start, and never negative.
    static func nextStop(_ entry: NowNextEntry, now: Date) -> (score: Double, duration: TimeInterval) {
        let mark = entry.leaveBy ?? entry.start
        return (mark.timeIntervalSince(now) <= 3_600 ? 100 : 60, max(entry.start.timeIntervalSince(now), 0))
    }
}
