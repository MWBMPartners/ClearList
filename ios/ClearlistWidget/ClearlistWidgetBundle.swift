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
        ChoresWidget()
        GroupWidget()
        InboxWidget()
        AddToListControl()
        StartShoppingControl()
        ScanReceiptControl()
        #if canImport(ActivityKit)
        ShoppingLiveActivity()
        EventCountdownLiveActivity()
        TripNowNextLiveActivity()
        CookingLiveActivity()
        #endif
    }
}
