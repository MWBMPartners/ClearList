//
//  WatchRootView.swift
//  ClearlistWatch
//
//  What the Watch opens to: Home, or Sign in with Apple on a standalone Watch with no session (docs/widgets/DESIGN.md
//  §8.1, §8.6). While standalone mode is off the mode is always `.paired`, and this is Home.
//

import SwiftUI

struct WatchRootView: View {
    @EnvironmentObject var standalone: WatchStandaloneController

    var body: some View {
        if standalone.isStandalone && !standalone.isSignedIn {
            WatchSignInView()
        } else {
            WatchHomeView()
        }
    }
}
