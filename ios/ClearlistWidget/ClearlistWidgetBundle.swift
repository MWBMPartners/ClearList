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
        #if canImport(ActivityKit)
        ShoppingLiveActivity()
        EventCountdownLiveActivity()
        #endif
    }
}
