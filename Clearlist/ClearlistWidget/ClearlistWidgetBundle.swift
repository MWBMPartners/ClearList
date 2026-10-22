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
        AIQuestionsWidget()
        #if canImport(ActivityKit)
        ShoppingLiveActivity()
        #endif
    }
}
