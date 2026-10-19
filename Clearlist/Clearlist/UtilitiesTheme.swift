//
//  Theme.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI

// MARK: - App Theme

/// Central theme namespace. Color(hex:) lives in UtilitiesExtensions.swift.
enum AppTheme {

    // MARK: Brand

    /// The current style's accent — the one dominant colour for primary chrome,
    /// CTAs and highlights (per-list colours stay as small secondary accents).
    static var brand: Color { Theme.current.accent }

    /// The accent as a fill for hero surfaces and primary buttons (flat: none
    /// of the styles use gradients).
    static var brandGradient: LinearGradient {
        LinearGradient(colors: [Theme.current.accentFill, Theme.current.accentFill], startPoint: .top, endPoint: .bottom)
    }

    /// A faint brand wash for tinted backgrounds.
    static func brandWash(_ opacity: Double = 0.08) -> Color { brand.opacity(opacity) }

    // MARK: Shape & motion tokens

    /// Standard corner radii, from the current style.
    enum Radius {
        static var card: CGFloat { Theme.current.cardRadius }
        static var hero: CGFloat { max(Theme.current.cardRadius, Theme.current.style == .ledger ? 0 : 16) }
        static var control: CGFloat { min(Theme.current.fieldRadius, 14) }
    }

    /// Shared spring presets so motion feels consistent across the app.
    enum Motion {
        /// General content transitions (cards appearing, layout shifts).
        static let spring = Animation.spring(response: 0.42, dampingFraction: 0.78)
        /// Snappy feedback for taps/toggles.
        static let snappy = Animation.spring(response: 0.3, dampingFraction: 0.72)
        /// A little bounce for celebratory moments (check-off, completion).
        static let bouncy = Animation.spring(response: 0.34, dampingFraction: 0.58)
    }

    // MARK: Preset colour picker

    /// Ordered list for the colour picker in NewListSheet.
    static let presetColors: [(hex: String, label: String)] = [
        ("#2DD4BF", "Teal"),
        ("#FF6B6B", "Coral"),
        ("#34C759", "Emerald"),
        ("#007AFF", "Blue"),
        ("#5856D6", "Indigo"),
        ("#FFCC00", "Amber"),
        ("#FF2D55", "Rose"),
        ("#AF52DE", "Violet"),
        ("#FF9500", "Orange"),
        ("#636366", "Slate"),
    ]

    // MARK: Default accent per list type

    /// Returns the default accent hex for a given list type.
    static func defaultAccentHex(for type: ListType) -> String {
        switch type {
        case .grocery:  return "#34C759"   // emerald
        case .todo:     return "#007AFF"   // blue
        case .packing:  return "#5856D6"   // indigo
        case .gift:     return "#FF2D55"   // rose
        case .general:  return "#636366"   // slate
        }
    }
}

// MARK: - Card Style

/// The current style's card: Native and Soft a plain surface, Ledger a ruled
/// box, Tint a wash of the card's colour, Compact a bordered surface.
struct CardStyleModifier: ViewModifier {
    var accentColor: Color = .clear

    func body(content: Content) -> some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
        content
            .background {
                switch theme.style {
                case .tint:
                    shape.fill(theme.field)
                    shape.fill(accentColor.opacity(0.12))
                default:
                    shape.fill(theme.surface)
                }
            }
            .clipShape(shape)
            .overlay {
                if theme.style == .ledger || theme.style == .compact {
                    shape.strokeBorder(theme.separator, lineWidth: 1)
                }
            }
    }
}

extension View {
    /// Standard card background with an optional per-list accent tint.
    func cardStyle(accentColor: Color = .clear) -> some View {
        modifier(CardStyleModifier(accentColor: accentColor))
    }

    /// A top-of-screen summary panel in the style's accent fill. Text on it
    /// should use `Theme.current.onAccentFill`.
    func heroGradient(cornerRadius: CGFloat = AppTheme.Radius.hero) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        return self
            .background(Theme.current.accentFill)
            .clipShape(shape)
    }
}

// MARK: - Tactile Press Style

/// Subtle spring scale/opacity on press — makes any button feel responsive.
struct TactilePressStyle: ButtonStyle {
    var scale: CGFloat = 0.96
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? scale : 1)
            .opacity(configuration.isPressed ? 0.9 : 1)
            .animation(AppTheme.Motion.snappy, value: configuration.isPressed)
    }
}

extension ButtonStyle where Self == TactilePressStyle {
    /// `.buttonStyle(.tactile)` — spring press feedback.
    static var tactile: TactilePressStyle { TactilePressStyle() }
}

// MARK: - Chip Style

/// The style's chip, used on quick-add chips and suggestion strips. Selected
/// chips carry a wash of `color`.
struct ChipStyleModifier: ViewModifier {
    let color: Color
    var isSelected: Bool = false

    func body(content: Content) -> some View {
        content
            .padding(.horizontal, Theme.current.style == .compact ? 10 : 14)
            .padding(.vertical, Theme.current.style == .compact ? 6 : 8)
            .glassPill(accent: color, selected: isSelected)
    }
}

extension View {
    /// Capsule pill style for chips. Pass `isSelected: true` to tint with `color`.
    func chipStyle(color: Color, isSelected: Bool = false) -> some View {
        modifier(ChipStyleModifier(color: color, isSelected: isSelected))
    }
}

// MARK: - Accent Button

/// Full-width CTA button label in the style's button shape: a capsule, or
/// Compact's rounded rectangle. The style's accent fills with its own text
/// colour; any other colour (a list's, a disabled grey) takes white text.
struct AccentButtonModifier: ViewModifier {
    let color: Color

    func body(content: Content) -> some View {
        let theme = Theme.current
        let isAccent = color == theme.accent || color == theme.cta
        content
            .font(.app(size: 17, weight: .semibold))
            .foregroundStyle(isAccent ? theme.onAccentFill : .white)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .background(isAccent ? theme.accentFill : color,
                        in: RoundedRectangle(cornerRadius: theme.style == .compact ? 10 : 28, style: .continuous))
    }
}

extension View {
    /// Styled full-width CTA button label. Pass the resolved `color` (including disabled state).
    func accentButton(color: Color) -> some View {
        modifier(AccentButtonModifier(color: color))
    }
}
