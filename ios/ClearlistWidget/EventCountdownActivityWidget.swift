//
//  EventCountdownActivityWidget.swift
//  ClearlistWidget
//
//  Live Activity for an event within 8 hours (ActivityKit's limit). A Live Activity can't flip
//  digits each second, so every presentation counts down with `Text(timerInterval:)`.
//  Lock screen: emoji, "Starts soon" caption, list name and the big timer.
//  Dynamic Island: compact (emoji / timer), expanded (name and timer), minimal (emoji).
//

#if canImport(ActivityKit)
import WidgetKit
import SwiftUI
import ActivityKit

struct EventCountdownLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: EventCountdownAttributes.self) { context in
            EventCountdownLockScreen(context: context)
                .activityBackgroundTint(Color.systemBackground)
                .activitySystemActionForegroundColor(.primary)
        } dynamicIsland: { context in
            // The island is always dark: lift dark list colours until they read on black.
            let accent = Color(hex: AccentContrast.readable(context.attributes.accentColorHex, on: "#000000"))
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Text(context.attributes.listEmoji).font(.system(size: 34)).padding(.leading, 4)
                        .accessibilityHidden(true)
                }
                DynamicIslandExpandedRegion(.center) {
                    Text(context.attributes.listName)
                        .font(.system(size: 16, weight: .bold))
                        .lineLimit(1)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    EventCountdownTimer(context: context, size: 20).foregroundStyle(accent).padding(.trailing, 4)
                }
            } compactLeading: {
                Text(context.attributes.listEmoji).font(.system(size: 16)).padding(.leading, 2)
                    .accessibilityHidden(true)
            } compactTrailing: {
                EventCountdownTimer(context: context, size: 13).foregroundStyle(accent)
                    .frame(maxWidth: 52, alignment: .trailing).padding(.trailing, 2)
            } minimal: {
                Text(context.attributes.listEmoji).font(.system(size: 14))
                    .accessibilityLabel("Countdown to \(context.attributes.listName)")
            }
        }
    }
}

private struct EventCountdownLockScreen: View {
    let context: ActivityViewContext<EventCountdownAttributes>
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        // The card is white or black: darken (or lift) the list colour until it reaches 3:1.
        let accent = Color(hex: AccentContrast.readable(context.attributes.accentColorHex,
                                                        on: colorScheme == .dark ? "#000000" : "#FFFFFF"))
        return lockScreen(accent)
    }

    private func lockScreen(_ accent: Color) -> some View {
        HStack(spacing: 16) {
            ZStack {
                Circle().fill(accent.opacity(0.18))
                Text(context.attributes.listEmoji).font(.system(size: 26))
            }
            .frame(width: 54, height: 54)
            .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text("Starts soon · \(context.attributes.listName)")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                EventCountdownTimer(context: context, size: 30).foregroundStyle(accent)
            }
            Spacer()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }
}

/// Counts down to the event with `Text(timerInterval:)`. The activity goes stale at the
/// event (the app sets `staleDate`), and a stale one reads "It's time!" instead of "0:00".
private struct EventCountdownTimer: View {
    let context: ActivityViewContext<EventCountdownAttributes>
    let size: CGFloat

    var body: some View {
        let date = context.state.eventDate
        Group {
            if context.isStale || date <= Date.now {
                Text("It's time!")
            } else {
                Text(timerInterval: Date.now...date, pauseTime: date, countsDown: true)
                    .monospacedDigit()
            }
        }
        .font(.system(size: size, weight: .bold, design: .rounded))
        .lineLimit(1)
        .minimumScaleFactor(0.7)
        .multilineTextAlignment(.leading)
    }
}
#endif
