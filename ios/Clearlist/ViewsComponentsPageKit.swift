//
//  ViewsComponentsPageKit.swift
//  Clearlist
//
//  The pieces of the recipe, meal plan and cooking pages (the owner, 25 December 2026), each drawn the style's own way:
//  a page's title, its sections and their cards, rows, tags, chips and the button at its foot. Native groups rows on a
//  white card, Ledger rules them, Tint gives a thing its own colour, Soft rounds and lightens, Compact is small and exact.
//

import SwiftUI

// MARK: - Measures and colours

extension Theme {
    var pageInset: CGFloat { style == .ledger ? 24 : style == .soft ? 20 : 16 }
    var cardInset: CGFloat { style == .ledger ? 0 : style == .compact ? 12 : 16 }
    var pageGap: CGFloat { style == .ledger ? 30 : style == .compact ? 18 : 24 }
    /// Tint's page is white, so its cards take the field grey; Ledger has rules and no cards.
    var cardFill: Color { style == .tint ? field : style == .ledger ? .clear : surface }
    var tagRadius: CGFloat { style == .ledger ? 0 : style == .native ? 8 : style == .compact ? 6 : 14 }
    var bodySize: CGFloat { style == .compact ? 15 : 17 }
    var noteSize: CGFloat { style == .compact ? 12 : 13 }
    var rowHeight: CGFloat { style == .compact ? 44 : 52 }
    var rowWeight: Font.Weight { style == .tint || style == .soft ? .semibold : style == .compact ? .medium : .regular }
}

extension EnvironmentValues {
    /// The colour of what the page or row is about (a recipe's, a plan's). Only Tint shows it.
    @Entry var pageHex: String?
}

struct PageColors {
    /// Text and icons that can be tapped.
    let accent: Color
    /// A solid button, and what goes on it.
    let fill: Color, onFill: Color
    /// A tag or a quiet button, and what goes on it.
    let tag: Color, onTag: Color
    /// Behind the page's title or a row.
    let wash: Color

    init(_ hex: String?) {
        let theme = Theme.current
        let own = theme.style == .tint ? hex.map(theme.listColors) : nil
        accent = own?.ink ?? theme.accent
        fill = own?.base ?? theme.accentFill
        onFill = own?.onBase ?? theme.onAccentFill
        wash = own?.wash ?? theme.field
        switch theme.style {
        case .native: (tag, onTag) = (theme.accent.opacity(0.12), theme.accent)
        case .ledger: (tag, onTag) = (theme.field, theme.text)
        case .tint: (tag, onTag) = (own?.wash ?? theme.surface, own?.ink ?? theme.text)
        case .soft: (tag, onTag) = (theme.selection, theme.onSelection)
        case .compact: (tag, onTag) = (theme.accentFill.opacity(0.15), theme.accent)
        }
    }
}

// MARK: - The page

/// A page of sections on the style's canvas, no wider than reads well.
struct PageScroll<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        let theme = Theme.current
        ScrollView {
            VStack(alignment: .leading, spacing: theme.pageGap) { content }
                .padding(.horizontal, theme.pageInset)
                .padding(.top, 8)
                .padding(.bottom, 28)
                .frame(maxWidth: 720, alignment: .leading)
                .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .styledCanvas()
        .barsStayPut()
    }
}

struct PageTitle<Trailing: View>: View {
    let title: String
    var detail: String?
    @ViewBuilder var trailing: Trailing
    @Environment(\.pageHex) private var hex

    var body: some View {
        let theme = Theme.current
        let isTinted = theme.style == .tint && hex != nil
        HStack(spacing: 14) {
            VStack(alignment: .leading, spacing: 5) {
                Text(title)
                    .appFont(size: theme.style == .compact ? 23 : 30, weight: theme.style == .ledger ? .regular : .bold)
                    .foregroundStyle(theme.text)
                if let detail {
                    Text(detail).appFont(size: theme.style == .compact ? 13 : 15)
                        .foregroundStyle(isTinted ? PageColors(hex).accent : theme.textSecondary)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)
            trailing
        }
        .padding(isTinted ? 18 : 0)
        .background(isTinted ? PageColors(hex).wash : .clear, in: RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous))
    }
}

extension PageTitle where Trailing == EmptyView {
    init(_ title: String, detail: String? = nil) { self.init(title: title, detail: detail) { EmptyView() } }
}

/// A titled card, and what there is to know about it. `trailing` stands beside the title.
struct PageSection<Content: View, Trailing: View>: View {
    let title: String
    var note: String?
    @ViewBuilder var trailing: Trailing
    @ViewBuilder let content: Content

    var body: some View {
        let theme = Theme.current
        VStack(alignment: .leading, spacing: theme.style == .ledger ? 0 : 8) {
            AdaptiveButtons(spacing: 8) {
                StyleSectionTitle(title: title, hasRule: false)
                trailing
            }
            if theme.style == .ledger { Rectangle().fill(theme.rule).frame(height: 1).padding(.top, 8) }
            PageCard { content }
            if let note { PageNote(note).padding(.top, theme.style == .ledger ? 8 : 0) }
        }
    }
}

extension PageSection where Trailing == EmptyView {
    init(_ title: String, note: String? = nil, @ViewBuilder content: () -> Content) {
        self.init(title: title, note: note, trailing: { EmptyView() }, content: content)
    }
}

/// Small words on the page itself.
struct PageNote: View {
    let text: String
    var isWarning = false

    init(_ text: String, isWarning: Bool = false) { (self.text, self.isWarning) = (text, isWarning) }

    var body: some View {
        Text(text).appFont(size: Theme.current.noteSize)
            .foregroundStyle(isWarning ? Color.warningText : Theme.current.textSecondary)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Rows on a card, a hairline between each two.
struct PageCard<Content: View>: View {
    @ViewBuilder let content: Content

    var body: some View {
        let theme = Theme.current
        VStack(spacing: 0) {
            Group(subviews: content) { rows in
                ForEach(rows) { row in
                    row.frame(maxWidth: .infinity, alignment: .leading)
                    if row.id != rows.last?.id { PageLine() }
                }
            }
        }
        .padding(.horizontal, theme.cardInset)
        .modifier(PageCardShape())
    }
}

struct PageLine: View {
    var body: some View { Rectangle().fill(Theme.current.separator).frame(height: 1).accessibilityHidden(true) }
}

private struct PageCardShape: ViewModifier {
    func body(content: Content) -> some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
        content
            .background(theme.cardFill, in: shape)
            .overlay { if theme.style == .compact { shape.strokeBorder(theme.separator, lineWidth: 1) } }
    }
}

/// Things to open, one row each: Tint gives each a card in its own colour, the others keep them together.
struct PageRows<Item: Identifiable, Row: View>: View {
    let items: [Item]
    /// Compact: on the page itself, as rows are on Lists.
    var isPlain = false
    var hex: (Item) -> String? = { _ in nil }
    @ViewBuilder let row: (Item) -> Row

    var body: some View {
        let theme = Theme.current
        let rows = LazyVStack(spacing: theme.style == .tint ? 8 : 0) {
            if theme.style == .ledger { Rectangle().fill(theme.rule).frame(height: 1) }
            ForEach(items) { item in
                row(item)
                    .environment(\.pageHex, hex(item))
                    .padding(.horizontal, theme.style == .compact && isPlain ? 0 : theme.cardInset)
                    .background(theme.style == .tint ? PageColors(hex(item)).wash : .clear,
                                in: RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous))
                    .overlay(alignment: .bottom) {
                        if theme.style != .tint, !(theme.style == .compact && isPlain), item.id != items.last?.id {
                            PageLine().padding(.leading, theme.cardInset)
                        }
                    }
            }
        }
        if theme.style == .tint || (theme.style == .compact && isPlain) { rows } else { rows.modifier(PageCardShape()) }
    }
}

// MARK: - Rows

struct PageRow<Leading: View, Trailing: View>: View {
    let title: String
    var detail: String?
    /// Something to look at before it counts.
    var isQuiet = false
    /// A sentence to read, not a name.
    var isProse = false
    @ViewBuilder var leading: Leading
    @ViewBuilder var trailing: Trailing
    @Environment(\.pageHex) private var hex
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let theme = Theme.current
        // The largest text needs the whole width: what stands beside the words goes under them.
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6)) : AnyLayout(HStackLayout(spacing: 12))
        layout {
            HStack(spacing: 12) {
                leading
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).appFont(size: theme.bodySize, weight: isProse ? .regular : theme.rowWeight)
                        .foregroundStyle(isQuiet ? theme.textSecondary : theme.text)
                    if let detail {
                        Text(detail).appFont(size: theme.noteSize)
                            .foregroundStyle(theme.style == .tint && hex != nil ? PageColors(hex).accent : theme.textSecondary)
                    }
                }
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            trailing
        }
        .padding(.vertical, theme.style == .compact ? 8 : 10)
        .frame(minHeight: theme.rowHeight)
        .contentShape(Rectangle())
    }
}

extension PageRow where Leading == EmptyView {
    init(_ title: String, detail: String? = nil, isQuiet: Bool = false, @ViewBuilder trailing: () -> Trailing) {
        self.init(title: title, detail: detail, isQuiet: isQuiet, leading: { EmptyView() }, trailing: trailing)
    }
}

/// A name and what sets it, side by side while they fit.
struct PageField<Control: View>: View {
    let title: String
    @ViewBuilder let control: Control

    init(_ title: String, @ViewBuilder control: () -> Control) { (self.title, self.control) = (title, control()) }

    var body: some View {
        let theme = Theme.current
        let name = Text(title).appFont(size: theme.bodySize).foregroundStyle(theme.text)
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 12) { name.fixedSize(); Spacer(minLength: 0); control }
            VStack(alignment: .leading, spacing: 4) { name; control }
        }
        .padding(.vertical, 4)
        .frame(maxWidth: .infinity, minHeight: theme.rowHeight, alignment: .leading)
    }
}

/// A chevron at the end of a row that opens something.
struct PageChevron: View {
    var symbol = "chevron.forward"
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        if !typeSize.isAccessibilitySize {
            Image(systemName: symbol).appFont(size: 13, weight: .semibold).foregroundStyle(Theme.current.textTertiary).accessibilityHidden(true)
        }
    }
}

/// A small card that opens a page.
struct PageTile: View {
    let title: String
    let detail: String

    var body: some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
        VStack(alignment: .leading, spacing: 4) {
            Text(title).appFont(size: 16, weight: .semibold).foregroundStyle(theme.text)
            Text(detail).appFont(size: theme.noteSize).foregroundStyle(theme.textSecondary)
        }
        .multilineTextAlignment(.leading)
        .padding(14)
        .frame(maxWidth: .infinity, minHeight: 72, maxHeight: .infinity, alignment: .topLeading)
        .background(theme.cardFill, in: shape)
        .overlay {
            if theme.style == .ledger || theme.style == .compact {
                shape.strokeBorder(theme.style == .ledger ? theme.rule : theme.separator, lineWidth: 1)
            }
        }
        .contentShape(shape)
    }
}

/// The last row of a card, which does something: "Add Ingredient".
struct PageAction: View {
    let title: String
    let symbol: String
    var role: ButtonRole?
    let action: () -> Void

    init(_ title: String, symbol: String, role: ButtonRole? = nil, action: @escaping () -> Void) {
        (self.title, self.symbol, self.role, self.action) = (title, symbol, role, action)
    }

    var body: some View {
        Button(role: role, action: action) { PageActionLabel(title: title, symbol: symbol, isDestructive: role == .destructive) }
            .buttonStyle(.plain)
    }
}

struct PageActionLabel: View {
    let title: String
    let symbol: String
    var isDestructive = false
    @Environment(\.pageHex) private var hex
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        let theme = Theme.current
        HStack(spacing: 12) {
            Image(systemName: symbol).appFont(size: theme.bodySize).iconColumn(24).accessibilityHidden(true)
            Text(title).appFont(size: theme.bodySize, weight: .semibold).multilineTextAlignment(.leading)
        }
        .foregroundStyle(!isEnabled ? theme.textTertiary : isDestructive ? Color.red : PageColors(hex).accent)
        .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
        .contentShape(Rectangle())
    }
}

/// "10 min", "Add".
struct PageTag: View {
    let text: String
    @Environment(\.pageHex) private var hex

    init(_ text: String) { self.text = text }

    var body: some View {
        let theme = Theme.current
        let colors = PageColors(hex)
        Text(text).appNumberFont(size: 13, weight: .semibold)
            .foregroundStyle(colors.onTag)
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background(colors.tag, in: RoundedRectangle(cornerRadius: theme.tagRadius, style: .continuous))
            .fixedSize()
    }
}

/// How much is left, as a short bar.
struct PageLevel: View {
    /// 0 to 1.
    let left: Double
    @Environment(\.pageHex) private var hex

    var body: some View {
        StyleProgressBar(progress: left, color: PageColors(hex).fill, height: Theme.current.style == .ledger ? 3 : 5).frame(width: 56)
    }
}

/// The style's tick box, for a row that is itself the button.
struct PageTick: View {
    let isOn: Bool
    @Environment(\.pageHex) private var hex

    var body: some View {
        let theme = Theme.current
        let colors = PageColors(hex)
        let shape = RoundedRectangle(cornerRadius: theme.style == .ledger ? 0 : theme.style == .compact ? 6 : 12, style: .continuous)
        shape.fill(isOn ? colors.fill : .clear)
            .overlay { if !isOn { shape.strokeBorder(theme.textTertiary, lineWidth: 1.6) } }
            .overlay { if isOn { Image(systemName: "checkmark").font(.app(size: 12, weight: .bold)).foregroundStyle(colors.onFill) } }
            .frame(width: 24, height: 24)
            .accessibilityHidden(true)
    }
}

// MARK: - Chips

/// One of a few choices, in a line that scrolls when they don't fit.
struct PageChips<Choice: Hashable>: View {
    let choices: [Choice]
    let title: (Choice) -> String
    var identifier: (Choice) -> String = { "chip-\($0)" }
    @Binding var chosen: Choice

    var body: some View {
        let theme = Theme.current
        ScrollView(.horizontal) {
            HStack(spacing: 8) {
                ForEach(choices, id: \.self) { choice in
                    let isOn = choice == chosen
                    let shape = RoundedRectangle(cornerRadius: theme.style == .ledger ? 0 : theme.style == .compact ? 8 : 22, style: .continuous)
                    Button { chosen = choice } label: {
                        Text(title(choice)).appFont(size: theme.style == .compact ? 13 : 14, weight: .medium)
                            .foregroundStyle(isOn ? theme.onCTA : theme.text)
                            .padding(.horizontal, 16)
                            .frame(minHeight: 44)
                            .background(isOn ? theme.cta : theme.style == .tint ? theme.field : theme.surface, in: shape)
                            .overlay { if !isOn { shape.strokeBorder(theme.style == .ledger ? theme.rule : theme.separator, lineWidth: 1) } }
                            .contentShape(shape)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(isOn ? .isSelected : [])
                    .accessibilityIdentifier(identifier(choice))
                }
            }
        }
        .scrollIndicators(.hidden)
        .scrollClipDisabled()
    }
}

// MARK: - Buttons

/// A page's big buttons: at least 52 points high, and their words wrap.
struct PageButton: View {
    let title: String
    var isPrimary = false
    let action: () -> Void
    @Environment(\.isEnabled) private var isEnabled

    var body: some View {
        let theme = Theme.current
        Button(action: action) {
            Text(title)
                .appFont(size: 17, weight: .semibold)
                .multilineTextAlignment(.center)
                .foregroundStyle(isPrimary ? theme.onCTA : theme.accent)
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity, minHeight: 52)
                .bigButtonShape(fill: isPrimary ? theme.cta : nil)
                .opacity(isEnabled ? 1 : 0.4)
        }
        .buttonStyle(.tactile)
    }
}

/// "− Serves 2 +": a number changed where it is read. The buttons are `<identifier>-Decrement` and `-Increment`, as a
/// Stepper's are.
struct PageStepper: View {
    let text: String
    let identifier: String
    @Binding var value: Int
    let range: ClosedRange<Int>
    @Environment(\.pageHex) private var hex

    var body: some View {
        HStack(spacing: 2) {
            button("minus", "Decrement", to: value - 1)
            Text(text).appFont(size: 14, weight: .semibold).foregroundStyle(Theme.current.text).fixedSize()
                .accessibilityHidden(true)
            button("plus", "Increment", to: value + 1)
        }
        .padding(.vertical, -8)
        .accessibilityElement(children: .contain)
        .accessibilityLabel(text)
        .accessibilityIdentifier(identifier)
    }

    private func button(_ symbol: String, _ name: String, to new: Int) -> some View {
        Button { value = new } label: {
            Image(systemName: symbol).appFont(size: 15, weight: .semibold)
                .foregroundStyle(range.contains(new) ? PageColors(hex).accent : Theme.current.textTertiary.opacity(0.5))
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!range.contains(new))
        .accessibilityLabel(name == "Increment" ? "More, now \(text)" : "Fewer, now \(text)")
        .accessibilityIdentifier("\(identifier)-\(name)")
    }
}

extension View {
    /// What stays in reach at the foot of a page.
    func pageFoot<Foot: View>(isShown: Bool = true, @ViewBuilder _ foot: () -> Foot) -> some View {
        safeAreaInset(edge: .bottom, spacing: 0) {
            if isShown {
                foot()
                    .padding(.horizontal, 16)
                    .padding(.vertical, 10)
                    .frame(maxWidth: 720)
                    .frame(maxWidth: .infinity)
                    .background(Theme.current.canvas.ignoresSafeArea(edges: .bottom))
                    .overlay(alignment: .top) { Rectangle().fill(Theme.current.rule).frame(height: 1).accessibilityHidden(true) }
            }
        }
    }
}

// MARK: - Taking away and moving rows

/// Rows moved by their grips: the row follows the finger, and trades places with the next once halfway over it.
@MainActor @Observable
final class RowMover {
    private(set) var moving: UUID?
    private(set) var offset: CGFloat = 0
    @ObservationIgnored fileprivate var heights: [UUID: CGFloat] = [:]
    @ObservationIgnored private var passed: CGFloat = 0

    /// `move` says false when a row can't go there.
    fileprivate func drag(_ id: UUID, by translation: CGFloat, ids: () -> [UUID], move: (Int, Int) -> Bool) {
        if moving != id { (moving, passed) = (id, 0) }
        offset = translation - passed
        while offset != 0 {
            let rows = ids()
            guard let at = rows.firstIndex(of: id) else { return }
            let next = at + (offset > 0 ? 1 : -1)
            guard rows.indices.contains(next), let height = heights[rows[next]], height > 0, abs(offset) > height / 2, move(at, next) else { return }
            passed += offset > 0 ? height : -height
            offset = translation - passed
        }
    }

    fileprivate func end() { (moving, offset, passed) = (nil, 0, 0) }
}

/// The minus at the start of a row that can go.
struct RowRemove: View {
    let label: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: "minus.circle.fill").appFont(size: 20)
                .symbolRenderingMode(.palette).foregroundStyle(.white, .red)
                .frame(minWidth: 30, minHeight: 44, alignment: .leading)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Remove \(label)")
    }
}

struct RowGrip: View {
    let label: String
    let id: UUID
    let mover: RowMover
    let ids: () -> [UUID]
    let move: (Int, Int) -> Bool

    var body: some View {
        Image(systemName: "line.3.horizontal").appFont(size: 15)
            .foregroundStyle(Theme.current.textTertiary)
            .frame(width: 40, height: 44)
            .contentShape(Rectangle())
            .highPriorityGesture(DragGesture(minimumDistance: 0, coordinateSpace: .global)
                .onChanged { drag in withAnimation(.snappy(duration: 0.18)) { mover.drag(id, by: drag.translation.height, ids: ids, move: move) } }
                .onEnded { _ in withAnimation(.snappy(duration: 0.18)) { mover.end() } })
            .accessibilityElement()
            .accessibilityLabel("Move \(label)")
            .accessibilityHint("Swipe up or down to move it")
            .accessibilityAdjustableAction { direction in
                guard let at = ids().firstIndex(of: id) else { return }
                let next = at + (direction == .increment ? -1 : 1)
                if ids().indices.contains(next) { _ = move(at, next) }
            }
    }
}

extension View {
    /// A row `RowGrip` moves.
    func movable(_ id: UUID, by mover: RowMover) -> some View {
        onGeometryChange(for: CGFloat.self) { $0.size.height } action: { mover.heights[id] = $0 }
            .offset(y: mover.moving == id ? mover.offset : 0)
            .opacity(mover.moving == id ? 0.8 : 1)
            .zIndex(mover.moving == id ? 1 : 0)
    }
}
