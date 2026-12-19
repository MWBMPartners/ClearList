//
//  ShoppingActivityWidget.swift
//  ClearlistWidget
//
//  Live Activity for Shopping Mode (docs/widgets/DESIGN.md §6.1). Three modes: solo shopping, combined lists and
//  receipt scanning. The Lock Screen card, the Dynamic Island and the Watch's `.small` layout follow the app's style
//  (W31); their views are in ShoppingActivityViews.swift.
//
//  A remote count update (W27) carries only `{checkedCount, totalItems}`. For a solo activity the rows are then
//  filled in here from this device's App Group snapshot, never from the push.
//

#if canImport(ActivityKit)
import WidgetKit
import SwiftUI
import ActivityKit

private extension ActivityViewContext where Attributes == ShoppingActivityAttributes {
    /// The state to draw: a remote update's missing rows come from this device's own snapshot.
    var drawnState: ShoppingActivityAttributes.ContentState {
        state.fillingRemoteRows(attributes, snapshot: AppGroupService.readWidgetData())
    }
}

// MARK: - Lock Screen and Watch Smart Stack

private struct ShoppingLockScreenView: View {
    let context: ActivityViewContext<ShoppingActivityAttributes>
    @Environment(\.activityFamily) private var family

    var body: some View {
        let hex = context.attributes.accentColorHex
        if family == .small {
            ShoppingSmallView(attributes: context.attributes, state: context.drawnState, look: .island(listHex: hex))
        } else {
            ShoppingCardView(attributes: context.attributes, state: context.drawnState, look: .activity(listHex: hex))
        }
    }
}

// MARK: - Live Activity Widget

struct ShoppingLiveActivity: Widget {

    var body: some WidgetConfiguration {
        ActivityConfiguration(for: ShoppingActivityAttributes.self) { context in
            let look = WidgetLook.activity(listHex: context.attributes.accentColorHex)
            ShoppingLockScreenView(context: context)
                .activityBackgroundTint(look.activityTint)
                .activitySystemActionForegroundColor(look.text)
        } dynamicIsland: { context in
            let look = WidgetLook.island(listHex: context.attributes.accentColorHex)
            let attributes = context.attributes
            let state = context.drawnState
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) { ShoppingIsland.expandedLeading(attributes, state, look: look) }
                DynamicIslandExpandedRegion(.trailing) { ShoppingIsland.expandedTrailing(attributes, state, look: look) }
                DynamicIslandExpandedRegion(.center) { ShoppingIsland.expandedCenter(attributes, state, look: look) }
                DynamicIslandExpandedRegion(.bottom) { ShoppingIsland.expandedBottom(attributes, state, look: look) }
            } compactLeading: {
                ShoppingIsland.compactLeading(attributes, look: look)
            } compactTrailing: {
                ShoppingIsland.compactTrailing(attributes, state, look: look)
            } minimal: {
                ShoppingIsland.minimal(attributes, state, look: look)
            }
        }
        .supplementalActivityFamilies([.small])
    }
}

// MARK: - Previews

/// The Lock Screen card in the five styles, on each style's own container.
private struct ShoppingStylePreviews: View {
    let state: ShoppingActivityAttributes.ContentState

    var body: some View {
        VStack(spacing: 8) {
            ForEach(AppStyle.allCases) { style in
                let look = WidgetLook.activity(listHex: "#34C759", appStyleRaw: style.rawValue)
                ShoppingCardView(attributes: .preview, state: state, look: look)
                    .background(look.activityTint, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            }
        }
        .padding(8)
    }
}

/// The island's presentations on black, in the five styles.
private struct IslandStylePreviews: View {
    let state: ShoppingActivityAttributes.ContentState

    var body: some View {
        VStack(spacing: 10) {
            ForEach(AppStyle.allCases) { style in
                IslandSample(attributes: .preview, state: state,
                             look: .island(listHex: "#34C759", appStyleRaw: style.rawValue))
            }
        }
        .padding(8)
    }
}

#Preview("Card, five styles") { ShoppingStylePreviews(state: .nextUp) }
#Preview("Island, five styles") { IslandStylePreviews(state: .nextUp) }

#Preview("Lock Screen", as: .content, using: ShoppingActivityAttributes.preview) {
    ShoppingLiveActivity()
} contentStates: {
    ShoppingActivityAttributes.ContentState.nextUp
    ShoppingActivityAttributes.ContentState.allCollected
}

#Preview("Compact", as: .dynamicIsland(.compact), using: ShoppingActivityAttributes.preview) {
    ShoppingLiveActivity()
} contentStates: {
    ShoppingActivityAttributes.ContentState.nextUp
    ShoppingActivityAttributes.ContentState.allCollected
}

#Preview("Expanded", as: .dynamicIsland(.expanded), using: ShoppingActivityAttributes.preview) {
    ShoppingLiveActivity()
} contentStates: {
    ShoppingActivityAttributes.ContentState.nextUp
    ShoppingActivityAttributes.ContentState.allCollected
}

#Preview("Minimal", as: .dynamicIsland(.minimal), using: ShoppingActivityAttributes.preview) {
    ShoppingLiveActivity()
} contentStates: {
    ShoppingActivityAttributes.ContentState.nextUp
}
#endif
