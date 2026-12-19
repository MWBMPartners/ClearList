//
//  UtilitiesStyleTokens.swift
//  Clearlist
//
//  The style tokens: typefaces, the five themes and a list's shades in each. SwiftUI and Foundation only, so the
//  app, the widget extension and the Watch app share one copy (docs/widgets/DESIGN.md W1). What needs the app
//  process (`StyleStore`, `Theme.current`, the UIKit chrome, the view modifiers) stays in UtilitiesStyle.swift.
//

import SwiftUI

// MARK: - Fonts

/// One typeface's PostScript names by weight (the bundled faces in Fonts/).
struct FontFamily {
    let light: String
    let regular: String
    let medium: String
    let semibold: String
    let bold: String

    func name(for weight: Font.Weight) -> String {
        switch weight {
        case .ultraLight, .thin, .light: return light
        case .medium: return medium
        case .semibold: return semibold
        case .bold, .heavy, .black: return bold
        default: return regular
        }
    }

    static let plexSans = FontFamily(light: "IBMPlexSans-Light", regular: "IBMPlexSans-Regular", medium: "IBMPlexSans-Medium",
                                     semibold: "IBMPlexSans-SemiBold", bold: "IBMPlexSans-SemiBold")
    static let plexMono = FontFamily(light: "IBMPlexMono-Light", regular: "IBMPlexMono-Regular", medium: "IBMPlexMono-Medium",
                                     semibold: "IBMPlexMono-Medium", bold: "IBMPlexMono-Medium")
    static let figtree = FontFamily(light: "Figtree-Regular", regular: "Figtree-Regular", medium: "Figtree-Medium",
                                    semibold: "Figtree-SemiBold", bold: "Figtree-Bold")
    static let dmSans = FontFamily(light: "DMSans-Regular", regular: "DMSans-Regular", medium: "DMSans-Medium",
                                   semibold: "DMSans-SemiBold", bold: "DMSans-Bold")
    static let manrope = FontFamily(light: "Manrope-Regular", regular: "Manrope-Regular", medium: "Manrope-Medium",
                                    semibold: "Manrope-SemiBold", bold: "Manrope-Bold")
    static let jetBrainsMono = FontFamily(light: "JetBrainsMono-Regular", regular: "JetBrainsMono-Regular",
                                          medium: "JetBrainsMono-Medium", semibold: "JetBrainsMono-Medium",
                                          bold: "JetBrainsMono-Medium")
}

// MARK: - Theme

struct Theme {
    let style: AppStyle

    // ── Colours ───────────────────────────────────────────────────────
    /// Behind every screen.
    let canvas: Color
    /// Cards, grouped rows, sheets of content.
    let surface: Color
    /// Text fields, chips and wells on top of `surface`.
    let field: Color
    /// The add bar's fill at the foot of a list.
    let addBar: Color
    /// Hairlines between rows.
    let separator: Color
    /// The strong line under a section title (Ledger's black rules).
    let rule: Color
    let text: Color
    let textSecondary: Color
    let textTertiary: Color
    /// Tappable text and icons, toggles.
    let accent: Color
    /// A filled accent control (Compact's amber mic) and what goes on it.
    let accentFill: Color
    let onAccentFill: Color
    /// The primary button ("New list").
    let cta: Color
    let onCTA: Color
    /// A selected tab or segment.
    let selection: Color
    let onSelection: Color
    /// A progress bar's track.
    let track: Color

    // ── Type ──────────────────────────────────────────────────────────
    /// Nil: the system font (SF Pro).
    let sans: FontFamily?
    /// Numbers and meta in Ledger and Compact; nil: `sans` with tabular digits.
    let mono: FontFamily?

    // ── Shape ─────────────────────────────────────────────────────────
    let cardRadius: CGFloat
    let fieldRadius: CGFloat
    let chipRadius: CGFloat

    /// Section titles in capitals with wide tracking (Native, Ledger, Compact).
    let capitalHeaders: Bool
    /// Text on a list's colour: white, or Ledger's inverse of its ink.
    var onListColor: Color { style == .ledger ? onCTA : .white }

    /// The system tab bar; the others draw their own bottom bar.
    var usesSystemTabBar: Bool { style == .native }

    // MARK: Lookup

    static func theme(for style: AppStyle) -> Theme {
        switch style {
        case .native:  return native
        case .ledger:  return ledger
        case .tint:    return tint
        case .soft:    return soft
        case .compact: return compact
        }
    }

    // MARK: Fonts

    /// Ledger sets everything a step lighter: its titles are medium, not bold.
    func adjusted(_ weight: Font.Weight) -> Font.Weight {
        guard style == .ledger else { return weight }
        switch weight {
        case .semibold: return .medium
        case .bold, .heavy, .black: return .semibold
        default: return weight
        }
    }

    /// The point size this style sets a text style at (before Dynamic Type).
    func size(of textStyle: Font.TextStyle) -> CGFloat {
        let compact = style == .compact
        switch textStyle {
        case .largeTitle:  return compact ? 26 : 34
        case .title:       return compact ? 22 : 28
        case .title2:      return compact ? 20 : 22
        case .title3:      return compact ? 18 : 20
        case .headline:    return compact ? 15 : 17
        case .body:        return compact ? 15 : 17
        case .callout:     return compact ? 14 : 16
        case .subheadline: return compact ? 13 : 15
        case .footnote:    return compact ? 12 : 13
        case .caption:     return compact ? 11 : 12
        case .caption2:    return 11
        default:           return compact ? 15 : 17
        }
    }

    // MARK: List colours

    /// A list's own colour, tuned for this style and mode.
    func listColors(_ hex: String) -> ListColors {
        ListColors(hex: hex, style: style)
    }

    /// Just the list's base colour (checkboxes, dots, bars, accents).
    func listBaseColor(_ hex: String) -> Color {
        listColors(hex).base
    }
}

/// The shades a list's colour takes in each style, light and dark.
struct ListColors {
    /// Checkboxes, dots, progress.
    let base: Color
    /// The emoji tile (Native, Tint).
    let tile: Color
    /// A tinted card or screen (Tint).
    let wash: Color
    /// Text and icons on `wash`.
    let ink: Color
    /// A list title set in its colour (Native).
    let title: Color
    /// What goes on `tile`: white, or the tile's darkest shade in Tint's dark mode.
    let onTile: Color
    /// Tint's wash for white text, at 6.0:1 (docs/widgets/DESIGN.md W6): multi-list widgets and Tint widgets.
    let widgetFill: Color
    /// Soft's ring and "+" fill: the colour 40% (light) or 30% (dark) toward white (W6). Decoration only.
    let pastel: Color
    /// Text and icons on `base` (a filled button or chip in the list's colour): white where it reads at 4.5:1,
    /// else black (`RGB.textOnFill`); Ledger's inverse ink. White on teal, green, orange, amber or coral is 2.4–4.4:1
    /// in light mode, and on every lightened dark-mode base under 4.5:1.
    let onBase: Color

    /// Palettes already built, by style and hex. Rows, markers and tiles ask for
    /// one on every render, and each shade is a hex round trip into a dynamic
    /// light/dark colour that never changes for the same inputs.
    private static let palettes = LookupCache<ListColors>()

    init(hex: String, style: AppStyle) {
        self = Self.palettes.value(for: "\(style.rawValue)|\(hex)") { ListColors(building: hex, style: style) }
    }

    private init(building hex: String, style: AppStyle) {
        let rgb = RGB(hex: hex)
        base = Self.baseColor(rgb, style: style)
        onBase = Self.onBaseColor(rgb, style: style)
        let fill = WidgetColorMaths.widgetFill(hex: hex), pastelShades = WidgetColorMaths.pastel(hex: hex)
        widgetFill = Color(light: fill.light, dark: fill.dark)
        pastel = Color(light: pastelShades.light, dark: pastelShades.dark)
        onTile = style == .tint ? Color(light: "#FFFFFF", dark: rgb.mixed(with: .black, 0.85).hex) : .white
        switch style {
        case .native:
            tile  = Color(light: rgb.mixed(with: .black, 0.22).hex, dark: rgb.mixed(with: .black, 0.18).hex)
            wash  = Color(light: rgb.mixed(with: .white, 0.88).hex, dark: rgb.mixed(with: RGB(hex: "#1C1C1E"), 0.8).hex)
            ink   = Color(light: rgb.mixed(with: .black, 0.45).hex, dark: rgb.mixed(with: .white, 0.5).hex)
            title = Color(light: rgb.mixed(with: .black, 0.3).hex, dark: rgb.mixed(with: .white, 0.2).hex)
        case .ledger:
            // The theme's own accent, so a list-coloured button takes Ledger's
            // button colours (see AccentButtonModifier).
            let text = Theme.ledger.accent
            (tile, ink, title) = (text, text, text)
            wash = Color(light: "#F2F2F0", dark: "#1C1C1C")
        case .tint:
            let inkBase = RGB(hex: "#2A2A2E")
            tile  = base
            wash  = Color(light: rgb.mixed(with: .white, 0.9).hex, dark: rgb.mixed(with: RGB(hex: "#121216"), 0.84).hex)
            self.ink = Color(light: rgb.mixed(with: inkBase, 0.6).hex, dark: rgb.mixed(with: .white, 0.6).hex)
            title = Color(light: "#17171C", dark: "#F2F2F5")
        case .soft:
            tile  = base
            wash  = Color(light: rgb.mixed(with: .white, 0.88).hex, dark: rgb.mixed(with: RGB(hex: "#232327"), 0.75).hex)
            ink   = Color(light: rgb.mixed(with: .black, 0.5).hex, dark: rgb.mixed(with: .white, 0.55).hex)
            title = Color(light: "#1E1E24", dark: "#EFEFF2")
        case .compact:
            tile  = base
            wash  = Color(light: rgb.mixed(with: .white, 0.88).hex, dark: rgb.mixed(with: RGB(hex: "#121214"), 0.8).hex)
            ink   = Color(light: rgb.mixed(with: .black, 0.5).hex, dark: rgb.mixed(with: .white, 0.5).hex)
            title = Color(light: "#16161A", dark: "#ECECEF")
        }
    }

    /// The base shade (checkboxes/dots/bars).
    private static func baseColor(_ rgb: RGB, style: AppStyle) -> Color {
        guard let shades = baseShades(rgb, style: style) else { return Theme.ledger.accent }
        return Color(light: shades.light.hex, dark: shades.dark.hex)
    }

    /// The base shade's light and dark mixes, as drawn (whole bytes); nil for Ledger, whose base is its ink.
    static func baseShades(_ rgb: RGB, style: AppStyle) -> (light: RGB, dark: RGB)? {
        let shades: (light: RGB, dark: RGB)
        switch style {
        case .native:  shades = (rgb.mixed(with: .black, 0.22), rgb.mixed(with: .white, 0.15))
        case .ledger:  return nil
        case .tint:    shades = (rgb.mixed(with: .black, 0.28), rgb.mixed(with: .white, 0.18))
        case .soft:    shades = (rgb.mixed(with: .black, 0.2), rgb.mixed(with: .white, 0.3))
        case .compact: shades = (rgb.mixed(with: .black, 0.2), rgb.mixed(with: .white, 0.2))
        }
        return (RGB(hex: shades.light.hex), RGB(hex: shades.dark.hex))
    }

    /// Text on the base shade, in each mode.
    private static func onBaseColor(_ rgb: RGB, style: AppStyle) -> Color {
        guard let shades = baseShades(rgb, style: style) else { return Theme.ledger.onCTA }
        return Color(light: shades.light.textOnFill.hex, dark: shades.dark.textOnFill.hex)
    }
}

// MARK: - The five themes

extension Theme {
    static let native = Theme(
        style: .native,
        canvas: Color(light: "#F2F2F7", dark: "#000000"),
        surface: Color(light: "#FFFFFF", dark: "#1C1C1E"),
        field: Color(light: "#F2F2F7", dark: "#2C2C2E"),
        addBar: Color(light: "#F2F2F7", dark: "#1C1C1E"),
        separator: Color(light: "#E5E5EA", dark: "#38383A"),
        rule: Color(light: "#E5E5EA", dark: "#38383A"),
        text: Color(light: "#000000", dark: "#FFFFFF"),
        textSecondary: Color(light: "#6C6C70", dark: "#8E8E93"),
        // 4.5:1 on the canvas, 5.1:1 on a card (light); 4.9:1 on a card (dark).
        textTertiary: Color(light: "#6E6E73", dark: "#8A8A8E"),
        accent: Color(light: "#5856D6", dark: "#8C8CFF"),
        accentFill: Color(light: "#5856D6", dark: "#8C8CFF"),
        onAccentFill: Color(light: "#FFFFFF", dark: "#000000"),
        cta: Color(light: "#5856D6", dark: "#8C8CFF"),
        onCTA: Color(light: "#FFFFFF", dark: "#000000"),
        selection: Color(light: "#5856D6", dark: "#8C8CFF"),
        onSelection: Color(light: "#FFFFFF", dark: "#000000"),
        track: Color(light: "#E5E5EA", dark: "#38383A"),
        sans: nil, mono: nil,
        cardRadius: 12, fieldRadius: 24, chipRadius: 16,
        capitalHeaders: true
    )

    static let ledger = Theme(
        style: .ledger,
        canvas: Color(light: "#FFFFFF", dark: "#111111"),
        surface: Color(light: "#FFFFFF", dark: "#111111"),
        field: Color(light: "#F2F2F0", dark: "#1E1E1E"),
        addBar: Color(light: "#FFFFFF", dark: "#111111"),
        separator: Color(light: "#E4E4E2", dark: "#2A2A2A"),
        rule: Color(light: "#111111", dark: "#EDEDED"),
        text: Color(light: "#111111", dark: "#EDEDED"),
        textSecondary: Color(light: "#5E5E5E", dark: "#A3A3A3"),
        textTertiary: Color(light: "#767674", dark: "#7C7C7C"),
        accent: Color(light: "#111111", dark: "#EDEDED"),
        accentFill: Color(light: "#111111", dark: "#EDEDED"),
        onAccentFill: Color(light: "#FFFFFF", dark: "#111111"),
        cta: Color(light: "#111111", dark: "#EDEDED"),
        onCTA: Color(light: "#FFFFFF", dark: "#111111"),
        selection: Color(light: "#111111", dark: "#EDEDED"),
        onSelection: Color(light: "#FFFFFF", dark: "#111111"),
        track: Color(light: "#E4E4E2", dark: "#2A2A2A"),
        sans: .plexSans, mono: .plexMono,
        cardRadius: 0, fieldRadius: 0, chipRadius: 0,
        capitalHeaders: true
    )

    static let tint = Theme(
        style: .tint,
        canvas: Color(light: "#FFFFFF", dark: "#121216"),
        surface: Color(light: "#FFFFFF", dark: "#18181D"),
        field: Color(light: "#F4F4F6", dark: "#232329"),
        addBar: Color(light: "#F4F4F6", dark: "#232329"),
        separator: Color(light: "#F0F0F3", dark: "#26262C"),
        rule: Color(light: "#F0F0F3", dark: "#26262C"),
        text: Color(light: "#17171C", dark: "#F2F2F5"),
        textSecondary: Color(light: "#62626C", dark: "#A6A6B0"),
        textTertiary: Color(light: "#6E6E78", dark: "#868690"),
        accent: Color(light: "#17171C", dark: "#F2F2F5"),
        accentFill: Color(light: "#17171C", dark: "#F2F2F5"),
        onAccentFill: Color(light: "#FFFFFF", dark: "#121216"),
        cta: Color(light: "#17171C", dark: "#F2F2F5"),
        onCTA: Color(light: "#FFFFFF", dark: "#121216"),
        selection: Color(light: "#17171C", dark: "#F2F2F5"),
        onSelection: Color(light: "#FFFFFF", dark: "#121216"),
        track: Color(light: "#F0F0F3", dark: "#26262C"),
        sans: .figtree, mono: nil,
        cardRadius: 16, fieldRadius: 27, chipRadius: 16,
        capitalHeaders: false
    )

    static let soft = Theme(
        style: .soft,
        canvas: Color(light: "#F4F3F0", dark: "#18181B"),
        surface: Color(light: "#FFFFFF", dark: "#232327"),
        field: Color(light: "#F4F3F0", dark: "#2E2E33"),
        addBar: Color(light: "#FFFFFF", dark: "#232327"),
        separator: Color(light: "#EDEBE6", dark: "#2E2E33"),
        rule: Color(light: "#EDEBE6", dark: "#2E2E33"),
        text: Color(light: "#1E1E24", dark: "#EFEFF2"),
        textSecondary: Color(light: "#6B6A70", dark: "#A1A0A8"),
        // 4.6:1 on the canvas (light); 4.8:1 on a card (dark).
        textTertiary: Color(light: "#6E6D73", dark: "#8E8D95"),
        accent: Color(light: "#5050D0", dark: "#9C9CF5"),
        accentFill: Color(light: "#5050D0", dark: "#9C9CF5"),
        onAccentFill: Color(light: "#FFFFFF", dark: "#15152A"),
        cta: Color(light: "#5050D0", dark: "#9C9CF5"),
        onCTA: Color(light: "#FFFFFF", dark: "#15152A"),
        selection: Color(light: "#EEEEFB", dark: "#2F2F4C"),
        onSelection: Color(light: "#3E3EA8", dark: "#CFCFFF"),
        track: Color(light: "#EDEBE6", dark: "#333338"),
        sans: .dmSans, mono: nil,
        cardRadius: 18, fieldRadius: 28, chipRadius: 17,
        capitalHeaders: false
    )

    static let compact = Theme(
        style: .compact,
        canvas: Color(light: "#FAFAFB", dark: "#121214"),
        surface: Color(light: "#FFFFFF", dark: "#1A1A1E"),
        field: Color(light: "#ECECF0", dark: "#1C1C20"),
        addBar: Color(light: "#FFFFFF", dark: "#1C1C20"),
        separator: Color(light: "#E2E2E7", dark: "#2A2A30"),
        rule: Color(light: "#E2E2E7", dark: "#2A2A30"),
        text: Color(light: "#16161A", dark: "#ECECEF"),
        textSecondary: Color(light: "#55555E", dark: "#A0A0A8"),
        textTertiary: Color(light: "#6A6A74", dark: "#8C8C96"),
        // Links and toolbar text: 5.1:1 on white, 4.9:1 on the canvas. The mic keeps the brighter amber `accentFill`.
        accent: Color(light: "#9A6100", dark: "#F5B544"),
        accentFill: Color(light: "#F2B13C", dark: "#F5B544"),
        onAccentFill: Color(light: "#16161A", dark: "#121214"),
        cta: Color(light: "#16161A", dark: "#ECECEF"),
        onCTA: Color(light: "#FFFFFF", dark: "#121214"),
        selection: Color(light: "#FFFFFF", dark: "#2A2A30"),
        onSelection: Color(light: "#16161A", dark: "#ECECEF"),
        track: Color(light: "#E6E6EB", dark: "#24242A"),
        sans: .manrope, mono: .jetBrainsMono,
        cardRadius: 10, fieldRadius: 12, chipRadius: 8,
        capitalHeaders: true
    )
}

// MARK: - Lookup cache

/// A small lookup cache safe to use from any thread.
nonisolated final class LookupCache<Value: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var values: [String: Value] = [:]

    /// The cached value for `key`, computing and storing it on first use.
    func value(for key: String, compute: () -> Value) -> Value {
        lock.lock()
        if let cached = values[key] {
            lock.unlock()
            return cached
        }
        lock.unlock()
        let computed = compute()
        lock.lock()
        // Keys (locales, codes, list colours) are few, but never let a long session grow it unbounded.
        if values.count > 256 { values.removeAll() }
        values[key] = computed
        lock.unlock()
        return computed
    }
}
