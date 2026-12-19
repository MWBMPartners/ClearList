//
//  UtilitiesNowNext.swift
//  Clearlist
//
//  Now and next (holiday plan M9a §2): the pure rules behind the Live Activity, the widget and the "Leave in
//  10 min for …" reminders. Plans arrive as values and the clock is a parameter, so every rule is testable with
//  no store, no notification centre and no ActivityKit. The shared vectors are NowNextVectors.json (Android's
//  NowNext.kt reads a copy).
//

import Foundation

// MARK: - Plans

/// One timed plan on a trip, reduced to what Now and next reads. Times are whole seconds since 1970.
nonisolated struct NowNextPlan: Equatable, Sendable {
    /// The plan's id, lowercase.
    var id: String
    /// The root's id, lowercase.
    var tripID: String
    /// The plan's list, lowercase.
    var stopID: String
    /// Its dayDate, yyyy-MM-dd.
    var day: String
    var name: String
    var placeName: String?
    var start: Int
    /// `TripTree.zone(of: stop).identifier`: times display in it.
    var zoneID: String
    var checked = false
    var crossedOut = false
    /// dayDate is one of the stop's days. An Idea keeps a remembered startAt (M5 §6.6): never "next".
    var onDay = true
    /// The reminder rule for shared trips (§2.6); display ignores it.
    var remindsHere = true
    /// The M6 leg into this plan, from the cache (fresh or stale); nil when there's no leg or no value.
    var travelSeconds: Int?
    var travelMode: TravelMode?
    /// The plan has a place with coordinates, so Directions can open (docs/widgets/DESIGN.md §4.5).
    var hasPlaceCoordinates = false
}

/// The trip a plan belongs to, as the surfaces show it.
nonisolated struct NowNextTrip: Equatable, Sendable {
    var name: String
    var emoji: String
    var accentColorHex: String
}

nonisolated enum NowNext {
    /// iOS: `EventCountdownWindow.length` (UtilitiesFlipClock.swift): ActivityKit's 8 hours.
    static let activityWindow = 8 * 3_600
    /// Android: the ongoing notification's final hour.
    static let postWindow = 3_600
    static let legsToAsk = 3
    static let legHorizon = 12 * 3_600
    static let snapshotCount = 8
    static let snapshotHorizon = 36 * 3_600

    static func eligible(_ p: NowNextPlan) -> Bool { !p.checked && !p.crossedOut && p.onDay }

    /// Eligible plans with start > now, by (start, id), at most `limit`.
    static func upcoming(_ plans: [NowNextPlan], now: Int, limit: Int = .max) -> [NowNextPlan] {
        let sorted = plans.filter { eligible($0) && $0.start > now }
            .sorted { ($0.start, $0.id) < ($1.start, $1.id) }
        return Array(sorted.prefix(max(0, limit)))
    }

    /// start − TravelMath.minutes(seconds: travel) × 60; nil without travel. Same rounding as the gap row's "Leave by".
    static func leaveBy(_ p: NowNextPlan) -> Int? {
        p.travelSeconds.map { p.start - TravelMath.minutes(seconds: $0) * 60 }
    }

    enum Phase: Equatable, Sendable {
        case leaveIn(until: Int), timeToLeave(until: Int), startsIn(until: Int), startingNow
    }

    /// With travel: now < leaveBy → leaveIn(leaveBy); now < start → timeToLeave(start); else startingNow.
    /// Without:     now < start → startsIn(start); else startingNow.
    static func phase(_ p: NowNextPlan, now: Int) -> Phase {
        if let leave = leaveBy(p) {
            if now < leave { return .leaveIn(until: leave) }
            return now < p.start ? .timeToLeave(until: p.start) : .startingNow
        }
        return now < p.start ? .startsIn(until: p.start) : .startingNow
    }

    /// The first upcoming plan, if it starts within `activityWindow` (inclusive).
    static func activityTarget(_ plans: [NowNextPlan], now: Int) -> NowNextPlan? {
        upcoming(plans, now: now, limit: 1).first.flatMap { $0.start - now <= activityWindow ? $0 : nil }
    }

    /// Who sees a reminder for a plan: everyone on a personal trip; on a shared trip (the root's
    /// isSharedRemotely), the plan's assignee or, unassigned, everyone. The assignee id compares case-insensitively.
    static func remindsHere(tripIsShared: Bool, assigneeKey: String?, assigneeUserID: String?, me: String?) -> Bool {
        guard tripIsShared else { return true }
        guard assigneeKey != nil else { return true }
        guard let me, let assigneeUserID else { return false }
        return assigneeUserID.lowercased() == me.lowercased()
    }

    /// The legs worth asking for: the first `legsToAsk` upcoming plans that start within `legHorizon` of `now`.
    static func legsWorthAsking(_ plans: [NowNextPlan], now: Int) -> [NowNextPlan] {
        upcoming(plans, now: now, limit: legsToAsk).filter { $0.start - now <= legHorizon }
    }

    /// The plans the widget snapshot holds: the next `snapshotCount` within `snapshotHorizon`.
    static func snapshotPlans(_ plans: [NowNextPlan], now: Int) -> [NowNextPlan] {
        upcoming(plans, now: now, limit: snapshotCount).filter { $0.start - now <= snapshotHorizon }
    }
}

// MARK: - Leave reminders

nonisolated enum LeaveNotices {
    /// + plan id lowercase: the request / alarm id.
    static let prefix = "clearlist.leave."
    /// Fires 10 min before leave-by.
    static let lead = 600
    /// Never scheduled less than 5 s ahead (never late).
    static let minAhead = 5
    /// At most a day ahead.
    static let horizon = 86_400
    static let maxPending = 6
    /// Fired records older than this are forgotten.
    static let keepFired = 86_400

    struct Notice: Equatable, Sendable {
        var id: String
        var plan: NowNextPlan
        var fireAt: Int
        var leaveBy: Int
    }

    /// - Upcoming, remindsHere, with leaveBy.
    /// - fireAt = leaveBy − lead; now + minAhead ≤ fireAt ≤ now + horizon.
    /// - Not already fired for this start (fired[plan.id] == plan.start).
    /// - By (fireAt, plan id); the first maxPending.
    static func plan(_ plans: [NowNextPlan], now: Int, fired: [String: Int]) -> [Notice] {
        let notices = NowNext.upcoming(plans, now: now).compactMap { p -> Notice? in
            guard p.remindsHere, let leave = NowNext.leaveBy(p) else { return nil }
            let fireAt = leave - lead
            guard fireAt >= now + minAhead, fireAt <= now + horizon, fired[p.id] != p.start else { return nil }
            return Notice(id: prefix + p.id, plan: p, fireAt: fireAt, leaveBy: leave)
        }
        let sorted = notices.sorted { ($0.fireAt, $0.plan.id) < ($1.fireAt, $1.plan.id) }
        return Array(sorted.prefix(maxPending))
    }

    /// The previously scheduled notices that are about to go off (fireAt < now + minAhead) for a plan still to remind:
    /// upcoming, reminded here, with a travel time and the same start. `plan` no longer wants them (never late), but
    /// removing one in its last seconds would lose it and adding it again would repeat it, so they are left as they
    /// are and kept in the ledger until `fired` records them. (A plan done, moved or gone still loses it; a new
    /// travel time whose moment is still ahead replaces it under the same id.) `lateBy`: how long after its moment one
    /// may still be on its way (Android's inexact alarms; iOS passes only the requests still pending). By (fireAt, plan id).
    static func imminent(_ scheduled: [Notice], plans: [NowNextPlan], now: Int, lateBy: Int = 0) -> [Notice] {
        let upcoming = Dictionary(NowNext.upcoming(plans, now: now).map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return scheduled.compactMap { notice -> Notice? in
            guard notice.fireAt < now + minAhead, notice.fireAt > now - lateBy, let p = upcoming[notice.plan.id], p.remindsHere,
                  p.start == notice.plan.start,
                  let leave = NowNext.leaveBy(p) else { return nil }
            return Notice(id: notice.id, plan: p, fireAt: notice.fireAt, leaveBy: leave)
        }
        .sorted { ($0.fireAt, $0.plan.id) < ($1.fireAt, $1.plan.id) }
    }

    /// The fired ledger after a refresh:
    /// - a previously scheduled notice whose fireAt ≤ now has fired, so record plan id → start;
    /// - drop records whose start < now − 86 400.
    static func fired(_ previous: [String: Int], scheduled: [Notice], now: Int) -> [String: Int] {
        var result = previous
        for notice in scheduled where notice.fireAt <= now { result[notice.plan.id] = notice.plan.start }
        return result.filter { $0.value >= now - keepFired }
    }

    /// Android, at delivery: ceil((leaveBy − now) / 60), 0 when ≤ 0.
    static func minutesLeft(leaveBy: Int, now: Int) -> Int {
        leaveBy > now ? (leaveBy - now + 59) / 60 : 0
    }
}

// MARK: - The prompt card

nonisolated enum LeavePrompt {
    /// `enabled && notAskedYet && !dismissed && isToday && hasUpcomingTimedPlan`.
    static func shows(enabled: Bool, notAskedYet: Bool, dismissed: Bool, isToday: Bool, hasUpcomingTimedPlan: Bool) -> Bool {
        enabled && notAskedYet && !dismissed && isToday && hasUpcomingTimedPlan
    }
}

// MARK: - The day link

/// `clearlist://list?id=<root>&stop=<stop>&day=<yyyy-MM-dd>`: opens a trip on one of its days.
nonisolated enum TripDayLink {
    struct Target: Equatable, Sendable {
        /// Lowercase.
        var stopID: String
        var day: String
    }

    /// A UUID and a real `yyyy-MM-dd` (`TripTime.parseDay`); else nil. The stop comes back lowercase.
    static func parse(stop: String?, day: String?) -> Target? {
        guard let stop, let day, let uuid = UUID(uuidString: stop), TripTime.parseDay(day) != nil else { return nil }
        return Target(stopID: uuid.uuidString.lowercased(), day: day)
    }

    /// The `clearlist.openTripDay` value: "<stop lowercase>|<day>".
    static func stored(_ target: Target) -> String { "\(target.stopID)|\(target.day)" }

    static func parseStored(_ value: String?) -> Target? {
        guard let parts = value?.split(separator: "|", omittingEmptySubsequences: false), parts.count == 2 else { return nil }
        return parse(stop: String(parts[0]), day: String(parts[1]))
    }

    static func url(tripID: String, stopID: String, day: String) -> URL? {
        var components = URLComponents()
        components.scheme = "clearlist"
        components.host = "list"
        components.queryItems = [URLQueryItem(name: "id", value: tripID.lowercased()),
                                 URLQueryItem(name: "stop", value: stopID.lowercased()), URLQueryItem(name: "day", value: day)]
        return components.url
    }
}

// MARK: - Words

nonisolated enum NowNextText {
    /// "Next · Tower of London · 11:00" (the M5 `TripNowNext.nextLine` wording).
    static func caption(name: String, start: Int, zone: TimeZone, locale: Locale = .current) -> String {
        "Next · \(name) · \(time(start, zone: zone, locale: locale))"
    }

    /// "11:00" in the stop's zone.
    static func time(_ start: Int, zone: TimeZone, locale: Locale = .current) -> String {
        TripText.time(Date(timeIntervalSince1970: TimeInterval(start)), zone: zone, locale: locale)
    }

    /// "14 min walking": nil without a travel time or a mode.
    static func journey(_ plan: NowNextPlan) -> String? {
        guard let seconds = plan.travelSeconds, let mode = plan.travelMode else { return nil }
        return TravelText.journey(minutes: TravelMath.minutes(seconds: seconds), mode: mode)
    }

    /// "Leave in 10 min for Tower of London".
    static func leaveTitle(minutes: Int, name: String) -> String { "Leave in \(TripText.duration(minutes: minutes)) for \(name)" }

    /// "14 min walking · starts 11:00"; without a journey just "Starts 11:00".
    static func leaveBody(_ plan: NowNextPlan, locale: Locale = .current) -> String {
        let clock = time(plan.start, zone: TimeZone(identifier: plan.zoneID) ?? .current, locale: locale)
        guard let journey = journey(plan) else { return "Starts \(clock)" }
        return "\(journey) · starts \(clock)"
    }

    /// The Live Activity's content state for a plan.
    static func state(_ plan: NowNextPlan, locale: Locale = .current) -> NowNextState {
        let zone = TimeZone(identifier: plan.zoneID) ?? .current
        return NowNextState(
            planID: plan.id, stopID: plan.stopID, day: plan.day, planName: plan.name,
            caption: caption(name: plan.name, start: plan.start, zone: zone, locale: locale),
            start: Date(timeIntervalSince1970: TimeInterval(plan.start)),
            startText: time(plan.start, zone: zone, locale: locale),
            leaveBy: NowNext.leaveBy(plan).map { Date(timeIntervalSince1970: TimeInterval($0)) },
            journey: journey(plan), modeSymbol: plan.travelSeconds != nil ? plan.travelMode.map(TravelText.symbol) : nil,
            directionsLink: plan.hasPlaceCoordinates ? DeepLinkRoute.directions(trip: plan.tripID, plan: plan.id).url?.absoluteString : nil)
    }

    /// The widget's entry for a plan.
    static func entry(_ plan: NowNextPlan, trip: NowNextTrip, locale: Locale = .current) -> NowNextEntry {
        let s = state(plan, locale: locale)
        return NowNextEntry(tripID: plan.tripID, tripName: trip.name, tripEmoji: trip.emoji, accentColorHex: trip.accentColorHex,
                            stopID: plan.stopID, day: plan.day, planID: plan.id, planName: plan.name, start: s.start,
                            leaveBy: s.leaveBy, caption: s.caption, startText: s.startText, journey: s.journey,
                            modeSymbol: s.modeSymbol, directionsLink: s.directionsLink)
    }

    /// The entries of the widget snapshot: the next 8 plans within 36 hours.
    static func snapshot(_ plans: [NowNextPlan], trips: [String: NowNextTrip], now: Int, locale: Locale = .current) -> [NowNextEntry] {
        NowNext.snapshotPlans(plans, now: now).compactMap { plan in
            trips[plan.tripID].map { entry(plan, trip: $0, locale: locale) }
        }
    }
}

// MARK: - Live Activity planner

#if canImport(ActivityKit) && os(iOS)
typealias NowNextState = TripNowNextAttributes.ContentState

/// What `TripNowNextActivityService.sync` does, decided without ActivityKit; modelled on `EventCountdownPlanner`.
nonisolated enum NowNextActivityPlanner {
    typealias State = TripNowNextAttributes.ContentState

    /// What an activity shows: its fixed attributes as plain values (ActivityAttributes isn't Equatable) and its state.
    struct Target: Equatable {
        var tripID, tripName, tripEmoji, accentColorHex: String
        var state: State
    }

    struct Running: Equatable {
        var activityID: String
        var target: Target
        /// False once the system has ended it (ActivityKit's 8-hour limit): it stays listed, on the Lock Screen, until
        /// dismissed, but can't be updated any more.
        var isLive = true
    }

    struct Plan: Equatable {
        /// Activity ids to end (dismissal .immediate).
        var end: [String] = []
        /// The activity to update, with its new state in `target.state`.
        var update: Running?
        var start: Target?
    }

    /// The target for the first plan within the activity window, from its trip.
    static func target(_ plan: NowNextPlan, trip: NowNextTrip, locale: Locale = .current) -> Target {
        Target(tripID: plan.tripID, tripName: trip.name, tripEmoji: trip.emoji, accentColorHex: trip.accentColorHex,
               state: NowNextText.state(plan, locale: locale))
    }

    /// - No target: end everything.
    /// - End activities of other trips.
    /// - Same tripID and same name/emoji/colour: update when the state differs, else nothing.
    /// - Otherwise end it and start again.
    /// - Duplicates of the kept activity are ended.
    /// - One the system ended (a day of plans outlasts ActivityKit's 8 hours) is cleared away and never kept, so a
    ///   new one starts for the target.
    static func plan(target: Target?, running all: [Running]) -> Plan {
        var plan = Plan()
        plan.end = all.filter { !$0.isLive }.map(\.activityID)
        let running = all.filter(\.isLive)
        guard let target else {
            plan.end += running.map(\.activityID)
            return plan
        }
        let mine = running.filter { $0.target.tripID == target.tripID }
        plan.end += running.filter { $0.target.tripID != target.tripID }.map(\.activityID)
        let same: (Running) -> Bool = {
            $0.target.tripName == target.tripName && $0.target.tripEmoji == target.tripEmoji
                && $0.target.accentColorHex == target.accentColorHex
        }
        if let keep = mine.first(where: same) {
            plan.end += mine.filter { $0.activityID != keep.activityID }.map(\.activityID)
            if keep.target.state != target.state { plan.update = Running(activityID: keep.activityID, target: target) }
        } else {
            plan.end += mine.map(\.activityID)
            plan.start = target
        }
        return plan
    }

    /// ActivityKit's stale date: when the big line changes by itself.
    static func staleDate(_ state: State, now: Date) -> Date {
        if let leaveBy = state.leaveBy, leaveBy > now { return leaveBy }
        return state.start
    }

    /// 100 within the hour before leaving (or starting), else 60.
    static func relevance(_ state: State, now: Date) -> Double {
        let mark = state.leaveBy ?? state.start
        return mark.timeIntervalSince(now) <= 3_600 ? 100 : 60
    }
}
#else
nonisolated struct NowNextState: Equatable {
    var planID: String, stopID: String, day: String, planName: String, caption: String
    var start: Date
    var startText: String
    var leaveBy: Date?
    var journey: String?
    var modeSymbol: String?
    var directionsLink: String? = nil
}
#endif
