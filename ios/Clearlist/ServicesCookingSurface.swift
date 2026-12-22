//
//  ServicesCookingSurface.swift
//  Clearlist
//
//  Cooking away from its own screen (ClearList V2 G9): the Live Activity, the Watch, the alert's buttons and the record
//  of what was cooked. It follows `CookingEngine`; it holds only the step in hand.
//

import Foundation
import UserNotifications
#if canImport(ActivityKit) && os(iOS)
import ActivityKit
#endif

@MainActor
final class CookingSurface {
    static let shared = CookingSurface()

    private var last: CookingGlance?

    func publish(_ state: CookSessionState?, now: Int64) {
        if let state {
            // Cooking a recipe is what "cook it again" counts from.
            let titles = state.payload.dishes.map(\.title)
            let date = Date(timeIntervalSince1970: TimeInterval(state.wallTime(state.startedAt)))
            if titles.contains(where: { (HomeFeedStore.shared.prefs.cooked?[StockEstimate.key($0)] ?? .distantPast) < date }) {
                HomeFeedStore.shared.change { $0.recordCooked(titles, at: date) }
            }
        }
        let glance = CookingGlance.make(state, now: now)
        // A glance kept from an earlier launch is cleared too.
        guard glance != last || (glance == nil && AppGroupService.readCookingGlance() != nil) else { return }
        last = glance
        AppGroupService.writeCookingGlance(glance)
        #if canImport(WatchConnectivity)
        WatchConnectivityService.shared.sendListsToWatch()
        #endif
        syncActivity(glance)
    }

    /// An alert's "Done", a Live Activity's button or Siri: the engine picks the step, taps and syncs.
    @discardableResult
    func control(_ action: CookControl.Action, step: String?) async -> Bool {
        guard V2Flags.shell() else { return false }
        let engine = CookingEngine.shared
        engine.restore()
        return await engine.control(action, step: step) != nil
    }

    static func registerAlertActions() {
        let done = UNNotificationAction(identifier: CookingEngine.doneAction, title: CookingText.done, options: [])
        let next = UNNotificationAction(identifier: CookingEngine.nextAction, title: "Next Step", options: [.foreground])
        // One call sets every category the app has, V2's date reminders among them.
        UNUserNotificationCenter.current().setNotificationCategories(Set(
            [UNNotificationCategory(identifier: CookingEngine.alertCategory, actions: [done, next], intentIdentifiers: [])]
                + ReminderResponse.categories()))
    }

    private func syncActivity(_ glance: CookingGlance?) {
        #if canImport(ActivityKit) && os(iOS)
        let running = Activity<CookingActivityAttributes>.activities
        guard let glance else {
            Task { for activity in running { await activity.end(nil, dismissalPolicy: .immediate) } }
            return
        }
        // Stale when the timer runs out, so the activity says so without the app.
        let content = ActivityContent(state: CookingActivityAttributes.ContentState(glance: glance),
                                      staleDate: glance.endsAt ?? glance.expiresAt)
        if let activity = running.first {
            Task { await activity.update(content) }
        } else if ActivityAuthorizationInfo().areActivitiesEnabled {
            // Refused from the background: it starts at the next change made in the app.
            _ = try? Activity.request(attributes: CookingActivityAttributes(), content: content, pushType: nil)
        }
        #endif
    }
}

extension CookControlIntent: CookControlPerforming {
    func performControl() async {
        guard let action = CookControl.Action(rawValue: action) else { return }
        await CookingSurface.shared.control(action, step: stepID)
    }
}
