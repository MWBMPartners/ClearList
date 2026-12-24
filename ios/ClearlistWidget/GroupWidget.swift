//
//  GroupWidget.swift
//  ClearlistWidget
//
//  The Group widget (docs/widgets/DESIGN.md §5.3): a group's lists with what is left in each. A row opens its list; the
//  widget opens the group's page. The content is `GroupWidgetModel`. Group names come only from `clearlist.widgetGroups`
//  (W13), which a list-only member's device never holds, so such a person sees the empty state and no name.
//

import WidgetKit
import SwiftUI
import AppIntents

// MARK: - Entry and provider

struct GroupEntry: TimelineEntry {
    let date: Date
    /// Nil when the account has no readable group.
    let group: WidgetGroupSnapshot?
    let model: GroupWidgetModel
    var style: WidgetStyleChoice = .matchApp
    var appStyleRaw: String? = nil
    var hideOnLockScreen: Bool = false

    /// What the group's lists are ticked to, as one ring.
    var progress: Double {
        let total = model.rows.reduce(0) { $0 + $1.total }
        return total > 0 ? Double(total - model.totalLeft) / Double(total) : 0
    }
}

struct GroupProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> GroupEntry { .preview(.matchApp) }

    func snapshot(for configuration: SelectGroupIntent, in context: Context) async -> GroupEntry {
        context.isPreview ? styled(.preview(.matchApp), configuration) : entry(configuration)
    }

    func timeline(for configuration: SelectGroupIntent, in context: Context) async -> Timeline<GroupEntry> {
        Timeline(entries: [entry(configuration)], policy: .after(Date.now.addingTimeInterval(WidgetTimelines.refresh)))
    }

    private func entry(_ configuration: SelectGroupIntent) -> GroupEntry {
        let groups = AppGroupService.readWidgetGroups()
        let group = groups.first { $0.id == configuration.group?.id } ?? groups.first
        let model = group.map { GroupWidgetModel.make(group: $0, lists: AppGroupService.readWidgetData()) } ?? GroupWidgetModel(rows: [], totalLeft: 0)
        return styled(GroupEntry(date: .now, group: group, model: model), configuration)
    }

    private func styled(_ entry: GroupEntry, _ configuration: SelectGroupIntent) -> GroupEntry {
        var entry = entry
        entry.style = configuration.style.choice
        entry.appStyleRaw = AppGroupService.readWidgetStyleRaw()
        entry.hideOnLockScreen = configuration.hideOnLockScreen
        return entry
    }
}

// MARK: - Widget

struct GroupWidget: Widget {
    let kind = WidgetKinds.group

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: kind, intent: SelectGroupIntent.self, provider: GroupProvider()) { entry in
            GroupWidgetEntryView(entry: entry)
        }
        // OWNER REVIEW: the name and description (docs/widgets/DESIGN.md §4.8).
        .configurationDisplayName("Folder")
        .description("A folder's lists and what's left.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

/// OWNER REVIEW: Group's own words. None of them promises anything.
enum GroupWidgetCopy {
    static let noGroups = "Make a folder in ClearList to see it here"
    static let noLists = "No lists in this folder yet"
}

struct GroupWidgetEntryView: View {
    let entry: GroupEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        WidgetStyled(option: entry.style, appStyleRaw: entry.appStyleRaw, listHex: entry.group?.accentColorHex ?? "#5856D6") { look in
            GroupWidgetContent(entry: entry, family: family, look: look)
        }
    }
}

/// The widget for one family and look. The entry view and the in-app gallery both draw through this.
struct GroupWidgetContent: View {
    let entry: GroupEntry
    let family: WidgetFamily
    let look: WidgetLook

    var body: some View {
        if let group = entry.group {
            switch family {
            case .systemMedium: rows(group, limit: look.isCompact ? 5 : 4, large: false)
            case .systemLarge: rows(group, limit: look.isCompact ? 12 : 8, large: true)
            default: small(group)
            }
        } else {
            WidgetEmptyLine(look: look, text: GroupWidgetCopy.noGroups, symbol: "rectangle.stack")
        }
    }

    private var link: URL { URL(string: "clearlist://")! }
    private func groupURL(_ group: WidgetGroupSnapshot) -> URL { DeepLinkRoute.group(id: group.id.lowercased()).url ?? link }

    private func small(_ group: WidgetGroupSnapshot) -> some View {
        let hide = entry.hideOnLockScreen
        return VStack(spacing: 8) {
            WidgetRing(look: look, progress: entry.progress, diameter: look.pt(76, compact: 70), lineWidth: look.smallRingStroke) {
                VStack(spacing: 0) {
                    Text("\(entry.model.totalLeft)").font(look.countFont(look.pt(22, compact: 20))).widgetAccentable()
                    Text("left").font(look.font(10, weight: .medium)).foregroundStyle(look.secondaryText)
                }
            }
            HStack(spacing: 4) {
                if let marker = look.markerSize {
                    Circle().fill(look.markerColor).frame(width: marker, height: marker).widgetAccentable()
                }
                Text(group.emoji).font(.system(size: 13)).privacySensitive(hide)
                Text(group.name).font(look.font(12, weight: .semibold)).lineLimit(1).privacySensitive(hide)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(group.emoji) \(group.name), \(ListWidgetModel.leftText(entry.model.totalLeft))")
        .widgetURL(groupURL(group))
    }

    private func rows(_ group: WidgetGroupSnapshot, limit: Int, large: Bool) -> some View {
        let hide = entry.hideOnLockScreen
        return VStack(alignment: .leading, spacing: 0) {
            WidgetHeader(look: look, emoji: group.emoji, name: group.name, emojiSize: large ? 17 : 15,
                         nameSize: look.pt(large ? 17 : 15, compact: large ? 15 : 13),
                         spoken: "\(group.emoji) \(group.name), \(ListWidgetModel.leftText(entry.model.totalLeft))", hideName: hide) {
                Text(ListWidgetModel.leftText(entry.model.totalLeft))
                    .font(look.countFont(large ? 13 : 12)).foregroundStyle(look.secondaryText).widgetAccentable().lineLimit(1)
            } action: { EmptyView() }
            .frame(height: large ? 26 : 22)
            .padding(.bottom, 5)
            WidgetHeaderRule(look: look).padding(.bottom, 5)
            if entry.model.rows.isEmpty {
                Text(GroupWidgetCopy.noLists).font(look.font(13)).foregroundStyle(look.secondaryText)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                WidgetPanel(look: look) {
                    VStack(spacing: 0) {
                        ForEach(Array(entry.model.rows.prefix(limit).enumerated()), id: \.element.listID) { index, row in
                            if index > 0 { WidgetRowSeparator(look: look) }
                            WidgetListLinkRow(look: look, emoji: row.emoji, name: row.name, accentColorHex: row.accentColorHex,
                                              left: row.left, url: widgetListURL(row.listID), hide: hide,
                                              progress: row.total > 0 ? Double(row.total - row.left) / Double(row.total) : 0)
                        }
                    }
                }
                Spacer(minLength: 0)
            }
        }
        .widgetURL(groupURL(group))
    }
}

// MARK: - Previews

extension GroupEntry {
    static func preview(_ style: WidgetStyleChoice, hide: Bool = false, empty: Bool = false) -> GroupEntry {
        if empty { return GroupEntry(date: .now, group: nil, model: GroupWidgetModel(rows: [], totalLeft: 0), style: style) }
        let rows = [
            GroupWidgetModel.Row(listID: "1", emoji: "🛒", name: "Groceries", accentColorHex: "#34C759", left: 5, total: 8),
            GroupWidgetModel.Row(listID: "2", emoji: "🎂", name: "Party food", accentColorHex: "#FF2D55", left: 3, total: 6),
            GroupWidgetModel.Row(listID: "3", emoji: "🎈", name: "Decorations", accentColorHex: "#FF9500", left: 0, total: 4),
            GroupWidgetModel.Row(listID: "4", emoji: "🎁", name: "Presents", accentColorHex: "#5856D6", left: 2, total: 2),
            GroupWidgetModel.Row(listID: "5", emoji: "📋", name: "Guests", accentColorHex: "#007AFF", left: 1, total: 12),
        ]
        let group = WidgetGroupSnapshot(id: "g", name: "Birthday weekend", emoji: "🎉", accentColorHex: "#FF2D55", listIDs: rows.map(\.listID))
        return GroupEntry(date: .now, group: group, model: GroupWidgetModel(rows: rows, totalLeft: rows.reduce(0) { $0 + $1.left }),
                          style: style, hideOnLockScreen: hide)
    }
}

#Preview("Native small", as: .systemSmall) { GroupWidget() } timeline: { GroupEntry.preview(.native) }
#Preview("Native medium", as: .systemMedium) { GroupWidget() } timeline: { GroupEntry.preview(.native) }
#Preview("Native large", as: .systemLarge) { GroupWidget() } timeline: { GroupEntry.preview(.native) }
#Preview("Ledger small", as: .systemSmall) { GroupWidget() } timeline: { GroupEntry.preview(.ledger) }
#Preview("Ledger medium", as: .systemMedium) { GroupWidget() } timeline: { GroupEntry.preview(.ledger) }
#Preview("Ledger large", as: .systemLarge) { GroupWidget() } timeline: { GroupEntry.preview(.ledger) }
#Preview("Tint small", as: .systemSmall) { GroupWidget() } timeline: { GroupEntry.preview(.tint) }
#Preview("Tint medium", as: .systemMedium) { GroupWidget() } timeline: { GroupEntry.preview(.tint) }
#Preview("Tint large", as: .systemLarge) { GroupWidget() } timeline: { GroupEntry.preview(.tint) }
#Preview("Soft small", as: .systemSmall) { GroupWidget() } timeline: { GroupEntry.preview(.soft) }
#Preview("Soft medium", as: .systemMedium) { GroupWidget() } timeline: { GroupEntry.preview(.soft) }
#Preview("Soft large", as: .systemLarge) { GroupWidget() } timeline: { GroupEntry.preview(.soft) }
#Preview("Compact small", as: .systemSmall) { GroupWidget() } timeline: { GroupEntry.preview(.compact) }
#Preview("Compact medium", as: .systemMedium) { GroupWidget() } timeline: { GroupEntry.preview(.compact) }
#Preview("Compact large", as: .systemLarge) { GroupWidget() } timeline: { GroupEntry.preview(.compact) }
#Preview("No group small", as: .systemSmall) { GroupWidget() } timeline: { GroupEntry.preview(.native, empty: true) }
#Preview("No group medium", as: .systemMedium) { GroupWidget() } timeline: { GroupEntry.preview(.soft, empty: true) }
#Preview("Hidden medium", as: .systemMedium) { GroupWidget() } timeline: { GroupEntry.preview(.native, hide: true) }
