//
//  Theme.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import Combine

// MARK: - App Theme

/// Central theme namespace. Color(hex:) lives in UtilitiesExtensions.swift.
enum AppTheme {

    // MARK: Palette

    /// Ten named accent colours used throughout the app.
    enum Palette {
        static let teal    = Color(hex: "#2DD4BF")
        static let coral   = Color(hex: "#FF6B6B")
        static let indigo  = Color(hex: "#5856D6")
        static let amber   = Color(hex: "#FFCC00")
        static let emerald = Color(hex: "#34C759")
        static let rose    = Color(hex: "#FF2D55")
        static let violet  = Color(hex: "#AF52DE")
        static let sky     = Color(hex: "#5AC8FA")
        static let orange  = Color(hex: "#FF9500")
        static let slate   = Color(hex: "#636366")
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
        content
            .background {
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(Color.systemBackground)
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .fill(accentColor.opacity(0.035))
            }
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .shadow(color: .black.opacity(0.07), radius: 8, x: 0, y: 2)
    }
}

extension View {
    /// Standard card background with an optional per-list accent tint.
    func cardStyle(accentColor: Color = .clear) -> some View {
        modifier(CardStyleModifier(accentColor: accentColor))
    }
}

// MARK: - Chip Style

/// Applies capsule pill styling used on quick-add chips and suggestion strips.
struct ChipStyleModifier: ViewModifier {
    let color: Color
    var isSelected: Bool = false

    func body(content: Content) -> some View {
        content
            .padding(.horizontal, 12)
            .padding(.vertical, 7)
            .background(
                isSelected ? color.opacity(0.12) : Color.secondarySystemBackground,
                in: Capsule()
            )
    }
}

extension View {
    /// Capsule pill style for chips. Pass `isSelected: true` to tint with `color`.
    func chipStyle(color: Color, isSelected: Bool = false) -> some View {
        modifier(ChipStyleModifier(color: color, isSelected: isSelected))
    }
}

// MARK: - Accent Button

/// Full-width, filled, rounded-rect CTA button label style.
struct AccentButtonModifier: ViewModifier {
    let color: Color

    func body(content: Content) -> some View {
        content
            .font(.system(size: 17, weight: .semibold))
            .foregroundStyle(.white)
            .frame(maxWidth: .infinity)
            .padding(.vertical, 16)
            .background(color, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
    }
}

extension View {
    /// Styled full-width CTA button label. Pass the resolved `color` (including disabled state).
    func accentButton(color: Color) -> some View {
        modifier(AccentButtonModifier(color: color))
    }
}
