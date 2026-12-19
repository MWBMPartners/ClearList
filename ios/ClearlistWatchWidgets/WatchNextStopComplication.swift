//
//  WatchNextStopComplication.swift
//  ClearlistWatchWidgets
//
//  `ClearlistWatchNextStop` (docs/widgets/DESIGN.md §8.3, S49, S51): the next plan of a trip, with its timer and the
//  journey. The rectangular card is a Smart Stack card; its relevance brings it forward within the hour before leaving.
//

import SwiftUI
import WidgetKit

struct WatchNextStopEntry: TimelineEntry {
    let date: Date
    let plan: NowNextEntry?
    let styleRaw: String?
    var relevance: TimelineEntryRelevance?
}

struct WatchNextStopProvider: TimelineProvider {
    func placeholder(in context: Context) -> WatchNextStopEntry {
        WatchNextStopEntry(date: .now, plan: Self.sample, styleRaw: nil)
    }

    func getSnapshot(in context: Context, completion: @escaping (WatchNextStopEntry) -> Void) {
        let slots = NowNextTimeline.slots(AppGroupService.readNowNext(), now: .now)
        let plan = slots.slots.first?.entry ?? (context.isPreview ? Self.sample : nil)
        completion(Self.entry(date: .now, plan: plan))
    }

    /// One entry at `now` and one at each leave-by and start, so the words change on time without the app running.
    func getTimeline(in context: Context, completion: @escaping (Timeline<WatchNextStopEntry>) -> Void) {
        let now = Date.now
        let slots = NowNextTimeline.slots(AppGroupService.readNowNext(), now: now)
        completion(Timeline(entries: slots.slots.map { Self.entry(date: $0.date, plan: $0.entry) },
                            policy: .after(slots.reloadAt)))
    }

    static func entry(date: Date, plan: NowNextEntry?) -> WatchNextStopEntry {
        var entry = WatchNextStopEntry(date: date, plan: plan, styleRaw: AppGroupService.readWidgetStyleRaw())
        if let plan {
            let relevance = WatchRelevance.nextStop(plan, now: date)
            entry.relevance = TimelineEntryRelevance(score: Float(relevance.score), duration: relevance.duration)
        }
        return entry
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

struct WatchNextStopComplication: Widget {
    let kind = "ClearlistWatchNextStop"

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: WatchNextStopProvider()) { entry in
            WatchNextStopView(entry: entry)
                .containerBackground(for: .widget) { AccessoryWidgetBackground() }
        }
        .configurationDisplayName("Next Stop")
        .description("Your trip's next plan and when to leave.")
        .supportedFamilies([.accessoryRectangular, .accessoryInline])
    }
}

struct WatchNextStopView: View {
    let entry: WatchNextStopEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        if let plan = entry.plan {
            let phase = NowNextPhase(start: plan.start, leaveBy: plan.leaveBy, now: entry.date)
            switch family {
            case .accessoryInline:
                if let date = phase.countdownTo {
                    Text("\(phase.words)\(Text(date, style: .relative)) · \(plan.planName)")
                } else {
                    Text("\(phase.words) · \(plan.planName)")
                }
            default:
                VStack(alignment: .leading, spacing: 1) {
                    Text(plan.caption).font(.caption2).lineLimit(1).widgetAccentable()
                    bigLine(phase)
                    if let journey = plan.journey {
                        Label(journey, systemImage: plan.modeSymbol ?? "figure.walk").font(.caption2).lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        } else {
            switch family {
            case .accessoryInline: Text("No plans next")
            default: Text("No plans next").font(.body)
            }
        }
    }

    /// "Leave in 12:00" with a live timer, or "Time to leave" / "Starting now" (the iPhone widget's own words).
    @ViewBuilder
    private func bigLine(_ phase: NowNextPhase) -> some View {
        if let date = phase.countdownTo {
            Text("\(phase.words)\(Text(date, style: .timer))").font(.headline).lineLimit(1)
        } else {
            Text(phase.words).font(.headline).lineLimit(1)
        }
    }
}

private func nextEntry(_ style: AppStyle, leaveIn: TimeInterval = 3_000) -> WatchNextStopEntry {
    let start = Date.now.addingTimeInterval(leaveIn + 840)
    var plan = WatchNextStopProvider.sample
    plan = NowNextEntry(tripID: plan.tripID, tripName: plan.tripName, tripEmoji: plan.tripEmoji, accentColorHex: plan.accentColorHex,
                        stopID: plan.stopID, day: plan.day, planID: plan.planID, planName: plan.planName, start: start,
                        leaveBy: start.addingTimeInterval(-840), caption: plan.caption, startText: plan.startText,
                        journey: plan.journey, modeSymbol: plan.modeSymbol)
    return WatchNextStopEntry(date: .now, plan: plan, styleRaw: style.rawValue)
}

#Preview("Next stop rectangular", as: .accessoryRectangular) { WatchNextStopComplication() } timeline: {
    nextEntry(.native); nextEntry(.ledger); nextEntry(.tint); nextEntry(.soft); nextEntry(.compact)
    WatchNextStopEntry(date: .now, plan: nil, styleRaw: nil)
}
#Preview("Next stop inline", as: .accessoryInline) { WatchNextStopComplication() } timeline: {
    nextEntry(.native); nextEntry(.ledger); nextEntry(.tint); nextEntry(.soft); nextEntry(.compact)
}
