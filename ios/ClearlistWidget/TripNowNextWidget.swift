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

struct TripNowNextEntry: TimelineEntry {
    let date: Date
    let current: NowNextEntry?
    let following: NowNextEntry?
}

struct TripNowNextProvider: TimelineProvider {
    func placeholder(in context: Context) -> TripNowNextEntry {
        TripNowNextEntry(date: .now, current: Self.sample, following: nil)
    }

    func getSnapshot(in context: Context, completion: @escaping (TripNowNextEntry) -> Void) {
        let slots = NowNextTimeline.slots(AppGroupService.readNowNext(), now: .now).slots
        completion(context.isPreview ? placeholder(in: context) : Self.entry(slots[0]))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<TripNowNextEntry>) -> Void) {
        let result = NowNextTimeline.slots(AppGroupService.readNowNext(), now: .now)
        completion(Timeline(entries: result.slots.map(Self.entry), policy: .after(result.reloadAt)))
    }

    private static func entry(_ slot: NowNextTimeline.Slot) -> TripNowNextEntry {
        TripNowNextEntry(date: slot.date, current: slot.entry, following: slot.following)
    }

    private static var sample: NowNextEntry {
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
        StaticConfiguration(kind: kind, provider: TripNowNextProvider()) { entry in
            TripNowNextWidgetView(entry: entry)
                .widgetURL(NowNextTimeline.link(entry.current))
                .containerBackground(.fill.tertiary, for: .widget)
        }
        .configurationDisplayName("Now and Next")
        .description("Your trip's next plan and when to leave.")
        .supportedFamilies([.systemSmall, .systemMedium, .accessoryRectangular])
    }
}

private struct TripNowNextWidgetView: View {
    let entry: TripNowNextEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.colorScheme) private var colorScheme

    var body: some View {
        if let plan = entry.current {
            filled(plan)
        } else {
            empty
        }
    }

    private func accent(_ plan: NowNextEntry) -> Color {
        Color(hex: AccentContrast.readable(plan.accentColorHex, on: colorScheme == .dark ? "#000000" : "#FFFFFF"))
    }

    @ViewBuilder
    private func filled(_ plan: NowNextEntry) -> some View {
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
                    .font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(2)
                bigLine(phase, from: entry.date)
                    .font(.system(size: 22, weight: .bold, design: .rounded))
                    .foregroundStyle(accent(plan)).lineLimit(1).minimumScaleFactor(0.7)
                if let journey = plan.journey {
                    Text(journey).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1)
                }
                if family == .systemMedium, let next = entry.following {
                    Spacer(minLength: 0)
                    Text("Then · \(next.planName) · \(next.startText)")
                        .font(.system(size: 13)).foregroundStyle(.secondary).lineLimit(1)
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

    private var empty: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("No plans coming up").font(.headline).lineLimit(2)
            if family != .accessoryRectangular {
                Text("During a trip, your next plan shows here.").font(.caption).foregroundStyle(.secondary)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .accessibilityElement(children: .combine)
    }
}
