//
//  ServicesNotificationService.swift
//  Clearlist
//
//  Centralized notification service for:
//    - Geo-fence store arrival reminders (enhances existing LocationService)
//    - Budget threshold alerts (90%+ budget usage)
//    - Restock reminders (items overdue based on purchase frequency)
//    - List completion nudges
//
//  Uses UNUserNotificationCenter for local notifications.
//  LocationService already handles basic store arrival — this service adds
//  richer context (item counts, budget status) and new notification categories.
//

import Foundation
import Combine
import SwiftData

#if canImport(UIKit)
import UserNotifications

// MARK: - Notification Service

@MainActor
final class NotificationService: ObservableObject {

    static let shared = NotificationService()

    @Published var isAuthorized = false

    private init() {
        checkAuthorization()
    }

    // MARK: - Authorization

    func requestAuthorization() {
        UNUserNotificationCenter.current().requestAuthorization(
            options: [.alert, .badge, .sound]
        ) { [weak self] granted, _ in
            Task { @MainActor in
                self?.isAuthorized = granted
                if granted {
                    self?.registerCategories()
                }
            }
        }
    }

    func checkAuthorization() {
        UNUserNotificationCenter.current().getNotificationSettings { [weak self] settings in
            Task { @MainActor in
                self?.isAuthorized = settings.authorizationStatus == .authorized
            }
        }
    }

    // MARK: - Notification Categories

    private func registerCategories() {
        let addAction = UNNotificationAction(
            identifier: "ADD_TO_LIST",
            title: "Add to List",
            options: .foreground
        )
        let dismissAction = UNNotificationAction(
            identifier: "DISMISS",
            title: "Dismiss",
            options: .destructive
        )
        let snoozeAction = UNNotificationAction(
            identifier: "SNOOZE",
            title: "Remind Later",
            options: []
        )

        let restockCategory = UNNotificationCategory(
            identifier: "RESTOCK",
            actions: [addAction, snoozeAction, dismissAction],
            intentIdentifiers: []
        )
        let budgetCategory = UNNotificationCategory(
            identifier: "BUDGET_ALERT",
            actions: [dismissAction],
            intentIdentifiers: []
        )
        let storeCategory = UNNotificationCategory(
            identifier: "STORE_ARRIVAL",
            actions: [addAction, dismissAction],
            intentIdentifiers: []
        )

        UNUserNotificationCenter.current().setNotificationCategories([
            restockCategory, budgetCategory, storeCategory
        ])
    }

    // MARK: - Store Arrival (Enhanced)

    /// Enhanced store arrival notification with item count and list details.
    /// Called by LocationService when a geofence is triggered.
    func sendStoreArrivalNotification(
        storeName: String,
        listName: String?,
        listID: UUID?,
        uncheckedCount: Int
    ) {
        let content = UNMutableNotificationContent()
        content.title = "You're near \(storeName)"

        if let listName, uncheckedCount > 0 {
            content.body = "\(uncheckedCount) item\(uncheckedCount == 1 ? "" : "s") on \(listName) — ready to shop?"
        } else if let listName {
            content.body = "Start shopping for \(listName)?"
        } else {
            content.body = "Do you need anything while you're here?"
        }

        content.sound = .default
        content.categoryIdentifier = "STORE_ARRIVAL"

        if let listID {
            content.userInfo = ["listID": listID.uuidString, "action": "openList"]
        }

        let request = UNNotificationRequest(
            identifier: "storeArrival-\(UUID().uuidString)",
            content: content,
            trigger: nil
        )
        UNUserNotificationCenter.current().add(request)
    }

    // MARK: - Budget Alert

    /// Send a notification when a list's spending approaches or exceeds the budget.
    func sendBudgetAlert(
        listName: String,
        listID: UUID,
        usagePercent: Int,
        budget: Double,
        spent: Double
    ) {
        // Don't spam — check if we already sent one for this list recently
        let key = "budget-\(listID.uuidString)"
        let lastSent = UserDefaults.standard.double(forKey: "clearlist.notification.\(key)")
        let hoursSinceLast = (Date.now.timeIntervalSince1970 - lastSent) / 3600
        guard hoursSinceLast >= 12 else { return }  // Max once per 12 hours

        let content = UNMutableNotificationContent()
        content.categoryIdentifier = "BUDGET_ALERT"
        content.userInfo = ["listID": listID.uuidString, "action": "openList"]
        content.sound = .default

        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = "GBP"
        let spentStr = formatter.string(from: NSNumber(value: spent)) ?? String(format: "%.2f", spent)
        let budgetStr = formatter.string(from: NSNumber(value: budget)) ?? String(format: "%.2f", budget)

        if usagePercent >= 100 {
            content.title = "Budget Exceeded!"
            content.body = "\(listName) is at \(spentStr) of \(budgetStr) budget (\(usagePercent)%)."
        } else {
            content.title = "Budget Warning"
            content.body = "\(listName): \(spentStr) of \(budgetStr) (\(usagePercent)%). Getting close!"
        }

        let request = UNNotificationRequest(
            identifier: key,
            content: content,
            trigger: nil
        )
        UNUserNotificationCenter.current().add(request)
        UserDefaults.standard.set(Date.now.timeIntervalSince1970, forKey: "clearlist.notification.\(key)")
    }

    // MARK: - Recurring Item Restock

    /// Schedules a local notification for an item the user has explicitly marked as recurring.
    /// Fires after `intervalDays` days to remind them to re-add it. Replaces any prior
    /// pending notification for the same item (safe to call on every check-off).
    func scheduleItemRestock(
        itemName: String,
        emoji: String,
        listName: String,
        intervalDays: Int,
        itemID: String
    ) {
        let content = UNMutableNotificationContent()
        content.title = "Time to restock"
        content.body = "\(emoji) \(itemName) is due — add it to \(listName)"
        content.sound = .default
        content.categoryIdentifier = "RESTOCK"
        content.userInfo = ["itemName": itemName, "action": "restock"]

        let trigger = UNTimeIntervalNotificationTrigger(
            timeInterval: Double(max(intervalDays, 1)) * 86400,
            repeats: false
        )
        let identifier = "recurring-\(itemID)"
        // Remove any existing pending notification for this item before re-scheduling
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: [identifier])
        let request = UNNotificationRequest(identifier: identifier, content: content, trigger: trigger)
        UNUserNotificationCenter.current().add(request)
    }

    // MARK: - Restock Reminders

    /// Schedule restock reminders for items that are past their predicted reorder date.
    /// Called periodically (e.g., on app foreground) — deduplicates automatically.
    /// Respects engagement tracking: reduces notification frequency when user dismisses them.
    func scheduleRestockReminders(in context: ModelContext) {
        // Check feature manager and engagement tracker
        guard FeatureManager.shared.isEnabled(.notifications) else { return }
        let limit = EngagementTracker.shared.dailyLimit(for: .restockReminders)
        guard limit > 0 else { return }

        let overdueItems = SmartReorderService.overdueItems(excluding: [], in: context)

        // Limit based on engagement (full: 3, reduced: 3, minimal: 1, suppressed: 0)
        let maxItems = min(3, limit)
        for item in overdueItems.prefix(maxItems) {
            let key = "restock-\(item.itemName)"
            let lastSent = UserDefaults.standard.double(forKey: "clearlist.notification.\(key)")
            let daysSinceLast = (Date.now.timeIntervalSince1970 - lastSent) / 86400
            guard daysSinceLast >= 3 else { continue }  // Max once per 3 days per item

            let content = UNMutableNotificationContent()
            content.title = "Time to restock?"
            let daysOverdue = item.daysSinceLastPurchase - Int(item.averageDaysBetween)
            content.body = "\(item.emoji) \(item.itemName.capitalized) — you usually buy this every \(Int(item.averageDaysBetween)) days (\(daysOverdue)d overdue)."
            content.sound = .default
            content.categoryIdentifier = "RESTOCK"
            content.userInfo = ["itemName": item.itemName, "action": "restock"]

            // Schedule for 9 AM tomorrow
            var dateComponents = DateComponents()
            dateComponents.hour = 9
            dateComponents.minute = 0
            let trigger = UNCalendarNotificationTrigger(dateMatching: dateComponents, repeats: false)

            let request = UNNotificationRequest(
                identifier: key,
                content: content,
                trigger: trigger
            )
            UNUserNotificationCenter.current().add(request)
            UserDefaults.standard.set(Date.now.timeIntervalSince1970, forKey: "clearlist.notification.\(key)")
        }
    }

    // MARK: - Budget Check (Batch)

    /// Check all lists with budgets and send alerts for those approaching limits.
    /// Respects engagement tracking: reduces alerts when user dismisses them.
    func checkBudgetAlerts(in context: ModelContext) {
        guard FeatureManager.shared.isEnabled(.notifications) else { return }
        guard EngagementTracker.shared.shouldShow(.budgetAlerts) else { return }

        let descriptor = FetchDescriptor<ClearList>(
            predicate: #Predicate<ClearList> { $0.isArchived == false }
        )
        guard let lists = try? context.fetch(descriptor) else { return }

        for list in lists {
            guard let budget = list.budget, budget > 0,
                  let ratio = list.budgetUsageRatio,
                  ratio >= 0.9  // Alert at 90%+
            else { continue }

            sendBudgetAlert(
                listName: list.name,
                listID: list.id,
                usagePercent: Int(ratio * 100),
                budget: budget,
                spent: list.estimatedTotal ?? 0
            )
        }
    }

    // MARK: - Remove All Pending

    func removeAllPending() {
        UNUserNotificationCenter.current().removeAllPendingNotificationRequests()
    }
}

#else

// macOS stub
@MainActor
final class NotificationService: ObservableObject {
    static let shared = NotificationService()
    @Published var isAuthorized = false
    func requestAuthorization() {}
    func checkAuthorization() {}
    func sendStoreArrivalNotification(storeName: String, listName: String?, listID: UUID?, uncheckedCount: Int) {}
    func sendBudgetAlert(listName: String, listID: UUID, usagePercent: Int, budget: Double, spent: Double) {}
    func scheduleItemRestock(itemName: String, emoji: String, listName: String, intervalDays: Int, itemID: String) {}
    func scheduleRestockReminders(in context: ModelContext) {}
    func checkBudgetAlerts(in context: ModelContext) {}
    func removeAllPending() {}
}

#endif
