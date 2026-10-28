//
//  ViewsComponentsListAlertsSection.swift
//  Clearlist
//
//  Settings ▸ Shared List Alerts: which batched shared-list alerts this
//  account gets (saved on the server, so every device follows them).
//

import SwiftUI
import UserNotifications

struct ListAlertsSection: View {
    @State private var prefs = ListAlertPrefs.default
    @State private var loaded = false
    @State private var loadFailed = false
    @State private var permission: UNAuthorizationStatus = .authorized
    @State private var saveFailed = false
    @Environment(\.openURL) private var openURL

    var body: some View {
        Section {
            if permission == .denied || permission == .notDetermined {
                Button {
                    if permission == .notDetermined {
                        Task {
                            await ListAlerts.shared.enable(prompting: true)
                            await loadPermission()
                        }
                    } else if let settings = URL(string: "app-settings:") {
                        openURL(settings)
                    }
                } label: {
                    Label(permission == .denied ? "Turn On Notifications in Settings" : "Turn On Notifications",
                          systemImage: "bell.slash")
                }
            }
            Group {
                Toggle("Items given to me", isOn: binding(\.itemsGiven))
                Toggle("Items others collect", isOn: binding(\.itemsCollected))
            }
            .disabled(!loaded)
            if loadFailed || saveFailed {
                Text(loadFailed ? "Alert settings aren't available right now." : "Couldn't save that. Check your connection and try again.")
                    .font(.app(.caption))
                    .foregroundStyle(.red)
            }
        } header: {
            Label("Shared List Alerts", systemImage: "bell.badge")
        } footer: {
            Text("Grouped, never one per item: \u{201C}James collected 5 items\u{201D} once they stop for a minute or so, or \u{201C}…Everything's done\u{201D} when the list is finished.")
        }
        .task {
            await loadPermission()
            do {
                prefs = try await SupabaseManager.shared.fetchListAlertPrefs()
                loaded = true
            } catch {
                loadFailed = true
            }
        }
    }

    private func loadPermission() async {
        permission = await UNUserNotificationCenter.current().notificationSettings().authorizationStatus
    }

    private func binding(_ keyPath: WritableKeyPath<ListAlertPrefs, Bool>) -> Binding<Bool> {
        Binding(get: { prefs[keyPath: keyPath] }, set: { value in
            let previous = prefs
            prefs[keyPath: keyPath] = value
            let wanted = prefs
            Task {
                do {
                    prefs = try await SupabaseManager.shared.setListAlertPrefs(wanted)
                    saveFailed = false
                } catch {
                    prefs = previous
                    saveFailed = true
                }
            }
        })
    }
}
