//
//  UtilitiesGlass.swift
//  Clearlist
//
//  Floating chrome (bars, controls, pills, round buttons) in the current
//  style. None of the five styles uses Liquid Glass: each draws solid fills
//  from its theme, so these keep their names but read `Theme.current`.
//

import SwiftUI

extension View {

    /// A floating chrome panel (toolbars, docks, accessory bars) over scrolling
    /// content. Pass `tint` for a subtle accent wash.
    func glassPanel(_ cornerRadius: CGFloat = 24, tint: Color? = nil) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        return background {
            shape.fill(Theme.current.surface)
            if let tint { shape.fill(tint) }
        }
    }

    /// Capsule pill for chips and small buttons. Selected pills get a stronger
    /// `accent` wash; unselected pills the style's chip fill.
    func glassPill(accent: Color? = nil, selected: Bool = false, interactive: Bool = true) -> some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.style == .compact ? theme.chipRadius : 100, style: .continuous)
        return background {
            if selected {
                shape.fill(accent ?? theme.accent).opacity(0.18)
            } else {
                shape.fill(theme.style == .soft ? theme.surface : theme.field)
            }
        }
        .overlay {
            if theme.style == .ledger && !selected { shape.strokeBorder(theme.separator, lineWidth: 1) }
        }
    }

    /// Circular button background for icons (mic, camera, FABs, …).
    func glassCircle(tint: Color? = nil, interactive: Bool = true) -> some View {
        background {
            Circle().fill(Theme.current.field)
            if let tint { Circle().fill(tint.opacity(0.22)) }
        }
    }

    /// A filled primary call-to-action surface in `color`.
    func glassCTA(_ color: Color, cornerRadius: CGFloat = 16) -> some View {
        background(color, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}
