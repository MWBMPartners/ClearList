//
//  EventCountdownActivityWidget.swift
//  ClearlistWidget
//
//  Live Activity for an event within 8 hours (ActivityKit's limit). A Live Activity can't flip
//  digits each second, so every presentation counts down with `Text(timerInterval:)`.
//  Lock screen: emoji, "Starts soon" caption, list name and the big timer.
//  Dynamic Island: compact (emoji / timer), expanded (name and timer), minimal (emoji).
//  Both follow the app's style (W31; docs/widgets/DESIGN.md §6.3): the card takes the style's container, text and
//  fonts, the timer's count face is the style's, and the island takes W31's accent.
//  Copy marked OWNER REVIEW: "Starts soon", "It's time!". None of it is a promise.
//

#if canImport(ActivityKit)
import WidgetKit
import SwiftUI
import ActivityKit

struct EventCountdownLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: EventCountdownAttributes.self) { context in
            let look = WidgetLook.activity(listHex: context.attributes.accentColorHex)
            EventCountdownCardView(attributes: context.attributes, state: context.state, look: look,
                                   isStale: context.isStale)
                .activityBackgroundTint(look.activityTint)
                .activitySystemActionForegroundColor(look.text)
        } dynamicIsland: { context in
            let look = WidgetLook.island(listHex: context.attributes.accentColorHex)
            let accent = look.islandAccent
            let timer = { (size: CGFloat) in
                EventCountdownTimer(eventDate: context.state.eventDate, isStale: context.isStale, font: look.countFont(size))
            }
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Text(context.attributes.listEmoji).font(.system(size: 34)).padding(.leading, 4)
                        .accessibilityHidden(true)
                }
                DynamicIslandExpandedRegion(.center) {
                    Text(context.attributes.listName)
                        .font(look.font(16, weight: .bold))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    timer(20).foregroundStyle(accent).padding(.trailing, 4)
                }
            } compactLeading: {
                Text(context.attributes.listEmoji).font(.system(size: 16)).padding(.leading, 2)
                    .accessibilityHidden(true)
            } compactTrailing: {
                timer(13).foregroundStyle(accent)
                    .frame(maxWidth: 52, alignment: .trailing).padding(.trailing, 2)
            } minimal: {
                Text(context.attributes.listEmoji).font(.system(size: 14))
                    .accessibilityLabel("Countdown to \(context.attributes.listName)")
            }
        }
    }
}

/// The Lock Screen card: emoji circle, "Starts soon · list name" and the big timer, in the style's look.
struct EventCountdownCardView: View {
    let attributes: EventCountdownAttributes
    let state: EventCountdownAttributes.ContentState
    let look: WidgetLook
    var isStale = false

    var body: some View {
        HStack(spacing: 16) {
            ZStack {
                Circle().fill(look.accentText.opacity(0.18))
                Text(attributes.listEmoji).font(.system(size: 26))
            }
            .frame(width: 54, height: 54)
            .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text("Starts soon · \(attributes.listName)")
                    .font(look.font(12, weight: .medium))
                    .foregroundStyle(look.secondaryText)
                    .lineLimit(1)
                EventCountdownTimer(eventDate: state.eventDate, isStale: isStale, font: look.countFont(30))
                    .foregroundStyle(look.accentText)
            }
            Spacer(minLength: 0)
        }
        .foregroundStyle(look.text)
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
    }
}

/// Counts down to the event with `Text(timerInterval:)`. The activity goes stale at the
/// event (the app sets `staleDate`), and a stale one reads "It's time!" instead of "0:00".
struct EventCountdownTimer: View {
    let eventDate: Date
    let isStale: Bool
    let font: Font

    var body: some View {
        // One reading of the clock, so the range checked is the range drawn (a later `now` past `date` would trap).
        let now = Date.now
        Group {
            if isStale || eventDate <= now {
                Text("It's time!")
            } else {
                Text(timerInterval: now...eventDate, pauseTime: eventDate, countsDown: true)
                    .monospacedDigit()
            }
        }
        .font(font)
        .lineLimit(1)
        .minimumScaleFactor(0.7)
        .multilineTextAlignment(.leading)
    }
}

// MARK: - Previews

extension EventCountdownAttributes {
    static let preview = EventCountdownAttributes(listID: "e", listName: "Flight to Lisbon", listEmoji: "✈️",
                                                  accentColorHex: "#007AFF")
}

extension EventCountdownAttributes.ContentState {
    static var sample: Self { Self(eventDate: Date.now.addingTimeInterval(2_700)) }
}

private struct EventStylePreviews: View {
    var body: some View {
        VStack(spacing: 8) {
            ForEach(AppStyle.allCases) { style in
                let look = WidgetLook.activity(listHex: "#007AFF", appStyleRaw: style.rawValue)
                EventCountdownCardView(attributes: .preview, state: .sample, look: look)
                    .background(look.activityTint, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            }
        }
        .padding(8)
    }
}

#Preview("Event card, five styles") { EventStylePreviews() }

#Preview("Lock Screen", as: .content, using: EventCountdownAttributes.preview) {
    EventCountdownLiveActivity()
} contentStates: {
    EventCountdownAttributes.ContentState.sample
}

#Preview("Expanded", as: .dynamicIsland(.expanded), using: EventCountdownAttributes.preview) {
    EventCountdownLiveActivity()
} contentStates: {
    EventCountdownAttributes.ContentState.sample
}

#Preview("Compact", as: .dynamicIsland(.compact), using: EventCountdownAttributes.preview) {
    EventCountdownLiveActivity()
} contentStates: {
    EventCountdownAttributes.ContentState.sample
}

#Preview("Minimal", as: .dynamicIsland(.minimal), using: EventCountdownAttributes.preview) {
    EventCountdownLiveActivity()
} contentStates: {
    EventCountdownAttributes.ContentState.sample
}
#endif
