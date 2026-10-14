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

struct HomeView: View {
    @Environment(\.modelContext) private var modelContext

    // Two queries avoid Bool SortDescriptor (Bool is not Comparable in Swift)
    private static let pinnedFilter: Predicate<ClearList> = #Predicate { list in
        !list.isArchived && !list.isTemplate && list.isPinned
    }
    private static let regularFilter: Predicate<ClearList> = #Predicate { list in
        !list.isArchived && !list.isTemplate && !list.isPinned
    }
    private static let templateFilter: Predicate<ClearList> = #Predicate { list in
        !list.isArchived && list.isTemplate
    }

    @Query(filter: HomeView.pinnedFilter, sort: \ClearList.updatedAt, order: .reverse)
    private var storedPinnedLists: [ClearList]
    private var pinnedLists: [ClearList] { storedPinnedLists.filter { $0.isVisibleToCurrentAccount } }

    @Query(filter: HomeView.regularFilter, sort: \ClearList.updatedAt, order: .reverse)
    private var storedRegularLists: [ClearList]
    private var regularLists: [ClearList] { storedRegularLists.filter { $0.isVisibleToCurrentAccount } }

    @Query(filter: HomeView.templateFilter, sort: \ClearList.name)
    private var storedTemplateLists: [ClearList]
    private var templateLists: [ClearList] { storedTemplateLists.filter { $0.isVisibleToCurrentAccount } }

    private var lists: [ClearList] { pinnedLists + regularLists }

    @State private var showNewListSheet = false
    @State private var showSettings     = false
    @State private var showReceiptScanner = false
    @State private var showArchive = false
    @State private var selectedList: ClearList?
    @State private var rowAppeared: [ObjectIdentifier: Bool] = [:]
    @State private var showBuyAgain = false
    @State private var searchText = ""
    @State private var listToArchive: ClearList?

    // Rename
    @State private var showRenameAlert = false
    @State private var renameText = ""
    @State private var listToRename: ClearList?

    // Templates + collected items
    @State private var templateStart: TemplateStartRequest?
    @State private var listToClearCollected: ClearList?
    @State private var listToDelete: ClearList?
    @State private var deleteErrorMessage: String?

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
    private var archivedLists: [ClearList] { storedArchivedLists.filter { $0.isVisibleToCurrentAccount } }

    /// The receipt whose Buy Again card was dismissed; a newer receipt shows it again.
    @AppStorage("clearlist.buyAgainDismissedReceiptID") private var dismissedBuyAgainReceiptID = ""

    /// IDs of lists whose auto-archive nudge card has been dismissed this session.
    @State private var dismissedNudgeIDs: Set<String> = []

    /// Non-permanent, non-archived lists that have been at 100% for 30+ minutes.
    private var completionNudgeLists: [ClearList] {
        let threshold: TimeInterval = 30 * 60 // 30 minutes
        let now = Date()
        return lists.filter { list in
            guard !list.isPermanent,
                  let completedAt = list.completedAt,
                  !list.items.isEmpty,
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

    // MARK: Body

    var body: some View {
        NavigationStack {
            listActionDialogs(homeScreen)
        }
    }

    private var homeScreen: some View {
        let sections = HomeListSections(pinned: pinnedLists, regular: regularLists,
                                        templates: templateLists, query: searchText)
        return ZStack(alignment: .bottomTrailing) {
            VStack(spacing: 0) {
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
                ForEach(completionNudgeLists.prefix(2), id: \.persistentModelID) { list in
                    completionNudgeCard(for: list)
                        .transition(.move(edge: .top).combined(with: .opacity))
                }

                if !sections.hasAnyLists {
                    EmptyStateView(onCreateList: { showNewListSheet = true })
                        .transition(.opacity)
                } else {
                    listContent(sections)
                }
            }

            if sections.hasAnyLists {
                FloatingAddButton(action: { showNewListSheet = true })
                    .padding(.trailing, 20)
                    .padding(.bottom, 28)
                    .transition(.scale.combined(with: .opacity))
            }
        }
        .animation(.easeInOut(duration: 0.2), value: sections.hasAnyLists)
        .navigationTitle("Clearlist")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.large)
        #endif
        .toolbar {
            // Settings gear — always visible
            #if canImport(UIKit)
            ToolbarItem(placement: .topBarLeading) {
                Button { showSettings = true } label: {
                    Image(systemName: "gear")
                }
                .accessibilityLabel("Settings")
            }
            #else
            ToolbarItem(placement: .automatic) {
                Button { showSettings = true } label: {
                    Image(systemName: "gear")
                }
                .accessibilityLabel("Settings")
            }
            #endif

            // Archive button — shown when there are archived lists
            if !archivedLists.isEmpty {
                #if canImport(UIKit)
                ToolbarItem(placement: .topBarTrailing) {
                    Button { showArchive = true } label: {
                        ZStack(alignment: .topTrailing) {
                            Image(systemName: "archivebox")
                            // Badge showing the archive count (max 99)
                            Text(archivedLists.count > 99 ? "99+" : "\(archivedLists.count)")
                                .font(.system(size: 8, weight: .bold))
                                .foregroundStyle(.white)
                                .padding(.horizontal, 3)
                                .background(Color.orange, in: Capsule())
                                .offset(x: 8, y: -6)
                        }
                    }
                    .accessibilityLabel("Archived lists (\(archivedLists.count))")
                }
                #else
                ToolbarItem(placement: .automatic) {
                    Button { showArchive = true } label: {
                        Image(systemName: "archivebox")
                    }
                    .accessibilityLabel("Archived lists (\(archivedLists.count))")
                }
                #endif
            }
        }
        .sheet(isPresented: $showNewListSheet) {
            NewListSheet { selectedList = $0 }
        }
        .sheet(isPresented: $showSettings) {
            SettingsView()
        }
        .sheet(isPresented: $showBuyAgain) {
            if let groceryList = firstGroceryList {
                BuyAgainSheet(targetList: groceryList, accentColor: Color(hex: groceryList.accentColorHex))
            }
        }
        .sheet(isPresented: $showArchive) {
            ArchivedListsView(archived: archivedLists)
        }
        .searchable(text: $searchText, prompt: "Search lists and items")
        .navigationDestination(item: $selectedList) { list in
            // A new identity per list, so opening another list over this one
            // (template start, widget) never inherits its state.
            ListDetailView(list: list)
                .id(list.id)
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            dropUnavailableListReferences()
            openRequestedList()
        }
        // onChange, not only the task: a request made while a list covers this
        // screen (a list started from a template, a widget tap) must still open.
        .onChange(of: openListID, initial: true) { openRequestedList() }
        .task(id: openListID) {
            // The list may still be arriving (join import, CloudKit): each save
            // retries, and an unresolved request expires rather than lingering.
            guard !openListID.isEmpty else { return }
            try? await Task.sleep(for: .seconds(30))
            if !Task.isCancelled { openListID = "" }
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

    /// Confirmations and prompts for list actions (split out of `homeScreen`
    /// to keep each modifier chain small enough to type-check).
    private func listActionDialogs(_ content: some View) -> some View {
        content
            // Archive-reason picker — shown when user archives a list
            .confirmationDialog(
                "Archive \"\(listToArchive?.name ?? "")\"?",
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

            .alert("Rename List", isPresented: $showRenameAlert) {
                TextField("List name", text: $renameText)
                Button("Save") {
                    if let list = listToRename, isAvailable(list),
                       !renameText.trimmingCharacters(in: .whitespaces).isEmpty {
                        list.name = renameText.trimmingCharacters(in: .whitespaces)
                        list.markAsUpdated()
                    }
                }
                Button("Cancel", role: .cancel) { }
            }
            .startFromTemplateAlert($templateStart) { selectedList = $0 }
            .confirmationDialog(
                "Clear collected items from \"\(listToClearCollected?.name ?? "")\"?",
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
                Text("Items you still need stay on the list.")
            }
            .confirmationDialog(
                "Delete \"\(listToDelete?.name ?? "")\"?",
                isPresented: .init(
                    get: { listToDelete != nil },
                    set: { if !$0 { listToDelete = nil } }
                ),
                titleVisibility: .visible
            ) {
                Button(listToDelete?.isTemplate == true ? "Delete Template" : "Delete List", role: .destructive) {
                    if let list = listToDelete { deleteList(list) }
                    listToDelete = nil
                }
                Button("Cancel", role: .cancel) { listToDelete = nil }
            } message: {
                Text(listToDelete.map { "\($0.deletionSummary) Archive keeps a list without showing it here." } ?? "")
            }
            .alert("Couldn't Delete List", isPresented: .init(
                get: { deleteErrorMessage != nil },
                set: { if !$0 { deleteErrorMessage = nil } }
            )) {
                Button("OK", role: .cancel) {}
            } message: {
                Text(deleteErrorMessage ?? "")
            }
    }

    // MARK: Completion Nudge

    /// A dismissible banner card suggesting the user archive a completed list.
    @ViewBuilder
    private func completionNudgeCard(for list: ClearList) -> some View {
        HStack(spacing: 12) {
            Text("🎉")
                .font(.system(size: 24))

            VStack(alignment: .leading, spacing: 2) {
                Text("\(list.emoji) \(list.name) is done!")
                    .font(.system(size: 15, weight: .semibold))
                    .lineLimit(1)
                Text("All \(list.totalCount) items checked off. Ready to archive?")
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }

            Spacer()

            // Archive button
            Button {
                withAnimation {
                    listToArchive = list
                    _ = dismissedNudgeIDs.insert(list.id.uuidString)
                }
            } label: {
                Text("Archive")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(Color(hex: list.accentColorHex), in: Capsule())
            }
            .buttonStyle(.plain)

            // Dismiss
            Button {
                withAnimation { _ = dismissedNudgeIDs.insert(list.id.uuidString) }
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.tertiary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .padding(.vertical, -10)
            .accessibilityLabel("Dismiss")
        }
        .padding(12)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.vertical, 4)
    }

    // MARK: Buy Again

    /// The newest receipt, if it's from the last 30 days.
    private var recentReceipt: Receipt? {
        let cutoff = Calendar.current.date(byAdding: .day, value: -30, to: .now) ?? .distantPast
        return latestReceipts.first { $0.receiptDate >= cutoff }
    }

    /// Where Buy Again adds items; read-only shared lists can't take them.
    private var firstGroceryList: ClearList? {
        let writable = lists.filter { !$0.isSharedViewer }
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
                        .font(.system(size: 24))

                    VStack(alignment: .leading, spacing: 2) {
                        Text("Buy Again")
                            .font(.system(size: 15, weight: .semibold))
                        Text("From \(receipt.storeName) · \(receipt.receiptDate.formatted(date: .abbreviated, time: .omitted))")
                            .font(.system(size: 13))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }

                    Spacer()
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            Button {
                withAnimation { dismissedBuyAgainReceiptID = receipt.id.uuidString }
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.tertiary)
                    .frame(width: 24, height: 24)
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Dismiss Buy Again")
        }
        .padding(12)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.vertical, 6)
    }

    // MARK: Trip Suggestion Card

    private func tripSuggestionCard(trip: DetectedTrip) -> some View {
        VStack(spacing: 0) {
            HStack(spacing: 12) {
                Text(trip.tripType.emoji)
                    .font(.system(size: 28))

                VStack(alignment: .leading, spacing: 2) {
                    Text("Trip to \(trip.destination) detected!")
                        .font(.system(size: 15, weight: .semibold))
                        .lineLimit(1)
                    HStack(spacing: 4) {
                        Text(trip.startDate.formatted(date: .abbreviated, time: .omitted))
                        Text("–")
                        Text(trip.endDate.formatted(date: .abbreviated, time: .omitted))
                        Text("·")
                        Text(trip.tripType.displayName)
                    }
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                }

                Spacer()

                Button {
                    withAnimation { trip.isDismissed = true }
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(.tertiary)
                        .frame(width: 24, height: 24)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Dismiss trip suggestion")
            }

            HStack(spacing: 12) {
                Button {
                    createPackingList(for: trip)
                } label: {
                    Text("Create Packing List")
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 8)
                        .background(Color(hex: "#007AFF"), in: Capsule())
                }
                .buttonStyle(.plain)

                Spacer()
            }
            .padding(.top, 10)
        }
        .padding(12)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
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
                    .font(.system(size: 15, weight: .semibold))
                Text("Found a receipt in your photos")
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Button {
                receiptDetector.acceptDetected()
                showReceiptScanner = true
            } label: {
                Text("Scan")
                    .font(.system(size: 14, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 7)
                    .background(Color(hex: "#2DD4BF"), in: Capsule())
            }
            .buttonStyle(.plain)

            Button {
                receiptDetector.dismissDetected()
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .frame(width: 28, height: 28)
                    .background(Color.systemGray4, in: Circle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Dismiss detected receipt")
        }
        .padding(12)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .shadow(color: .black.opacity(0.08), radius: 8, y: 2)
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }
    #endif

    // MARK: Hero Summary

    /// A time-of-day greeting for the hero header.
    private var heroGreeting: String {
        switch Calendar.current.component(.hour, from: Date()) {
        case 5..<12:  return "Good morning"
        case 12..<17: return "Good afternoon"
        case 17..<22: return "Good evening"
        default:      return "Good night"
        }
    }

    /// Brand-gradient "balance card": total items still to get across active lists.
    private var heroSummaryCard: some View {
        let activeLists = lists
        let remaining = activeLists.reduce(0) { $0 + max(0, $1.totalCount - $1.checkedCount) }
        let listWord = activeLists.count == 1 ? "list" : "lists"

        return HStack(alignment: .center, spacing: 16) {
            VStack(alignment: .leading, spacing: 4) {
                Text(heroGreeting)
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(.white.opacity(0.85))
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    Text("\(remaining)")
                        .font(.system(size: 40, weight: .bold, design: .rounded))
                        .foregroundStyle(.white)
                        .contentTransition(.numericText())
                        .animation(AppTheme.Motion.snappy, value: remaining)
                    Text(remaining == 1 ? "item to get" : "items to get")
                        .font(.system(size: 15, weight: .medium))
                        .foregroundStyle(.white.opacity(0.9))
                }
                Text("across \(activeLists.count) \(listWord)")
                    .font(.system(size: 13))
                    .foregroundStyle(.white.opacity(0.75))
            }
            Spacer(minLength: 0)
            Image(systemName: remaining == 0 ? "checkmark.circle.fill" : "cart.fill")
                .font(.system(size: 34, weight: .semibold))
                .foregroundStyle(.white.opacity(0.9))
                .shadow(color: .black.opacity(0.15), radius: 6, y: 3)
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .heroGradient()
    }

    // MARK: List Content

    private func listContent(_ sections: HomeListSections) -> some View {
        Group {
            if !searchText.isEmpty && sections.isEmpty {
                VStack(spacing: 14) {
                    Spacer()
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 40, weight: .thin))
                        .foregroundStyle(.secondary)
                    Text("No results for \"\(searchText)\"")
                        .font(.system(size: 17, weight: .semibold))
                    Text("Try a different list name or item.")
                        .font(.system(size: 14))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Spacer()
                }
                .frame(maxWidth: .infinity)
            } else {
                List {
                    // ── Brand hero summary (hidden while searching) ────────
                    if searchText.isEmpty {
                        Section {
                            heroSummaryCard
                        }
                        .listRowInsets(EdgeInsets(top: 6, leading: 16, bottom: 10, trailing: 16))
                        .listRowSeparator(.hidden)
                        .listRowBackground(Color.clear)
                    }

                    // ── Pinned lists matching by name ──────────────────────
                    if !sections.pinned.isEmpty {
                        Section {
                            ForEach(Array(sections.pinned.enumerated()), id: \.element.persistentModelID) { position, list in
                                listRow(for: list, position: position)
                            }
                        } header: {
                            SectionLabel(title: "Pinned", icon: "pin.fill")
                        }
                        .listSectionSeparator(.hidden)
                    }

                    // ── Regular lists matching by name ─────────────────────
                    if !sections.regular.isEmpty {
                        Section {
                            ForEach(Array(sections.regular.enumerated()), id: \.element.persistentModelID) { position, list in
                                listRow(for: list, position: sections.pinned.count + position)
                            }
                        } header: {
                            if !sections.pinned.isEmpty {
                                SectionLabel(title: "Lists", icon: nil)
                                    .padding(.top, 6)
                            }
                        }
                        .listSectionSeparator(.hidden)
                    }

                    let topPadding: CGFloat = sections.pinned.isEmpty && sections.regular.isEmpty ? 0 : 6

                    // ── Templates ──────────────────────────────────────────
                    if !sections.templates.isEmpty {
                        Section {
                            ForEach(sections.templates, id: \.persistentModelID) { template in
                                templateRow(for: template)
                            }
                        } header: {
                            SectionLabel(title: "Templates", icon: "square.on.square")
                                .padding(.top, topPadding)
                        }
                        .listSectionSeparator(.hidden)
                    }

                    // ── Item-level matches (list doesn't match by name) ────
                    if !sections.itemMatches.isEmpty {
                        Section {
                            ForEach(sections.itemMatches, id: \.list.persistentModelID) { match in
                                itemMatchRow(list: match.list, matchingItems: match.items)
                            }
                        } header: {
                            SectionLabel(title: "Items in Lists", icon: "text.magnifyingglass")
                                .padding(.top, topPadding)
                        }
                        .listSectionSeparator(.hidden)
                    }

                    // Bottom breathing room so last card clears the FAB
                    Color.clear
                        .frame(height: 72)
                        .listRowBackground(Color.clear)
                        .listRowSeparator(.hidden)
                }
                .listStyle(.plain)
                .scrollIndicators(.hidden)
            }
        }
    }

    // MARK: Item-Match Row Builder
    //
    // Shown in the "Items in Lists" search section when a query matches item
    // names but not the list name itself. Tapping navigates to the list.

    @ViewBuilder
    private func itemMatchRow(list: ClearList, matchingItems: [ListItem]) -> some View {
        let accentColor = Color(hex: list.accentColorHex)

        Button { selectedList = list } label: {
            HStack(spacing: 12) {
                // List emoji badge
                ZStack {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(accentColor.opacity(0.12))
                        .frame(width: 42, height: 42)
                    Text(list.emoji)
                        .font(.system(size: 22))
                }

                VStack(alignment: .leading, spacing: 4) {
                    Text(list.name)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)

                    // Show up to 3 matching item names
                    HStack(spacing: 6) {
                        ForEach(Array(matchingItems.prefix(3)), id: \.persistentModelID) { item in
                            HStack(spacing: 3) {
                                Text(item.emoji)
                                    .font(.system(size: 13))
                                Text(item.name)
                                    .font(.system(size: 13, weight: .medium))
                                    .foregroundStyle(.primary)
                                    .lineLimit(1)
                            }
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(accentColor.opacity(0.08), in: Capsule())
                        }
                        if matchingItems.count > 3 {
                            Text("+\(matchingItems.count - 3)")
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                        }
                    }
                }

                Spacer()
                Image(systemName: "chevron.right")
                    .font(.system(size: 12))
                    .foregroundStyle(.tertiary)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .cardStyle(accentColor: accentColor)
        }
        .buttonStyle(CardPressStyle())
        .accessibilityIdentifier("list-\(list.name)")
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
    }

    // MARK: List Row Builder

    /// `position` is the row's place among the shown lists; it staggers the entrance.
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

    @ViewBuilder
    private func listRow(for list: ClearList, position: Int) -> some View {
        let id = ObjectIdentifier(list)
        let appeared = rowAppeared[id] ?? false
        let staggerDelay = Double(min(position, 6)) * 0.055

        Button {
            selectedList = list
        } label: {
            ListCard(list: list)
                .contentShape(Rectangle())
        }
        .buttonStyle(CardPressStyle())
        .accessibilityIdentifier("list-\(list.name)")
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 5, leading: 16, bottom: 5, trailing: 16))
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
                    Label(
                        list.isPermanent ? "Unlock" : "Lock",
                        systemImage: list.isPermanent ? "lock.open.fill" : "lock.fill"
                    )
                }
                .tint(.teal)
            }
        }
        // ── Swipe left → archive then delete ─────────────────────────
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            if !list.isPermanent {
                Button(role: .destructive) {
                    listToDelete = list
                } label: {
                    Label("Delete", systemImage: "trash")
                }
                Button {
                    withAnimation { archiveList(list) }
                } label: {
                    Label("Archive", systemImage: "archivebox")
                }
                .tint(Color(hex: "#636366"))
            }
        }
        // ── Long press → context menu ─────────────────────────────────
        .contextMenu {
            if !list.isSharedViewer {
                Button {
                    renameText = list.name
                    listToRename = list
                    showRenameAlert = true
                } label: {
                    Label("Rename", systemImage: "pencil")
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
            if !list.collectedItems.isEmpty && !list.isSharedViewer {
                Button(role: .destructive) {
                    listToClearCollected = list
                } label: {
                    Label("Clear Collected (\(list.collectedItems.count))",
                          systemImage: "checkmark.circle.badge.xmark")
                }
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
                Button {
                    withAnimation { archiveList(list) }
                } label: {
                    Label("Archive", systemImage: "archivebox")
                }
                Button(role: .destructive) {
                    listToDelete = list
                } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
        }
    }

    // MARK: Template Row

    @ViewBuilder
    private func templateRow(for template: ClearList) -> some View {
        let accentColor = Color(hex: template.accentColorHex)

        Button {
            templateStart = TemplateStartRequest(template)
        } label: {
            HStack(spacing: 12) {
                ZStack {
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .fill(accentColor.opacity(0.12))
                        .frame(width: 42, height: 42)
                    Text(template.emoji)
                        .font(.system(size: 22))
                }

                VStack(alignment: .leading, spacing: 2) {
                    Text(template.name)
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(.primary)
                        .lineLimit(1)
                    Text("\(template.totalCount) item\(template.totalCount == 1 ? "" : "s")")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                }

                Spacer()

                Label("Use", systemImage: "plus")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(accentColor)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(accentColor.opacity(0.12), in: Capsule())
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .cardStyle(accentColor: accentColor)
            .contentShape(Rectangle())
        }
        .buttonStyle(CardPressStyle())
        .accessibilityLabel("Start a list from \(template.name)")
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button(role: .destructive) {
                listToDelete = template
            } label: {
                Label("Delete", systemImage: "trash")
            }
        }
        .contextMenu {
            Button {
                templateStart = TemplateStartRequest(template)
            } label: {
                Label("Start List", systemImage: "plus.square.on.square")
            }
            Button { selectedList = template } label: {
                Label("Edit Template", systemImage: "pencil")
            }
            Button {
                renameText = template.name
                listToRename = template
                showRenameAlert = true
            } label: {
                Label("Rename", systemImage: "character.cursor.ibeam")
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
                listToDelete = template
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
            _ = CollectedItems.clear(from: list, in: modelContext) { item in
                engine.itemWillBeDeleted(item, from: list)
            }
        }
        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.notification(.success)
        #endif
    }

    private func deleteList(_ list: ClearList) {
        guard isAvailable(list), !list.isPermanent else { return }
        ListDeletion.delete(list, in: modelContext) { deleteErrorMessage = $0 }
    }

    private func archiveList(_ list: ClearList) {
        guard !list.isPermanent else { return }
        listToArchive = list
    }

    /// Opens the list named by `openListID` (widget, Siri, deep link, join, arrival
    /// alert) once it exists on this device; otherwise leaves the request pending.
    private func openRequestedList() {
        guard let list = Self.requestedList(openListID, in: modelContext) else { return }
        openListID = ""
        selectedList = list
    }

    /// The active list an open request names, if it is on this device yet
    /// (including one inserted but not yet saved, like a just-started list).
    static func requestedList(_ id: String, in context: ModelContext) -> ClearList? {
        guard let id = UUID(uuidString: id) else { return nil }
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id && $0.isArchived == false })
        return (try? context.fetch(descriptor))?.first { $0.isVisibleToCurrentAccount }
    }

    /// Dialogs act on a list chosen earlier, which sync may have deleted since.
    private func isAvailable(_ list: ClearList) -> Bool {
        ListViewSafety.isAvailable(list, in: modelContext)
    }

    /// A saved deletion (here, by sync or CloudKit) detaches retained models;
    /// reading them afterwards can crash, so forget any that are gone.
    private func dropUnavailableListReferences() {
        func isGone(_ list: ClearList?) -> Bool {
            list.map { !isAvailable($0) } ?? false
        }
        if isGone(selectedList) { selectedList = nil }
        if isGone(listToArchive) { listToArchive = nil }
        if isGone(listToDelete) { listToDelete = nil }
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

extension ClearList {
    /// What deleting this list does, for confirmation dialogs.
    var deletionSummary: String {
        guard isSharedRemotely, shareRole != "revoked" else {
            return "\(totalCount) item\(totalCount == 1 ? "" : "s") will be removed from all your devices."
        }
        return shareRole == "owner"
            ? "Sharing stops and the list is deleted from your devices. Members keep a read-only copy."
            : "You'll leave this shared list and it will be removed from your devices."
    }
}

enum ListDeletion {
    /// Personal lists are deleted at once. Shared lists go through the sync engine
    /// (leave / stop sharing) so other members keep their items; if that fails
    /// (e.g. offline) the list stays and `failed` gets a message to show.
    static func delete(_ list: ClearList, in context: ModelContext, failed: @escaping (String) -> Void) {
        guard ListViewSafety.isAvailable(list, in: context) else { return }
        guard list.isSharedRemotely else {
            withAnimation { context.delete(list) }
            return
        }
        let name = list.name
        Task {
            // Sync may have deleted it before this runs.
            guard ListViewSafety.isAvailable(list, in: context) else { return }
            do {
                try await SharedListSyncEngine.shared.deleteList(list)
            } catch is CancellationError {
            } catch {
                failed("\u{201C}\(name)\u{201D} is still on this device. \(error.localizedDescription)")
            }
        }
    }
}

// MARK: - Start from Template

/// A "Start from Template" prompt in progress: the template and the name typed so far.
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
    /// The one "Start from Template" prompt (Home and the template's own screen):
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
        content.alert("Start from Template", isPresented: .init(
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

// MARK: - Section Label

private struct SectionLabel: View {
    let title: String
    let icon: String?

    var body: some View {
        HStack(spacing: 5) {
            if let icon {
                Image(systemName: icon)
                    .font(.system(size: 11, weight: .semibold))
            }
            Text(title)
                .font(.system(size: 12, weight: .semibold))
                .tracking(0.6)
        }
        .textCase(.uppercase)
        .foregroundStyle(.secondary)
        .padding(.top, 4)
    }
}

// MARK: - Empty State

private struct EmptyStateView: View {
    let onCreateList: () -> Void
    @State private var bobbing = false

    var body: some View {
        VStack(spacing: 0) {
            Spacer()

            // Illustration placeholder
            ZStack {
                Circle()
                    .fill(Color.secondarySystemBackground)
                    .frame(width: 110, height: 110)
                Text("📋")
                    .font(.system(size: 56))
                    .offset(y: bobbing ? -6 : 0)
                    .animation(
                        .easeInOut(duration: 1.0).repeatForever(autoreverses: true),
                        value: bobbing
                    )
                    .onAppear { bobbing = true }
            }
            .padding(.bottom, 24)

            Text("No lists yet")
                .font(.system(size: 24, weight: .bold))
                .padding(.bottom, 8)

            Text("Create your first list to start\norganising your shopping.")
                .font(.system(size: 15))
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.bottom, 32)

            Button(action: onCreateList) {
                Label("Create a list", systemImage: "plus")
                    .font(.system(size: 16, weight: .semibold))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 28)
                    .padding(.vertical, 15)
                    .glassPill(accent: .accentColor, selected: true)
            }
            .accessibilityIdentifier("new-list")

            Spacer()
            Spacer()
        }
        .padding(.horizontal, 40)
    }
}

// MARK: - Floating Add Button

private struct FloatingAddButton: View {
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: "plus")
                .font(.system(size: 22, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 58, height: 58)
                .background(AppTheme.brandGradient)
                .clipShape(Circle())
                .overlay(Circle().strokeBorder(Color.white.opacity(0.18), lineWidth: 0.5))
                .shadow(color: AppTheme.brand.opacity(0.45), radius: 16, x: 0, y: 6)
        }
        .buttonStyle(.tactile)
        .accessibilityLabel("New list")
        .accessibilityIdentifier("new-list")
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
