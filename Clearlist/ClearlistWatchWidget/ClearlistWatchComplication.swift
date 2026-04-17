//
//  ClearlistWatchComplication.swift
//  ClearlistWatchWidget
//
//  WidgetKit complication for the Clearlist Apple Watch companion.
//  Always shows the primary grocery list's progress on the watch face.
//
//  Supported families:
//    .accessoryCircular    — progress ring + emoji + items-remaining count
//    .accessoryRectangular — list name + progress bar + next-item hint
//    .accessoryInline      — single-line "🛒 Groceries · 5 left"
//
//  Setup (one-time, in Xcode):
//    1. File → New → Target → Widget Extension (choose watchOS platform)
//       Name it "ClearlistWatchWidget". Uncheck "Include Configuration Intent".
//    2. Delete the auto-generated template files Xcode creates.
//    3. Add THIS file and UtilitiesAppGroup.swift to the new target's membership.
//    4. In Signing & Capabilities, add the App Group "group.com.mwbm.Clearlist".
//

import WidgetKit
import SwiftUI

// MARK: - Timeline Entry

struct WatchComplicationEntry: TimelineEntry {
    let date:     Date
    let snapshot: WidgetListSnapshot?
}

// MARK: - Timeline Provider

struct WatchComplicationProvider: TimelineProvider {

    func placeholder(in context: Context) -> WatchComplicationEntry {
        WatchComplicationEntry(date: .now, snapshot: .sampleData)
    }

    func getSnapshot(in context: Context, completion: @escaping (WatchComplicationEntry) -> Void) {
        completion(WatchComplicationEntry(date: .now, snapshot: primaryList()))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<WatchComplicationEntry>) -> Void) {
        let entry = WatchComplicationEntry(date: .now, snapshot: primaryList())
        // Refresh every 15 min; WatchConnectivity also pushes live updates.
        let next  = Calendar.current.date(byAdding: .minute, value: 15, to: .now) ?? .now
        completion(Timeline(entries: [entry], policy: .after(next)))
    }

    /// Primary list: grocery list ID → pinned → first available.
    private func primaryList() -> WidgetListSnapshot? {
        let all       = AppGroupService.readWidgetData()
        let groceryID = AppGroupService.readGroceryListID()
        return all.first(where: { $0.id == groceryID })
            ?? all.first(where: { $0.isPinned })
            ?? all.first
    }
}

// MARK: - Widget

struct ClearlistWatchComplication: Widget {
    let kind = "ClearlistWatchComplication"

    var body: some WidgetConfiguration {
        StaticConfiguration(kind: kind, provider: WatchComplicationProvider()) { entry in
            WatchComplicationEntryView(entry: entry)
                .containerBackground(.fill.tertiary, for: .widget)
        }
        .configurationDisplayName("Clearlist")
        .description("See your grocery list progress at a glance.")
        .supportedFamilies([.accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

// MARK: - Bundle

@main
struct ClearlistWatchWidgetBundle: WidgetBundle {
    var body: some Widget {
        ClearlistWatchComplication()
    }
}

// MARK: - Entry View

struct WatchComplicationEntryView: View {
    let entry: WatchComplicationEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        switch family {
        case .accessoryCircular:    CircularComplicationView(entry: entry)
        case .accessoryRectangular: RectangularComplicationView(entry: entry)
        case .accessoryInline:      InlineComplicationView(entry: entry)
        default:                    CircularComplicationView(entry: entry)
        }
    }
}

// MARK: - Circular
//
// Progress ring · list emoji in centre · remaining-item count below

struct CircularComplicationView: View {
    let entry: WatchComplicationEntry

    var body: some View {
        if let s = entry.snapshot {
            ZStack {
                Circle()
                    .stroke(.secondary.opacity(0.25), lineWidth: 4)
                Circle()
                    .trim(from: 0, to: CGFloat(s.progress))
                    .stroke(
                        complicationAccent(s),
                        style: StrokeStyle(lineWidth: 4, lineCap: .round)
                    )
                    .rotationEffect(.degrees(-90))
                VStack(spacing: 0) {
                    Text(s.emoji)
                        .font(.system(size: 15))
                    Text("\(s.totalCount - s.checkedCount)")
                        .font(.system(size: 12, weight: .bold, design: .rounded))
                        .monospacedDigit()
                }
            }
        } else {
            Image(systemName: "checklist")
                .font(.system(size: 20))
                .foregroundStyle(.secondary)
        }
    }
}

// MARK: - Rectangular
//
// List emoji + name + items-remaining · thin progress bar · next-item hint

struct RectangularComplicationView: View {
    let entry: WatchComplicationEntry

    var body: some View {
        if let s = entry.snapshot {
            let remaining = s.totalCount - s.checkedCount
            let nextItem  = s.items.first(where: { !$0.isChecked })

            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 4) {
                    Text(s.emoji)
                        .font(.system(size: 13))
                    Text(s.name)
                        .font(.system(size: 13, weight: .semibold))
                        .lineLimit(1)
                    Spacer()
                    Text("\(remaining) left")
                        .font(.system(size: 11, design: .rounded))
                        .foregroundStyle(.secondary)
                }

                GeometryReader { geo in
                    ZStack(alignment: .leading) {
                        Capsule().fill(.secondary.opacity(0.2))
                        Capsule()
                            .fill(complicationAccent(s))
                            .frame(width: max(0, geo.size.width * CGFloat(s.progress)))
                    }
                }
                .frame(height: 3)

                if let item = nextItem {
                    Text("\(item.emoji) \(item.name)")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                } else if s.totalCount > 0 {
                    Text("All done!")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }
        } else {
            HStack(spacing: 6) {
                Image(systemName: "checklist")
                Text("Open Clearlist").font(.footnote)
            }
            .foregroundStyle(.secondary)
        }
    }
}

// MARK: - Inline
//
// Single text line shown at the top of select watch faces.

struct InlineComplicationView: View {
    let entry: WatchComplicationEntry

    var body: some View {
        if let s = entry.snapshot {
            let remaining = s.totalCount - s.checkedCount
            if remaining == 0 && s.totalCount > 0 {
                Text("\(s.emoji) All done!")
            } else {
                Text("\(s.emoji) \(s.name) · \(remaining) left")
            }
        } else {
            Text("Clearlist")
        }
    }
}

// MARK: - Accent colour helper
//
// Self-contained hex→Color conversion so this file needs no extra imports.

private func complicationAccent(_ s: WidgetListSnapshot) -> Color {
    let hex = s.accentColorHex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
    var int: UInt64 = 0
    Scanner(string: hex).scanHexInt64(&int)
    let r, g, b: UInt64
    switch hex.count {
    case 3:  (r, g, b) = ((int >> 8) * 17, (int >> 4 & 0xF) * 17, (int & 0xF) * 17)
    case 6:  (r, g, b) = (int >> 16, int >> 8 & 0xFF, int & 0xFF)
    default: (r, g, b) = (128, 128, 128)
    }
    return Color(.sRGB, red: Double(r) / 255, green: Double(g) / 255, blue: Double(b) / 255)
}

// MARK: - Previews

#Preview("Circular", as: .accessoryCircular) {
    ClearlistWatchComplication()
} timeline: {
    WatchComplicationEntry(date: .now, snapshot: .sampleData)
}

#Preview("Rectangular", as: .accessoryRectangular) {
    ClearlistWatchComplication()
} timeline: {
    WatchComplicationEntry(date: .now, snapshot: .sampleData)
}

#Preview("Inline", as: .accessoryInline) {
    ClearlistWatchComplication()
} timeline: {
    WatchComplicationEntry(date: .now, snapshot: .sampleData)
}
