//
//  TodayWidget.swift
//  ClearlistWidget
//
//  The Today widget (docs/widgets/DESIGN.md §5.2): across lists, what is due or yours today, the next trip stop, and the
//  shopping lists that have items. The content is `TodayModel`, worked out from the App Group snapshot when the timeline is
//  built; each entry carries `WidgetRelevance.today` so the Smart Stack can raise it. Small, medium, large and the Lock
//  Screen rectangular family. Due and Yours rows tick by the List widget's rules; a row's text opens its list. With
//  "Hide on Lock Screen" every name is `privacySensitive` (W25).
//

import WidgetKit
import SwiftUI
import AppIntents

// MARK: - Entry

struct TodayEntry: TimelineEntry {
    let date: Date
    let model: TodayModel
    var style: WidgetStyleChoice = .matchApp
    var appStyleRaw: String? = nil
    var hideOnLockScreen: Bool = false
    /// False when the app has never written a snapshot: the widget asks to open ClearList.
    var hasData: Bool = true

    /// §4.4: how much the Smart Stack should surface this entry.
    var relevance: TimelineEntryRelevance? {
        let score = WidgetRelevance.today(model, now: date)
        guard score.score > 0, let duration = score.duration else { return nil }
        return TimelineEntryRelevance(score: Float(score.score), duration: duration)
    }

    /// The colour Tint washes the widget in: the next stop's, else the first row's list, else the app's indigo.
    var accentHex: String {
        model.next?.accentColorHex ?? (model.due + model.yours).first?.list.accentColorHex ?? model.shopping.first?.accentColorHex ?? "#5856D6"
    }
}

// MARK: - Provider

struct TodayProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> TodayEntry {
        TodayEntry(date: .now, model: .preview)
    }

    func snapshot(for configuration: WidgetLookConfigurationIntent, in context: Context) async -> TodayEntry {
        context.isPreview ? styled(placeholder(in: context), configuration) : entry(at: .now, configuration)
    }

    func timeline(for configuration: WidgetLookConfigurationIntent, in context: Context) async -> Timeline<TodayEntry> {
        let now = Date.now
        let nowNext = AppGroupService.readNowNext()
        let entries = WidgetTimelines.todayDates(nowNext: nowNext, now: now).map { entry(at: $0, configuration) }
        return Timeline(entries: entries, policy: .after(WidgetTimelines.todayReloadAt(nowNext: nowNext, now: now)))
    }

    private func entry(at date: Date, _ configuration: WidgetLookConfigurationIntent) -> TodayEntry {
        let lists = AppGroupService.readWidgetData()
        let model = TodayModel.make(lists: lists, nowNext: AppGroupService.readNowNext(),
                                    groceryID: AppGroupService.readGroceryListID(), now: date)
        var entry = TodayEntry(date: date, model: model, hasData: !lists.isEmpty)
        entry = styled(entry, configuration)
        return entry
    }

    private func styled(_ entry: TodayEntry, _ configuration: WidgetLookConfigurationIntent) -> TodayEntry {
        var entry = entry
        entry.style = configuration.style.choice
        entry.appStyleRaw = AppGroupService.readWidgetStyleRaw()
        entry.hideOnLockScreen = configuration.hideOnLockScreen
        return entry
    }
}

// MARK: - Widget

struct TodayWidget: Widget {
    let kind = WidgetKinds.today

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: kind, intent: WidgetLookConfigurationIntent.self, provider: TodayProvider()) { entry in
            TodayWidgetEntryView(entry: entry)
        }
        // OWNER REVIEW: the name and description (docs/widgets/DESIGN.md §4.8).
        .configurationDisplayName("Today")
        .description("What's due, yours and next, across lists.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge, .accessoryRectangular])
    }
}

/// OWNER REVIEW: Today's own words. None of them promises anything.
enum TodayWidgetCopy {
    static let title = "Today"
    static let next = "Next"
    static let due = "Due"
    static let yours = "Yours"
    static let shopping = "Shopping"
    static let nothingDue = "Nothing due today"
    static let notSynced = "Open ClearList to sync lists"

    /// "3 due · 2 yours"; a part with none is left out.
    static func summary(due: Int, yours: Int) -> String {
        [due > 0 ? "\(due) due" : nil, yours > 0 ? "\(yours) yours" : nil].compactMap { $0 }.joined(separator: " · ")
    }
}

struct TodayWidgetEntryView: View {
    let entry: TodayEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        WidgetStyled(option: entry.style, appStyleRaw: entry.appStyleRaw, listHex: entry.accentHex) { look in
            TodayWidgetContent(entry: entry, family: family, look: look)
        }
    }
}

/// The widget for one family and look. The entry view and the in-app gallery both draw through this.
struct TodayWidgetContent: View {
    let entry: TodayEntry
    let family: WidgetFamily
    let look: WidgetLook

    var body: some View {
        if !entry.hasData && entry.model.isEmpty {
            WidgetEmptyLine(look: look, text: TodayWidgetCopy.notSynced, symbol: "checklist")
        } else {
            switch family {
            case .systemMedium: TodayMedium(entry: entry, look: look)
            case .systemLarge: TodayLarge(entry: entry, look: look)
            case .accessoryRectangular: TodayRectangular(entry: entry, look: look)
            default: TodaySmall(entry: entry, look: look)
            }
        }
    }
}

// MARK: - Small

private struct TodaySmall: View {
    let entry: TodayEntry
    let look: WidgetLook

    var body: some View {
        let model = entry.model
        let count = model.due.count + model.yours.count
        let hide = entry.hideOnLockScreen
        VStack(alignment: .leading, spacing: 3) {
            WidgetSectionLabel(look: look, text: TodayWidgetCopy.title)
            if count == 0 && model.next == nil {
                Spacer(minLength: 0)
                Text(TodayWidgetCopy.nothingDue).font(look.font(15, weight: .semibold)).foregroundStyle(look.text)
                Spacer(minLength: 0)
            } else {
                Text("\(count)").font(look.countFont(26)).widgetAccentable().foregroundStyle(look.text)
                Text(TodayWidgetCopy.summary(due: model.due.count, yours: model.yours.count))
                    .font(look.font(12)).foregroundStyle(look.secondaryText).lineLimit(1).minimumScaleFactor(0.8)
                Spacer(minLength: 0)
                if let next = model.next {
                    Text("\(TodayWidgetCopy.next): \(next.planName) \(next.startText)")
                        .font(look.font(11)).foregroundStyle(look.secondaryText).lineLimit(2)
                        .privacySensitive(hide)
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .accessibilityElement(children: .combine)
        .widgetURL(URL(string: "clearlist://"))
    }
}

// MARK: - Medium

private struct TodayMedium: View {
    let entry: TodayEntry
    let look: WidgetLook

    var body: some View {
        let model = entry.model
        let hide = entry.hideOnLockScreen
        let rows = Array((model.due + model.yours).prefix(3))
        HStack(alignment: .top, spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                if let next = model.next {
                    WidgetSectionLabel(look: look, text: TodayWidgetCopy.next)
                    TodayNextRow(look: look, plan: next, date: entry.date, hide: hide)
                } else {
                    WidgetSectionLabel(look: look, text: TodayWidgetCopy.title)
                }
                if rows.isEmpty {
                    if model.next == nil {
                        Text(TodayWidgetCopy.nothingDue).font(look.font(13)).foregroundStyle(look.secondaryText)
                    }
                } else {
                    ForEach(Array(rows.enumerated()), id: \.element.key) { index, row in
                        if index > 0 { WidgetRowSeparator(look: look) }
                        TodayItemRow(look: look, row: row, hide: hide, tick: false)
                    }
                }
                Spacer(minLength: 0)
            }
            .frame(maxWidth: .infinity, alignment: .topLeading)
            if !model.shopping.isEmpty {
                VStack(alignment: .leading, spacing: 2) {
                    WidgetSectionLabel(look: look, text: TodayWidgetCopy.shopping)
                    ForEach(Array(model.shopping.prefix(3)), id: \.id) { list in
                        WidgetListLinkRow(look: look, emoji: list.emoji, name: list.name, accentColorHex: list.accentColorHex,
                                          left: ListWidgetModel.left(list), url: list.deepLink, hide: hide)
                    }
                    Spacer(minLength: 0)
                }
                .frame(maxWidth: .infinity, alignment: .topLeading)
            }
        }
        .widgetURL(URL(string: "clearlist://"))
    }
}

// MARK: - Large

private struct TodayLarge: View {
    let entry: TodayEntry
    let look: WidgetLook

    var body: some View {
        let model = entry.model
        let hide = entry.hideOnLockScreen
        VStack(alignment: .leading, spacing: 3) {
            if model.isEmpty {
                WidgetEmptyLine(look: look, text: TodayWidgetCopy.nothingDue, symbol: "checkmark.circle")
            } else {
                if let next = model.next {
                    WidgetSectionLabel(look: look, text: TodayWidgetCopy.next)
                    TodayNextRow(look: look, plan: next, date: entry.date, hide: hide)
                }
                section(TodayWidgetCopy.due, rows: Array(model.due.prefix(look.isCompact ? 8 : 5)), hide: hide)
                section(TodayWidgetCopy.yours, rows: Array(model.yours.prefix(look.isCompact ? 5 : 3)), hide: hide)
                if !model.shopping.isEmpty {
                    WidgetSectionLabel(look: look, text: TodayWidgetCopy.shopping).padding(.top, 2)
                    ForEach(Array(model.shopping.prefix(3)), id: \.id) { list in
                        WidgetListLinkRow(look: look, emoji: list.emoji, name: list.name, accentColorHex: list.accentColorHex,
                                          left: ListWidgetModel.left(list), url: list.deepLink, hide: hide)
                    }
                }
                Spacer(minLength: 0)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .widgetURL(URL(string: "clearlist://"))
    }

    @ViewBuilder
    private func section(_ title: String, rows: [WidgetListedItem], hide: Bool) -> some View {
        if !rows.isEmpty {
            WidgetSectionLabel(look: look, text: title).padding(.top, 2)
            ForEach(Array(rows.enumerated()), id: \.element.key) { index, row in
                if index > 0 { WidgetRowSeparator(look: look) }
                TodayItemRow(look: look, row: row, hide: hide, tick: true)
            }
        }
    }
}

// MARK: - Rows

/// The next stop: its emoji, name and the phase words with a timer. A tap opens the plan's day.
private struct TodayNextRow: View {
    let look: WidgetLook
    let plan: NowNextEntry
    let date: Date
    let hide: Bool

    var body: some View {
        let row = HStack(spacing: 6) {
            Text(plan.tripEmoji).font(.system(size: look.pt(14, compact: 12))).privacySensitive(hide)
            Text(plan.planName).font(look.font(look.pt(13, compact: 12), weight: .semibold)).foregroundStyle(look.text)
                .lineLimit(1).privacySensitive(hide)
            Spacer(minLength: 4)
            WidgetPhaseText(plan: plan, date: date)
                .font(look.font(look.pt(11, compact: 10))).foregroundStyle(look.accentText).widgetAccentable().lineLimit(1)
        }
        .padding(.vertical, look.pt(3, compact: 1.5))
        .contentShape(Rectangle())
        if let link = plan.link {
            Link(destination: link) { row }
        } else {
            row
        }
    }
}

/// A due or yours item. With `tick`, the glyph is a button where a tap does something (the List widget's rule); the text
/// is a link to the item's list.
private struct TodayItemRow: View {
    let look: WidgetLook
    let row: WidgetListedItem
    let hide: Bool
    let tick: Bool

    var body: some View {
        let item = row.item
        HStack(spacing: 8) {
            glyph
            Link(destination: row.list.deepLink) {
                HStack(spacing: 6) {
                    Text(item.emoji).font(.system(size: look.pt(14, compact: 12))).privacySensitive(hide)
                    Text(item.name).font(look.font(look.pt(13, compact: 12))).foregroundStyle(look.text)
                        .lineLimit(1).privacySensitive(hide)
                    Spacer(minLength: 4)
                    if let chip = ListWidgetModel.assigneeChip(item) {
                        WidgetChip(look: look, text: chip).privacySensitive(hide)
                    } else {
                        Text(row.list.emoji).font(.system(size: 11)).privacySensitive(hide)
                    }
                }
                .contentShape(Rectangle())
            }
        }
        .padding(.vertical, look.pt(2, compact: 1))
        .accessibilityElement(children: .contain)
    }

    @ViewBuilder private var glyph: some View {
        let item = row.item
        let state: WidgetCheckbox.State = item.isPending == true ? .pending : (ToggleItemIntent.tapIsOffered(item) ? .unticked : .refused)
        let box = WidgetCheckbox(look: look, state: state, size: look.pt(15, compact: 13))
        if tick, row.list.allowsChanges, ToggleItemIntent.tapIsOffered(item) {
            Button(intent: ToggleItemIntent(listID: row.list.id, itemID: item.id, isChecked: item.isChecked,
                                            accountScope: row.list.accountScope ?? "")) { box }
                .buttonStyle(.plain)
                .accessibilityLabel("\(item.emoji) \(item.name)")
                .accessibilityHint("Collects it")
        } else {
            box
        }
    }
}

// MARK: - Lock Screen

/// Rectangular: "3 due · 2 yours", then the next stop.
private struct TodayRectangular: View {
    let entry: TodayEntry
    let look: WidgetLook

    var body: some View {
        let model = entry.model
        let hide = entry.hideOnLockScreen
        VStack(alignment: .leading, spacing: 1) {
            Text(TodayWidgetCopy.title).font(.headline).widgetAccentable()
            let summary = TodayWidgetCopy.summary(due: model.due.count, yours: model.yours.count)
            Text(summary.isEmpty ? TodayWidgetCopy.nothingDue : summary).font(.body).lineLimit(1)
            if let next = model.next {
                Text("\(next.planName) \(next.startText)").font(.caption).lineLimit(1).privacySensitive(hide)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .widgetURL(URL(string: "clearlist://"))
    }
}

// MARK: - Previews

extension TodayModel {
    /// A busy day: the next stop, two due, one yours, two grocery lists.
    static var preview: TodayModel {
        var shared = WidgetListSnapshot.previewShared
        let soon = Date.now.addingTimeInterval(3_600)
        shared.items = shared.items.enumerated().map { index, item in
            var item = item
            if index == 0 { item.dueAt = soon }
            if index == 4 { item.dueAt = soon.addingTimeInterval(7_200) }
            return item
        }
        var groceries = WidgetListSnapshot.sampleData
        groceries.accountScope = "preview"
        var more = groceries
        more = WidgetListSnapshot(id: "preview-2", name: "Market", emoji: "🥕", accentColorHex: "#FF9500", isPinned: false,
                                  items: groceries.items.prefix(3).map { $0 }, accountScope: "preview", isReadOnly: false)
        more.listType = "grocery"; more.canAdd = true
        return TodayModel.make(lists: [shared, groceries, more], nowNext: [TripNowNextProvider.sample], groceryID: groceries.id, now: .now)
    }

    static var previewEmpty: TodayModel {
        TodayModel(next: nil, due: [], yours: [], shopping: [])
    }
}

private extension TodayEntry {
    static func sample(_ style: WidgetStyleChoice, _ model: TodayModel = .preview, hide: Bool = false) -> TodayEntry {
        TodayEntry(date: .now, model: model, style: style, appStyleRaw: nil, hideOnLockScreen: hide)
    }
}

#Preview("Native small", as: .systemSmall) { TodayWidget() } timeline: { TodayEntry.sample(.native) }
#Preview("Native medium", as: .systemMedium) { TodayWidget() } timeline: { TodayEntry.sample(.native) }
#Preview("Native large", as: .systemLarge) { TodayWidget() } timeline: { TodayEntry.sample(.native) }
#Preview("Native rectangular", as: .accessoryRectangular) { TodayWidget() } timeline: { TodayEntry.sample(.native) }
#Preview("Ledger small", as: .systemSmall) { TodayWidget() } timeline: { TodayEntry.sample(.ledger) }
#Preview("Ledger medium", as: .systemMedium) { TodayWidget() } timeline: { TodayEntry.sample(.ledger) }
#Preview("Ledger large", as: .systemLarge) { TodayWidget() } timeline: { TodayEntry.sample(.ledger) }
#Preview("Tint small", as: .systemSmall) { TodayWidget() } timeline: { TodayEntry.sample(.tint) }
#Preview("Tint medium", as: .systemMedium) { TodayWidget() } timeline: { TodayEntry.sample(.tint) }
#Preview("Tint large", as: .systemLarge) { TodayWidget() } timeline: { TodayEntry.sample(.tint) }
#Preview("Soft small", as: .systemSmall) { TodayWidget() } timeline: { TodayEntry.sample(.soft) }
#Preview("Soft medium", as: .systemMedium) { TodayWidget() } timeline: { TodayEntry.sample(.soft) }
#Preview("Soft large", as: .systemLarge) { TodayWidget() } timeline: { TodayEntry.sample(.soft) }
#Preview("Compact small", as: .systemSmall) { TodayWidget() } timeline: { TodayEntry.sample(.compact) }
#Preview("Compact medium", as: .systemMedium) { TodayWidget() } timeline: { TodayEntry.sample(.compact) }
#Preview("Compact large", as: .systemLarge) { TodayWidget() } timeline: { TodayEntry.sample(.compact) }
#Preview("Empty small", as: .systemSmall) { TodayWidget() } timeline: { TodayEntry.sample(.native, .previewEmpty) }
#Preview("Empty large", as: .systemLarge) { TodayWidget() } timeline: { TodayEntry.sample(.soft, .previewEmpty) }
#Preview("Hidden medium", as: .systemMedium) { TodayWidget() } timeline: { TodayEntry.sample(.native, hide: true) }
#Preview("Hidden rectangular", as: .accessoryRectangular) { TodayWidget() } timeline: { TodayEntry.sample(.native, hide: true) }
