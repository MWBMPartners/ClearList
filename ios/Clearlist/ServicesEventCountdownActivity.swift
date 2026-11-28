//
//  ServicesEventCountdownActivity.swift
//  Clearlist
//
//  The Live Activity for an event inside ActivityKit's 8-hour limit: started or moved
//  whenever the app syncs (on leaving the app, and in the companion refresh) while the
//  soonest event is within 8 h, kept on that event, and ended when the event is cleared,
//  moved out of the window, or has passed (stale at the event, "It's time!", ended by the
//  next sync). Decisions live in `EventCountdownPlanner`.
//

import Foundation

#if canImport(ActivityKit) && os(iOS)
import ActivityKit

@MainActor
final class EventCountdownActivityService {
    static let shared = EventCountdownActivityService()
    private init() {}

    typealias Event = EventCountdownEvent

    /// Brings the activity in line with `events`: one for the soonest event inside the window.
    func sync(_ events: [Event], now: Date = .now) {
        let running = Activity<EventCountdownAttributes>.activities.map { activity in
            EventCountdownPlanner.Running(
                activityID: activity.id,
                event: Event(id: activity.attributes.listID, name: activity.attributes.listName,
                             emoji: activity.attributes.listEmoji, accentColorHex: activity.attributes.accentColorHex,
                             date: activity.content.state.eventDate))
        }
        let plan = EventCountdownPlanner.plan(events: events, running: running, now: now)
        end(plan.end)
        if let update = plan.update,
           let activity = Activity<EventCountdownAttributes>.activities.first(where: { $0.id == update.activityID }) {
            let content = Self.content(for: update.date, now: now)
            Task { await activity.update(content) }
        }
        if let target = plan.start, ActivityAuthorizationInfo().areActivitiesEnabled {
            let attributes = EventCountdownAttributes(listID: target.id, listName: target.name,
                                                      listEmoji: target.emoji, accentColorHex: target.accentColorHex)
            do {
                _ = try Activity.request(attributes: attributes, content: Self.content(for: target.date, now: now), pushType: nil)
            } catch {
                print("[EventCountdownActivityService] Failed to start Live Activity: \(error.localizedDescription)")
            }
        }
    }

    /// Stale at the event, so the lock screen shows "It's time!" even if the app never runs
    /// again; more relevant in the final hour when several activities compete.
    static func content(for date: Date, now: Date) -> ActivityContent<EventCountdownAttributes.ContentState> {
        ActivityContent(state: .init(eventDate: date), staleDate: date,
                        relevanceScore: date.timeIntervalSince(now) <= 3_600 ? 100 : 50)
    }

    private func end(_ ids: [String]) {
        guard !ids.isEmpty else { return }
        Task {
            for activity in Activity<EventCountdownAttributes>.activities where ids.contains(activity.id) {
                await activity.end(nil, dismissalPolicy: .immediate)
            }
        }
    }
}

#else

@MainActor
final class EventCountdownActivityService {
    static let shared = EventCountdownActivityService()
    private init() {}
    typealias Event = EventCountdownEvent
    func sync(_ events: [Event], now: Date = .now) {}
}

#endif
