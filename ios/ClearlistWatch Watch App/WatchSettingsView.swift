//
//  WatchSettingsView.swift
//  ClearlistWatch
//
//  "Settings" at the foot of Home on a standalone Watch (docs/widgets/DESIGN.md §8.6): Join with a Code, and Sign Out.
//

import SwiftUI

struct WatchSettingsView: View {
    @EnvironmentObject var standalone: WatchStandaloneController
    @State private var confirmingSignOut = false

    var body: some View {
        List {
            NavigationLink("Join with a Code") { WatchJoinView() }
            Button("Sign Out", role: .destructive) { confirmingSignOut = true }
                .accessibilityIdentifier("watch-sign-out")
        }
        .navigationTitle(WatchCopy.settings)
        .confirmationDialog("Sign out of ClearList on this watch?", isPresented: $confirmingSignOut) {
            Button("Sign Out", role: .destructive) { standalone.signOut() }
        }
    }
}
