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
    /// The widget's "Style" option, and the app style mirrored to the App Group (docs/widgets/DESIGN.md W2, W3).
    var style: WidgetStyleChoice = .matchApp
    var appStyleRaw: String? = nil
    /// "Hide on Lock Screen": every name the widget draws is `privacySensitive` (W25).
    var hideOnLockScreen: Bool = false
}

// MARK: - Timeline Provider

struct ClearlistProvider: AppIntentTimelineProvider {

    func placeholder(in context: Context) -> ClearlistEntry {
        ClearlistEntry(date: .now, snapshot: .sampleData)
    }

    func snapshot(for configuration: SelectListIntent, in context: Context) async -> ClearlistEntry {
        entry(at: .now, snapshot: resolveList(for: configuration), configuration: configuration)
    }

    func timeline(for configuration: SelectListIntent, in context: Context) async -> Timeline<ClearlistEntry> {
        let now      = Date.now
        let snapshot = resolveList(for: configuration)
        // The app reloads this kind whenever the snapshot changes, so an hourly refresh is enough (W14). Entries fall at
        // the event countdown's changes and at local midnight when something is due today or tomorrow (§4.6); all of
        // them, not just those before the reload, as the system may reload late.
        let dates = WidgetTimelines.listDates(eventDate: snapshot?.eventDate, dueDates: snapshot?.items.compactMap(\.dueAt) ?? [],
                                              now: now)
        let entries = dates.map { entry(at: $0, snapshot: snapshot, configuration: configuration) }
        return Timeline(entries: entries, policy: .after(now.addingTimeInterval(WidgetTimelines.refresh)))
    }

    private func entry(at date: Date, snapshot: WidgetListSnapshot?, configuration: SelectListIntent) -> ClearlistEntry {
        ClearlistEntry(date: date, snapshot: snapshot, style: configuration.style.choice,
                       appStyleRaw: AppGroupService.readWidgetStyleRaw(), hideOnLockScreen: configuration.hideOnLockScreen)
    }

    /// The configured list; if none is set, or it was deleted or archived, the primary list.
    private func resolveList(for configuration: SelectListIntent) -> WidgetListSnapshot? {
        let all = AppGroupService.readWidgetData()
        return WidgetListSnapshot.resolve(configuredID: configuration.list?.id, in: all, groceryID: AppGroupService.readGroceryListID())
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
        }
        // OWNER REVIEW: the name and description (docs/widgets/DESIGN.md §4.8).
        .configurationDisplayName("List")
        .description("Your list at a glance, with ticking.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}
