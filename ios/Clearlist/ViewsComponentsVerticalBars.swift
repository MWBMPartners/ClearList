//
//  ViewsComponentsVerticalBars.swift
//  Clearlist
//
//  Bars down the side. On iPhone Duo (iOS 27.1) the system can stand its bars
//  vertically on the leading or trailing edge: always on the outer display,
//  and beside the open list on the inner one. That strip holds the status bar
//  and the back button, and takes toolbar items that are an icon and a title;
//  a word alone, or an item drawn as a custom view, stays in a bar across the
//  top.
//
//  Native lets the system do that. Ledger, Tint, Soft and Compact draw their
//  own tab bar and header buttons, which the system can't move, so they stand
//  them down the same edge themselves: a slim rail just inside Apple's strip,
//  the screen's header buttons at the top and the Lists/Analytics switch and
//  New list at the foot, each in the style's own look.
//

import SwiftUI

// MARK: - Which edge

extension EnvironmentValues {
    /// The edge the system's bars stand on for this view (`toolbarVerticalEdge`,
    /// iOS 27.1), nil where they run across the top and bottom, as on every
    /// iPhone before the Duo.
    var verticalBarEdge: HorizontalEdge? {
        if #available(iOS 27.1, macOS 27.1, *) {
            toolbarVerticalEdge
        } else {
            nil
        }
    }
}

// MARK: - Where a style's own bar goes

/// Where a screen's tab bar and header buttons go in the current style.
enum StyleBarPlacement: Equatable {
    /// Native: the system's bars, which move themselves.
    case system
    /// The style's tab bar along the bottom and its header buttons in the
    /// navigation bar, as on every iPhone.
    case bottom
    /// Both together in a rail down this edge, just inside the system's
    /// vertical bar.
    case rail(HorizontalEdge)

    static func resolve(style: AppStyle, verticalEdge: HorizontalEdge?) -> StyleBarPlacement {
        guard style != .native else { return .system }
        guard let verticalEdge else { return .bottom }
        return .rail(verticalEdge)
    }

    /// Lists' column in HomeView's split view. Beside the open list it is a
    /// sidebar, whose bars the system keeps horizontal (vertical bars are for
    /// the detail), so only a collapsed split (Lists filling the screen) takes
    /// the scene's edge.
    static func listsColumn(style: AppStyle, sceneEdge: HorizontalEdge?, sideBySide: Bool) -> StyleBarPlacement {
        resolve(style: style, verticalEdge: sideBySide ? nil : sceneEdge)
    }

    /// Whether the Lists/Analytics switch (and New list) leave Lists' column
    /// for the open list's rail: Lists beside the list with the bars standing
    /// down the side, where Native's tab bar stands in Apple's strip too.
    static func tabsInDetailRail(style: AppStyle, sceneEdge: HorizontalEdge?, sideBySide: Bool) -> Bool {
        sideBySide && resolve(style: style, verticalEdge: sceneEdge).railEdge != nil
    }

    var railEdge: HorizontalEdge? {
        if case .rail(let edge) = self { return edge }
        return nil
    }
}

// MARK: - Scrollers

extension View {
    /// Keeps a sideways scroller inside the safe area. A scroll view reaches
    /// out into the insets beside it and scrolls its content under them, which
    /// on iPhone Duo are Apple's vertical bar, a style's rail and the fold, so
    /// its chips would slide beneath the status bar or into the crease.
    func scrollsInsideSafeArea() -> some View {
        frame(maxWidth: .infinity).clipped()
    }
}

// MARK: - Toolbar items a side bar can show

/// A bar's word button (Cancel, Done, Save…). Where the bar runs across the
/// top it is the word alone, exactly the button it always was; where the bar
/// stands down the side, which only shows items with an icon, it is the word
/// with its icon.
struct BarButton: View {
    private let title: LocalizedStringKey
    private let systemImage: String
    private let action: () -> Void
    @Environment(\.verticalBarEdge) private var verticalBarEdge

    init(_ title: LocalizedStringKey, systemImage: String, action: @escaping () -> Void) {
        self.title = title
        self.systemImage = systemImage
        self.action = action
    }

    var body: some View {
        if verticalBarEdge == nil {
            Button(title, action: action)
        } else {
            Button(title, systemImage: systemImage, action: action)
        }
    }
}

extension View {
    /// A sheet's two bar buttons: Cancel, and the one that confirms.
    func sheetButtons(_ title: LocalizedStringKey, disabled: Bool = false, cancelID: String? = nil, confirmID: String? = nil,
                      cancel: @escaping () -> Void, confirm: @escaping () -> Void) -> some View {
        toolbar {
            ToolbarItem(placement: .cancellationAction) {
                BarButton("Cancel", systemImage: "xmark", action: cancel)
                    .accessibilityIdentifier(cancelID ?? "", isEnabled: cancelID != nil)
            }
            ToolbarItem(placement: .confirmationAction) {
                BarButton(title, systemImage: "checkmark", action: confirm)
                    .disabled(disabled)
                    .accessibilityIdentifier(confirmID ?? "", isEnabled: confirmID != nil)
            }
        }
    }
}

/// A toolbar icon button's face. From iOS 27 it is an icon with a title, which
/// a bar standing down the side needs (it shows only items with both) and a
/// bar across the top draws as the icon; on iOS 26 the bare icon, drawn exactly
/// as before.
struct BarIcon: View {
    private let title: LocalizedStringKey
    private let systemImage: String

    init(_ title: LocalizedStringKey, systemImage: String) {
        self.title = title
        self.systemImage = systemImage
    }

    var body: some View {
        if #available(iOS 27.0, macOS 27.0, *) {
            Label(title, systemImage: systemImage).symbolRenderingMode(.monochrome)
        } else {
            Image(systemName: systemImage).symbolRenderingMode(.monochrome)
        }
    }
}

// MARK: - The rail

/// The tab switch and New list, for a rail.
struct StyleRailTabs {
    let selection: Binding<ShellTab>
    /// V1's two unless the V2 shell passes its own.
    var tabs: [ShellTab] = ShellTab.v1
    /// Nil where the screen offers no New list there (Analytics; Compact keeps
    /// it among its header buttons).
    var onNewList: (() -> Void)?
}

extension EnvironmentValues {
    /// The tab switch for a screen's rail when the screen doesn't own it: set
    /// on Analytics, and on the open list's column while Lists sits beside it
    /// with the bars down the side.
    @Entry var styleRailTabs: StyleRailTabs?
}

extension View {
    /// Stands the custom styles' header buttons and tab switch in a rail down
    /// the edge the system's bars stand on; no change anywhere else (Native,
    /// or bars across the top and bottom). The screen leaves those buttons out
    /// of its navigation bar and its tab bar off the bottom meanwhile (see
    /// `StyleBarPlacement`).
    func styleRail<Header: View>(tabs: StyleRailTabs?, @ViewBuilder header: () -> Header) -> some View {
        modifier(StyleRailModifier(tabs: tabs, header: header()))
    }
}

private struct StyleRailModifier<Header: View>: ViewModifier {
    let tabs: StyleRailTabs?
    let header: Header
    @Environment(\.verticalBarEdge) private var verticalBarEdge

    func body(content: Content) -> some View {
        let edge = StyleBarPlacement.resolve(style: Theme.current.style, verticalEdge: verticalBarEdge).railEdge
        // The same inset in every pose and style, empty without a rail, so
        // folding, unfolding or changing style never rebuilds the screen
        // beneath it (its scroll position, a half-typed item).
        content.safeAreaInset(edge: edge ?? .trailing, spacing: 0) {
            if let edge {
                StyleRail(edge: edge, tabs: tabs) { header }
                    // The rail runs on down behind the keyboard, its tab
                    // switch at the foot, as a tab bar along the bottom would.
                    .ignoresSafeArea(.keyboard, edges: .bottom)
            }
        }
    }
}

enum RailLayout {
    /// Where a rail's header buttons start, measured down from its top: just
    /// below whatever the system reserves beyond the rail's outer edge, in
    /// Apple's strip (the status bar, the camera). The strip sets its first
    /// item (the back button) there too, so the two columns line up and Back
    /// still reads first. Regions elsewhere, or above the rail, change nothing,
    /// and nothing pushes the buttons past the rail's middle.
    static func headerTop(occlusions: [CGRect], railSize: CGSize, edge: HorizontalEdge) -> CGFloat {
        let beside = occlusions.filter { region in
            edge == .trailing ? region.minX >= railSize.width - 1 : region.maxX <= 1
        }
        let bottom = beside.map(\.maxY).max() ?? 0
        return min(max(0, bottom), railSize.height / 2)
    }
}

/// The rail itself: header buttons at the top, the tab switch and New list at
/// the foot, as narrow as a header button allows.
struct StyleRail<Header: View>: View {
    let edge: HorizontalEdge
    let tabs: StyleRailTabs?
    @ViewBuilder let header: Header

    static var width: CGFloat { 60 }

    /// The same tabs, words and icons as `StyleTabBar`.
    private var tabItems: [ShellTab] { tabs?.tabs ?? ShellTab.v1 }

    /// How far down the header buttons start: level with the first item in
    /// Apple's strip beside the rail (see `RailLayout.headerTop`).
    @State private var headerTop: CGFloat = 0

    var body: some View {
        let theme = Theme.current
        VStack(spacing: 0) {
            VStack(spacing: theme.style == .soft ? 10 : 2) {
                header
            }
            .padding(.top, max(headerTop, 6))
            Spacer(minLength: 12)
            if let tabs {
                VStack(spacing: 14) {
                    tabSwitch(tabs.selection, theme)
                    if let onNewList = tabs.onNewList { newListButton(onNewList, theme) }
                }
                .padding(.bottom, 8)
            }
        }
        .frame(width: Self.width)
        // Never taller than the screen beside it: where the rail doesn't fit
        // (the keyboard up on the Duo open), its foot runs on below, out of
        // sight, rather than stretching the screen past the top and bottom.
        .frame(minHeight: 0, maxHeight: .infinity, alignment: .top)
        .onGeometryChange(for: CGFloat.self) { proxy in
            if #available(iOS 27.1, macOS 27.1, *) {
                return RailLayout.headerTop(occlusions: proxy.reservedRegions(kind: .occlusion).map(\.frame),
                                            railSize: proxy.size, edge: edge)
            }
            return 0
        } action: { headerTop = $0 }
        .background(alignment: edge == .trailing ? .leading : .trailing) {
            // Ledger rules its columns off; the others float on the canvas.
            if theme.style == .ledger {
                Rectangle().fill(theme.separator).frame(width: 1).ignoresSafeArea(edges: .vertical)
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("style-rail")
    }

    // MARK: Tab switch

    @ViewBuilder
    private func tabSwitch(_ selection: Binding<ShellTab>, _ theme: Theme) -> some View {
        switch theme.style {
        case .native: EmptyView()
        case .ledger: ledgerTabs(selection, theme)
        case .tint: tintTabs(selection, theme)
        case .soft: softTabs(selection, theme)
        case .compact: compactTabs(selection, theme)
        }
    }

    /// Ledger's underlined words, set along the rail like a spine.
    private func ledgerTabs(_ selection: Binding<ShellTab>, _ theme: Theme) -> some View {
        VStack(spacing: 22) {
            ForEach(tabItems) { item in
                let selected = selection.wrappedValue == item
                tab(item, selection) {
                    SpineText(clockwise: edge == .trailing) {
                        Text(item.title)
                            .font(.app(size: 15, weight: selected ? .medium : .regular))
                            .foregroundStyle(selected ? theme.text : theme.textSecondary)
                            .padding(.vertical, 6)
                            .overlay(alignment: .bottom) {
                                if selected { Rectangle().fill(theme.text).frame(height: 2) }
                            }
                            // Along the rail: a full-size target past the rule's ends.
                            .padding(.horizontal, 8)
                    }
                    .frame(width: 44)
                }
            }
        }
    }

    /// Tint's small icon-and-word tabs, one above the other.
    private func tintTabs(_ selection: Binding<ShellTab>, _ theme: Theme) -> some View {
        VStack(spacing: 6) {
            ForEach(tabItems) { item in
                let selected = selection.wrappedValue == item
                tab(item, selection) {
                    iconTab(item, color: selected ? theme.text : theme.textSecondary,
                            weight: selected ? .semibold : .medium)
                        .frame(width: 56, height: 52)
                }
            }
        }
    }

    /// Soft's white pill, stood on end, the chosen word on its selection colour.
    private func softTabs(_ selection: Binding<ShellTab>, _ theme: Theme) -> some View {
        VStack(spacing: 0) {
            ForEach(tabItems) { item in
                let selected = selection.wrappedValue == item
                tab(item, selection) {
                    SpineText(clockwise: edge == .trailing) {
                        Text(item.title)
                            .font(.app(size: 15, weight: selected ? .semibold : .regular))
                            .foregroundStyle(selected ? theme.onSelection : theme.textSecondary)
                            // Along the rail once turned: the segment's length.
                            .padding(.horizontal, 16)
                    }
                    .frame(width: 44)
                    .background(selected ? theme.selection : .clear, in: Capsule())
                }
            }
        }
        .padding(4)
        .background(theme.surface, in: Capsule())
    }

    /// Compact's segmented track, stood on end.
    private func compactTabs(_ selection: Binding<ShellTab>, _ theme: Theme) -> some View {
        VStack(spacing: 0) {
            ForEach(tabItems) { item in
                let selected = selection.wrappedValue == item
                tab(item, selection) {
                    iconTab(item, color: selected ? theme.onSelection : theme.textTertiary, weight: .semibold)
                        .frame(width: 52, height: 52)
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
        .padding(3)
        .background(theme.field, in: RoundedRectangle(cornerRadius: 13, style: .continuous))
    }

    private func iconTab(_ item: ShellTab, color: Color, weight: Font.Weight) -> some View {
        VStack(spacing: 3) {
            Image(systemName: item.icon)
                .font(.app(size: 17, weight: weight))
            Text(item.title)
                .font(.app(size: 10, weight: weight))
                .lineLimit(1)
                .minimumScaleFactor(0.8)
        }
        .foregroundStyle(color)
    }

    private func tab(_ item: ShellTab, _ selection: Binding<ShellTab>, @ViewBuilder label: () -> some View) -> some View {
        Button {
            guard selection.wrappedValue != item else { return }
            #if canImport(UIKit)
            HapticFeedback.impact(.light)
            #endif
            selection.wrappedValue = item
        } label: {
            label().contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(item.title)
        .accessibilityAddTraits(selection.wrappedValue == item ? .isSelected : [])
    }

    // MARK: New list

    /// The style's New list, made round to fit the rail (as Ledger's already
    /// is in a narrow Lists column).
    private func newListButton(_ action: @escaping () -> Void, _ theme: Theme) -> some View {
        let soft = theme.style == .soft
        return Button(action: action) {
            Image(systemName: "plus")
                .font(.app(size: soft ? 20 : 17, weight: soft ? .semibold : .medium))
                .foregroundStyle(soft ? theme.onAccentFill : theme.onCTA)
                .frame(width: 48, height: 48)
                .background(soft ? theme.accentFill : theme.cta, in: Circle())
        }
        .buttonStyle(.tactile)
        .accessibilityLabel("New List")
        .accessibilityIdentifier("new-list")
    }
}

// MARK: - Text on its side

/// Sets its content on its side, reading down a trailing rail (or up a
/// leading one) like a book's spine, and takes the turned size in layout.
private struct SpineText<Content: View>: View {
    let clockwise: Bool
    @ViewBuilder let content: Content

    var body: some View {
        SpineLayout {
            content
                .fixedSize()
                .rotationEffect(.degrees(clockwise ? 90 : -90))
        }
    }
}

private struct SpineLayout: Layout {
    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let size = subviews.first?.sizeThatFits(.unspecified) else { return .zero }
        return CGSize(width: size.height, height: size.width)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        guard let subview = subviews.first else { return }
        let size = subview.sizeThatFits(.unspecified)
        subview.place(at: CGPoint(x: bounds.midX, y: bounds.midY), anchor: .center, proposal: ProposedViewSize(size))
    }
}
