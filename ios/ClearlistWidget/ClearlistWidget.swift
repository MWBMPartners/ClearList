//
//  ClearlistWidget.swift
//  ClearlistWidget
//

import WidgetKit
import SwiftUI
import AppIntents

// MARK: - Timeline Entry

struct ClearlistEntry: TimelineEntry {
    let date:     Date
    let snapshot: WidgetListSnapshot?
}

// MARK: - Timeline Provider

struct ClearlistProvider: AppIntentTimelineProvider {

    func placeholder(in context: Context) -> ClearlistEntry {
        ClearlistEntry(date: .now, snapshot: .sampleData)
    }

    func snapshot(for configuration: SelectListIntent, in context: Context) async -> ClearlistEntry {
        ClearlistEntry(date: .now, snapshot: resolveList(for: configuration))
    }

    func timeline(for configuration: SelectListIntent, in context: Context) async -> Timeline<ClearlistEntry> {
        let now      = Date.now
        let snapshot = resolveList(for: configuration)
        let nextDate = Calendar.current.date(byAdding: .minute, value: 15, to: now) ?? now
        let entries  = ([now] + Self.eventBoundaries(snapshot?.eventDate, after: now))
            .map { ClearlistEntry(date: $0, snapshot: snapshot) }
        return Timeline(entries: entries, policy: .after(nextDate))
    }

    /// When the event countdown changes shape: into its final day (a ticking
    /// timer), at the event ("It's time!") and when the celebration ends. All of
    /// them, not just those before `nextDate`, as the system may reload late.
    static func eventBoundaries(_ eventDate: Date?, after now: Date) -> [Date] {
        guard let eventDate else { return [] }
        return [eventDate.addingTimeInterval(-86_400), eventDate,
                eventDate.addingTimeInterval(EventPhase.celebrationWindow)]
            .filter { $0 > now }
    }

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
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}
