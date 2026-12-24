//
//  UtilitiesWidgetGallery.swift
//  Clearlist
//
//  Debug builds only: `-ClearlistGallery widgets` draws every widget at each of its families' point sizes, in the style
//  `-ClearlistStyle` picks (`-clearlist.colorScheme` for light and dark), over the app's own sample values with no
//  server (docs/widgets/DESIGN.md §11.1; docs/STYLE_COVERAGE.md rows 30-34). The widget views take `family` and `look`
//  as parameters, so the same views the widgets draw are drawn here. A person looks at the images the UI test
//  attaches; nothing compares them (W43).
//
//  Controls are not drawn: the system draws them.
//

#if DEBUG
import SwiftUI
import WidgetKit

enum WidgetGallery {
    static let key = "widgets"
    /// The sections, top to bottom: the identifier `widget-gallery-<name>` and the title.
    static let widgets: [(name: String, title: String)] = [
        ("list", "List"), ("today", "Today"), ("group", "Folder"), ("chores", "Chores"), ("inbox", "Smart Inbox"),
        ("activities", "Live Activities"),
    ]

    /// A family's size in points (§11.1).
    static func size(_ family: WidgetFamily) -> CGSize {
        switch family {
        case .systemSmall: return CGSize(width: 170, height: 170)
        case .systemMedium: return CGSize(width: 364, height: 170)
        case .systemLarge: return CGSize(width: 364, height: 382)
        case .accessoryCircular: return CGSize(width: 72, height: 72)
        case .accessoryRectangular: return CGSize(width: 172, height: 76)
        case .accessoryInline: return CGSize(width: 234, height: 26)
        default: return CGSize(width: 170, height: 170)
        }
    }

    static func isAccessory(_ family: WidgetFamily) -> Bool {
        [.accessoryCircular, .accessoryRectangular, .accessoryInline].contains(family)
    }
}

/// One widget view at its family's size, in the app's current style.
private struct WidgetGalleryTile<Content: View>: View {
    let id: String
    let family: WidgetFamily
    let listHex: String
    @ViewBuilder let content: (WidgetLook) -> Content

    var body: some View {
        let size = WidgetGallery.size(family)
        let accessory = WidgetGallery.isAccessory(family)
        let look = WidgetLook(option: .matchApp, appStyleRaw: Theme.current.style.rawValue, listHex: listHex,
                              context: .init(isFullColor: true, showsContainerBackground: true, isAccessory: accessory))
        content(look)
            .foregroundStyle(look.text)
            .padding(accessory ? 0 : 16)
            .frame(width: size.width, height: size.height)
            .background(accessory ? AnyShapeStyle(Color.gray.opacity(0.25)) : look.container,
                        in: RoundedRectangle(cornerRadius: accessory ? 12 : 24, style: .continuous))
            .clipShape(RoundedRectangle(cornerRadius: accessory ? 12 : 24, style: .continuous))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier(id)
    }
}

/// A Live Activity's Lock Screen card on its container, as the Lock Screen draws it (about 364 pt wide).
private struct ActivityGalleryTile<Content: View>: View {
    let id: String
    let look: WidgetLook
    @ViewBuilder let content: Content

    var body: some View {
        content
            .frame(width: 364)
            .background(look.activityTint, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
            .accessibilityElement(children: .contain)
            .accessibilityIdentifier(id)
    }
}

struct WidgetGalleryScreen: View {
    private let list = WidgetListSnapshot.previewShared
    private let today = TodayModel.preview

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 28) {
                section("list") {
                    ForEach([WidgetFamily.systemSmall, .systemMedium, .systemLarge, .accessoryCircular, .accessoryRectangular, .accessoryInline], id: \.self) { family in
                        WidgetGalleryTile(id: "widget-gallery-list-\(family.name)", family: family, listHex: list.accentColorHex) { look in
                            ListWidgetContent(entry: ClearlistEntry(date: .now, snapshot: list), family: family, look: look)
                        }
                    }
                }
                section("today") {
                    ForEach([WidgetFamily.systemSmall, .systemMedium, .systemLarge, .accessoryRectangular], id: \.self) { family in
                        let entry = TodayEntry(date: .now, model: today)
                        WidgetGalleryTile(id: "widget-gallery-today-\(family.name)", family: family, listHex: entry.accentHex) { look in
                            TodayWidgetContent(entry: entry, family: family, look: look)
                        }
                    }
                }
                section("group") {
                    ForEach([WidgetFamily.systemSmall, .systemMedium, .systemLarge], id: \.self) { family in
                        let entry = GroupEntry.preview(.matchApp)
                        WidgetGalleryTile(id: "widget-gallery-group-\(family.name)", family: family, listHex: entry.group?.accentColorHex ?? "#5856D6") { look in
                            GroupWidgetContent(entry: entry, family: family, look: look)
                        }
                    }
                }
                section("chores") {
                    ForEach([WidgetFamily.systemSmall, .systemMedium, .systemLarge], id: \.self) { family in
                        let parent = ChoresEntry(date: .now, model: .previewApprovals, notice: family == .systemMedium ? CompanionReviewSupport.failedNotice : nil)
                        let child = ChoresEntry(date: .now, model: .previewMine)
                        WidgetGalleryTile(id: "widget-gallery-chores-approve-\(family.name)", family: family, listHex: parent.accentHex) { look in
                            ChoresWidgetContent(entry: parent, family: family, look: look)
                        }
                        WidgetGalleryTile(id: "widget-gallery-chores-mine-\(family.name)", family: family, listHex: child.accentHex) { look in
                            ChoresWidgetContent(entry: child, family: family, look: look)
                        }
                    }
                }
                section("inbox") {
                    ForEach([WidgetFamily.systemSmall, .accessoryCircular, .accessoryInline], id: \.self) { family in
                        let entry = InboxWidgetEntry(date: .now, snapshot: WidgetInboxSnapshot(count: 3, enabled: true))
                        WidgetGalleryTile(id: "widget-gallery-inbox-\(family.name)", family: family, listHex: "#5856D6") { look in
                            InboxWidgetContent(entry: entry, family: family, look: look)
                        }
                    }
                }
                section("activities") { activities }
            }
            .padding(16)
        }
        .accessibilityIdentifier("widget-gallery")
        .navigationTitle("Widgets")
    }

    /// The Live Activities' Lock Screen cards and the island, in the app's current style (§6, W31).
    @ViewBuilder private var activities: some View {
        let styleRaw = Theme.current.style.rawValue
        let shopping = WidgetLook.activity(listHex: ShoppingActivityAttributes.preview.accentColorHex, appStyleRaw: styleRaw)
        let trip = WidgetLook.activity(listHex: TripNowNextAttributes.preview.accentColorHex, appStyleRaw: styleRaw)
        let event = WidgetLook.activity(listHex: EventCountdownAttributes.preview.accentColorHex, appStyleRaw: styleRaw)
        ActivityGalleryTile(id: "widget-gallery-activities-shopping", look: shopping) {
            ShoppingCardView(attributes: .preview, state: .nextUp, look: shopping)
        }
        ActivityGalleryTile(id: "widget-gallery-activities-shopping-done", look: shopping) {
            ShoppingCardView(attributes: .preview, state: .allCollected, look: shopping)
        }
        ActivityGalleryTile(id: "widget-gallery-activities-trip", look: trip) {
            TripCardView(attributes: .preview, state: .sample, look: trip)
        }
        ActivityGalleryTile(id: "widget-gallery-activities-event", look: event) {
            EventCountdownCardView(attributes: .preview, state: .sample, look: event)
        }
        IslandSample(attributes: .preview, state: .nextUp,
                     look: .island(listHex: ShoppingActivityAttributes.preview.accentColorHex, appStyleRaw: styleRaw))
            .accessibilityIdentifier("widget-gallery-activities-island")
    }

    private func section<Content: View>(_ name: String, @ViewBuilder _ tiles: () -> Content) -> some View {
        let title = WidgetGallery.widgets.first { $0.name == name }?.title ?? name
        return VStack(alignment: .leading, spacing: 12) {
            Text(title).font(.title2.bold()).accessibilityIdentifier("widget-gallery-\(name)").accessibilityAddTraits(.isHeader)
            tiles()
        }
    }
}

private extension WidgetFamily {
    /// A short stable name for an accessibility identifier.
    var name: String {
        switch self {
        case .systemSmall: return "small"
        case .systemMedium: return "medium"
        case .systemLarge: return "large"
        case .accessoryCircular: return "circular"
        case .accessoryRectangular: return "rectangular"
        case .accessoryInline: return "inline"
        default: return "other"
        }
    }
}
#endif
