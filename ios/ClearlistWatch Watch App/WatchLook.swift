//
//  WatchLook.swift
//  ClearlistWatch
//
//  How the Watch looks in each of the five app styles (docs/widgets/DESIGN.md §3.3 "Watch, on the wrist", S58): the
//  phone sends the style in its context, and this maps it to on-wrist colours, row fills and digits. The canvas is
//  black in every style. The Watch has no bundled fonts, so Ledger and Compact use the system monospaced face for
//  digits and the others the rounded one (W4's accessory digits).
//

import SwiftUI

struct WatchLook {
    let style: AppStyle
    let theme: Theme
    /// The list's colours in this style, or nil on Home before a list is known.
    let list: ListColors?

    /// `styleRaw` is the phone's `AppStyle` raw value (Native when it is missing or unknown); `listHex` the list's colour.
    init(styleRaw: String?, listHex: String? = nil) {
        let style = WidgetStyleResolver.appStyle(raw: styleRaw)
        self.style = style
        theme = Theme.theme(for: style)
        list = listHex.map { ListColors(hex: $0, style: style) }
    }

    var isCompact: Bool { style == .compact }

    /// Row text: 17 pt [15].
    var rowSize: CGFloat { isCompact ? 15 : 17 }

    // MARK: Colour

    static let canvas = Color.black

    var text: Color {
        switch style {
        case .native: return .primary
        case .tint: return .white
        default: return theme.text
        }
    }

    var secondaryText: Color {
        switch style {
        case .native: return .secondary
        case .tint: return .white.opacity(0.85)
        default: return theme.textSecondary
        }
    }

    var tickedText: Color { style == .tint ? .white.opacity(0.55) : theme.textTertiary }

    /// The list's colour for rings, buttons and ticks: the style's accent, white on Tint and Ledger's ink.
    var accent: Color {
        switch style {
        case .ledger: return theme.text
        case .tint: return .white
        default: return list?.base ?? theme.accent
        }
    }

    /// What goes on a filled `accent` control.
    var onAccent: Color {
        switch style {
        case .ledger: return theme.onCTA
        case .tint: return list?.widgetFill ?? .black
        default: return list?.onBase ?? .white
        }
    }

    var track: Color {
        switch style {
        case .native: return accent.opacity(0.18)
        case .tint: return .white.opacity(0.25)
        case .ledger: return theme.separator
        default: return theme.track
        }
    }

    var pending: Color {
        switch style {
        case .native: return .secondary
        case .ledger: return theme.text
        case .tint: return .white.opacity(0.85)
        default: return theme.textSecondary
        }
    }

    var warning: Color { Color.warningText }

    // MARK: Rows

    /// A row's corner radius; Ledger's are square.
    var rowRadius: CGFloat {
        switch style {
        case .native: return 12
        case .ledger: return 0
        case .tint: return 12
        case .soft: return 18
        case .compact: return 10
        }
    }

    /// The row fill: nil is the system default (Native) or no fill (Ledger, which draws a hairline instead).
    var rowFill: Color? {
        switch style {
        case .native, .ledger: return nil
        case .tint: return list?.widgetFill ?? Color(hex: "#3F3E9A")
        case .soft, .compact: return theme.surface
        }
    }

    var hasRule: Bool { style == .ledger }

    // MARK: Type

    func font(_ size: CGFloat, weight: Font.Weight = .regular) -> Font {
        .system(size: size, weight: theme.adjusted(weight))
    }

    /// Digits: rounded bold (Native, Soft, Tint), monospaced medium (Ledger, Compact).
    func countFont(_ size: CGFloat) -> Font {
        switch style {
        case .native, .soft, .tint: return .system(size: size, weight: .bold, design: .rounded)
        case .ledger, .compact: return .system(size: size, weight: .medium, design: .monospaced)
        }
    }

    /// A section label's text: capitals where the style sets them.
    func label(_ text: String) -> String { theme.capitalHeaders ? text.uppercased() : text }
}

// MARK: - Pieces

/// A row's background in the style (§3.3): the system default, a hairline, or a rounded fill.
struct WatchRowBackground: ViewModifier {
    let look: WatchLook

    func body(content: Content) -> some View {
        content.listRowBackground(background)
    }

    @ViewBuilder private var background: some View {
        if let fill = look.rowFill {
            RoundedRectangle(cornerRadius: look.rowRadius, style: .continuous).fill(fill)
        } else if look.hasRule {
            VStack(spacing: 0) {
                Spacer(minLength: 0)
                Rectangle().fill(look.theme.separator).frame(height: 0.5)
            }
        } else {
            Color.clear.background(.fill.tertiary, in: RoundedRectangle(cornerRadius: look.rowRadius, style: .continuous))
        }
    }
}

extension View {
    func watchRow(_ look: WatchLook) -> some View { modifier(WatchRowBackground(look: look)) }
}

/// The ring with the count in its centre (§8.4: 48 pt).
struct WatchRing: View {
    let look: WatchLook
    let progress: Double
    let text: String
    var diameter: CGFloat = 48
    var captionSize: CGFloat = 15

    var body: some View {
        ZStack {
            Circle().stroke(look.track, lineWidth: look.style == .ledger ? 1.5 : 5)
            Circle().trim(from: 0, to: max(0, min(progress, 1)))
                .stroke(look.accent, style: StrokeStyle(lineWidth: look.style == .ledger ? 1.5 : 5,
                                                        lineCap: look.style == .ledger ? .butt : .round))
                .rotationEffect(.degrees(-90))
            Text(text).font(look.countFont(captionSize)).foregroundStyle(look.text)
                .minimumScaleFactor(0.5).lineLimit(1)
        }
        .frame(width: diameter, height: diameter)
        .accessibilityHidden(true)
    }
}

/// The marker before a row: the tick button's circle or check, the clock, or the refused bullet.
struct WatchMarker: View {
    let look: WatchLook
    let item: WidgetItemSnapshot

    var body: some View {
        Group {
            if item.isChecked {
                Image(systemName: "checkmark.circle.fill").foregroundStyle(look.accent)
            } else {
                switch WatchTick.marker(item) {
                case .clock: Image(systemName: "clock").foregroundStyle(look.pending)
                case .bullet: Image(systemName: "circle.fill").font(.system(size: 4)).foregroundStyle(look.tickedText)
                case .button: Image(systemName: "circle").foregroundStyle(look.accent.opacity(0.85))
                }
            }
        }
        .font(.system(size: 18))
        .frame(width: 22)
        .accessibilityHidden(true)
    }
}
