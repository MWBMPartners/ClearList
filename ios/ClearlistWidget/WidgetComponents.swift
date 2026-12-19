//
//  WidgetComponents.swift
//  ClearlistWidget
//
//  The parts every styled widget is built from (docs/widgets/DESIGN.md §3.1): the progress ring, checkbox, chip,
//  "+" button, header, header rule, progress bar and notice line. Each takes a `WidgetLook` and draws the
//  style's version of itself; none of them knows what the widget's content is.
//

import SwiftUI
import WidgetKit

// MARK: - Ring

/// A progress ring around `center`. Stroke, caps and colours follow the style; `progressColor` overrides the
/// stroke (the budget ring's orange and red).
struct WidgetRing<Center: View>: View {
    let look: WidgetLook
    let progress: Double
    let diameter: CGFloat
    let lineWidth: CGFloat
    var progressColor: Color? = nil
    @ViewBuilder let center: Center

    var body: some View {
        ZStack {
            Circle().stroke(look.ringTrack, lineWidth: lineWidth)
            Circle()
                .trim(from: 0, to: min(max(progress, 0), 1))
                .stroke(progressColor ?? look.ringProgress,
                        style: StrokeStyle(lineWidth: lineWidth, lineCap: look.ringCap))
                .rotationEffect(.degrees(-90))
                .widgetAccentable()
            center
        }
        .frame(width: diameter, height: diameter)
    }
}

// MARK: - Checkbox

/// A row's leading glyph: unticked, ticked, waiting for approval, or not tickable by this person.
struct WidgetCheckbox: View {
    enum State { case unticked, ticked, pending, refused }

    let look: WidgetLook
    let state: State
    var size: CGFloat = 15

    var body: some View {
        Group {
            switch state {
            case .unticked: unticked
            case .ticked: ticked
            case .pending:
                Image(systemName: "clock").font(.system(size: size)).foregroundStyle(look.pendingTint)
            case .refused:
                Circle().fill(look.bulletTint).frame(width: 4, height: 4)
            }
        }
        .frame(width: size, height: size)
    }

    @ViewBuilder private var unticked: some View {
        if look.style == .ledger && look.fills {
            Rectangle().strokeBorder(look.checkboxStroke, lineWidth: look.checkboxWidth)
        } else {
            Circle().strokeBorder(look.checkboxStroke, lineWidth: look.checkboxWidth)
        }
    }

    @ViewBuilder private var ticked: some View {
        if look.style == .ledger && look.fills {
            Rectangle().fill(look.theme.text)
                .overlay(Image(systemName: "checkmark").font(.system(size: size * 0.6, weight: .bold))
                    .foregroundStyle(look.theme.onCTA))
        } else {
            Image(systemName: "checkmark.circle.fill")
                .font(.system(size: size))
                .foregroundStyle(look.tickedTint)
        }
    }
}

// MARK: - Chip

/// A small label: an assignee, or who added the item (phase 2 supplies the content).
struct WidgetChip: View {
    let look: WidgetLook
    let text: String

    var body: some View {
        let font = look.font(look.pt(11, compact: 10), weight: .regular)
        let label = Text(text).font(font).foregroundStyle(look.chipText).lineLimit(1)
            .padding(.horizontal, 6).padding(.vertical, 2)
        switch look.style {
        case .ledger where look.fills:
            label.overlay(Rectangle().strokeBorder(look.theme.separator, lineWidth: 1))
        default:
            if let radius = look.chipRadius, let fill = look.chipFill {
                label.background(fill, in: RoundedRectangle(cornerRadius: radius, style: .continuous))
            } else if let fill = look.chipFill {
                label.background(fill, in: Capsule())
            } else {
                label
            }
        }
    }
}

// MARK: - "+" button

/// The "+" glyph on its style's button. It draws only; the widget wraps it in a `Link` (phase 2).
struct WidgetPlus: View {
    let look: WidgetLook
    var size: CGFloat = 26

    var body: some View {
        let glyph = Image(systemName: "plus").font(.system(size: size * 0.5, weight: .bold))
        Group {
            if !look.fills {
                glyph.foregroundStyle(.primary).widgetAccentable()
            } else {
                switch look.style {
                case .native: glyph.foregroundStyle(look.list.onBase).background(Circle().fill(look.list.base).frame(width: size, height: size))
                case .ledger:
                    glyph.foregroundStyle(look.theme.text)
                        .background(Rectangle().strokeBorder(look.theme.rule, lineWidth: 1).frame(width: size, height: size))
                case .tint: glyph.foregroundStyle(look.list.widgetFill).background(Circle().fill(Color.white).frame(width: size, height: size))
                case .soft: glyph.foregroundStyle(look.list.ink).background(Circle().fill(look.list.pastel).frame(width: size, height: size))
                case .compact:
                    glyph.foregroundStyle(look.theme.onAccentFill)
                        .background(RoundedRectangle(cornerRadius: 6, style: .continuous).fill(look.theme.accentFill).frame(width: size, height: size))
                }
            }
        }
        .frame(width: size, height: size)
    }
}

/// The Approve glyph (Chores, phase 2): the "+" button's twin with a check.
struct WidgetApproveGlyph: View {
    let look: WidgetLook
    var size: CGFloat = 26

    var body: some View {
        let glyph = Image(systemName: "checkmark").font(.system(size: size * 0.5, weight: .bold))
        Group {
            if !look.fills {
                glyph.foregroundStyle(.primary).widgetAccentable()
            } else {
                switch look.style {
                case .native: glyph.foregroundStyle(look.list.onBase).background(Circle().fill(look.list.base).frame(width: size, height: size))
                case .ledger:
                    glyph.foregroundStyle(look.theme.text)
                        .background(Rectangle().strokeBorder(look.theme.rule, lineWidth: 1).frame(width: size, height: size))
                case .tint: glyph.foregroundStyle(look.list.widgetFill).background(Circle().fill(Color.white).frame(width: size, height: size))
                case .soft: glyph.foregroundStyle(look.list.ink).background(Circle().fill(look.list.pastel).frame(width: size, height: size))
                case .compact:
                    glyph.foregroundStyle(look.theme.onAccentFill)
                        .background(RoundedRectangle(cornerRadius: 6, style: .continuous).fill(look.theme.accentFill).frame(width: size, height: size))
                }
            }
        }
        .frame(width: size, height: size)
    }
}

// MARK: - Header

/// The list marker, emoji and name, then `trailing` (the count and its ring); `action` sits after them, outside the
/// spoken label so a "+" link stays reachable.
struct WidgetHeader<Trailing: View, Action: View>: View {
    let look: WidgetLook
    let emoji: String
    let name: String
    let emojiSize: CGFloat
    let nameSize: CGFloat
    /// Spoken as one sentence.
    let spoken: String
    /// Redact the name where the system hides names (`privacySensitive`, W25).
    var hideName: Bool = false
    @ViewBuilder let trailing: Trailing
    @ViewBuilder let action: Action

    var body: some View {
        HStack(spacing: 5) {
            HStack(spacing: 5) {
                if let marker = look.markerSize {
                    Circle().fill(look.markerColor).frame(width: marker, height: marker).widgetAccentable()
                }
                Text(emoji).font(.system(size: emojiSize)).privacySensitive(hideName)
                Text(name)
                    .font(look.font(nameSize, weight: .semibold))
                    .lineLimit(1)
                    .privacySensitive(hideName)
                Spacer(minLength: 4)
                trailing
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(spoken)
            action
        }
    }
}

/// The rule under the header: 0.5 pt (Native, Compact), 1 pt (Ledger), none (Tint, Soft).
struct WidgetHeaderRule: View {
    let look: WidgetLook

    var body: some View {
        if let rule = look.headerRule {
            Rectangle().fill(rule.color).frame(height: rule.width)
        }
    }
}

/// The hairline between rows (Ledger and Compact).
struct WidgetRowSeparator: View {
    let look: WidgetLook

    var body: some View {
        if let color = look.rowSeparator {
            Rectangle().fill(color).frame(height: 0.5)
        }
    }
}

// MARK: - Progress bar

struct WidgetProgressBar: View {
    let look: WidgetLook
    let progress: Double

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                RoundedRectangle(cornerRadius: look.barRadius, style: .continuous).fill(look.barTrack)
                RoundedRectangle(cornerRadius: look.barRadius, style: .continuous)
                    .fill(look.barFill)
                    .frame(width: max(0, geo.size.width * min(max(progress, 0), 1)))
                    .widgetAccentable()
            }
        }
        .frame(height: look.barHeight)
    }
}

// MARK: - Notice line

/// A one-line notice ("Couldn't approve. Open ClearList to try again."): warning text, or white with a triangle
/// on Tint's wash.
struct WidgetNoticeLine: View {
    let look: WidgetLook
    let text: String

    var body: some View {
        HStack(spacing: 4) {
            if look.style == .tint && look.fills {
                Image(systemName: "exclamationmark.triangle.fill").font(.system(size: 11))
            }
            Text(text).font(look.font(11, weight: .medium)).lineLimit(2)
        }
        .foregroundStyle(look.noticeText)
    }
}

// MARK: - Panel

/// Soft's panel under the medium and large row area; a plain container everywhere else.
struct WidgetPanel<Content: View>: View {
    let look: WidgetLook
    @ViewBuilder let content: Content

    var body: some View {
        if let fill = look.panelFill {
            content
                .padding(.horizontal, 8).padding(.vertical, 4)
                .background(fill, in: ContainerRelativeShape())
        } else {
            content
        }
    }
}
