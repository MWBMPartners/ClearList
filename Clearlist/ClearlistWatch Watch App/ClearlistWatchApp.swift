//
//  ClearlistWatchApp.swift
//  ClearlistWatch
//
//  Apple Watch companion app for Clearlist.
//  Shows synced lists and enables quick item check-off.
//

import SwiftUI

@main
struct ClearlistWatchApp: App {
    @StateObject private var connectivity = WatchConnectivityManager.shared

    var body: some Scene {
        WindowGroup {
            WatchHomeView()
                .environmentObject(connectivity)
        }
    }
}
