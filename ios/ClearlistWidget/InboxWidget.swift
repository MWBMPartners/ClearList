//
//  InboxWidget.swift
//  ClearlistWidget
//
//  The Smart Inbox widget (docs/widgets/DESIGN.md §5.5, W26). It is content-free by construction: the App Group holds a
//  count and a flag (`WidgetInboxSnapshot`) and nothing else, so no sender, subject, merchant or item can appear here.
//  Small, plus the Lock Screen's circular and inline families. "Review" opens the inbox.
//

import WidgetKit
import SwiftUI
import AppIntents

struct InboxWidgetEntry: TimelineEntry {
    let date: Date
    /// Nil until the app has written one.
    let snapshot: WidgetInboxSnapshot?
    var style: WidgetStyleChoice = .matchApp
    var appStyleRaw: String? = nil
}

struct InboxProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> InboxWidgetEntry {
        InboxWidgetEntry(date: .now, snapshot: WidgetInboxSnapshot(count: 3, enabled: true))
    }

    func snapshot(for configuration: WidgetLookConfigurationIntent, in context: Context) async -> InboxWidgetEntry {
        context.isPreview ? styled(placeholder(in: context), configuration) : entry(configuration)
    }

    func timeline(for configuration: WidgetLookConfigurationIntent, in context: Context) async -> Timeline<InboxWidgetEntry> {
        Timeline(entries: [entry(configuration)], policy: .after(Date.now.addingTimeInterval(WidgetTimelines.refresh)))
    }

    private func entry(_ configuration: WidgetLookConfigurationIntent) -> InboxWidgetEntry {
        styled(InboxWidgetEntry(date: .now, snapshot: AppGroupService.readWidgetInbox()), configuration)
    }

    private func styled(_ entry: InboxWidgetEntry, _ configuration: WidgetLookConfigurationIntent) -> InboxWidgetEntry {
        var entry = entry
        entry.style = configuration.style.choice
        entry.appStyleRaw = AppGroupService.readWidgetStyleRaw()
        return entry
    }
}

struct InboxWidget: Widget {
    let kind = WidgetKinds.inbox

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: kind, intent: WidgetLookConfigurationIntent.self, provider: InboxProvider()) { entry in
            InboxWidgetEntryView(entry: entry)
        }
        // OWNER REVIEW: the name and description (docs/widgets/DESIGN.md §4.8).
        .configurationDisplayName("Smart Inbox")
        .description("How many items need you.")
        .supportedFamilies([.systemSmall, .accessoryCircular, .accessoryInline])
    }
}

/// OWNER REVIEW: the Inbox widget's own words. None of them promises anything.
enum InboxWidgetCopy {
    static let title = "Smart Inbox"
    static let review = "Review"
}

private let inboxURL = DeepLinkRoute.inbox.url ?? URL(string: "clearlist://")!

struct InboxWidgetEntryView: View {
    let entry: InboxWidgetEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        WidgetStyled(option: entry.style, appStyleRaw: entry.appStyleRaw, listHex: "#5856D6") { look in
            InboxWidgetContent(entry: entry, family: family, look: look)
        }
    }
}

/// The widget for one family and look. The entry view and the in-app gallery both draw through this.
struct InboxWidgetContent: View {
    let entry: InboxWidgetEntry
    let family: WidgetFamily
    let look: WidgetLook

    private var count: Int { entry.snapshot?.enabled == true ? max(entry.snapshot?.count ?? 0, 0) : 0 }
    private var sentence: String { InboxWidgetModel.text(entry.snapshot) }

    var body: some View {
        switch family {
        case .accessoryCircular:
            VStack(spacing: 0) {
                Image(systemName: "tray").font(.system(size: 14)).widgetAccentable()
                Text(count > 99 ? "99+" : "\(count)").font(.system(size: 20, weight: .semibold, design: .rounded)).minimumScaleFactor(0.6)
            }
            .widgetURL(inboxURL)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(sentence)
        case .accessoryInline:
            Text(sentence).widgetURL(inboxURL)
        default:
            small
        }
    }

    private var small: some View {
        VStack(alignment: .leading, spacing: 4) {
            WidgetSectionLabel(look: look, text: InboxWidgetCopy.title)
            Text("\(count)").font(look.countFont(34)).foregroundStyle(look.text).widgetAccentable()
            Text(sentence).font(look.font(12)).foregroundStyle(look.secondaryText).lineLimit(2)
            Spacer(minLength: 0)
            if count > 0 {
                Text(InboxWidgetCopy.review)
                    .font(look.font(12, weight: .semibold))
                    .foregroundStyle(look.style == .tint && look.fills ? look.list.widgetFill : look.text)
                    .padding(.horizontal, 12).padding(.vertical, 5)
                    .background(look.fills ? (look.style == .tint ? Color.white : look.theme.field) : Color.primary.opacity(0.12), in: Capsule())
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .accessibilityElement(children: .combine)
        .widgetURL(inboxURL)
    }
}

// MARK: - Previews

private extension InboxWidgetEntry {
    static func sample(_ style: WidgetStyleChoice, count: Int = 3, enabled: Bool = true) -> InboxWidgetEntry {
        InboxWidgetEntry(date: .now, snapshot: WidgetInboxSnapshot(count: count, enabled: enabled), style: style)
    }
}

#Preview("Native small", as: .systemSmall) { InboxWidget() } timeline: { InboxWidgetEntry.sample(.native) }
#Preview("Ledger small", as: .systemSmall) { InboxWidget() } timeline: { InboxWidgetEntry.sample(.ledger) }
#Preview("Tint small", as: .systemSmall) { InboxWidget() } timeline: { InboxWidgetEntry.sample(.tint) }
#Preview("Soft small", as: .systemSmall) { InboxWidget() } timeline: { InboxWidgetEntry.sample(.soft) }
#Preview("Compact small", as: .systemSmall) { InboxWidget() } timeline: { InboxWidgetEntry.sample(.compact) }
#Preview("Nothing small", as: .systemSmall) { InboxWidget() } timeline: { InboxWidgetEntry.sample(.native, count: 0) }
#Preview("Off small", as: .systemSmall) { InboxWidget() } timeline: { InboxWidgetEntry.sample(.soft, enabled: false) }
#Preview("Circular", as: .accessoryCircular) { InboxWidget() } timeline: { InboxWidgetEntry.sample(.native) }
#Preview("Inline", as: .accessoryInline) { InboxWidget() } timeline: { InboxWidgetEntry.sample(.native) }
