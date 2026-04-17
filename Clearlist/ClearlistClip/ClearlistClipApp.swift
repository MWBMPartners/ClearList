//
//  ClearlistClipApp.swift
//  ClearlistClip
//
//  App Clip entry point. Receives a URL via NSUserActivityTypeBrowsingWeb,
//  extracts the list `id` query parameter, and passes it to ClipRootView.
//
//  Setup checklist (one-time, in Xcode):
//  1. App Clip target created with bundle ID: com.mwbm.Clearlist.Clip
//  2. Associated Domains capability: appclips:<your-domain>
//  3. App Group capability: group.com.mwbm.Clearlist
//  4. UtilitiesAppGroup.swift + UtilitiesExtensions.swift added to this target
//  5. Server AASA file at https://<domain>/.well-known/apple-app-site-association
//  6. Replace App Store URL placeholder in ClipListView.swift with real App Store ID
//

import SwiftUI

@main
struct ClearlistClipApp: App {
    @State private var listID: String? = nil

    var body: some Scene {
        WindowGroup {
            ClipRootView(listID: $listID)
                .onContinueUserActivity(NSUserActivityTypeBrowsingWeb) { activity in
                    guard let url = activity.webpageURL,
                          let components = URLComponents(url: url, resolvingAgainstBaseURL: true),
                          let idItem = components.queryItems?.first(where: { $0.name == "id" })
                    else { return }
                    listID = idItem.value
                }
        }
    }
}
