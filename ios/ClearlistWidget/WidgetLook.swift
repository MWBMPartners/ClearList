//
//  WidgetLook.swift
//  ClearlistWidget
//
//  How a widget looks in each of the five styles: the `WidgetStyleOption` a person picks in the edit menu, and
//  `WidgetLook`, the palette, type and shapes of docs/widgets/DESIGN.md §3 as SwiftUI values. Every colour comes
//  from the app's own tokens (`Theme`, `ListColors`), so a light/dark pair is already built in; the one rule that
//  turns a style plus a rendering context into a `Look` is the pure `WidgetStyleResolver` (W4).
//

import SwiftUI
import WidgetKit
import AppIntents

// MARK: - The "Style" option

/// A widget's "Style" parameter (W3). OWNER REVIEW: the names.
enum WidgetStyleOption: String, AppEnum {
    case matchApp, native, ledger, tint, soft, compact

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Style"
    static let caseDisplayRepresentations: [WidgetStyleOption: DisplayRepresentation] = [
        .matchApp: "Match App",
        .native: "Native",
        .ledger: "Ledger",
        .tint: "Tint",
        .soft: "Soft",
        .compact: "Compact",
    ]

    var choice: WidgetStyleChoice { WidgetStyleChoice(rawValue: rawValue) ?? .matchApp }
}

/// The configuration of widgets that have nothing else to choose (Now and Next): the shared "Style" and "Hide on
/// Lock Screen" parameters of W3. `hideOnLockScreen` is stored now; the redaction itself arrives with phase 2 (W25).
struct WidgetLookConfigurationIntent: WidgetConfigurationIntent {
    static let title: LocalizedStringResource = "Style"
    static let description = IntentDescription("Choose how the widget looks.")

    // OWNER REVIEW: the option titles.
    @Parameter(title: "Style", default: .matchApp)
    var style: WidgetStyleOption

    @Parameter(title: "Hide on Lock Screen", default: false)
    var hideOnLockScreen: Bool
}

// MARK: - The look

struct WidgetLook {
    let style: AppStyle
    /// False in the tinted and clear Home Screen, StandBy without a background and accessory families (W4):
    /// every fill goes, text is `.primary` and `.secondary`, and the accent parts are `widgetAccentable`.
    let fills: Bool
    let typeface: TypefaceKind
    let theme: Theme
    /// The widget's list colours in this style.
    let list: ListColors
    private let listHex: String

    /// `typeface` overrides the resolver's choice for surfaces that are full colour but draw in the system font
    /// (the Dynamic Island and the Watch, W5).
    init(option: WidgetStyleChoice, appStyleRaw: String?, listHex: String, context: WidgetStyleResolver.Context,
         typeface forced: TypefaceKind? = nil) {
        let resolved = WidgetStyleResolver.look(option: option, appStyleRaw: appStyleRaw, context: context)
        style = resolved.style
        fills = resolved.fills
        typeface = forced ?? resolved.typeface
        theme = Theme.theme(for: resolved.style)
        list = ListColors(hex: listHex, style: resolved.style)
        self.listHex = listHex
    }

    var isCompact: Bool { style == .compact }
    /// A size in pt, with Compact's value where it differs (§3.3).
    func pt(_ regular: CGFloat, compact: CGFloat? = nil) -> CGFloat { isCompact ? (compact ?? regular) : regular }

    private func full(_ color: Color, plain: Color) -> Color { fills ? color : plain }

    // MARK: Container and text

    /// The widget's background: the system fill in Native and whenever fills are off, else the style's colour.
    var container: AnyShapeStyle {
        guard fills else { return AnyShapeStyle(.fill.tertiary) }
        switch style {
        case .native: return AnyShapeStyle(.fill.tertiary)
        case .ledger, .soft: return AnyShapeStyle(theme.canvas)
        case .tint: return AnyShapeStyle(list.widgetFill)
        case .compact: return AnyShapeStyle(theme.surface)
        }
    }

    var text: Color {
        guard fills else { return .primary }
        switch style {
        case .native: return .primary
        case .tint: return .white
        default: return theme.text
        }
    }

    var secondaryText: Color {
        guard fills else { return .secondary }
        switch style {
        case .native: return .secondary
        case .tint: return .white.opacity(0.85)
        default: return theme.textSecondary
        }
    }

    /// A ticked row's text, struck through.
    var tickedText: Color {
        guard fills else { return .secondary }
        return style == .tint ? .white.opacity(0.55) : theme.textTertiary
    }

    /// Accent text and glyphs (the event countdown, Now and Next's headline): the list's colour kept readable
    /// against the near-white or near-black container, Ledger's ink, or white on Tint's wash.
    var accentText: Color {
        guard fills else { return .primary }
        switch style {
        case .ledger: return theme.text
        case .tint: return .white
        default:
            return Color(light: AccentContrast.readable(listHex, on: "#FFFFFF"),
                         dark: AccentContrast.readable(listHex, on: "#000000"))
        }
    }

    // MARK: Marker, ring, bar

    /// The list marker before the name: a dot in Native and Compact only (§3.1).
    var markerSize: CGFloat? {
        switch style {
        case .native: return 8
        case .compact: return 6
        default: return nil
        }
    }
    var markerColor: Color { full(list.base, plain: .primary) }

    var ringProgress: Color {
        guard fills else { return .primary }
        switch style {
        case .native, .compact: return list.base
        case .ledger: return theme.text
        case .tint: return .white
        case .soft: return list.pastel
        }
    }

    var ringTrack: Color {
        guard fills else { return Color.primary.opacity(0.18) }
        switch style {
        case .native: return list.base.opacity(0.18)
        case .ledger: return theme.separator
        case .tint: return .white.opacity(0.25)
        case .soft, .compact: return theme.track
        }
    }

    var ringCap: CGLineCap { style == .ledger ? .butt : .round }

    /// The small widget's ring stroke (§3.3).
    var smallRingStroke: CGFloat {
        switch style {
        case .native: return 7
        case .ledger: return 1.5
        case .tint: return 8
        case .soft: return 9
        case .compact: return 5
        }
    }

    /// The header rule's colour and thickness; nil in Tint and Soft.
    var headerRule: (color: Color, width: CGFloat)? {
        switch style {
        case .native, .compact: return (fills ? theme.separator : Color.primary.opacity(0.25), 0.5)
        case .ledger: return (fills ? theme.rule : .primary, 1)
        case .tint, .soft: return nil
        }
    }

    /// The hairline between rows; Ledger and Compact only.
    var rowSeparator: Color? {
        guard style == .ledger || style == .compact else { return nil }
        return fills ? theme.separator : Color.primary.opacity(0.25)
    }

    var barFill: Color { ringProgress }
    var barTrack: Color {
        guard fills else { return Color.primary.opacity(0.18) }
        switch style {
        case .native: return Color.primary.opacity(0.1)
        case .ledger: return theme.separator
        case .tint: return .white.opacity(0.25)
        case .soft, .compact: return theme.track
        }
    }
    var barHeight: CGFloat {
        switch style {
        case .native, .tint: return 5
        case .ledger: return 1
        case .soft: return 6
        case .compact: return 3
        }
    }
    var barRadius: CGFloat { style == .ledger ? 0 : barHeight / 2 }

    /// Native's 3 pt accent line at the foot of the medium widget; nil elsewhere.
    var footLine: Color? { style == .native && fills ? list.base : nil }

    // MARK: Rows

    var checkboxStroke: Color {
        guard fills else { return .primary }
        switch style {
        case .native: return list.base.opacity(0.6)
        case .ledger: return theme.text
        case .tint: return .white.opacity(0.85)
        case .soft: return list.pastel
        case .compact: return list.base
        }
    }
    var checkboxWidth: CGFloat {
        switch style {
        case .ledger: return 1
        case .soft: return 2
        default: return 1.5
        }
    }
    var tickedTint: Color {
        guard fills else { return .primary }
        switch style {
        case .native, .compact: return list.base
        case .ledger: return theme.text
        case .tint: return .white
        case .soft: return list.pastel
        }
    }
    var pendingTint: Color {
        guard fills else { return .secondary }
        switch style {
        case .native: return .secondary
        case .ledger: return theme.text
        case .tint: return .white.opacity(0.85)
        case .soft, .compact: return theme.textSecondary
        }
    }
    var bulletTint: Color { fills ? (style == .tint ? .white.opacity(0.55) : theme.textTertiary) : .secondary }

    var chipFill: Color? {
        guard fills else { return nil }
        switch style {
        case .native, .compact: return theme.field
        case .ledger: return nil
        case .tint: return .white.opacity(0.18)
        case .soft: return theme.surface
        }
    }
    var chipText: Color { style == .tint && fills ? .white : secondaryText }
    var chipRadius: CGFloat? { style == .ledger ? 0 : (isCompact ? theme.chipRadius : nil) }

    var noticeText: Color { style == .tint && fills ? .white : (fills ? .warningText : .primary) }

    /// The medium and large row area sits on a panel in Soft.
    var panelFill: Color? { style == .soft && fills ? theme.surface : nil }

    // MARK: Type

    /// Names and rows. Bundled faces only on Home Screen families (W5); the weights go through `Theme.adjusted`.
    func font(_ size: CGFloat, weight: Font.Weight = .regular) -> Font {
        guard typeface == .bundled, let sans = theme.sans else { return .system(size: size, weight: weight) }
        return .custom(sans.name(for: theme.adjusted(weight)), fixedSize: size)
    }

    /// Counts: rounded bold (Native, Soft), Plex Mono Medium (Ledger), Figtree Bold (Tint), JetBrains Mono
    /// Medium (Compact). Accessory families use the system font with the same digits (W4).
    func countFont(_ size: CGFloat) -> Font {
        switch style {
        case .native, .soft:
            return .system(size: size, weight: .bold, design: .rounded)
        case .ledger:
            return typeface == .bundled ? .custom(FontFamily.plexMono.medium, fixedSize: size)
                                        : .system(size: size, weight: .medium, design: .monospaced)
        case .compact:
            return typeface == .bundled ? .custom(FontFamily.jetBrainsMono.medium, fixedSize: size)
                                        : .system(size: size, weight: .medium, design: .monospaced)
        case .tint:
            return typeface == .bundled ? .custom(FontFamily.figtree.bold, fixedSize: size)
                                        : .system(size: size, weight: .bold, design: .rounded)
        }
    }

    // MARK: Shape

    /// The radius of a button or chip's square in this style.
    var buttonRadius: CGFloat {
        switch style {
        case .ledger: return 0
        case .compact: return 6
        default: return .infinity
        }
    }
}

// MARK: - Live Activities (W31)

extension WidgetLook {
    /// The look of a Live Activity or the Dynamic Island: the app's own style in full colour. An activity has no
    /// widget configuration, so it always follows the app (`clearlist.widgetStyle`, read when it renders).
    static func activity(listHex: String, appStyleRaw: String? = AppGroupService.readWidgetStyleRaw()) -> WidgetLook {
        WidgetLook(option: .matchApp, appStyleRaw: appStyleRaw, listHex: listHex,
                   context: .init(isFullColor: true, showsContainerBackground: true, isAccessory: false))
    }

    /// The same for the Dynamic Island and the Watch's Smart Stack: the style's shapes and count face, in the
    /// system font (W5).
    static func island(listHex: String, appStyleRaw: String? = AppGroupService.readWidgetStyleRaw()) -> WidgetLook {
        WidgetLook(option: .matchApp, appStyleRaw: appStyleRaw, listHex: listHex,
                   context: .init(isFullColor: true, showsContainerBackground: true, isAccessory: false),
                   typeface: .system)
    }

    /// The Lock Screen card's `activityBackgroundTint`: the style's container colour. Native keeps the system background.
    var activityTint: Color {
        switch style {
        case .native: return .systemBackground
        case .ledger, .soft: return theme.canvas
        case .tint: return list.widgetFill
        case .compact: return theme.surface
        }
    }

    /// The island's accent. The island is always black, so it is the dark base of the list's colours made readable
    /// on black (Native, Tint, Soft and Compact), or Ledger's `#EDEDED`.
    var islandAccent: Color { Color(hex: Self.islandAccentHex(listHex: listHex, style: style)) }

    static func islandAccentHex(listHex: String, style: AppStyle) -> String {
        if style == .ledger { return "#EDEDED" }
        let darkBase = ListColors.baseShades(RGB(hex: listHex), style: style)?.dark.hex ?? listHex
        return AccentContrast.readable(darkBase, on: "#000000")
    }
}

// MARK: - Entering a look

/// Builds the `WidgetLook` for the current rendering context, draws the container background it chooses and
/// passes the look to `content`. Every styled widget wraps its views in this.
struct WidgetStyled<Content: View>: View {
    let option: WidgetStyleChoice
    let appStyleRaw: String?
    let listHex: String
    @ViewBuilder let content: (WidgetLook) -> Content

    @Environment(\.widgetRenderingMode) private var renderingMode
    @Environment(\.showsWidgetContainerBackground) private var showsBackground
    @Environment(\.widgetFamily) private var family

    private var look: WidgetLook {
        let accessory: Bool
        switch family {
        case .accessoryCircular, .accessoryRectangular, .accessoryInline: accessory = true
        default: accessory = false
        }
        return WidgetLook(option: option, appStyleRaw: appStyleRaw, listHex: listHex,
                          context: .init(isFullColor: renderingMode == .fullColor,
                                         showsContainerBackground: showsBackground, isAccessory: accessory))
    }

    var body: some View {
        let look = look
        content(look)
            .foregroundStyle(look.text)
            .containerBackground(look.container, for: .widget)
    }
}
