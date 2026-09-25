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

    // ── Appearance ────────────────────────────────────────────────────────
    @AppStorage("clearlist.colorScheme")      private var colorSchemeRaw   = "system"
    @AppStorage("clearlist.defaultAccentHex") private var defaultAccentHex = ""

    // ── Shopping ──────────────────────────────────────────────────────────
    @AppStorage("clearlist.shakeEnabled")     private var shakeEnabled     = true
    @AppStorage("clearlist.keepScreenOn")     private var keepScreenOn     = true

    // ── Lists ─────────────────────────────────────────────────────────────
    @AppStorage("clearlist.defaultListType")  private var defaultListTypeRaw = "grocery"
    @AppStorage("clearlist.smartSuggestions") private var smartSuggestions   = true

    // ── Receipts ────────────────────────────────────────────────────────
    @AppStorage("clearlist.autoDetectReceipts") private var autoDetectReceipts = true

    // ── Account (Supabase) ──────────────────────────────────────────────
    @ObservedObject private var supabase = SupabaseManager.shared
    @State private var displayNameDraft  = ""
    @State private var displayNameSaved  = false
    @State private var displayNameError: String?
    @State private var isSavingName      = false
    @State private var showAuthSheet     = false

    // ── Receipt AI (Anthropic) ─────────────────────────────────────────
    @State private var anthropicAPIKey: String = ""
    @State private var apiKeySaved = false

    // ── AI & Automation ─────────────────────────────────────────────────
    // Stored in the shared App Group suite so App Intents can read them.
    private static let aiSuite = UserDefaults(suiteName: AppGroup.identifier)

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
    @AppStorage("clearlist.travelSuggestionsEnabled") private var travelSuggestionsEnabled = true
    @State private var travelService = TravelDetectionService()
    @State private var showTravelScanAlert = false
    @State private var travelScanCount = 0

    // ── Learned Layouts ──────────────────────────────────────────────────
    @Query(sort: \LearnedStoreLayout.lastUpdatedAt, order: .reverse)
    private var learnedLayouts: [LearnedStoreLayout]
    @State private var showResetLayoutAlert = false
    @State private var layoutToReset: LearnedStoreLayout?

    // ── Data ──────────────────────────────────────────────────────────────
    @Query private var allHistory: [PurchaseHistory]
    @Query private var allLists:   [ClearList]

    @State private var showClearHistoryAlert = false
    @State private var historyCleared        = false
    @State private var showExportSheet       = false

    // ── iCloud / icon ─────────────────────────────────────────────────────
    @State private var iCloudStatus: String   = "Checking…"
    @State private var selectedIconName: String? = nil   // nil = primary

    // MARK: Icon variants
    // TODO: Add @2x / @3x PNG files to the project bundle before shipping.
    //       Each `name` must match a key under CFBundleAlternateIcons in Info.plist.
    //       Recommended sizes: 120×120 pt (@2x), 180×180 pt (@3x).
    private let iconVariants: [(name: String?, label: String, colorHex: String)] = [
        (nil,                 "Default",     "#2DD4BF"),
        ("AppIconDark",       "Dark",        "#1C1C1E"),
        ("AppIconMinimal",    "Minimal",     "#F2F2F7"),
        ("AppIconColorful",   "Colorful",    "#FF6B6B"),
        ("AppIconMonochrome", "Monochrome",  "#636366"),
    ]

    // MARK: Body

    var body: some View {
        NavigationStack {
            Form {
                accountSection
                appearanceSection
                shoppingSection
                learnedLayoutsSection
                featuresSection
                receiptAISection
                aiAutomationSection
                #if canImport(UIKit)
                travelSection
                #endif
                listsSection
                dataSection
                aboutSection
            }
            .navigationTitle("Settings")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .task { await loadiCloudStatus() }
            .task {
                guard supabase.isAuthenticated else { return }
                await supabase.loadMyDisplayName()
                if displayNameDraft.isEmpty {
                    displayNameDraft = supabase.cachedDisplayName ?? ""
                }
            }
            .onAppear {
                syncCurrentIcon()
                anthropicAPIKey = KeychainService.get(account: ClaudeReceiptService.keychainAccount) ?? ""
            }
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
            .alert("Clear Purchase History?", isPresented: $showClearHistoryAlert) {
                Button("Clear", role: .destructive) { clearHistory() }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("This removes all \(allHistory.count) purchase records used for quantity suggestions and quick-add chips. This cannot be undone.")
            }
            .sheet(isPresented: $showExportSheet) {
                ExportSheet()
            }
        }
    }

    // MARK: – Account

    /// Supabase account: sign-in state, display name (what other members of
    /// shared lists see — fixes the "Someone" fallback in attribution,
    /// presence, and the activity feed), and sign out.
    private var accountSection: some View {
        Section {
            if supabase.isAuthenticated {
                HStack {
                    Label("Signed in", systemImage: "person.crop.circle.badge.checkmark")
                    Spacer()
                    Image(systemName: "checkmark.icloud.fill")
                        .foregroundStyle(.green)
                }
                .font(.system(size: 15))

                HStack(spacing: 10) {
                    TextField("Display name", text: $displayNameDraft)
                        #if canImport(UIKit)
                        .textInputAutocapitalization(.words)
                        #endif
                        .onChange(of: displayNameDraft) { displayNameSaved = false }

                    if isSavingName {
                        ProgressView()
                    } else if displayNameSaved {
                        Image(systemName: "checkmark.circle.fill")
                            .foregroundStyle(.green)
                            .transition(.scale.combined(with: .opacity))
                    } else {
                        Button("Save") { saveDisplayName() }
                            .font(.system(size: 14, weight: .semibold))
                            .disabled(
                                displayNameDraft.trimmingCharacters(in: .whitespaces).isEmpty
                                || displayNameDraft.trimmingCharacters(in: .whitespaces) == (supabase.cachedDisplayName ?? "")
                            )
                    }
                }

                if let displayNameError {
                    Text(displayNameError)
                        .font(.system(size: 13))
                        .foregroundStyle(.red)
                }

                Button("Sign Out", role: .destructive) {
                    supabase.signOut()
                }
            } else {
                Text("Sign in to use AI receipt scanning, cloud backup, and shared lists.")
                    .font(.system(size: 14))
                    .foregroundStyle(.secondary)
                Button {
                    showAuthSheet = true
                } label: {
                    Label("Sign In with Apple", systemImage: "apple.logo")
                        .font(.system(size: 15, weight: .semibold))
                }
            }
        } header: {
            Text("Account")
        } footer: {
            if supabase.isAuthenticated {
                Text("Your display name is what other members of shared lists see next to your edits and check-offs.")
            }
        }
    }

    private func saveDisplayName() {
        let name = displayNameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return }
        isSavingName = true
        displayNameError = nil
        Task {
            do {
                try await supabase.setDisplayName(name)
                withAnimation(.spring(response: 0.3, dampingFraction: 0.6)) {
                    displayNameSaved = true
                }
            } catch {
                displayNameError = error.localizedDescription
            }
            isSavingName = false
        }
    }

    // MARK: – Appearance

    private var appearanceSection: some View {
        Section("Appearance") {
            // Theme
            Picker("Theme", selection: $colorSchemeRaw) {
                Text("System").tag("system")
                Text("Light").tag("light")
                Text("Dark").tag("dark")
            }
            .pickerStyle(.segmented)

            // Default accent color
            VStack(alignment: .leading, spacing: 10) {
                Text("Default Accent Color")
                    .font(.system(size: 15))
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        // "Auto" swatch — removes global override, uses type default
                        accentSwatch(hex: "", label: "Auto")
                        ForEach(AppTheme.presetColors, id: \.hex) { item in
                            accentSwatch(hex: item.hex, label: item.label)
                        }
                    }
                    .padding(.vertical, 2)
                }
            }
            .padding(.vertical, 4)

            // App icon picker — iOS only
            #if canImport(UIKit)
            VStack(alignment: .leading, spacing: 10) {
                Text("App Icon")
                    .font(.system(size: 15))
                LazyVGrid(
                    columns: Array(repeating: GridItem(.flexible(), spacing: 12), count: 5),
                    spacing: 12
                ) {
                    ForEach(iconVariants, id: \.label) { variant in
                        iconCell(variant)
                    }
                }
            }
            .padding(.vertical, 4)
            #endif
        }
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
                        .font(.system(size: 12, weight: .bold))
                        .foregroundStyle(.secondary)
                }
                if isSelected {
                    Image(systemName: "checkmark")
                        .font(.system(size: 12, weight: .bold))
                        .foregroundStyle(hex.isEmpty ? Color.primary : .white)
                }
            }
            .overlay(
                Circle().stroke(
                    isSelected ? Color.primary.opacity(0.35) : Color.clear,
                    lineWidth: 2
                )
            )
        }
        .buttonStyle(.plain)
    }

    #if canImport(UIKit)
    @ViewBuilder
    private func iconCell(_ variant: (name: String?, label: String, colorHex: String)) -> some View {
        let isSelected = selectedIconName == variant.name
        Button {
            UIApplication.shared.setAlternateIconName(variant.name) { error in
                if error == nil {
                    selectedIconName = variant.name
                }
            }
        } label: {
            VStack(spacing: 6) {
                ZStack {
                    // Placeholder square — swap with actual icon image once assets are added
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(Color(hex: variant.colorHex))
                        .frame(width: 52, height: 52)
                    if isSelected {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 18, weight: .bold))
                            .foregroundStyle(.white)
                    }
                }
                .overlay(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .stroke(isSelected ? Color.primary.opacity(0.5) : Color.clear, lineWidth: 2)
                )
                Text(variant.label)
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        .buttonStyle(.plain)
    }
    #endif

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

    // MARK: – Learned Store Layouts

    private var learnedLayoutsSection: some View {
        Section {
            if learnedLayouts.isEmpty {
                HStack {
                    Image(systemName: "mappin.and.ellipse")
                        .foregroundStyle(.secondary)
                    Text("Shop at a store 3+ times and Clearlist will learn your route")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                }
            } else {
                ForEach(learnedLayouts) { layout in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(layout.storeName.capitalized)
                                .font(.system(size: 15, weight: .medium))
                            Text("\(layout.tripCount) trip\(layout.tripCount == 1 ? "" : "s") learned")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Spacer()
                        confidenceBadge(layout.confidence)
                    }
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        Button(role: .destructive) {
                            layoutToReset = layout
                            showResetLayoutAlert = true
                        } label: {
                            Label("Reset", systemImage: "trash")
                        }

                        Button {
                            AisleMemoryService.convertToManual(layout, in: modelContext)
                            #if canImport(UIKit)
                            HapticFeedback.notification(.success)
                            #endif
                        } label: {
                            Label("Convert", systemImage: "arrow.right.square")
                        }
                        .tint(.blue)
                    }
                }
            }
        } header: {
            Label("Learned Store Routes", systemImage: "mappin.circle")
        } footer: {
            if !learnedLayouts.isEmpty {
                Text("Swipe to convert a learned route to a manual store layout, or reset to start fresh.")
            }
        }
        .alert("Reset Learned Route?", isPresented: $showResetLayoutAlert) {
            Button("Reset", role: .destructive) {
                if let layout = layoutToReset {
                    AisleMemoryService.deleteLayout(storeName: layout.storeName, in: modelContext)
                    layoutToReset = nil
                }
            }
            Button("Cancel", role: .cancel) { layoutToReset = nil }
        } message: {
            if let layout = layoutToReset {
                Text("This will delete all learned route data for \(layout.storeName.capitalized). This cannot be undone.")
            }
        }
    }

    @ViewBuilder
    private func confidenceBadge(_ confidence: Double) -> some View {
        let percentage = Int(confidence * 100)
        let color: Color = confidence >= 0.8 ? .green : confidence >= 0.6 ? .orange : .red
        Text("\(percentage)%")
            .font(.system(size: 12, weight: .semibold, design: .rounded))
            .foregroundStyle(color)
            .padding(.horizontal, 8)
            .padding(.vertical, 3)
            .background(color.opacity(0.12), in: Capsule())
    }

    // MARK: – Features

    private var featuresSection: some View {
        Section("Features") {
            NavigationLink {
                LoyaltyCardsView()
            } label: {
                Label("Loyalty Cards", systemImage: "creditcard.fill")
            }

            NavigationLink {
                HouseholdView()
            } label: {
                Label("Household", systemImage: "person.2.fill")
            }

            NavigationLink {
                StoreLocationsView()
            } label: {
                Label("Store Locations", systemImage: "mappin.circle.fill")
            }

            Toggle(isOn: $autoDetectReceipts) {
                Label("Auto-detect Receipts in Photos", systemImage: "photo.on.rectangle.angled")
            }

            Button {
                showExportSheet = true
            } label: {
                Label("Export Data", systemImage: "square.and.arrow.up")
                    .foregroundStyle(Color.primary)
            }
        }
    }

    // MARK: – Receipt AI

    private var receiptAISection: some View {
        Section {
            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 8) {
                    Image(systemName: "sparkles")
                        .foregroundStyle(.teal)
                        .font(.system(size: 14))
                    Text("Anthropic API Key")
                        .font(.system(size: 15))
                    Spacer()
                    if ClaudeReceiptService.isConfigured {
                        Text("Active")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 8)
                            .padding(.vertical, 3)
                            .background(Color.green, in: Capsule())
                    }
                }

                // Masked key field — shows last 4 chars when saved, editable on focus
                HStack {
                    SecureField("sk-ant-api03-…", text: $anthropicAPIKey)
                        .font(.system(size: 14, design: .monospaced))
                        #if canImport(UIKit)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                        #endif

                    if !anthropicAPIKey.isEmpty {
                        Button {
                            anthropicAPIKey = ""
                            saveAPIKey()
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(10)
                .background(Color.secondarySystemBackground,
                            in: RoundedRectangle(cornerRadius: 10, style: .continuous))

                HStack {
                    Spacer()
                    Button {
                        saveAPIKey()
                    } label: {
                        Text(apiKeySaved ? "Saved ✓" : "Save Key")
                            .font(.system(size: 14, weight: .semibold))
                            .foregroundStyle(apiKeySaved ? .green : .teal)
                    }
                    .buttonStyle(.plain)
                    .disabled(anthropicAPIKey.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .padding(.vertical, 4)
        } header: {
            Label("Receipt AI", systemImage: "doc.text.viewfinder")
        } footer: {
            Text("When set, Claude Vision parses your receipt images with much higher accuracy — correctly separating product names from prices, handling UK supermarket shorthand, and identifying complex product descriptions. Without a key, on-device OCR is used instead. Your key is stored in the iOS Keychain and only sent to api.anthropic.com.")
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
                    AIShortcutsPackView()
                } label: {
                    Label("AI Shortcuts Pack", systemImage: "sparkles.rectangle.stack")
                }
            }
        } header: {
            Label("AI & Automation", systemImage: "cpu")
        } footer: {
            if aiEnabled {
                Text("Controls what Siri, Shortcuts, and other AI apps can access. All features are opt-in.")
            } else {
                Text("Enable to allow Siri, Apple Shortcuts, and AI apps to interact with your lists and data.")
            }
        }
    }

    // MARK: – Travel

    #if canImport(UIKit)
    private var travelSection: some View {
        Section {
            Toggle(isOn: $travelDetectionEnabled) {
                Label("Calendar Scanning", systemImage: "calendar.badge.clock")
            }
            .onChange(of: travelDetectionEnabled) {
                if travelDetectionEnabled && !travelService.hasCalendarAccess() {
                    Task {
                        _ = await travelService.requestCalendarAccess()
                    }
                }
            }

            Toggle(isOn: $travelSuggestionsEnabled) {
                Label("Trip Suggestions", systemImage: "sparkles")
            }

            Button {
                Task {
                    let trips = await travelService.scanCalendar()
                    travelScanCount = trips.count
                    showTravelScanAlert = true
                }
            } label: {
                Label("Scan Calendar Now", systemImage: "magnifyingglass")
            }
            .disabled(!travelDetectionEnabled || !travelService.hasCalendarAccess())
        } header: {
            Label("Travel", systemImage: "airplane")
        } footer: {
            Text("Scans your calendar for upcoming flights, hotels, and travel events to suggest smart packing lists.")
        }
        .alert("Calendar Scan Complete", isPresented: $showTravelScanAlert) {
            Button("OK", role: .cancel) {}
        } message: {
            Text("Found \(travelScanCount) upcoming trip\(travelScanCount == 1 ? "" : "s").")
        }
    }
    #endif

    // MARK: – Lists

    private var listsSection: some View {
        Section("Lists") {
            Picker("Default List Type", selection: $defaultListTypeRaw) {
                ForEach(ListType.allCases) { type in
                    Label(type.displayName, systemImage: listTypeIcon(type))
                        .tag(type.rawValue)
                }
            }

            Toggle("Smart Quantity Suggestions", isOn: $smartSuggestions)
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
        Section("Data") {
            Button(role: .destructive) {
                showClearHistoryAlert = true
            } label: {
                HStack {
                    Text("Clear Purchase History")
                    Spacer()
                    Text(allHistory.isEmpty
                         ? (historyCleared ? "Cleared" : "Empty")
                         : "\(allHistory.count) records")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
            }
            .disabled(allHistory.isEmpty)

            ShareLink(item: exportText) {
                HStack {
                    Text("Export All Lists")
                        .foregroundStyle(Color.primary)
                    Spacer()
                    Text("\(allLists.count) list\(allLists.count == 1 ? "" : "s")")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
            }
            .disabled(allLists.isEmpty)

            HStack {
                Text("iCloud Sync")
                Spacer()
                Text(iCloudStatus)
                    .font(.system(size: 13))
                    .foregroundStyle(iCloudStatusColor)
            }
        }
    }

    private var iCloudStatusColor: Color {
        if iCloudStatus.hasPrefix("Connected") { return .green }
        if iCloudStatus == "No iCloud Account" { return .orange }
        if iCloudStatus == "Restricted"        { return .red }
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

            if let shareURL = URL(string: ShareLinks.app) {
                ShareLink(
                    item: shareURL,
                    subject: Text("ClearList"),
                    message: Text("Shop together with ClearList:")
                ) {
                    Label("Share ClearList", systemImage: "square.and.arrow.up")
                        .foregroundStyle(Color.primary)
                }
            }

            // Replace YOUR_APP_ID with the actual App Store numeric ID before shipping.
            Link(destination: URL(string: "itms-apps://itunes.apple.com/app/idYOUR_APP_ID?action=write-review")!) {
                Label("Rate Clearlist", systemImage: "star")
                    .foregroundStyle(Color.primary)
            }

            Link(destination: URL(string: "mailto:feedback@clearlist.app?subject=Clearlist%20Feedback")!) {
                Label("Send Feedback", systemImage: "envelope")
                    .foregroundStyle(Color.primary)
            }

            NavigationLink("Credits") {
                creditsView
            }
        }
    }

    private var creditsView: some View {
        List {
            Section {
                Text("Clearlist is built with SwiftUI and SwiftData.")
                Text("Icons from SF Symbols by Apple.")
                Text("OCR powered by Apple Vision framework.")
                Text("Voice input powered by Apple Speech framework.")
                Text("Live Activities powered by ActivityKit.")
            }
        }
        .navigationTitle("Credits")
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }

    // MARK: – Private helpers

    private func clearHistory() {
        for record in allHistory { modelContext.delete(record) }
        #if canImport(UIKit)
        HapticFeedback.notification(.success)
        #endif
        historyCleared = true
    }

    private var exportText: String {
        var lines = ["Clearlist Export", ""]
        for list in allLists.sorted(by: { $0.updatedAt > $1.updatedAt }) {
            lines.append("\(list.emoji) \(list.name)")
            lines.append(String(repeating: "─", count: min(list.name.count + 4, 40)))
            let unchecked = list.items.filter { !$0.isChecked }.sorted { $0.sortOrder < $1.sortOrder }
            let checked   = list.items.filter {  $0.isChecked }.sorted { ($0.checkedAt ?? .distantPast) > ($1.checkedAt ?? .distantPast) }
            for item in unchecked {
                let qty = (item.quantity != 1 || item.unit != "each")
                    ? " (\(formatQty(item.quantity)) \(item.unit))"
                    : ""
                lines.append("☐ \(item.emoji) \(item.name)\(qty)")
            }
            for item in checked {
                lines.append("☑ \(item.emoji) \(item.name)")
            }
            lines.append("")
        }
        return lines.joined(separator: "\n")
    }

    private func formatQty(_ qty: Double) -> String {
        qty.truncatingRemainder(dividingBy: 1) == 0
            ? String(Int(qty))
            : String(format: "%.1f", qty)
    }

    private func loadiCloudStatus() async {
        guard let status = try? await CKContainer.default().accountStatus() else {
            iCloudStatus = "Unavailable"
            return
        }
        switch status {
        case .available:               iCloudStatus = "Connected ✓"
        case .noAccount:               iCloudStatus = "No iCloud Account"
        case .restricted:              iCloudStatus = "Restricted"
        case .temporarilyUnavailable:  iCloudStatus = "Temporarily Unavailable"
        case .couldNotDetermine:       iCloudStatus = "Unavailable"
        @unknown default:              iCloudStatus = "Unavailable"
        }
    }

    private func syncCurrentIcon() {
        #if canImport(UIKit)
        selectedIconName = UIApplication.shared.alternateIconName
        #endif
    }
}
