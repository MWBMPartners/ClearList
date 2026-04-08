//
//  ViewsNotificationSettingsView.swift
//  Clearlist
//
//  Settings for push notifications & reminders:
//  geo-fence alerts, budget warnings, and restock reminders.
//

import SwiftUI
import Combine

// MARK: - Notification Settings View

struct NotificationSettingsView: View {

    @StateObject private var notificationService = NotificationService.shared

    @AppStorage("clearlist.notifications.storeArrival")   private var storeArrivalEnabled = true
    @AppStorage("clearlist.notifications.budgetAlerts")   private var budgetAlertsEnabled = true
    @AppStorage("clearlist.notifications.restockReminders") private var restockRemindersEnabled = true
    @AppStorage("clearlist.notifications.budgetThreshold") private var budgetThreshold = 90

    private let accentColor = Color(hex: "#2DD4BF")

    var body: some View {
        Form {
            if !notificationService.isAuthorized {
                Section {
                    VStack(spacing: 12) {
                        Image(systemName: "bell.badge")
                            .font(.system(size: 36))
                            .foregroundStyle(accentColor)
                        Text("Enable Notifications")
                            .font(.headline)
                        Text("Get reminders when you're near a store, when your budget is running low, or when it's time to restock.")
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                        Button("Allow Notifications") {
                            notificationService.requestAuthorization()
                        }
                        .buttonStyle(.borderedProminent)
                        .tint(accentColor)
                    }
                    .padding(.vertical, 8)
                }
            }

            Section {
                Toggle(isOn: $storeArrivalEnabled) {
                    Label {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Store Arrival")
                            Text("Notify when you arrive at a saved store")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "location.fill")
                            .foregroundStyle(accentColor)
                    }
                }
            } header: {
                Text("Location")
            }

            Section {
                Toggle(isOn: $budgetAlertsEnabled) {
                    Label {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Budget Warnings")
                            Text("Alert when spending approaches the budget limit")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(.orange)
                    }
                }

                if budgetAlertsEnabled {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Alert Threshold: \(budgetThreshold)%")
                            .font(.system(size: 14))
                        Slider(
                            value: Binding(
                                get: { Double(budgetThreshold) },
                                set: { budgetThreshold = Int($0) }
                            ),
                            in: 50...100,
                            step: 5
                        )
                        .tint(accentColor)
                    }
                }
            } header: {
                Text("Budget")
            }

            Section {
                Toggle(isOn: $restockRemindersEnabled) {
                    Label {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Restock Reminders")
                            Text("Suggest items you regularly buy that are overdue")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                    } icon: {
                        Image(systemName: "clock.arrow.circlepath")
                            .foregroundStyle(.blue)
                    }
                }
            } header: {
                Text("Smart Restock")
            } footer: {
                Text("Reminders are based on your purchase frequency patterns. ClearList needs at least 3 purchases of an item to detect a pattern.")
            }
        }
        .navigationTitle("Notifications")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }
}
