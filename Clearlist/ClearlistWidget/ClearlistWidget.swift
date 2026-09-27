//
//  ClearlistWidget.swift
//  ClearlistWidget
//

import WidgetKit
import SwiftUI
import AppIntents

// MARK: - Timeline Entry

struct ClearlistEntry: TimelineEntry {
    let date:          Date
    let snapshot:      WidgetListSnapshot?
    let configuration: SelectListIntent
}

// MARK: - Timeline Provider

struct ClearlistProvider: AppIntentTimelineProvider {

    func placeholder(in context: Context) -> ClearlistEntry {
        ClearlistEntry(date: .now, snapshot: .sampleData, configuration: SelectListIntent())
    }

    func snapshot(for configuration: SelectListIntent, in context: Context) async -> ClearlistEntry {
        ClearlistEntry(date: .now, snapshot: resolveList(for: configuration), configuration: configuration)
    }

    func timeline(for configuration: SelectListIntent, in context: Context) async -> Timeline<ClearlistEntry> {
        let entry    = ClearlistEntry(date: .now, snapshot: resolveList(for: configuration), configuration: configuration)
        let nextDate = Calendar.current.date(byAdding: .minute, value: 15, to: .now) ?? .now
        return Timeline(entries: [entry], policy: .after(nextDate))
    }

    #if os(watchOS)
    func recommendations() -> [AppIntentRecommendation<SelectListIntent>] {
        [AppIntentRecommendation(intent: SelectListIntent(), description: "Shopping List")]
    }
    #endif

    /// The configured list; if none is set, or it was deleted or archived, the primary list.
    private func resolveList(for configuration: SelectListIntent) -> WidgetListSnapshot? {
        let all = AppGroupService.readWidgetData()
        return all.first { $0.id == configuration.list?.id }
            ?? WidgetListSnapshot.primary(in: all, groceryID: AppGroupService.readGroceryListID())
    }
}

// MARK: - Widget

struct ClearlistWidget: Widget {

    let kind = CompanionInbox.widgetKind

    var body: some WidgetConfiguration {
        AppIntentConfiguration(
            kind:     kind,
            intent:   SelectListIntent.self,
            provider: ClearlistProvider()
        ) { entry in
            ClearlistWidgetEntryView(entry: entry)
                .containerBackground(.fill.tertiary, for: .widget)
        }
        .configurationDisplayName("Clearlist")
        .description("See your shopping list at a glance.")
        #if os(watchOS)
        .supportedFamilies([.accessoryRectangular, .accessoryCircular])
        #else
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
        #endif
    }
}
