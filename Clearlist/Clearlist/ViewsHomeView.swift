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
    @Query(
        filter: #Predicate<ClearList> { list in list.isArchived == false && list.isPinned == true },
        sort: \ClearList.updatedAt, order: .reverse
    ) private var pinnedLists: [ClearList]

    @Query(
        filter: #Predicate<ClearList> { list in list.isArchived == false && list.isPinned == false },
        sort: \ClearList.updatedAt, order: .reverse
    ) private var regularLists: [ClearList]

    private var lists: [ClearList] { pinnedLists + regularLists }

    /// Lists whose NAME matches the query — shown as full cards.
    private var filteredLists: [ClearList] {
        let query = searchText.trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else { return lists }
        return lists.filter { $0.name.localizedCaseInsensitiveContains(query) }
    }

    /// Pinned subset of filteredLists — preserves section structure during search.
    private var filteredPinned: [ClearList] {
        filteredLists.filter { $0.isPinned }
    }

    /// Regular (unpinned) subset of filteredLists.
    private var filteredRegular: [ClearList] {
        filteredLists.filter { !$0.isPinned }
    }

    /// Item-level matches: lists that DON'T match by name but contain matching items.
    /// Returns (list, matchingItems) pairs — shown as a secondary search-result section.
    private var itemLevelMatches: [(list: ClearList, items: [ListItem])] {
        let query = searchText.trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else { return [] }
        let listNameMatches = Set(filteredLists.map { ObjectIdentifier($0) })
        return lists.compactMap { list in
            guard !listNameMatches.contains(ObjectIdentifier(list)) else { return nil }
            let matched = list.items.filter {
                $0.name.localizedCaseInsensitiveContains(query)
            }
            return matched.isEmpty ? nil : (list, matched)
        }
    }

    @State private var showNewListSheet = false
    @State private var showSettings     = false
    @State private var showReceiptScanner = false
    @State private var showArchive = false
    @State private var selectedList: ClearList?
    @State private var rowAppeared: [ObjectIdentifier: Bool] = [:]
    @State private var showBuyAgain = false
    @State private var searchText = ""
    @State private var isSearching = false
    @State private var listToArchive: ClearList?
    @State private var showArchiveReasonDialog = false

    // Rename
    @State private var showRenameAlert = false
    @State private var renameText = ""
    @State private var listToRename: ClearList?

    @Query(sort: \Receipt.receiptDate, order: .reverse)
    private var recentReceipts: [Receipt]

    @Query(filter: #Predicate<ClearList> { $0.isArchived == true })
    private var archivedLists: [ClearList]

    @AppStorage("clearlist.buyAgainDismissed") private var buyAgainDismissed = false

    /// IDs of lists whose auto-archive nudge card has been dismissed this session.
    @State private var dismissedNudgeIDs: Set<String> = []

    /// Non-permanent, non-archived lists that have been at 100% for 30+ minutes.
    private var completionNudgeLists: [ClearList] {
        let threshold: TimeInterval = 30 * 60 // 30 minutes
        return lists.filter { list in
            guard !list.isPermanent,
                  let completedAt = list.completedAt,
                  !list.items.isEmpty,
                  list.progress >= 1.0,
                  Date().timeIntervalSince(completedAt) >= threshold,
                  !dismissedNudgeIDs.contains(list.id.uuidString)
            else { return false }
            return true
        }
    }

    /// Permanent lists that are 100% checked — offer a fresh-cycle restart.
    private var permanentCompletionLists: [ClearList] {
        lists.filter { list in
            guard list.isPermanent,
                  !list.items.isEmpty,
                  list.progress >= 1.0,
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
    #endif

    /// Written by ContentView when a widget or deep link targets a specific list.
    @AppStorage("clearlist.openListID") private var openListID: String = ""

    // MARK: Body

    var body: some View {
        NavigationStack {
            ZStack(alignment: .bottomTrailing) {
                VStack(spacing: 0) {
                    #if canImport(UIKit)
                    if receiptDetector.showBanner {
                        receiptDetectedBanner
                            .transition(.move(edge: .top).combined(with: .opacity))
                    }
                    #endif

                    if !buyAgainDismissed, let latestReceipt = recentReceiptsLast30Days.first {
                        buyAgainCard(receipt: latestReceipt)
                            .transition(.move(edge: .top).combined(with: .opacity))
                    }

                    if travelEnabled, let trip = pendingTrips.first {
                        tripSuggestionCard(trip: trip)
                            .transition(.move(edge: .top).combined(with: .opacity))
                    }

                    // Auto-archive nudge: one card per completed list, up to 2
                    ForEach(completionNudgeLists.prefix(2)) { list in
                        completionNudgeCard(for: list)
                            .transition(.move(edge: .top).combined(with: .opacity))
                    }

                    // Permanent list cycle-complete nudge
                    ForEach(permanentCompletionLists.prefix(2)) { list in
                        permanentCycleCard(for: list)
                            .transition(.move(edge: .top).combined(with: .opacity))
                    }

                    if lists.isEmpty {
                        EmptyStateView(onCreateList: { showNewListSheet = true })
                            .transition(.opacity)
                    } else {
                        listContent
                    }
                }

                if !lists.isEmpty {
                    FloatingAddButton(action: { showNewListSheet = true })
                        .padding(.trailing, 20)
                        .padding(.bottom, 28)
                        .transition(.scale.combined(with: .opacity))
                }
            }
            .animation(.easeInOut(duration: 0.2), value: lists.isEmpty)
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
                }
                #else
                ToolbarItem(placement: .automatic) {
                    Button { showSettings = true } label: {
                        Image(systemName: "gear")
                    }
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
                    }
                    #else
                    ToolbarItem(placement: .automatic) {
                        Button { showArchive = true } label: {
                            Image(systemName: "archivebox")
                        }
                    }
                    #endif
                }

                // New list button — only when lists exist (FAB covers the empty state)
                if !lists.isEmpty {
                    #if canImport(UIKit)
                    ToolbarItem(placement: .topBarTrailing) {
                        Button { showNewListSheet = true } label: {
                            Image(systemName: "square.and.pencil")
                                .fontWeight(.semibold)
                        }
                    }
                    #else
                    ToolbarItem(placement: .automatic) {
                        Button { showNewListSheet = true } label: {
                            Image(systemName: "square.and.pencil")
                                .fontWeight(.semibold)
                        }
                    }
                    #endif
                }
            }
            .sheet(isPresented: $showNewListSheet) {
                NewListSheet()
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
                ArchivedListsView()
            }
            .searchable(text: $searchText, isPresented: $isSearching, prompt: "Search lists and items")
            .navigationDestination(item: $selectedList) { list in
                ListDetailView(list: list)
            }
            .onChange(of: openListID) {
                guard !openListID.isEmpty else { return }
                let target = openListID
                openListID = ""   // clear before state mutation to avoid re-triggering
                if let list = pinnedLists.first(where: { $0.id.uuidString == target })
                              ?? regularLists.first(where: { $0.id.uuidString == target }) {
                    selectedList = list
                }
            }
            .task {
                guard travelEnabled, travelService.hasCalendarAccess() else { return }
                let trips = await travelService.scanCalendar()
                for trip in trips {
                    // Deduplicate by calendarEventID
                    guard let eventID = trip.calendarEventID else { continue }
                    let existing = pendingTrips.contains { $0.calendarEventID == eventID }
                    if !existing {
                        modelContext.insert(trip)
                    }
                }
            }
            #if canImport(UIKit)
            .task {
                receiptDetector.scanRecentPhotosIfNeeded()
            }
            .sheet(isPresented: $showReceiptScanner) {
                ReceiptScannerView()
            }
            #endif
            // Archive-reason picker — shown when user archives a list
            .confirmationDialog(
                "Archive \"\(listToArchive?.name ?? "")\"?",
                isPresented: $showArchiveReasonDialog,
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
                    if let list = listToRename,
                       !renameText.trimmingCharacters(in: .whitespaces).isEmpty {
                        list.name = renameText.trimmingCharacters(in: .whitespaces)
                        list.markAsUpdated()
                    }
                }
                Button("Cancel", role: .cancel) { }
            }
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
                    showArchiveReasonDialog = true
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
                    .frame(width: 24, height: 24)
            }
            .buttonStyle(.plain)
        }
        .padding(12)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.vertical, 4)
    }

    // MARK: Permanent Cycle Card

    /// Banner for a permanent list that just hit 100% — offers to archive the
    /// current cycle and start a fresh copy with all items reset.
    @ViewBuilder
    private func permanentCycleCard(for list: ClearList) -> some View {
        HStack(spacing: 12) {
            Text("🔁")
                .font(.system(size: 24))

            VStack(alignment: .leading, spacing: 2) {
                Text("\(list.emoji) \(list.name) complete!")
                    .font(.system(size: 15, weight: .semibold))
                    .lineLimit(1)
                Text("Archive this cycle and start fresh?")
                    .font(.system(size: 13))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }

            Spacer()

            // Restart button
            Button {
                withAnimation(.spring(response: 0.4, dampingFraction: 0.75)) {
                    startFreshCycle(list)
                }
            } label: {
                Text("Restart")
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
                    .frame(width: 24, height: 24)
            }
            .buttonStyle(.plain)
        }
        .padding(12)
        .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .padding(.horizontal, 16)
        .padding(.vertical, 4)
    }

    // MARK: Buy Again

    private var recentReceiptsLast30Days: [Receipt] {
        let cutoff = Calendar.current.date(byAdding: .day, value: -30, to: .now) ?? .distantPast
        return recentReceipts.filter { $0.receiptDate >= cutoff }
    }

    private var firstGroceryList: ClearList? {
        lists.first { $0.listType == .grocery } ?? lists.first
    }

    private func buyAgainCard(receipt: Receipt) -> some View {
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

                Button {
                    withAnimation { buyAgainDismissed = true }
                } label: {
                    Image(systemName: "xmark")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(.tertiary)
                        .frame(width: 24, height: 24)
                }
                .buttonStyle(.plain)
            }
            .padding(12)
            .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
            .padding(.horizontal, 16)
            .padding(.vertical, 6)
        }
        .buttonStyle(.plain)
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
        }
        .padding(12)
        .background(Color.systemBackground, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .shadow(color: .black.opacity(0.08), radius: 8, y: 2)
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }
    #endif

    // MARK: List Content

    private var listContent: some View {
        Group {
            // When searching with no results at all, show a no-results state
            let totalMatches = filteredLists.count + itemLevelMatches.count
            if !searchText.isEmpty && totalMatches == 0 {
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
                    // ── Pinned lists matching by name ──────────────────────
                    let shownPinned = searchText.isEmpty ? pinnedLists : filteredPinned
                    if !shownPinned.isEmpty {
                        Section {
                            ForEach(shownPinned) { list in
                                listRow(for: list)
                            }
                        } header: {
                            SectionLabel(title: "Pinned", icon: "pin.fill")
                        }
                        .listSectionSeparator(.hidden)
                    }

                    // ── Regular lists matching by name ─────────────────────
                    let shownRegular = searchText.isEmpty ? regularLists : filteredRegular
                    if !shownRegular.isEmpty {
                        Section {
                            ForEach(shownRegular) { list in
                                listRow(for: list)
                            }
                        } header: {
                            if !shownPinned.isEmpty {
                                SectionLabel(title: "Lists", icon: nil)
                                    .padding(.top, 6)
                            }
                        }
                        .listSectionSeparator(.hidden)
                    }

                    // ── Item-level matches (list doesn't match by name) ────
                    if !searchText.isEmpty && !itemLevelMatches.isEmpty {
                        Section {
                            ForEach(itemLevelMatches, id: \.list.id) { match in
                                itemMatchRow(list: match.list, matchingItems: match.items)
                            }
                        } header: {
                            SectionLabel(title: "Items in Lists", icon: "text.magnifyingglass")
                                .padding(.top, shownPinned.isEmpty && shownRegular.isEmpty ? 0 : 6)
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
                        ForEach(Array(matchingItems.prefix(3)), id: \.id) { item in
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
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
    }

    // MARK: List Row Builder

    @ViewBuilder
    private func listRow(for list: ClearList) -> some View {
        let id = ObjectIdentifier(list)
        let appeared = rowAppeared[id] ?? false
        let allLists = pinnedLists + regularLists
        let index = allLists.firstIndex(where: { ObjectIdentifier($0) == id }) ?? 0
        let staggerDelay = Double(min(index, 6)) * 0.055

        Button {
            selectedList = list
        } label: {
            ListCard(list: list)
                .contentShape(Rectangle())
        }
        .buttonStyle(CardPressStyle())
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
        // ── Swipe left → archive then delete ─────────────────────────
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            if !list.isPermanent {
                Button(role: .destructive) {
                    withAnimation { deleteList(list) }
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
            Button {
                renameText = list.name
                listToRename = list
                showRenameAlert = true
            } label: {
                Label("Rename", systemImage: "pencil")
            }
            Button {
                withAnimation { togglePin(list) }
            } label: {
                Label(list.isPinned ? "Unpin" : "Pin",
                      systemImage: list.isPinned ? "pin.slash.fill" : "pin.fill")
            }
            Button {
                withAnimation { togglePermanent(list) }
            } label: {
                Label(list.isPermanent ? "Remove Permanent" : "Make Permanent",
                      systemImage: list.isPermanent ? "lock.open.fill" : "lock.fill")
            }
            if !list.isPermanent {
                Divider()
                Button {
                    withAnimation { archiveList(list) }
                } label: {
                    Label("Archive", systemImage: "archivebox")
                }
                Button(role: .destructive) {
                    withAnimation { deleteList(list) }
                } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
        }
    }

    // MARK: Actions

    private func deleteList(_ list: ClearList) {
        guard !list.isPermanent else { return }
        modelContext.delete(list)
    }

    private func archiveList(_ list: ClearList) {
        guard !list.isPermanent else { return }
        listToArchive = list
        showArchiveReasonDialog = true
    }

    private func performArchive(_ list: ClearList, reason: String?) {
        list.isArchived = true
        list.archiveReason = reason
        list.markAsUpdated()
        listToArchive = nil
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

    /// Archives the completed cycle and creates a fresh copy with all items unchecked.
    private func startFreshCycle(_ list: ClearList) {
        // Snapshot items while they still exist (before the 5-min deletion timer fires)
        struct ItemSnap {
            let name: String, emoji: String, quantity: Double, unit: String
            let category: AisleCategory, sortOrder: Int, estimatedPrice: Double?
            let notes: String?, isRecurring: Bool, recurringInterval: RecurringInterval?
        }
        let snapshots = list.items.map { item in
            ItemSnap(
                name: item.name, emoji: item.emoji,
                quantity: item.quantity, unit: item.unit,
                category: item.category, sortOrder: item.sortOrder,
                estimatedPrice: item.estimatedPrice,
                notes: item.notes, isRecurring: item.isRecurring,
                recurringInterval: item.recurringInterval
            )
        }

        // Archive this cycle (preserves history + analytics)
        list.isArchived = true
        list.archiveReason = "Cycle completed"
        list.markAsUpdated()

        // Create the next cycle — same identity, all items unchecked
        let newList = ClearList(
            name: list.name,
            emoji: list.emoji,
            listType: list.listType,
            accentColorHex: list.accentColorHex,
            isPinned: list.isPinned,
            isPermanent: true
        )
        newList.budget = list.budget
        modelContext.insert(newList)

        for snap in snapshots {
            let item = ListItem(
                name: snap.name,
                emoji: snap.emoji,
                quantity: snap.quantity,
                unit: snap.unit,
                category: snap.category,
                notes: snap.notes,
                estimatedPrice: snap.estimatedPrice,
                isRecurring: snap.isRecurring,
                recurringInterval: snap.recurringInterval,
                sortOrder: snap.sortOrder
            )
            item.list = newList
            modelContext.insert(item)
        }

        _ = dismissedNudgeIDs.insert(list.id.uuidString)

        #if canImport(UIKit) && !os(watchOS)
        HapticFeedback.notification(.success)
        #endif

        selectedList = newList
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
                    .padding(.horizontal, 28)
                    .padding(.vertical, 15)
                    .background(Color.accentColor, in: Capsule())
                    .foregroundStyle(.white)
            }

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
                .background(Color.accentColor)
                .clipShape(Circle())
                .shadow(color: Color.accentColor.opacity(0.45), radius: 14, x: 0, y: 5)
        }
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
