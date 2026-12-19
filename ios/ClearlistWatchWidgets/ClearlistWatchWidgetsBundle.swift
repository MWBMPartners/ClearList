//
//  ClearlistWatchWidgetsBundle.swift
//  ClearlistWatchWidgets
//
//  ClearList's Apple Watch complications and Smart Stack cards (docs/widgets/DESIGN.md §8.3, W34): the list, and the
//  next stop of a trip. They read the snapshot the Watch app writes to its own App Group container.
//

import SwiftUI
import WidgetKit

@main
struct ClearlistWatchWidgetsBundle: WidgetBundle {
    var body: some Widget {
        WatchListComplication()
        WatchNextStopComplication()
    }
}
