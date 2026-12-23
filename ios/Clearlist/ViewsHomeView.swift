//
//  HomeView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData
import Combine

// MARK: - Home View

struct HomeView: View, Equatable {
    @Environment(\.modelContext) private var modelContext

    // Two queries avoid Bool SortDescriptor (Bool is not Comparable in Swift)
    private static let pinnedFilter: Predicate<ClearList> = #Predicate { list in
        !list.isArchived && !list.isTemplate && list.isPinned && list.parentListID == nil
    }
    private static let regularFilter: Predicate<ClearList> = #Predicate { list in
        !list.isArchived && !list.isTemplate && !list.isPinned && list.parentListID == nil
    }
    private static let templateFilter: Predicate<ClearList> = #Predicate { list in
        !list.isArchived && list.isTemplate && list.parentListID == nil
    }

    @Query(filter: HomeView.pinnedFilter, sort: \ClearList.updatedAt, order: .reverse)
    private var storedPinnedLists: [ClearList]
    private var pinnedLists: [ClearList] { storedPinnedLists.filter(isShown).filter { !$0.isGroup && !isInsideGroup($0) } }

    @Query(filter: HomeView.regularFilter, sort: \ClearList.updatedAt, order: .reverse)
    private var storedRegularLists: [ClearList]
    /// A pinned group stays in Lists as a card (groups aren't pinned rows), and the lists inside a group show in its
    /// card (docs/groups/DESIGN.md §5.3 1). While searching every list shows by itself.
    private var regularLists: [ClearList] {
        (storedRegularLists + storedPinnedLists.filter(\.isGroup)).filter(isShown).filter { !isInsideGroup($0) }
    }

    /// A list whose group is on this device (a list-only member has no group here, so it shows as a normal list).
    private func isInsideGroup(_ list: ClearList) -> Bool {
        guard searchText.isEmpty, let groupID = list.groupID, !list.isGroup else { return false }
        return everyList.contains { $0.id == groupID && $0.isGroup && !$0.isDeleted }
    }

    /// The household's "you", for counting personal-list items given to the user.
    @Query(filter: #Predicate<HouseholdMember> { $0.isCurrentUser }, sort: \HouseholdMember.createdAt)
    private var householdMe: [HouseholdMember]

    @Query(filter: HomeView.templateFilter, sort: \ClearList.name)
    private var storedTemplateLists: [ClearList]
    private var templateLists: [ClearList] { storedTemplateLists.filter(isShown) }

    private var lists: [ClearList] { pinnedLists + regularLists }

    @State private var showNewListSheet = false
    /// Groups (docs/groups/DESIGN.md §5.3): the list being moved into one, and the group being deleted.
    @State private var listToMoveToGroup: ClearList?
    @State private var groupToDelete: ClearList?
    @State private var listToRemoveFromGroup: ClearList?
    @State private var showSettings     = false
    @State private var showReceiptScanner = false
    @State private var showArchive = false
    /// ClearList V2's recipe library.
    @State private var showRecipes = false
    @AppStorage(V2Flags.shellKey) private var v2Stored = false
    private var showsRecipes: Bool { V2Flags.isShellOn(stored: v2Stored) }
    /// Smart Inbox: the icon shows once smart filing is on (or the inbox holds something); the sheet is its one surface.
    @State private var showInbox = false
    @State private var launchInboxScanner = false
    @Environment(\.scenePhase) private var scenePhase
    private var smartFilingOn: Bool { SmartFilingSwitch.shared.isOn }
    /// The open list: beside Lists on a wide screen, pushed over it on a narrow one.
    @State private var selectedList: ClearList?
    /// What a narrow (collapsed) Lists shows, as the split view last said or was last told. After Back from a screen inside the
    /// open list it is `.sidebar` with the list still showing: see `OpenListColumn`.
    @State private var compactColumn: NavigationSplitViewColumn = .sidebar
    /// What is on screen of Lists, the open list and the screens opened inside it, as they report it. Never read while drawing.
    @State private var openColumn = OpenListColumn()
    /// Both columns, always: the styles' own Lists/Analytics bar lives in the Lists column.
    @State private var columnVisibility: NavigationSplitViewVisibility = .all
    #if canImport(UIKit)
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    #endif
    /// The edge the system's bars stand on (iPhone Duo, iOS 27.1), nil where
    /// they run across the top and bottom.
    @Environment(\.verticalBarEdge) private var sceneBarEdge
    // Keyed by the list's stable UUID (not ObjectIdentifier, which SwiftData can
    // hand back as a different instance after a refault, re-triggering the animation).
    @State private var rowAppeared: [UUID: Bool] = [:]
    @State private var showBuyAgain = false
    @State private var searchText = ""
    @Environment(\.dynamicTypeSize) private var typeSize
    /// V2 has no Analytics tab: Lists' search finds Insights.
    @State private var showInsights = false
    @AppStorage(V2Flags.shellKey) private var v2Shell = false
    @State private var listToArchive: ClearList?

    // Rename
    @State private var showRenameAlert = false
    @State private var renameText = ""
    @State private var listToRename: ClearList?

    // Templates + collected items
    @State private var templateStart: TemplateStartRequest?
    @State private var listToClearCollected: ClearList?
    @State private var deleter = ListDeleter()
    #if DEBUG
    /// A screen the style gallery opens over Lists (see `StyleGallery`).
    @State private var galleryPage: GalleryPage?
    #endif
    /// The list Compact's quick-add field adds to (nil: the primary grocery list).
    @State private var quickAddListID: UUID?
    /// Soft's pinned grid's width, for how many cards fit on a row.
    @State private var softGridWidth: CGFloat = 0
    @AppStorage("clearlist.smartSuggestions") private var smartSuggestions = true

    /// Only the newest receipt can drive the Buy Again card.
    static let latestReceiptDescriptor: FetchDescriptor<Receipt> = {
        var descriptor = FetchDescriptor<Receipt>(sortBy: [SortDescriptor(\.receiptDate, order: .reverse)])
        descriptor.fetchLimit = 1
        return descriptor
    }()
    @Query(HomeView.latestReceiptDescriptor) private var latestReceipts: [Receipt]

    /// Drives the archive badge and feeds ArchivedListsView (one query for both).
    @Query(filter: #Predicate<ClearList> { $0.isArchived == true },
           sort: \ClearList.updatedAt, order: .reverse)
    private var storedArchivedLists: [ClearList]
    /// Stops are filed in the archive by convention but never listed there (§3.3); orphaned ones are.
    @Query private var everyList: [ClearList]
    private var archivedLists: [ClearList] { Self.archived(stored: storedArchivedLists, all: everyList, isShown: isShown) }

    /// What the archive lists, newest first: the archived top-level lists and every orphan, less those not shown.
    static func archived(stored: [ClearList], all: [ClearList], isShown: (ClearList) -> Bool) -> [ClearList] {
        TripTree.archiveShown(stored.filter(isShown), allLists: all).filter(isShown)
            .sorted { $0.updatedAt > $1.updatedAt }
    }

    /// This account's lists, less any being deleted (see `ListDeleter`) or already deleted by sync or iCloud: checked
    /// first, as a list a saved deletion detached can't load the type nothing had read yet (a fatal error). A row
    /// `List` builds lazily from the lists it last had can still get such a list for a frame; `HomeListRow` and
    /// `ListMarker` draw nothing for it (the rows keep one view per list, so `List` stays lazy).
    private func isShown(_ list: ClearList) -> Bool {
        isAvailable(list) && list.isVisibleToCurrentAccount && !deleter.isHidden(list)
    }

    /// The receipt whose Buy Again card was dismissed; a newer receipt shows it again.
    @AppStorage("clearlist.buyAgainDismissedReceiptID") private var dismissedBuyAgainReceiptID = ""

    /// IDs of lists whose auto-archive nudge card has been dismissed this session.
    @State private var dismissedNudgeIDs: Set<String> = []

    /// Non-permanent, non-archived lists that have been at 100% for 30+ minutes.
    private func completionNudgeLists(in lists: [ClearList]) -> [ClearList] {
        let threshold: TimeInterval = 30 * 60 // 30 minutes
        let now = Date()
        return lists.filter { list in
            guard !list.isPermanent,
                  let completedAt = list.completedAt,
                  list.countedCount > 0,
                  list.progress >= 1.0,
                  now.timeIntervalSince(completedAt) >= threshold,
                  !dismissedNudgeIDs.contains(list.id.uuidString)
            else { return false }
            return true
        }
    }

    // Travel Detection
    @State private var travelService = TravelDetectionService()
    @Query(
        filter: #Predicate<DetectedTrip> { trip in trip.isDismissed == false && trip.isConvertedToList == false },
        sort: \DetectedTrip.startDate
    ) private var pendingTrips: [DetectedTrip]
    @AppStorage("clearlist.travelDetectionEnabled") private var travelEnabled = true

    #if canImport(UIKit)
    @StateObject private var receiptDetector = ReceiptPhotoDetector()
    @AppStorage("clearlist.autoDetectReceipts") private var autoDetectReceipts = false
    #endif

    /// Written by ContentView when a widget or deep link targets a specific list.
    @AppStorage("clearlist.openListID") private var openListID: String = ""
    /// Set by "Save to ClearList" when smart filing is off and the user accepts the offer to open Settings.
    @AppStorage("clearlist.openSettingsRequest") private var openSettingsRequest = false
    /// A tapped Smart Inbox digest or urgent alert (`InboxNotifyRoute`) asks for the inbox sheet.
    @AppStorage(InboxNotifyRoute.openKey) private var openInboxRequest = false
    /// A Control's or a widget link's "Scan Receipt" (docs/widgets/DESIGN.md W21, W22).
    @AppStorage(ListOpenAction.scannerKey) private var openReceiptScanner = false

    // MARK: Body

    /// The tab the style's own bottom bar switches (all styles but Native).
    private let selectedTab: Binding<ShellTab>
    /// The tabs that bar shows: V1's two, or V2's three.
    private let tabs: [ShellTab]
    private let shownFor = ShownFor.now

    /// Drawn again for its own lists and state, not whenever the app around the tabs is (see `==`).
    nonisolated static func == (one: HomeView, other: HomeView) -> Bool {
        one.tabs == other.tabs && one.shownFor == other.shownFor
    }

    init(selectedTab: Binding<ShellTab> = .constant(.lists), tabs: [ShellTab] = ShellTab.v1) {
        self.selectedTab = selectedTab
        self.tabs = tabs
    }

    /// Lists and the open list side by side: a regular-width scene (an unfolded
    /// iPhone Duo, an iPad, a large iPhone in landscape), where the split view
    /// below shows both columns. Narrow scenes collapse it into one stack.
    private var isSideBySide: Bool {
        #if canImport(UIKit)
        horizontalSizeClass == .regular
        #else
        true
        #endif
    }

    /// Where Lists' own tab bar and header buttons go: the bottom and the
    /// navigation bar, or a rail down the side when Lists fills a screen whose
    /// bars stand vertically (beside a list, Lists is a sidebar: its bars stay
    /// horizontal).
    private var listsBarPlacement: StyleBarPlacement {
        StyleBarPlacement.listsColumn(style: Theme.current.style, sceneEdge: sceneBarEdge, sideBySide: isSideBySide)
    }

    /// Beside a list with the bars down the side, the tab switch and New list
    /// stand in the list's rail, where Native's tab bar stands in Apple's strip.
    private var tabsInDetailRail: Bool {
        StyleBarPlacement.tabsInDetailRail(style: Theme.current.style, sceneEdge: sceneBarEdge, sideBySide: isSideBySide)
    }

    /// The tab switch and New list for a rail (Compact keeps New list among
    /// its header buttons and at the foot of its lists).
    private func railTabs(hasLists: Bool) -> StyleRailTabs {
        StyleRailTabs(selection: selectedTab, tabs: tabs,
                      onNewList: hasLists && Theme.current.style != .compact ? { showNewListSheet = true } : nil)
    }

    /// One split view whatever the width, never a stack swapped for a split:
    /// SwiftUI collapses and expands it as the scene narrows and widens (fold,
    /// unfold, rotate, resize), so the open list and Lists' state carry over.
    var body: some View {
        NavigationSplitView(columnVisibility: $columnVisibility, preferredCompactColumn: reportedColumn) {
            listActionDialogs(homeScreen)
                .onAppear { openColumn.listsAppeared(listOpen: selectedList != nil && !isSideBySide) }
                .onDisappear { openColumn.listsDisappeared() }
                .navigationSplitViewColumnWidth(min: 320, ideal: 350, max: 400)
                // Lists stays beside the list: hiding it would hide the styles' tab bar too.
                .toolbar(removing: .sidebarToggle)
        } detail: {
            // A stack of its own, so anything a list pushes stays in this column.
            NavigationStack { openListColumn }
                .environment(\.styleRailTabs, tabsInDetailRail ? railTabs(hasLists: hasAnyLists) : nil)
        }
        .navigationSplitViewStyle(.balanced)
        .environment(\.listsBesideList, isSideBySide)
        // On the split view itself: a collapsed split view builds the detail stack's pushed screens from its own
        // environment, not the detail column's.
        .environment(\.detailPushReport, DetailPushReport { closeList(if: openColumn.insideChanged(by: $0)) })
        // Opening a list (a tap, New List, a template, a widget or link) shows it on a narrow screen too; closing one returns to
        // Lists. One opened over another takes its place, so the column stays as it is.
        .onChange(of: selectedList?.id) { old, id in
            if id == nil { compactColumn = .sidebar } else if old == nil || openColumn.listsShows { compactColumn = .detail }
            if let id { HomeFeedStore.shared.recordOpen(id) }
        }
        // Side by side, the column is only what a narrow screen will start from: the open list, or Lists.
        .onChange(of: isSideBySide) { _, wide in
            guard wide else { return }
            openColumn.widened()
            compactColumn = selectedList == nil ? .sidebar : .detail
        }
        .onChange(of: columnVisibility) { _, visibility in
            if visibility != .all { columnVisibility = .all }
        }
    }

    /// Back to Lists on a narrow screen closes the list, so widening afterwards shows no list rather than one the person left.
    private var reportedColumn: Binding<NavigationSplitViewColumn> {
        Binding {
            compactColumn
        } set: { column in
            compactColumn = column
            closeList(if: column == .sidebar && openColumn.inside == 0)
        }
    }

    private func closeList(if left: Bool) {
        if left, !isSideBySide { selectedList = nil }
    }

    /// The detail column: the open list, or (only ever seen side by side) a
    /// note saying where lists open.
    @ViewBuilder
    private var openListColumn: some View {
        if let list = selectedList {
            // A new identity per list, so opening another list over this one
            // (template start, widget) never inherits its state.
            ListDestination(list: list) { selectedList = $0 }.equatable()
                .onAppear { openColumn.listAppeared() }
                .onDisappear { closeList(if: openColumn.listDisappeared()) }
        } else {
            ListsEmptyDetail(hasLists: hasAnyLists) { showNewListSheet = true }
                .styleRail(tabs: tabsInDetailRail ? railTabs(hasLists: hasAnyLists) : nil) { EmptyView() }
        }
    }

    private var hasAnyLists: Bool { !lists.isEmpty || !templateLists.isEmpty }

    /// The open list's row looks selected while the list is beside Lists.
    private func isOpen(_ list: ClearList) -> Bool {
        isSideBySide && selectedList?.id == list.id
    }

    private var homeScreen: some View {
        let theme = Theme.current
        // The lists as this render sees them, worked out once: each is a filter over every list (the archive also a
        // tree walk and a sort), and the screen's pieces below all read them.
        let pinned = pinnedLists, regular = regularLists
        let lists = pinned + regular
        let archivedCount = archivedLists.count
        let sections = HomeListSections(pinned: pinned, regular: regular,
                                        templates: templateLists, query: searchText)
        let firstGroceryList = Self.firstGroceryList(in: lists)
        return VStack(spacing: 0) {
            // At the accessibility text sizes the cards scroll with the lists: fixed above them, three filled the screen.
            let cardsScroll = typeSize.isAccessibilitySize && sections.hasAnyLists
            if !cardsScroll { topCards(lists, firstGroceryList) }

            if !sections.hasAnyLists {
                EmptyStateView(onCreateList: { showNewListSheet = true })
                    .frame(maxHeight: .infinity)
                    .transition(.opacity)
            } else {
                listContent(sections, lists, firstGroceryList, theme)
            }
        }
        .stage { $0
            .styledCanvas()
            .animation(.easeInOut(duration: 0.2), value: sections.hasAnyLists)
            .listDeletionUndo(deleter, frontmost: !showArchive)
            .safeAreaInset(edge: .bottom, spacing: 0) {
                bottomBar(theme, hasLists: sections.hasAnyLists)
            }
            // Outside the bottom bar, so the rail runs the full height of the screen.
            .styleRail(tabs: railTabs(hasLists: sections.hasAnyLists)) { listsRailHeader(theme, archivedCount: archivedCount) }
            .navigationTitle("Lists")
        }
        .stage { $0
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(theme.style == .native ? .large : .inline)
            #endif
            .toolbar { homeToolbar(theme, archivedCount: archivedCount) }
            .styleTabBarVisibility()
            #if DEBUG
            .task {
                guard let screen = StyleGallery.screen else { return }
                try? await Task.sleep(for: .milliseconds(600))
                if let name = StyleGallery.listName { selectedList = lists.first { $0.name == name } }
                switch screen {
                case "settings": showSettings = true
                case "newlist": showNewListSheet = true
                case "archive": showArchive = true
                case "inbox": showInbox = true
                case "loyalty", "household", "stores", "aishortcuts", "receipts", "basket", "inboxrules", "inboxhelp", "rangecalendar", "tripaiedit":
                    galleryPage = GalleryPage(id: screen)
                case _ where GroupGallery.keys.contains(screen):
                    galleryPage = GalleryPage(id: screen)
                case WidgetGallery.key:
                    galleryPage = GalleryPage(id: screen)
                default: break
                }
            }
            .sheet(item: $galleryPage) { page in
                NavigationStack {
                    switch page.id {
                    case "loyalty": LoyaltyCardsView()
                    case "household": HouseholdView()
                    case "stores": StoreLocationsView()
                    case "aishortcuts": AIShortcutsPackView()
                    case "receipts": ReceiptsHistoryView()
                    case "inboxrules": InboxRulesView()
                    case "inboxhelp": InboxCaptureHelpView()
                    case "rangecalendar": GalleryRangeCalendar()
                    case "tripaiedit": GalleryTripAIEdit()
                    case _ where GroupGallery.keys.contains(page.id): GroupGalleryScreen(key: page.id)
                    case WidgetGallery.key: WidgetGalleryScreen()
                    default: BasketTrackerView()
                    }
                }
            }
            #endif
            .sheet(isPresented: $showNewListSheet) {
                NewListSheet { selectedList = $0 }
            }
            .modifier(GroupHomeModals(listToMove: $listToMoveToGroup, groupToDelete: $groupToDelete, listToRemove: $listToRemoveFromGroup,
                                      memberCount: { GroupTree.lists(in: $0.id, from: everyList).count },
                                      groupName: { list in everyList.first { $0.id == list.groupID }?.name ?? "the group" },
                                      onDelete: { deleteGroup($0, deletingLists: $1) },
                                      onRemove: { listToRemoveFromGroup = nil; removeFromGroup($0) }))
        }
        .stage { $0
            .sheet(isPresented: $showSettings) {
                SettingsView()
            }
            .sheet(isPresented: $showBuyAgain) {
                if let groceryList = firstGroceryList {
                    BuyAgainSheet(targetList: groceryList, accentColor: Theme.current.listBaseColor(groceryList.accentColorHex))
                }
            }
            .sheet(isPresented: $showArchive) {
                ArchivedListsView(archived: archivedLists, deleter: deleter) { selectedList = $0 }
            }
            .sheet(isPresented: $showRecipes) {
                RecipeLibraryView(openInbox: smartFilingOn ? { showRecipes = false; showInbox = true } : nil)
            }
            .sheet(isPresented: $showInbox) {
                InboxSheet(store: InboxStore.shared, openList: { openListID = $0.uuidString.lowercased() },
                           launchScanner: $launchInboxScanner)
            }
            // "Scan with ClearList" leaves a request; read it at launch and on every foreground, then clear it.
            .onChange(of: scenePhase, initial: true) {
                guard scenePhase == .active, InboxCaptureRequest.consumeCamera() else { return }
                launchInboxScanner = true
                showInbox = true
            }
        }
        .stage { $0
            .searchable(text: $searchText, prompt: "Search lists and items")
            .sheet(isPresented: $showInsights) { InsightsSheet() }
            .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
                dropUnavailableListReferences()
                openRequestedList()
            }
            // onChange, not only the task: a request made while a list covers this
            // screen (a list started from a template, a widget tap) must still open.
            .onChange(of: openListID, initial: true) { openRequestedList() }
            .onChange(of: openInboxRequest, initial: true) {
                guard openInboxRequest else { return }
                _ = InboxNotifyRoute.consume()
                openInboxRequest = false
                showInbox = true
                Task { await InboxStore.shared.refresh() }
            }
            .onChange(of: openReceiptScanner, initial: true) {
                guard openReceiptScanner else { return }
                openReceiptScanner = false
                showReceiptScanner = true
            }
        }
        .stage { $0
            .onChange(of: openSettingsRequest, initial: true) {
                guard openSettingsRequest else { return }
                openSettingsRequest = false
                showSettings = true
            }
            .task(id: openListID) {
                // The list may still be arriving (join import, CloudKit): each save
                // retries, and an unresolved request expires rather than lingering.
                guard !openListID.isEmpty else { return }
                try? await Task.sleep(for: .seconds(30))
                if !Task.isCancelled {
                    openListID = ""
                    ListOpenAction.clear()
                }
            }
            .task {
                guard travelEnabled, travelService.hasCalendarAccess() else { return }
                let trips = await travelService.scanCalendar()
                guard !Task.isCancelled else { return }
                for trip in TravelDetectionService.unseenTrips(trips, in: modelContext) {
                    modelContext.insert(trip)
                }
            }
            #if canImport(UIKit)
            .task {
                receiptDetector.scanRecentPhotosIfNeeded()
            }
            .onChange(of: autoDetectReceipts) { _, enabled in
                receiptDetector.preferenceDidChange(isEnabled: enabled)
            }
            .sheet(isPresented: $showReceiptScanner) {
                ReceiptScannerView(initialImage: receiptDetector.detectedImage)
            }
            #endif
        }
    }

    // MARK: Toolbar

    private func archiveLabel(_ count: Int) -> String { "Archive (\(count))" }

    @ToolbarContentBuilder
    private func homeToolbar(_ theme: Theme, archivedCount: Int) -> some ToolbarContent {
        #if canImport(UIKit)
        if theme.style != .native {
            // The screen draws its own title; the bar keeps "Lists" for the back button.
            ToolbarItem(placement: .principal) { Color.clear.frame(width: 1, height: 1) }
        }
        if theme.style == .ledger || theme.style == .compact {
            ToolbarItem(placement: .topBarLeading) {
                Text(theme.style == .ledger ? "ClearList" : "Lists")
                    .font(theme.style == .ledger ? .app(size: 15, weight: .semibold) : .app(size: 22, weight: .bold))
                    .foregroundStyle(theme.text)
                    .fixedSize()
                    .accessibilityAddTraits(.isHeader)
            }
            .sharedBackgroundVisibility(.hidden)
        }
        if theme.style == .native {
            if showsRecipes {
                ToolbarItem(placement: .topBarTrailing) { recipesButton(theme) }
            }
            if inboxShown {
                ToolbarItem(placement: .topBarTrailing) { inboxButton(theme) }
            }
            if archivedCount > 0 {
                ToolbarItem(placement: .topBarTrailing) { archiveButton(theme, archivedCount: archivedCount) }
            }
            ToolbarItem(placement: .topBarTrailing) { settingsButton(theme) }
        } else if listsBarPlacement == .bottom {
            if theme.style == .compact {
                // Also at the foot of its lists, which can be a long scroll away.
                ToolbarItem(placement: .topBarTrailing) {
                    StyleIconButton(systemName: "plus", label: "New List") { showNewListSheet = true }
                        .accessibilityIdentifier("new-list")
                }
                .sharedBackgroundVisibility(.hidden)
            }
            if showsRecipes {
                ToolbarItem(placement: .topBarTrailing) { recipesButton(theme) }
                    .sharedBackgroundVisibility(.hidden)
            }
            if inboxShown {
                ToolbarItem(placement: .topBarTrailing) { inboxButton(theme) }
                    .sharedBackgroundVisibility(.hidden)
            }
            if archivedCount > 0 {
                ToolbarItem(placement: .topBarTrailing) { archiveButton(theme, archivedCount: archivedCount) }
                    .sharedBackgroundVisibility(.hidden)
            }
            ToolbarItem(placement: .topBarTrailing) { settingsButton(theme) }
                .sharedBackgroundVisibility(.hidden)
        }
        #else
        ToolbarItem(placement: .automatic) { settingsButton(theme) }
        if showsRecipes {
            ToolbarItem(placement: .automatic) { recipesButton(theme) }
        }
        if inboxShown {
            ToolbarItem(placement: .automatic) { inboxButton(theme) }
        }
        if archivedCount > 0 {
            ToolbarItem(placement: .automatic) { archiveButton(theme, archivedCount: archivedCount) }
        }
        #endif
    }

    /// Lists' header buttons in the style's rail, in the navigation bar's order.
    @ViewBuilder
    private func listsRailHeader(_ theme: Theme, archivedCount: Int) -> some View {
        if theme.style == .compact {
            StyleIconButton(systemName: "plus", label: "New List") { showNewListSheet = true }
                .accessibilityIdentifier("new-list")
        }
        if showsRecipes { recipesButton(theme) }
        if inboxShown { inboxButton(theme) }
        if archivedCount > 0 { archiveButton(theme, archivedCount: archivedCount) }
        settingsButton(theme)
    }

    @ViewBuilder
    private func settingsButton(_ theme: Theme) -> some View {
        if theme.style == .native {
            Button { showSettings = true } label: { BarIcon("Settings", systemImage: "slider.horizontal.3") }
                .tint(theme.accent)
                .accessibilityLabel("Settings")
        } else {
            StyleIconButton(systemName: "slider.horizontal.3", label: "Settings") { showSettings = true }
        }
    }

    @ViewBuilder
    private func recipesButton(_ theme: Theme) -> some View {
        Group {
            if theme.style == .native {
                Button { showRecipes = true } label: { BarIcon("Recipes", systemImage: "book") }
                    .tint(theme.accent)
                    .accessibilityLabel("Recipes")
            } else {
                StyleIconButton(systemName: "book", label: "Recipes") { showRecipes = true }
            }
        }
        .accessibilityIdentifier("recipes-button")
    }

    /// Smart Inbox: nothing for someone who hasn't turned it on and has nothing in it.
    private var inboxShown: Bool {
        InboxSheetModel.showsToolbarButton(smartFilingEnabled: smartFilingOn, rowCount: InboxStore.shared.rows.count)
    }

    /// The Archive pattern: an icon that opens a sheet. Its count is what needs the person, and nothing else.
    @ViewBuilder
    private func inboxButton(_ theme: Theme) -> some View {
        let unresolved = InboxStore.shared.unresolvedCount
        Group {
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

    @ViewBuilder
    private func archiveButton(_ theme: Theme, archivedCount: Int) -> some View {
        if theme.style == .native {
            Button { showArchive = true } label: { BarIcon("Archive", systemImage: "archivebox") }
                .tint(theme.accent)
                .accessibilityLabel(archiveLabel(archivedCount))
        } else {
            StyleIconButton(systemName: "archivebox", label: archiveLabel(archivedCount), badge: theme.style == .compact) {
                showArchive = true
            }
        }
    }

    /// Native: a New List button over the system tab bar. The others: their
    /// own tab bar, with New list where the design has it (Compact puts it in the list).
    @ViewBuilder
    private func bottomBar(_ theme: Theme, hasLists: Bool) -> some View {
        if theme.usesSystemTabBar {
            if hasLists {
                HStack {
                    Button { showNewListSheet = true } label: {
                        Label {
                            Text("New List").appFont(size: 17, weight: .semibold)
                        } icon: {
                            Image(systemName: "plus")
                                .font(.app(size: 13, weight: .bold))
                                .foregroundStyle(theme.onAccentFill)
                                .frame(width: 26, height: 26)
                                .background(theme.accentFill, in: Circle())
                        }
                        .foregroundStyle(theme.accent)
                        .frame(minHeight: 44)
                    }
                    .buttonStyle(.tactile)
                    .accessibilityIdentifier("new-list")
                    Spacer()
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 4)
                .background(theme.canvas)
            }
        } else if !tabsInDetailRail {
            StyleTabBar(selection: selectedTab, tabs: tabs,
                        onNewList: hasLists && theme.style != .compact ? { showNewListSheet = true } : nil)
        }
    }

    /// Confirmations and prompts for list actions (split out of `homeScreen`
    /// to keep each modifier chain small enough to type-check).
    private func listActionDialogs(_ content: some View) -> some View {
        content
            // Archive-reason picker — shown when user archives a list
            .confirmationDialog(
                "Archive \u{201C}\(listToArchive?.name ?? "")\u{201D}?",
                isPresented: .init(
                    get: { listToArchive != nil },
                    set: { if !$0 { listToArchive = nil } }
                ),
                titleVisibility: .visible
            ) {
                ForEach(ClearList.archiveReasons, id: \.self) { reason in
                    Button(reason) {
                        if let list = listToArchive {
                            performArchive(list, reason: reason)
                        }
                    }
                }
                Button("Archive") {
                    if let list = listToArchive { performArchive(list, reason: nil) }
                }
                Button("Cancel", role: .cancel) { listToArchive = nil }
            } message: {
                Text("Choose a reason (optional) — helps you organise your archive.")
            }

            .alert(isRenamingTemplate ? "Rename Template" : "Rename List", isPresented: $showRenameAlert) {
                TextField(isRenamingTemplate ? "Template name" : "List name", text: $renameText)
                Button("Save") {
                    if let list = listToRename, isAvailable(list),
                       !renameText.trimmingCharacters(in: .whitespaces).isEmpty {
                        let old = list.name
                        list.name = renameText.trimmingCharacters(in: .whitespaces)
                        ListAboutReader.shared.renamed(list, from: old)
                        list.markAsUpdated()
                    }
                }
                Button("Cancel", role: .cancel) { }
            }
            .startFromTemplateAlert($templateStart) { selectedList = $0 }
            .confirmationDialog(
                "Clear Collected Items from \u{201C}\(listToClearCollected?.name ?? "")\u{201D}?",
                isPresented: .init(
                    get: { listToClearCollected != nil },
                    set: { if !$0 { listToClearCollected = nil } }
                ),
                titleVisibility: .visible
            ) {
                Button("Clear \(listToClearCollected?.collectedItems.count ?? 0) Collected", role: .destructive) {
                    if let list = listToClearCollected { clearCollected(list) }
                    listToClearCollected = nil
                }
                Button("Cancel", role: .cancel) { listToClearCollected = nil }
            } message: {
                Text(listToClearCollected?.isProject == true
                     ? "Items you still need stay on the list. This is a project: ticked tasks also leave its progress."   // OWNER REVIEW
                     : "Items you still need stay on the list.")
            }
    }

    // MARK: Completion Nudge

    /// A dismissible banner card suggesting the user archive a completed list.
    @ViewBuilder
    private func completionNudgeCard(for list: ClearList) -> some View {
        let large = typeSize.isAccessibilitySize
        let layout = large ? AnyLayout(VStackLayout(alignment: .leading, spacing: 12)) : AnyLayout(HStackLayout(spacing: 12))
        layout {
            HStack(spacing: 12) {
                Text("🎉")
                    .appFont(size: 24)

                VStack(alignment: .leading, spacing: 2) {
                    Text("\(list.name) is done!")
                        .appFont(size: 15, weight: .semibold)
                        .lineLimit(large ? nil : 2)
                    Text("All ^[\(list.checkedCount) item](inflect: true) checked off")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                        .lineLimit(large ? nil : 2)
                }

                Spacer(minLength: 0)
            }

            HStack(spacing: 12) {
                // Archive: the card has said why, so it files the list as Completed in one tap (F3 §6). The swipe and the
                // long press keep the reason dialog.
                Button {
                    withAnimation {
                        _ = dismissedNudgeIDs.insert(list.id.uuidString)
                        performArchive(list, reason: "Completed")
                    }
                } label: {
                    Text("Archive")
                        .appFont(size: 12, weight: .semibold)
                        .foregroundStyle(Theme.current.listColors(list.accentColorHex).onBase)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(Theme.current.listBaseColor(list.accentColorHex), in: Capsule())
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                // A 44 pt tap target that reaches into the card's padding, as the ✕ beside it does.
                .padding(.vertical, -9)

                // Dismiss
                CardDismissButton(label: "Dismiss") {
                    withAnimation { _ = dismissedNudgeIDs.insert(list.id.uuidString) }
                }
            }
        }
        .padding(12)
        .cardStyle()
        .padding(.horizontal, 16)
        .padding(.vertical, 4)
    }

    // MARK: Buy Again

    /// The newest receipt, if it's from the last 30 days (and not one a saved deletion detached).
    private var recentReceipt: Receipt? {
        let cutoff = Calendar.current.date(byAdding: .day, value: -30, to: .now) ?? .distantPast
        return latestReceipts.first { ListViewSafety.isAvailable($0, in: modelContext) && $0.receiptDate >= cutoff }
    }

    /// Where Buy Again adds items; read-only shared lists can't take them.
    private var firstGroceryList: ClearList? { Self.firstGroceryList(in: lists) }

    private static func firstGroceryList(in lists: [ClearList]) -> ClearList? {
        let writable = lists.filter { !$0.isSharedViewer && !$0.isProject }
        return writable.first { $0.listType == .grocery } ?? writable.first
    }

    /// The card opens Buy Again; its ✕ is a sibling, not nested in that button,
    /// so VoiceOver reaches both.
    private func buyAgainCard(receipt: Receipt) -> some View {
        HStack(spacing: 12) {
            Button {
                showBuyAgain = true
            } label: {
                HStack(spacing: 12) {
                    Text("🔄")
                        .appFont(size: 24)

                    VStack(alignment: .leading, spacing: 2) {
                        Text("Buy Again")
                            .appFont(size: 15, weight: .semibold)
                        Text("From \(receipt.storeName) · \(receipt.receiptDate.formatted(date: .abbreviated, time: .omitted))")
                            .appFont(size: 13)
                            .foregroundStyle(.secondary)
                            .lineLimit(typeSize.isAccessibilitySize ? nil : 1)
                    }

                    Spacer()
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            CardDismissButton(label: "Dismiss Buy Again") {
                withAnimation { dismissedBuyAgainReceiptID = receipt.id.uuidString }
            }
        }
        .padding(12)
        .cardStyle()
        .padding(.horizontal, 16)
        .padding(.vertical, 6)
    }

    // MARK: Trip Suggestion Card

    private func tripSuggestionCard(trip: DetectedTrip) -> some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                Text(trip.tripType.emoji)
                    .appFont(size: 28)

                VStack(alignment: .leading, spacing: 2) {
                    Text("Trip to \(trip.destination) detected!")
                        .appFont(size: 15, weight: .semibold)
                        .lineLimit(2)
                    HStack(spacing: 4) {
                        Text(trip.startDate.formatted(date: .abbreviated, time: .omitted))
                        Text("–")
                        Text(trip.endDate.formatted(date: .abbreviated, time: .omitted))
                        Text("·")
                        Text(trip.tripType.displayName)
                    }
                    .appFont(size: 12)
                    .foregroundStyle(.secondary)
                }

                Spacer()

                CardDismissButton(label: "Dismiss trip suggestion") {
                    withAnimation { trip.isDismissed = true }
                }
            }

            HStack(spacing: 12) {
                Button {
                    createPackingList(for: trip)
                } label: {
                    Text("Create Packing List")
                        .appFont(size: 14, weight: .semibold)
                        .foregroundStyle(Theme.current.onCTA)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .background(Theme.current.cta, in: Capsule())
                }
                .buttonStyle(.plain)

                Spacer()
            }
            .padding(.top, 10)
        }
        .padding(12)
        .cardStyle()
        .padding(.horizontal, 16)
        .padding(.vertical, 6)
    }

    private func createPackingList(for trip: DetectedTrip) {
        let list = PackingListGenerator.generate(for: trip, in: modelContext)
        trip.isConvertedToList = true
        trip.convertedListID = list.id
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        selectedList = list
    }

    // MARK: Receipt Detected Banner

    #if canImport(UIKit)
    private var receiptDetectedBanner: some View {
        HStack(spacing: 12) {
            if let image = receiptDetector.detectedImage {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
                    .frame(width: 48, height: 48)
                    .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
            }

            VStack(alignment: .leading, spacing: 2) {
                Text("Receipt detected")
                    .appFont(size: 15, weight: .semibold)
                Text("Found a receipt in your photos")
                    .appFont(size: 13)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Button {
                receiptDetector.acceptDetected()
                showReceiptScanner = true
            } label: {
                Text("Scan Receipt")
                    .appFont(size: 14, weight: .semibold)
                    .foregroundStyle(Theme.current.onCTA)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 7)
                    .background(Theme.current.cta, in: Capsule())
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            // A 44 pt target that reaches into the card's padding, as the Archive button's does.
            .padding(.vertical, -7)

            CardDismissButton(label: "Dismiss detected receipt") {
                receiptDetector.dismissDetected()
            }
        }
        .padding(12)
        .cardStyle()
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }
    #endif

    // MARK: Header

    /// A time-of-day greeting (Soft's header).
    private var heroGreeting: String {
        switch Calendar.current.component(.hour, from: Date()) {
        case 5..<12:  return "Good morning"
        case 12..<17: return "Good afternoon"
        case 17..<22: return "Good evening"
        default:      return "Hello"
        }
    }

    /// The top of the list in each style: Native's subtitle under its large
    /// title, Ledger's big count, Tint's title, Soft's greeting and summary
    /// card, Compact's quick-add field.
    @ViewBuilder
    private func homeHeader(_ theme: Theme, lists: [ClearList], firstGroceryList: ClearList?) -> some View {
        Group {
            switch theme.style {
            case .native:
                OpenTotal(in: lists) { total in
                    Text("\(total.left) \(total.itemWord) to get across \(total.lists) \(total.listWord)")
                        .appFont(size: 15)
                        .foregroundStyle(Theme.current.textSecondary)
                }
                    .equatable()
                    .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 4, trailing: 20))
            case .ledger:
                OpenTotal(in: lists) { total in
                    HStack(alignment: .firstTextBaseline, spacing: 12) {
                        Text("\(total.left)")
                            .font(.appNumber(size: 72, weight: .light))
                            .tracking(-2)
                            .contentTransition(.numericText())
                            .animation(AppTheme.Motion.snappy, value: total.left)
                        Text("\(total.itemWord) to get\nacross \(total.lists) \(total.listWord)")
                            .appFont(size: 17)
                            .foregroundStyle(Theme.current.textSecondary)
                    }
                }
                .equatable()
                .padding(.top, 12)
                .padding(.bottom, 12)
                .accessibilityElement(children: .combine)
                .listRowInsets(EdgeInsets(top: 0, leading: 24, bottom: 0, trailing: 24))
            case .tint:
                VStack(alignment: .leading, spacing: 2) {
                    Text("ClearList")
                        .appFont(size: 30, weight: .bold)
                        .tracking(-0.6)
                        .accessibilityAddTraits(.isHeader)
                    OpenTotal(in: lists) { total in
                        Text("\(total.left) \(total.itemWord) left across \(total.lists) \(total.listWord)")
                            .appFont(size: 15)
                            .foregroundStyle(Theme.current.textSecondary)
                    }
                    .equatable()
                }
                .padding(.bottom, 14)
                .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 0, trailing: 20))
            case .soft:
                VStack(alignment: .leading, spacing: 20) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(heroGreeting)
                            .appFont(size: 14)
                            .foregroundStyle(theme.textSecondary)
                        Text("Your Lists")
                            .appFont(size: 28, weight: .bold)
                            .tracking(-0.5)
                            .accessibilityAddTraits(.isHeader)
                    }
                    OpenTotal(in: lists) { total in
                        let theme = Theme.current
                        HStack {
                            Text("\(Text("\(total.left)").font(.app(size: 22, weight: .bold)).foregroundStyle(theme.text)) \(total.itemWord) to get across \(total.lists) \(total.listWord)")
                                .appFont(size: 15)
                                .foregroundStyle(theme.textSecondary)
                            Spacer(minLength: 8)
                            Image(systemName: total.left == 0 ? "checkmark.circle" : "cart")
                                .appFont(size: 19)
                                .foregroundStyle(theme.accent)
                                .accessibilityHidden(true)
                        }
                    }
                    .equatable()
                    .padding(.vertical, 16)
                    .padding(.horizontal, 18)
                    .background(theme.surface, in: RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous))
                }
                .padding(.bottom, 4)
                .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 0, trailing: 20))
            case .compact:
                CompactQuickAdd(lists: lists.filter { !$0.isSharedViewer }, targetID: $quickAddListID,
                                fallback: firstGroceryList) { name, list in
                    ListDetailView.addItem(named: name, to: list, smartSuggestions: smartSuggestions, in: modelContext) != nil
                }
                .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
            }
        }
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
    }

    /// The cards above the lists: a receipt found, Buy Again, a trip found, and lists that are done.
    @ViewBuilder
    private func topCards(_ lists: [ClearList], _ firstGroceryList: ClearList?) -> some View {
        #if canImport(UIKit)
        if autoDetectReceipts && receiptDetector.showBanner {
            receiptDetectedBanner
                .transition(.move(edge: .top).combined(with: .opacity))
        }
        #endif

        if firstGroceryList != nil, let latestReceipt = recentReceipt,
           latestReceipt.id.uuidString != dismissedBuyAgainReceiptID {
            buyAgainCard(receipt: latestReceipt)
                .transition(.move(edge: .top).combined(with: .opacity))
        }

        if travelEnabled, let trip = pendingTrips.first {
            tripSuggestionCard(trip: trip)
                .transition(.move(edge: .top).combined(with: .opacity))
        }

        // Auto-archive nudge: one card per completed list, up to 2
        ForEach(completionNudgeLists(in: lists).prefix(2), id: \.persistentModelID) { list in
            completionNudgeCard(for: list)
                .transition(.move(edge: .top).combined(with: .opacity))
        }
    }

    // MARK: List Content

    private func listContent(_ sections: HomeListSections, _ lists: [ClearList], _ firstGroceryList: ClearList?,
                             _ theme: Theme) -> some View {
        Group {
            let findsInsights = V2Flags.isShellOn(stored: v2Shell) && InsightsSearch.matches(searchText)
            if !searchText.isEmpty && sections.isEmpty && !findsInsights {
                // As the app's other searches say it (Currency): Title Case, the query in curly quotes.
                ContentUnavailableView("No Results for \u{201C}\(searchText)\u{201D}", systemImage: "magnifyingglass",
                                       description: Text("Try a different list name or item."))
            } else {
                // Only Compact highlights the quick-add target; resolve it once per
                // render instead of re-scanning `lists` for every row.
                let quickAddTargetID: UUID? = theme.style == .compact
                    ? (quickAddListID.flatMap { id in lists.first { $0.id == id }?.id } ?? firstGroceryList?.id)
                    : nil
                List {
                    if searchText.isEmpty && typeSize.isAccessibilitySize {
                        topCards(lists, firstGroceryList)
                            .listRowInsets(EdgeInsets())
                            .listRowBackground(Color.clear)
                            .listRowSeparator(.hidden)
                    }

                    if searchText.isEmpty {
                        Section { homeHeader(theme, lists: lists, firstGroceryList: firstGroceryList) }
                            .listSectionSeparator(.hidden)
                    }

                    if findsInsights {
                        Section {
                            Button { showInsights = true } label: {
                                Label("Insights", systemImage: "chart.bar")
                                    .appFont(size: 16, weight: .medium)
                                    .foregroundStyle(theme.text)
                                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                                    .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .accessibilityIdentifier("search-insights")
                        }
                        .styledRow()
                    }

                    if !sections.pinned.isEmpty {
                        listSection("Pinned", counting: theme.style == .compact && searchText.isEmpty ? lists : nil, theme: theme) {
                            if theme.style == .soft {
                                softPinnedGrid(sections.pinned)
                            } else {
                                ForEach(Array(sections.pinned.enumerated()), id: \.element.persistentModelID) { position, list in
                                    listRow(for: list, position: position, of: sections.pinned.count, theme: theme,
                                            quickAddTargetID: quickAddTargetID)
                                }
                            }
                        }
                    }

                    if !sections.regular.isEmpty || theme.style == .compact {
                        listSection(theme.style == .soft ? "All Lists" : "Lists", theme: theme,
                                    showsTitle: !sections.pinned.isEmpty || theme.style != .native) {
                            ForEach(Array(sections.regular.enumerated()), id: \.element.persistentModelID) { position, list in
                                listRow(for: list, position: sections.pinned.count + position,
                                        of: sections.regular.count, at: position, theme: theme,
                                        quickAddTargetID: quickAddTargetID)
                            }
                            if theme.style == .compact && searchText.isEmpty {
                                compactNewListRow(theme)
                            }
                        }
                    }

                    if !sections.templates.isEmpty {
                        listSection("Templates", theme: theme) {
                            ForEach(Array(sections.templates.enumerated()), id: \.element.persistentModelID) { position, template in
                                templateRow(for: template, at: position, of: sections.templates.count, theme: theme)
                            }
                        }
                    }

                    // Item-level matches (the list doesn't match by name)
                    if !sections.itemMatches.isEmpty {
                        listSection("Items in Lists", theme: theme) {
                            ForEach(Array(sections.itemMatches.enumerated()), id: \.element.list.persistentModelID) { position, match in
                                itemMatchRow(list: match.list, matchingItems: match.items,
                                             at: position, of: sections.itemMatches.count, theme: theme)
                            }
                        }
                    }

                    // Breathing room above the bottom bar
                    Color.clear
                        .frame(height: 16)
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                }
                .modifier(HomeListStyle(grouped: theme.style == .native))
                .styledList()
                .scrollIndicators(.hidden)
            }
        }
    }

    /// A section whose title is a header in Native's grouped list and an
    /// ordinary first row elsewhere (plain-list headers would stick and blur).
    /// Tint's list sections go untitled: its pinned cards carry a pin.
    @ViewBuilder
    private func listSection<Rows: View>(_ title: String, counting lists: [ClearList]? = nil, theme: Theme,
                                         showsTitle: Bool = true, @ViewBuilder rows: () -> Rows) -> some View {
        let titled = showsTitle && !(theme.style == .tint && (title == "Pinned" || title == "Lists"))
        if theme.style == .native {
            Section {
                rows()
            } header: {
                if titled { sectionTitle(title, counting: lists).textCase(nil) }
            }
        } else {
            Section {
                if titled {
                    sectionTitle(title, counting: lists)
                        .padding(.top, theme.style == .ledger ? 20 : 14)
                        .padding(.bottom, theme.style == .ledger ? 0 : 6)
                        .listRowInsets(EdgeInsets(top: 0, leading: Self.sideInset(theme) + (theme.style == .compact ? 12 : 0),
                                                  bottom: 0, trailing: Self.sideInset(theme) + (theme.style == .compact ? 12 : 0)))
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                }
                rows()
            }
            .listSectionSeparator(.hidden)
        }
    }

    /// A section's title, with how much is open on `lists` at its end.
    @ViewBuilder
    private func sectionTitle(_ title: String, counting lists: [ClearList]?) -> some View {
        if let lists {
            OpenTotal(in: lists) { StyleSectionTitle(title: title, detail: "\($0.left) open") }.equatable()
        } else {
            StyleSectionTitle(title: title)
        }
    }

    /// How far rows sit from the screen's edges, by style.
    static func sideInset(_ theme: Theme) -> CGFloat {
        switch theme.style {
        case .native, .tint: return 16
        case .ledger: return 24
        case .soft: return 20
        case .compact: return 8
        }
    }

    /// Insets, background and separators for a row at `position` of `count`,
    /// marked while its list is open beside Lists.
    private func rowChrome(_ theme: Theme, at position: Int, of count: Int, isSelected: Bool = false) -> some ViewModifier {
        HomeRowChrome(theme: theme, position: RowPosition(index: position, count: count), isSelected: isSelected)
    }

    /// Soft's pinned lists: cards two to a row, more where Lists is wider
    /// (long-press for the list's actions).
    private func softPinnedGrid(_ pinned: [ClearList]) -> some View {
        let spacing: CGFloat = 12
        let count = WideLayout.columns(fitting: softGridWidth, minimum: 160, spacing: spacing, atLeast: 2)
        return LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: spacing), count: count), spacing: spacing) {
            ForEach(pinned, id: \.persistentModelID) { list in
                let isSelected = isOpen(list)
                Button { selectedList = list } label: {
                    HomeListRow(list: list, me: me, asCard: true, isSelected: isSelected)
                }
                .buttonStyle(CardPressStyle())
                .accessibilityIdentifier("list-\(list.name)")
                .accessibilityAddTraits(isSelected ? .isSelected : [])
                .contextMenu { WhenShown { listMenu(for: list) } }
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { softGridWidth = $0 }
        .listRowInsets(EdgeInsets(top: 0, leading: 20, bottom: 0, trailing: 20))
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
    }

    /// Compact puts New list at the foot of its lists.
    private func compactNewListRow(_ theme: Theme) -> some View {
        Button { showNewListSheet = true } label: {
            Label("New List", systemImage: "plus")
                .appFont(size: 15, weight: .semibold)
                .foregroundStyle(theme.textTertiary)
                .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                .padding(.horizontal, 12)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("new-list")
        .listRowInsets(EdgeInsets(top: 0, leading: 8, bottom: 0, trailing: 8))
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
    }

    /// The user, for the rows to count what is theirs.
    private var me: ListAssignments.Me {
        ListAssignments.Me(userID: SupabaseManager.shared.currentUserId, householdName: householdMe.first?.name)
    }

    // MARK: Item-Match Row Builder
    //
    // Shown in the "Items in Lists" search section when a query matches item
    // names but not the list name itself. Tapping navigates to the list.

    @ViewBuilder
    private func itemMatchRow(list: ClearList, matchingItems: [ListItem], at position: Int, of count: Int,
                              theme: Theme) -> some View {
        let colors = theme.listColors(list.accentColorHex)

        Button { selectedList = list } label: {
            HStack(spacing: 12) {
                ListMarker(list: list, size: 34)

                VStack(alignment: .leading, spacing: 4) {
                    Text(list.name)
                        .appFont(size: 14, weight: .semibold)
                        .foregroundStyle(.secondary)
                        .lineLimit(2)

                    // Show up to 3 matching item names
                    HStack(spacing: 6) {
                        ForEach(Array(matchingItems.prefix(3)), id: \.persistentModelID) { item in
                            Text(item.name)
                                .appFont(size: 13, weight: .medium)
                                .foregroundStyle(.primary)
                                .lineLimit(1)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(colors.wash, in: Capsule())
                        }
                        if matchingItems.count > 3 {
                            Text("+\(matchingItems.count - 3)")
                                .appFont(size: 12)
                                .foregroundStyle(.secondary)
                        }
                    }
                }

                Spacer()
                Image(systemName: "chevron.right")
                    .appFont(size: 12)
                    .foregroundStyle(.tertiary)
            }
            .padding(.vertical, 10)
            .padding(.horizontal, theme.style == .native || theme.style == .ledger ? 0 : 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(CardPressStyle())
        .accessibilityIdentifier("list-\(list.name)")
        .accessibilityAddTraits(isOpen(list) ? .isSelected : [])
        .modifier(rowChrome(theme, at: position, of: count, isSelected: isOpen(list)))
    }

    // MARK: List Row Builder

    private func saveCopyAsTemplateButton(_ list: ClearList) -> some View {
        Button {
            withAnimation { _ = ListTemplates.saveAsTemplate(list, in: modelContext) }
        } label: {
            Label("Save Copy as Template", systemImage: "doc.on.doc")
        }
    }

    private func moveToTemplatesButton(_ list: ClearList) -> some View {
        Button {
            withAnimation { markAsTemplate(list) }
        } label: {
            Label("Move to Templates", systemImage: "rectangle.stack.badge.plus")
        }
    }

    /// `position` is the row's place among the shown lists (it staggers the
    /// entrance); `index` of `count` its place in its own section.
    @ViewBuilder
    private func listRow(for list: ClearList, position: Int, of count: Int, at index: Int? = nil,
                         theme: Theme, quickAddTargetID: UUID? = nil) -> some View {
        let id = list.id
        let appeared = rowAppeared[id] ?? false
        let staggerDelay = Double(min(position, 6)) * 0.055
        let index = index ?? position
        let isSelected = isOpen(list)

        if list.isGroup {
            groupCardRow(for: list, at: index, of: count, theme: theme)
        } else {
        Button {
            selectedList = list
        } label: {
            HomeListRow(list: list, me: me,
                        isHighlighted: theme.style == .compact && list.id == quickAddTargetID,
                        showsDivider: theme.style == .soft && index < count - 1,
                        isSelected: isSelected)
        }
        .buttonStyle(CardPressStyle())
        .accessibilityIdentifier("list-\(list.name)")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        .modifier(rowChrome(theme, at: index, of: count, isSelected: isSelected))
        .opacity(appeared ? 1 : 0)
        .offset(y: appeared ? 0 : 16)
        .onAppear {
            guard rowAppeared[id] == nil else { return }
            DispatchQueue.main.asyncAfter(deadline: .now() + staggerDelay) {
                withAnimation(.spring(response: 0.45, dampingFraction: 0.75)) {
                    rowAppeared[id] = true
                }
            }
        }
        // ── Swipe right → pin / unpin + permanent toggle ─────────────
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            Button {
                withAnimation { togglePin(list) }
            } label: {
                Label(
                    list.isPinned ? "Unpin" : "Pin",
                    systemImage: list.isPinned ? "pin.slash.fill" : "pin.fill"
                )
            }
            .tint(list.isPinned ? .gray : .orange)
            if !list.isSharedViewer {
                Button {
                    withAnimation { togglePermanent(list) }
                } label: {
                    // The menu's words: "Lock" read as if the list couldn't be changed.
                    Label(
                        list.isPermanent ? "Remove Permanent" : "Make Permanent",
                        systemImage: list.isPermanent ? "lock.open.fill" : "lock.fill"
                    )
                }
                .tint(.teal)
            }
        }
        // ── Swipe left → delete (all the way, with Undo) or archive ─────
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            if !list.isPermanent {
                // Not role: .destructive — SwiftUI's own row removal leaves a row restored by Undo unswipeable.
                Button {
                    withAnimation { delete(list) }
                } label: {
                    Label("Delete", systemImage: "trash")
                }
                .tint(.red)
                Button {
                    withAnimation { archiveList(list) }
                } label: {
                    Label("Archive", systemImage: "archivebox")
                }
                .tint(Color(hex: "#636366"))
            }
        }
        // ── Long press → context menu ─────────────────────────────────
        .contextMenu { WhenShown { listMenu(for: list) } }
        }
    }

    /// A group on Home: its card, expanding to its lists (docs/groups/DESIGN.md §5.3 1).
    @ViewBuilder
    private func groupCardRow(for group: ClearList, at index: Int, of count: Int, theme: Theme) -> some View {
        let members = GroupTree.lists(in: group.id, from: everyList).filter(isShown)
        ListPeople(of: group.id) { people in
            GroupCard(group: group, lists: members, people: people.compactMap(\.displayName),
                      onOpen: { selectedList = group }) { list in
                Button { selectedList = list } label: {
                    HomeListRow(list: list, me: me, isSelected: isOpen(list))
                }
                .buttonStyle(CardPressStyle())
                .accessibilityIdentifier("list-\(list.name)")
                .contextMenu { WhenShown { listMenu(for: list) } }
            }
        }
        .listRowInsets(EdgeInsets(top: 6, leading: Self.sideInset(theme), bottom: 6, trailing: Self.sideInset(theme)))
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .contextMenu { groupMenu(for: group) }
    }

    /// A group's long-press actions.
    @ViewBuilder
    private func groupMenu(for group: ClearList) -> some View {
        Button { selectedList = group } label: { Label("Open Group", systemImage: "folder") }
        if !group.isSharedViewer {
            Button {
                renameText = group.name
                listToRename = group
                showRenameAlert = true
            } label: { Label("Rename…", systemImage: "pencil") }
            Button { selectedList = group } label: { Label(group.isSharedRemotely ? "People and Sharing" : "Share Group", systemImage: "person.2") }
            Divider()
            Button { withAnimation { archiveList(group) } } label: { Label("Archive", systemImage: "archivebox") }
            Button(role: .destructive) { groupToDelete = group } label: { Label("Delete…", systemImage: "trash") }
        }
    }

    /// A list's long-press actions (rows and Soft's pinned cards).
    @ViewBuilder
    private func listMenu(for list: ClearList) -> some View {
        if !list.isSharedViewer {
            Button {
                renameText = list.name
                listToRename = list
                showRenameAlert = true
            } label: {
                Label("Rename…", systemImage: "pencil")
            }
        }
        Button {
            withAnimation { togglePin(list) }
        } label: {
            Label(list.isPinned ? "Unpin" : "Pin",
                  systemImage: list.isPinned ? "pin.slash.fill" : "pin.fill")
        }
        if !list.isSharedViewer {
            Button {
                withAnimation { togglePermanent(list) }
            } label: {
                Label(list.isPermanent ? "Remove Permanent" : "Make Permanent",
                      systemImage: list.isPermanent ? "lock.open.fill" : "lock.fill")
            }
        }
        if list.isGrouped {
            Button {
                // A shared group says first who loses access (docs/groups/DESIGN.md §5.3 4).
                if everyList.first(where: { $0.id == list.groupID })?.isSharedRemotely == true { listToRemoveFromGroup = list }
                else { removeFromGroup(list) }
            } label: { Label("Remove from Group", systemImage: "rectangle.badge.minus") }
        } else if GroupTree.canMoveIn(list), !list.isSharedViewer {
            Button { listToMoveToGroup = list } label: { Label("Move to Group…", systemImage: "folder.badge.plus") }
        }
        Divider()
        // Copy (the list stays) vs convert (the list becomes the template);
        // grouped only when both apply, so a lone action stays one tap.
        let canCopy = !list.items.isEmpty
        let canMove = !list.isSharedRemotely
        if canCopy && canMove {
            Menu {
                saveCopyAsTemplateButton(list)
                moveToTemplatesButton(list)
            } label: {
                Label("Template", systemImage: "square.on.square")
            }
        } else if canCopy {
            saveCopyAsTemplateButton(list)
        } else if canMove {
            moveToTemplatesButton(list)
        }
        if !list.isPermanent {
            Divider()
            // No "…": its dialog only confirms (the reason is optional).
            Button {
                withAnimation { archiveList(list) }
            } label: {
                Label("Archive", systemImage: "archivebox")
            }
        }
        // The destructive ones, last and on their own.
        let canClear = !list.collectedItems.isEmpty && !list.isSharedViewer
            && (!list.isSharedRemotely || ItemRules.canClearTicked(SharedListSyncEngine.shared.itemActor(for: list), list.rules))
        if canClear || !list.isPermanent {
            Divider()
            if canClear {
                Button(role: .destructive) {
                    listToClearCollected = list
                } label: {
                    Label("Clear Collected (\(list.collectedItems.count))",
                          systemImage: "checkmark.circle.badge.xmark")
                }
            }
            if !list.isPermanent {
                Button(role: .destructive) {
                    withAnimation { delete(list) }
                } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
        }
    }

    // MARK: Template Row

    @ViewBuilder
    private func templateRow(for template: ClearList, at position: Int, of count: Int, theme: Theme) -> some View {
        let colors = theme.listColors(template.accentColorHex)

        Button {
            templateStart = TemplateStartRequest(template)
        } label: {
            HStack(spacing: 12) {
                ListMarker(list: template, size: 34)

                VStack(alignment: .leading, spacing: 2) {
                    Text(template.name)
                        .appFont(size: 15, weight: .semibold)
                        .foregroundStyle(.primary)
                        .lineLimit(2)
                    Text("^[\(template.totalCount) item](inflect: true)")
                        .appFont(size: 12)
                        .foregroundStyle(.secondary)
                }

                Spacer()

                Label("Start List", systemImage: "plus")
                    .appFont(size: 12, weight: .semibold)
                    .foregroundStyle(theme.style == .ledger ? theme.text : colors.ink)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(theme.style == .ledger ? theme.field : colors.wash, in: Capsule())
            }
            .padding(.vertical, 10)
            .padding(.horizontal, theme.style == .native || theme.style == .ledger ? 0 : 14)
            .contentShape(Rectangle())
        }
        .buttonStyle(CardPressStyle())
        .accessibilityLabel("Start a list from \(template.name)")
        // Marked while the template is open for editing beside Lists.
        .accessibilityAddTraits(isOpen(template) ? .isSelected : [])
        .modifier(rowChrome(theme, at: position, of: count, isSelected: isOpen(template)))
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            Button {
                withAnimation { delete(template) }
            } label: {
                Label("Delete", systemImage: "trash")
            }
            .tint(.red)
        }
        .contextMenu {
            Button {
                templateStart = TemplateStartRequest(template)
            } label: {
                Label("Start List…", systemImage: "plus.square.on.square")
            }
            Button { selectedList = template } label: {
                Label("Edit Template", systemImage: "pencil")
            }
            Button {
                renameText = template.name
                listToRename = template
                showRenameAlert = true
            } label: {
                Label("Rename…", systemImage: "pencil")
            }
            Button {
                withAnimation {
                    template.isTemplate = false
                    template.markAsUpdated()
                }
            } label: {
                Label("Move to Lists", systemImage: "arrow.uturn.backward")
            }
            Divider()
            Button(role: .destructive) {
                withAnimation { delete(template) }
            } label: {
                Label("Delete Template", systemImage: "trash")
            }
        }
    }

    // MARK: Actions

    private func markAsTemplate(_ list: ClearList) {
        for item in list.items where item.isChecked {
            item.toggleChecked()
        }
        list.isTemplate = true
        list.isPinned = false
        list.isPermanent = false
        list.completedAt = nil
        list.markAsUpdated()
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.impact(.light)
        #endif
    }

    private func clearCollected(_ list: ClearList) {
        guard isAvailable(list), !list.isSharedViewer else { return }
        let engine = SharedListSyncEngine.shared
        withAnimation {
            _ = CollectedItems.clear(from: list, in: modelContext, beforeDelete: { item in
                engine.itemWillBeDeleted(item, from: list)
            })
        }
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.notification(.success)
        #endif
    }

    private func archiveList(_ list: ClearList) {
        guard !list.isPermanent else { return }
        listToArchive = list
    }

    /// Deletes `list` (with Undo); an open list closes first, so the space
    /// beside Lists doesn't keep showing it.
    private func delete(_ list: ClearList) {
        guard !list.isPermanent else { return }
        closeIfOpen(list)
        deleter.delete(list, in: modelContext)
    }

    private func deleteGroup(_ group: ClearList, deletingLists: Bool) {
        closeIfOpen(group)
        let all = everyList
        for list in GroupTree.lists(in: group.id, from: all) where deletingLists { closeIfOpen(list) }
        groupToDelete = nil
        GroupEdits.delete(group, deletingLists: deletingLists, among: all, in: modelContext) { message in
            deleter.errorMessage = message
        }
    }

    private func removeFromGroup(_ list: ClearList) {
        Task {
            do { try await SharedListSyncEngine.shared.removeFromGroup(list); try? modelContext.save() }
            catch { deleter.errorMessage = error.localizedDescription }
        }
    }

    /// Closes `list` if it is the open one (it is leaving Lists).
    private func closeIfOpen(_ list: ClearList) {
        if selectedList?.id == list.id { selectedList = nil }
    }

    /// Opens the list named by `openListID` (widget, Siri, deep link, join, arrival
    /// alert) once it exists on this device; otherwise leaves the request pending.
    private func openRequestedList() {
        guard let list = Self.requestedList(openListID, in: modelContext) else { return }
        openListID = ""
        // A widget link may also ask for something once the list is up (add bar, Shopping Mode, approvals; W21).
        ListOpenAction.handOff(listID: list.id)
        selectedList = list
    }

    /// The active list an open request names, if it is on this device yet
    /// (including one inserted but not yet saved, like a just-started list).
    /// A stop's request (a shared trip's alert names the stop its plan or bill is
    /// on) opens its trip, whose screen then goes to the stop (seams review S1).
    static func requestedList(_ id: String, in context: ModelContext) -> ClearList? {
        guard let id = UUID(uuidString: id) else { return nil }
        if let list = topLevelList(id, in: context) { return list }
        let stops = FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id && $0.parentListID != nil })
        guard let stop = (try? context.fetch(stops))?.first(where: { $0.isVisibleToCurrentAccount }) else { return nil }
        return topLevelList(stop.treeRootID, in: context).flatMap { $0.isTripNode ? $0 : nil }
    }

    private static func topLevelList(_ id: UUID, in context: ModelContext) -> ClearList? {
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id && $0.isArchived == false && $0.parentListID == nil })
        return (try? context.fetch(descriptor))?.first { $0.isVisibleToCurrentAccount }
    }

    /// Dialogs act on a list chosen earlier, which sync may have deleted since.
    private func isAvailable(_ list: ClearList) -> Bool {
        ListViewSafety.isAvailable(list, in: modelContext)
    }

    /// The rename prompt is for a template (from Templates' menu), so it says "Template", as its other actions do.
    private var isRenamingTemplate: Bool {
        listToRename.map { isAvailable($0) && $0.isTemplate } ?? false
    }

    /// A saved deletion (here, by sync or CloudKit) detaches retained models;
    /// reading them afterwards can crash, so forget any that are gone.
    private func dropUnavailableListReferences() {
        func isGone(_ list: ClearList?) -> Bool {
            list.map { !isAvailable($0) } ?? false
        }
        if isGone(selectedList) { selectedList = nil }
        if isGone(listToArchive) { listToArchive = nil }
        if isGone(listToClearCollected) { listToClearCollected = nil }
        if isGone(templateStart?.template) { templateStart = nil }
        if isGone(listToRename) {
            listToRename = nil
            showRenameAlert = false
        }
    }

    private func performArchive(_ list: ClearList, reason: String?) {
        listToArchive = nil
        guard isAvailable(list) else { return }
        closeIfOpen(list)
        list.isArchived = true
        list.archiveReason = reason
        list.markAsUpdated()
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.impact(.light)
        #endif
    }

    private func togglePin(_ list: ClearList) {
        list.isPinned.toggle()
        list.markAsUpdated()
    }

    private func togglePermanent(_ list: ClearList) {
        list.isPermanent.toggle()
        list.markAsUpdated()
    }
}

// MARK: - Search

/// What the Lists screen shows for a search, worked out once per render: lists
/// and templates whose name matches, then other lists holding matching items.
struct HomeListSections {
    let pinned: [ClearList]
    let regular: [ClearList]
    let templates: [ClearList]
    let itemMatches: [(list: ClearList, items: [ListItem])]
    /// Whether there is anything to show before searching.
    let hasAnyLists: Bool

    var isEmpty: Bool { pinned.isEmpty && regular.isEmpty && templates.isEmpty && itemMatches.isEmpty }

    init(pinned: [ClearList], regular: [ClearList], templates: [ClearList], query: String) {
        hasAnyLists = !pinned.isEmpty || !regular.isEmpty || !templates.isEmpty
        let query = query.trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else {
            (self.pinned, self.regular, self.templates, itemMatches) = (pinned, regular, templates, [])
            return
        }
        func matches(_ name: String) -> Bool { name.localizedCaseInsensitiveContains(query) }
        self.pinned = pinned.filter { matches($0.name) }
        self.regular = regular.filter { matches($0.name) }
        self.templates = templates.filter { matches($0.name) }
        itemMatches = (pinned + regular).compactMap { list in
            guard !matches(list.name) else { return nil }
            let items = list.items.filter { matches($0.name) }
            return items.isEmpty ? nil : (list, items)
        }
    }
}

// MARK: - List Deletion

enum ListDeletion {
    /// Personal lists are deleted at once. Shared lists go through the sync engine
    /// (leave / stop sharing) so other members keep their items; if that fails
    /// (e.g. offline) the list stays and `failed` gets a message to show.
    /// Returns the shared list's server task; nil when nothing is left to wait for.
    @discardableResult
    static func delete(_ list: ClearList, in context: ModelContext,
                       failed: @escaping (String) -> Void) -> Task<Void, Never>? {
        guard ListViewSafety.isAvailable(list, in: context) else { return nil }
        // A trip or a stop takes what is under it.
        func doomed() -> [ClearList] {
            guard list.isItinerary || list.isTripNode else { return [list] }
            return TripTreeEdits.subtree(of: list, in: (try? context.fetch(FetchDescriptor<ClearList>())) ?? [])
        }
        guard list.isSharedRemotely else {
            // In V2 it doesn't take the recipes imported into it.
            if V2Flags.shell() { RecipeLibrary.adopt(in: context) }
            // A personal trip takes its stops and their plans with it (M5 design 4.7).
            let members = doomed()
            ItemPlaces.handOver(members.flatMap(\.items), in: context)
            withAnimation { for member in members { context.delete(member) } }
            return nil
        }
        let name = list.name
        return Task {
            // Sync may have deleted it before this runs.
            guard ListViewSafety.isAvailable(list, in: context) else { return }
            do {
                let handOn = ItemPlaces.handingOver(doomed().flatMap(\.items), in: context)
                try await SharedListSyncEngine.shared.deleteList(list)
                handOn()
                try? context.save()
            } catch is CancellationError {
            } catch {
                failed("\u{201C}\(name)\u{201D} is still on this device. \(ErrorText.message(for: error))")
            }
        }
    }
}

// MARK: - Start List

/// A "Start List" prompt (from a template) in progress: the template and the name typed so far.
struct TemplateStartRequest {
    let template: ClearList
    /// Captured up front: the prompt must not read a template sync has deleted.
    let templateName: String
    var name: String

    init(_ template: ClearList) {
        self.template = template
        templateName = template.name
        name = template.name
    }

    /// Copies the template into a new list (a blank name keeps the template's);
    /// nil when the template was deleted while the prompt was up.
    func start(in context: ModelContext) -> ClearList? {
        guard ListViewSafety.isAvailable(template, in: context) else { return nil }
        return ListTemplates.startList(from: template, named: name, in: context)
    }
}

extension View {
    /// The one "Start List" prompt (Home and the template's own screen):
    /// asks for a name, creates the list and hands it to `onStart` to open.
    func startFromTemplateAlert(_ request: Binding<TemplateStartRequest?>,
                                onStart: @escaping (ClearList) -> Void) -> some View {
        modifier(StartFromTemplateAlert(request: request, onStart: onStart))
    }
}

private struct StartFromTemplateAlert: ViewModifier {
    @Binding var request: TemplateStartRequest?
    let onStart: (ClearList) -> Void
    @Environment(\.modelContext) private var modelContext

    func body(content: Content) -> some View {
        content.alert("Start List", isPresented: .init(
            get: { request != nil },
            set: { if !$0 { request = nil } }
        )) {
            TextField("List name", text: .init(
                get: { request?.name ?? "" },
                set: { request?.name = $0 }
            ))
            Button("Start") {
                let started = request?.start(in: modelContext)
                request = nil
                guard let started else { return }
                #if canImport(UIKit)
                HapticFeedback.notification(.success)
                #endif
                onStart(started)
            }
            Button("Cancel", role: .cancel) { request = nil }
        } message: {
            Text("Creates a new list with every item from \(request?.templateName ?? "this template"), ready to tick off.")
        }
    }
}

// MARK: - Card Press Style

private struct CardPressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.97 : 1.0)
            .animation(.easeInOut(duration: 0.12), value: configuration.isPressed)
    }
}

// MARK: - List Style

/// Native's grouped list; a plain list for the styles that draw their own rows.
private struct HomeListStyle: ViewModifier {
    let grouped: Bool

    func body(content: Content) -> some View {
        if grouped {
            content.listStyle(.insetGrouped)
        } else {
            content.listStyle(.plain)
        }
    }
}

struct OpenCount {
    var left: Int
    var lists: Int
    var itemWord: String { left == 1 ? "item" : "items" }
    var listWord: String { lists == 1 ? "list" : "lists" }
}

/// How much is still to get across `lists`, in a view of its own. Reading every item of every list is the slowest thing Lists
/// does: here it is done when a list or an item changes, not each time the screen around it is drawn, as it was while a list
/// slid in over it. `content` reads `Theme.current` itself, as the one it was made with may have changed.
struct OpenTotal<Content: View>: View, Equatable {
    private let lists: [ClearList]
    private nonisolated let ids: [ObjectIdentifier]
    private let content: (OpenCount) -> Content

    init(in lists: [ClearList], @ViewBuilder content: @escaping (OpenCount) -> Content) {
        self.lists = lists
        ids = lists.map { ObjectIdentifier($0) }
        self.content = content
    }

    nonisolated static func == (one: Self, other: Self) -> Bool { one.ids == other.ids }

    @Environment(\.modelContext) private var modelContext

    var body: some View {
        // A list sync or iCloud deleted can be here for a frame before Lists drops it, and can't be read (see `HomeListRow`).
        let items = lists.filter { ListViewSafety.isAvailable($0, in: modelContext) }.flatMap { $0.items.filter(\.isOpen) }
        content(OpenCount(left: ItemPlaces.combined(items).left, lists: lists.count))
    }
}

/// A menu's contents, worked out when the menu is shown and not for every row each time the rows are drawn.
struct WhenShown<Content: View>: View {
    @ViewBuilder let content: () -> Content
    var body: some View { content() }
}

/// A Lists-screen row's insets, background and separators in each style, and
/// how it shows its list is open beside Lists: a tinted row (Native), a grey
/// row with a black rule (Ledger), an outlined card (Tint), the selection
/// colour (Soft) or an amber wash (Compact).
private struct HomeRowChrome: ViewModifier {
    let theme: Theme
    let position: RowPosition
    var isSelected = false

    func body(content: Content) -> some View {
        let side = HomeView.sideInset(theme)
        switch theme.style {
        case .native:
            content
                .listRowInsets(EdgeInsets(top: 0, leading: side, bottom: 0, trailing: side))
                .listRowBackground(isSelected ? theme.openRowFill : theme.surface)
                .listRowSeparatorTint(theme.separator)
        case .ledger:
            content
                .listRowInsets(EdgeInsets(top: 0, leading: side, bottom: 0, trailing: side))
                .listRowBackground(ledgerBackground)
                .listRowSeparatorTint(theme.separator)
                .alignmentGuide(.listRowSeparatorLeading) { $0[.leading] }
                .alignmentGuide(.listRowSeparatorTrailing) { $0[.trailing] }
        case .tint:
            // Tint's rows are cards: the open one is outlined, over its wash.
            content
                .overlay {
                    if isSelected {
                        RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
                            .strokeBorder(theme.selection, lineWidth: 2)
                    }
                }
                .listRowInsets(EdgeInsets(top: 5, leading: side, bottom: 5, trailing: side))
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
        case .soft:
            content
                .listRowInsets(EdgeInsets(top: 0, leading: side, bottom: 0, trailing: side))
                .listRowBackground(position.shape(radius: theme.cardRadius)
                    .fill(isSelected ? theme.openRowFill : theme.surface)
                    .padding(.horizontal, side))
                .listRowSeparator(.hidden)
        case .compact:
            content
                .listRowInsets(EdgeInsets(top: 0, leading: side, bottom: 0, trailing: side))
                .listRowBackground(compactBackground(side: side))
                .listRowSeparator(.hidden)
        }
    }

    @ViewBuilder
    private var ledgerBackground: some View {
        if isSelected {
            theme.openRowFill.overlay(alignment: .leading) { Rectangle().fill(theme.rule).frame(width: 3) }
        } else {
            Color.clear
        }
    }

    @ViewBuilder
    private func compactBackground(side: CGFloat) -> some View {
        if isSelected {
            RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
                .fill(theme.openRowFill)
                .padding(.horizontal, side)
        } else {
            Color.clear
        }
    }
}

// MARK: - Compact Quick Add

/// Compact's field at the top of Lists: type an item and it goes on the chosen
/// list (the primary grocery list unless another is picked).
/// V2's Home shows it in every style.
struct CompactQuickAdd: View {
    let lists: [ClearList]
    @Binding var targetID: UUID?
    let fallback: ClearList?
    var prompt: LocalizedStringKey = "Quick add…"
    /// What VoiceOver calls the field, when it does more than add.
    var fieldLabel: String? = nil
    /// Ask ClearList with what is typed (false: it couldn't open, so the text stays); nil hides the button.
    var onAsk: ((String) -> Bool)? = nil
    /// A microphone beside the field (V2's Home); what it hears is shown in the field, never added by itself.
    var dictates = false
    /// Return after dictating; nil adds what was heard with `onAdd`.
    var onAddSpoken: ((String, ClearList) -> Bool)? = nil
    /// V2's camera and add button; the screen attaches `smartCapture` with the same model. `capturesFor` is the origin.
    var capture: InboxCaptureModel? = nil
    var capturesFor: InboxOrigin? = nil
    /// Adds `name` to the list; false when nothing was added (the text stays).
    let onAdd: (String, ClearList) -> Bool

    @State private var text = ""
    @State private var heard = false
    @FocusState private var focused: Bool
    @Environment(\.dynamicTypeSize) private var typeSize

    private var target: ClearList? {
        targetID.flatMap { id in lists.first { $0.id == id } } ?? fallback
    }

    var body: some View {
        let theme = Theme.current
        // At the largest sizes the list's name has a line to itself.
        let layout = typeSize.isAccessibilitySize ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0)) : AnyLayout(HStackLayout(spacing: 8))
        layout {
            HStack(spacing: 8) {
                Image(systemName: "plus")
                    .appFont(size: 15, weight: .bold)
                    .foregroundStyle(theme.accent)
                    .accessibilityHidden(true)
                TextField(prompt, text: $text)
                    .appFont(size: 15)
                    .focused($focused)
                    .submitLabel(.done)
                    .onSubmit(add)
                    .accessibilityLabel(fieldLabel ?? target.map { "Quick add to \($0.name)" } ?? "Quick add")
                    .frame(minHeight: 44)
            }
            HStack(spacing: 8) {
                if dictates { DictationButton(text: $text, heard: $heard) }
                if let capture { SmartCaptureButton(model: capture, origin: capturesFor) }
                if let onAsk, !text.trimmingCharacters(in: .whitespaces).isEmpty {
                    Button {
                        guard onAsk(text) else { return }
                        focused = false
                        text = ""
                    } label: {
                        // OWNER REVIEW.
                        Text("Ask")
                            .appFont(size: 14, weight: .semibold)
                            .foregroundStyle(theme.accent)
                            .frame(minWidth: 44, minHeight: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Ask ClearList")
                    .accessibilityIdentifier("ask-button")
                }
                if let target {
                    Menu {
                        ForEach(lists, id: \.persistentModelID) { list in
                            Button {
                                targetID = list.id
                            } label: {
                                if list.id == target.id {
                                    Label(list.name, systemImage: "checkmark")
                                } else {
                                    Text(list.name)
                                }
                            }
                        }
                    } label: {
                        HStack(spacing: 4) {
                            Text(target.name).lineLimit(1)
                            Image(systemName: "chevron.down").appFont(size: 11, weight: .bold)
                        }
                        .appFont(size: 13, weight: .semibold)
                        .foregroundStyle(theme.textSecondary)
                        .padding(.horizontal, 10)
                        .frame(minHeight: 34)
                        .background(theme.field, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
                        // A 44 pt tap target inside the 48 pt bar.
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .accessibilityLabel("Add to \(target.name)")
                }
            }
        }
        .padding(.leading, 14)
        .padding(.trailing, 6)
        .frame(minHeight: 48)
        .background(theme.addBar, in: RoundedRectangle(cornerRadius: theme.fieldRadius, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: theme.fieldRadius, style: .continuous)
            .strokeBorder(theme.separator, lineWidth: 1))
        .onChange(of: text) { if text.isEmpty { heard = false } }
    }

    private func add() {
        guard let target, !text.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        guard (heard ? onAddSpoken ?? onAdd : onAdd)(text, target) else { return }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        text = ""
        focused = true
    }
}

// MARK: - Empty State

private struct EmptyStateView: View {
    let onCreateList: () -> Void
    @State private var bobbing = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        let theme = Theme.current
        VStack(spacing: 0) {
            Spacer()

            ZStack {
                Circle()
                    .fill(theme.surface)
                    .frame(width: 110, height: 110)
                Text("📋")
                    .font(.app(size: 56))
                    .offset(y: bobbing ? -6 : 0)
                    .animation(
                        .easeInOut(duration: 1.0).repeatForever(autoreverses: true),
                        value: bobbing
                    )
                    .onAppear { if !reduceMotion { bobbing = true } }
            }
            .padding(.bottom, 24)

            Text("No Lists Yet")
                .appFont(size: 24, weight: .bold)
                .accessibilityAddTraits(.isHeader)
                .padding(.bottom, 8)

            Text("Make a list for your shopping, a trip or anything else.")
                .appFont(size: 15)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.bottom, 32)

            Button(action: onCreateList) {
                Label("New List", systemImage: "plus")
                    .appFont(size: 16, weight: .semibold)
                    .foregroundStyle(theme.onCTA)
                    .padding(.horizontal, 28)
                    .padding(.vertical, 15)
                    .background(theme.cta, in: Capsule())
            }
            .buttonStyle(.tactile)
            .accessibilityIdentifier("new-list")

            Spacer()
            Spacer()
        }
        .padding(.horizontal, 40)
    }
}

// MARK: - Previews

#Preview("Home – with data") {
    HomeView()
        .modelContainer(.preview)
}

#Preview("Home – empty") {
    HomeView()
        .modelContainer(for: ClearList.self, inMemory: true)
}
