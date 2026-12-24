//
//  ViewsSettingsView.swift
//  Clearlist
//
//  App Settings — Appearance, Shopping, Lists, Data, About.
//  Opened from the gear button in HomeView's toolbar.
//

import SwiftUI
import SwiftData
import CloudKit

// MARK: - Settings View

struct SettingsView: View {
    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss)      private var dismiss
    @Environment(\.self)         private var environment

    // ── Appearance ────────────────────────────────────────────────────────
    @AppStorage("clearlist.colorScheme")      private var colorSchemeRaw   = "system"
    @AppStorage(V2Flags.shellKey) private var v2Shell = false
    @AppStorage(StartScreen.key) private var startScreen = StartScreen.lists.rawValue
    @AppStorage("clearlist.defaultAccentHex") private var defaultAccentHex = ""
    @AppStorage(CurrencyFormat.defaultsKey, store: CurrencyFormat.sharedDefaults)
    private var currencyCode = CurrencyFormat.currencyCode

    // ── Shopping ──────────────────────────────────────────────────────────
    @AppStorage("clearlist.shakeEnabled")     private var shakeEnabled     = true
    @AppStorage("clearlist.keepScreenOn")     private var keepScreenOn     = true

    // ── Lists ─────────────────────────────────────────────────────────────
    @AppStorage("clearlist.defaultListType")  private var defaultListTypeRaw = "grocery"
    @AppStorage("clearlist.smartSuggestions") private var smartSuggestions   = true
    @AppStorage("clearlist.crossOutGesture") private var crossOutGestureRaw = "doubleTap"
    @AppStorage("clearlist.trip.shiftLaterPlans") private var shiftLaterPlans = true
    @AppStorage(TravelDefaults.key) private var defaultTravelMode = TravelMode.walk.rawValue
    @AppStorage(LeaveReminders.key) private var leaveReminders = true
    /// Notifications are refused for Clearlist (the footnote under "Leave Reminders").
    @State private var notificationsRefused = false
    /// Calendar scanning is on but the system hasn't let ClearList read calendars (the footnote under "Calendar Scanning").
    @State private var calendarRefused = false
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL

    // ── Receipts ────────────────────────────────────────────────────────
    @AppStorage("clearlist.autoDetectReceipts") private var autoDetectReceipts = false

    // ── Account (Supabase) ──────────────────────────────────────────────
    @ObservedObject private var supabase = SupabaseManager.shared
    @State private var displayNameDraft  = ""
    @State private var displayNameSaved  = false
    @State private var displayNameError: String?
    @State private var isSavingName      = false
    @State private var showAuthSheet     = false
    @State private var showDeleteAccountConfirmation = false
    @State private var showDeleteAccountSheet = false
    @State private var showSignOutConfirmation = false
    @State private var showBackupConfirmation = false
    @State private var showRecoveryConfirmation = false
    @State private var quarantinedOperationCount = 0
    @State private var pendingOperationCount = 0
    @State private var queueRecoveryScope: String?
    @State private var showQueueRecoveryConfirmation = false
    @State private var showQueueRecoveryExport = false
    @State private var queueRecoveryExport = ""

    // ── Receipt AI (Anthropic) ─────────────────────────────────────────
    @ObservedObject private var scanAllowance = ScanAllowance.shared
    @State private var anthropicAPIKey: String = ""
    @State private var apiKeySaved = false
    /// OWNER REVIEW: this account's "Continue" on the AI scan notice is remembered, so it can be forgotten here.
    @State private var aiChoiceRemembered = false

    // ── AI & Automation ─────────────────────────────────────────────────
    // Stored in the shared App Group suite so App Intents can read them.
    private static let aiSuite = AppGroup.defaults

    @AppStorage("clearlist.ai.enabled", store: SettingsView.aiSuite)
    private var aiEnabled = false

    @AppStorage("clearlist.ai.addingItems", store: SettingsView.aiSuite)
    private var aiAddingItems = true

    @AppStorage("clearlist.ai.readingLists", store: SettingsView.aiSuite)
    private var aiReadingLists = true

    @AppStorage("clearlist.ai.readingSpending", store: SettingsView.aiSuite)
    private var aiReadingSpending = true

    @AppStorage("clearlist.ai.creatingLists", store: SettingsView.aiSuite)
    private var aiCreatingLists = true

    @AppStorage("clearlist.ai.checkingOff", store: SettingsView.aiSuite)
    private var aiCheckingOff = true

    // ── Travel ──────────────────────────────────────────────────────────
    @AppStorage("clearlist.travelDetectionEnabled")  private var travelDetectionEnabled  = true
    @AppStorage("clearlist.temperatureUnit")         private var temperatureUnitRaw      = "auto"
    @State private var travelService = TravelDetectionService()
    @State private var showTravelScanAlert = false
    @State private var travelScanCount = 0

    // ── Learned Layouts ──────────────────────────────────────────────────
    @Query(sort: \LearnedStoreLayout.lastUpdatedAt, order: .reverse)
    private var learnedLayouts: [LearnedStoreLayout]
    @State private var showResetLayoutAlert = false
    @State private var layoutToReset: String?

    // ── Ask ClearList (V2) ────────────────────────────────────────────────
    @State private var askConsent = AskConsentModel()

    // ── Data ──────────────────────────────────────────────────────────────
    @State private var historyCount = 0
    @Query private var storedLists: [ClearList]
    private var allLists: [ClearList] { storedLists.filter { $0.isVisibleToCurrentAccount } }

    @State private var showClearHistoryAlert = false
    @State private var historyCleared        = false
    @State private var showExportSheet       = false
    @State private var listsExport: ListsExport?

    // ── iCloud / icon ─────────────────────────────────────────────────────
    @State private var iCloudStatus: String   = "Checking…"
    @State private var cloudKitNote = ""

    // MARK: Body

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    accountSection
                    if supabase.isAuthenticated { ListAlertsSection() }
                    if supabase.isAuthenticated { PaymentLinksSection() }
                    if supabase.isAuthenticated { InboxSettingsSection() }
                    if V2Flags.isShellOn(stored: v2Shell) { AskSettingsSection(model: askConsent) }
                    if V2Flags.isOffered { v2Section }
                    appearanceSection
                    listsSection
                    shoppingSection
                    learnedLayoutsSection
                    travelSection
                    featuresSection
                    receiptAISection
                    aiAutomationSection
                    dataSection
                    aboutSection
                    accountActionsSection
                }
                .styledRow()
            }
            .stage { $0
                .styledList()
                .navigationTitle("Settings")
                #if canImport(UIKit)
                .navigationBarTitleDisplayMode(.inline)
                #endif
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) {
                        BarButton("Done", systemImage: "checkmark") { dismiss() }
                    }
                }
                .task { await loadiCloudStatus() }
                .task { await scanAllowance.refresh() }
            }
            .stage { $0
                .task { if V2Flags.isShellOn(stored: v2Shell) { await askConsent.load() } }
                .task { notificationsRefused = await SystemLeaveNotificationCenter().authorization() == .denied }
                .task { refreshCalendarRefusal() }
                .onChange(of: scenePhase) { _, phase in
                    if phase == .active { refreshCalendarRefusal() }
                }
                .task {
                    guard supabase.isAuthenticated else { return }
                    await supabase.loadMyDisplayName()
                    if displayNameDraft.isEmpty {
                        displayNameDraft = supabase.cachedDisplayName ?? ""
                    }
                }
                .onAppear {
                    refreshHistoryCount()
                    do {
                        quarantinedOperationCount = try AppGroupService.quarantinedOperationCount()
                        pendingOperationCount = try AppGroupService.pendingOperationCount(accountScope: supabase.accountScope)
                    }
                    catch { displayNameError = ErrorText.message(for: error, otherwise: ErrorText.tryAgain) }
                    anthropicAPIKey = KeychainService.get(account: ClaudeReceiptService.keychainAccount) ?? ""
                    aiChoiceRemembered = AIScanNotice.isRemembered(accountID: supabase.currentUserId)
                }
            }
            .stage { $0
                .sheet(isPresented: $showAuthSheet) {
                    AuthView()
                }
                .onChange(of: supabase.isAuthenticated) { _, signedIn in
                    if signedIn {
                        showAuthSheet = false
                        Task {
                            await supabase.loadMyDisplayName()
                            displayNameDraft = supabase.cachedDisplayName ?? ""
                        }
                    }
                }
                .confirmationDialog("Delete Your ClearList Account Permanently?", isPresented: $showDeleteAccountConfirmation, titleVisibility: .visible) {
                    Button("Delete Account", role: .destructive) { showDeleteAccountSheet = true }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    // What goes and what stays is on the next screen, once; this only says what happens next.
                    Text("You'll confirm with Apple next. Nothing is deleted until you do.")
                }
                .confirmationDialog("Sign Out of Your ClearList Account?", isPresented: $showSignOutConfirmation, titleVisibility: .visible) {
                    Button("Sign Out", role: .destructive) {
                        Task {
                            // This phone stops getting the account's shared-list alerts.
                            await ListAlerts.shared.forgetDevice()
                            // Smart Inbox: revoke this device's capture key while the session is still valid.
                            await InboxStore.shared.willSignOut()
                            do { try supabase.signOut() }
                            catch { displayNameError = ErrorText.message(for: error, otherwise: ErrorText.tryAgain) }
                        }
                    }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Shared lists will be hidden and offline changes kept for this account. Your personal lists, receipts, and history belong to this device and iCloud, and will remain available.")
                }
                .confirmationDialog("Back Up Unassigned Personal Lists?", isPresented: $showBackupConfirmation, titleVisibility: .visible) {
                    Button("Back Up to This Account") {
                        do {
                            try AccountDataMigration.adoptUnassignedPersonalLists(in: modelContext, scope: supabase.accountScope)
                            Task { await SupabaseSyncService.syncAll(context: modelContext) }
                        } catch { displayNameError = ErrorText.message(for: error, otherwise: ErrorText.tryAgain) }
                    }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("This sends personal lists that have no known backup account to the account currently signed in. Lists already assigned to another account won't be uploaded.")
                }
                .confirmationDialog("Recover Older Offline Changes?", isPresented: $showRecoveryConfirmation, titleVisibility: .visible) {
                    Button("Recover as Personal Copies") {
                        do { try AccountDataMigration.recoverLegacyCopies(in: modelContext) }
                        catch { displayNameError = ErrorText.message(for: error, otherwise: ErrorText.tryAgain) }
                    }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("This device contains older shared copies whose account couldn't be verified. Recover only if these are your lists. New personal copies will remain on this device and in iCloud; they will never replay changes to shared lists or be backed up until you explicitly choose to do so. Originals are kept.")
                }
            }
            .stage { $0
                .confirmationDialog(queueRecoveryScope == nil ? "Export Older Queued Changes?" : "Export Pending Changes?", isPresented: $showQueueRecoveryConfirmation, titleVisibility: .visible) {
                    Button("Prepare Recovery Export") {
                        do {
                            let data = try queueRecoveryScope.map { try AppGroupService.exportPendingOperationsData(accountScope: $0) }
                                ?? AppGroupService.exportQuarantinedOperationsData()
                            queueRecoveryExport = String(decoding: data, as: UTF8.self)
                            showQueueRecoveryExport = true
                        } catch { displayNameError = ErrorText.message(for: error, otherwise: ErrorText.tryAgain) }
                    }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text(queueRecoveryScope == nil
                        ? "These older changes have no verified account. Export only if this is your data. The file lists every change and the list it was for, so you can review and recover items by hand. Exporting doesn't apply or remove the queued changes."
                        : "Export pending changes for this account, including imports whose list is no longer available. The file lists each item and the list it was for, so you can recover it by hand. Queued changes will remain stored.")
                }
                .sheet(isPresented: $showQueueRecoveryExport) {
                    NavigationStack {
                        VStack(spacing: 20) {
                            Text("Your original queued changes are still safely stored. Save this recovery file to review the pending items and the lists they were for.")
                            ShareLink(item: queueRecoveryExport) {
                                Label("Save a Recovery File", systemImage: "square.and.arrow.up")
                            }
                            .prominentButton()
                        }
                        .padding()
                        .navigationTitle("Offline Recovery")
                        .toolbar {
                            ToolbarItem(placement: .confirmationAction) {
                                BarButton("Done", systemImage: "checkmark") { showQueueRecoveryExport = false }
                            }
                        }
                    }
                }
                .sheet(isPresented: $showDeleteAccountSheet) { DeleteAccountView() }
                .alert("Clear Purchase History?", isPresented: $showClearHistoryAlert) {
                    Button("Clear", role: .destructive) { clearHistory() }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("This removes all ^[\(historyCount) purchase record](inflect: true) used for quantity and item suggestions. This can't be undone.")
                }
                .sheet(isPresented: $showExportSheet) {
                    ExportSheet()
                }
                #if canImport(UIKit)
                .sheet(item: $listsExport) { export in
                    ShareSheetView(items: [export.text])
                }
                #endif
            }
        }
    }

    // MARK: – Account

    /// Supabase account: sign-in state, display name (what other members of
    /// shared lists see — fixes the "Someone" fallback in attribution,
    /// presence, and the activity feed), and the account's tools. Sign Out and
    /// Delete Account are last in Settings (`accountActionsSection`).
    private var accountSection: some View {
        Section {
            if supabase.isAuthenticated {
                HStack {
                    Label("Signed In", systemImage: "person.crop.circle.badge.checkmark")
                    Spacer()
                    Image(systemName: "checkmark.icloud.fill")
                        .foregroundStyle(.green)
                        .accessibilityHidden(true)
                }
                .appFont(size: 15)

                HStack(spacing: 10) {
                    TextField("Display name", text: $displayNameDraft)
                        #if canImport(UIKit)
                        .textInputAutocapitalization(.words)
                        #endif
                        // Return saves, as the share's name prompt does (ViewsComponentsDisplayNamePrompt.swift).
                        .submitLabel(.done)
                        .onSubmit { if canSaveDisplayName { saveDisplayName() } }
                        .onChange(of: displayNameDraft) {
                            displayNameSaved = false
                            // The server takes 1–60 characters; longer can't be saved.
                            let capped = ServerBounds.text(displayNameDraft, limit: SupabaseManager.maxDisplayNameLength)
                            if capped != displayNameDraft { displayNameDraft = capped }
                        }

                    if isSavingName {
                        ProgressView()
                    } else if displayNameSaved {
                        Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(.green)
                            .transition(.scale.combined(with: .opacity))
                            .accessibilityLabel("Saved")
                            .accessibilityIdentifier("settings-name-saved")
                    } else {
                        Button("Save") { saveDisplayName() }
                            .appFont(size: 14, weight: .semibold)
                            .disabled(!canSaveDisplayName)
                    }
                }

                if let displayNameError {
                    Text(displayNameError)
                        .appFont(size: 13)
                        .foregroundStyle(Color.warningText)
                }

                if storedLists.contains(where: { $0.isSharedRemotely && $0.sharedAccountScope == nil && !$0.legacyRecoveryCompleted }) {
                    Button("Older Offline Changes Need Recovery") { showRecoveryConfirmation = true }
                }
                if quarantinedOperationCount > 0 {
                    Button("Recover Older Queued Changes (\(quarantinedOperationCount))") {
                        queueRecoveryScope = nil
                        showQueueRecoveryConfirmation = true
                    }
                }
                if pendingOperationCount > 0 {
                    Button("Export Pending Changes (\(pendingOperationCount))") {
                        queueRecoveryScope = supabase.accountScope
                        showQueueRecoveryConfirmation = true
                    }
                }
                Button("Back Up Unassigned Personal Lists") { showBackupConfirmation = true }
            } else {
                Text("Sign in to use AI receipt scanning, cloud backup, and shared lists.")
                    .appFont(size: 14)
                    .foregroundStyle(.secondary)
                // AuthView has Apple's own Sign in with Apple button; this row only opens it.
                Button {
                    showAuthSheet = true
                } label: {
                    Label("Sign In…", systemImage: "person.crop.circle")
                        .appFont(size: 15, weight: .semibold)
                }
            }
        } header: {
            Text("Account")
        } footer: {
            if supabase.isAuthenticated {
                Text("Personal lists, receipts, and history belong to your device and iCloud. Shared lists and cloud backups belong to this signed-in ClearList account. Your display name appears beside edits in shared lists.")
            }
        }
    }

    /// Sign Out and Delete Account, last in Settings in a section of their own (signed in only).
    @ViewBuilder
    private var accountActionsSection: some View {
        if supabase.isAuthenticated {
            Section {
                Button("Sign Out", role: .destructive) { showSignOutConfirmation = true }
                    .disabled(supabase.hasPendingAccountDeletion)
                if supabase.hasPendingAccountDeletion {
                    Button("Resume Account Deletion…") { showDeleteAccountSheet = true }
                    Text("Deletion is in progress. Retry it before signing out or changing accounts; personal iCloud data remains available.")
                        .font(.app(.callout)).foregroundStyle(.secondary)
                }
                AccountDownloadRows()
                Button("Delete Account…", role: .destructive) { showDeleteAccountConfirmation = true }
                    .accessibilityIdentifier("delete-account")
            }
        }
    }

    private var trimmedDisplayName: String {
        displayNameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// What the Save button and Return both need: a name that isn't saved yet, and no save under way.
    private var canSaveDisplayName: Bool {
        !isSavingName && !trimmedDisplayName.isEmpty && trimmedDisplayName != (supabase.cachedDisplayName ?? "")
    }

    private func saveDisplayName() {
        let name = trimmedDisplayName
        guard !name.isEmpty else { return }
        isSavingName = true
        displayNameError = nil
        Task {
            do {
                try await supabase.setDisplayName(name)
                withAnimation(.spring(response: 0.3, dampingFraction: 0.6)) {
                    displayNameSaved = true
                }
                AccessibilityNotification.Announcement("Saved").post()
            } catch {
                displayNameError = ErrorText.message(for: error)
            }
            isSavingName = false
        }
    }

    // MARK: – ClearList V2

    /// The V2 switch and its start screen. Not in release builds until the owner approves it (`V2Flags.isOffered`).
    private var v2Section: some View {
        Section {
            Toggle("New Home and Groups", isOn: $v2Shell)
                .accessibilityIdentifier("v2-shell")
            if v2Shell {
                Picker("Open ClearList on", selection: $startScreen) {
                    ForEach(StartScreen.allCases) { Text($0.title).tag($0.rawValue) }
                }
                .accessibilityIdentifier("v2-start")
                .redrawnWithStyle()
            }
        } header: {
            Text("ClearList V2 Preview")
        } footer: {
            Text("Adds Home and Groups tabs. Analytics moves to Insights, in Settings and on grocery lists. Your lists don't change, and you can turn this off at any time.").sectionNote()
        }
    }

    // MARK: – Appearance

    private var appearanceSection: some View {
        Section("Appearance") {
            // Style: the five looks
            VStack(alignment: .leading, spacing: 10) {
                Text("Style")
                StylePicker(selection: Binding(get: { StyleStore.shared.style },
                                               set: { StyleStore.shared.choose($0) }))
                Text(StyleStore.shared.style.summary)
                    .font(.app(.footnote))
                    .foregroundStyle(.secondary)
            }
            .padding(.vertical, 4)

            // Light and dark
            Picker("Light & Dark", selection: $colorSchemeRaw) {
                Text("System").tag("system")
                Text("Light").tag("light")
                Text("Dark").tag("dark")
            }
            .pickerStyle(.segmented)

            // Default accent color
            VStack(alignment: .leading, spacing: 10) {
                Text("Default Accent Colour")
                    .appFont(size: 15)
                ScrollView(.horizontal, showsIndicators: false) {
                    // 14 apart, so each 30 pt circle's 44 pt tap target meets the next one's without overlapping;
                    // 7 on every side, so the targets fit inside the scroll view, which takes no taps past its edge.
                    HStack(spacing: 14) {
                        // "Auto" swatch — removes global override, uses type default
                        accentSwatch(hex: "", label: "Auto")
                        ForEach(AppTheme.presetColors, id: \.hex) { item in
                            accentSwatch(hex: item.hex, label: item.label)
                        }
                    }
                    .padding(7)
                }
                // The scroll view reaches 7 into the row's inset, so the first circle stays under the label.
                .padding(.horizontal, -7)
            }
            .padding(.vertical, 4)

            NavigationLink {
                Pushed { CurrencyPickerView(selection: $currencyCode) }
            } label: {
                LabeledContent("Currency", value: CurrencyCatalog.summary(for: currencyCode))
            }
        }
    }

    private func refreshCalendarRefusal() {
        calendarRefused = travelDetectionEnabled && !travelService.hasCalendarAccess()
    }

    @ViewBuilder
    private func accentSwatch(hex: String, label: String) -> some View {
        let isSelected = defaultAccentHex == hex
        Button {
            defaultAccentHex = hex
        } label: {
            ZStack {
                Circle()
                    .fill(hex.isEmpty ? Color.systemGray4 : Color(hex: hex))
                    .frame(width: 30, height: 30)
                if hex.isEmpty && !isSelected {
                    Text("A")
                        .font(.app(size: 12, weight: .bold))
                        .foregroundStyle(.secondary)
                }
                if isSelected {
                    Image(systemName: "checkmark")
                        .font(.app(size: 12, weight: .bold))
                        .foregroundStyle(hex.isEmpty ? Color.primary : Color(hex: hex).textOnFill(in: environment))
                }
            }
            .overlay(
                Circle().stroke(
                    isSelected ? Color.primary.opacity(0.35) : Color.clear,
                    lineWidth: 2
                )
            )
            .frame(minWidth: 44, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
        // The circle keeps its 30 pt place in the row; its tap target reaches 7 pt past it.
        .padding(-7)
    }

    // MARK: – Shopping

    private var shoppingSection: some View {
        Section {
            Toggle("Shake to Suggest", isOn: $shakeEnabled)
            Toggle("Keep Screen On", isOn: $keepScreenOn)
        } header: {
            Text("Shopping")
        } footer: {
            Text("Keep Screen On prevents auto-lock while Shopping Mode is active.")
        }
    }

    // MARK: – Learned Shopping Routes

    private var learnedLayoutsSection: some View {
        Section {
            if learnedLayouts.isEmpty {
                HStack {
                    Image(systemName: "mappin.and.ellipse")
                        .foregroundStyle(.secondary)
                    Text("Shop a list 3+ times and ClearList will learn your route through the store.")
                        .font(.app(.subheadline))
                        .foregroundStyle(.secondary)
                }
            } else {
                ForEach(learnedLayouts) { layout in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(layout.storeName.capitalized)
                                .appFont(size: 15, weight: .medium)
                            Text("^[\(layout.tripCount) shop](inflect: true) learned")
                                .font(.app(.caption))
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        confidenceBadge(layout.confidence)
                    }
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        Button(role: .destructive) {
                            layoutToReset = layout.storeName
                            showResetLayoutAlert = true
                        } label: {
                            Label("Reset", systemImage: "trash")
                        }
                    }
                }
            }
        } header: {
            Text("Learned Shopping Routes")
        } footer: {
            if !learnedLayouts.isEmpty {
                Text("Each route is learned per list from the order you check items off. Swipe to reset one and start fresh.")
            }
        }
        .alert("Reset Learned Route?", isPresented: $showResetLayoutAlert) {
            Button("Reset", role: .destructive) {
                if let storeName = layoutToReset {
                    AisleMemoryService.deleteLayout(storeName: storeName, in: modelContext)
                    layoutToReset = nil
                }
            }
            Button("Cancel", role: .cancel) { layoutToReset = nil }
        } message: {
            if let storeName = layoutToReset {
                Text("This will delete all learned route data for \(storeName.capitalized). This can't be undone.")
            }
        }
    }

    /// A synced confidence as a whole percentage; NaN or out-of-range values
    /// would trap `Int(_:)`.
    static func confidencePercent(_ confidence: Double) -> Int {
        guard confidence.isFinite else { return 0 }
        return Int((min(max(confidence, 0), 1) * 100).rounded())
    }

    /// 80% and over in the secondary text colour; below, the warning colour on the orange tint it passes contrast on
    /// (green text didn't).
    @ViewBuilder
    private func confidenceBadge(_ confidence: Double) -> some View {
        let isLow = confidence < 0.8
        Text("\(Self.confidencePercent(confidence))%")
            .appFont(size: 12, weight: .semibold, design: .rounded)
            .foregroundStyle(isLow ? Color.warningText : Theme.current.textSecondary)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background((isLow ? Color.orange : Color.secondary).opacity(0.12), in: Capsule())
    }

    // MARK: – Features

    private var featuresSection: some View {
        Section("Features") {
            if V2Flags.isShellOn(stored: v2Shell) {
                NavigationLink {
                    Pushed { AnalyticsView(title: "Insights") }
                } label: {
                    Label("Insights", systemImage: "chart.bar.fill")
                }
                .accessibilityIdentifier("settings-insights")
            }

            NavigationLink {
                Pushed { LoyaltyCardsView() }
            } label: {
                Label("Loyalty Cards", systemImage: "creditcard.fill")
            }

            NavigationLink {
                Pushed { HouseholdView() }
            } label: {
                Label("Household", systemImage: "person.2.fill")
            }

            NavigationLink {
                Pushed { StoreLocationsView() }
            } label: {
                Label("Store Locations", systemImage: "mappin.circle.fill")
            }
        }
    }

    // MARK: – Receipt AI

    private var receiptAISection: some View {
        Section {
            if let balance = scanAllowance.current {
                LabeledContent {
                    Text(ScanBalanceText.resets(balance))
                } label: {
                    Label("AI Scans", systemImage: "sparkles")
                    Text(ScanBalanceText.summary(balance))
                }
                .accessibilityIdentifier("receipt-scans")
            }

            Toggle(isOn: $autoDetectReceipts) {
                VStack(alignment: .leading, spacing: 4) {
                    Label("Find Receipts in Photos", systemImage: "photo.on.rectangle.angled")
                    Text("Optional. Checks recent photos on this device for receipts. Photos are uploaded for AI parsing only when you choose to scan one.")
                        .font(.app(.caption))
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            .accessibilityIdentifier("auto-detect-receipts")

            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    Image(systemName: "sparkles")
                        .foregroundStyle(AppTheme.brand)
                        .appFont(size: 14)
                    Text("Anthropic API Key")
                        .appFont(size: 15)
                    Spacer()
                    if ClaudeReceiptService.isConfigured {
                        // A green tick beside the word: white on green didn't pass contrast.
                        HStack(spacing: 4) {
                            Image(systemName: "checkmark.circle.fill")
                                .foregroundStyle(.green)
                                .accessibilityHidden(true)
                            Text("Active")
                                .foregroundStyle(.secondary)
                        }
                        .appFont(size: 12, weight: .semibold)
                    }
                }

                // Masked key field — shows last 4 chars when saved, editable on focus
                HStack {
                    SecureField("sk-ant-api03-…", text: $anthropicAPIKey)
                        .appFont(size: 14, design: .monospaced)
                        #if canImport(UIKit)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        #endif
                        // Return saves the key, as Save Key does (and, like it, not an empty field).
                        .submitLabel(.done)
                        .onSubmit { if !anthropicAPIKey.trimmingCharacters(in: .whitespaces).isEmpty { saveAPIKey() } }

                    if !anthropicAPIKey.isEmpty {
                        Button {
                            anthropicAPIKey = ""
                            saveAPIKey()
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .foregroundStyle(.secondary)
                                // A 44 pt tap target that reaches into the field's own padding, so the field
                                // stays as tall as it was.
                                .frame(minWidth: 44, minHeight: 44)
                                .contentShape(Rectangle())
                                .padding(-12)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Clear Key")
                    }
                }
                .padding(10)
                .background(Theme.current.field,
                            in: RoundedRectangle(cornerRadius: 10, style: .continuous))

                HStack {
                    Spacer()
                    Button {
                        saveAPIKey()
                    } label: {
                        HStack(spacing: 4) {
                            if apiKeySaved {
                                Image(systemName: "checkmark.circle.fill")
                                    .foregroundStyle(.green)
                                    .accessibilityHidden(true)
                                Text("Saved")
                                    .foregroundStyle(.secondary)
                            } else {
                                Text("Save Key")
                                    .foregroundStyle(AppTheme.brand)
                            }
                        }
                        .appFont(size: 14, weight: .semibold)
                    }
                    .buttonStyle(.plain)
                    .disabled(anthropicAPIKey.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .padding(.vertical, 4)

            // OWNER REVIEW: withdraws "Continue" on the AI scan notice, which shows again before the next scan.
            if aiChoiceRemembered {
                Button {
                    if let id = supabase.currentUserId { AIScanNotice.forget(accountID: id) }
                    aiChoiceRemembered = AIScanNotice.isRemembered(accountID: supabase.currentUserId)
                } label: {
                    Label("Forget AI Scan Choice", systemImage: "sparkles")
                }
                .accessibilityIdentifier("forget-ai-choice")
            }
        } header: {
            Text("Receipt AI")
        } footer: {
            Text("Signed-in accounts get \(ScanBalance.defaultPerMonth) free AI receipt scans a month; after that, receipts are read on your iPhone until the 1st. A personal Anthropic key is optional: it's used once your AI scans run out and is stored in the iOS Keychain. Without a sign-in or a key, scanning uses on-device text recognition.")
        }
    }

    private func saveAPIKey() {
        let trimmed = anthropicAPIKey.trimmingCharacters(in: .whitespaces)
        KeychainService.set(trimmed.isEmpty ? nil : trimmed,
                            forAccount: ClaudeReceiptService.keychainAccount)
        withAnimation {
            apiKeySaved = true
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 2) {
            withAnimation { apiKeySaved = false }
        }
    }

    // MARK: – AI & Automation

    private var aiAutomationSection: some View {
        Section {
            Toggle(isOn: $aiEnabled) {
                Label("Enable AI & Automation", systemImage: "wand.and.stars")
            }

            if aiEnabled {
                Toggle("Add Items via Siri & Shortcuts", isOn: $aiAddingItems)
                Toggle("Read Lists", isOn: $aiReadingLists)
                Toggle("Read Spending & Analytics", isOn: $aiReadingSpending)
                Toggle("Create New Lists", isOn: $aiCreatingLists)
                Toggle("Check Off Items", isOn: $aiCheckingOff)

                NavigationLink {
                    Pushed { AIShortcutsPackView() }
                } label: {
                    Label("AI Shortcuts Pack", systemImage: "sparkles.rectangle.stack")
                }
            }
        } header: {
            Text("AI & Automation")
        } footer: {
            if aiEnabled {
                Text("Controls what Siri, Shortcuts, and other AI apps can access. All features are opt-in.")
            } else {
                Text("Enable to allow Siri, Apple Shortcuts, and AI apps to interact with your lists and data.")
            }
        }
    }

    // MARK: – Travel

    /// Calendar scanning (iPhone and iPad), then the trip settings: Shift Later Plans, Default Travel Mode and Leave Reminders.
    private var travelSection: some View {
        Section {
            #if canImport(UIKit)
            Toggle(isOn: $travelDetectionEnabled) {
                Label("Calendar Scanning", systemImage: "calendar.badge.clock")
            }
            .onChange(of: travelDetectionEnabled) {
                if travelDetectionEnabled && !travelService.hasCalendarAccess() {
                    Task {
                        _ = await travelService.requestCalendarAccess()
                        refreshCalendarRefusal()
                    }
                }
                refreshCalendarRefusal()
            }
            if calendarRefused {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Turn on Calendars for ClearList in Settings to scan.")
                        .font(.app(.footnote))
                        .foregroundStyle(Color.warningText)
                        .accessibilityIdentifier("settings-calendar-off")
                    Button("Open Settings") {
                        if let settings = URL(string: "app-settings:") { openURL(settings) }
                    }
                    .font(.app(.footnote, weight: .semibold))
                    .accessibilityIdentifier("settings-calendar-open-settings")
                }
            }

            Button {
                Task {
                    let trips = await travelService.scanCalendar()
                    // Surface new trips now, deduped like Home, and count only those.
                    let newTrips = TravelDetectionService.unseenTrips(trips, in: modelContext)
                    for trip in newTrips { modelContext.insert(trip) }
                    travelScanCount = newTrips.count
                    showTravelScanAlert = true
                }
            } label: {
                Label("Scan Calendar Now", systemImage: "magnifyingglass")
            }
            .disabled(!travelDetectionEnabled || !travelService.hasCalendarAccess())

            Picker(selection: $temperatureUnitRaw) {
                ForEach(TemperatureUnit.allCases) { Text($0.label).tag($0.rawValue) }
            } label: {
                Label("Temperature", systemImage: "thermometer.medium")
            }
            .accessibilityIdentifier("temperature-unit")
            .redrawnWithStyle()
            #endif

            Toggle("Shift Later Plans", isOn: $shiftLaterPlans)
                .accessibilityIdentifier("settings-shift-later")

            Picker("Default Travel Mode", selection: $defaultTravelMode) {
                ForEach(TravelMode.allCases, id: \.rawValue) { Label(TravelText.modeName($0), systemImage: TravelText.symbol($0)).tag($0.rawValue) }
            }
            .accessibilityIdentifier("settings-travel-mode")
            .redrawnWithStyle()

            Toggle("Leave Reminders", isOn: $leaveReminders)
                .accessibilityIdentifier("settings-leave-reminders")
            if leaveReminders && notificationsRefused {
                Text("Turn on notifications for ClearList in Settings to get them.")
                    .font(.app(.footnote))
                    .foregroundStyle(.secondary)
                    .accessibilityIdentifier("settings-leave-reminders-off")
            }
        } header: {
            Text("Travel")
        } footer: {
            VStack(alignment: .leading, spacing: 12) {
                #if canImport(UIKit)
                Text("Scans your calendar for upcoming flights, hotels, and travel events to suggest smart packing lists.")
                #endif
                Text("When a plan moves or runs longer, later plans that day move with it if they'd overlap.\n\nThe travel time between two plans with places is for the default travel mode unless you change it for that gap.\n\nDuring a trip, Leave Reminders tell you 10 minutes before you need to set off for your next plan.")
            }
        }
        .alert("Calendar Scan Complete", isPresented: $showTravelScanAlert) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Found ^[\(travelScanCount) new upcoming trip](inflect: true).")
        }
    }

    // MARK: – Lists

    private var listsSection: some View {
        Section {
            Picker("Default List Type", selection: $defaultListTypeRaw) {
                ForEach(ListType.allCases) { type in
                    Label(type.displayName, systemImage: listTypeIcon(type))
                        .tag(type.rawValue)
                }
            }
            .redrawnWithStyle()

            Toggle("Smart Quantity Suggestions", isOn: $smartSuggestions)

            Picker("Cross Out With", selection: $crossOutGestureRaw) {
                ForEach(CrossOutGesture.allCases) { Text($0.label).tag($0.rawValue) }
            }
            .accessibilityIdentifier("cross-out-gesture")
            .redrawnWithStyle()
        } header: {
            Text("Lists")
        } footer: {
            Text("Crossing out keeps an item on the list, struck through, without collecting it. With Double Tap, opening an item waits a moment for a second tap.")
        }
    }

    private func listTypeIcon(_ type: ListType) -> String {
        switch type {
        case .grocery:  return "cart"
        case .todo:     return "checkmark.square"
        case .packing:  return "suitcase"
        case .gift:     return "gift"
        case .general:  return "list.bullet"
        }
    }

    // MARK: – Data

    private var dataSection: some View {
        Section {
            Button {
                showExportSheet = true
            } label: {
                Text("Export Spending…")
                    .foregroundStyle(Color.primary)
            }

            Button {
                listsExport = ListsExport(text: exportText())
            } label: {
                HStack {
                    Text("Export All Lists (Text)")
                        .foregroundStyle(Color.primary)
                    Spacer()
                    Text("^[\(allLists.count) list](inflect: true)")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                }
            }
            .disabled(allLists.isEmpty)

            HStack {
                Text("iCloud Sync")
                Spacer()
                HStack(spacing: 4) {
                    if iCloudStatus == "Connected" {
                        Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(.green)
                            .accessibilityHidden(true)
                    }
                    Text(iCloudStatus)
                        .foregroundStyle(iCloudStatusColor)
                }
                .appFont(size: 13)
            }

            // Destructive, so last in the section.
            Button(role: .destructive) {
                showClearHistoryAlert = true
            } label: {
                HStack {
                    Text("Clear Purchase History")
                    Spacer()
                    Group {
                        if historyCount == 0 {
                            Text(historyCleared ? "Cleared" : "Empty")
                        } else {
                            Text("^[\(historyCount) record](inflect: true)")
                        }
                    }
                    .appFont(size: 13)
                    .foregroundStyle(.secondary)
                }
            }
            .disabled(historyCount == 0)
        } header: {
            Text("Data")
        } footer: {
            if !cloudKitNote.isEmpty {
                Text(cloudKitNote)
            }
        }
    }

    /// Connected has a green tick beside it (green text didn't pass contrast).
    private var iCloudStatusColor: Color {
        // Problems in the one warning colour that passes contrast as text.
        if iCloudStatus == "Not Being Saved" { return .warningText }
        if iCloudStatus == "On This iPhone Only" { return .warningText }
        if iCloudStatus == "No iCloud Account" { return .warningText }
        if iCloudStatus == "Restricted"        { return .warningText }
        return .secondary
    }

    // MARK: – About

    private var aboutSection: some View {
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "—"
        let build   = Bundle.main.infoDictionary?["CFBundleVersion"]            as? String ?? "—"

        return Section("About") {
            HStack {
                Text("Version")
                Spacer()
                Text("\(version) (\(build))")
                    .foregroundStyle(.secondary)
            }

            Button {
                OutgoingShare.present(urlString: ShareLinks.app, message: "Shop together with ClearList:")
            } label: {
                Label("Share ClearList", systemImage: "square.and.arrow.up")
                    .foregroundStyle(Color.primary)
            }

            // F8 §3 (docs/plans/designs/F8-suggestions-you-can-trust.md): this device's suggestion counts go under the
            // email, where the person sees them and can delete them; nothing is sent otherwise.
            Link(destination: URL(string: SuggestionTally.onDevice.feedbackMail(
                "mailto:feedback@clearlist.app?subject=ClearList%20Feedback"))!) {
                Label("Send Feedback…", systemImage: "envelope")
                    .foregroundStyle(Color.primary)
            }

            // The website's policy, as App Review (5.1.1) and Play ask, the same row as Android's.
            Link(destination: URL(string: ShareLinks.privacy)!) {
                Label("Privacy Policy", systemImage: "hand.raised")
                    .foregroundStyle(Color.primary)
            }
            .accessibilityIdentifier("privacy-policy")

            NavigationLink("Credits") {
                Pushed { creditsView }
            }
        }
    }

    private var creditsView: some View {
        List {
            Group {
                Section {
                    Text("ClearList is built with SwiftUI and SwiftData.")
                    Text("Icons from SF Symbols by Apple.")
                    Text("Text recognition powered by Apple Vision framework.")
                    Text("Voice input powered by Apple Speech framework.")
                    Text("Live Activities powered by ActivityKit.")
                    Text("Weather by Apple Weather.")
                    Text(WeatherCredits.timeZoneData)
                        .accessibilityIdentifier("credits-timezone")
                }
                Section("Typefaces") {
                    Text("IBM Plex Sans and IBM Plex Mono by IBM (Ledger).")
                    Text("Figtree by Erik Kennedy (Tint).")
                    Text("DM Sans by Colophon Foundry (Soft).")
                    Text("Manrope by Mikhail Sharanda and JetBrains Mono by JetBrains (Compact).")
                    Text("All under the SIL Open Font License 1.1, included with the app.")
                        .foregroundStyle(.secondary)
                }
            }
            .styledRow()
        }
        .styledList()
        .navigationTitle("Credits")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }

    // MARK: – Private helpers

    private func clearHistory() {
        let records = (try? modelContext.fetch(FetchDescriptor<PurchaseHistory>())) ?? []
        for record in records { modelContext.delete(record) }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        historyCleared = true
        refreshHistoryCount()
    }

    /// List check-offs only: rows older builds wrote per receipt line (no list name)
    /// feed nothing, so they aren't counted (Clear still removes them).
    private func refreshHistoryCount() {
        let checkOffs = FetchDescriptor<PurchaseHistory>(predicate: #Predicate { $0.listName != nil })
        historyCount = (try? modelContext.fetchCount(checkOffs)) ?? 0
    }

    /// Plain-text export of every visible list, built only when the user taps Export.
    private func exportText() -> String { Self.exportText(of: allLists) }

    /// The export's text: each list, most recently updated first, its items to get
    /// (☐) in list order with crossed-out ones in place (✗), then what's collected (☑).
    static func exportText(of lists: [ClearList]) -> String {
        var lines = ["ClearList Export", ""]
        for list in lists.sorted(by: { $0.updatedAt > $1.updatedAt }) {
            lines.append("\(list.emoji) \(list.name)")
            lines.append(String(repeating: "─", count: min(list.name.count + 4, 40)))
            let unchecked = list.items.filter { !$0.isChecked }.sorted { $0.sortOrder < $1.sortOrder }
            let checked   = list.items.filter {  $0.isChecked }.sorted { ($0.checkedAt ?? .distantPast) > ($1.checkedAt ?? .distantPast) }
            for item in unchecked {
                let qty = QuantityFormat.text(item.quantity, unit: item.unit)
                lines.append("\(item.isCrossedOut ? "✗" : "☐") \(item.emoji) \(item.name)\(qty.isEmpty ? "" : " (\(qty))")")
            }
            for item in checked {
                lines.append("☑ \(item.emoji) \(item.name)")
            }
            lines.append("")
        }
        return lines.joined(separator: "\n")
    }

    private func loadiCloudStatus() async {
        if let failure = StoreHealth.localStoreFailure {
            iCloudStatus = "Not Being Saved"
            cloudKitNote = "ClearList couldn't open your saved data, so changes made now last only until the app closes. Your saved data hasn't been changed; restart ClearList, and if this keeps happening free up storage or update the app. (\(failure))"
            return
        }
        if let failure = UserDefaults.standard.string(forKey: StoreHealth.cloudKitFailureKey), !failure.isEmpty {
            iCloudStatus = "On This iPhone Only"
            cloudKitNote = "Lists stay on this iPhone. iCloud couldn't open the store: \(failure)"
            return
        }
        cloudKitNote = ""
        guard let status = try? await CKContainer.default().accountStatus() else {
            iCloudStatus = "Unavailable"
            return
        }
        switch status {
        case .available:               iCloudStatus = "Connected"
        case .noAccount:               iCloudStatus = "No iCloud Account"
        case .restricted:              iCloudStatus = "Restricted"
        case .temporarilyUnavailable:  iCloudStatus = "Temporarily Unavailable"
        case .couldNotDetermine:       iCloudStatus = "Unavailable"
        @unknown default:              iCloudStatus = "Unavailable"
        }
    }

    /// Text handed to the share sheet; `sheet(item:)` presents exactly this snapshot.
    private struct ListsExport: Identifiable {
        let id = UUID()
        let text: String
    }
}
