//
//  ServicesTripPlanEdits.swift
//  Clearlist
//
//  The edits the trip screens make to plans (holiday plan M5, docs/plans/designs/M5-trips.md §6.3, §7): adding from
//  the add bar, moving to a day or to Ideas, reordering a day with re-flow, and shrinking a stop's dates. The
//  rules are the pure `Reflow`, `DayOrder` and `StopRange`; this file reads items into value snapshots and writes
//  back only the fields that change. Android: `core/data` `TripRepository.kt`.
//

import Foundation
import SwiftData

/// The setting behind "Shift Later Plans" (Settings ▸ Lists, and the trip's More menu).
nonisolated enum ShiftLaterPlans {
    static let key = "clearlist.trip.shiftLaterPlans"
    static var isOn: Bool { UserDefaults.standard.object(forKey: key) as? Bool ?? true }
}

@MainActor
enum TripPlanEdits {
    // MARK: Reading

    /// The stop's live plans (items), each id once.
    static func plans(of stop: ClearList) -> [ListItem] { ListViewSafety.uniqueByID(stop.items) }

    /// The plans on `day`, in `DayOrder` (sort order, with timed plans chronological and untimed ones keeping place).
    static func plans(of stop: ClearList, on day: String) -> [ListItem] {
        let items = plans(of: stop).filter { $0.dayDate == day }
        let slots = DayOrder.normalize(items.map(slot))
        let byID = Dictionary(items.map { ($0.id.uuidString, $0) }, uniquingKeysWith: { first, _ in first })
        return slots.compactMap { byID[$0.id] }
    }

    /// Ideas: plans without a day, or on a day the stop no longer has. Without `tallies` (a personal trip, or votes
    /// unavailable) by sort order; with them, by votes first (`IdeaOrder`). Tallies are keyed by lowercase id.
    static func ideas(of stop: ClearList, days: [String], tallies: [UUID: VoteTally]? = nil) -> [ListItem] {
        let known = Set(days)
        let candidates = plans(of: stop).filter { $0.dayDate.map { !known.contains($0) } ?? true }
        let byID = Dictionary(candidates.map { ($0.id.uuidString.lowercased(), $0) }, uniquingKeysWith: { first, _ in first })
        let order = IdeaOrder.sorted(candidates.map { IdeaSlot(id: $0.id.uuidString.lowercased(), sortOrder: $0.sortOrder, crossedOut: $0.isCrossedOut) },
                                     tallies: tallies.map { Dictionary($0.map { ($0.key.uuidString.lowercased(), $0.value) }, uniquingKeysWith: { first, _ in first }) })
        return order.compactMap { byID[$0] }
    }

    static func slot(_ item: ListItem) -> PlanSlot {
        PlanSlot(id: item.id.uuidString, sortOrder: item.sortOrder, start: item.startAt.map(TripTime.epoch),
                 end: item.endAt.map(TripTime.epoch), duration: item.durationMinutes, crossedOut: item.isCrossedOut)
    }

    static func rowPlan(_ item: ListItem) -> DayRowPlan {
        let s = slot(item)
        return DayRowPlan(id: item.id.uuidString, name: item.name, start: s.start, end: s.planEnd, crossedOut: s.crossedOut)
    }

    static func travelPlan(_ item: ListItem) -> TravelPlan {
        TravelPlan(id: item.id.uuidString, point: item.travelPoint, start: item.startAt.map(TripTime.epoch),
                   end: item.planEnd.map(TripTime.epoch), crossedOut: item.isCrossedOut,
                   endsElsewhere: item.travelModeToNext == TravelMode.noGap)
    }

    static func timedPlan(_ item: ListItem) -> TimedPlan {
        TimedPlan(id: item.id.uuidString, name: item.name, start: item.startAt, end: item.planEnd, crossedOut: item.isCrossedOut)
    }

    /// `notes` without its first "📍 query" line (the add bar's placeholder note), so the person's own lines stay.
    /// With `query`, only that exact line goes. Empty notes read as nil.
    static func removingPlaceLine(from notes: String?, query: String? = nil) -> String? {
        guard let notes else { return nil }
        var lines = notes.components(separatedBy: "\n")
        if let first = lines.first, first.hasPrefix("📍 "), query.map({ first == "📍 \($0)" }) ?? true {
            lines.removeFirst()
        }
        let rest = lines.joined(separator: "\n")
        return rest.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : rest
    }

    // MARK: Writing

    /// Writes the sort order and times of the slots in `changed` (the pure rules' `Result.changed`) to the day's
    /// items, only where they differ. Untouched plans keep their stored times, sub-second parts included.
    static func write(_ slots: [PlanSlot], changed: [String], to items: [ListItem]) {
        let byID = Dictionary(items.map { ($0.id.uuidString, $0) }, uniquingKeysWith: { first, _ in first })
        let changedIDs = Set(changed)
        for slot in slots where changedIDs.contains(slot.id) {
            guard let item = byID[slot.id] else { continue }
            if item.sortOrder != slot.sortOrder { item.sortOrder = slot.sortOrder }
            let start = slot.start.map { Date(timeIntervalSince1970: TimeInterval($0)) }
            if item.startAt != start { item.startAt = start }
            let end = slot.end.map { Date(timeIntervalSince1970: TimeInterval($0)) }
            if item.endAt != end { item.endAt = end }
        }
    }

    /// §7.2: after `changed` took its new times on `day` (`before`: its span there before, nil if it just arrived).
    /// Returns the id the walk stopped at, if any.
    @discardableResult
    static func reflow(day: String, in stop: ClearList, changed: ListItem, before: PlanSpan?, zone: TimeZone,
                       enabled: Bool = ShiftLaterPlans.isOn) -> String? {
        let items = plans(of: stop).filter { $0.dayDate == day }
        let result = Reflow.apply(day: items.map(slot), changed: changed.id.uuidString, before: before, enabled: enabled, zone: zone)
        write(result.slots, changed: result.changed, to: items)
        stop.markAsUpdated()
        return result.stoppedAt
    }

    /// Normalises the order of a day (after something left it).
    static func normalize(day: String, in stop: ClearList) {
        let items = plans(of: stop).filter { $0.dayDate == day }
        let before = items.map(slot)
        let after = DayOrder.normalize(before)
        write(after, changed: Reflow.changedIDs(before, after), to: items)
    }

    /// §7.3: the plan takes `index` among the day's plans.
    static func reorder(day: String, in stop: ClearList, moving plan: ListItem, to index: Int, zone: TimeZone,
                        enabled: Bool = ShiftLaterPlans.isOn) {
        let items = plans(of: stop).filter { $0.dayDate == day }
        let result = Reflow.reorder(day: items.map(slot), moving: plan.id.uuidString, to: index, enabled: enabled, zone: zone)
        write(result.slots, changed: result.changed, to: items)
        stop.markAsUpdated()
    }

    /// Move Earlier / Move Later: the plan takes the place `delta` (±1) away among its day's plans. False when it
    /// has no day or is already at that end.
    @discardableResult
    static func shift(_ plan: ListItem, by delta: Int, in stop: ClearList, zone: TimeZone,
                      enabled: Bool = ShiftLaterPlans.isOn) -> Bool {
        guard let day = plan.dayDate else { return false }
        let plans = plans(of: stop, on: day)
        guard let index = plans.firstIndex(where: { $0.id == plan.id }), plans.indices.contains(index + delta) else { return false }
        reorder(day: day, in: stop, moving: plan, to: index + delta, zone: zone, enabled: enabled)
        return true
    }

    /// §7.2: moves a plan of `stop` to `day` (nil: Ideas), keeping its time of day. The source day only normalises.
    static func move(_ plan: ListItem, toDay day: String?, in stop: ClearList, zone: TimeZone,
                     enabled: Bool = ShiftLaterPlans.isOn) {
        let source = plan.dayDate
        guard source != day else { return }
        if let day {
            plan.dayDate = day
            if let start = plan.startAt, let moved = TripTime.moveTime(start, from: zone, toDay: day, in: zone) {
                if let end = plan.endAt { plan.endAt = moved.addingTimeInterval(end.timeIntervalSince(start)) }
                plan.startAt = moved
            }
            let others = plans(of: stop).filter { $0.dayDate == day && $0.id != plan.id }
            plan.sortOrder = (others.map(\.sortOrder).max() ?? -1) + 1
            reflow(day: day, in: stop, changed: plan, before: nil, zone: zone, enabled: enabled)
        } else {
            plan.dayDate = nil
            plan.sortOrder = (ideas(of: stop, days: []).filter { $0.id != plan.id }.map(\.sortOrder).max() ?? -1) + 1
        }
        if let source { normalize(day: source, in: stop) }
        stop.markAsUpdated()
    }

    /// F2 §4.1 (docs/plans/designs/F2-fewer-taps-itineraries.md): the plan starts at `minute` (0...1439) of its day in
    /// `zone`; nil clears its time. The one rule behind Item Details' Time toggle and Starts, the card's time and
    /// "Set Time…".
    /// - A timed plan keeps its day and its end's offset, then its day re-flows (`before`: the old span).
    /// - An untimed plan starts at `minute` on its day (in Ideas, on `anchorDay`: the time is remembered there), then
    ///   its day re-flows as if it had just arrived.
    /// - nil clears the start, the end and the duration, then normalises the day.
    static func setTime(_ plan: ListItem, minute: Int?, in stop: ClearList, zone: TimeZone, anchorDay: String? = nil,
                        enabled: Bool = ShiftLaterPlans.isOn) {
        guard let minute else {
            plan.startAt = nil
            plan.endAt = nil
            plan.durationMinutes = nil
            if let day = plan.dayDate { normalize(day: day, in: stop) }
            return
        }
        if let old = plan.startAt {
            let before: PlanSpan? = plan.dayDate == nil ? nil
                : PlanSpan(start: TripTime.epoch(old), end: plan.planEnd.map(TripTime.epoch) ?? TripTime.epoch(old))
            guard let start = TripTime.instant(day: TripTime.localDate(old, zone: zone), minute: minute, zone: zone) else { return }
            if let end = plan.endAt { plan.endAt = start.addingTimeInterval(max(0, end.timeIntervalSince(old))) }
            plan.startAt = start
            if let day = plan.dayDate { reflow(day: day, in: stop, changed: plan, before: before, zone: zone, enabled: enabled) }
        } else {
            guard let day = plan.dayDate ?? anchorDay, let start = TripTime.instant(day: day, minute: minute, zone: zone) else { return }
            plan.startAt = start
            if let day = plan.dayDate { reflow(day: day, in: stop, changed: plan, before: nil, zone: zone, enabled: enabled) }
        }
    }

    /// Adds a plan from the add bar (or the Day screen's quick add) and re-flows its day. `startMinute` wins over
    /// `fallbackMinute` (the time button). In Ideas a time is remembered on the stop's first day (else today).
    @discardableResult
    static func addPlan(_ draft: PlanDraft, fallbackMinute: Int? = nil, day: String?, to stop: ClearList, days: [String],
                        zone: TimeZone, place: Place? = nil, in context: ModelContext, now: Date = Date(),
                        enabled: Bool = ShiftLaterPlans.isOn) -> ListItem? {
        let name = draft.name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return nil }
        let item = ListItem(name: name, emoji: "", quantity: 1, unit: "each", category: .other, sortOrder: stop.nextSortOrder)
        let minute = draft.startMinute ?? fallbackMinute
        if let day {
            item.dayDate = ServerBounds.dayDate(day)
        }
        if let minute {
            let anchor = day ?? days.first ?? TripTime.localDate(now, zone: zone)
            if let start = TripTime.instant(day: anchor, minute: minute, zone: zone) {
                item.startAt = start
                if let duration = draft.durationMinutes { item.durationMinutes = ServerBounds.duration(duration) }
            }
        }
        if let place { item.place = ServerBounds.place(place) }
        if let query = draft.placeQuery, place == nil { item.notes = "📍 \(query)" }
        if let day {
            let others = plans(of: stop).filter { $0.dayDate == day }
            item.sortOrder = (others.map(\.sortOrder).max() ?? -1) + 1
        }
        context.insert(item)
        stop.items.append(item)
        stop.markAsUpdated()
        if let day, item.startAt != nil {
            reflow(day: day, in: stop, changed: item, before: nil, zone: zone, enabled: enabled)
        } else if let day {
            normalize(day: day, in: stop)
        }
        SharedListSyncEngine.shared.itemAdded(item, in: stop)
        return item
    }

    /// Adds a booking's plan (M9b §1.10): `addPlan`'s body with every draft field set, each through its
    /// `ServerBounds` rule. The day is normalised but not re-flowed (D10: booked times are fixed, and the person's
    /// other plans aren't shifted). `source` stays `manual` (API_CONTRACT §7.5). `draft.start`/`end` are whole
    /// seconds since 1970; `dayDate` is nil for an Idea. `zone` is the stop's zone (the draft's `dayDate` was
    /// worked out in it, which keeps `localDate(startAt, zone) == dayDate`).
    @discardableResult
    static func addImported(_ draft: BookingDraft, id: UUID = UUID(), to stop: ClearList, zone: TimeZone, in context: ModelContext) -> ListItem? {
        let name = ServerBounds.text(draft.name.trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.nameLength)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return nil }
        let item = ListItem(id: id, name: name, emoji: "", quantity: 1, unit: "each", category: .other, sortOrder: stop.nextSortOrder)
        let day = ServerBounds.dayDate(draft.dayDate)
        item.dayDate = day
        let times = ServerBounds.planTimes(start: draft.start, end: draft.end, duration: nil)
        item.startAt = times.start.map { Date(timeIntervalSince1970: TimeInterval($0)) }
        item.endAt = times.end.map { Date(timeIntervalSince1970: TimeInterval($0)) }
        item.place = ServerBounds.place(draft.place)
        item.bookingRef = ServerBounds.bookingRef(draft.bookingRef)
        if let cost = ServerBounds.cost(draft.costMinor, draft.currency) {
            item.costMinor = cost.minor
            item.currency = cost.currency
        }
        if let notes = draft.notes {
            let cut = ServerBounds.text(notes, limit: ServerBounds.notesLength)
            item.notes = cut.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : cut
        }
        item.travelModeToNext = draft.travelModeToNext
        if let day {
            let others = plans(of: stop).filter { $0.dayDate == day }
            item.sortOrder = (others.map(\.sortOrder).max() ?? -1) + 1
        }
        context.insert(item)
        stop.items.append(item)
        stop.markAsUpdated()
        if let day { normalize(day: day, in: stop) }
        SharedListSyncEngine.shared.itemAdded(item, in: stop)
        return item
    }

    /// Adds an accepted AI suggestion of a local trip as an ordinary plan (AI trips I1; `TripAILocalApply`): the id the
    /// server returned is set before the insert, so the same plan is never added twice, and every field goes
    /// through its `ServerBounds` rule. The draft's name, day, times, place and travel mode are kept; there are no
    /// notes and no attribution on a local trip. Like `addImported`, the day's order is normalised but nothing is
    /// re-flowed: the person's other plans keep their days and times. Nil for a blank name or a plan already on
    /// the stop. `zone` is the zone the draft's day was worked out in.
    @discardableResult
    static func addAccepted(_ draft: TripAISuggestion, id: UUID, to stop: ClearList, zone: TimeZone, in context: ModelContext) -> ListItem? {
        let name = ServerBounds.text(draft.name.trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.nameLength)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, !stop.items.contains(where: { $0.id == id }) else { return nil }
        let item = ListItem(id: id, name: name, emoji: "", quantity: 1, unit: "each", category: .other, sortOrder: stop.nextSortOrder)
        let times = ServerBounds.planTimes(start: draft.startAt.flatMap(ServerBounds.epochSeconds),
                                           end: draft.endAt.flatMap(ServerBounds.epochSeconds), duration: nil)
        item.startAt = times.start.map { Date(timeIntervalSince1970: TimeInterval($0)) }
        item.endAt = times.end.map { Date(timeIntervalSince1970: TimeInterval($0)) }
        let day = ServerBounds.dayDate(draft.dayDate) ?? item.startAt.flatMap { ServerBounds.dayDate(TripTime.localDate($0, zone: zone)) }
        item.dayDate = day
        item.place = ServerBounds.place(draft.place?.value)
        item.travelModeToNext = ServerBounds.travelMode(draft.travelMode)
        if let day {
            let others = plans(of: stop).filter { $0.dayDate == day }
            item.sortOrder = (others.map(\.sortOrder).max() ?? -1) + 1
        }
        context.insert(item)
        stop.items.append(item)
        stop.markAsUpdated()
        if let day { normalize(day: day, in: stop) }
        SharedListSyncEngine.shared.itemAdded(item, in: stop)
        return item
    }

    /// The Stop Details / Trip Details save (moved unchanged from `StopDetailsSheet.saveEdit`, M9b §1.10, so the
    /// trip-dates proposal applies exactly the same edit): the name, the place pair (M4 §4.1), the range at local
    /// noon in the node's (new) zone, `rezone` when the zone changed and `shrink` for days the new range lacks.
    /// `firstDay`/`lastDay` nil means no dates.
    @discardableResult
    static func saveDetails(_ node: ClearList, name: String, place: Place?, firstDay: String?, lastDay: String?,
                            lists: [ClearList], in context: ModelContext) -> Undo? {
        let oldDays = TripTree.days(of: node, in: lists)
        let oldStart = node.eventDate, oldEnd = node.eventEndDate
        let oldZone = TripTree.zone(of: node, in: lists)
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty, node.name != trimmed { node.name = trimmed }
        let bounded = ServerBounds.place(place)
        if node.eventPlace != bounded?.name { node.eventPlace = bounded?.name }
        node.place = bounded
        let newZone = bounded?.timeZoneID.flatMap(TimeZone.init(identifier:)) ?? TripTree.zone(of: node, in: lists)
        if let firstDay, let lastDay, let start = TripTime.noon(day: firstDay, zone: newZone) {
            node.eventDate = start
            node.eventEndDate = lastDay > firstDay ? TripTime.noon(day: lastDay, zone: newZone) : nil
        } else {
            node.eventDate = nil
            node.eventEndDate = nil
        }
        if oldZone.identifier != newZone.identifier { rezone(node, in: lists, from: oldZone, to: newZone) }
        node.markAsUpdated()
        let newDays = TripTree.days(of: node, in: lists)
        let undo = shrink(node, oldDays: oldDays, newDays: newDays, oldStart: oldStart, oldEnd: oldEnd)
        try? context.save()
        return undo
    }

    // MARK: Changing a stop's zone

    /// The sub-stops whose zone follows `node`'s: each has no zone of its own, and neither has any stop between it
    /// and `node` (a Paris stop under London keeps Paris time, and so do its sub-stops).
    static func inheritingDescendants(of node: ClearList, in lists: [ClearList]) -> [ClearList] {
        let byID = TripTree.index(lists)
        return TripTree.descendants(of: node.id, in: lists).filter { child in
            var current: ClearList? = child
            for _ in 0..<TripLayout.maxDepth {
                guard let list = current, list.id != node.id else { return true }
                if TripTree.ownZone(of: list) != nil { return false }
                current = list.parentListID.flatMap { byID[$0] }
            }
            return false
        }
    }

    /// Keeps wall-clock times when `node`'s zone changes from `old` to `new`: the plans of the stop, and the plans
    /// and dates of the sub-stops that inherit its zone. The stop's own range was just stored in the new zone.
    static func rezone(_ node: ClearList, in lists: [ClearList], from old: TimeZone, to new: TimeZone) {
        for list in [node] + inheritingDescendants(of: node, in: lists) {
            if list.id != node.id {
                if let start = list.eventDate, let moved = TripTime.rezone(start, from: old, to: new) { list.eventDate = moved }
                if let end = list.eventEndDate, let moved = TripTime.rezone(end, from: old, to: new) { list.eventEndDate = moved }
                list.markAsUpdated()
            }
            for item in list.items {
                guard let start = item.startAt, let moved = TripTime.rezone(start, from: old, to: new) else { continue }
                if let end = item.endAt { item.endAt = moved.addingTimeInterval(end.timeIntervalSince(start)) }
                item.startAt = moved
            }
        }
    }

    // MARK: Shrinking a range (§7.4)

    /// What Undo restores: the old range and the days the moved plans had.
    struct Undo {
        var stopID: UUID
        var eventDate: Date?
        var eventEndDate: Date?
        var moved: [(id: UUID, day: String)]
        var message: String
    }

    /// Plans on days the new range lacks go to Ideas, times kept. Call after the new range is written; nil when
    /// nothing moved.
    static func shrink(_ stop: ClearList, oldDays: [String], newDays: [String], oldStart: Date?, oldEnd: Date?) -> Undo? {
        let plans = plans(of: stop)
        let result = StopRange.shrink(oldDays: oldDays, newDays: newDays,
                                      plans: plans.map { StopRange.PlanDay(id: $0.id.uuidString, dayDate: $0.dayDate) })
        guard let toast = result.toast else { return nil }
        var moved: [(UUID, String)] = []
        for entry in result.moved {
            guard let item = plans.first(where: { $0.id.uuidString == entry.id }), let day = entry.dayDate else { continue }
            moved.append((item.id, day))
            item.dayDate = nil
        }
        stop.markAsUpdated()
        return Undo(stopID: stop.id, eventDate: oldStart, eventEndDate: oldEnd, moved: moved, message: toast)
    }

    static func undo(_ undo: Undo, on stop: ClearList) {
        guard stop.id == undo.stopID else { return }
        stop.eventDate = undo.eventDate
        stop.eventEndDate = undo.eventEndDate
        for entry in undo.moved {
            if let item = stop.items.first(where: { $0.id == entry.id }) { item.dayDate = entry.day }
        }
        stop.markAsUpdated()
    }
}
