//
//  ListDetailView.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData
import Combine
#if canImport(UIKit)
import Speech
#endif

// MARK: - Sort Order

enum ItemSortOrder: String, CaseIterable, Identifiable {
    case category  = "Category"
    case name      = "Name"
    case added     = "Date Added"
    var id: String { rawValue }
}

// MARK: - List Detail View

struct ListDetailView: View {
    let list: ClearList

    @Environment(\.modelContext) private var modelContext
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dismiss) private var dismiss
    @State private var subscribedListID: UUID?

    // ── Add bar ───────────────────────────────────────────────────────
    @State private var newItemText        = ""
    @State private var liveEmoji          = "📝"
    @State private var suggestions: [EmojiSuggestion] = []
    @FocusState private var addBarFocused: Bool

    // ── UI state ──────────────────────────────────────────────────────
    @State private var isCollectedExpanded = false
    @State private var sortOrder: ItemSortOrder = .category
    @State private var detailItem: ListItem?
    @State private var editMode: EditMode = .inactive

    // ── Undo delete ───────────────────────────────────────────────────
    @State private var pendingDelete: ListItem?
    @State private var showUndoToast      = false
    @State private var undoTask: Task<Void, Never>?

    // ── Empty state ───────────────────────────────────────────────────
    @State private var emojiBobbing = false

    // ── Quick add chips ───────────────────────────────────────────────
    @State private var tappedChips: Set<String>  = []   // currently showing checkmark
    @State private var usedChipNames: Set<String> = []  // permanently removed this session

    // ── Shopping mode ─────────────────────────────────────────────────
    @State private var showShoppingMode = false
    @State private var showCombineSheet = false
    @State private var combinedSession: CombinedShoppingSession?

    // ── Split / Do Together ─────────────────────────────────────────
    @State private var showSplitSetup = false
    @State private var showMyItemsOnly = true
    @State private var otherAssigneeExpanded: Set<String> = []
    @State private var showEndSplitAlert = false
    @Query(sort: \HouseholdMember.createdAt) private var householdMembers: [HouseholdMember]

    // ── Cooperative sharing (Supabase) ────────────────────────────────
    @ObservedObject private var syncEngine = SharedListSyncEngine.shared
    @State private var showShareListSheet = false
    @State private var showActivityFeed = false

    /// Members of this shared list mapped into the avatar UI model.
    private var shareParticipants: [Collaborator] {
        let myId = (SupabaseManager.shared.currentUserId ?? "").lowercased()
        return (syncEngine.membersByList[list.id] ?? []).map { member in
            Collaborator(
                id:            member.userId,
                name:          member.displayName ?? "Member",
                isCurrentUser: member.userId.lowercased() == myId
            )
        }
    }

    /// True when the current user can only view this shared list.
    private var isReadOnlyShare: Bool {
        !ListViewSafety.isAvailable(list, in: modelContext) || list.isSharedViewer
    }

    // ── Purchase history ──────────────────────────────────────────────
    @State private var suggestionTask: Task<Void, Never>?
    @State private var quantitySuggestion: (quantity: Double, unit: String)? = nil
    @State private var dynamicChips: [QuickAddChip] = []
    @State private var showQuickAddMore = false

    // ── Receipt variant suggestions ───────────────────────────────────
    /// Distinct full receipt names for the current add-bar text, fetched from
    /// ReceiptItem history (e.g. "lamb" → ["300g Lamb Leg Steaks", "Lamb Mince 500g"])
    @State private var receiptVariants: [String] = []
    @State private var variantTask: Task<Void, Never>?

    // ── Frequently bought together ────────────────────────────────────
    /// Items that co-occur with the most recently added item across receipts.
    /// Cleared when the user starts typing a new item name.
    @State private var fbtSuggestions: [AnalyticsService.FrequentlyBoughtItem] = []
    /// The name of the item that triggered the current FBT suggestions.
    @State private var fbtSourceName: String = ""

    // ── Voice input ───────────────────────────────────────────────────
    #if canImport(UIKit)
    @StateObject private var voiceService = VoiceInputService()
    #endif
    @State private var showVoiceConfirmation = false
    @State private var voiceAddedCount       = 0
    @State private var showMicPermissionAlert = false

    // ── Bulk add ──────────────────────────────────────────────────────
    @State private var showBulkSheet = false
    @State private var bulkItems: [BulkItem] = []

    // ── OCR scanning ──────────────────────────────────────────────────
    @State private var showScanSheet = false

    // ── Barcode scanning ─────────────────────────────────────────────
    @State private var showBarcodeScanner = false

    // ── Receipt scanning ─────────────────────────────────────────────
    @State private var showReceiptScanner = false

    // ── Recipe import ───────────────────────────────────────────────
    @State private var showRecipeImport = false

    // ── Aisle memory ────────────────────────────────────────────────────
    @State private var learnedLayout: LearnedStoreLayout?

    // ── Shake suggest ─────────────────────────────────────────────────
    @State private var showShakeSuggest        = false
    @State private var shakeSuggestions: [ShakeSuggestion] = []
    @State private var shakeIsPersonalized     = false
    @AppStorage("clearlist.shakeLastTrigger")  private var shakeLastTrigger: Double = 0
    @AppStorage("clearlist.shakeDismissNoAdd") private var shakeDismissNoAdd: Int   = 0
    @AppStorage("clearlist.shakeEnabled")      private var shakeEnabled: Bool        = true
    @AppStorage("clearlist.smartSuggestions")  private var smartSuggestions: Bool    = true

    // ── Budget editing ────────────────────────────────────────────────
    @State private var showBudgetEdit = false
    @State private var budgetEditText = ""

    // ── Collected + templates ─────────────────────────────────────────
    @State private var showClearCollectedConfirm = false
    @State private var templateToast: String?

    // ── Tip label ─────────────────────────────────────────────────────
    @AppStorage("clearlist.tipShownCount") private var tipShownCount = 0

    private var accentColor: Color { Color(hex: list.accentColorHex) }

    // MARK: Derived data

    private var uncheckedSections: [(category: AisleCategory, items: [ListItem])] {
        let unchecked = list.items.filter { !$0.isChecked }
        let grouped   = Dictionary(grouping: unchecked) { $0.category }

        // 3-tier aisle ordering: Manual > Learned > Default
        let baseOrder: [AisleCategory]
        if let layout = list.storeLayout, !layout.aisleOrder.isEmpty {
            baseOrder = layout.aisleOrder
        } else if let learned = learnedLayout,
                  learned.confidence >= AisleMemoryService.confidenceThreshold,
                  !learned.aisleOrder.isEmpty {
            baseOrder = learned.aisleOrder
        } else {
            baseOrder = AisleCategory.defaultOrder
        }

        let ordered = baseOrder.filter { grouped[$0] != nil }
        let extra   = grouped.keys.filter { !baseOrder.contains($0) }.sorted { $0.rawValue < $1.rawValue }
        return (ordered + extra).compactMap { cat in
            guard let items = grouped[cat] else { return nil }
            let sorted: [ListItem] = {
                switch sortOrder {
                case .category: return items.sorted { $0.sortOrder < $1.sortOrder }
                case .name:     return items.sorted { $0.name.lowercased() < $1.name.lowercased() }
                case .added:    return items.sorted { $0.createdAt < $1.createdAt }
                }
            }()
            return (cat, sorted)
        }
    }

    private var checkedItems: [ListItem] {
        list.items
            .filter(\.isChecked)
            .sorted { ($0.checkedAt ?? .distantPast) > ($1.checkedAt ?? .distantPast) }
    }

    // MARK: Split mode helpers

    private var currentUserName: String? {
        householdMembers.first(where: \.isCurrentUser)?.name
    }

    private var myUncheckedSections: [(category: AisleCategory, items: [ListItem])] {
        guard let name = currentUserName else { return [] }
        return groupByCategory(list.uncheckedItems(for: name))
    }

    private var myCheckedItems: [ListItem] {
        guard let name = currentUserName else { return [] }
        return list.checkedItems(for: name)
            .sorted { ($0.checkedAt ?? .distantPast) > ($1.checkedAt ?? .distantPast) }
    }

    private var otherAssignees: [String] {
        guard let name = currentUserName else { return list.assigneeNames }
        return list.assigneeNames.filter { $0 != name }
    }

    private var unassignedUncheckedItems: [ListItem] {
        list.unassignedItems.filter { !$0.isChecked }
    }

    private func groupByCategory(_ items: [ListItem]) -> [(category: AisleCategory, items: [ListItem])] {
        let grouped = Dictionary(grouping: items) { $0.category }
        let baseOrder: [AisleCategory]
        if let layout = list.storeLayout, !layout.aisleOrder.isEmpty {
            baseOrder = layout.aisleOrder
        } else if let learned = learnedLayout,
                  learned.confidence >= AisleMemoryService.confidenceThreshold,
                  !learned.aisleOrder.isEmpty {
            baseOrder = learned.aisleOrder
        } else {
            baseOrder = AisleCategory.defaultOrder
        }
        let ordered = baseOrder.filter { grouped[$0] != nil }
        let extra = grouped.keys.filter { !baseOrder.contains($0) }.sorted { $0.rawValue < $1.rawValue }
        return (ordered + extra).compactMap { cat in
            guard let catItems = grouped[cat] else { return nil }
            let sorted: [ListItem] = {
                switch sortOrder {
                case .category: return catItems.sorted { $0.sortOrder < $1.sortOrder }
                case .name:     return catItems.sorted { $0.name.lowercased() < $1.name.lowercased() }
                case .added:    return catItems.sorted { $0.createdAt < $1.createdAt }
                }
            }()
            return (cat, sorted)
        }
    }

    private func memberColor(for name: String) -> String? {
        householdMembers.first { $0.name == name }?.colorHex
    }

    private var nextSortOrder: Int {
        (list.items.map(\.sortOrder).max() ?? -1) + 1
    }

    /// Up to 8 chips from the frequency-sorted pool, excluding items already
    /// on the list or tapped this session. Recomputes live as items are added
    /// from any source (chips, text bar, voice, bulk, scan).
    private var visibleChips: [QuickAddChip] {
        let onList = Set(list.items.map { $0.name.lowercased() })
        return Array(
            dynamicChips
                .filter {
                    let norm = $0.name.lowercased()
                    return !onList.contains(norm) && !usedChipNames.contains(norm)
                }
                .prefix(8)
        )
    }

    // MARK: Body

    var body: some View {
        Group {
            if ListViewSafety.isAvailable(list, in: modelContext) {
                detailContent
            } else {
                Color.clear.onAppear { dismiss() }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
            if !ListViewSafety.isAvailable(list, in: modelContext) { dismiss() }
            if let item = detailItem, !ListViewSafety.isAvailable(item, in: modelContext) { detailItem = nil }
            if let item = pendingDelete, !ListViewSafety.isAvailable(item, in: modelContext) {
                clearPendingDeleteState()
            }
        }
    }

    private var detailContent: some View {
        VStack(spacing: 0) {
            AIHintBanner(
                message: "Add items with Siri — try \"Add milk to my grocery list in Clearlist\"",
                dismissKey: "clearlist.ai.hint.listdetail.dismissed"
            )

            if list.isTemplate {
                templateBanner
            }

            // Budget banner — tappable, inline edit via alert
            if list.budget != nil || list.estimatedTotal != nil {
                budgetBanner
                    .transition(.move(edge: .top).combined(with: .opacity))
            }

            Group {
                if list.items.isEmpty {
                    emptyState
                } else {
                    listContent
                }
            }
        }
        .navigationTitle("\(list.emoji) \(list.name)")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar { toolbarContent }
        .safeAreaInset(edge: .bottom, spacing: 0) { bottomBar }
        .alert("Set Budget", isPresented: $showBudgetEdit) {
            TextField("Budget (e.g. 80.00)", text: $budgetEditText)
                #if canImport(UIKit)
                .keyboardType(.decimalPad)
                #endif
            Button("Save") {
                let val = CurrencyFormat.parseInput(budgetEditText)
                list.budget = (val ?? 0) > 0 ? val : nil
                list.markAsUpdated()
            }
            if list.budget != nil {
                Button("Remove Budget", role: .destructive) {
                    list.budget = nil
                    list.markAsUpdated()
                }
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Enter a spending target for this list. The progress bar on the card will track estimated spend vs. budget.")
        }
        .sheet(item: $detailItem) { item in
            if ListViewSafety.isAvailable(item, in: modelContext) {
                ItemDetailSheet(item: item, accentColor: accentColor)
            }
        }
        .sheet(isPresented: $showQuickAddMore) {
            QuickAddMoreSheet(
                listType: list.listType,
                accentColor: accentColor,
                onAdd: { quickAddFromBank($0) }
            )
        }
        .fullScreenCover(isPresented: $showShoppingMode) {
            ShoppingModeView(list: list)
        }
        .sheet(isPresented: $showCombineSheet) {
            CombineShoppingSheet(
                primaryList: list,
                onStartSolo: { showShoppingMode = true },
                onStartCombined: { session in
                    combinedSession = session
                }
            )
        }
        .fullScreenCover(item: $combinedSession) { session in
            CombinedShoppingModeView(session: session)
        }
        .sheet(isPresented: $showSplitSetup) {
            SplitListSetupSheet(list: list)
        }
        .alert("End Split?", isPresented: $showEndSplitAlert) {
            Button("End Split", role: .destructive) {
                SplitListService.clearAssignments(for: list)
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("This will remove all assignments and return the list to normal.")
        }
        .sheet(isPresented: $showShareListSheet) {
            ShareListSheet(list: list, onLeave: { dismiss() })
        }
        .task {
            guard ListViewSafety.isAvailable(list, in: modelContext) else { return }
            subscribedListID = list.id
            // Open the realtime channel for shared lists (idempotent; also
            // reconciles any changes that happened while this view was closed).
            if list.isSharedRemotely {
                syncEngine.subscribe(to: list)
            }

            // Load learned layout (if no manual layout set)
            if list.storeLayout == nil {
                let storeName = list.name
                learnedLayout = AisleMemoryService.learnedLayout(for: storeName, in: modelContext)
            }

            // Build chip pool from SuggestionBankService (all list types)
            let onList = Set(list.items.map { $0.name.lowercased() })
            let customItems = fetchCustomItems(for: list.listType)
            let frequent: [String] = list.listType == .grocery
                ? PurchaseHistoryService.frequentItems(limit: 20, in: modelContext)
                    .filter { !onList.contains($0) }
                : []
            dynamicChips = SuggestionBankService.chips(
                for: list.listType,
                excluding: onList,
                customItems: customItems,
                frequentNames: frequent,
                limit: 20
            )
        }
        .onDisappear {
            if let id = subscribedListID { syncEngine.unsubscribe(from: id) }
        }
        .safeAreaInset(edge: .top, spacing: 0) {
            if !shareParticipants.isEmpty {
                ParticipantBar(participants: shareParticipants, accentColor: accentColor) {
                    showShareListSheet = true
                }
            }
        }
        .confirmationDialog(
            "Clear \(list.collectedItems.count) collected item\(list.collectedItems.count == 1 ? "" : "s")?",
            isPresented: $showClearCollectedConfirm,
            titleVisibility: .visible
        ) {
            Button("Clear Collected", role: .destructive) { clearCollected() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text(list.isSharedRemotely
                 ? "They're removed for everyone on this list. Items still to get stay put."
                 : "They're removed from this list. Items still to get stay put.")
        }
        .sheet(isPresented: $showActivityFeed) {
            ActivityFeedSheet(
                entries: syncEngine.activityByList[list.id] ?? [],
                accentColor: accentColor
            )
        }
        .onChange(of: newItemText) {
            let trimmed = newItemText.trimmingCharacters(in: .whitespaces)
            if trimmed.isEmpty {
                suggestionTask?.cancel()
                variantTask?.cancel()
                suggestions        = []
                liveEmoji          = "📝"
                quantitySuggestion = nil
                receiptVariants    = []
                return
            }
            // Clear FBT strip as soon as the user starts typing a new item
            if !fbtSuggestions.isEmpty { fbtSuggestions = [] }
            // Bulk paste detection: 2+ lines or 3+ comma segments (skip while mic is live)
            let lineCount = trimmed.components(separatedBy: .newlines)
                .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }.count
            let csvCount  = trimmed.components(separatedBy: ",")
                .map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }.count
            #if canImport(UIKit)
            let micActive = voiceService.isRecording
            #else
            let micActive = false
            #endif
            if !micActive && (lineCount >= 2 || csvCount >= 3) {
                let segments = (lineCount >= 2
                    ? trimmed.components(separatedBy: .newlines)
                    : trimmed.components(separatedBy: ","))
                    .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                    .filter { !$0.isEmpty }
                bulkItems   = segments.map { BulkItem(name: $0) }
                newItemText = ""
                showBulkSheet = true
                return
            }
            // Emoji suggestions are fast (in-memory) — update immediately
            suggestions = EmojiMatchingService.suggestions(for: trimmed)
            liveEmoji   = suggestions.first?.emoji ?? CustomEmojiService.bestEmoji(for: trimmed, in: modelContext)
            // Debounce DB queries (300ms)
            suggestionTask?.cancel()
            variantTask?.cancel()
            suggestionTask = Task {
                try? await Task.sleep(for: .milliseconds(300))
                guard !Task.isCancelled else { return }
                quantitySuggestion = PurchaseHistoryService.resolvedDefaults(for: trimmed, in: modelContext)
            }
            // Variant lookup — only for grocery lists with 3+ chars typed
            if list.listType == .grocery && trimmed.count >= 3 {
                variantTask = Task {
                    try? await Task.sleep(for: .milliseconds(400))
                    guard !Task.isCancelled else { return }
                    receiptVariants = fetchReceiptVariants(for: trimmed)
                }
            } else {
                receiptVariants = []
            }
        }
        .onAppear {
            if tipShownCount <= 5 { tipShownCount += 1 }
        }
        .onChange(of: sortOrder) {
            if sortOrder != .category { editMode = .inactive }
        }
        #if canImport(UIKit)
        .onChange(of: voiceService.transcript) {
            if voiceService.isRecording {
                newItemText = voiceService.transcript
            }
        }
        .onChange(of: voiceService.isRecording) {
            if voiceService.isRecording { tipShownCount = 6 }
            // Auto-process when recognition completes without user tapping mic
            if !voiceService.isRecording && !voiceService.transcript.isEmpty {
                let finalTranscript = voiceService.transcript
                voiceService.transcript = ""
                processVoiceTranscript(finalTranscript)
            }
        }
        #endif
        .sheet(isPresented: $showBulkSheet) {
            BulkAddSheet(items: $bulkItems, accentColor: accentColor) { names in
                processBulkAdd(names: names)
            }
        }
        #if canImport(UIKit)
        .sheet(isPresented: $showScanSheet) {
            OCRScanSheet(accentColor: accentColor) { names in
                processBulkAdd(names: names)
            }
        }
        .fullScreenCover(isPresented: $showBarcodeScanner) {
            BarcodeScannerSheet { result in
                addItem(
                    name:     result.name,
                    emoji:    result.emoji,
                    category: result.category
                )
            }
        }
        #if canImport(UIKit)
        .sheet(isPresented: $showReceiptScanner) {
            ReceiptScannerView()
        }
        #endif
        .sheet(isPresented: $showRecipeImport) {
            RecipeImportSheet(list: list)
        }
        .sheet(isPresented: $showShakeSuggest, onDismiss: {
            let added = shakeSuggestions.filter(\.isAdded).count
            if added == 0 {
                shakeDismissNoAdd += 1
            } else {
                shakeDismissNoAdd = 0
            }
            shakeSuggestions = []
        }) {
            ShakeSuggestSheet(
                accentColor: accentColor,
                items: $shakeSuggestions,
                isPersonalized: shakeIsPersonalized,
                onAdd: { suggestion in
                    addItem(name: suggestion.name, emoji: suggestion.emoji, category: suggestion.category)
                },
                onDismiss: { showShakeSuggest = false }
            )
            .presentationDetents([.medium])
            .presentationDragIndicator(.hidden)
        }
        .onShake { handleShake() }
        #endif
        .alert("Microphone Access Required", isPresented: $showMicPermissionAlert) {
            #if canImport(UIKit)
            Button("Open Settings") {
                if let url = URL(string: UIApplication.openSettingsURLString) {
                    UIApplication.shared.open(url)
                }
            }
            #endif
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("To use voice input, allow microphone access in Settings > Privacy > Microphone.")
        }
        .onDisappear { commitPendingDelete() }
        .onChange(of: scenePhase) { _, phase in
            // The app may be killed in the background before the undo window ends.
            if phase != .active { commitPendingDelete() }
        }
    }

    // MARK: Budget Banner

    private var budgetBanner: some View {
        Button {
            budgetEditText = list.budget.map { String(format: "%.2f", $0) } ?? ""
            showBudgetEdit = true
        } label: {
            HStack(spacing: 10) {
                // Left: icon + label
                HStack(spacing: 5) {
                    Image(systemName: list.budget != nil ? CurrencyFormat.symbolName + ".fill" : CurrencyFormat.symbolName)
                        .font(.system(size: 13))
                        .foregroundStyle(list.budget != nil
                            ? Color(hex: list.budgetStatusColor)
                            : accentColor.opacity(0.7))

                    if let spent = list.estimatedTotal {
                        Text("\((spent).asCurrency)")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(.primary)
                    }

                    if let budget = list.budget {
                        Text("of \((budget).asCurrency) budget")
                            .font(.system(size: 13))
                            .foregroundStyle(.secondary)
                    } else {
                        Text("Tap to set a budget")
                            .font(.system(size: 13))
                            .foregroundStyle(.secondary)
                    }
                }

                Spacer()

                // Right: progress fraction or "over budget" badge
                if let ratio = list.budgetUsageRatio {
                    let barColor = Color(hex: list.budgetStatusColor)
                    if ratio >= 1.0 {
                        Text("Over budget")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 7)
                            .padding(.vertical, 3)
                            .background(barColor, in: Capsule())
                    } else {
                        ZStack(alignment: .leading) {
                            Capsule().fill(barColor.opacity(0.15)).frame(width: 60, height: 5)
                            Capsule().fill(barColor).frame(width: 60 * min(ratio, 1.0), height: 5)
                        }
                    }
                } else {
                    Image(systemName: "chevron.right")
                        .font(.system(size: 11))
                        .foregroundStyle(.tertiary)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 9)
            .background(
                list.budget != nil
                    ? Color(hex: list.budgetStatusColor).opacity(0.05)
                    : Color.secondarySystemBackground.opacity(0.6)
            )
        }
        .buttonStyle(.plain)
    }

    // MARK: Template Banner

    private var templateBanner: some View {
        HStack(spacing: 10) {
            Image(systemName: "square.on.square")
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(accentColor)
            VStack(alignment: .leading, spacing: 1) {
                Text("Template")
                    .font(.system(size: 14, weight: .semibold))
                Text("Edit it here. Starting a list copies these items.")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
            }
            Spacer(minLength: 8)
            Button("Start List") {
                let started = ListTemplates.startList(from: list, in: modelContext)
                showTemplateToast("Started \(started.name) from this template")
            }
            .font(.system(size: 13, weight: .semibold))
            .buttonStyle(.borderedProminent)
            .tint(accentColor)
            .disabled(list.items.isEmpty)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(accentColor.opacity(0.08))
    }

    // MARK: Empty State

    private var emptyState: some View {
        VStack(spacing: 20) {
            Spacer()
            Text(list.emoji)
                .font(.system(size: 72))
                .offset(y: emojiBobbing ? -8 : 0)
                .animation(
                    .easeInOut(duration: 1.1).repeatForever(autoreverses: true),
                    value: emojiBobbing
                )
                .onAppear { emojiBobbing = true }
            Text("Your list is empty")
                .font(.system(size: 22, weight: .bold))
            Text("Tap below to start adding items")
                .font(.system(size: 15))
                .foregroundStyle(.secondary)
            Image(systemName: "arrow.down")
                .font(.system(size: 22, weight: .medium))
                .foregroundStyle(accentColor)
            Spacer()
            Spacer()
        }
        .multilineTextAlignment(.center)
    }

    // MARK: List Content

    private var listContent: some View {
        List {
            if list.isSplit && showMyItemsOnly {
                splitMyItemsContent
            } else {
                normalListContent
            }

            // Breathing room above the add bar
            Color.clear
                .frame(height: 8)
                .listRowBackground(Color.clear)
                .listRowSeparator(.hidden)
        }
        .listStyle(.plain)
        .scrollIndicators(.hidden)
        .environment(\.editMode, $editMode)
        .animation(.spring(response: 0.4, dampingFraction: 0.7), value: list.items.count)
        .animation(.easeInOut(duration: 0.25), value: isCollectedExpanded)
    }

    // MARK: Normal List Content

    @ViewBuilder
    private var normalListContent: some View {
        // ── Active sections, grouped by aisle ────────────────────
        ForEach(uncheckedSections, id: \.category) { group in
            let renderedIDs = group.items.map(\.id)
            Section {
                ForEach(group.items) { item in
                    itemRow(item)
                }
                .onMove { source, destination in
                    moveItems(in: group.category, renderedIDs: renderedIDs, from: source, to: destination)
                }
            } header: {
                CategorySectionHeader(category: group.category)
            }
            .listSectionSeparator(.hidden)
        }

        // ── Collected section ─────────────────────────────────────
        if !checkedItems.isEmpty {
            Section {
                if isCollectedExpanded {
                    ForEach(checkedItems) { item in
                        itemRow(item)
                    }
                }
            } header: {
                CollectedSectionHeader(
                    count: checkedItems.count,
                    isExpanded: $isCollectedExpanded,
                    onClear: isReadOnlyShare ? nil : { showClearCollectedConfirm = true }
                )
            }
            .listSectionSeparator(.hidden)
        }
    }

    // MARK: Split "My Items" Content

    @ViewBuilder
    private var splitMyItemsContent: some View {
        // ── My unchecked items, grouped by category ────────────
        ForEach(myUncheckedSections, id: \.category) { group in
            Section {
                ForEach(group.items) { item in
                    itemRow(item)
                }
            } header: {
                CategorySectionHeader(category: group.category)
            }
            .listSectionSeparator(.hidden)
        }

        // ── Unassigned items ───────────────────────────────────
        if !unassignedUncheckedItems.isEmpty {
            Section {
                ForEach(unassignedUncheckedItems) { item in
                    itemRow(item)
                }
            } header: {
                UnassignedSectionHeader(count: unassignedUncheckedItems.count)
            }
            .listSectionSeparator(.hidden)
        }

        // ── Other assignees (collapsible, greyed out) ──────────
        ForEach(otherAssignees, id: \.self) { assignee in
            let assigneeUnchecked = list.uncheckedItems(for: assignee)
            let assigneeChecked = list.checkedItems(for: assignee)
            let total = assigneeUnchecked.count + assigneeChecked.count
            let isExpanded = otherAssigneeExpanded.contains(assignee)

            if total > 0 {
                Section {
                    if isExpanded {
                        ForEach(assigneeUnchecked) { item in
                            itemRow(item)
                                .opacity(0.5)
                                .allowsHitTesting(false)
                        }
                        ForEach(assigneeChecked) { item in
                            itemRow(item)
                                .opacity(0.35)
                                .allowsHitTesting(false)
                        }
                    }
                } header: {
                    AssigneeSectionHeader(
                        name: assignee,
                        emoji: householdMembers.first { $0.name == assignee }?.emoji ?? "👤",
                        colorHex: memberColor(for: assignee) ?? "#8E8E93",
                        checked: assigneeChecked.count,
                        total: total,
                        isExpanded: Binding(
                            get: { otherAssigneeExpanded.contains(assignee) },
                            set: { newValue in
                                if newValue {
                                    otherAssigneeExpanded.insert(assignee)
                                } else {
                                    _ = otherAssigneeExpanded.remove(assignee)
                                }
                            }
                        )
                    )
                }
                .listSectionSeparator(.hidden)
            }
        }

        // ── My collected items ─────────────────────────────────
        if !myCheckedItems.isEmpty {
            Section {
                if isCollectedExpanded {
                    ForEach(myCheckedItems) { item in
                        itemRow(item)
                    }
                }
            } header: {
                CollectedSectionHeader(
                    count: myCheckedItems.count,
                    isExpanded: $isCollectedExpanded,
                    onClear: isReadOnlyShare ? nil : { showClearCollectedConfirm = true }
                )
            }
            .listSectionSeparator(.hidden)
        }
    }

    // MARK: Item Row Builder

    @ViewBuilder
    private func itemRow(_ item: ListItem) -> some View {
        Button {
            detailItem = item
        } label: {
            ItemRow(
                item: item,
                accentColor: accentColor,
                isNewFromCollaborator: syncEngine.recentlyChangedItemIDs.contains(item.id),
                assigneeColorHex: list.isSplit ? item.assignedTo.flatMap { memberColor(for: $0) } : nil
            ) {
                toggleCheck(item)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .listRowBackground(Color.clear)
        .listRowSeparator(.hidden)
        .listRowInsets(EdgeInsets(top: 4, leading: 16, bottom: 4, trailing: 16))
        // Swipe right → check / uncheck (green, medium haptic)
        .swipeActions(edge: .leading, allowsFullSwipe: true) {
            if !isReadOnlyShare {
                Button { toggleCheck(item) } label: {
                    Label(item.isChecked ? "Restore" : "Collect",
                          systemImage: item.isChecked ? "arrow.uturn.backward" : "checkmark.circle.fill")
                }
                .tint(item.isChecked ? .blue : .green)
            }
        }
        // Swipe left → delete with undo (full swipe enabled)
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            if !isReadOnlyShare {
                Button(role: .destructive) {
                    deleteWithUndo(item)
                } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
        }
        .contextMenu {
            Button { detailItem = item } label: {
                Label("View Details", systemImage: "info.circle")
            }
            if !isReadOnlyShare {
                Button {
                    toggleCheck(item)
                } label: {
                    Label(item.isChecked ? "Mark Uncollected" : "Mark Collected",
                          systemImage: item.isChecked ? "circle" : "checkmark.circle")
                }
                Divider()
                Button(role: .destructive) { deleteWithUndo(item) } label: {
                    Label("Delete", systemImage: "trash")
                }
            }
        }
    }

    // MARK: Toolbar

    @ToolbarContentBuilder
    private var toolbarContent: some ToolbarContent {
        #if canImport(UIKit)
        let placement = ToolbarItemPlacement.topBarTrailing
        #else
        let placement = ToolbarItemPlacement.automatic
        #endif
        ToolbarItem(placement: placement) {
            HStack(spacing: 4) {
                // Collaborator avatars (visible when list is shared)
                if !shareParticipants.isEmpty {
                    CollaboratorAvatarsView(participants: shareParticipants, avatarSize: 24)
                }

                if list.isSplit {
                    Button {
                        withAnimation { showMyItemsOnly.toggle() }
                    } label: {
                        Image(systemName: showMyItemsOnly ? "person.fill" : "person.2.fill")
                    }
                    .accessibilityLabel(showMyItemsOnly ? "Show everyone's items" : "Show only my items")
                }

                if editMode == .active {
                    Button("Done") {
                        withAnimation { editMode = .inactive }
                    }
                    .fontWeight(.semibold)
                } else {
                    if !list.isTemplate {
                        Button {
                            showShareListSheet = true
                        } label: {
                            Image(systemName: list.isSharedRemotely ? "person.2.fill" : "square.and.arrow.up")
                        }
                        .accessibilityLabel(list.isSharedRemotely ? "Manage shared list" : "Share list")
                    }

                    moreMenu
                }
            }
        }
    }

    private var moreMenu: some View {
        Menu {
            if !list.collectedItems.isEmpty && !isReadOnlyShare {
                Button(role: .destructive) {
                    showClearCollectedConfirm = true
                } label: {
                    Label("Clear Collected (\(list.collectedItems.count))", systemImage: "checkmark.circle.badge.xmark")
                }
            }

            Section {
                Picker(selection: $sortOrder) {
                    ForEach(ItemSortOrder.allCases) { order in
                        Text(order.rawValue).tag(order)
                    }
                } label: {
                    Label("Sort By", systemImage: "arrow.up.arrow.down")
                }
                .pickerStyle(.menu)

                if sortOrder == .category && !isReadOnlyShare {
                    Button {
                        withAnimation { editMode = .active }
                    } label: {
                        Label("Reorder Items", systemImage: "arrow.up.arrow.down.circle")
                    }
                }
            }

            if !isReadOnlyShare {
                Section {
                    Button { showRecipeImport = true } label: {
                        Label("Import Recipe", systemImage: "fork.knife")
                    }
                    if list.listType == .grocery {
                        Button { showReceiptScanner = true } label: {
                            Label("Scan Receipt", systemImage: "doc.text.viewfinder")
                        }
                    }
                    Button {
                        budgetEditText = list.budget.map { String(format: "%.2f", $0) } ?? ""
                        showBudgetEdit = true
                    } label: {
                        Label(list.budget == nil ? "Set Budget" : "Edit Budget", systemImage: CurrencyFormat.symbolName)
                    }
                }
            }

            if !list.isTemplate && !isReadOnlyShare {
                Section {
                    if list.isSplit {
                        Button { showSplitSetup = true } label: {
                            Label("Re-split List", systemImage: "arrow.triangle.2.circlepath")
                        }
                        Button(role: .destructive) { showEndSplitAlert = true } label: {
                            Label("End Split", systemImage: "xmark.circle")
                        }
                    } else if householdMembers.count >= 2 && list.uncheckedCount > 0 {
                        Button { showSplitSetup = true } label: {
                            Label("Split with Household", systemImage: "person.2.badge.gearshape")
                        }
                    }
                }
            }

            Section {
                if list.isTemplate {
                    Button {
                        let started = ListTemplates.startList(from: list, in: modelContext)
                        showTemplateToast("Started \(started.name) from this template")
                    } label: {
                        Label("Start List from Template", systemImage: "plus.square.on.square")
                    }
                } else if !list.items.isEmpty {
                    Button {
                        ListTemplates.saveAsTemplate(list, in: modelContext)
                        showTemplateToast("Saved \(list.name) as a template")
                    } label: {
                        Label("Save as Template", systemImage: "square.on.square")
                    }
                }
                if list.isSharedRemotely {
                    Button { showActivityFeed = true } label: {
                        Label("Activity", systemImage: "clock.arrow.circlepath")
                    }
                }
            }
        } label: {
            Image(systemName: "ellipsis.circle")
        }
        .accessibilityLabel("More options")
    }

    private func showTemplateToast(_ message: String) {
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        withAnimation { templateToast = message }
        Task {
            try? await Task.sleep(for: .seconds(2.5))
            withAnimation { templateToast = nil }
        }
    }

    private func clearCollected() {
        guard !isReadOnlyShare else { return }
        commitPendingDelete()
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        let list = list
        withAnimation(.spring(response: 0.4, dampingFraction: 0.8)) {
            CollectedItems.clear(from: list, in: modelContext) { item in
                syncEngine.itemWillBeDeleted(item, from: list)
            }
            isCollectedExpanded = false
        }
    }

    // MARK: Bottom Bar (chips + suggestions + undo toast + add bar)

    private var bottomBar: some View {
        VStack(spacing: 0) {
            // Start Shopping button (grocery lists, when there are unchecked items)
            if list.listType == .grocery && !list.isTemplate && !isReadOnlyShare && list.uncheckedCount > 0 {
                Button { showCombineSheet = true } label: {
                    Label("Start Shopping", systemImage: "cart.fill")
                        .font(.system(size: 15, weight: .semibold))
                        .foregroundStyle(accentColor)
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 10)
                }
                .buttonStyle(.plain)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Quick Add chips (all list types, hidden while keyboard is up)
            if !addBarFocused && !isReadOnlyShare {
                QuickAddChipsRow(
                    chips: visibleChips,
                    tappedChips: tappedChips,
                    accentColor: accentColor,
                    onTap: { quickAdd(chip: $0) },
                    onMoreTap: { showQuickAddMore = true }
                )
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Autocomplete suggestions
            if addBarFocused && !suggestions.isEmpty {
                SuggestionStrip(suggestions: suggestions) { suggestion in
                    addItem(name: suggestion.name, emoji: suggestion.emoji,
                            category: suggestion.category)
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Quantity suggestion (shown when typed item has purchase history + setting is on)
            if smartSuggestions, addBarFocused, let qty = quantitySuggestion {
                QuantitySuggestionBar(
                    suggestion: qty,
                    accentColor: accentColor
                ) {
                    // Apply suggestion: re-derive name/emoji/category then add with the suggested quantity
                    let name = newItemText.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !name.isEmpty else { return }
                    let match = EmojiMatchingService.suggestions(for: name, limit: 1).first
                    addItem(
                        name:     name,
                        emoji:    match?.emoji    ?? CustomEmojiService.bestEmoji(for: name, in: modelContext),
                        category: match?.category ?? EmojiMatchingService.bestCategory(for: name),
                        quantity: qty.quantity,
                        unit:     qty.unit
                    )
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Receipt variant suggestions (grocery lists only)
            if addBarFocused && !receiptVariants.isEmpty {
                ReceiptVariantStrip(variants: receiptVariants, accentColor: accentColor) { variant in
                    newItemText = variant
                    addItemFromBar()
                    receiptVariants = []
                }
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Frequently bought together — shown after adding an item, before typing the next
            if !fbtSuggestions.isEmpty && newItemText.isEmpty {
                FrequentlyBoughtStrip(
                    sourceName: fbtSourceName,
                    suggestions: fbtSuggestions,
                    accentColor: accentColor,
                    onSelect: { fbt in
                        addItem(
                            name:     fbt.name,
                            emoji:    fbt.emoji,
                            category: EmojiMatchingService.bestCategory(for: fbt.name)
                        )
                        _ = fbtSuggestions.firstIndex(where: { $0.id == fbt.id }).map {
                            fbtSuggestions.remove(at: $0)
                        }
                    },
                    onDismiss: { fbtSuggestions = [] }
                )
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Voice confirmation banner
            if showVoiceConfirmation {
                HStack(spacing: 8) {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                        .font(.system(size: 15))
                    Text("Added \(voiceAddedCount) item\(voiceAddedCount == 1 ? "" : "s")")
                        .font(.system(size: 14, weight: .medium))
                    Spacer()
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            // Undo toast
            if showUndoToast, let item = pendingDelete {
                UndoToast(itemEmoji: item.emoji, itemName: item.name, onUndo: undoDelete)
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            if let templateToast {
                Label(templateToast, systemImage: "checkmark.circle.fill")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(.primary)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color.secondarySystemBackground, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .padding(.horizontal, 16)
                    .padding(.top, 8)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            Divider()

            // Add bar (hidden for view-only members of a shared list)
            if isReadOnlyShare {
                HStack(spacing: 6) {
                    Image(systemName: "eye")
                        .font(.system(size: 13, weight: .semibold))
                    Text("View only — ask the owner for edit access")
                        .font(.system(size: 13, weight: .medium))
                }
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
            } else {
                AddItemBar(
                    text:         $newItemText,
                    liveEmoji:    liveEmoji,
                    focused:      _addBarFocused,
                    onSubmit:     addItemFromBar,
                    isRecording:  isMicRecording,
                    onMicTap:     { handleMicTap() },
                    onCameraTap:  { showScanSheet = true },
                    onBarcodeTap: { showBarcodeScanner = true }
                )
            }

            // Tip label — shown first 5 times the view is opened
            if tipShownCount <= 5 && !addBarFocused {
                Text("Tip: Tap \(Image(systemName: "mic")) to add multiple items at once")
                    .font(.system(size: 12))
                    .foregroundStyle(.tertiary)
                    .frame(maxWidth: .infinity, alignment: .center)
                    .padding(.horizontal, 16)
                    .padding(.bottom, 6)
                    .transition(.opacity)
            }
        }
        .background(.regularMaterial)
        .animation(.spring(response: 0.38, dampingFraction: 0.78), value: addBarFocused)
        .animation(.easeInOut(duration: 0.18), value: suggestions.isEmpty)
        .animation(.easeInOut(duration: 0.2), value: showUndoToast)
        .animation(.easeInOut(duration: 0.2), value: showVoiceConfirmation)
    }

    // MARK: Receipt Variant Lookup

    /// Queries ReceiptItem records to find distinct receipt product names that
    /// contain the user's typed term (case-insensitive, normalizedName match).
    /// Returns up to 5 unique display names, excluding exact current input.
    private func fetchReceiptVariants(for term: String) -> [String] {
        let lower = term.lowercased().trimmingCharacters(in: .whitespaces)
        guard lower.count >= 3 else { return [] }

        // normalizedName is stored lowercase, so a plain contains runs in the store.
        var fetchDescriptor = FetchDescriptor<ReceiptItem>(
            predicate: #Predicate { $0.normalizedName.contains(lower) }
        )
        fetchDescriptor.fetchLimit = 60
        guard let allItems = try? modelContext.fetch(fetchDescriptor) else { return [] }

        var seen = Set<String>()
        var results: [String] = []
        let currentExact = term.lowercased()

        for item in allItems {
            let norm = item.normalizedName   // already lowercase
            guard norm.contains(lower) else { continue }

            let display = item.name.trimmingCharacters(in: .whitespaces)
            let displayLower = display.lowercased()

            // Skip exact match (user already typed it) and duplicates
            guard displayLower != currentExact, !seen.contains(displayLower) else { continue }
            seen.insert(displayLower)
            results.append(display)
            if results.count == 5 { break }
        }

        return results
    }

    // MARK: Add Item Logic

    /// Returns (quantity, unit) from purchase history.
    /// Unit remembered after 1 purchase; quantity (average) after 3+.
    /// Uses single-fetch resolvedDefaults to avoid redundant DB queries.
    private func resolvedQuantityUnit(for name: String) -> (quantity: Double, unit: String) {
        guard let defaults = PurchaseHistoryService.resolvedDefaults(for: name, in: modelContext) else {
            return (1, "each")
        }
        return defaults
    }

    private func addItemFromBar() {
        let name = newItemText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return }
        let suggestion = EmojiMatchingService.suggestions(for: name, limit: 1).first
        let (qty, unit) = resolvedQuantityUnit(for: name)
        addItem(
            name:     name,
            emoji:    suggestion?.emoji    ?? CustomEmojiService.bestEmoji(for: name, in: modelContext),
            category: suggestion?.category ?? EmojiMatchingService.bestCategory(for: name),
            quantity: qty,
            unit:     unit
        )
    }

    private func addItem(
        name: String,
        emoji: String,
        category: AisleCategory,
        quantity: Double = 1,
        unit: String = "each"
    ) {
        guard !isReadOnlyShare else { return }
        let item = ListItem(
            name: name,
            emoji: emoji,
            quantity: quantity,
            unit: unit,
            category: category,
            assignedTo: list.isSplit ? currentUserName : nil,
            sortOrder: nextSortOrder
        )
        modelContext.insert(item)
        withAnimation(.spring(response: 0.38, dampingFraction: 0.7)) {
            list.items.append(item)
        }
        syncEngine.itemAdded(item, in: list)
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        newItemText        = ""
        liveEmoji          = "📝"
        suggestions        = []
        quantitySuggestion = nil
        // Keep keyboard focused for rapid entry

        // Auto-learn custom items not in the suggestion bank
        autoLearnItem(name: name, emoji: emoji, category: category)

        // Fetch FBT suggestions for grocery lists
        if list.listType == .grocery {
            let normalizedName = ReceiptScannerService.publicNormalizeName(name)
            let alreadyOnList  = Set(list.items.map { ReceiptScannerService.publicNormalizeName($0.name) })
            let suggestions = AnalyticsService.frequentlyBoughtTogether(
                with: normalizedName,
                limit: 5,
                in: modelContext
            ).filter { !alreadyOnList.contains($0.normalizedName) }
            if !suggestions.isEmpty {
                fbtSourceName  = name
                fbtSuggestions = suggestions
            }
        }
    }

    /// Adds items from the SuggestionBank "More" sheet.
    private func quickAddFromBank(_ bankItem: SuggestionBankItem) {
        guard !isReadOnlyShare else { return }
        if let existing = list.items.first(where: {
            $0.name.lowercased() == bankItem.name.lowercased()
        }) {
            withAnimation { existing.quantity += 1 }
            syncEngine.pushItem(existing, listID: list.id)
        } else {
            let (qty, unit) = resolvedQuantityUnit(for: bankItem.name)
            let item = ListItem(
                name: bankItem.name,
                emoji: bankItem.emoji,
                quantity: qty,
                unit: unit,
                category: bankItem.category,
                assignedTo: list.isSplit ? currentUserName : nil,
                sortOrder: nextSortOrder
            )
            modelContext.insert(item)
            withAnimation { list.items.append(item) }
            syncEngine.itemAdded(item, in: list)
        }
        list.markAsUpdated()
    }

    // MARK: Auto-Learn

    /// If the item name isn't in the suggestion bank, upsert a UserCustomItem.
    private func autoLearnItem(name: String, emoji: String, category: AisleCategory) {
        let normalized = name.lowercased()
        guard !SuggestionBankService.contains(name: normalized, for: list.listType) else { return }

        if let existing = fetchCustomItem(named: normalized, listType: list.listType) {
            existing.useCount += 1
            existing.lastUsedAt = .now
        } else {
            let custom = UserCustomItem(
                name: name,
                emoji: emoji,
                category: category,
                listTypeRaw: list.listType.rawValue
            )
            modelContext.insert(custom)
        }
    }

    private func fetchCustomItems(for listType: ListType) -> [UserCustomItem] {
        let raw = listType.rawValue
        let descriptor = FetchDescriptor<UserCustomItem>(
            predicate: #Predicate { $0.listTypeRaw == raw },
            sortBy: [SortDescriptor(\UserCustomItem.useCount, order: .reverse)]
        )
        return (try? modelContext.fetch(descriptor)) ?? []
    }

    private func fetchCustomItem(named name: String, listType: ListType) -> UserCustomItem? {
        let raw = listType.rawValue
        let lower = name.lowercased()
        let descriptor = FetchDescriptor<UserCustomItem>(
            predicate: #Predicate { $0.listTypeRaw == raw }
        )
        let all = (try? modelContext.fetch(descriptor)) ?? []
        return all.first { $0.name.lowercased() == lower }
    }

    // MARK: Toggle Check (with purchase recording)

    /// Toggles an item's checked state and records a purchase when checking off a grocery item.
    private func toggleCheck(_ item: ListItem) {
        guard !isReadOnlyShare, ListViewSafety.isAvailable(item, in: modelContext) else { return }
        let wasChecked = item.isChecked
        #if canImport(UIKit)
        HapticFeedback.impact(.medium)
        #endif
        withAnimation(.spring(response: 0.4, dampingFraction: 0.7)) {
            item.toggleChecked(by: list.isSharedRemotely ? syncEngine.myName : nil)
            list.markAsUpdated()
        }
        syncEngine.itemToggled(item, in: list)
        if !wasChecked && list.listType == .grocery {
            PurchaseHistoryService.record(item, listName: list.name, in: modelContext)
        }
    }

    // MARK: Delete with Undo

    private func deleteWithUndo(_ item: ListItem) {
        guard !isReadOnlyShare, ListViewSafety.isAvailable(item, in: modelContext) else { return }
        commitPendingDelete()          // commit any previous pending delete
        #if canImport(UIKit)
        HapticFeedback.notification(.warning)
        #endif
        withAnimation {
            list.removeItem(item)      // orphans the item (not yet deleted from context)
        }
        pendingDelete = item
        PendingItemDelete.record(item.id)
        showUndoToast = true
        undoTask?.cancel()
        undoTask = Task {
            try? await Task.sleep(for: .seconds(4))
            guard !Task.isCancelled else { return }
            await MainActor.run { commitPendingDelete() }
        }
    }

    private func commitPendingDelete() {
        guard let item = pendingDelete else { return }
        if ListViewSafety.isAvailable(list, in: modelContext), ListViewSafety.isAvailable(item, in: modelContext) {
            syncEngine.itemWillBeDeleted(item, from: list)   // item.list was nilled by removeItem
            modelContext.delete(item)
        }
        clearPendingDeleteState()
    }

    private func clearPendingDeleteState() {
        PendingItemDelete.clear()
        pendingDelete = nil
        showUndoToast = false
        undoTask?.cancel()
        undoTask = nil
    }

    private func undoDelete() {
        guard let item = pendingDelete else { return }
        guard ListViewSafety.isAvailable(list, in: modelContext), ListViewSafety.isAvailable(item, in: modelContext) else {
            clearPendingDeleteState()
            return
        }
        PendingItemDelete.clear()
        undoTask?.cancel()
        undoTask = nil
        withAnimation { list.items.append(item) }
        pendingDelete = nil
        showUndoToast = false
    }

    // MARK: Reorder Items

    private func moveItems(in category: AisleCategory, renderedIDs: [UUID], from source: IndexSet, to destination: Int) {
        guard sortOrder == .category else { return }
        ListViewSafety.reorder(list, category: category, renderedIDs: renderedIDs,
                               from: source, to: destination, in: modelContext)
    }

    // MARK: Voice Input

    private var isMicRecording: Bool {
        #if canImport(UIKit)
        voiceService.isRecording
        #else
        false
        #endif
    }

    private func handleMicTap() {
        #if canImport(UIKit)
        if voiceService.isRecording {
            let finalTranscript = voiceService.transcript
            voiceService.transcript = ""   // clear before stopping to prevent duplicate processing
            voiceService.stopRecording()
            processVoiceTranscript(finalTranscript)
        } else {
            switch voiceService.authStatus {
            case .authorized:
                try? voiceService.startRecording()
            case .notDetermined:
                Task {
                    await voiceService.requestPermission()
                    if voiceService.authStatus == .authorized {
                        try? voiceService.startRecording()
                    } else if voiceService.authStatus != .authorized {
                        showMicPermissionAlert = true
                    }
                }
            default:
                showMicPermissionAlert = true
            }
        }
        #endif
    }

    #if canImport(UIKit)
    private func processVoiceTranscript(_ transcript: String) {
        let names = VoiceInputService.parseItems(from: transcript)
        guard !names.isEmpty else { return }
        for name in names {
            let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            let match = EmojiMatchingService.suggestions(for: trimmed, limit: 1).first
            let (qty, unit) = resolvedQuantityUnit(for: trimmed)
            let item = ListItem(
                name:      trimmed,
                emoji:     match?.emoji    ?? CustomEmojiService.bestEmoji(for: trimmed, in: modelContext),
                quantity:  qty,
                unit:      unit,
                category:  match?.category ?? EmojiMatchingService.bestCategory(for: trimmed),
                assignedTo: list.isSplit ? currentUserName : nil,
                sortOrder: nextSortOrder
            )
            modelContext.insert(item)
            withAnimation(.spring(response: 0.38, dampingFraction: 0.7)) {
                list.items.append(item)
            }
        }
        HapticFeedback.notification(.success)
        list.markAsUpdated()
        voiceAddedCount       = names.count
        newItemText           = ""
        showVoiceConfirmation = true
        Task {
            try? await Task.sleep(for: .seconds(2))
            await MainActor.run { showVoiceConfirmation = false }
        }
    }
    #endif

    // MARK: Bulk Add

    private func processBulkAdd(names: [String]) {
        for name in names {
            let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !trimmed.isEmpty else { continue }
            let match = EmojiMatchingService.suggestions(for: trimmed, limit: 1).first
            let (qty, unit) = resolvedQuantityUnit(for: trimmed)
            let item = ListItem(
                name:      trimmed,
                emoji:     match?.emoji    ?? CustomEmojiService.bestEmoji(for: trimmed, in: modelContext),
                quantity:  qty,
                unit:      unit,
                category:  match?.category ?? EmojiMatchingService.bestCategory(for: trimmed),
                assignedTo: list.isSplit ? currentUserName : nil,
                sortOrder: nextSortOrder
            )
            modelContext.insert(item)
            withAnimation(.spring(response: 0.38, dampingFraction: 0.7)) {
                list.items.append(item)
            }
        }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        list.markAsUpdated()
        showBulkSheet = false
    }

    // MARK: Quick Add Logic

    private func quickAdd(chip: QuickAddChip) {
        guard !isReadOnlyShare else { return }
        if let existing = list.items.first(where: {
            $0.name.lowercased() == chip.name.lowercased()
        }) {
            withAnimation { existing.quantity += 1 }
        } else {
            let (qty, unit) = resolvedQuantityUnit(for: chip.name)
            let item = ListItem(
                name: chip.name,
                emoji: chip.emoji,
                quantity: qty,
                unit: unit,
                category: chip.category,
                assignedTo: list.isSplit ? currentUserName : nil,
                sortOrder: nextSortOrder
            )
            modelContext.insert(item)
            withAnimation { list.items.append(item) }
        }
        list.markAsUpdated()

        withAnimation(.spring(response: 0.3, dampingFraction: 0.55)) {
            _ = tappedChips.insert(chip.id)
        }
        // After the checkmark flash, permanently retire the chip and let the
        // next most-frequent item slide in from the right end of the row.
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.75) {
            withAnimation(.spring(response: 0.35, dampingFraction: 0.75)) {
                _ = tappedChips.remove(chip.id)
                _ = usedChipNames.insert(chip.name.lowercased())
            }
        }
    }

    // MARK: Shake Suggest

    #if canImport(UIKit)
    private func handleShake() {
        guard shakeEnabled else { return }
        // Only on grocery lists
        guard list.listType == .grocery else { return }
        // Don't trigger when another sheet / modal is already open
        guard !showShakeSuggest, !showShoppingMode, !showBulkSheet,
              !showScanSheet, !showBarcodeScanner, detailItem == nil, !showActivityFeed else { return }
        // Rate limit: 60 s if the user dismissed 3× without adding; otherwise 10 s
        let cooldown: TimeInterval = shakeDismissNoAdd >= 3 ? 60.0 : 10.0
        guard Date().timeIntervalSince1970 - shakeLastTrigger >= cooldown else { return }
        shakeLastTrigger = Date().timeIntervalSince1970

        HapticFeedback.impact(.medium)

        // Try personalised suggestions from purchase history first
        let currentNames = Set(list.items.map { $0.name.lowercased() })
        let suggested = PurchaseHistoryService.suggestedItems(
            excluding: currentNames, in: modelContext
        )

        if !suggested.isEmpty {
            shakeIsPersonalized = true
            shakeSuggestions = suggested.map { name in
                let capped = name.prefix(1).uppercased() + name.dropFirst()
                return ShakeSuggestion(
                    name:     String(capped),
                    emoji:    CustomEmojiService.bestEmoji(for: name, in: modelContext),
                    category: EmojiMatchingService.bestCategory(for: name)
                )
            }
        } else {
            // Fallback to hardcoded commonly-forgotten items not already on the list
            let fallback = ShakeSuggestion.commonlyForgotten.filter {
                !currentNames.contains($0.name.lowercased())
            }
            guard !fallback.isEmpty else { return }
            shakeIsPersonalized = false
            shakeSuggestions = fallback
        }

        showShakeSuggest = true
    }
    #endif
}

// MARK: - Category Section Header

private struct CategorySectionHeader: View {
    let category: AisleCategory

    var body: some View {
        HStack(spacing: 6) {
            Text(category.emoji)
                .font(.system(size: 13))
            Text(category.displayName.uppercased())
                .font(.system(size: 11, weight: .semibold))
                .tracking(0.6)
        }
        .foregroundStyle(.secondary)
        .padding(.top, 10)
        .padding(.bottom, 2)
    }
}

// MARK: - Collected Section Header

private struct CollectedSectionHeader: View {
    let count: Int
    @Binding var isExpanded: Bool
    var onClear: (() -> Void)?

    var body: some View {
        HStack(spacing: 10) {
            Button {
                withAnimation(.easeInOut(duration: 0.25)) {
                    isExpanded.toggle()
                }
            } label: {
                HStack(spacing: 6) {
                    Image(systemName: "checkmark.circle.fill")
                        .foregroundStyle(.green)
                        .font(.system(size: 13))

                    Text("COLLECTED")
                        .font(.system(size: 11, weight: .semibold))
                        .tracking(0.6)

                    Text("(\(count))")
                        .font(.system(size: 11, weight: .medium))

                    Spacer()

                    Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                        .font(.system(size: 11, weight: .semibold))
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isExpanded ? "Hide collected items" : "Show collected items")
            .accessibilityValue("\(count) collected")

            if let onClear {
                Button("Clear", action: onClear)
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.red)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .background(Color.red.opacity(0.1), in: Capsule())
                    .buttonStyle(.plain)
                    .accessibilityLabel("Clear \(count) collected item\(count == 1 ? "" : "s")")
            }
        }
        .foregroundStyle(.secondary)
        .padding(.top, 10)
        .padding(.bottom, 2)
    }
}

// MARK: - Assignee Section Header

private struct AssigneeSectionHeader: View {
    let name: String
    let emoji: String
    let colorHex: String
    let checked: Int
    let total: Int
    @Binding var isExpanded: Bool

    var body: some View {
        Button {
            withAnimation(.easeInOut(duration: 0.25)) {
                isExpanded.toggle()
            }
        } label: {
            HStack(spacing: 6) {
                Circle()
                    .fill(Color(hex: colorHex))
                    .frame(width: 10, height: 10)

                Text(emoji)
                    .font(.system(size: 13))

                Text(name.uppercased())
                    .font(.system(size: 11, weight: .semibold))
                    .tracking(0.6)

                Text("\(checked)/\(total)")
                    .font(.system(size: 11, weight: .medium))

                Spacer()

                Image(systemName: isExpanded ? "chevron.up" : "chevron.down")
                    .font(.system(size: 11, weight: .semibold))
            }
            .foregroundStyle(.secondary)
            .padding(.top, 10)
            .padding(.bottom, 2)
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Unassigned Section Header

private struct UnassignedSectionHeader: View {
    let count: Int

    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: "questionmark.circle")
                .font(.system(size: 13))
            Text("UNASSIGNED")
                .font(.system(size: 11, weight: .semibold))
                .tracking(0.6)
            Text("(\(count))")
                .font(.system(size: 11, weight: .medium))
        }
        .foregroundStyle(.secondary)
        .padding(.top, 10)
        .padding(.bottom, 2)
    }
}

// MARK: - Add Item Bar

private struct AddItemBar: View {
    @Binding var text: String
    let liveEmoji: String
    @FocusState var focused: Bool
    let onSubmit: () -> Void
    var isRecording: Bool = false
    var onMicTap: () -> Void = {}
    var onCameraTap: () -> Void = {}
    var onBarcodeTap: () -> Void = {}

    @State private var micPulse: CGFloat = 1.0

    var body: some View {
        // GlassEffectContainer lets the trailing glass icon buttons share one
        // sampling region; spacing 6 keeps them as distinct pills (HStack
        // spacing is wider) rather than merging.
        GlassEffectContainer(spacing: 6) {
            HStack(spacing: 10) {
                // Live-matched emoji preview (decorative — hidden from VoiceOver)
                Text(liveEmoji)
                    .font(.system(size: 22))
                    .frame(width: 36, height: 36)
                    .background(Color.secondarySystemBackground, in: Circle())
                    .animation(.easeInOut(duration: 0.15), value: liveEmoji)
                    .accessibilityHidden(true)

                TextField("Add an item...", text: $text)
                    .accessibilityIdentifier("add-item")
                    .font(.system(size: 16))
                    .focused($focused)
                    .submitLabel(.done)
                    .onSubmit(onSubmit)

                // Camera button (iOS only — macOS has no camera picker)
                #if canImport(UIKit)
                glassIconButton("camera", label: "Scan text with camera", action: onCameraTap)
                glassIconButton("barcode.viewfinder", label: "Scan a barcode", action: onBarcodeTap)
                #endif

                // Mic button — tints red while recording
                Button(action: onMicTap) {
                    Image(systemName: isRecording ? "mic.fill" : "mic")
                        .font(.system(size: 17))
                        .foregroundStyle(isRecording ? Color.red : Color.secondary)
                        .scaleEffect(micPulse)
                        .frame(width: 40, height: 40)
                }
                .glassCircle(tint: isRecording ? .red : nil)
                .accessibilityLabel(isRecording ? "Stop voice input" : "Add items by voice")
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
        }
        .onChange(of: isRecording) {
            if isRecording {
                withAnimation(.easeInOut(duration: 0.6).repeatForever(autoreverses: true)) {
                    micPulse = 1.25
                }
            } else {
                withAnimation(.spring(response: 0.3, dampingFraction: 0.6)) {
                    micPulse = 1.0
                }
            }
        }
    }

    /// A trailing utility button rendered as an interactive Liquid Glass circle.
    private func glassIconButton(_ systemName: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemName)
                .font(.system(size: 17))
                .foregroundStyle(Color.secondary)
                .frame(width: 40, height: 40)
        }
        .glassCircle()
        .accessibilityLabel(label)
    }
}

// MARK: - Suggestion Strip

private struct SuggestionStrip: View {
    let suggestions: [EmojiSuggestion]
    let onSelect: (EmojiSuggestion) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(suggestions) { suggestion in
                    Button {
                        onSelect(suggestion)
                    } label: {
                        HStack(spacing: 4) {
                            Text(suggestion.emoji)
                                .font(.system(size: 16))
                            Text(suggestion.name)
                                .font(.system(size: 14, weight: .medium))
                                .foregroundStyle(.primary)
                        }
                        .padding(.horizontal, 14)
                        .padding(.vertical, 8)
                        .glassPill()
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        }
    }
}

// MARK: - Receipt Variant Strip
//
// Shown below the add bar when the user has 3+ characters typed and matching
// distinct product names exist in their ReceiptItem history.
// e.g. typing "lamb" surfaces: "300g Lamb Leg Steaks", "Lamb Mince 500g" …
// Tapping a chip fills the bar and immediately adds the item.
// The strip is purely optional — users can ignore it and just press return.

private struct ReceiptVariantStrip: View {
    let variants: [String]
    let accentColor: Color
    let onSelect: (String) -> Void

    var body: some View {
        VStack(spacing: 0) {
            Divider()
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    // Header label
                    HStack(spacing: 4) {
                        Image(systemName: "clock.arrow.circlepath")
                            .font(.system(size: 11))
                        Text("From receipts:")
                            .font(.system(size: 12, weight: .medium))
                    }
                    .foregroundStyle(.secondary)
                    .padding(.trailing, 2)

                    ForEach(variants, id: \.self) { variant in
                        Button { onSelect(variant) } label: {
                            Text(variant)
                                .font(.system(size: 13, weight: .medium))
                                .foregroundStyle(accentColor)
                                .lineLimit(1)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 7)
                                .glassPill(accent: accentColor)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
        }
    }
}

// MARK: - Frequently Bought Together Strip
//
// Appears in the bottom bar immediately after the user adds an item, while the
// add-bar text field is empty. Surfaces up to 5 items that co-occur with the
// added item across the user's receipt history. Tapping a chip adds it instantly.
// Dismissed by typing the next item name, tapping ✕, or navigating away.

private struct FrequentlyBoughtStrip: View {
    let sourceName: String
    let suggestions: [AnalyticsService.FrequentlyBoughtItem]
    let accentColor: Color
    let onSelect: (AnalyticsService.FrequentlyBoughtItem) -> Void
    let onDismiss: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            Divider()
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    // Label
                    HStack(spacing: 4) {
                        Image(systemName: "cart.badge.plus")
                            .font(.system(size: 11))
                        Text("Often with \(sourceName):")
                            .font(.system(size: 12, weight: .medium))
                            .lineLimit(1)
                    }
                    .foregroundStyle(.secondary)

                    // Suggestion chips
                    ForEach(suggestions) { item in
                        Button {
                            onSelect(item)
                        } label: {
                            HStack(spacing: 4) {
                                Text(item.emoji)
                                    .font(.system(size: 14))
                                Text(item.name)
                                    .font(.system(size: 13, weight: .medium))
                                    .foregroundStyle(accentColor)
                                    .lineLimit(1)
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .background(accentColor.opacity(0.08), in: Capsule())
                        }
                        .buttonStyle(.plain)
                    }

                    // Dismiss button
                    Button(action: onDismiss) {
                        Image(systemName: "xmark")
                            .font(.system(size: 11, weight: .semibold))
                            .foregroundStyle(.tertiary)
                            .frame(width: 22, height: 22)
                            .background(Color.systemFill, in: Circle())
                    }
                    .buttonStyle(.plain)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 8)
            }
        }
    }
}

// MARK: - Undo Toast

private struct UndoToast: View {
    let itemEmoji: String
    let itemName: String
    let onUndo: () -> Void

    var body: some View {
        HStack {
            Text("\(itemEmoji) \(itemName) deleted")
                .font(.system(size: 14))
                .foregroundStyle(.secondary)
                .lineLimit(1)

            Spacer()

            Button("Undo", action: onUndo)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(.blue)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
        .padding(.bottom, 4)
    }
}

// MARK: - Quantity Suggestion Bar

/// A one-line hint shown above the divider when the typed item has purchase history.
/// Tapping adds the item immediately with the suggested quantity.
private struct QuantitySuggestionBar: View {
    let suggestion: (quantity: Double, unit: String)
    let accentColor: Color
    let onTap: () -> Void

    var body: some View {
        Button(action: onTap) {
            HStack(spacing: 6) {
                Image(systemName: "clock.arrow.circlepath")
                    .font(.system(size: 11, weight: .medium))
                Text("You usually buy \(quantityLabel) — tap to use")
                    .font(.system(size: 13))
            }
            .foregroundStyle(accentColor)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 16)
            .padding(.vertical, 8)
        }
        .buttonStyle(.plain)
    }

    private var quantityLabel: String {
        let formatter = NumberFormatter()
        formatter.minimumFractionDigits = 0
        formatter.maximumFractionDigits = 2
        let num = formatter.string(from: NSNumber(value: suggestion.quantity)) ?? "\(suggestion.quantity)"
        return suggestion.unit == "each" ? num : "\(num) \(suggestion.unit)"
    }
}

// MARK: - Bulk Item

private struct BulkItem: Identifiable {
    let id   = UUID()
    let name: String
    var isSelected = true
}

// MARK: - Bulk Add Sheet

private struct BulkAddSheet: View {
    @Binding var items: [BulkItem]
    let accentColor: Color
    let onAdd: ([String]) -> Void

    @Environment(\.dismiss) private var dismiss

    private var selectedCount: Int { items.filter(\.isSelected).count }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach($items) { $item in
                        HStack(spacing: 12) {
                            Button {
                                item.isSelected.toggle()
                            } label: {
                                Image(systemName: item.isSelected ? "checkmark.circle.fill" : "circle")
                                    .font(.system(size: 22))
                                    .foregroundStyle(item.isSelected ? accentColor : Color.secondary)
                            }
                            .buttonStyle(.plain)
                            .animation(.spring(response: 0.3, dampingFraction: 0.6), value: item.isSelected)

                            Text(item.name.prefix(1).uppercased() + item.name.dropFirst())
                                .font(.system(size: 16))
                                .strikethrough(!item.isSelected, color: .secondary)
                                .foregroundStyle(item.isSelected ? Color.primary : Color.secondary)
                                .animation(.easeInOut(duration: 0.15), value: item.isSelected)
                        }
                    }
                } header: {
                    Text("DETECTED ITEMS")
                        .font(.system(size: 11, weight: .semibold))
                        .tracking(0.6)
                }
            }
            .listStyle(.insetGrouped)
            .navigationTitle("Bulk Add")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Add \(selectedCount)") {
                        let selected = items.filter(\.isSelected).map(\.name)
                        onAdd(selected)
                    }
                    .disabled(selectedCount == 0)
                    .fontWeight(.semibold)
                }
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                }
            }
        }
    }
}

// MARK: - Previews

#Preview("Detail – with items") {
    NavigationStack {
        ListDetailView(list: {
            let list = ClearList(name: "Weekly Groceries", emoji: "🛒",
                                 listType: .grocery, accentColorHex: "#34C759")
            return list
        }())
    }
    .modelContainer(.preview)
}

#Preview("Detail – empty") {
    NavigationStack {
        ListDetailView(list: ClearList(name: "New List", listType: .general))
    }
    .modelContainer(for: ClearList.self, inMemory: true)
}
