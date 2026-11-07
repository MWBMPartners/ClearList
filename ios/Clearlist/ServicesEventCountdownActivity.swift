//
//  ServicesEventCountdownActivity.swift
//  Clearlist
//
//  The Live Activity for the final hour before a list's event: started while the app
//  is open once the event is within an hour, kept on the soonest event, moved if the
//  event moves, and ended when it arrives or is cancelled.
//

import Foundation

#if canImport(ActivityKit) && os(iOS)
import ActivityKit

@MainActor
final class EventCountdownActivityService {
    static let shared = EventCountdownActivityService()
    private init() {}

    struct Event { let id: String, name: String, emoji: String, accentColorHex: String, date: Date }

    /// Brings the activity in line with `events`: one for the soonest event inside its final hour.
    func sync(_ events: [Event], now: Date = .now) {
        let target = EventCountdownWindow.soonest(events.map { (id: $0.id, date: $0.date) }, now: now)
            .flatMap { pick in events.first { $0.id == pick.id } }
        let running = Activity<EventCountdownAttributes>.activities
        guard let target else {
            end(running.map(\.id))
            return
        }
        end(running.filter { $0.attributes.listID != target.id }.map(\.id))
        let content = Self.content(for: target.date)
        if let same = running.first(where: { $0.attributes.listID == target.id }) {
            guard same.content.state.eventDate != target.date else { return }
            Task { await same.update(content) }
        } else if ActivityAuthorizationInfo().areActivitiesEnabled {
            let attributes = EventCountdownAttributes(listID: target.id, listName: target.name,
                                                      listEmoji: target.emoji, accentColorHex: target.accentColorHex)
            do {
                _ = try Activity.request(attributes: attributes, content: content, pushType: nil)
            } catch {
                print("[EventCountdownActivityService] Failed to start Live Activity: \(error.localizedDescription)")
            }
        }
    }

    /// Stale a minute after the moment, so it never lingers looking live.
    private static func content(for date: Date) -> ActivityContent<EventCountdownAttributes.ContentState> {
        ActivityContent(state: .init(eventDate: date), staleDate: date.addingTimeInterval(60))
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
    struct Event { let id: String, name: String, emoji: String, accentColorHex: String, date: Date }
    func sync(_ events: [Event], now: Date = .now) {}
}

#endif
