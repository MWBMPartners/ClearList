//
//  UtilitiesGlass.swift
//  Clearlist
//
//  Liquid Glass helpers (iOS 26 / macOS 26 "Tahoe").
//
//  The deployment target is iOS 26.2, so the `glassEffect` family is always
//  available — no `#available` guards needed — and it's pure SwiftUI, so it
//  compiles on every platform the app targets (no `canImport` guard either).
//
//  These wrappers keep Liquid Glass usage consistent across the app and bake in
//  the two rules that matter:
//    1. NEVER nest Liquid Glass inside Liquid Glass. Glass can't sample glass —
//       it samples the *content* behind it. A Material backing (e.g.
//       `.regularMaterial`) is fine as a base; glass elements live on top.
//    2. Group multiple glass shapes in a `GlassEffectContainer` so they share a
//       sampling region and blend/morph when near each other.
//
//  Use glass for *floating chrome* (bars, controls, pills, FABs) — the things
//  that hover over content. Keep scrolling *content* (list cards, rows) opaque
//  so it stays legible; that's the intended Liquid Glass hierarchy.
//

import SwiftUI

extension View {

    /// A floating chrome panel (toolbars, docks, accessory bars) that hovers
    /// over scrolling content. Pass `tint` for a subtle accent wash.
    func glassPanel(_ cornerRadius: CGFloat = 24, tint: Color? = nil) -> some View {
        glassEffect(Glass.regular.tinted(tint), in: .rect(cornerRadius: cornerRadius))
    }

    /// Capsule pill for chips and small buttons. Selected pills get a stronger
    /// `accent` wash; unselected pills get a faint one (or none if `accent` nil).
    func glassPill(accent: Color? = nil, selected: Bool = false, interactive: Bool = true) -> some View {
        var glass = Glass.regular
        if let accent {
            glass = glass.tint(accent.opacity(selected ? 0.55 : 0.18))
        } else if selected {
            glass = glass.tint(Color.accentColor.opacity(0.5))
        }
        if interactive { glass = glass.interactive() }
        return glassEffect(glass, in: .capsule)
    }

    /// Circular glass for icon buttons (mic, camera, FABs, …).
    func glassCircle(tint: Color? = nil, interactive: Bool = true) -> some View {
        var glass = Glass.regular.tinted(tint)
        if interactive { glass = glass.interactive() }
        return glassEffect(glass, in: .circle)
    }

    /// Prominent, fully-tinted glass for a primary call-to-action surface.
    /// Reads as a coloured button with the Liquid Glass shimmer/refraction.
    func glassCTA(_ color: Color, cornerRadius: CGFloat = 16) -> some View {
        glassEffect(Glass.regular.tint(color).interactive(), in: .rect(cornerRadius: cornerRadius))
    }
}

private extension Glass {
    /// Applies a tint only when a colour is provided (keeps call sites terse).
    func tinted(_ color: Color?) -> Glass {
        guard let color else { return self }
        return tint(color)
    }
}
