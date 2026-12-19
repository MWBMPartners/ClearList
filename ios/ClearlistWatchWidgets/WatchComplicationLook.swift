//
//  WatchComplicationLook.swift
//  ClearlistWatchWidgets
//
//  What the complications share: the entry's style, the gauge, and the ring Ledger draws in place of one
//  (docs/widgets/DESIGN.md §3.3 "Watch complications", §8.3). Gauges are tinted the list's colour on full-colour faces,
//  white for Ledger, and `widgetAccentable` everywhere else so the face can tint them.
//

import SwiftUI
import WidgetKit

/// The count a complication shows for a list: ticked of all, and the left count (a waiting tick still counts as left).
struct WatchListCounts: Equatable {
    let ticked: Int
    let total: Int
    let left: Int

    init(_ list: WidgetListSnapshot) {
        ticked = list.checkedCount
        total = list.totalCount
        left = ListWidgetModel.left(list)
    }
}

/// A gauge from 0 to the total at the ticked count, with the left count as its label (S47).
struct WatchListGauge: View {
    let look: WatchLook
    let counts: WatchListCounts
    @Environment(\.widgetRenderingMode) private var renderingMode

    var body: some View {
        if look.style == .ledger {
            WatchComplicationRing(look: look, counts: counts).widgetAccentable()
        } else {
            Gauge(value: Double(counts.ticked), in: 0...Double(max(counts.total, 1))) {
                EmptyView()
            } currentValueLabel: {
                Text("\(counts.left)").font(look.countFont(18)).minimumScaleFactor(0.6)
            }
            .gaugeStyle(.accessoryCircularCapacity)
            .tint(renderingMode == .fullColor ? look.accent : .white)
            .widgetAccentable()
        }
    }
}

/// Ledger's 1.5 pt butt-capped ring (W4).
struct WatchComplicationRing: View {
    let look: WatchLook
    let counts: WatchListCounts

    var body: some View {
        ZStack {
            Circle().stroke(Color.white.opacity(0.25), lineWidth: 1.5)
            Circle().trim(from: 0, to: counts.total == 0 ? 0 : Double(counts.ticked) / Double(counts.total))
                .stroke(Color.white, style: StrokeStyle(lineWidth: 1.5, lineCap: .butt))
                .rotationEffect(.degrees(-90))
            Text("\(counts.left)").font(look.countFont(18)).minimumScaleFactor(0.6)
        }
        .padding(2)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(counts.left) left")
    }
}
