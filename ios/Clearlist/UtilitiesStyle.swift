//
//  UtilitiesStyle.swift
//  Clearlist
//
//  The five looks the user picks in Settings ▸ Appearance ▸ Style: Native,
//  Ledger, Tint, Soft and Compact. A `Theme` holds one look's colours (each
//  following light and dark mode), fonts, shapes and layout choices; views read
//  `Theme.current`, and because `StyleStore` is observable, every view that
//  reads it redraws when the style changes.
//

import SwiftUI
import CoreText
#if canImport(UIKit) && !os(watchOS)
import UIKit
#endif

// MARK: - Style

enum AppStyle: String, CaseIterable, Identifiable {
    case native, ledger, tint, soft, compact

    var id: String { rawValue }

    var displayName: String {
        switch self {
        case .native:  return "Native"
        case .ledger:  return "Ledger"
        case .tint:    return "Tint"
        case .soft:    return "Soft"
        case .compact: return "Compact"
        }
    }

    var summary: String {
        switch self {
        case .native:  return "Clean, familiar lists"
        case .ledger:  return "Black and white, editorial"
        case .tint:    return "Every list in its own colour"
        case .soft:    return "Warm, rounded cards"
        case .compact: return "Dense, more on screen"
        }
    }

    /// The alternate app icon set in Assets.xcassets that goes with this style
    /// (nil: the primary `AppIcon`, Native's). Listed in the app target's
    /// ASSETCATALOG_COMPILER_ALTERNATE_APPICON_NAMES.
    var alternateIconName: String? {
        self == .native ? nil : "AppIcon-\(displayName)"
    }
}

/// The chosen style, saved on this device. `-ClearlistStyle <name>` on launch
/// (UI tests, screenshots) overrides it for that run.
@Observable
final class StyleStore {
    static let shared = StyleStore()
    static let defaultsKey = "clearlist.appStyle"

    var style: AppStyle {
        didSet {
            guard style != oldValue else { return }
            UserDefaults.standard.set(style.rawValue, forKey: Self.defaultsKey)
            Theme.applyChrome()
        }
    }

    /// The user's pick in Settings: the style, and the home-screen icon that
    /// goes with it. Only a choice switches the icon (not tests or launch
    /// arguments): the system call can stall a test host's main thread.
    func choose(_ newStyle: AppStyle) {
        style = newStyle
        Self.applyAppIcon(for: newStyle)
    }

    /// Switches the home-screen icon to the style's. iOS confirms the change
    /// to the user itself; a failure just leaves the old icon.
    private static func applyAppIcon(for style: AppStyle) {
        #if canImport(UIKit) && !os(watchOS)
        Task { @MainActor in
            let app = UIApplication.shared
            guard app.supportsAlternateIcons,
                  app.alternateIconName != style.alternateIconName else { return }
            try? await app.setAlternateIconName(style.alternateIconName)
        }
        #endif
    }

    private init() {
        let arguments = ProcessInfo.processInfo.arguments
        if let index = arguments.firstIndex(of: "-ClearlistStyle"), index + 1 < arguments.count,
           let style = AppStyle(rawValue: arguments[index + 1]) {
            self.style = style
        } else {
            style = AppStyle(rawValue: UserDefaults.standard.string(forKey: Self.defaultsKey) ?? "") ?? .native
        }
    }
}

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

enum AppFonts {
    /// Registers the bundled typefaces for this process (once, at launch).
    static func register() {
        let urls = (Bundle.main.urls(forResourcesWithExtension: "ttf", subdirectory: nil) ?? [])
            + (Bundle.main.urls(forResourcesWithExtension: "ttf", subdirectory: "Fonts") ?? [])
        guard !urls.isEmpty else { return }
        CTFontManagerRegisterFontURLs(urls as CFArray, .process, true, nil)
    }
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

    // MARK: Current

    static var current: Theme { theme(for: StyleStore.shared.style) }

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

/// sRGB channels 0…1, for mixing list colours without resolving SwiftUI colours.
struct RGB: Equatable {
    var r: Double, g: Double, b: Double

    static let black = RGB(r: 0, g: 0, b: 0)
    static let white = RGB(r: 1, g: 1, b: 1)

    init(r: Double, g: Double, b: Double) { (self.r, self.g, self.b) = (r, g, b) }

    /// "#RRGGBB" or "RRGGBB"; anything else is mid grey.
    init(hex: String) {
        let digits = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
        guard digits.count == 6, let value = UInt32(digits, radix: 16) else {
            self.init(r: 0.5, g: 0.5, b: 0.5)
            return
        }
        self.init(r: Double(value >> 16 & 0xFF) / 255, g: Double(value >> 8 & 0xFF) / 255, b: Double(value & 0xFF) / 255)
    }

    /// `amount` of the way from this colour to `other`.
    func mixed(with other: RGB, _ amount: Double) -> RGB {
        RGB(r: r + (other.r - r) * amount, g: g + (other.g - g) * amount, b: b + (other.b - b) * amount)
    }

    var hex: String {
        func byte(_ value: Double) -> Int { Int((min(max(value, 0), 1) * 255).rounded()) }
        return String(format: "#%02X%02X%02X", byte(r), byte(g), byte(b))
    }

    /// WCAG 2 relative luminance: 0 for black, 1 for white.
    var luminance: Double {
        func linear(_ value: Double) -> Double { value <= 0.03928 ? value / 12.92 : pow((value + 0.055) / 1.055, 2.4) }
        return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
    }

    /// WCAG 2 contrast ratio with `other`, 1…21.
    func contrast(with other: RGB) -> Double {
        let (a, b) = (luminance, other.luminance)
        return (max(a, b) + 0.05) / (min(a, b) + 0.05)
    }

    /// Text on this colour as a fill: white where it reads at WCAG AA's 4.5:1, else black, which then reads at
    /// 4.6:1 or more (the two cross at 4.58:1).
    var textOnFill: RGB { Self.whiteReads(onLuminance: luminance) ? .white : .black }

    /// Whether white text reads at 4.5:1 on a fill of this relative luminance.
    static func whiteReads(onLuminance luminance: Double) -> Bool { 1.05 / (luminance + 0.05) >= 4.5 }
}

extension Color {
    /// `RGB.textOnFill` for this colour as a fill, in the environment's light or dark mode: for a colour that isn't
    /// a list's (the receipt scanner's teal, a button's colour handed in).
    func textOnFill(in environment: EnvironmentValues) -> Color {
        let fill = resolve(in: environment)
        let luminance = 0.2126 * Double(fill.linearRed) + 0.7152 * Double(fill.linearGreen) + 0.0722 * Double(fill.linearBlue)
        return RGB.whiteReads(onLuminance: luminance) ? .white : .black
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

// MARK: - Font + Style

extension Font {
    /// A text style in the current style's typeface, scaling with Dynamic Type.
    static func app(_ textStyle: Font.TextStyle, weight: Font.Weight? = nil, design: Font.Design? = nil) -> Font {
        let theme = Theme.current
        let weight = weight ?? (textStyle == .headline ? .semibold : .regular)
        if design == .monospaced, let mono = theme.mono {
            return .custom(mono.name(for: weight), size: theme.size(of: textStyle), relativeTo: textStyle)
        }
        guard let sans = theme.sans else { return .system(textStyle, design: design, weight: weight) }
        return .custom(sans.name(for: theme.adjusted(weight)), size: theme.size(of: textStyle), relativeTo: textStyle)
    }

    /// A fixed size in the current style's typeface.
    static func app(size: CGFloat, weight: Font.Weight = .regular, design: Font.Design? = nil) -> Font {
        let theme = Theme.current
        if design == .monospaced, let mono = theme.mono {
            return .custom(mono.name(for: weight), fixedSize: size)
        }
        guard let sans = theme.sans else { return .system(size: size, weight: weight, design: design) }
        return .custom(sans.name(for: theme.adjusted(weight)), fixedSize: size)
    }

    /// Counts and meta: the style's monospace (Ledger, Compact), else its
    /// typeface with tabular digits.
    static func appNumber(size: CGFloat, weight: Font.Weight = .regular) -> Font {
        let theme = Theme.current
        if let mono = theme.mono { return .custom(mono.name(for: weight), fixedSize: size) }
        return app(size: size, weight: weight).monospacedDigit()
    }
}

/// `Font.app(size:)` that follows Dynamic Type: the size scales like `style` (picked from the size when not given).
private struct ScaledAppFont: ViewModifier {
    @ScaledMetric private var size: CGFloat
    let weight: Font.Weight
    let design: Font.Design?

    init(size: CGFloat, weight: Font.Weight, design: Font.Design?, style: Font.TextStyle?) {
        let style = style ?? Self.style(for: size)
        _size = ScaledMetric(wrappedValue: size, relativeTo: style)
        self.weight = weight
        self.design = design
    }

    static func style(for size: CGFloat) -> Font.TextStyle {
        switch size {
        case ..<12.5: .caption
        case ..<14: .footnote
        case ..<16: .subheadline
        case ..<20: .body
        case ..<26: .title3
        default: .title
        }
    }

    func body(content: Content) -> some View { content.font(.app(size: size, weight: weight, design: design)) }
}

/// `Font.appNumber(size:)` that follows Dynamic Type, as `ScaledAppFont` does for `Font.app(size:)`.
private struct ScaledAppNumberFont: ViewModifier {
    @ScaledMetric private var size: CGFloat
    let weight: Font.Weight

    init(size: CGFloat, weight: Font.Weight, style: Font.TextStyle?) {
        _size = ScaledMetric(wrappedValue: size, relativeTo: style ?? ScaledAppFont.style(for: size))
        self.weight = weight
    }

    func body(content: Content) -> some View { content.font(.appNumber(size: size, weight: weight)) }
}

extension View {
    /// The current style's typeface at `size`, growing with Dynamic Type (use instead of `.font(.app(size:))`).
    func appFont(size: CGFloat, weight: Font.Weight = .regular, design: Font.Design? = nil,
                 relativeTo style: Font.TextStyle? = nil) -> some View {
        modifier(ScaledAppFont(size: size, weight: weight, design: design, style: style))
    }

    /// Counts and meta in the style's number face, growing with Dynamic Type (use instead of
    /// `.font(.appNumber(size:))` beside text that grows; a glyph in a fixed box keeps the fixed font).
    func appNumberFont(size: CGFloat, weight: Font.Weight = .regular,
                       relativeTo style: Font.TextStyle? = nil) -> some View {
        modifier(ScaledAppNumberFont(size: size, weight: weight, style: style))
    }

    /// A multicolour weather symbol that stays readable on a white card: the cloud's white gets a thin shade.
    func weatherGlyph() -> some View {
        symbolRenderingMode(.multicolor).shadow(color: .black.opacity(0.4), radius: 0.8)
    }
}

// MARK: - Styled screens

extension View {
    /// The current style's type, text colours and tint, from the app's root and
    /// each sheet's.
    func appStyled() -> some View {
        modifier(AppStyledModifier())
    }

    /// A List or Form on the style's canvas.
    func styledList() -> some View {
        modifier(StyledListModifier())
    }

    /// A row of a List or Form on the style's surface.
    func styledRow() -> some View {
        modifier(StyledRowModifier())
    }

    /// A non-list screen on the style's canvas.
    func styledCanvas() -> some View {
        background(Theme.current.canvas.ignoresSafeArea())
    }

    /// A card inside a list row or on the canvas: the style's corner radius, and (outside Native, whose cards stand
    /// out on their own) a hairline, so Ledger's flat white and Tint's near-white cards still read as cards.
    func styledCard(fill: Color? = nil) -> some View {
        modifier(StyledCardModifier(fill: fill))
    }
}

private struct StyledCardModifier: ViewModifier {
    let fill: Color?
    func body(content: Content) -> some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
        content
            .background(fill ?? theme.surface, in: shape)
            .overlay {
                if theme.style != .native { shape.strokeBorder(theme.separator, lineWidth: 1) }
            }
    }
}

private struct AppStyledModifier: ViewModifier {
    func body(content: Content) -> some View {
        let theme = Theme.current
        content
            .font(.app(.body))
            .foregroundStyle(theme.text, theme.textSecondary, theme.textTertiary)
            .tint(theme.accent)
    }
}

private struct StyledListModifier: ViewModifier {
    func body(content: Content) -> some View {
        content
            .scrollContentBackground(.hidden)
            .background(Theme.current.canvas.ignoresSafeArea())
            .barsStayPut()
    }
}

extension View {
    /// Keeps a screen's navigation bar, and with it Save, Done and Cancel, on screen while its list scrolls.
    ///
    /// iOS 27 lets a navigation bar minimise as a list scrolls (`.automatic`). On the closed iPhone Duo's narrow,
    /// short outer display it does: scroll a form with the keyboard up (a field further down is revealed) and the
    /// whole bar goes, Save with it, so a person typing can't save until they scroll back to the top. A confirm
    /// action must always be reachable, so the bar never minimises. Other phones are unchanged.
    func barsStayPut() -> some View {
        modifier(BarsStayPutModifier())
    }
}

private struct BarsStayPutModifier: ViewModifier {
    func body(content: Content) -> some View {
        #if os(iOS)
        if #available(iOS 27.0, *) {
            content.toolbarMinimizationBehavior(.never, for: .navigationBar)
        } else {
            content
        }
        #else
        content
        #endif
    }
}

private struct StyledRowModifier: ViewModifier {
    func body(content: Content) -> some View {
        let theme = Theme.current
        content
            // Tint's canvas is white: its grouped rows take the field grey to stand out.
            .listRowBackground(theme.style == .tint ? theme.field : theme.surface)
            .listRowSeparatorTint(theme.separator)
    }
}

// MARK: - System chrome (navigation bars, segmented controls)

extension Theme {
    /// Points UIKit chrome at the current style's typeface, including bars
    /// already on screen. Called at launch and whenever the style changes.
    static func applyChrome() {
        #if canImport(UIKit) && !os(watchOS)
        let theme = current
        let title: [NSAttributedString.Key: Any] = [.font: theme.uiFont(size: 17, weight: .semibold)]
        let large: [NSAttributedString.Key: Any] = [.font: theme.uiFont(size: 34, weight: .bold)]
        UINavigationBar.appearance().titleTextAttributes = title
        UINavigationBar.appearance().largeTitleTextAttributes = large
        for state in [UIControl.State.normal, .selected] {
            UISegmentedControl.appearance().setTitleTextAttributes(
                [.font: theme.uiFont(size: 13, weight: state == .selected ? .semibold : .medium)], for: state)
        }
        for scene in UIApplication.shared.connectedScenes {
            for window in (scene as? UIWindowScene)?.windows ?? [] {
                restyle(window, title: title, large: large)
            }
        }
        #endif
    }

    #if canImport(UIKit) && !os(watchOS)
    private static func restyle(_ view: UIView, title: [NSAttributedString.Key: Any], large: [NSAttributedString.Key: Any]) {
        if let bar = view as? UINavigationBar {
            bar.titleTextAttributes = title
            bar.largeTitleTextAttributes = large
            bar.setNeedsLayout()
        }
        for subview in view.subviews { restyle(subview, title: title, large: large) }
    }

    func uiFont(size: CGFloat, weight: UIFont.Weight) -> UIFont {
        guard let sans else { return .systemFont(ofSize: size, weight: weight) }
        let fontWeight: Font.Weight
        switch weight {
        case .light: fontWeight = .light
        case .medium: fontWeight = .medium
        case .semibold: fontWeight = .semibold
        case .bold, .heavy, .black: fontWeight = .bold
        default: fontWeight = .regular
        }
        return UIFont(name: sans.name(for: adjusted(fontWeight)), size: size) ?? .systemFont(ofSize: size, weight: weight)
    }
    #endif
}
