//
//  UtilitiesShellTab.swift
//  Clearlist
//
//  The app's tabs and the ClearList V2 switch (docs/clearlist-v2/ARCHITECTURE.md A1, A2). V1 shows Lists and Analytics;
//  V2 shows Home, Lists and Groups, and opens Analytics as Insights. Android: `ShellTab` in `ShellRoutes.kt`.
//

import Foundation

/// A primary tab. `lists` is `HomeView`, whose name is older than V2's Home (`DashboardView`).
nonisolated enum ShellTab: Int, CaseIterable, Identifiable, Sendable {
    case lists = 0, analytics = 1, home = 2, groups = 3

    var id: Int { rawValue }

    static let v1: [ShellTab] = [.lists, .analytics]
    static let v2: [ShellTab] = [.home, .lists, .groups]

    static func shown(v2 isV2: Bool) -> [ShellTab] { isV2 ? v2 : v1 }

    var title: String {
        switch self {
        case .lists: "Lists"
        case .analytics: "Analytics"
        case .home: "Home"
        case .groups: "Groups"
        }
    }

    /// The icon in the styles' own bars and rail.
    var icon: String {
        switch self {
        case .lists: "list.bullet"
        case .analytics: "chart.bar"
        case .home: "house"
        case .groups: "person.2"
        }
    }

    /// The icon in the system tab bar (Native).
    var systemBarIcon: String {
        switch self {
        case .lists: "list.bullet"
        case .analytics: "chart.bar.fill"
        case .home: "house.fill"
        case .groups: "person.2.fill"
        }
    }
}

/// The screen V2 opens on (BRIEF §2.1). Lists until the person chooses Home.
nonisolated enum StartScreen: String, Codable, CaseIterable, Identifiable, Sendable {
    case lists, home

    static let key = "clearlist.v2.startScreen"
    var id: String { rawValue }
    var tab: ShellTab { self == .home ? .home : .lists }
    var title: String { self == .home ? "Home" : "Lists" }

    static func stored(in defaults: UserDefaults = .standard) -> StartScreen {
        defaults.string(forKey: key).flatMap(StartScreen.init(rawValue:)) ?? .lists
    }
}

/// The V2 switches: on this device, off by default. Anything that costs money or needs permission also has a server gate.
nonisolated enum V2Flags {
    static let shellKey = "clearlist.v2.shell"

    /// Whether this build offers V2 at all. Release builds don't until the owner approves it, whatever is stored.
    static var isOffered: Bool {
        #if DEBUG
        true
        #else
        false
        #endif
    }

    static func shell(in defaults: UserDefaults = .standard) -> Bool {
        isShellOn(stored: defaults.bool(forKey: shellKey))
    }

    static func isShellOn(stored: Bool, offered: Bool = isOffered) -> Bool { offered && stored }
}

/// Whether a search of Lists is looking for Insights (V2, where it isn't a tab).
nonisolated enum InsightsSearch {
    private static let words = ["insights", "analytics", "spending", "budget", "receipts", "prices"]

    static func matches(_ query: String) -> Bool {
        let query = query.trimmingCharacters(in: .whitespaces).lowercased()
        return query.count >= 3 && words.contains { $0.hasPrefix(query) }
    }
}

/// Where a request for a tab lands.
nonisolated enum ShellRouting {
    struct Landing: Equatable {
        var tab: ShellTab
        /// V2 has no Analytics tab: the request opens Insights over the current tab.
        var opensInsights = false
    }

    static func landing(for wanted: ShellTab, current: ShellTab, v2: Bool) -> Landing {
        if ShellTab.shown(v2: v2).contains(wanted) { return Landing(tab: wanted) }
        if wanted == .analytics { return Landing(tab: current, opensInsights: true) }
        // V1 asked for a V2 tab (the switch was just turned off).
        return Landing(tab: .lists)
    }

    /// The tab at launch. A waiting request (a widget, a notification, a link) is handled by the Lists tab, so it wins
    /// over the start screen.
    static func initial(v2: Bool, start: StartScreen, hasOpenRequest: Bool) -> ShellTab {
        v2 && !hasOpenRequest ? start.tab : .lists
    }
}
