//
//  UtilitiesStyleCore.swift
//  Clearlist
//
//  The Foundation-only core of the style system: the five styles, sRGB mixing, WCAG contrast and the two
//  derived list colours widgets need. Compiled into the app, the widget extension and the Watch app
//  (docs/widgets/DESIGN.md W1, W6).
//

import Foundation

// MARK: - Style

nonisolated enum AppStyle: String, CaseIterable, Identifiable {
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

// MARK: - RGB

/// sRGB channels 0…1, for mixing list colours without resolving SwiftUI colours.
nonisolated struct RGB: Equatable {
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

    /// How much of a colour of this relative luminance to keep (the rest is black) for Apple's white switch knob to show on
    /// it at 3:1, WCAG's bar for a control. 1 where it shows already. The share is of linear light.
    static func shareUnderWhiteKnob(ofLuminance luminance: Double) -> Double {
        let most = 1.05 / 3.1 - 0.05
        return luminance <= most ? 1 : most / luminance
    }

    /// Whether white text reads at 4.5:1 on a fill of this relative luminance.
    static func whiteReads(onLuminance luminance: Double) -> Bool { 1.05 / (luminance + 0.05) >= 4.5 }
}

// MARK: - Contrast

/// Keeps an accent readable: the lowest-contrast list colours (Amber on white, navy on black)
/// are mixed toward black or white, in 2% steps, until they reach `minimum` against the
/// background. Pure maths on "#RRGGBB" strings, shared with the widget extension.
nonisolated enum AccentContrast {
    /// WCAG's bar for large text and graphics.
    static let minimum = 3.0

    private static func channels(_ hex: String) -> (Double, Double, Double) {
        let digits = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
        guard digits.count == 6, let value = UInt32(digits, radix: 16) else { return (0.5, 0.5, 0.5) }
        return (Double(value >> 16 & 0xFF) / 255, Double(value >> 8 & 0xFF) / 255, Double(value & 0xFF) / 255)
    }

    private static func luminance(_ c: (Double, Double, Double)) -> Double {
        func lin(_ v: Double) -> Double { v <= 0.03928 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4) }
        return 0.2126 * lin(c.0) + 0.7152 * lin(c.1) + 0.0722 * lin(c.2)
    }

    /// WCAG contrast ratio, 1...21.
    static func ratio(_ a: String, _ b: String) -> Double {
        let la = luminance(channels(a)), lb = luminance(channels(b))
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /// The lowest contrast `hex` has against any of `backgrounds`.
    static func ratio(_ hex: String, onAll backgrounds: [String]) -> Double {
        backgrounds.map { ratio(hex, $0) }.min() ?? .infinity
    }

    /// `hex` laid over `background` at `opacity`, as the colour the eye sees.
    static func composited(_ hex: String, opacity: Double, over background: String) -> String {
        let a = channels(hex), b = channels(background)
        return Self.hex((b.0 + (a.0 - b.0) * opacity, b.1 + (a.1 - b.1) * opacity, b.2 + (a.2 - b.2) * opacity))
    }

    /// `hex` with `fraction` of black laid over it, as the flip clock's bottom half (7%).
    static func darkened(_ hex: String, by fraction: Double) -> String {
        let c = channels(hex)
        return Self.hex((c.0 * (1 - fraction), c.1 * (1 - fraction), c.2 * (1 - fraction)))
    }

    static func hex(_ c: (Double, Double, Double)) -> String {
        func byte(_ v: Double) -> Int { Int((min(max(v, 0), 1) * 255).rounded()) }
        return String(format: "#%02X%02X%02X", byte(c.0), byte(c.1), byte(c.2))
    }

    /// `hex`, or the nearest mix toward black (light background) or white (dark one) that
    /// reaches `minimum` against `background`.
    static func readable(_ hex: String, on background: String, minimum: Double = AccentContrast.minimum) -> String {
        readable(hex, onAll: [background], minimum: minimum)
    }

    /// `hex`, or the nearest mix that reaches `minimum` against every one of `backgrounds` (a card and its
    /// darker half). The mix goes toward black when the first background is light, white when dark.
    static func readable(_ hex: String, onAll backgrounds: [String], minimum: Double = AccentContrast.minimum) -> String {
        if ratio(hex, onAll: backgrounds) >= minimum { return hex }
        let c = channels(hex)
        let target: Double = luminance(channels(backgrounds.first ?? "#FFFFFF")) > 0.5 ? 0 : 1
        for step in 1...50 {
            let t = Double(step) * 0.02
            let mixed = (c.0 + (target - c.0) * t, c.1 + (target - c.1) * t, c.2 + (target - c.2) * t)
            let candidate = Self.hex(mixed)
            if ratio(candidate, onAll: backgrounds) >= minimum { return candidate }
        }
        return Self.hex((target, target, target))
    }
}

// MARK: - Widget colours

/// The two list-colour tokens widgets add (docs/widgets/DESIGN.md W6), as hex strings so they need no SwiftUI.
/// Android's `ListColors.kt` has the same functions.
nonisolated enum WidgetColorMaths {
    /// Tint's wash for white text: the light base (`mixed(.black, 0.28)`), darkened until white reads on it at
    /// 6.0:1; dark mode mixes that 30% toward Tint's dark canvas, #121216.
    static func widgetFill(hex: String) -> (light: String, dark: String) {
        let base = RGB(hex: hex).mixed(with: .black, 0.28).hex
        let light = AccentContrast.readable(base, on: "#FFFFFF", minimum: 6.0)
        return (light, RGB(hex: light).mixed(with: RGB(hex: "#121216"), 0.3).hex)
    }

    /// Soft's ring and "+" fill: the colour 40% toward white (light), 30% (dark).
    static func pastel(hex: String) -> (light: String, dark: String) {
        let rgb = RGB(hex: hex)
        return (rgb.mixed(with: .white, 0.4).hex, rgb.mixed(with: .white, 0.3).hex)
    }
}
