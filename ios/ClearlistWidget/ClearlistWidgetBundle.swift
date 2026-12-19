//
//  ClearlistWidgetBundle.swift
//  ClearlistWidget
//

import WidgetKit
import SwiftUI

@main
struct ClearlistWidgetBundle: WidgetBundle {
    var body: some Widget {
        ClearlistWidget()
        TripNowNextWidget()
        TodayWidget()
        #if canImport(ActivityKit)
        ShoppingLiveActivity()
        EventCountdownLiveActivity()
        TripNowNextLiveActivity()
        #endif
    }
}
