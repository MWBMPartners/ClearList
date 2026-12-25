//
//  ViewsComponentsWideLayout.swift
//  Clearlist
//
//  Pieces for wide spaces: an unfolded iPhone Duo, an iPad, a large iPhone in
//  landscape. Lists then sits beside the open list (see HomeView), the empty
//  side says what goes there, and long rows stop at a readable width. Every
//  choice follows the space the app is given (size classes and the container's
//  width), never the device: an iPhone can now be any size.
//

import SwiftUI

// MARK: - Side by side

extension EnvironmentValues {
    /// True while Lists and the open list are side by side: the scene is
    /// regular width, so HomeView's split view shows both columns. Narrow
    /// scenes stack them (Lists, then the list pushed over it), as on a phone.
    @Entry var listsBesideList = false
    /// Tells Home that a screen pushed inside the open list's column appeared (+1) or went (-1).
    @Entry var detailPushReport = DetailPushReport()
}

/// The action behind `detailPushReport`. Always equal, so Home setting a new closure on every redraw doesn't
/// invalidate the screens that read it: the closure only ever updates Home's own state.
struct DetailPushReport: Equatable {
    var action: (Int) -> Void = { _ in }

    func callAsFunction(_ delta: Int) { action(delta) }

    static func == (lhs: Self, rhs: Self) -> Bool { true }
}

/// Knows, while Lists is narrow and its split view is one stack, when the person has left the open list.
///
/// The split view says "Lists shows" for that, but also when Back returns to the list from a screen opened inside it (a trip's
/// stop, a project's list), and then says nothing when the list itself is left. So its report is stored as it comes and only
/// believed when nothing was open inside the list. Otherwise the screens tell: Lists has come back, and neither the list nor
/// anything in it is on screen. The report must never be put right instead: a moment too late, on a busy phone, that opens the
/// list a second time over itself.
final class OpenListColumn {
    /// Screens opened inside the list that are on screen: one, or two for the length of a push or a Back between them.
    private(set) var inside = 0
    private var listShows = false
    /// Lists is on screen (always, beside the list).
    private(set) var listsShows = false
    /// Lists came on screen over an open list, and hasn't been covered again.
    private var listsCameBack = false

    /// `listOpen`: a list is open and Lists isn't beside it.
    func listsAppeared(listOpen: Bool) {
        listsShows = true
        listsCameBack = listOpen
    }

    func listsDisappeared() {
        listsShows = false
        listsCameBack = false
    }

    func listAppeared() { listShows = true }

    /// True when the person has left the list.
    func listDisappeared() -> Bool {
        listShows = false
        return hasLeft()
    }

    /// A screen inside the list came on (+1) or went off (-1). True when the person has left the list.
    func insideChanged(by delta: Int) -> Bool {
        inside = max(0, inside + delta)
        return delta < 0 && hasLeft()
    }

    /// The two columns are side by side now, where nothing covers Lists.
    func widened() { listsCameBack = false }

    private func hasLeft() -> Bool {
        guard listsCameBack, inside == 0, !listShows else { return false }
        listsCameBack = false
        return true
    }
}

/// The column a narrow Lists shows, and what the split view reports of it (`$column.reported`). A key path into this state and
/// never a `Binding(get:set:)`: the split view misses a change it reads through a closure, so a list opened by a link, a widget
/// or a notification stayed unseen behind Lists, with the tab bar gone.
struct ReportedColumn {
    var shown = NavigationSplitViewColumn.sidebar
    let list = OpenListColumn()
    /// How many times the split view has said that the list was left.
    private(set) var timesLeft = 0

    var reported: NavigationSplitViewColumn {
        get { shown }
        set {
            shown = newValue
            if newValue == .sidebar && list.inside == 0 { timesLeft += 1 }
        }
    }
}

extension View {
    /// Marks this screen as opened inside the open list, for as long as it is on screen. Every screen a list's own screen can
    /// push needs it (`OpenListColumnTests`), or Back from it closes the list.
    func countsAsPushedInDetail() -> some View { modifier(PushedInDetail()) }

    /// `pushes(item:page:)` for a screen opened inside a list.
    func insideList<Item: Hashable, Page: View>(item: Binding<Item?>, @ViewBuilder page: @escaping (Item) -> Page) -> some View {
        pushes(item: item) { page($0).countsAsPushedInDetail() }
    }

    /// `pushes(_:page:)` for a screen opened inside a list.
    func insideList<Page: View>(isPresented: Binding<Bool>, @ViewBuilder page: @escaping () -> Page) -> some View {
        pushes(isPresented) { page().countsAsPushedInDetail() }
    }

    /// A page pushed by a flag. Never `navigationDestination(isPresented:)`, which makes the page anew on every layout.
    func pushes<Page: View>(_ shown: Binding<Bool>, @ViewBuilder page: @escaping () -> Page) -> some View {
        navigationDestination(item: Binding(get: { shown.wrappedValue ? Shown() : nil }, set: { shown.wrappedValue = $0 != nil })) { _ in Pushed(page) }
    }

    /// `navigationDestination(item:)`, each page kept as `Pushed`.
    func pushes<Item: Hashable, Page: View>(item: Binding<Item?>, @ViewBuilder page: @escaping (Item) -> Page) -> some View {
        let pages = Pages(page)
        return navigationDestination(item: item) { pages[$0] }
    }

    /// `navigationDestination(for:)`, each page kept as `Pushed`.
    func pushes<Value: Hashable, Page: View>(for kind: Value.Type, @ViewBuilder page: @escaping (Value) -> Page) -> some View {
        let pages = Pages(page)
        return navigationDestination(for: kind) { pages[$0] }
    }
}

private struct Shown: Hashable {}

/// A pushed page, kept as the closure that makes it: every page is pushed as one (`OpenListColumnTests`). The stack hands each
/// page it holds back to SwiftUI whenever it updates. SwiftUI can only tell that a page handed back is unchanged once Apple's
/// layout library has worked out, on a background thread, how to compare its type; until then it goes by the bytes, and a copy
/// of a view is rarely the same bytes (the unused ones stay as they were). A page taken for changed runs its body, that
/// registers its own pushes again, and the stack updates again: without end for as long as that thread is kept waiting
/// (docs/IOS_RECOMMENDED_CHANGES.md 1.65). A closure has no unused bytes, so nothing may be added here or around this.
struct Pushed<Page: View>: View {
    private let page: () -> Page
    init(@ViewBuilder _ page: @escaping () -> Page) { self.page = page }
    var body: some View { page() }
}

/// The pages one `pushes` makes from the values given it: the same value's page is the same closure each time.
final class Pages<Value: Hashable, Page: View> {
    private let page: (Value) -> Page
    private var made: [Value: Pushed<Page>] = [:]
    init(_ page: @escaping (Value) -> Page) { self.page = page }

    subscript(value: Value) -> Pushed<Page> {
        if let pushed = made[value] { return pushed }
        let pushed = Pushed { [page] in page(value) }
        made[value] = pushed
        return pushed
    }
}

/// `\.dismiss` for a pushed page that can ask to close for several reasons at once: its thing was deleted here, the save says it has
/// gone, the emptied page appeared. Only the first counts. One made once the page has gone closes what the page was in: deleting a
/// receipt could close all of Insights.
@MainActor @propertyWrapper
struct DismissOnce: DynamicProperty {
    private final class Asked { var already = false }
    @Environment(\.dismiss) private var dismiss
    @State private var asked = Asked()

    var wrappedValue: () -> Void {
        { [dismiss, asked] in
            guard !asked.already else { return }
            asked.already = true
            dismiss()
        }
    }
}

/// A sheet a list's row asks for, shown by the page around the list (`showsRowSheets`). One the row shows itself is made anew by iOS
/// when the list behind it settles, which a scroll on the sheet is enough for: what was chosen or typed on it was lost.
@MainActor @Observable
final class RowSheets {
    struct Sheet: Identifiable {
        let id = UUID()
        let content: AnyView
    }
    var sheet: Sheet?

    /// One at a time: a file that arrives late doesn't replace the sheet being filled in.
    func show(@ViewBuilder _ content: () -> some View) {
        if sheet == nil { sheet = Sheet(content: AnyView(content())) }
    }
}

private struct RowSheetsModifier: ViewModifier {
    @State private var sheets = RowSheets()

    func body(content: Content) -> some View {
        content.environment(sheets).sheet(item: $sheets.sheet) { $0.content }
    }
}

extension View {
    func showsRowSheets() -> some View { modifier(RowSheetsModifier()) }
}

private struct PushedInDetail: ViewModifier {
    @Environment(\.detailPushReport) private var report

    func body(content: Content) -> some View {
        content
            .onAppear { report(1) }
            .onDisappear { report(-1) }
    }
}

// MARK: - Readable width

enum WideLayout {
    /// The widest a list's items, header and add bar go; the rest of a wide
    /// pane is the list's backdrop. Wider than any phone held upright, so it
    /// only ever applies to wide panes.
    static let readableWidth: CGFloat = 700

    /// How many equal columns of at least `minimum` fit in `width`, `spacing`
    /// apart, never fewer than `atLeast`. A width of 0 (not measured yet) gives
    /// `atLeast`.
    static func columns(fitting width: CGFloat, minimum: CGFloat, spacing: CGFloat, atLeast: Int = 1) -> Int {
        guard width > 0, minimum > 0 else { return atLeast }
        return max(atLeast, Int((width + spacing) / (minimum + spacing)))
    }
}

extension View {
    /// Keeps the content to `WideLayout.readableWidth`, centred; no change on
    /// anything narrower.
    func readableWidth(_ width: CGFloat = WideLayout.readableWidth) -> some View {
        frame(maxWidth: width).frame(maxWidth: .infinity)
    }
}

// MARK: - No list open

/// The list side of a wide Lists screen when no list is open: a quiet note in
/// the style's look, and New list. Never shown on a narrow screen, where Lists
/// itself is all there is. With no lists at all it is just the backdrop: Lists'
/// own empty state beside it already says so and offers New List, and one
/// empty state is enough.
struct ListsEmptyDetail: View {
    /// There are lists to choose from (else Lists' empty state says what to do).
    let hasLists: Bool
    let onNewList: () -> Void

    var body: some View {
        Group {
            if hasLists {
                chooseAList
            } else {
                Color.clear
            }
        }
        .padding(.horizontal, 32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Self.background.ignoresSafeArea())
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("lists-empty-detail")
    }

    private var chooseAList: some View {
        let theme = Theme.current
        return VStack(spacing: 0) {
            Image(systemName: "checklist")
                .font(.app(size: 30, weight: .regular))
                .foregroundStyle(theme.textTertiary)
                .frame(width: 76, height: 76)
                .background(theme.style == .ledger ? Color.clear : theme.field,
                            in: RoundedRectangle(cornerRadius: min(theme.cardRadius * 1.4, 24), style: .continuous))
                .overlay {
                    if theme.style == .ledger { Rectangle().strokeBorder(theme.rule, lineWidth: 1) }
                }
                .padding(.bottom, 20)
                .accessibilityHidden(true)

            Text("Choose a List")
                .appFont(size: theme.style == .compact ? 20 : 22, weight: .bold)
                .foregroundStyle(theme.text)
                .accessibilityAddTraits(.isHeader)
                .padding(.bottom, 6)

            Text("Pick one from Lists and it opens here.")
                .appFont(size: 15)
                .foregroundStyle(theme.textSecondary)
                .multilineTextAlignment(.center)
                .padding(.bottom, 24)

            Button(action: onNewList) {
                Label("New List", systemImage: "plus")
                    .appFont(size: 16, weight: .semibold)
                    .foregroundStyle(theme.onCTA)
                    .padding(.horizontal, 24)
                    .frame(minHeight: 48)
                    .background(theme.cta, in: Capsule())
            }
            .buttonStyle(.tactile)
            .accessibilityIdentifier("empty-detail-new-list")
        }
    }

    /// The same backdrop an open list has in this style (Tint's is the list's
    /// own colour, so here its plain canvas), so opening one doesn't flash.
    static var background: Color {
        let theme = Theme.current
        return theme.style == .native ? Color(light: "#FFFFFF", dark: "#000000") : theme.canvas
    }
}

// MARK: - Selected row

extension Theme {
    /// A list row's fill while its list is open beside Lists (Native, Ledger,
    /// Soft, Compact; Tint outlines its card instead, see `HomeRowChrome`).
    var openRowFill: Color {
        switch style {
        case .native: return Color(light: "#E9E9FB", dark: "#26264A")
        case .ledger: return field
        case .tint: return field
        case .soft: return selection
        case .compact: return Color(light: "#FCEFD6", dark: "#3A2E17")
        }
    }
}

#Preview("No list open") {
    ListsEmptyDetail(hasLists: true) {}
}
