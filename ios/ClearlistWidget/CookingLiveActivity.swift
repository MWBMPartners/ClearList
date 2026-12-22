//
//  CookingLiveActivity.swift
//  ClearlistWidget
//
//  The cooking Live Activity (ClearList V2 G9): the step in hand and its timer, with Pause or Resume and Done. The step's
//  words are marked private, so a locked iPhone that hides private content shows only the step's number and the timer.
//  Words are OWNER REVIEW.
//

#if canImport(ActivityKit)
import WidgetKit
import SwiftUI
import ActivityKit
import AppIntents

struct CookingLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: CookingActivityAttributes.self) { context in
            let look = WidgetLook.activity(listHex: "#34C759")
            CookingCardView(glance: context.state.glance, isStale: context.isStale, look: look)
                .activityBackgroundTint(look.activityTint)
                .activitySystemActionForegroundColor(look.text)
        } dynamicIsland: { context in
            let look = WidgetLook.island(listHex: "#34C759")
            let glance = context.state.glance
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Text(glance.position).font(look.font(13)).foregroundStyle(.white.opacity(0.7)).padding(.leading, 4)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    CookingTimer(glance: glance, isStale: context.isStale, font: look.countFont(20))
                        .foregroundStyle(look.islandAccent).padding(.trailing, 4)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(glance.text).font(look.font(15, weight: .semibold)).foregroundStyle(.white)
                            .lineLimit(2).privacySensitive()
                        CookingButtons(glance: glance, color: look.islandAccent, look: look)
                    }
                }
            } compactLeading: {
                Image(systemName: "frying.pan").foregroundStyle(look.islandAccent).accessibilityLabel(glance.position)
            } compactTrailing: {
                CookingTimer(glance: glance, isStale: context.isStale, font: look.countFont(13))
                    .foregroundStyle(look.islandAccent).frame(maxWidth: 52)
            } minimal: {
                Image(systemName: "frying.pan").foregroundStyle(look.islandAccent).accessibilityLabel("Cooking")
            }
        }
        .supplementalActivityFamilies([.small])
    }
}

struct CookingCardView: View {
    let glance: CookingGlance
    var isStale = false
    let look: WidgetLook

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                Text(glance.position).font(look.font(12, weight: .medium)).foregroundStyle(look.secondaryText)
                Spacer(minLength: 8)
                CookingTimer(glance: glance, isStale: isStale, font: look.countFont(24)).foregroundStyle(look.accentText)
            }
            Text(glance.text).font(look.font(15, weight: .semibold)).lineLimit(3).privacySensitive()
            Text(isStale && glance.status == .running ? "Time's up. Check the food." : glance.statusText(at: .now))
                .font(look.font(12)).foregroundStyle(look.secondaryText)
            CookingButtons(glance: glance, color: look.accentText, look: look)
        }
        .foregroundStyle(look.text)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }
}

/// The countdown while running, the time left while paused, nothing for a step without a timer.
private struct CookingTimer: View {
    let glance: CookingGlance
    let isStale: Bool
    let font: Font

    var body: some View {
        // One reading of the clock, so the range checked is the range drawn.
        let now = Date.now
        Group {
            if glance.status == .running, !isStale, let end = glance.endsAt, end > now {
                Text(timerInterval: now...end, pauseTime: end, countsDown: true)
            } else if glance.status == .running {
                Text(CookingGlance.clock(0))
            } else if let remaining = glance.remaining {
                Text(CookingGlance.clock(remaining))
            }
        }
        .font(font)
        .monospacedDigit()
        .multilineTextAlignment(.trailing)
        .lineLimit(1)
    }
}

private struct CookingButtons: View {
    let glance: CookingGlance
    let color: Color
    let look: WidgetLook

    var body: some View {
        if glance.canTap, glance.status != .waiting {
            HStack(spacing: 8) {
                if glance.status == .running { button("Pause", "pause") }
                if glance.status == .paused { button("Resume", "resume") }
                button("Done", "done")
            }
        }
    }

    private func button(_ title: String, _ action: String) -> some View {
        Button(intent: CookControlIntent(action: action, stepID: glance.stepID)) {
            Text(title)
                .font(look.font(13, weight: .semibold))
                .foregroundStyle(color)
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
                .background(look.style == .ledger ? Color.clear : color.opacity(0.15),
                            in: RoundedRectangle(cornerRadius: min(look.buttonRadius, 16), style: .continuous))
                .overlay {
                    if look.style == .ledger { Rectangle().stroke(color, lineWidth: 1) }
                }
        }
        .buttonStyle(.plain)
    }
}
#endif
