//
//  ViewsDashboardView.swift
//  Clearlist
//
//  Home (docs/clearlist-v2/ARCHITECTURE.md A2, A3; BRIEF §2.2): quick add, then what `HomeFeed` works out from this
//  device's lists. It never calls a model. Lists open here, so Back returns to Home.
//
//  With V2 on, the quick add box also takes a command or a question (Ask ClearList, P5-1): `ViewsHomeAsk.swift`.
//
//  Identifiers: `dashboard`, `home-card-<card id>`, `home-menu-<card id>`, `home-more-<section>`, `home-add-<card id>`,
//  `home-customise`, `home-settings`, `inbox-button`. Words are OWNER REVIEW.
//

import Combine
import SwiftData
import SwiftUI

/// A screen pushed over Home or Groups.
enum ShellRoute: Hashable {
    case list(UUID)
    case section(HomeSection)
}

struct DashboardView: View, Equatable {
    @Binding var selectedTab: ShellTab

    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase
    @Query private var everyList: [ClearList]
    @AppStorage("clearlist.nativeGroceryListID") private var nativeGroceryListID = ""
    @AppStorage("clearlist.smartSuggestions") private var smartSuggestions = true
    private var smartFilingOn: Bool { SmartFilingSwitch.shared.isOn }
    @AppStorage(V2Flags.shellKey) private var v2Stored = false
    private var isV2: Bool { V2Flags.isShellOn(stored: v2Stored) }

    @State private var path: [ShellRoute] = []
    @State private var facts = HomeFeedFacts()
    @State private var now = Date()
    @State private var hasLoaded = false
    @State private var isOnScreen = false
    @State private var refreshTask: Task<Void, Never>?
    @State private var quickAddListID: UUID?
    @State private var ask = AskHome()
    @State private var capture = InboxCaptureModel()
    /// Observed so the screen hears of a sign-out or another account.
    @ObservedObject private var supabase = SupabaseManager.shared
    /// The list a refused command opens Share or Balances for.
    @State private var shareList: ClearList?
    @State private var balancesList: ClearList?
    @State private var explained: HomeCard?
    @State private var cookAgain: Recipe?
    @State private var showSettings = false
    @State private var showCustomise = false
    @State private var showInbox = false
    @State private var launchInboxScanner = false
    /// The list the inbox sheet asked for, opened once the sheet has gone.
    @State private var listAfterInbox: UUID?
    @State private var news = HomeNews()

    /// Drawn again for its own lists and state, not whenever the app around the tabs is (see `HomeView`).
    nonisolated static func == (one: Self, other: Self) -> Bool { one.shownFor == other.shownFor }
    private let shownFor = ShownFor.now

    private var accountScope: String { SupabaseManager.shared.accountLease.scope }
    private var feed: HomeFeed { HomeFeed.make(facts, prefs: HomeFeedStore.shared.prefs, now: now) }

    var body: some View {
        let theme = Theme.current
        NavigationStack(path: $path) {
            content(theme)
                .navigationTitle("Home")
                #if canImport(UIKit)
                .navigationBarTitleDisplayMode(theme.style == .native ? .large : .inline)
                #endif
                .toolbar { headerButtons(theme) }
                .styleTabBarVisibility()
                .safeAreaInset(edge: .bottom, spacing: 0) {
                    if !theme.usesSystemTabBar { StyleTabBar(selection: $selectedTab) }
                }
                .styleRail(tabs: StyleRailTabs(selection: $selectedTab)) {
                    if inboxShown { inboxButton(theme) }
                    settingsButton(theme)
                }
                .pushes(for: ShellRoute.self) { route in
                    destination(route).styleTabBarVisibility()
                }
        }
        .stage { $0
            .sheet(isPresented: $showSettings) { SettingsView() }
            .sheet(isPresented: $showCustomise) { CustomiseHomeSheet() }
            .sheet(isPresented: $showInbox, onDismiss: openListAfterInbox) {
                InboxSheet(store: InboxStore.shared, openList: { listAfterInbox = $0 }, launchScanner: $launchInboxScanner)
            }
            .alert(explained.map { HomeCardText.title($0) } ?? "", isPresented: .init(
                get: { explained != nil }, set: { if !$0 { explained = nil } }
            )) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(explained?.kind.why ?? "")
            }
            .sheet(item: $ask.session) { session in
                AskSheet(session: session, onOpen: { open($0) }, onAddAsItem: { addTyped($0) })
            }
            .sheet(item: $shareList) { ShareListSheet(list: $0) }
        }
        .stage { $0
            .sheet(item: $balancesList) { BalancesView(scope: .list($0)) }
            .sheet(item: $cookAgain) { recipe in
                NavigationStack {
                    RecipePage(subject: .mine(recipe))
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) { BarButton("Close", systemImage: "xmark") { cookAgain = nil } }
                        }
                }
                .appStyled()
            }
            .task(id: [supabase.accountScope, "\(isV2)"]) {
                ask.accountChanged(to: supabase.accountScope)
                await ask.refresh()
            }
            .onChange(of: scenePhase) { if scenePhase == .active { Task { await ask.refresh() } } }
            .onAppear { isOnScreen = true; refresh() }
            .onDisappear { isOnScreen = false; news = HomeNews() }
            // Back from a list: which are used most may have changed (`HomeFeedStore.recordOpen` draws nothing again).
            .onChange(of: path.isEmpty) { if path.isEmpty { now = .now } }
        }
        .stage { $0
            .onChange(of: scenePhase) { if scenePhase == .active { refresh() } }
            .onChange(of: InboxStore.shared.unresolvedCount) { scheduleRefresh() }
            .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: DispatchQueue.main)) { _ in scheduleRefresh() }
            // The next plan, midnight and a snooze ending all change Home without a save.
            .task(id: now) {
                let dates = [WidgetTimelines.todayDates(nowNext: facts.nowNext, now: now).first { $0 > now },
                             HomeFeed.nextChange(facts, now: now)]
                guard let next = dates.compactMap({ $0 }).min() else { return }
                try? await Task.sleep(for: .seconds(max(1, next.timeIntervalSince(.now))))
                if !Task.isCancelled { refresh() }
            }
        }
    }

    // MARK: Data

    private func refresh() {
        refreshTask?.cancel()
        guard isOnScreen else { return }
        now = .now
        facts = HomeFactsCollector.collect(in: modelContext, accountScope: accountScope, preferredGroceryID: nativeGroceryListID,
                                           smartSuggestions: smartSuggestions, now: now)
        hasLoaded = true
        announceNews()
    }

    /// Says a Needs attention card that has appeared while Home is open.
    private func announceNews() {
        let new = news.news(in: HomeFeed.make(facts, prefs: HomeFeedStore.shared.prefs, now: now, limited: false))
        guard !new.isEmpty else { return }
        AccessibilityNotification.Announcement("Needs attention: \(new.map(HomeCardText.title).joined(separator: ", "))").post()
    }

    /// Saves come in bursts (sync, a shopping trip): Home settles once they stop, so cards don't jump about.
    private func scheduleRefresh() {
        refreshTask?.cancel()
        refreshTask = Task {
            try? await Task.sleep(for: .milliseconds(600))
            if !Task.isCancelled { refresh() }
        }
    }

    private func list(_ id: String?) -> ClearList? {
        id.flatMap(UUID.init(uuidString:)).flatMap(list)
    }

    private func list(_ id: UUID) -> ClearList? {
        everyList.first { $0.id == id && ListViewSafety.isAvailable($0, in: modelContext) && $0.isVisibleToCurrentAccount }
    }

    private var writableLists: [ClearList] {
        CompanionInboxApplier.activeLists(in: modelContext, accountScope: accountScope).filter { CompanionInboxApplier.mayFile(into: $0) }
    }

    // MARK: Content

    private func content(_ theme: Theme) -> some View {
        let feed = feed
        let writable = writableLists
        return ScrollView {
            LazyVStack(alignment: .leading, spacing: 24) {
                if !writable.isEmpty { quickAdd(theme, writable) } else if isV2 { SmartCaptureButton(model: capture, titled: true) }
                ForEach(feed.blocks) { block in section(block, theme) }
                if feed.blocks.isEmpty && hasLoaded { emptyState(theme) }
                if let kept = keptList { keptRow(kept, theme) }
                Button { showCustomise = true } label: {
                    Label("Customise Home", systemImage: "slider.horizontal.below.rectangle")
                        .appFont(size: 15, weight: .medium)
                        .foregroundStyle(theme.accent)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("home-customise")
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .frame(maxWidth: 720)
            .frame(maxWidth: .infinity)
        }
        .styledCanvas()
        .accessibilityIdentifier("dashboard")
        .smartCapture(capture)
    }

    /// The private place for what has no other home (V2 A12), once something is in it.
    private var keptList: ClearList? {
        everyList.first {
            ListViewSafety.isAvailable($0, in: modelContext) && $0.isVisibleToCurrentAccount && !$0.isArchived
                && InboxKeptList.isKeptPrivate($0) && !$0.items.isEmpty
        }
    }

    private func keptRow(_ list: ClearList, _ theme: Theme) -> some View {
        Button { open(list.id) } label: {
            HStack(spacing: 12) {
                Image(systemName: "tray.full")
                    .appFont(size: 17)
                    .foregroundStyle(theme.textSecondary)
                    .frame(minWidth: 26)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(list.name).appFont(size: 16, weight: .medium).foregroundStyle(theme.text)
                    Text("Private. Things kept: \(list.items.count { !$0.isChecked })")   // OWNER REVIEW
                        .appFont(size: 13).foregroundStyle(theme.textSecondary)
                }
                .multilineTextAlignment(.leading)
                Spacer(minLength: 6)
                Image(systemName: "chevron.forward").appFont(size: 13).foregroundStyle(theme.textTertiary)
                    .accessibilityHidden(true)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .frame(minHeight: 52)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .styledCard()
        .accessibilityIdentifier("home-kept")
    }

    private func quickAdd(_ theme: Theme, _ writable: [ClearList]) -> some View {
        let fallback = CompanionInboxApplier.primaryWritableList(in: writable, preferredID: nativeGroceryListID)
        return VStack(alignment: .leading, spacing: 8) {
            // OWNER REVIEW.
            CompactQuickAdd(lists: writable, targetID: $quickAddListID, fallback: fallback, prompt: isV2 ? "Add or ask anything…" : "Quick add…",
                            fieldLabel: isV2 ? "Add or ask anything" : nil,
                            onAsk: ask.available ? { ask.ask($0, actions: actions) } : nil, dictates: true,
                            onAddSpoken: { submit($0, to: $1, spoken: true) }, capture: isV2 ? capture : nil) { submit($0, to: $1) }
            if let card = ask.card {
                AskCommandCardView(card: card) { press($0, writable: writable, fallback: fallback) }
            }
        }
    }

    private func submit(_ text: String, to list: ClearList, spoken: Bool = false) -> Bool {
        let taken = isV2 ? ask.submit(text, to: list, spoken: spoken, actions: actions)
            : ask.addPlain(spoken ? ItemNameSplitting.names(in: text) : [text], to: list, actions: actions)
        if let id = ask.takeOpenRequest() { open(id) }
        return taken
    }

    private var actions: AskActions { AskActions(context: modelContext, smartSuggestions: smartSuggestions) }

    /// The words from the box, or from the Ask sheet, as an item on the box's list.
    private func addTyped(_ text: String) {
        let writable = writableLists
        guard let list = writable.first(where: { $0.id == quickAddListID })
            ?? CompanionInboxApplier.primaryWritableList(in: writable, preferredID: nativeGroceryListID) else { return }
        _ = ask.addPlain(text, to: list, actions: actions)
    }

    private func press(_ press: AskCommandCard.Press, writable: [ClearList], fallback: ClearList?) {
        switch press {
        case .undo: ask.undo()
        case .open(let id): open(id)
        case .run(let outcome):
            ask.run(outcome, boxListID: writable.first { $0.id == quickAddListID }?.id ?? fallback?.id, actions: actions)
            if let id = ask.takeOpenRequest() { open(id) }
        case .addAsItem: addTyped(ask.card?.text ?? "")
        case .moveBooking(let itemID, let tripID): ask.move(itemID: itemID, tripID: tripID, actions: actions)
        case .instead(let items, let listID): ask.instead(items, listID: listID, actions: actions)
        case .share(let id): shareList = list(id)
        case .balances(let id): balancesList = list(id)
        case .lists: selectedTab = .lists
        case .groups: selectedTab = .groups
        case .dismiss: ask.card = nil
        }
        refresh()
    }

    private func section(_ block: HomeFeed.Block, _ theme: Theme) -> some View {
        // Tint's list rows are cards already.
        let ownCards = theme.style == .tint && block.section == .pinned
        return VStack(alignment: .leading, spacing: 8) {
            StyleSectionTitle(title: block.section == .pinned && block.cards.first?.kind == .recent ? "Recent" : block.section.title)
                .padding(.horizontal, 4)
            VStack(spacing: ownCards ? 8 : 0) {
                ForEach(block.cards) { card in
                    row(card, theme)
                    if !ownCards && (card.id != block.cards.last?.id || block.more > 0) {
                        Rectangle().fill(theme.separator).frame(height: 1).padding(.leading, 14)
                    }
                }
                if block.more > 0 {
                    Button { path.append(.section(block.section)) } label: {
                        Text("\(block.more) more")
                            .appFont(size: 14, weight: .medium)
                            .foregroundStyle(theme.accent)
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .padding(.horizontal, 14)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(block.more) more in \(block.section.title)")
                    .accessibilityIdentifier("home-more-\(block.section.rawValue)")
                }
            }
            .modifier(CardUnless(ownCards))
        }
    }

    @ViewBuilder
    private func row(_ card: HomeCard, _ theme: Theme) -> some View {
        if card.kind == .pinned || card.kind == .recent {
            if let list = list(card.listID) {
                Button { open(card) } label: {
                    HomeListRow(list: list)
                        .padding(.horizontal, Theme.current.style == .tint ? 0 : 14)
                        .padding(.vertical, Theme.current.style == .tint ? 0 : 6)
                }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("home-card-\(card.id)")
            }
        } else {
            HomeCardRow(card: card, now: now, onOpen: { open(card) }, onAdd: card.kind == .lowStock ? { accept(card) } : nil,
                        onDismiss: { change { $0.dismiss(card, now: .now) } },
                        onSnooze: { change { $0.snooze(card, now: .now, calendar: .current) } },
                        onMute: { change { $0.mute(card.kind) } },
                        onExplain: { explained = card })
        }
    }

    private func emptyState(_ theme: Theme) -> some View {
        VStack(spacing: 8) {
            Text("Nothing needs you").appFont(size: 20, weight: .semibold).foregroundStyle(theme.text)
            Text("Pinned lists, plans and anything due will show here.")
                .appFont(size: 15).foregroundStyle(theme.textSecondary).multilineTextAlignment(.center)
            Button("Go to Lists") { selectedTab = .lists }
                .appFont(size: 15, weight: .medium)
                .foregroundStyle(theme.accent)
                .frame(minWidth: 44, minHeight: 44)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 40)
    }

    @ViewBuilder
    private func destination(_ route: ShellRoute) -> some View {
        switch route {
        case .list(let id):
            if let list = list(id) {
                ListDestination(list: list) { open($0.id) }.equatable()
            } else {
                ContentUnavailableView("List Not Available", systemImage: "list.bullet",
                                       description: Text("It was deleted, archived or is no longer shared with you."))
            }
        case .section(let section):
            let cards = HomeFeed.make(facts, prefs: HomeFeedStore.shared.prefs, now: now, limited: false).blocks.first { $0.section == section }?.cards ?? []
            ScrollView {
                LazyVStack(spacing: 0) {
                    ForEach(cards) { card in
                        row(card, Theme.current)
                        if card.id != cards.last?.id {
                            Rectangle().fill(Theme.current.separator).frame(height: 1).padding(.leading, 14)
                        }
                    }
                }
                .styledCard()
                .padding(16)
            }
            .styledCanvas()
            .navigationTitle(section.title)
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
        }
    }

    // MARK: Actions

    private func change(_ edit: (inout HomeFeedPrefs) -> Void) {
        withAnimation(.easeInOut(duration: 0.2)) { HomeFeedStore.shared.change(edit) }
    }

    private func open(_ id: UUID) {
        HomeFeedStore.shared.recordOpen(id)
        path.append(.list(id))
    }

    private func open(_ card: HomeCard) {
        if card.kind == .inbox { showInbox = true; return }
        if card.kind == .cookAgain {
            cookAgain = card.itemID.flatMap(UUID.init(uuidString:)).flatMap { Recipe.find($0, in: modelContext) }
            return
        }
        guard let list = list(card.listID) else { return }
        if card.kind == .approvals {
            ListOpenAction.request(.review)
            ListOpenAction.handOff(listID: list.id)
        }
        // A plan's card opens its trip on that day.
        if let stop = card.stopID, let day = card.day { _ = TripDayLink.record(stop: stop, day: day) }
        open(list.id)
    }

    private func openListAfterInbox() {
        guard let id = listAfterInbox else { return }
        listAfterInbox = nil
        open(id)
    }

    private func accept(_ card: HomeCard) {
        guard let list = list(card.listID), ask.addPlain(HomeCardText.capitalised(card.name), to: list, actions: actions) else { return }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        refresh()
    }

    // MARK: Header

    private var inboxShown: Bool {
        InboxSheetModel.showsToolbarButton(smartFilingEnabled: smartFilingOn, rowCount: InboxStore.shared.rows.count)
    }

    @ToolbarContentBuilder
    private func headerButtons(_ theme: Theme) -> some ToolbarContent {
        #if canImport(UIKit)
        if theme.style == .native {
            if inboxShown { ToolbarItem(placement: .topBarTrailing) { inboxButton(theme) } }
            ToolbarItem(placement: .topBarTrailing) { settingsButton(theme) }
        } else if StyleBarPlacement.resolve(style: theme.style, verticalEdge: verticalBarEdge) == .bottom {
            if inboxShown {
                ToolbarItem(placement: .topBarTrailing) { inboxButton(theme) }.sharedBackgroundVisibility(.hidden)
            }
            ToolbarItem(placement: .topBarTrailing) { settingsButton(theme) }.sharedBackgroundVisibility(.hidden)
        }
        #else
        ToolbarItem(placement: .automatic) { settingsButton(theme) }
        #endif
    }
    @Environment(\.verticalBarEdge) private var verticalBarEdge

    private func inboxButton(_ theme: Theme) -> some View {
        let unresolved = InboxStore.shared.unresolvedCount
        return Group {
            if theme.style == .native {
                Button { showInbox = true } label: { BarIcon("Inbox", systemImage: "tray") }
                    .tint(theme.accent)
                    .accessibilityLabel(InboxSheetModel.buttonLabel)
            } else {
                StyleIconButton(systemName: "tray", label: InboxSheetModel.buttonLabel) { showInbox = true }
            }
        }
        .inboxCount(unresolved, native: theme.style == .native)
    }

    private func settingsButton(_ theme: Theme) -> some View {
        Group {
            if theme.style == .native {
                Button { showSettings = true } label: { BarIcon("Settings", systemImage: "slider.horizontal.3") }
                    .tint(theme.accent)
                    .accessibilityLabel("Settings")
            } else {
                StyleIconButton(systemName: "slider.horizontal.3", label: "Settings") { showSettings = true }
            }
        }
        .accessibilityIdentifier("home-settings")
    }
}

private struct CardUnless: ViewModifier {
    let hasOwnCards: Bool
    init(_ hasOwnCards: Bool) { self.hasOwnCards = hasOwnCards }

    func body(content: Content) -> some View {
        if hasOwnCards { content } else { content.styledCard() }
    }
}

// MARK: - A card's row

/// One card: what it is, why now, and a menu to put it off or stop it. A suggestion has its own Add button.
private struct HomeCardRow: View {
    /// At the accessibility sizes two lines hold only a few words: nothing is cut there.
    @Environment(\.dynamicTypeSize) private var typeSize
    let card: HomeCard
    let now: Date
    let onOpen: () -> Void
    var onAdd: (() -> Void)?
    let onDismiss: () -> Void
    let onSnooze: () -> Void
    let onMute: () -> Void
    let onExplain: () -> Void

    var body: some View {
        let theme = Theme.current
        let detail = HomeCardText.detail(card, now: now)
        HStack(spacing: 0) {
            Button(action: onOpen) {
                HStack(spacing: 12) {
                    Image(systemName: card.kind.symbol)
                        .appFont(size: 17)
                        .foregroundStyle(isUrgent ? Color.warningText : theme.textSecondary)
                        .frame(minWidth: 26)
                        .accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(HomeCardText.title(card))
                            .appFont(size: 16, weight: .medium)
                            .foregroundStyle(theme.text)
                            .lineLimit(typeSize.isAccessibilitySize ? nil : 2)
                        if !detail.isEmpty {
                            HStack(spacing: 4) {
                                if card.kind == .nextPlan, let date = card.date { Text(date, style: .time) }
                                Text(detail).lineLimit(typeSize.isAccessibilitySize ? nil : 3)
                            }
                            .appFont(size: 13)
                            .foregroundStyle(theme.textSecondary)
                        }
                    }
                    .multilineTextAlignment(.leading)
                    Spacer(minLength: 6)
                }
                .padding(.vertical, 8)
                .frame(minHeight: 52)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("home-card-\(card.id)")
            if let onAdd {
                Button("Add", action: onAdd)
                    .appFont(size: 15, weight: .semibold)
                    .foregroundStyle(theme.accent)
                    .frame(minWidth: 52, minHeight: 44)
                    .contentShape(Rectangle())
                    .buttonStyle(.plain)
                    .accessibilityLabel("Add \(card.name) to \(card.otherName ?? "")")
                    .accessibilityIdentifier("home-add-\(card.id)")
            }
            Menu {
                Button(action: onDismiss) { Label("Dismiss", systemImage: "xmark") }
                Button(action: onSnooze) { Label("Hide Until Tomorrow", systemImage: "moon.zzz") }
                Button(action: onMute) { Label("Stop Showing \(card.kind.name)", systemImage: "eye.slash") }
                Divider()
                Button(action: onExplain) { Label("Why Am I Seeing This?", systemImage: "questionmark.circle") }
            } label: {
                Image(systemName: "ellipsis")
                    .appFont(size: 15, weight: .semibold)
                    .foregroundStyle(theme.textTertiary)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .accessibilityLabel("More for \(HomeCardText.title(card))")
            .accessibilityIdentifier("home-menu-\(card.id)")
        }
        .padding(.leading, 14)
    }

    private var isUrgent: Bool { card.kind == .cancelBy || card.kind == .clash || card.kind == .overdue || card.kind == .overBudget }
}

// MARK: - Customise Home

struct CustomiseHomeSheet: View {
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let store = HomeFeedStore.shared
        NavigationStack {
            List {
                Section {
                    ForEach(HomeSection.allCases, id: \.self) { section in
                        Toggle(section.title, isOn: Binding(
                            get: { !store.prefs.hiddenSections.contains(section) },
                            set: { on in store.change { if on { $0.hiddenSections.remove(section) } else { $0.hiddenSections.insert(section) } } }
                        ))
                        .accessibilityIdentifier("customise-\(section.rawValue)")
                    }
                } header: {
                    StyleSectionTitle(title: "Show on Home")
                } footer: {
                    Text("Home is worked out on this device from your own lists. It doesn't use AI.").sectionNote()
                }
                .styledRow()
                let muted = HomeCardKind.allCases.filter { store.prefs.mutedKinds.contains($0) }
                if !muted.isEmpty {
                    Section {
                        ForEach(muted, id: \.self) { kind in
                            Button { store.change { $0.mutedKinds.remove(kind) } } label: {
                                LabeledContent(kind.name) { Text("Show Again").foregroundStyle(Theme.current.accent) }
                            }
                            .buttonStyle(.plain)
                            .frame(minHeight: 44)
                        }
                    } header: {
                        StyleSectionTitle(title: "Stopped")
                    }
                    .styledRow()
                }
                Section {
                    Button("Reset Home", role: .destructive) { store.reset() }
                        .accessibilityIdentifier("home-reset")
                } footer: {
                    Text("Shows every section again, and anything you dismissed or stopped.").sectionNote()
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Customise Home")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { BarButton("Done", systemImage: "checkmark") { dismiss() } }
            }
        }
        .appStyled()
    }
}
