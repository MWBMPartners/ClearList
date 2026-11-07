//
//  EventCountdownActivityWidget.swift
//  ClearlistWidget
//
//  Live Activity for the final hour before a list's event. A Live Activity can't flip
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
            lockScreen(context)
                .activityBackgroundTint(Color.systemBackground)
                .activitySystemActionForegroundColor(.primary)
        } dynamicIsland: { context in
            let accent = Color(hex: context.attributes.accentColorHex)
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
                    timer(context, size: 20).foregroundStyle(accent).padding(.trailing, 4)
                }
            } compactLeading: {
                Text(context.attributes.listEmoji).font(.system(size: 16)).padding(.leading, 2)
                    .accessibilityHidden(true)
            } compactTrailing: {
                timer(context, size: 13).foregroundStyle(accent).frame(maxWidth: 52).padding(.trailing, 2)
            } minimal: {
                Text(context.attributes.listEmoji).font(.system(size: 14))
                    .accessibilityLabel("Countdown to \(context.attributes.listName)")
            }
        }
    }

    private func lockScreen(_ context: ActivityViewContext<EventCountdownAttributes>) -> some View {
        let accent = Color(hex: context.attributes.accentColorHex)
        return HStack(spacing: 16) {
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
                timer(context, size: 30).foregroundStyle(accent)
            }
            Spacer()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }

    /// Counts down to the event, then holds "0:00" until the activity ends.
    private func timer(_ context: ActivityViewContext<EventCountdownAttributes>, size: CGFloat) -> some View {
        let date = context.state.eventDate
        return Text(timerInterval: Date.now...max(date, Date.now), pauseTime: date, countsDown: true)
            .font(.system(size: size, weight: .bold, design: .rounded))
            .monospacedDigit()
            .lineLimit(1)
            .minimumScaleFactor(0.7)
            .multilineTextAlignment(.leading)
    }
}
#endif
