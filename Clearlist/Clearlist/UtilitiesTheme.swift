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

    /// Signature brand accent — the one dominant colour for primary chrome,
    /// CTAs and highlights (per-list colours stay as small secondary accents).
    static let brand = Color(hex: "#5B54E8")        // electric indigo
    static let brandBright = Color(hex: "#8A63F4")  // violet

    /// Diagonal brand gradient for hero surfaces and primary buttons.
    static let brandGradient = LinearGradient(
        colors: [brand, brandBright],
        startPoint: .topLeading, endPoint: .bottomTrailing
    )

    /// A faint brand wash for tinted backgrounds.
    static func brandWash(_ opacity: Double = 0.08) -> Color { brand.opacity(opacity) }

    // MARK: Shape & motion tokens

    /// Standard corner radii.
    enum Radius {
        static let card: CGFloat = 20
        static let hero: CGFloat = 28
        static let control: CGFloat = 14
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

/// Applies the standard Clearlist card appearance:
/// system-background fill, optional accent tint overlay, rounded corners, and drop shadow.
struct CardStyleModifier: ViewModifier {
    var accentColor: Color = .clear

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.card, style: .continuous)
        content
            .background {
                shape.fill(Color.systemBackground)
                shape.fill(accentColor.opacity(0.04))
            }
            .clipShape(shape)
            // Hairline border lifts the card off the grouped background and reads
            // crisp in both light and dark.
            .overlay(shape.strokeBorder(Color.primary.opacity(0.06), lineWidth: 0.5))
            // Layered shadow: a soft ambient one plus a tight contact one for depth.
            .shadow(color: .black.opacity(0.06), radius: 14, x: 0, y: 6)
            .shadow(color: .black.opacity(0.04), radius: 2, x: 0, y: 1)
    }
}

extension View {
    /// Standard card background with an optional per-list accent tint.
    func cardStyle(accentColor: Color = .clear) -> some View {
        modifier(CardStyleModifier(accentColor: accentColor))
    }

    /// A premium brand-gradient hero surface (balance-card style) with a soft
    /// coloured glow. Use for the top-of-screen summary panels.
    func heroGradient(cornerRadius: CGFloat = AppTheme.Radius.hero) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        return self
            .background(AppTheme.brandGradient)
            .clipShape(shape)
            .overlay(shape.strokeBorder(Color.white.opacity(0.12), lineWidth: 0.5))
            .shadow(color: AppTheme.brand.opacity(0.35), radius: 20, x: 0, y: 10)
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

/// Applies Liquid Glass capsule pill styling used on quick-add chips and
/// suggestion strips. Selected chips carry an accent-tinted wash.
struct ChipStyleModifier: ViewModifier {
    let color: Color
    var isSelected: Bool = false

    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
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

/// Full-width, rounded-rect CTA button label styled as prominent Liquid Glass.
struct AccentButtonModifier: ViewModifier {
    let color: Color

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: AppTheme.Radius.control, style: .continuous)
        content
            .font(.system(size: 17, weight: .semibold))
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            // Soft vertical gradient + a colour-matched glow reads more premium
            // than a flat fill, while still honouring the passed (or disabled) colour.
            .background(
                LinearGradient(colors: [color, color.mix(with: .black, by: 0.16)],
                               startPoint: .top, endPoint: .bottom)
            )
            .clipShape(shape)
            .overlay(shape.strokeBorder(Color.white.opacity(0.14), lineWidth: 0.5))
            .shadow(color: color.opacity(0.35), radius: 12, x: 0, y: 6)
    }
}

extension View {
    /// Styled full-width CTA button label. Pass the resolved `color` (including disabled state).
    func accentButton(color: Color) -> some View {
        modifier(AccentButtonModifier(color: color))
    }
}
