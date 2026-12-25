//
//  ViewsComponentsStyleKit.swift
//  Clearlist
//
//  Pieces each style draws its own way: the bottom tab bar (every style but
//  Native, which keeps the system one), section titles, a list's colour
//  marker, header buttons, grouped-card row backgrounds and progress bars.
//

import SwiftData
import SwiftUI

// MARK: - Bottom tab bar

/// The app's tabs for Ledger, Tint, Soft and Compact, with New list where the
/// design puts it (on the Lists tab only).
struct StyleTabBar: View {
    @Binding var selection: ShellTab
    /// V1's two unless the V2 shell passes its own.
    var onNewList: (() -> Void)?

    /// As wide as a phone at most, so a wide screen (Analytics on an iPad or an
    /// unfolded Duo, a phone on its side) doesn't stretch it edge to edge.
    private static let maxWidth: CGFloat = 480

    #if canImport(UIKit)
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    #endif
    /// Where the system's bars stand down the side, the bar does too: the
    /// screen's `styleRail` carries the tabs then, and this steps aside.
    @Environment(\.verticalBarEdge) private var verticalBarEdge

    /// Wide screens keep the bar bottom leading, where it sits in the Lists
    /// column beside an open list, so switching tabs doesn't move it.
    private var alignment: Alignment {
        #if canImport(UIKit)
        horizontalSizeClass == .regular ? .leading : .center
        #else
        .leading
        #endif
    }

    var body: some View {
        let theme = Theme.current
        if StyleBarPlacement.resolve(style: theme.style, verticalEdge: verticalBarEdge) == .bottom {
            Group {
                switch theme.style {
                case .native: EmptyView()
                case .ledger: ledger(theme)
                case .tint: tint(theme)
                case .soft: soft(theme)
                case .compact: compact(theme)
                }
            }
            .frame(maxWidth: Self.maxWidth)
            .frame(maxWidth: .infinity, alignment: alignment)
            .background(theme.canvas.ignoresSafeArea(edges: .bottom))
        }
    }

    /// Underlined text tabs on the left, a black New list capsule on the right.
    private func ledger(_ theme: Theme) -> some View {
        HStack {
            HStack(spacing: 24) {
                ForEach(ShellTab.bar) { item in
                    let selected = selection == item
                    tab(item) {
                        Text(item.title)
                            .font(.app(size: 15, weight: selected ? .medium : .regular))
                            .foregroundStyle(selected ? theme.text : theme.textSecondary)
                            .padding(.vertical, 12)
                            .overlay(alignment: .bottom) {
                                if selected { Rectangle().fill(theme.text).frame(height: 2).offset(y: -4) }
                            }
                    }
                }
            }
            Spacer()
            if let onNewList {
                // The capsule where it fits; a round + in a narrow Lists column
                // (beside an open list on a wide screen).
                ViewThatFits(in: .horizontal) {
                    newListButton(onNewList) {
                        Label("New List", systemImage: "plus")
                            .font(.app(size: 15, weight: .medium))
                            .padding(.horizontal, 20)
                            .frame(height: 48)
                            .foregroundStyle(theme.onCTA)
                            .background(theme.cta, in: Capsule())
                            .fixedSize()
                    }
                    newListButton(onNewList) {
                        Image(systemName: "plus")
                            .font(.app(size: 17, weight: .medium))
                            .foregroundStyle(theme.onCTA)
                            .frame(width: 48, height: 48)
                            .background(theme.cta, in: Circle())
                    }
                    .accessibilityLabel("New List")
                }
            }
        }
        .padding(.horizontal, 24)
        .padding(.vertical, 6)
    }

    /// A full-width New list capsule, small tabs centred below it.
    private func tint(_ theme: Theme) -> some View {
        VStack(spacing: 6) {
            if let onNewList {
                newListButton(onNewList) {
                    Label("New List", systemImage: "plus")
                        .font(.app(size: 16, weight: .semibold))
                        .frame(maxWidth: .infinity)
                        .frame(height: 52)
                        .foregroundStyle(theme.onCTA)
                        .background(theme.cta, in: Capsule())
                }
            }
            HStack(spacing: 32) {
                ForEach(ShellTab.bar) { item in
                    let selected = selection == item
                    tab(item) {
                        Label(item.title, systemImage: item.icon)
                            .font(.app(size: 14, weight: selected ? .semibold : .medium))
                            .foregroundStyle(selected ? theme.text : theme.textSecondary)
                            .frame(height: 40)
                    }
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.top, 8)
    }

    /// A white pill of tabs beside a round New list button.
    private func soft(_ theme: Theme) -> some View {
        HStack(spacing: 12) {
            HStack(spacing: 0) {
                ForEach(ShellTab.bar) { item in
                    let selected = selection == item
                    tab(item) {
                        Text(item.title)
                            .font(.app(size: 15, weight: selected ? .semibold : .regular))
                            .foregroundStyle(selected ? theme.onSelection : theme.textSecondary)
                            .frame(maxWidth: .infinity, maxHeight: .infinity)
                            .background(selected ? theme.selection : .clear, in: Capsule())
                    }
                }
            }
            .padding(4)
            .frame(height: 56)
            .background(theme.surface, in: Capsule())
            if let onNewList {
                newListButton(onNewList) {
                    Image(systemName: "plus")
                        .font(.app(size: 22, weight: .semibold))
                        .foregroundStyle(theme.onAccentFill)
                        .frame(width: 56, height: 56)
                        .background(theme.accentFill, in: Circle())
                }
                .accessibilityLabel("New List")
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 6)
    }

    /// A segmented track of icon-and-label tabs.
    private func compact(_ theme: Theme) -> some View {
        HStack(spacing: 0) {
            ForEach(ShellTab.bar) { item in
                let selected = selection == item
                tab(item) {
                    Label(item.title, systemImage: item.icon)
                        .font(.app(size: 14, weight: .semibold))
                        .foregroundStyle(selected ? theme.onSelection : theme.textTertiary)
                        .frame(maxWidth: .infinity)
                        .frame(height: 44)
                        .background {
                            if selected {
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .fill(theme.selection)
                                    .shadow(color: .black.opacity(0.08), radius: 1, y: 1)
                            }
                        }
                }
            }
        }
        .padding(4)
        .background(theme.field, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.vertical, 6)
    }

    private func tab(_ item: ShellTab, @ViewBuilder label: () -> some View) -> some View {
        Button {
            guard selection != item else { return }
            #if canImport(UIKit)
            HapticFeedback.impact(.light)
            #endif
            selection = item
        } label: {
            label().contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(item.title)
        .accessibilityAddTraits(selection == item ? .isSelected : [])
    }

    private func newListButton(_ action: @escaping () -> Void, @ViewBuilder label: () -> some View) -> some View {
        Button(action: action, label: label)
            .buttonStyle(.tactile)
            .accessibilityIdentifier("new-list")
    }
}

extension View {
    /// The system tab bar where the style uses it (Native), hidden where it
    /// draws its own: for each tab's first screen and the screens it pushes.
    /// A modifier, not a branch, so changing style keeps each screen's state.
    func styleTabBarVisibility() -> some View {
        #if canImport(UIKit)
        toolbar(Theme.current.usesSystemTabBar ? .automatic : .hidden, for: .tabBar)
        #else
        self
        #endif
    }
}

// MARK: - Section title

extension View {
    /// The small print under a form's section. `appStyled()` sets the body font, which a plain footer would otherwise take.
    func sectionNote() -> some View { appFont(size: 13).foregroundStyle(Theme.current.textSecondary) }
}

/// A section's title in the style: Native and Compact small capitals, Ledger
/// capitals over a black rule, Tint and Soft a plain semibold label. `detail`
/// sits at the trailing edge (Compact's "13 open", Ledger's "0 / 8").
struct StyleSectionTitle: View {
    let title: String
    var detail: String?
    /// Ledger's rule; false where a header has more than the title.
    var hasRule = true

    var body: some View {
        let theme = Theme.current
        VStack(spacing: 0) {
            Group {
                if let detail {
                    let note = Text(detail).appNumberFont(size: 12)
                    // Large text: the detail goes under a title it would squeeze.
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 5) {
                            words(theme).lineLimit(1)
                            Spacer(minLength: 8)
                            note.lineLimit(1)
                        }
                        VStack(alignment: .leading, spacing: 2) {
                            words(theme)
                            note
                        }
                    }
                } else {
                    words(theme)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .foregroundStyle(theme.textSecondary)
            .padding(.bottom, theme.style == .ledger && hasRule ? 8 : 0)
            if theme.style == .ledger && hasRule {
                Rectangle().fill(theme.rule).frame(height: 1)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }

    private func words(_ theme: Theme) -> some View {
        Text(theme.capitalHeaders ? title.uppercased() : title)
            .appFont(size: theme.style == .ledger || theme.style == .compact ? 12 : 13, weight: weight(theme))
            .tracking(tracking(theme))
            .accessibilityLabel(title)
    }

    private func weight(_ theme: Theme) -> Font.Weight {
        theme.style == .native ? .regular : theme.style == .ledger ? .medium : .semibold
    }

    private func tracking(_ theme: Theme) -> CGFloat {
        switch theme.style {
        case .native: return 0.3
        case .ledger: return 1.2
        case .compact: return 0.4
        case .tint, .soft: return 0
        }
    }
}

// MARK: - List marker

/// A list's colour mark: an icon on a tile (Native, Tint), a dot (Soft), a
/// small square (Compact). Ledger shows none.
struct ListMarker: View {
    let list: ClearList
    /// The tile's side; dots and squares size themselves.
    var size: CGFloat = 30
    @Environment(\.modelContext) private var modelContext

    var body: some View {
        // Sync or iCloud can delete a list while a row still draws it, for a frame before Lists drops the row. Once
        // that deletion is saved, SwiftData can't load the type nothing had read yet (a fatal error): draw nothing.
        if ListViewSafety.isAvailable(list, in: modelContext) { marker }
    }

    private var marker: some View {
        ColorMarker(hex: list.accentColorHex, symbol: ListIcon.symbol(for: list.emoji, type: list.listType), size: size)
    }
}

/// `ListMarker`'s look, for anything with a colour of its own.
struct ColorMarker: View {
    let hex: String
    let symbol: String
    var size: CGFloat = 30

    var body: some View {
        let theme = Theme.current
        let colors = theme.listColors(hex)
        switch theme.style {
        case .native, .tint:
            Image(systemName: symbol)
                .font(.app(size: size * 0.5, weight: .semibold))
                .foregroundStyle(colors.onTile)
                .frame(width: size, height: size)
                .background(colors.tile, in: RoundedRectangle(cornerRadius: size * (theme.style == .tint ? 0.3 : 0.27),
                                                               style: .continuous))
                .accessibilityHidden(true)
        case .soft:
            Circle().fill(colors.base).frame(width: 10, height: 10).accessibilityHidden(true)
        case .compact:
            RoundedRectangle(cornerRadius: 2, style: .continuous).fill(colors.base).frame(width: 8, height: 8)
                .accessibilityHidden(true)
        case .ledger:
            EmptyView()
        }
    }
}

// MARK: - Header button

/// An icon button in a screen's header: Soft's white circle, a bare icon elsewhere.
struct StyleIconButton: View {
    let systemName: String
    let label: String
    var badge = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            StyleIconLabel(systemName: systemName, badge: badge)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

extension Theme {
    /// A shell header's button: Native's system bar item, the other styles' round one.
    /// `label` is what it says; Native says `title` unless `nativeLabel` differs.
    @ViewBuilder
    func barButton(_ title: LocalizedStringKey, symbol: String, label: String, nativeLabel: Text? = nil,
                   badge: Bool = false, action: @escaping () -> Void) -> some View {
        if style == .native {
            Button(action: action) { BarIcon(title, systemImage: symbol) }
                .tint(accent)
                .accessibilityLabel(nativeLabel ?? Text(title))
        } else {
            StyleIconButton(systemName: symbol, label: label, badge: badge, action: action)
        }
    }

}

/// A header button's face, for links that look like `StyleIconButton`.
struct StyleIconLabel: View {
    let systemName: String
    var badge = false

    var body: some View {
        let theme = Theme.current
        Image(systemName: systemName)
            .font(.app(size: 17, weight: .regular))
            .foregroundStyle(theme.style == .native ? theme.accent : theme.style == .soft ? theme.text : theme.textSecondary)
            .frame(width: 44, height: 44)
            .background {
                if theme.style == .soft || theme.style == .native { Circle().fill(theme.surface) }
            }
            .overlay(alignment: .topTrailing) {
                if badge {
                    Circle().fill(theme.accentFill).frame(width: 7, height: 7).offset(x: -9, y: 10)
                }
            }
    }
}

// MARK: - Dismiss button

/// The ✕ that dismisses a card or a strip: one look everywhere (a small glyph
/// in a 24 pt circle) with a 44 × 44 pt tap area. `overhang` lets the target
/// reach into the card's padding without making the card taller.
struct CardDismissButton: View {
    let label: LocalizedStringKey
    var overhang: CGFloat = 10
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: "xmark")
                .font(.app(size: 11, weight: .semibold))
                .foregroundStyle(.secondary)
                .frame(width: 24, height: 24)
                .background(Color.systemFill, in: Circle())
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .padding(.vertical, -overhang)
        .accessibilityLabel(label)
    }
}

// MARK: - Grouped rows

/// Where a row sits in a group drawn as one card (Soft's "All Lists").
enum RowPosition {
    case only, first, middle, last

    init(index: Int, count: Int) {
        switch (index, count) {
        case (_, 1): self = .only
        case (0, _): self = .first
        case (count - 1, _): self = .last
        default: self = .middle
        }
    }

    func shape(radius: CGFloat) -> UnevenRoundedRectangle {
        let top: CGFloat = self == .only || self == .first ? radius : 0
        let bottom: CGFloat = self == .only || self == .last ? radius : 0
        return UnevenRoundedRectangle(topLeadingRadius: top, bottomLeadingRadius: bottom,
                                      bottomTrailingRadius: bottom, topTrailingRadius: top, style: .continuous)
    }
}

// MARK: - Progress bar

struct StyleProgressBar: View {
    let progress: Double
    let color: Color
    var height: CGFloat = 4

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(Theme.current.track)
                Capsule().fill(color)
                    .frame(width: max(height, geo.size.width * min(max(progress, 0), 1)))
                    .opacity(progress > 0 ? 1 : 0.35)
            }
        }
        .frame(height: height)
        .animation(.easeInOut(duration: 0.35), value: progress)
        .accessibilityHidden(true)
    }
}

// MARK: - Style picker

/// Settings ▸ Appearance: the five styles as small previews, each drawn in its
/// own colours and typeface. Choosing one restyles the app at once.
struct StylePicker: View {
    @Binding var selection: AppStyle

    var body: some View {
        HStack(spacing: 0) {
                ForEach(AppStyle.allCases) { style in
                    Button {
                        #if canImport(UIKit)
                        HapticFeedback.impact(.light)
                        #endif
                        withAnimation(.easeInOut(duration: 0.25)) { selection = style }
                    } label: {
                        StyleSwatch(style: style, isSelected: selection == style)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(style.displayName): \(style.summary)")
                    .accessibilityAddTraits(selection == style ? .isSelected : [])
                    .accessibilityIdentifier("style-\(style.rawValue)")
                    .frame(maxWidth: .infinity)
                }
        }
        .padding(.vertical, 4)
    }
}

/// A thumbnail of one style's Lists screen: its canvas, title and three rows.
private struct StyleSwatch: View {
    let style: AppStyle
    let isSelected: Bool

    private static let sample: [(hex: String, width: CGFloat)] = [("#34C759", 0.7), ("#FF2D55", 0.85), ("#007AFF", 0.55)]

    var body: some View {
        let theme = Theme.theme(for: style)
        let current = Theme.current
        VStack(spacing: 6) {
            VStack(alignment: .leading, spacing: 4) {
                RoundedRectangle(cornerRadius: 2).fill(theme.text).frame(width: 20, height: 4)
                    .padding(.bottom, 2)
                ForEach(Array(Self.sample.enumerated()), id: \.offset) { _, row in
                    rowSample(theme, hex: row.hex, width: row.width)
                }
                Spacer(minLength: 0)
                Capsule().fill(theme.cta).frame(height: 5)
                    .opacity(style == .native || style == .compact ? 0 : 1)
            }
            .padding(6)
            .frame(width: 56, height: 84)
            .background(theme.canvas, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay {
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .strokeBorder(isSelected ? current.accent : current.separator, lineWidth: isSelected ? 2.5 : 1)
            }
            Text(style.displayName)
                .font(theme.sans.map { .custom($0.name(for: .semibold), fixedSize: 12) } ?? .system(size: 12, weight: .semibold))
                .lineLimit(1)
                .fixedSize()
                .foregroundStyle(isSelected ? current.accent : current.text)
        }
    }

    @ViewBuilder
    private func rowSample(_ theme: Theme, hex: String, width: CGFloat) -> some View {
        let colors = ListColors(hex: hex, style: style)
        let bar = RoundedRectangle(cornerRadius: 1.5).fill(theme.text.opacity(0.75)).frame(width: 28 * width, height: 3)
        switch style {
        case .native:
            HStack(spacing: 4) {
                RoundedRectangle(cornerRadius: 2).fill(colors.tile).frame(width: 7, height: 7)
                bar
                Spacer(minLength: 0)
            }
            .padding(4)
            .background(theme.surface, in: RoundedRectangle(cornerRadius: 3))
        case .ledger:
            VStack(alignment: .leading, spacing: 3) {
                bar
                Rectangle().fill(theme.separator).frame(height: 1)
            }
            .padding(.vertical, 2)
        case .tint:
            HStack(spacing: 4) {
                RoundedRectangle(cornerRadius: 2).fill(colors.tile).frame(width: 8, height: 8)
                bar
                Spacer(minLength: 0)
            }
            .padding(4)
            .background(colors.wash, in: RoundedRectangle(cornerRadius: 4))
        case .soft:
            HStack(spacing: 4) {
                Circle().fill(colors.base).frame(width: 5, height: 5)
                bar
                Spacer(minLength: 0)
            }
            .padding(5)
            .background(theme.surface, in: RoundedRectangle(cornerRadius: 5))
        case .compact:
            HStack(spacing: 4) {
                RoundedRectangle(cornerRadius: 1).fill(colors.base).frame(width: 4, height: 4)
                bar
                Spacer(minLength: 0)
            }
            .padding(.vertical, 1)
        }
    }
}
