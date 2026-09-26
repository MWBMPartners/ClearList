//
//  ItemEditSheet.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData

// MARK: - Edit Item Sheet

struct EditItemSheet: View {
    @Bindable var item: ListItem
    let accentColor: Color

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var showEmojiPicker   = false
    @State private var showDeleteConfirm = false
    @State private var priceString       = ""
    @State private var originalEmoji     = ""

    // Nutrition
    @State private var nutritionCache: NutritionCache?
    @State private var isLoadingNutrition = false
    @State private var showNutritionDetail = false
    @State private var showManualSearch = false
    @State private var manualSearchText = ""

    private var isReadOnly: Bool { item.list?.isSharedViewer == true }

    private func editableBinding<Value>(_ keyPath: ReferenceWritableKeyPath<ListItem, Value>) -> Binding<Value> {
        Binding(get: { item[keyPath: keyPath] }, set: { value in
            guard !isReadOnly else { return }
            item[keyPath: keyPath] = value
        })
    }

    // MARK: Body

    var body: some View {
        NavigationStack {
            Form {
                nameSection
                quantitySection
                categorySection
                notesSection
                if item.assignedTo != nil {
                    assignedToSection
                }
                priceSection
                nutritionSection
                recurringSection
                if !isReadOnly { deleteSection }
            }
            .disabled(isReadOnly)
            .navigationTitle(isReadOnly ? "Item Details" : "Edit Item")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            .keyboardDoneButton()
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(isReadOnly ? "Done" : "Save") { dismiss() }
                        .fontWeight(.semibold)
                        .foregroundStyle(
                            item.name.trimmingCharacters(in: .whitespaces).isEmpty
                                ? Color.secondary : accentColor
                        )
                        .disabled(!isReadOnly && item.name.trimmingCharacters(in: .whitespaces).isEmpty)
                }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if !isReadOnly { saveButton }
            }
            .sheet(isPresented: $showEmojiPicker, onDismiss: {
                if !isReadOnly, item.emoji != originalEmoji,
                   !item.name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    CustomEmojiService.saveMapping(
                        itemName: item.name,
                        emoji: item.emoji,
                        in: modelContext
                    )
                    originalEmoji = item.emoji
                }
            }) {
                EmojiPickerSheet(selectedEmoji: editableBinding(\.emoji))
            }
            .sheet(isPresented: $showNutritionDetail) {
                if let cache = nutritionCache {
                    NutritionDetailSheet(cache: cache)
                }
            }
            .alert("Search Nutrition", isPresented: $showManualSearch) {
                TextField("Item name", text: $manualSearchText)
                Button("Search") {
                    guard !manualSearchText.isEmpty else { return }
                    Task { await searchNutrition(for: manualSearchText) }
                }
                Button("Cancel", role: .cancel) { }
            } message: {
                Text("Enter a product name to look up nutrition info.")
            }
            .confirmationDialog(
                "Delete \"\(item.name)\"?",
                isPresented: $showDeleteConfirm,
                titleVisibility: .visible
            ) {
                Button("Delete Item", role: .destructive) {
                    guard !isReadOnly else { return }
                    SharedListSyncEngine.shared.itemWillBeDeleted(item)   // before removeItem nils item.list
                    item.list?.removeItem(item)
                    modelContext.delete(item)
                    dismiss()
                }
            }
            .onAppear {
                originalEmoji = item.emoji
                if let price = item.estimatedPrice, price > 0 {
                    priceString = String(format: "%.2f", price)
                }
            }
            .task {
                await searchNutrition(for: item.name)
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    // MARK: - Name Section

    private var nameSection: some View {
        Section {
            HStack(spacing: 14) {
                // Emoji button
                Button { showEmojiPicker = true } label: {
                    Text(item.emoji)
                        .font(.system(size: 36))
                        .frame(width: 56, height: 56)
                        .background(
                            accentColor.opacity(0.12),
                            in: RoundedRectangle(cornerRadius: 14, style: .continuous)
                        )
                        .overlay(alignment: .bottomTrailing) {
                            Image(systemName: "pencil.circle.fill")
                                .font(.system(size: 17))
                                .foregroundStyle(accentColor)
                                .background(Color.systemBackground, in: Circle())
                                .offset(x: 2, y: 2)
                        }
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Change Emoji")

                // Name field
                TextField("Item name", text: editableBinding(\.name))
                    .font(.system(size: 20, weight: .semibold))
                    .submitLabel(.done)
            }
            .padding(.vertical, 4)
        }
    }

    // MARK: - Quantity Section

    private var quantitySection: some View {
        Section("Quantity") {
            // Custom +/- stepper row
            HStack(spacing: 0) {
                Button {
                    guard !isReadOnly else { return }
                    let newVal = max(0, item.quantity - quantityStep)
                    item.quantity = (newVal * 100).rounded() / 100
                } label: {
                    Image(systemName: "minus.circle.fill")
                        .font(.system(size: 32))
                        .foregroundStyle(item.quantity <= 0 ? Color.systemGray4 : accentColor)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(item.quantity <= 0)
                .accessibilityLabel("Decrease Quantity")

                Spacer()

                Text(quantityDisplayText)
                    .font(.system(size: 26, weight: .bold, design: .rounded))
                    .monospacedDigit()
                    .contentTransition(.numericText())
                    .animation(.snappy, value: item.quantity)

                Spacer()

                Button {
                    guard !isReadOnly else { return }
                    let newVal = item.quantity + quantityStep
                    item.quantity = (newVal * 100).rounded() / 100
                } label: {
                    Image(systemName: "plus.circle.fill")
                        .font(.system(size: 32))
                        .foregroundStyle(accentColor)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Increase Quantity")
            }
            .padding(.vertical, 2)

            // Unit picker (separate row in same section)
            Picker("Unit", selection: editableBinding(\.unit)) {
                ForEach(ItemUnit.allCases) { unit in
                    Text(unit.displayName).tag(unit.rawValue)
                }
            }
        }
    }

    // MARK: - Category Section

    private var categorySection: some View {
        Section("Category") {
            Picker("Category", selection: editableBinding(\.category)) {
                ForEach(AisleCategory.allCases) { cat in
                    Text("\(cat.emoji)  \(cat.displayName)").tag(cat)
                }
            }
            #if canImport(UIKit)
            .pickerStyle(.navigationLink)
            #else
            .pickerStyle(.menu)
            #endif
        }
    }

    // MARK: - Notes Section

    private var notesSection: some View {
        Section("Notes") {
            TextField("Add a note…", text: Binding(
                get: { item.notes ?? "" },
                set: { if !isReadOnly { item.notes = $0.isEmpty ? nil : $0 } }
            ), axis: .vertical)
            .lineLimit(3...6)
        }
    }

    // MARK: - Assigned To Section

    private var assignedToSection: some View {
        Section("Assignment") {
            HStack {
                Image(systemName: "person.fill")
                    .foregroundStyle(.secondary)
                Text("Assigned to")
                    .foregroundStyle(.secondary)
                Spacer()
                Text(item.assignedTo ?? "")
                    .foregroundStyle(.primary)
            }
        }
    }

    // MARK: - Price Section

    private var priceSection: some View {
        Section("Estimated Price") {
            HStack {
                Text(currencySymbol)
                    .foregroundStyle(.secondary)
                TextField("0.00", text: $priceString)
                    #if canImport(UIKit)
                    .keyboardType(.decimalPad)
                    #endif
                    .onChange(of: priceString) {
                        // Keep invalid drafts visible without corrupting the stored price.
                        guard !isReadOnly else { return }
                        if priceString.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            item.estimatedPrice = nil
                        } else if let price = CurrencyFormat.parseInput(priceString), price >= 0 {
                            item.estimatedPrice = price
                        }
                    }
                if !priceString.isEmpty {
                    Button {
                        guard !isReadOnly else { return }
                        priceString = ""
                        item.estimatedPrice = nil
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(Color.systemGray3)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .padding(.vertical, -12)
                    .accessibilityLabel("Clear Price")
                }
            }
        }
    }

    // MARK: - Recurring Section

    private var recurringSection: some View {
        Section("Recurring") {
            Toggle("Repeat this item", isOn: editableBinding(\.isRecurring))
                .tint(accentColor)
                .onChange(of: item.isRecurring) {
                    if !isReadOnly && item.isRecurring && item.recurringInterval == nil {
                        item.recurringInterval = .weekly
                    }
                }

            if item.isRecurring {
                Picker("Interval", selection: recurringIntervalBinding) {
                    ForEach(RecurringInterval.allCases) { interval in
                        Text(interval.displayName).tag(interval)
                    }
                }
            }
        }
    }

    // MARK: - Delete Section

    private var deleteSection: some View {
        Section {
            Button(role: .destructive) {
                showDeleteConfirm = true
            } label: {
                Label("Delete Item", systemImage: "trash")
                    .frame(maxWidth: .infinity)
                    .multilineTextAlignment(.center)
            }
        }
    }

    // MARK: - Save Button

    private var saveButton: some View {
        VStack(spacing: 0) {
            Divider()
            Button { dismiss() } label: {
                Text("Save Changes")
                    .accentButton(
                        color: item.name.trimmingCharacters(in: .whitespaces).isEmpty
                            ? Color.systemGray4 : accentColor
                    )
            }
            .disabled(!isReadOnly && item.name.trimmingCharacters(in: .whitespaces).isEmpty)
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(Color.systemGroupedBackground)
        }
    }

    // MARK: - Nutrition Section

    private var nutritionSection: some View {
        Section {
            if isLoadingNutrition {
                nutritionLoadingPlaceholder
            } else if let cache = nutritionCache {
                nutritionCard(cache)
            } else {
                nutritionUnavailable
            }
        } header: {
            Text("Nutrition (estimated)")
        } footer: {
            if nutritionCache != nil {
                Text("Data from Open Food Facts. Values are approximate.")
            }
        }
    }

    private var nutritionLoadingPlaceholder: some View {
        HStack(spacing: 12) {
            ForEach(["kcal", "protein", "fat", "carbs"], id: \.self) { label in
                VStack(spacing: 4) {
                    RoundedRectangle(cornerRadius: 4)
                        .fill(Color.systemGray4)
                        .frame(width: 40, height: 16)
                    Text(label)
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
            }
        }
        .padding(.vertical, 8)
        .redacted(reason: .placeholder)
        .shimmering()
    }

    private func nutritionCard(_ cache: NutritionCache) -> some View {
        Button {
            showNutritionDetail = true
        } label: {
            VStack(spacing: 10) {
                // Macro grid
                HStack(spacing: 0) {
                    macroCell(label: "Calories", value: cache.caloriesPer100g, unit: "kcal")
                    macroCell(label: "Protein", value: cache.proteinPer100g, unit: "g")
                    macroCell(label: "Fat", value: cache.fatPer100g, unit: "g")
                    macroCell(label: "Carbs", value: cache.carbsPer100g, unit: "g")
                }

                // Score badges
                HStack(spacing: 12) {
                    nutriScoreBadge(cache.nutriScore)
                    if let nova = cache.nova {
                        novaBadge(nova)
                    }
                    Spacer()
                    Image(systemName: "chevron.right")
                        .font(.caption)
                        .foregroundStyle(.tertiary)
                }
            }
            .padding(.vertical, 4)
        }
        .buttonStyle(.plain)
    }

    private var nutritionUnavailable: some View {
        HStack {
            VStack(alignment: .leading, spacing: 2) {
                Text("Nutrition data not available")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                Text("Try a different name or search manually")
                    .font(.caption)
                    .foregroundStyle(.tertiary)
            }
            Spacer()
            Button("Search") {
                manualSearchText = item.name
                showManualSearch = true
            }
            .font(.subheadline)
            .foregroundStyle(accentColor)
        }
    }

    private func macroCell(label: String, value: Double?, unit: String) -> some View {
        VStack(spacing: 2) {
            if let v = value {
                Text("\(v, specifier: "%.0f")")
                    .font(.system(.subheadline, design: .rounded, weight: .semibold))
                    .monospacedDigit()
            } else {
                Text("—")
                    .font(.subheadline)
                    .foregroundStyle(.tertiary)
            }
            Text(label)
                .font(.caption2)
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }

    private func nutriScoreBadge(_ score: NutriScore) -> some View {
        HStack(spacing: 4) {
            Text("Nutri-Score")
                .font(.caption2)
                .foregroundStyle(.secondary)
            Text(score.displayName)
                .font(.caption)
                .fontWeight(.bold)
                .foregroundStyle(.white)
                .padding(.horizontal, 6)
                .padding(.vertical, 2)
                .background(Color(hex: score.colorHex), in: RoundedRectangle(cornerRadius: 4))
        }
    }

    private func novaBadge(_ nova: NOVAGroup) -> some View {
        HStack(spacing: 4) {
            Text(nova.emoji)
                .font(.caption)
            Text(nova.displayName)
                .font(.caption2)
                .foregroundStyle(Color(hex: nova.colorHex))
                .fontWeight(.medium)
        }
    }

    // MARK: - Nutrition Fetch

    private func searchNutrition(for name: String) async {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }

        isLoadingNutrition = true
        nutritionCache = await NutritionService.fetchNutrition(for: trimmed, in: modelContext)
        isLoadingNutrition = false
    }

    // MARK: - Helpers

    private var quantityStep: Double {
        switch ItemUnit(rawValue: item.unit) {
        case .kg, .lb, .L: return 0.5
        default:            return 1
        }
    }

    private var quantityDisplayText: String {
        item.quantity.formatted(.number.precision(.fractionLength(0...2)))
    }

    private var currencySymbol: String {
        CurrencyFormat.symbol
    }

    private var recurringIntervalBinding: Binding<RecurringInterval> {
        Binding(
            get: { item.recurringInterval ?? .weekly },
            set: { if !isReadOnly { item.recurringInterval = $0 } }
        )
    }
}

// MARK: - Preview

#Preview("Edit Item Sheet") {
    let item = ListItem(
        name: "Cheddar Cheese",
        emoji: "🧀",
        quantity: 2,
        unit: "each",
        category: .dairy,
        notes: "Get the mature kind",
        estimatedPrice: 4.50,
        isRecurring: true,
        recurringInterval: .weekly
    )
    return EditItemSheet(item: item, accentColor: .green)
        .modelContainer(for: ListItem.self, inMemory: true)
}
