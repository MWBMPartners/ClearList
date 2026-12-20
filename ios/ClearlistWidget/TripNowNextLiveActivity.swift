//
//  TripNowNextLiveActivity.swift
//  ClearlistWidget
//
//  The "Now and next" Live Activity (holiday plan M9a §2.3; docs/widgets/DESIGN.md §6.2): the next plan on a trip, its
//  travel and when to leave. The app starts it while the next plan is within 8 hours and moves it at each run; the
//  phase is worked out here at render time from `Date.now` (NowNextPhase, UtilitiesAppGroup.swift), and the activity
//  goes stale at leave-by, then at the start. Every countdown is `Text(timerInterval:)` or `Text(_, style: .relative)`.
//  Lock Screen: emoji circle; "Next: plan 11:00 · leave in 14 min", the big countdown line and the journey; a
//  "Directions" capsule when the plan has a place. Dynamic Island: compact, expanded (with Directions), minimal.
//  Both follow the app's style (W31); the Watch's Smart Stack draws a `.small` layout (§6.4).
//  A tap opens the plan's day (`clearlist://list?id=…&stop=…&day=…`); Directions opens `clearlist://directions?…` (W21).
//
//  Copy marked OWNER REVIEW: "Next:", "leave in", "starts in", "Directions". None of it is a promise.
//

#if canImport(ActivityKit)
import WidgetKit
import SwiftUI
import ActivityKit

struct TripNowNextLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: TripNowNextAttributes.self) { context in
            let look = WidgetLook.activity(listHex: context.attributes.accentColorHex)
            TripNowNextLockScreen(context: context)
                .activityBackgroundTint(look.activityTint)
                .activitySystemActionForegroundColor(look.text)
                .widgetURL(TripNowNextLink.url(context))
        } dynamicIsland: { context in
            let look = WidgetLook.island(listHex: context.attributes.accentColorHex)
            let accent = look.islandAccent
            let state = context.state
            let phase = NowNextPhase(state: state, now: .now)
            return DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    Text(context.attributes.tripEmoji).font(.system(size: 34)).padding(.leading, 4)
                        .accessibilityHidden(true)
                }
                DynamicIslandExpandedRegion(.center) {
                    Text(state.planName)
                        .font(look.font(16, weight: .bold))
                        .foregroundStyle(.white)
                        .lineLimit(1)
                }
                DynamicIslandExpandedRegion(.trailing) {
                    NowNextBigLine(phase: phase, isStale: context.isStale, font: look.countFont(20))
                        .foregroundStyle(accent).padding(.trailing, 4)
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack(spacing: 8) {
                        Text([state.startText, state.journey].compactMap { $0 }.joined(separator: " · "))
                            .font(look.font(13)).foregroundStyle(.white.opacity(0.7)).lineLimit(1)
                        Spacer(minLength: 0)
                        DirectionsLink(link: state.directionsLink, look: look, onBlack: true)
                    }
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
                .font(look.countFont(13))
                .foregroundStyle(accent)
                .lineLimit(1)
                .frame(maxWidth: 52, alignment: .trailing).padding(.trailing, 2)
            } minimal: {
                Text(context.attributes.tripEmoji).font(.system(size: 14))
                    .accessibilityLabel("Next plan: \(state.planName)")
            }
            .widgetURL(TripNowNextLink.url(context))
        }
        .supplementalActivityFamilies([.small])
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
    @Environment(\.activityFamily) private var family

    var body: some View {
        let hex = context.attributes.accentColorHex
        if family == .small {
            TripSmallView(state: context.state, isStale: context.isStale, look: .island(listHex: hex))
        } else {
            TripCardView(attributes: context.attributes, state: context.state, look: .activity(listHex: hex),
                         isStale: context.isStale)
        }
    }
}

// MARK: - Lock Screen card

/// The card (§6.2): line 1 "Next: plan 11:00 · leave in 14 min", line 2 the big countdown, line 3 the journey, and a
/// "Directions" capsule when there is one.
struct TripCardView: View {
    let attributes: TripNowNextAttributes
    let state: TripNowNextAttributes.ContentState
    let look: WidgetLook
    var isStale = false
    var now: Date = .now

    var body: some View {
        let phase = NowNextPhase(state: state, now: now)
        return HStack(spacing: 16) {
            ZStack {
                Circle().fill(look.accentText.opacity(0.18))
                Text(attributes.tripEmoji).font(.system(size: 26))
            }
            .frame(width: 54, height: 54)
            .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                lineOne(phase)
                    .font(look.font(12, weight: .medium))
                    .foregroundStyle(look.secondaryText)
                    .lineLimit(1)
                NowNextBigLine(phase: phase, isStale: isStale, font: look.countFont(30), now: now)
                    .foregroundStyle(look.accentText)
                if let journey = state.journey, phase.hasJourney {
                    HStack(spacing: 4) {
                        if let symbol = state.modeSymbol { Image(systemName: symbol).accessibilityHidden(true) }
                        Text(journey)
                    }
                    .font(look.font(13))
                    .foregroundStyle(look.secondaryText)
                    .lineLimit(1)
                }
            }
            Spacer(minLength: 0)
            DirectionsLink(link: state.directionsLink, look: look, onBlack: false)
        }
        .foregroundStyle(look.text)
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .accessibilityElement(children: .combine)
    }

    /// "Next: Tower of London 11:00 · " then "leave in 14 min" (a leave-by) or "starts in 14 min"; once the timer has
    /// run out, the big line's fallback words.
    private func lineOne(_ phase: NowNextPhase) -> Text {
        let lead = Text("Next: \(state.planName) \(state.startText) · ")
        if !isStale {
            switch phase {
            case .leaveIn(let date) where date > now: return Text("\(lead)leave in \(Text(date, style: .relative))")
            case .startsIn(let date) where date > now: return Text("\(lead)starts in \(Text(date, style: .relative))")
            default: break
            }
        }
        return Text("\(lead)\(phase.fallback.words)")
    }
}

/// The Watch's Smart Stack: the plan name at 15, then the big line at 20 (§6.4).
struct TripSmallView: View {
    let state: TripNowNextAttributes.ContentState
    let isStale: Bool
    let look: WidgetLook
    var now: Date = .now

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(state.planName).font(look.font(15, weight: .semibold)).foregroundStyle(.white).lineLimit(1)
            NowNextBigLine(phase: NowNextPhase(state: state, now: now), isStale: isStale, font: look.countFont(20), now: now)
                .foregroundStyle(look.islandAccent)
        }
        .accessibilityElement(children: .combine)
    }
}

/// A "Directions" capsule that opens `clearlist://directions?…` (W21); nothing without a link.
struct DirectionsLink: View {
    let link: String?
    let look: WidgetLook
    /// On the island's black, the island's accent; on the card, the style's accent text.
    let onBlack: Bool

    var body: some View {
        if let link, let url = URL(string: link) {
            let color = onBlack ? look.islandAccent : look.accentText
            Link(destination: url) {
                Text("Directions")
                    .font(look.font(13, weight: .semibold))
                    .foregroundStyle(color)
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(look.style == .ledger ? Color.clear : color.opacity(0.15),
                                in: RoundedRectangle(cornerRadius: min(look.buttonRadius, 16), style: .continuous))
                    .overlay {
                        if look.style == .ledger { Rectangle().stroke(color, lineWidth: 1) }
                    }
            }
        }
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

    /// A timer that has run out reads as the next words: leave-by passed means "Time to leave" (travel) and a
    /// start that has passed means "Starting now".
    var fallback: NowNextPhase {
        switch self {
        case .leaveIn(let date): .timeToLeave(date)
        case .startsIn: .startingNow
        case .timeToLeave, .startingNow: self
        }
    }
}

/// The big line for a phase: "Leave in 12:00", "Time to leave", "Starts in 12:00" or "Starting now". A stale activity
/// (the system's clock reached its stale date) is read as the phase that follows, whatever the app last wrote.
struct NowNextBigLine: View {
    let phase: NowNextPhase
    let isStale: Bool
    let font: Font
    var now: Date = .now

    var body: some View {
        // One reading of the clock, so the range checked is the range drawn (a later `now` past `to` would trap).
        Group {
            if let to = phase.countdownTo, to > now, !isStale {
                Text("\(phase.words)\(Text(timerInterval: now...to, pauseTime: to, countsDown: true).monospacedDigit())")
            } else {
                Text(phase.fallback.words)
            }
        }
        .font(font)
        .lineLimit(1)
        .minimumScaleFactor(0.7)
        .multilineTextAlignment(.leading)
    }
}

// MARK: - Samples and previews

extension TripNowNextAttributes {
    static let preview = TripNowNextAttributes(tripID: "t", tripName: "Spring tour", tripEmoji: "🧭", accentColorHex: "#2DD4BF")
}

extension TripNowNextAttributes.ContentState {
    /// A plan an hour away, with travel and a place.
    static var sample: Self {
        let start = Date.now.addingTimeInterval(3_600)
        return Self(planID: "p", stopID: "s", day: "2026-06-02", planName: "Tower of London",
                    caption: "Next · Tower of London · 11:00", start: start, startText: "11:00",
                    leaveBy: start.addingTimeInterval(-840), journey: "14 min walking", modeSymbol: "figure.walk",
                    directionsLink: "clearlist://directions?trip=t&plan=p")
    }
}

private struct TripStylePreviews: View {
    var body: some View {
        VStack(spacing: 8) {
            ForEach(AppStyle.allCases) { style in
                let look = WidgetLook.activity(listHex: "#2DD4BF", appStyleRaw: style.rawValue)
                TripCardView(attributes: .preview, state: .sample, look: look)
                    .background(look.activityTint, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            }
        }
        .padding(8)
    }
}

#Preview("Trip card, five styles") { TripStylePreviews() }

#Preview("Lock Screen", as: .content, using: TripNowNextAttributes.preview) {
    TripNowNextLiveActivity()
} contentStates: {
    TripNowNextAttributes.ContentState.sample
}

#Preview("Expanded", as: .dynamicIsland(.expanded), using: TripNowNextAttributes.preview) {
    TripNowNextLiveActivity()
} contentStates: {
    TripNowNextAttributes.ContentState.sample
}

#Preview("Compact", as: .dynamicIsland(.compact), using: TripNowNextAttributes.preview) {
    TripNowNextLiveActivity()
} contentStates: {
    TripNowNextAttributes.ContentState.sample
}

#Preview("Minimal", as: .dynamicIsland(.minimal), using: TripNowNextAttributes.preview) {
    TripNowNextLiveActivity()
} contentStates: {
    TripNowNextAttributes.ContentState.sample
}
#endif
