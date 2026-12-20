//
//  ServicesNowNext.swift
//  Clearlist
//
//  Now and next, the app side (holiday plan M9a §2.2, §2.6, §2.7): the collector that turns the account's live trips
//  and the M6 travel answers into `NowNextPlan` values, the scheduler for the "Leave in 10 min for …" local
//  notifications (with its two ledgers and iOS's 64-request budget), and the service that runs them together on
//  every refresh: it asks for the legs of the next few plans while the app is in the foreground, publishes the
//  widget snapshot and keeps the reminders. The rules are the pure `NowNext`, `LeaveNotices` and `NowNextText`
//  (UtilitiesNowNext.swift); the Live Activity follows the same collection. Android: `NowNextFeed`,
//  `NowNextNotices` (core/data).
//

import Foundation
import SwiftData
import UserNotifications
#if canImport(WidgetKit)
import WidgetKit
#endif

// MARK: - The setting

/// Settings ▸ Lists ▸ "Leave Reminders": per device, on unless turned off.
nonisolated enum LeaveReminders {
    static let key = "clearlist.trip.leaveReminders"
    static let dismissedKey = "clearlist.trip.leavePromptDismissed"
    static let scheduledKey = "clearlist.trip.leaveScheduled"
    static let firedKey = "clearlist.trip.leaveFired"
    static let openTripDayKey = "clearlist.openTripDay"

    static var isOn: Bool { isOn(in: .standard) }
    static func isOn(in defaults: UserDefaults) -> Bool { defaults.object(forKey: key) as? Bool ?? true }
}

extension TripDayLink {
    /// A tap's day (a link's `stop` and `day`, or a reminder's `tripStopID` and `tripDay`): stores
    /// `clearlist.openTripDay` when both are valid, before the list itself is opened. False (and nothing stored)
    /// for anything else, so a plain `clearlist://list?id=` link still just opens the list.
    @discardableResult
    nonisolated static func record(stop: String?, day: String?, in defaults: UserDefaults = .standard) -> Bool {
        guard let target = parse(stop: stop, day: day) else { return false }
        defaults.set(stored(target), forKey: LeaveReminders.openTripDayKey)
        return true
    }
}

/// A trip's day, pushed once on the trip's screen (`navigationDestination(item:)`; distinct from `TripRoute`).
struct TripDayRequest: Hashable, Identifiable {
    var stop: UUID
    var day: String
    var id: String { "\(stop.uuidString.lowercased())|\(day)" }
}

extension Notification.Name {
    /// The prompt card asked the app to recompute Now and next (the person just allowed notifications).
    static let nowNextRefreshRequested = Notification.Name("clearlist.nowNextRefreshRequested")
}

extension EventCountdownEvent {
    /// The lists M3's countdown counts down to. A trip root's eventDate is an arbitrary noon on day 1 and Now and next
    /// covers trips from their first timed plan, so trip nodes are skipped (M9a §2.8).
    @MainActor
    static func events(of lists: [ClearList]) -> [EventCountdownEvent] {
        lists.filter { !$0.isTripNode }.compactMap { list in
            list.eventDate.map {
                EventCountdownEvent(id: list.id.uuidString.lowercased(), name: list.name, emoji: list.emoji,
                                    accentColorHex: list.accentColorHex, date: $0)
            }
        }
    }
}

// MARK: - Collecting

/// The leg into a plan, as the Day screen's gap row would ask for it.
struct NowNextLeg: Equatable {
    /// `now-next|<from>|<to>`: the M6 store's slot.
    var slot: String
    var request: TravelRequest
}

struct NowNextCollection: Equatable {
    var plans: [NowNextPlan] = []
    /// By the root's lowercase id.
    var trips: [String: NowNextTrip] = [:]
    /// By plan id.
    var legs: [String: NowNextLeg] = [:]
    /// By stop id.
    var zones: [String: TimeZone] = [:]
}

@MainActor
enum NowNextCollector {
    /// The timed plans of the account's live trips with their cached travel times. Archived trips, templates,
    /// another account's shared trips and Ideas never appear. A stale travel value is used; none gives nil.
    static func collect(in context: ModelContext, accountScope: String, store: TravelETAStore,
                        myUserID: String?) -> NowNextCollection {
        let all = TripTree.uniqueLists(((try? context.fetch(FetchDescriptor<ClearList>())) ?? []).filter { !$0.isDeleted })
        let roots = all.filter {
            $0.layout == TripLayout.itinerary && $0.parentListID == nil && !$0.isArchived && !$0.isTemplate
                && $0.isVisible(in: accountScope)
        }
        var result = NowNextCollection()
        for root in roots {
            let rootID = root.id.uuidString.lowercased()
            result.trips[rootID] = NowNextTrip(name: root.name, emoji: root.emoji, accentColorHex: root.accentColorHex)
            for node in TripTree.tree(rootID: root.id, in: all) {
                let zone = TripTree.zone(of: node, in: all)
                let nodeID = node.id.uuidString.lowercased()
                result.zones[nodeID] = zone
                let days = TripTree.days(of: node, in: all)
                for day in days {
                    let items = TripPlanEdits.plans(of: node, on: day)
                    let byID = Dictionary(items.map { ($0.id.uuidString, $0) }, uniquingKeysWith: { first, _ in first })
                    let legInto = Dictionary(TravelGaps.pairs(items.map(TripPlanEdits.travelPlan)).map { ($0.to, $0.from) },
                                             uniquingKeysWith: { first, _ in first })
                    for item in items {
                        guard let start = item.startAt else { continue }
                        let planID = item.id.uuidString.lowercased()
                        var plan = NowNextPlan(
                            id: planID, tripID: rootID, stopID: nodeID, day: day, name: item.name, placeName: item.place?.name,
                            start: TripTime.epoch(start), zoneID: zone.identifier, checked: item.isChecked,
                            crossedOut: item.isCrossedOut, onDay: days.contains(item.dayDate ?? ""),
                            remindsHere: NowNext.remindsHere(tripIsShared: root.isSharedRemotely, assigneeKey: item.assigneeKey,
                                                             assigneeUserID: item.assignedToUserID, me: myUserID))
                        plan.hasPlaceCoordinates = item.place != nil
                        if let fromID = legInto[item.id.uuidString], let from = byID[fromID],
                           let request = TravelRequests.gap(from: from, to: item, zone: zone) {
                            result.legs[planID] = NowNextLeg(slot: "now-next|\(from.id.uuidString.lowercased())|\(planID)", request: request)
                            if let seconds = store.value(for: request)?.seconds {
                                plan.travelSeconds = seconds
                                plan.travelMode = request.mode
                            }
                        }
                        result.plans.append(plan)
                    }
                }
            }
        }
        return result
    }
}

// MARK: - Leave reminders

/// What the scheduler needs to know about notification permission.
enum LeaveAuthorization: Equatable {
    case notDetermined, denied, allowed
}

/// One local notification, before it becomes a `UNNotificationRequest`.
struct LeaveRequest: Equatable {
    var id: String
    var title: String
    var body: String
    var threadID: String
    /// Seconds from now: an absolute interval, so a zone change on arrival can't move it.
    var interval: TimeInterval
    var userInfo: [String: String]
}

/// The slice of `UNUserNotificationCenter` the scheduler uses (a fake in tests).
protocol LeaveNotificationCenter {
    func authorization() async -> LeaveAuthorization
    func pendingIDs() async -> [String]
    func add(_ request: LeaveRequest) async
    func remove(_ ids: [String])
}

struct SystemLeaveNotificationCenter: LeaveNotificationCenter {
    func authorization() async -> LeaveAuthorization {
        switch await UNUserNotificationCenter.current().notificationSettings().authorizationStatus {
        case .authorized, .provisional, .ephemeral: return .allowed
        case .notDetermined: return .notDetermined
        default: return .denied
        }
    }

    func pendingIDs() async -> [String] {
        await UNUserNotificationCenter.current().pendingNotificationRequests().map(\.identifier)
    }

    func add(_ request: LeaveRequest) async {
        let content = UNMutableNotificationContent()
        content.title = request.title
        content.body = request.body
        content.sound = .default
        content.threadIdentifier = request.threadID
        content.interruptionLevel = .active
        content.userInfo = request.userInfo
        let trigger = UNTimeIntervalNotificationTrigger(timeInterval: max(1, request.interval), repeats: false)
        try? await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: request.id, content: content, trigger: trigger))
    }

    func remove(_ ids: [String]) {
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: ids)
    }
}

/// `clearlist.trip.leaveScheduled`: what is armed, by notification id.
struct LeaveScheduledRecord: Codable, Equatable {
    var plan: String
    var fireAt: Int
    var start: Int
}

@MainActor
final class LeaveReminderScheduler {
    static let shared = LeaveReminderScheduler(center: SystemLeaveNotificationCenter())

    private let center: any LeaveNotificationCenter
    private let defaults: UserDefaults
    private let locale: Locale
    private var running = false
    private var latest: (plans: [NowNextPlan], now: Int, enabled: Bool)?

    init(center: any LeaveNotificationCenter, defaults: UserDefaults = .standard, locale: Locale = .current) {
        self.center = center
        self.defaults = defaults
        self.locale = locale
    }

    // MARK: Ledgers

    var scheduled: [String: LeaveScheduledRecord] {
        get { defaults.data(forKey: LeaveReminders.scheduledKey).flatMap { try? JSONDecoder().decode([String: LeaveScheduledRecord].self, from: $0) } ?? [:] }
        set { defaults.set(try? JSONEncoder().encode(newValue), forKey: LeaveReminders.scheduledKey) }
    }

    /// Plan id → the start it was reminded for.
    var fired: [String: Int] {
        get { defaults.data(forKey: LeaveReminders.firedKey).flatMap { try? JSONDecoder().decode([String: Int].self, from: $0) } ?? [:] }
        set { defaults.set(try? JSONEncoder().encode(newValue), forKey: LeaveReminders.firedKey) }
    }

    // MARK: Refreshing

    /// Brings the pending reminders in line with the plans: the fired ledger first (a scheduled notice whose time has
    /// passed has fired), then, unless the setting is off or notifications aren't allowed, every wanted notice is
    /// (re-)added (an id replaces itself, so a moved plan or a new ETA moves it) and unwanted ones are removed.
    /// Calls that overlap run one after the other, the latest inputs last.
    func refresh(plans: [NowNextPlan], now: Int, enabled: Bool = LeaveReminders.isOn) async {
        latest = (plans, now, enabled)
        guard !running else { return }
        running = true
        while let input = latest {
            latest = nil
            await perform(input.plans, now: input.now, enabled: input.enabled)
        }
        running = false
    }

    private func perform(_ plans: [NowNextPlan], now: Int, enabled: Bool) async {
        let previous = scheduled.map { id, record in
            LeaveNotices.Notice(id: id, plan: NowNextPlan(id: record.plan, tripID: "", stopID: "", day: "", name: "", placeName: nil,
                                                          start: record.start, zoneID: ""), fireAt: record.fireAt, leaveBy: 0)
        }
        let firedNow = LeaveNotices.fired(fired, scheduled: previous, now: now)
        fired = firedNow
        let pending = await center.pendingIDs().filter { $0.hasPrefix(LeaveNotices.prefix) }
        guard enabled, await center.authorization() == .allowed else {
            if !pending.isEmpty { center.remove(pending) }
            scheduled = [:]
            return
        }
        let wanted = LeaveNotices.plan(plans, now: now, fired: firedNow)
        // One about to go off (still pending: iOS hasn't delivered it) is left alone: removing it now would lose it, and
        // adding it again would repeat it.
        let waiting = Set(pending)
        let imminent = LeaveNotices.imminent(previous.filter { waiting.contains($0.id) }, plans: plans, now: now, lateBy: 60)
        let keep = Set(wanted.map(\.id) + imminent.map(\.id))
        let stale = pending.filter { !keep.contains($0) }
        if !stale.isEmpty { center.remove(stale) }
        var ledger: [String: LeaveScheduledRecord] = [:]
        for notice in imminent {
            ledger[notice.id] = LeaveScheduledRecord(plan: notice.plan.id, fireAt: notice.fireAt, start: notice.plan.start)
        }
        for notice in wanted {
            await center.add(request(for: notice, now: now))
            ledger[notice.id] = LeaveScheduledRecord(plan: notice.plan.id, fireAt: notice.fireAt, start: notice.plan.start)
        }
        scheduled = ledger
    }

    func request(for notice: LeaveNotices.Notice, now: Int) -> LeaveRequest {
        LeaveRequest(id: notice.id, title: NowNextText.leaveTitle(minutes: LeaveNotices.lead / 60, name: notice.plan.name),
                     body: NowNextText.leaveBody(notice.plan, locale: locale), threadID: "clearlist.leave.\(notice.plan.tripID)",
                     interval: TimeInterval(max(1, notice.fireAt - now)),
                     userInfo: ["listID": notice.plan.tripID, "tripStopID": notice.plan.stopID, "tripDay": notice.plan.day])
    }
}

// MARK: - The Live Activity

#if canImport(ActivityKit) && os(iOS)
import ActivityKit

/// What the activity service needs from ActivityKit, so tests can stand in a fake centre.
@MainActor
protocol NowNextActivityCentre {
    /// `ActivityAuthorizationInfo().areActivitiesEnabled`: the user's system switch (Settings > Clearlist > Live Activities).
    var areActivitiesEnabled: Bool { get }
    func running() -> [NowNextActivityPlanner.Running]
    func end(_ ids: [String])
    func update(_ id: String, state: NowNextState, staleDate: Date, relevance: Double)
    func start(_ target: NowNextActivityPlanner.Target, staleDate: Date, relevance: Double) throws
}

@MainActor
struct SystemNowNextActivityCentre: NowNextActivityCentre {
    var areActivitiesEnabled: Bool { ActivityAuthorizationInfo().areActivitiesEnabled }

    func running() -> [NowNextActivityPlanner.Running] {
        Activity<TripNowNextAttributes>.activities.map { activity in
            let a = activity.attributes
            return .init(activityID: activity.id,
                         target: .init(tripID: a.tripID, tripName: a.tripName, tripEmoji: a.tripEmoji,
                                       accentColorHex: a.accentColorHex, state: activity.content.state),
                         isLive: activity.activityState != .ended && activity.activityState != .dismissed)
        }
    }

    func end(_ ids: [String]) {
        guard !ids.isEmpty else { return }
        Task {
            for activity in Activity<TripNowNextAttributes>.activities where ids.contains(activity.id) {
                await activity.end(nil, dismissalPolicy: .immediate)
            }
        }
    }

    func update(_ id: String, state: NowNextState, staleDate: Date, relevance: Double) {
        guard let activity = Activity<TripNowNextAttributes>.activities.first(where: { $0.id == id }) else { return }
        let content = ActivityContent(state: state, staleDate: staleDate, relevanceScore: relevance)
        Task { await activity.update(content) }
    }

    func start(_ target: NowNextActivityPlanner.Target, staleDate: Date, relevance: Double) throws {
        let attributes = TripNowNextAttributes(tripID: target.tripID, tripName: target.tripName, tripEmoji: target.tripEmoji,
                                               accentColorHex: target.accentColorHex)
        let content = ActivityContent(state: target.state, staleDate: staleDate, relevanceScore: relevance)
        _ = try Activity.request(attributes: attributes, content: content, pushType: nil)
    }
}

/// Keeps one "Now and next" Live Activity in line with the next plan (§2.3), as `EventCountdownActivityService` does for
/// an event. Runs on every `NowNextService.refresh`; decisions are `NowNextActivityPlanner.plan`. Starting needs the
/// system's Live Activities switch; ending and updating never do. A start that fails (the app is in the background) is
/// ignored. There is no app-side toggle: the system switch is the user's setting (§2.9, "Live Activities off").
@MainActor
final class TripNowNextActivityService {
    static let shared = TripNowNextActivityService(centre: SystemNowNextActivityCentre())

    private let centre: NowNextActivityCentre
    init(centre: NowNextActivityCentre) { self.centre = centre }

    func sync(target: NowNextActivityPlanner.Target?, now: Date = .now) {
        let plan = NowNextActivityPlanner.plan(target: target, running: centre.running())
        centre.end(plan.end)
        if let update = plan.update {
            let state = update.target.state
            centre.update(update.activityID, state: state, staleDate: NowNextActivityPlanner.staleDate(state, now: now),
                          relevance: NowNextActivityPlanner.relevance(state, now: now))
        }
        if let start = plan.start, centre.areActivitiesEnabled {
            do {
                try centre.start(start, staleDate: NowNextActivityPlanner.staleDate(start.state, now: now),
                                 relevance: NowNextActivityPlanner.relevance(start.state, now: now))
            } catch {
                print("[TripNowNextActivityService] Failed to start Live Activity: \(error.localizedDescription)")
            }
        }
    }
}
#else
@MainActor
final class TripNowNextActivityService {
    static let shared = TripNowNextActivityService()
    func sync(target: Void? = nil, now: Date = .now) {}
}
#endif

// MARK: - The service

@MainActor
final class NowNextService {
    static let shared = NowNextService()

    private let scheduler: LeaveReminderScheduler
    private let store: () -> TravelETAStore
    /// Writes the widget snapshot; true when it changed.
    private let publish: ([NowNextEntry], String) -> Bool
    private let activity: TripNowNextActivityService
    /// The latest collection (the Live Activity, T2c, reads its target from it).
    private(set) var collection = NowNextCollection()

    init(scheduler: LeaveReminderScheduler? = nil, store: (() -> TravelETAStore)? = nil,
         publish: (([NowNextEntry], String) -> Bool)? = nil, activity: TripNowNextActivityService? = nil) {
        self.activity = activity ?? .shared
        self.scheduler = scheduler ?? .shared
        self.store = store ?? { TravelETAStore.shared }
        self.publish = publish ?? { NowNextService.publishToWidget($0, accountScope: $1) }
    }

    static let widgetKind = WidgetKinds.nowNext

    static func publishToWidget(_ entries: [NowNextEntry], accountScope: String) -> Bool {
        let changed = AppGroupService.writeNowNext(entries, accountScope: accountScope)
        #if canImport(WidgetKit)
        if changed { WidgetReloads.reloadNowNext() }
        #endif
        // The Watch's context carries the next plans (W32).
        if changed { WatchConnectivityService.shared.sendListsToWatch() }
        return changed
    }

    /// 1. collect; in the foreground ask for the legs of the next few plans. 2. publish the widget snapshot.
    /// 3. move the Live Activity to the next plan within 8 h, or end it. 4. keep the reminders.
    func refresh(in context: ModelContext, accountScope: String, isActive: Bool, now: Date = .now,
                 myUserID: String? = nil) async {
        let travel = store()
        let seconds = TripTime.epoch(now)
        let collected = NowNextCollector.collect(in: context, accountScope: accountScope, store: travel,
                                                  myUserID: myUserID ?? SupabaseManager.shared.currentUserId)
        collection = collected
        if isActive { Self.askForLegs(collected, now: seconds, store: travel) }
        _ = publish(NowNextText.snapshot(collected.plans, trips: collected.trips, now: seconds), accountScope)
        syncActivity(collected, now: now, seconds: seconds)
        await scheduler.refresh(plans: collected.plans, now: seconds)
    }

    private func syncActivity(_ collected: NowNextCollection, now: Date, seconds: Int) {
        #if canImport(ActivityKit) && os(iOS)
        let target = NowNext.activityTarget(collected.plans, now: seconds).flatMap { plan in
            collected.trips[plan.tripID].map { NowNextActivityPlanner.target(plan, trip: $0) }
        }
        activity.sync(target: target, now: now)
        #endif
    }

    /// The legs of the first `legsToAsk` upcoming plans within the horizon that have a leg and no value yet, through
    /// the M6 store (its budgets, back-off and one-second debounce). Foreground only: the caller checks.
    @discardableResult
    static func askForLegs(_ collection: NowNextCollection, now: Int, store: TravelETAStore) -> [NowNextLeg] {
        let asked = NowNext.legsWorthAsking(collection.plans, now: now).compactMap { plan -> NowNextLeg? in
            guard plan.travelSeconds == nil else { return nil }
            return collection.legs[plan.id]
        }
        for leg in asked { store.want(slot: leg.slot, leg.request) }
        return asked
    }
}
