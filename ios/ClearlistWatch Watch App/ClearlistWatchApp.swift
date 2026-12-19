//
//  ClearlistWatchApp.swift
//  ClearlistWatch
//
//  Apple Watch companion app for Clearlist.
//  Shows synced lists and enables quick item check-off.
//  Holds the mode (docs/widgets/DESIGN.md W36): paired through the iPhone, or standalone with its own sign-in. Standalone
//  is built but off (§13), so the mode is `.paired` unless `CLEARLIST_WATCH_STANDALONE` is set.
//

import SwiftUI

@main
struct ClearlistWatchApp: App {
    @StateObject private var connectivity = WatchConnectivityManager.shared
    @StateObject private var standalone = WatchStandaloneController.shared
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            WatchRootView()
                .environmentObject(connectivity)
                .environmentObject(standalone)
                .onChange(of: connectivity.isReadyForChanges) { _, _ in standalone.resolveMode() }
        }
        .onChange(of: scenePhase) { _, phase in
            guard phase == .active else { return }
            standalone.resolveMode()
            Task { await standalone.syncNow() }
        }
        .backgroundTask(.appRefresh(WatchStandaloneController.refreshTaskID)) {
            await standalone.backgroundPull()
        }
    }
}
