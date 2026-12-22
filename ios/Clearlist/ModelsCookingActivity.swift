//
//  ModelsCookingActivity.swift
//  Clearlist
//
//  ActivityAttributes for the cooking Live Activity (ClearList V2 G9).
//  This file is included in both the main app and ClearlistWidget targets.
//

#if canImport(ActivityKit) && os(iOS)
import ActivityKit
import Foundation

nonisolated struct CookingActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var glance: CookingGlance
    }
}
#endif
