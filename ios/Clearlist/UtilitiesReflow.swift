//
//  UtilitiesReflow.swift
//  Clearlist
//
//  The re-flow rules (holiday plan M5, docs/plans/designs/M5-trips.md §7): the order of a day's plans, shifting
//  later plans after a change, reordering on the Day screen and shrinking a stop's dates. Pure functions over
//  value snapshots; the caller writes back only the slots in `Result.changed`.
//  Android: `core/features-logic` `Reflow.kt`; both run ClearlistTests/TripVectors.json (R1...R18).
//

import Foundation

/// One plan on a day, as the re-flow rules see it. Times are epoch seconds, `duration` is minutes.
nonisolated struct PlanSlot: Equatable {
    var id: String
    var sortOrder: Int
    var start: Int?
    var end: Int?
    var duration: Int?
    var crossedOut: Bool = false

    /// `end ?? start + duration x 60 ?? start`; nil for an untimed plan.
    var planEnd: Int? {
        guard let start else { return nil }
        if let end { return end }
        if let duration { return start + duration * 60 }
        return start
    }
}

/// A plan's `(start, planEnd)` on the day before a change.
nonisolated struct PlanSpan: Equatable {
    var start: Int
    var end: Int
}

nonisolated enum DayOrder {
    /// `(sortOrder, id)`
    static func bySortOrder(_ a: PlanSlot, _ b: PlanSlot) -> Bool {
        a.sortOrder != b.sortOrder ? a.sortOrder < b.sortOrder : a.id < b.id
    }

    /// `(start, sortOrder, id)`, for timed plans.
    static func byStart(_ a: PlanSlot, _ b: PlanSlot) -> Bool {
        let (x, y) = (a.start ?? Int.max, b.start ?? Int.max)
        if x != y { return x < y }
        return bySortOrder(a, b)
    }

    /// Timed plans read chronologically and untimed plans keep their positions; `sortOrder` becomes the position.
    static func normalize(_ day: [PlanSlot]) -> [PlanSlot] {
        var ordered = day.sorted(by: bySortOrder)
        let positions = ordered.indices.filter { ordered[$0].start != nil }
        let timed = positions.map { ordered[$0] }.sorted(by: byStart)
        for (slot, position) in zip(timed, positions) { ordered[position] = slot }
        for index in ordered.indices { ordered[index].sortOrder = index }
        return ordered
    }
}

nonisolated enum Reflow {
    /// A day after a change: the slots in order, the ids whose slot differs from the input (the ones to write
    /// back), and the plan the shift stopped at because it would have crossed midnight (it shows "Overlaps ...").
    struct Result: Equatable {
        var slots: [PlanSlot]
        var changed: [String]
        var stoppedAt: String?
    }

    /// §7.2. `day` holds the plans of the day with `changed` already carrying its new times; `before` is its
    /// `(start, planEnd)` on this day before the change, nil when it has just arrived. `zone` is the stop's, to
    /// tell when a shift would reach another local date.
    static func apply(day: [PlanSlot], changed id: String, before: PlanSpan?, enabled: Bool, zone: TimeZone) -> Result {
        var work = day
        var stoppedAt: String?
        walk: if enabled,
                 let pi = work.firstIndex(where: { $0.id == id }),
                 let pStart = work[pi].start, let pEnd = work[pi].planEnd, !work[pi].crossedOut {
            let later = work.indices
                .filter { $0 != pi && !work[$0].crossedOut && (work[$0].start ?? Int.min) >= pStart && work[$0].start != nil }
                .sorted { DayOrder.byStart(work[$0], work[$1]) }
            guard let first = later.first, let firstStart = work[first].start else { break walk }
            let shift: Int
            if let before, before.start == pStart, pEnd > before.end {
                shift = pEnd - before.end
            } else {
                shift = pEnd - firstStart
            }
            guard shift > 0 else { break walk }
            var cursor = pEnd
            for qi in later {
                guard let qStart = work[qi].start, qStart < cursor else { break }
                let newStart = qStart + shift
                if TripTime.localDate(epoch: newStart, zone: zone) != TripTime.localDate(epoch: qStart, zone: zone) {
                    stoppedAt = work[qi].id
                    break
                }
                work[qi].start = newStart
                if let end = work[qi].end { work[qi].end = end + shift }
                cursor = work[qi].planEnd ?? newStart
            }
        }
        let slots = DayOrder.normalize(work)
        return Result(slots: slots, changed: changedIDs(day, slots), stoppedAt: stoppedAt)
    }

    /// §7.3. `index` is where the plan ends up among the day's plans (0 is the top).
    static func reorder(day: [PlanSlot], moving id: String, to index: Int, enabled: Bool, zone: TimeZone) -> Result {
        var order = day.sorted(by: DayOrder.bySortOrder)
        guard let from = order.firstIndex(where: { $0.id == id }) else {
            return Result(slots: DayOrder.normalize(day), changed: changedIDs(day, DayOrder.normalize(day)), stoppedAt: nil)
        }
        let moved = order.remove(at: from)
        let at = min(max(index, 0), order.count)
        order.insert(moved, at: at)
        for position in order.indices { order[position].sortOrder = position }
        guard var plan = order[at].start != nil ? order[at] : nil, let planStart = plan.start else {
            let slots = DayOrder.normalize(order)
            return Result(slots: slots, changed: changedIDs(day, slots), stoppedAt: nil)
        }
        func counts(_ slot: PlanSlot) -> Bool { slot.start != nil && !slot.crossedOut }
        let prev = order[..<at].last(where: counts)
        let next = order[(at + 1)...].first(where: counts)
        let others = order.enumerated().filter { $0.offset != at && $0.element.start != nil }.compactMap(\.element.start)
        var newStart = prev?.planEnd ?? others.min() ?? planStart
        if !enabled, let nextStart = next?.start { newStart = min(newStart, nextStart) }
        let delta = newStart - planStart
        plan.start = newStart
        if let end = plan.end { plan.end = end + delta }
        order[at] = plan
        let result = apply(day: order, changed: id, before: nil, enabled: enabled, zone: zone)
        return Result(slots: result.slots, changed: changedIDs(day, result.slots), stoppedAt: result.stoppedAt)
    }

    /// Ids whose slot in `after` differs from the same id in `before` (in `after`'s order).
    static func changedIDs(_ before: [PlanSlot], _ after: [PlanSlot]) -> [String] {
        let old = Dictionary(before.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return after.filter { old[$0.id] != $0 }.map(\.id)
    }
}

nonisolated enum StopRange {
    /// A plan's day, for `shrink`.
    struct PlanDay: Equatable {
        var id: String
        var dayDate: String?
    }

    struct Shrink: Equatable {
        /// `oldDays - newDays`, in the old order.
        var removedDays: [String]
        /// The plans whose `dayDate` is cleared (they go to Ideas, times kept), with the day they had: Undo puts
        /// those back together with the old range.
        var moved: [PlanDay]
        /// "Moved n plan(s) to Ideas" when any moved, else nil.
        var toast: String?
    }

    /// §7.4: every plan on a day the new range no longer has goes to Ideas. Growing a range moves nothing.
    static func shrink(oldDays: [String], newDays: [String], plans: [PlanDay]) -> Shrink {
        let kept = Set(newDays)
        let removed = oldDays.filter { !kept.contains($0) }
        let gone = Set(removed)
        let moved = plans.filter { $0.dayDate.map(gone.contains) ?? false }
        return Shrink(removedDays: removed, moved: moved, toast: moved.isEmpty ? nil : movedToIdeas(moved.count))
    }

    /// "Moved 1 plan to Ideas" / "Moved 3 plans to Ideas" (strings `Moved \(n) plan to Ideas` / `... plans ...`).
    static func movedToIdeas(_ count: Int) -> String { count == 1 ? "Moved 1 plan to Ideas" : "Moved \(count) plans to Ideas" }
}
