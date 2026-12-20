//
//  TripNowNextWidget.swift
//  ClearlistWidget
//
//  The "Now and Next" widget (holiday plan M9a §2.5): the trip's next plan and when to leave, read from the App Group
//  snapshot the app writes (`AppGroupService.readNowNext`). The timeline has an entry now and one at each leave-by
//  and start, so the words change on time without the app; the timeline's dates and the tap link are
//  `NowNextTimeline` (UtilitiesAppGroup.swift), which the unit tests cover. Small, medium and the lock-screen
//  rectangular family; a tap opens the plan's day.
//

import WidgetKit
import SwiftUI
import AppIntents

struct TripNowNextEntry: TimelineEntry {
    let date: Date
    let current: NowNextEntry?
    let following: NowNextEntry?
    /// The widget's "Style" option, and the app style mirrored to the App Group (docs/widgets/DESIGN.md W2, W3).
    var style: WidgetStyleChoice = .matchApp
    var appStyleRaw: String? = nil
}

struct TripNowNextProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> TripNowNextEntry {
        TripNowNextEntry(date: .now, current: Self.sample, following: nil)
    }

    func snapshot(for configuration: WidgetLookConfigurationIntent, in context: Context) async -> TripNowNextEntry {
        let slots = NowNextTimeline.slots(AppGroupService.readNowNext(), now: .now).slots
        return context.isPreview ? styled(placeholder(in: context), configuration) : styled(Self.entry(slots[0]), configuration)
    }

    func timeline(for configuration: WidgetLookConfigurationIntent, in context: Context) async -> Timeline<TripNowNextEntry> {
        let result = NowNextTimeline.slots(AppGroupService.readNowNext(), now: .now)
        return Timeline(entries: result.slots.map { styled(Self.entry($0), configuration) }, policy: .after(result.reloadAt))
    }

    private func styled(_ entry: TripNowNextEntry, _ configuration: WidgetLookConfigurationIntent) -> TripNowNextEntry {
        var entry = entry
        entry.style = configuration.style.choice
        entry.appStyleRaw = AppGroupService.readWidgetStyleRaw()
        return entry
    }

    private static func entry(_ slot: NowNextTimeline.Slot) -> TripNowNextEntry {
        TripNowNextEntry(date: slot.date, current: slot.entry, following: slot.following)
    }

    static var sample: NowNextEntry {
        let start = Date.now.addingTimeInterval(3_600)
        return NowNextEntry(tripID: "00000000-0000-0000-0000-000000000000", tripName: "Spring tour", tripEmoji: "🧭",
                            accentColorHex: "#2DD4BF", stopID: "00000000-0000-0000-0000-000000000001", day: "2026-06-02",
                            planID: "00000000-0000-0000-0000-000000000002", planName: "Tower of London", start: start,
                            leaveBy: start.addingTimeInterval(-840), caption: "Next · Tower of London · 11:00",
                            startText: "11:00", journey: "14 min walking", modeSymbol: "figure.walk")
    }
}

struct TripNowNextWidget: Widget {
    let kind = "TripNowNextWidget"

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: kind, intent: WidgetLookConfigurationIntent.self,
                               provider: TripNowNextProvider()) { entry in
            TripNowNextWidgetView(entry: entry)
                .widgetURL(NowNextTimeline.link(entry.current))
        }
        .configurationDisplayName("Now and Next")
        .description("Your trip's next plan and when to leave.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular])
    }
}

private struct TripNowNextWidgetView: View {
    let entry: TripNowNextEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        WidgetStyled(option: entry.style, appStyleRaw: entry.appStyleRaw,
                     listHex: entry.current?.accentColorHex ?? "#5856D6") { look in
            if let plan = entry.current {
                filled(plan, look)
            } else {
                empty(look)
            }
        }
    }

    @ViewBuilder
    private func filled(_ plan: NowNextEntry, _ look: WidgetLook) -> some View {
        let phase = NowNextPhase(start: plan.start, leaveBy: plan.leaveBy, now: entry.date)
        switch family {
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 1) {
                Text(plan.planName).font(.headline).lineLimit(1)
                bigLine(phase, from: entry.date).font(.body).monospacedDigit().lineLimit(1)
                if let journey = plan.journey { Text(journey).font(.caption).lineLimit(1) }
            }
            .accessibilityElement(children: .combine)
        default:
            VStack(alignment: .leading, spacing: 4) {
                Text("\(plan.tripEmoji) \(plan.caption)")
                    .font(look.font(12)).foregroundStyle(look.secondaryText).lineLimit(2)
                bigLine(phase, from: entry.date)
                    .font(look.countFont(look.pt(22, compact: 20)))
                    .foregroundStyle(look.accentText).widgetAccentable().lineLimit(1).minimumScaleFactor(0.7)
                if let journey = plan.journey {
                    Text(journey).font(look.font(12)).foregroundStyle(look.secondaryText).lineLimit(1)
                }
                if family == .systemMedium, let next = entry.following {
                    Spacer(minLength: 0)
                    Text("Then · \(next.planName) · \(next.startText)")
                        .font(look.font(look.pt(13, compact: 12))).foregroundStyle(look.secondaryText).lineLimit(1)
                }
                if family != .systemMedium { Spacer(minLength: 0) }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .accessibilityElement(children: .combine)
        }
    }

    /// "Leave in 12:00" counting from the entry's own date, so a timeline entry shows its phase at its time.
    @ViewBuilder
    private func bigLine(_ phase: NowNextPhase, from date: Date) -> some View {
        if let to = phase.countdownTo {
            Text("\(phase.words)\(Text(timerInterval: date...to, pauseTime: to, countsDown: true).monospacedDigit())")
        } else {
            Text(phase.words)
        }
    }

    private func empty(_ look: WidgetLook) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("No plans coming up").font(family == .accessoryRectangular ? .headline : look.font(15, weight: .semibold)).lineLimit(2)
            if family != .accessoryRectangular {
                Text("During a trip, your next plan shows here.").font(look.font(12)).foregroundStyle(look.secondaryText)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Previews

private func tripEntry(_ style: WidgetStyleChoice) -> TripNowNextEntry {
    var entry = TripNowNextEntry(date: .now, current: TripNowNextProvider.sample, following: TripNowNextProvider.sample)
    entry.style = style
    return entry
}

#Preview("Native small", as: .systemSmall) { TripNowNextWidget() } timeline: { tripEntry(.native) }
#Preview("Native medium", as: .systemMedium) { TripNowNextWidget() } timeline: { tripEntry(.native) }
#Preview("Ledger small", as: .systemSmall) { TripNowNextWidget() } timeline: { tripEntry(.ledger) }
#Preview("Ledger medium", as: .systemMedium) { TripNowNextWidget() } timeline: { tripEntry(.ledger) }
#Preview("Tint small", as: .systemSmall) { TripNowNextWidget() } timeline: { tripEntry(.tint) }
#Preview("Tint medium", as: .systemMedium) { TripNowNextWidget() } timeline: { tripEntry(.tint) }
#Preview("Soft small", as: .systemSmall) { TripNowNextWidget() } timeline: { tripEntry(.soft) }
#Preview("Soft medium", as: .systemMedium) { TripNowNextWidget() } timeline: { tripEntry(.soft) }
#Preview("Compact small", as: .systemSmall) { TripNowNextWidget() } timeline: { tripEntry(.compact) }
#Preview("Compact medium", as: .systemMedium) { TripNowNextWidget() } timeline: { tripEntry(.compact) }
#Preview("Accessory", as: .accessoryRectangular) { TripNowNextWidget() } timeline: { tripEntry(.matchApp) }
