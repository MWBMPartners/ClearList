//
//  TripNowNextLiveActivity.swift
//  ClearlistWidget
//
//  The "Now and next" Live Activity (holiday plan M9a §2.3): the next plan on a trip, its travel and when to
//  leave. The app starts it while the next plan is within 8 hours and moves it at each run; the phase is worked out
//  here at render time from `Date.now` (NowNextPhase, UtilitiesAppGroup.swift), and the activity goes stale at
//  leave-by, then at the start. Every countdown is `Text(timerInterval:)`.
//  Lock screen: emoji circle, the big line, the caption and the journey. Dynamic Island: compact, expanded, minimal.
//  A tap opens the plan's day (`clearlist://list?id=…&stop=…&day=…`).
//

#if canImport(ActivityKit)
import WidgetKit
import SwiftUI
import ActivityKit

struct TripNowNextLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: TripNowNextAttributes.self) { context in
            TripNowNextLockScreen(context: context)
                .activityBackgroundTint(Color.systemBackground)
                .activitySystemActionForegroundColor(.primary)
                .widgetURL(TripNowNextLink.url(context))
        } dynamicIsland: { context in
            // The island is always dark: lift dark trip colours until they read on black.
            let accent = Color(hex: AccentContrast.readable(context.attributes.accentColorHex, on: "#000000"))
            let state = context.state
            let phase = NowNextPhase(state: state, now: .now)
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Text(context.attributes.tripEmoji).font(.system(size: 34)).padding(.leading, 4)
                        .accessibilityHidden(true)
                }
                DynamicIslandExpandedRegion(.center) {
                    Text(state.planName)
                        .font(.system(size: 16, weight: .bold))
                        .lineLimit(1)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    NowNextBigLine(phase: phase, isStale: context.isStale, size: 20)
                        .foregroundStyle(accent).padding(.trailing, 4)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    Text([state.startText, state.journey].compactMap { $0 }.joined(separator: " · "))
                        .font(.system(size: 13)).foregroundStyle(.secondary).lineLimit(1)
                }
            } compactLeading: {
                if let symbol = state.modeSymbol {
                    Image(systemName: symbol).font(.system(size: 14, weight: .semibold)).foregroundStyle(accent)
                        .padding(.leading, 2).accessibilityHidden(true)
                } else {
                    Text(context.attributes.tripEmoji).font(.system(size: 16)).padding(.leading, 2)
                        .accessibilityHidden(true)
                }
            } compactTrailing: {
                // One reading of the clock, so the range checked is the range drawn (a later `now` past `to` would trap).
                let now = Date.now
                Group {
                    if !context.isStale, let to = state.leaveBy.flatMap({ $0 > now ? $0 : nil }) ?? (state.start > now ? state.start : nil) {
                        Text(timerInterval: now...to, pauseTime: to, countsDown: true).monospacedDigit()
                    } else {
                        Text(state.startText)
                    }
                }
                .font(.system(size: 13, weight: .semibold, design: .rounded))
                .foregroundStyle(accent)
                .lineLimit(1)
                .frame(maxWidth: 52, alignment: .trailing).padding(.trailing, 2)
            } minimal: {
                Text(context.attributes.tripEmoji).font(.system(size: 14))
                    .accessibilityLabel("Next plan: \(state.planName)")
            }
            .widgetURL(TripNowNextLink.url(context))
        }
    }
}

/// The day link of the activity's plan.
private enum TripNowNextLink {
    static func url(_ context: ActivityViewContext<TripNowNextAttributes>) -> URL? {
        var components = URLComponents()
        components.scheme = "clearlist"
        components.host = "list"
        components.queryItems = [URLQueryItem(name: "id", value: context.attributes.tripID),
                                 URLQueryItem(name: "stop", value: context.state.stopID),
                                 URLQueryItem(name: "day", value: context.state.day)]
        return components.url
    }
}

private struct TripNowNextLockScreen: View {
    let context: ActivityViewContext<TripNowNextAttributes>
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        // The card is white or black: darken (or lift) the trip colour until it reaches 3:1.
        let accent = Color(hex: AccentContrast.readable(context.attributes.accentColorHex,
                                                        on: colorScheme == .dark ? "#000000" : "#FFFFFF"))
        let state = context.state
        let phase = NowNextPhase(state: state, now: .now)
        return HStack(spacing: 16) {
            ZStack {
                Circle().fill(accent.opacity(0.18))
                Text(context.attributes.tripEmoji).font(.system(size: 26))
            }
            .frame(width: 54, height: 54)
            .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                NowNextBigLine(phase: phase, isStale: context.isStale, size: 30).foregroundStyle(accent)
                Text(state.caption)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                if let journey = state.journey, phase.hasJourney {
                    HStack(spacing: 4) {
                        if let symbol = state.modeSymbol { Image(systemName: symbol).accessibilityHidden(true) }
                        Text(journey)
                    }
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                }
            }
            Spacer()
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .accessibilityElement(children: .combine)
    }
}

private extension NowNextPhase {
    /// The journey line belongs to the two travel phases; "Starts in" and "Starting now" have none.
    var hasJourney: Bool {
        switch self {
        case .leaveIn, .timeToLeave: true
        case .startsIn, .startingNow: false
        }
    }
}

/// The big line for a phase: "Leave in 12:00", "Time to leave", "Starts in 12:00" or "Starting now". A stale activity
/// (the system's clock reached its stale date) is read as the phase that follows, whatever the app last wrote.
private struct NowNextBigLine: View {
    let phase: NowNextPhase
    let isStale: Bool
    let size: CGFloat

    var body: some View {
        // One reading of the clock, so the range checked is the range drawn (a later `now` past `to` would trap).
        let now = Date.now
        Group {
            if let to = phase.countdownTo, to > now, !isStale {
                Text("\(phase.words)\(Text(timerInterval: now...to, pauseTime: to, countsDown: true).monospacedDigit())")
            } else {
                Text(fallback.words)
            }
        }
        .font(.system(size: size, weight: .bold, design: .rounded))
        .lineLimit(1)
        .minimumScaleFactor(0.7)
        .multilineTextAlignment(.leading)
    }

    /// A timer that has run out reads as the next words: leave-by passed means "Time to leave" (travel) and a
    /// start that has passed means "Starting now".
    private var fallback: NowNextPhase {
        switch phase {
        case .leaveIn(let date): .timeToLeave(date)
        case .startsIn: .startingNow
        case .timeToLeave, .startingNow: phase
        }
    }
}
#endif
