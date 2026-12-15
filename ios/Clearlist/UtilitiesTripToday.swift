//
//  UtilitiesTripToday.swift
//  Clearlist
//
//  Which stop is today's, and the fresh-list mark (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §1.2, §2.1,
//  §9.1; F3 §17): a trip opened during it goes straight to today's stop, a plan's menu offers "Move to Today", and a
//  trip or list just made in New List has its add bar focused once.
//  Android: `core/features-logic` `TripToday.kt`.
//

import Foundation

enum TripToday {
    /// Among the trip's stops and sub-stops (not the root), those whose days (`TripTree.days`, in the stop's own zone)
    /// hold today's date in that zone. Of those, the deepest (a sub-stop beats its stop). Of equally deep ones, the
    /// first in the overview's order (each stop, then its sub-stops). Nil when the trip has no stops or none is on today.
    static func stop(rootID: UUID, lists: [ClearList], now: Date = Date()) -> ClearList? {
        var seen: Set<UUID> = [rootID]
        var best: ClearList?
        var bestDepth = 0

        func visit(_ parent: UUID, depth: Int) {
            guard depth <= TripLayout.maxDepth else { return }
            for child in TripTree.children(of: parent, in: lists) where seen.insert(child.id).inserted {
                let today = TripTime.localDate(now, zone: TripTree.zone(of: child, in: lists))
                if depth > bestDepth, TripTree.days(of: child, in: lists).contains(today) {
                    best = child
                    bestDepth = depth
                }
                visit(child.id, depth: depth + 1)
            }
        }
        // The root is depth 1, its stops 2 and their sub-stops 3 (`TripTree.depth`).
        visit(rootID, depth: 2)
        return best
    }

    /// Today's date in `zone` (a stop's zone) when it's one of `days` (that stop's days), else nil: the day "Move to
    /// Today" moves a plan to (F2 §9.1).
    static func day(in days: [String], zone: TimeZone, now: Date = Date()) -> String? {
        let today = TripTime.localDate(now, zone: zone)
        return days.contains(today) ? today : nil
    }
}

/// A trip or list just made in New List: its agenda (a trip) or its own screen (any other list, F3 §17) focuses the add
/// bar the first time it appears, so the first plan or item is typed with no tap. In memory only, never stored, and
/// taken once.
enum TripStart {
    private static var fresh: Set<UUID> = []

    /// Marks `id` as a trip or list made a moment ago.
    static func markFresh(_ id: UUID) {
        _ = fresh.insert(id)
    }

    /// True once for a trip or list `markFresh` marked, which clears the mark; false after that and for any other.
    static func takeFresh(_ id: UUID) -> Bool {
        fresh.remove(id) != nil
    }
}
