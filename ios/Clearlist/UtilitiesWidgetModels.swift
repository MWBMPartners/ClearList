//
//  UtilitiesWidgetModels.swift
//  Clearlist
//
//  Pure, Foundation-only widget logic that the app, the widget extension and its unit tests share. Today that is
//  `WidgetStyleResolver`, the one rule that decides how a widget draws in each rendering context
//  (docs/widgets/DESIGN.md W3, W4). Android mirrors it in `WidgetLook.kt`.
//

import Foundation

/// The WidgetKit kind strings, one per widget (docs/widgets/DESIGN.md §5, W14).
nonisolated enum WidgetKinds {
    static let list = "ClearlistWidget"
    static let today = "TodayWidget"
    static let group = "GroupWidget"
    static let chores = "ChoresWidget"
    static let inbox = "InboxWidget"
    static let nowNext = "TripNowNextWidget"
    /// The kinds the list snapshot feeds (W14: "`writeWidgetData` changed").
    static let snapshotFed = [list, today, group, chores]
}

/// A widget's "Style" option: the app's style, or one fixed style (W3). Raw values match the `WidgetStyleOption` AppEnum.
nonisolated enum WidgetStyleChoice: String, CaseIterable, Sendable {
    case matchApp, native, ledger, tint, soft, compact
}

/// Which typefaces a widget draws in (W5).
nonisolated enum TypefaceKind: Equatable, Sendable {
    /// The system font: accessory families, the Dynamic Island, the Watch.
    case system
    /// The style's bundled faces (`FontFamily`): Home Screen families and the Live Activity card.
    case bundled
}

nonisolated enum WidgetStyleResolver {
    /// What the widget is being drawn into.
    struct Context: Equatable, Sendable {
        /// `widgetRenderingMode == .fullColor` (not tinted, clear or vibrant).
        var isFullColor: Bool
        /// `showsWidgetContainerBackground`.
        var showsContainerBackground: Bool
        /// A Lock Screen accessory family.
        var isAccessory: Bool

        init(isFullColor: Bool = true, showsContainerBackground: Bool = true, isAccessory: Bool = false) {
            self.isFullColor = isFullColor
            self.showsContainerBackground = showsContainerBackground
            self.isAccessory = isAccessory
        }
    }

    struct Look: Equatable, Sendable {
        let style: AppStyle
        /// True only in full colour with the container background shown; otherwise every fill is dropped (§3.1).
        let fills: Bool
        let typeface: TypefaceKind
    }

    /// The mirrored app style; anything missing or unknown is Native (W2).
    static func appStyle(raw: String?) -> AppStyle {
        raw.flatMap(AppStyle.init(rawValue:)) ?? .native
    }

    static func look(option: WidgetStyleChoice, appStyleRaw: String?, context: Context) -> Look {
        let style: AppStyle
        switch option {
        case .matchApp: style = appStyle(raw: appStyleRaw)
        case .native: style = .native
        case .ledger: style = .ledger
        case .tint: style = .tint
        case .soft: style = .soft
        case .compact: style = .compact
        }
        let fills = context.isFullColor && context.showsContainerBackground && !context.isAccessory
        return Look(style: style, fills: fills, typeface: context.isAccessory ? .system : .bundled)
    }
}
