//
//  ServicesNotificationService.swift
//  Clearlist
//
//  Schedules the two user-facing list alerts:
//    • Recurring reset — a repeating calendar alert ("your list has reset"); the
//      actual un-ticking happens in `reconcile(in:)` when the app next runs,
//      since a local notification can't mutate data on delivery.
//    • Completion reminder — a "check you have everything" alert that is only
//      armed while the list still has unchecked items.
//
//  Notification taps route through AppDelegate's UNUserNotificationCenterDelegate
//  (ClearlistApp.swift), which writes `clearlist.openListID` for ContentView to
//  open the list — so every request just carries `userInfo["listID"]`.
//

import Foundation
import SwiftData
import UserNotifications

/// The part of `UNUserNotificationCenter` the scheduling uses, so tests can use a fake (no real notifications).
protocol NotificationScheduling: Sendable {
    func removePendingNotificationRequests(withIdentifiers identifiers: [String])
    func schedule(_ request: UNNotificationRequest)
    func add(_ request: UNNotificationRequest) async throws
    func pendingNotificationRequests() async -> [UNNotificationRequest]
    func deliveredIdentifiers() async -> [String]
    func removeDeliveredNotifications(withIdentifiers identifiers: [String])
}

extension UNUserNotificationCenter: NotificationScheduling {
    func schedule(_ request: UNNotificationRequest) { add(request, withCompletionHandler: nil) }
    func deliveredIdentifiers() async -> [String] { await deliveredNotifications().map(\.request.identifier) }
}

@MainActor
final class NotificationService {
    static let shared = NotificationService(center: UNUserNotificationCenter.current())
    init(center: some NotificationScheduling) { self.center = center }

    private let center: any NotificationScheduling

    private func resetID(_ list: ClearList) -> String { "clearlist.reset.\(list.id.uuidString)" }
    private func reminderID(_ list: ClearList) -> String { "clearlist.reminder.\(list.id.uuidString)" }

    // MARK: Authorization

    /// Requests alert permission the first time the user arms a schedule. Returns
    /// whether notifications are usable; never prompts twice.
    @discardableResult
    func requestAuthorizationIfNeeded() async -> Bool {
        #if DEBUG && canImport(UIKit)
        if StyleTour.isOn { return false }
        #endif
        let center = UNUserNotificationCenter.current()
        let settings = await center.notificationSettings()
        switch settings.authorizationStatus {
        case .authorized, .provisional, .ephemeral: return true
        case .denied: return false
        case .notDetermined:
            return (try? await center.requestAuthorization(options: [.alert, .sound, .badge])) ?? false
        @unknown default: return false
        }
    }

    // MARK: Scheduling

    /// Cancels and re-schedules both this list's reset alert and completion reminder.
    func refresh(_ list: ClearList) {
        center.removePendingNotificationRequests(withIdentifiers: [resetID(list), reminderID(list)])
        guard list.isEverydayList else { return }

        // A recurring list that was just armed gets its reset clock started now,
        // so the first reset is the *next* occurrence, not a retroactive one.
        if list.isRecurring && list.lastResetAt == nil { list.lastResetAt = Date() }

        if let components = list.recurrenceComponents {
            let content = UNMutableNotificationContent()
            content.title = "\(list.emoji) \(list.name)"
            content.body = "Your list has reset — time to get everything ready."
            content.sound = .default
            content.userInfo = ["listID": list.id.uuidString]
            let trigger = UNCalendarNotificationTrigger(dateMatching: components, repeats: true)
            center.schedule(UNNotificationRequest(identifier: resetID(list), content: content, trigger: trigger))
        }

        scheduleReminder(list)
    }

    /// (Re)arms the completion reminder, but only while the list still has
    /// something to tick off — so a finished list never nags.
    func scheduleReminder(_ list: ClearList) {
        center.removePendingNotificationRequests(withIdentifiers: [reminderID(list)])
        guard list.reminderEnabled, list.isEverydayList else { return }

        // Crossed-out items aren't still to tick (`uncheckedCount` counts open items).
        let remaining = list.uncheckedCount
        guard remaining > 0 else { return }

        let trigger: UNNotificationTrigger
        if let c = list.reminderComponents {
            trigger = UNCalendarNotificationTrigger(dateMatching: c, repeats: true)
        } else if let date = list.reminderDate, date > Date() {
            let c = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute], from: date)
            trigger = UNCalendarNotificationTrigger(dateMatching: c, repeats: false)
        } else {
            return
        }

        let content = UNMutableNotificationContent()
        content.title = "\(list.emoji) \(list.name)"
        // A repeating reminder fires across future cycles, so its body can't quote
        // a live count (it would freeze at today's number). Only the one-time
        // reminder, armed fresh each time, names the exact remaining count.
        content.body = list.isRecurring
            ? "Check you have everything on your list."
            : "\(String(AttributedString(localized: "^[\(remaining) item](inflect: true)").characters)) still to collect. Check you have everything."
        content.sound = .default
        content.userInfo = ["listID": list.id.uuidString]

        center.schedule(UNNotificationRequest(identifier: reminderID(list), content: content, trigger: trigger))
    }

    /// Call after a check-off or a cross-out: cancels the reminder once
    /// everything is ticked or crossed out, or re-arms it if the list dropped
    /// back below complete.
    func cancelReminderIfComplete(_ list: ClearList) {
        if list.totalCount > 0, list.allCollected {
            center.removePendingNotificationRequests(withIdentifiers: [reminderID(list)])
        } else {
            scheduleReminder(list)
        }
    }

    // MARK: Due items

    private static let duePrefix = "clearlist.due."
    /// V2's reminders for items' dates: under the due prefix, so the same sweep clears them.
    static let dateReminderPrefix = "clearlist.due.date."
    private var dueRefresh: Task<Void, Never>?

    /// Which open items remind this device when they fall due: everything on a
    /// personal list, and on a shared list the user's own items and nobody's.
    /// Checked and crossed-out items never remind.
    static func remindsHere(_ item: ListItem, myUserID: String?) -> Bool {
        guard !item.isChecked, !item.isCrossedOut, item.dueDate != nil, let list = item.list, list.isEverydayList, !list.isTemplate else { return false }
        guard list.isSharedRemotely else { return true }
        return item.assigneeKey == nil || (myUserID != nil && item.assignedToUserID?.lowercased() == myUserID?.lowercased())
    }

    /// How many due reminders fit under iOS's 64-request ceiling (a margin of 4). Leave reminders are counted in
    /// `reservedByLists`, so they come off it, and six slots always stay free for them whatever order the two
    /// refreshes run in (M9a §2.6).
    static func dueRoom(reservedByLists: Int, pendingLeave: Int) -> Int {
        max(0, 60 - (reservedByLists - pendingLeave) - LeaveNotices.maxPending)
    }

    /// Re-arms a reminder at each due item's time (the nearest 40: iOS keeps 64
    /// pending, and lists' own reminders need room).
    func refreshDueReminders(in context: ModelContext, now: Date = Date()) async {
        // One sweep at a time: a later one must not leave an earlier one's reminders behind it.
        let previous = dueRefresh
        let task = Task {
            await previous?.value
            await sweepDueReminders(in: context, now: now)
        }
        dueRefresh = task
        await task.value
    }

    /// Every item reminder, pending or delivered, goes; then those of the lists the new account sees are armed again.
    @discardableResult
    func accountSwitched(in context: ModelContext?, now: Date = Date()) -> Task<Void, Never> {
        let previous = dueRefresh
        let task = Task {
            await previous?.value
            let pending = await center.pendingNotificationRequests().map(\.identifier)
            center.removePendingNotificationRequests(withIdentifiers: pending.filter { $0.hasPrefix(Self.duePrefix) })
            let delivered = await center.deliveredIdentifiers()
            center.removeDeliveredNotifications(withIdentifiers: delivered.filter { $0.hasPrefix(Self.duePrefix) })
            if let context { await sweepDueReminders(in: context, now: now) }
        }
        dueRefresh = task
        return task
    }

    private func sweepDueReminders(in context: ModelContext, now: Date) async {
        // One scan of the pending set: drop our stale due reminders and measure how
        // much of iOS's 64-request ceiling the list reset/reminder alerts already use.
        let pending = await center.pendingNotificationRequests().map(\.identifier)
        center.removePendingNotificationRequests(withIdentifiers: pending.filter { $0.hasPrefix(Self.duePrefix) })
        let reservedByLists = pending.filter { !$0.hasPrefix(Self.duePrefix) }.count
        let pendingLeave = pending.filter { $0.hasPrefix(LeaveNotices.prefix) }.count
        let room = Self.dueRoom(reservedByLists: reservedByLists, pendingLeave: pendingLeave)
        guard room > 0 else { return }

        let descriptor = FetchDescriptor<ListItem>(predicate: #Predicate { $0.isChecked == false && $0.dueDate != nil })
        guard let items = try? context.fetch(descriptor) else { return }
        let me = SupabaseManager.shared.currentUserId
        let upcoming = ListViewSafety.uniqueByID(items)
            .filter { ($0.dueDate ?? .distantPast) > now && $0.list?.isVisibleToCurrentAccount == true && Self.remindsHere($0, myUserID: me) }
            .sorted { ($0.dueDate ?? .distantFuture) < ($1.dueDate ?? .distantFuture) }
            .prefix(room)

        // Build requests on the main actor (model access), then add them
        // concurrently — each `add` is an async IPC round-trip to usernotificationd.
        var requests: [UNNotificationRequest] = upcoming.compactMap { item in
            guard let due = item.dueDate, let list = item.list else { return nil }
            let content = UNMutableNotificationContent()
            content.title = "⏰ \(item.emoji) \(item.name)"
            let forWhom = list.isSharedRemotely ? "" : item.assignedTo.flatMap { $0 == "You" ? nil : " for \($0)" } ?? ""
            content.body = "Due now\(forWhom) · \(list.emoji) \(list.name)"
            content.sound = .default
            content.userInfo = ["listID": list.id.uuidString]
            let parts = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute], from: due)
            let trigger = UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
            return UNNotificationRequest(identifier: Self.duePrefix + item.id.uuidString, content: content, trigger: trigger)
        }
        if V2Flags.shell() {
            let cancelBy = cancelByRequests(in: context, now: now, myUserID: me)
            let store = DateReminderStore()
            let dated = ItemReminders.requests(in: context, now: now, myUserID: me, store: store)
            // The soonest of all fit under the ceiling.
            requests = Array((requests + cancelBy + dated.map(\.request)).sorted { Self.fireDate($0) < Self.fireDate($1) }.prefix(room))
            let kept = Set(requests.map(\.identifier))
            let scheduled = dated.filter { kept.contains($0.request.identifier) }.map { ($0.reminder.id, $0.reminder.at) }
            store.ledger = ReminderPlan.ledger(store.ledger, scheduled: Dictionary(scheduled) { first, _ in first },
                                               now: Int(now.timeIntervalSince1970))
        }
        await withTaskGroup(of: Void.self) { group in
            for request in requests {
                group.addTask { try? await self.center.add(request) }
            }
        }
    }

    private static func fireDate(_ request: UNNotificationRequest) -> Date {
        (request.trigger as? UNCalendarNotificationTrigger).flatMap { Calendar.current.date(from: $0.dateComponents) } ?? .distantFuture
    }

    /// ClearList V2: a reminder before each booking's cancel-by date (`CancelByReminder`). Under the due reminders'
    /// prefix, so the same sweep clears them.
    private func cancelByRequests(in context: ModelContext, now: Date, myUserID: String?) -> [UNNotificationRequest] {
        let descriptor = FetchDescriptor<ListItem>(predicate: #Predicate { $0.isChecked == false && $0.cancelByText != nil })
        return ListViewSafety.uniqueByID((try? context.fetch(descriptor)) ?? []).compactMap { item in
            guard !item.isCrossedOut, let list = item.list, !list.isTemplate, list.isVisibleToCurrentAccount,
                  !list.isSharedRemotely || item.assigneeKey == nil
                    || (myUserID != nil && item.assignedToUserID?.lowercased() == myUserID?.lowercased()),
                  let at = CancelByReminder.fireAt(item.cancelByText, now: TripTime.epoch(now)),
                  let when = TripHubText.cancelBy(item.cancelByText, now: at) else { return nil }
            let content = UNMutableNotificationContent()
            content.title = "⏰ \(item.name)"
            content.body = "\(when) · \(list.name)"
            content.sound = .default
            content.userInfo = ["listID": list.treeRootID.uuidString]
            let parts = Calendar.current.dateComponents([.year, .month, .day, .hour, .minute],
                                                        from: Date(timeIntervalSince1970: TimeInterval(at)))
            let trigger = UNCalendarNotificationTrigger(dateMatching: parts, repeats: false)
            return UNNotificationRequest(identifier: Self.duePrefix + "cancelby." + item.id.uuidString, content: content, trigger: trigger)
        }
    }

    func cancel(_ list: ClearList) {
        center.removePendingNotificationRequests(withIdentifiers: [resetID(list), reminderID(list)])
    }

    // MARK: Reconcile (app foreground)

    /// Performs any recurring resets that came due while the app was closed and
    /// re-arms every schedule. Idempotent: at most one reset per cycle. A shared
    /// list resets only on its owner's devices, for everyone (a weekly chores
    /// list); members' schedules there only remind.
    func reconcile(in context: ModelContext) {
        let now = Date()
        let descriptor = FetchDescriptor<ClearList>(
            predicate: #Predicate { $0.recurrenceFrequency != 0 && $0.isArchived == false && $0.parentListID == nil }
        )
        guard let lists = try? context.fetch(descriptor) else { return }

        var didReset = false
        for list in lists {
            let resets = !list.isSharedRemotely || list.shareRole == "owner"
            if resets, let due = list.latestResetDate(after: list.lastResetAt ?? list.createdAt, now: now) {
                list.resetForNewCycle(due: due, now: now)
                didReset = true
            }
            refresh(list)
        }
        if didReset { try? context.save() }
        Task { await refreshDueReminders(in: context) }
    }
}
