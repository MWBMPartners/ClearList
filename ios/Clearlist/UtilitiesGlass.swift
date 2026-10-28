//
//  UtilitiesGlass.swift
//  Clearlist
//
//  Chips and small pill buttons in the current style. None of the five styles
//  uses Liquid Glass: each draws solid fills from its theme, so this keeps its
//  name but reads `Theme.current`.
//

import SwiftUI

extension View {

    /// Capsule pill for chips and small buttons. Selected pills get a stronger
    /// `accent` wash; unselected pills the style's chip fill.
    func glassPill(accent: Color? = nil, selected: Bool = false) -> some View {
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
}
