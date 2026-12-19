//
//  WatchListComplication.swift
//  ClearlistWatchWidgets
//
//  `ClearlistWatchList` (docs/widgets/DESIGN.md §8.3): a list's progress as a gauge (circular, corner), the next three
//  rows (rectangular, also the Smart Stack card) and one line (inline). Tapping opens the Watch app.
//

import SwiftUI
import WidgetKit

struct WatchListEntry: TimelineEntry {
    let date: Date
    let list: WidgetListSnapshot?
    /// The phone's `AppStyle` raw value as the Watch last received it.
    let styleRaw: String?
    var relevance: TimelineEntryRelevance?
}

struct WatchListProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> WatchListEntry {
        WatchListEntry(date: .now, list: WidgetListSnapshot.sampleData, styleRaw: nil)
    }

    func snapshot(for configuration: WatchSelectListIntent, in context: Context) async -> WatchListEntry {
        entry(configuration, sampleIfEmpty: context.isPreview)
    }

    func timeline(for configuration: WatchSelectListIntent, in context: Context) async -> Timeline<WatchListEntry> {
        Timeline(entries: [entry(configuration, sampleIfEmpty: false)], policy: .after(.now.addingTimeInterval(3_600)))
    }

    /// One recommendation per list, the first 8 in Home order, because a watch face has no way to edit a complication.
    func recommendations() -> [AppIntentRecommendation<WatchSelectListIntent>] {
        WatchListPicks.lists().map { list in
            let intent = WatchSelectListIntent()
            intent.list = WatchListEntity(list)
            return AppIntentRecommendation(intent: intent, description: "\(list.emoji) \(list.name)")
        }
    }

    private func entry(_ configuration: WatchSelectListIntent, sampleIfEmpty: Bool) -> WatchListEntry {
        let lists = AppGroupService.readWidgetData()
        let groceryID = AppGroupService.readGroceryListID()
        var list = WidgetListSnapshot.resolve(configuredID: configuration.list?.id, in: lists, groceryID: groceryID)
        if list == nil && sampleIfEmpty { list = WidgetListSnapshot.sampleData }
        let isPrimary = list.map { $0.id == WidgetListSnapshot.primary(in: lists, groceryID: groceryID)?.id } ?? false
        let score = list.map { WatchRelevance.list(left: ListWidgetModel.left($0), isPrimary: isPrimary) } ?? 0
        return WatchListEntry(date: .now, list: list, styleRaw: AppGroupService.readWidgetStyleRaw(),
                              relevance: TimelineEntryRelevance(score: Float(score)))
    }
}

struct WatchListComplication: Widget {
    let kind = "ClearlistWatchList"

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: kind, intent: WatchSelectListIntent.self, provider: WatchListProvider()) { entry in
            WatchListComplicationView(entry: entry)
                .containerBackground(for: .widget) { AccessoryWidgetBackground() }
        }
        .configurationDisplayName("List")
        .description("How much of a list is left.")
        .supportedFamilies([.accessoryCircular, .accessoryCorner, .accessoryRectangular, .accessoryInline])
    }
}

struct WatchListComplicationView: View {
    let entry: WatchListEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        if let list = entry.list {
            let look = WatchLook(styleRaw: entry.styleRaw, listHex: list.accentColorHex)
            let counts = WatchListCounts(list)
            switch family {
            case .accessoryCircular:
                WatchListGauge(look: look, counts: counts)
            case .accessoryCorner:
                Text("\(counts.left)")
                    .font(.system(.title3, design: look.style == .ledger || look.style == .compact ? .monospaced : .rounded).weight(.bold))
                    .widgetCurvesContent()
                    .widgetLabel {
                        Gauge(value: Double(counts.ticked), in: 0...Double(max(counts.total, 1))) { Text(list.name) }
                            .tint(look.style == .ledger ? .white : look.accent)
                    }
            case .accessoryRectangular:
                rectangular(list, look: look)
            default:
                Text(inline(list, counts: counts))
            }
        } else {
            switch family {
            case .accessoryInline: Text("ClearList")
            default: Image(systemName: "checklist").widgetAccentable()
            }
        }
    }

    /// The list's name, then the next 3 rows; "All done" when nothing is left (S48).
    private func rectangular(_ list: WidgetListSnapshot, look: WatchLook) -> some View {
        let rows = Array(list.items.filter { !$0.isChecked }.prefix(3))
        return VStack(alignment: .leading, spacing: 1) {
            Text("\(list.emoji) \(list.name)").font(.headline).widgetAccentable().lineLimit(1)
            if rows.isEmpty {
                Text("All done").font(.body)
            } else {
                ForEach(rows) { item in
                    Text("\(item.isPending == true ? "\u{25F7}" : "\u{25E6}") \(item.name)").font(.body).lineLimit(1)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    /// "Groceries · 5 left", or "· Done" (§3.3 inline).
    func inline(_ list: WidgetListSnapshot, counts: WatchListCounts) -> String {
        "\(list.emoji) \(list.name) · \(counts.left > 0 ? "\(counts.left) left" : "Done")"
    }
}

// MARK: - Previews: every family in every style

private func previewList(_ hex: String = "#34C759", done: Bool = false) -> WidgetListSnapshot {
    var list = WidgetListSnapshot.sampleData
    if done { list.items = list.items.map { var item = $0; item.isChecked = true; return item } }
    return list
}

private func entry(_ style: AppStyle, done: Bool = false) -> WatchListEntry {
    WatchListEntry(date: .now, list: previewList(done: done), styleRaw: style.rawValue)
}

#Preview("Circular", as: .accessoryCircular) { WatchListComplication() } timeline: {
    entry(.native); entry(.ledger); entry(.tint); entry(.soft); entry(.compact)
}
#Preview("Corner", as: .accessoryCorner) { WatchListComplication() } timeline: {
    entry(.native); entry(.ledger); entry(.tint); entry(.soft); entry(.compact)
}
#Preview("Rectangular", as: .accessoryRectangular) { WatchListComplication() } timeline: {
    entry(.native); entry(.ledger); entry(.tint); entry(.soft); entry(.compact); entry(.native, done: true)
}
#Preview("Inline", as: .accessoryInline) { WatchListComplication() } timeline: {
    entry(.native); entry(.ledger); entry(.tint); entry(.soft); entry(.compact); entry(.native, done: true)
}
