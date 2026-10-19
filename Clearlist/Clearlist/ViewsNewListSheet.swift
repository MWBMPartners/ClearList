//
//  NewListSheet.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import SwiftData
import Combine

// MARK: - New List Sheet

struct NewListSheet: View {
    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss

    @State private var name: String
    @State private var selectedEmoji: String
    @State private var selectedType: ListType
    @State private var selectedColorHex: String
    @State private var showEmojiPicker = false
    /// Tracks whether the user manually chose an emoji via the picker.
    /// When false, the emoji auto-updates with the selected type.
    @State private var emojiManuallySet = false
    /// True once the colour comes from the user (Settings default accent, a swatch
    /// or a template). When false, the colour follows the selected type.
    @State private var colorManuallySet: Bool
    /// Optional budget string — converted to Double on save.
    @State private var budgetText: String = ""
    /// Template the new list copies its items from, if any.
    @State private var selectedTemplate: ClearList?

    @Query(
        filter: #Predicate<ClearList> { $0.isArchived == false && $0.isTemplate == true },
        sort: \ClearList.name
    ) private var storedTemplates: [ClearList]
    private var templates: [ClearList] { storedTemplates.filter { $0.isVisibleToCurrentAccount } }

    /// Receives the created list, to open it.
    private let onCreate: (ClearList) -> Void

    init(onCreate: @escaping (ClearList) -> Void) {
        self.onCreate = onCreate
        let type = ListType(rawValue: UserDefaults.standard.string(
            forKey: "clearlist.defaultListType") ?? "grocery") ?? .grocery
        let savedHex = UserDefaults.standard.string(forKey: "clearlist.defaultAccentHex") ?? ""
        let colorHex = savedHex.isEmpty ? AppTheme.defaultAccentHex(for: type) : savedHex
        _name            = State(initialValue: "")
        _selectedType    = State(initialValue: type)
        _selectedEmoji   = State(initialValue: type.defaultEmoji)
        _selectedColorHex = State(initialValue: colorHex)
        _colorManuallySet = State(initialValue: !savedHex.isEmpty)
    }

    @FocusState private var nameFieldFocused: Bool

    /// The chosen colour as this style draws it (Ledger: its ink).
    private var accentColor: Color { Theme.current.listColors(selectedColorHex).base }
    private var canCreate: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private let presetColors = AppTheme.presetColors

    /// Suggested budget derived from the last 5 receipts — computed once on appear.
    @State private var suggestedBudget: Double? = nil

    // MARK: Body

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                // ── Scrollable form area ─────────────────────────────────
                ScrollView {
                    VStack(alignment: .leading, spacing: 28) {
                        if !templates.isEmpty {
                            templateSection
                        }
                        nameRow
                        typeSection
                        colorSection
                        budgetSection
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 28)
                    .padding(.bottom, 20)
                }
                .scrollIndicators(.hidden)

                Divider()

                // ── Prominent create button ──────────────────────────────
                createButton
                    .padding(.horizontal, 20)
                    .padding(.top, 14)
                    .padding(.bottom, 32)
            }
            .navigationTitle("New List")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            .keyboardDoneButton()
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") { dismiss() }
                        .foregroundStyle(.secondary)
                }
            }
            .onAppear {
                nameFieldFocused = true
                suggestedBudget = AnalyticsService.suggestedBudget(in: modelContext)
            }
            // A chosen template that sync deletes must not be read again.
            .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
                dropDeletedTemplate()
            }
            .sheet(isPresented: $showEmojiPicker) {
                EmojiPickerSheet(selectedEmoji: $selectedEmoji)
                    .onChange(of: selectedEmoji) {
                        emojiManuallySet = true
                    }
            }
        }
        .presentationDetents([.fraction(0.68), .large])
        .presentationDragIndicator(.visible)
    }

    // MARK: Name Row

    private var nameRow: some View {
        HStack(spacing: 0) {
            // Tappable emoji badge
            Button {
                nameFieldFocused = false
                showEmojiPicker = true
            } label: {
                ZStack {
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(accentColor.opacity(0.14))
                        .frame(width: 60, height: 60)
                    Text(selectedEmoji)
                        .font(.app(size: 34))
                }
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: "pencil.circle.fill")
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, accentColor)
                        .font(.app(size: 16))
                        .offset(x: 4, y: 4)
                }
            }
            .buttonStyle(.plain)
            .animation(.easeInOut(duration: 0.15), value: selectedColorHex)
            .accessibilityLabel("Choose emoji")
            .accessibilityValue(selectedEmoji)

            // Name field
            TextField("List name", text: $name)
                .accessibilityIdentifier("new-list-name")
                .font(.app(size: 18, weight: .medium))
                .focused($nameFieldFocused)
                .padding(.leading, 14)
                .padding(.trailing, 16)
                .padding(.vertical, 18)
                .frame(maxWidth: .infinity, minHeight: 60)
                .background(Theme.current.field)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                .padding(.leading, 10)
        }
    }

    // MARK: Template Section

    private var templateSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            sheetSectionLabel("Start from a template")

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(templates, id: \.persistentModelID) { template in
                        let isSelected = selectedTemplate === template
                        Button { choose(template) } label: {
                            HStack(spacing: 6) {
                                Text(template.emoji)
                                VStack(alignment: .leading, spacing: 0) {
                                    Text(template.name)
                                        .font(.app(size: 13, weight: .semibold))
                                        .lineLimit(1)
                                    Text("\(template.totalCount) item\(template.totalCount == 1 ? "" : "s")")
                                        .font(.app(size: 11))
                                        .foregroundStyle(isSelected ? Theme.current.onListColor.opacity(0.85) : .secondary)
                                }
                            }
                            .foregroundStyle(isSelected ? Theme.current.onListColor : .primary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .fill(isSelected ? Color(hex: template.accentColorHex) : Theme.current.field)
                            )
                        }
                        .buttonStyle(.plain)
                        .accessibilityAddTraits(isSelected ? .isSelected : [])
                    }
                }
                .padding(.horizontal, 2)
                .padding(.vertical, 4)
            }
        }
        .animation(.easeInOut(duration: 0.15), value: selectedTemplate.map(ObjectIdentifier.init))
    }

    private func choose(_ template: ClearList) {
        if selectedTemplate === template {
            selectedTemplate = nil
            return
        }
        selectedTemplate = template
        name = template.name
        selectedType = template.listType
        selectedEmoji = template.emoji
        selectedColorHex = template.accentColorHex
        colorManuallySet = true
        emojiManuallySet = true
        budgetText = template.budget.map { String(format: "%.2f", $0) } ?? ""
    }

    // MARK: Type Section

    private var typeSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            sheetSectionLabel("Type")

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(ListType.allCases) { type in
                        ListTypeChip(
                            type: type,
                            isSelected: selectedType == type,
                            accentColor: accentColor
                        ) {
                            selectedType = type
                            if !colorManuallySet {
                                selectedColorHex = AppTheme.defaultAccentHex(for: type)
                            }
                            if !emojiManuallySet {
                                selectedEmoji = type.defaultEmoji
                            }
                        }
                    }
                }
                .padding(.horizontal, 2)
                .padding(.vertical, 4)
            }
        }
    }

    // MARK: Color Section

    private var colorSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            sheetSectionLabel("Colour")

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 12) {
                    ForEach(presetColors, id: \.hex) { item in
                        colorSwatch(hex: item.hex, name: item.label)
                    }
                }
                .padding(.horizontal, 2)
                .padding(.vertical, 4)
            }
        }
    }

    // MARK: Budget Section

    private var budgetSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            sheetSectionLabel("Budget (optional)")

            HStack(spacing: 10) {
                // £ prefix badge
                Text(CurrencyFormat.symbol)
                    .font(.app(size: 17, weight: .medium))
                    .foregroundStyle(.secondary)
                    .frame(width: 28, height: 28)
                    .background(accentColor.opacity(0.1), in: Circle())

                TextField("e.g. 80.00", text: $budgetText)
                    .font(.app(size: 16))
                    #if canImport(UIKit)
                    .keyboardType(.decimalPad)
                    #endif
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(Theme.current.field,
                                in: RoundedRectangle(cornerRadius: 10, style: .continuous))
            }

            // Smart suggestion pill — shown when there's enough receipt history
            // and the field is still empty
            if let suggested = suggestedBudget, budgetText.isEmpty {
                Button {
                    budgetText = String(format: "%.2f", suggested)
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "sparkles")
                            .font(.app(size: 11))
                        Text("Suggested: \((suggested).asCurrencyWhole)")
                            .font(.app(size: 12, weight: .medium))
                    }
                    .foregroundStyle(accentColor)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 5)
                    .background(accentColor.opacity(0.1),
                                in: Capsule())
                }
                .buttonStyle(.plain)
                .transition(.scale(scale: 0.9).combined(with: .opacity))
            }

            Text("When set, a spend-vs-budget bar appears on your list card.")
                .font(.app(size: 12))
                .foregroundStyle(.tertiary)
        }
        .animation(.spring(duration: 0.3), value: suggestedBudget == nil)
        .animation(.spring(duration: 0.2), value: budgetText.isEmpty)
    }

    // MARK: Create Button

    private var createButton: some View {
        Button(action: createList) {
            HStack(spacing: 8) {
                Image(systemName: chosenTemplate == nil ? "plus" : "plus.square.on.square")
                Text(chosenTemplate.map { "Create with \($0.totalCount) Item\($0.totalCount == 1 ? "" : "s")" } ?? "Create List")
            }
            .accentButton(color: canCreate ? accentColor : Color.systemFill)
        }
        .disabled(!canCreate)
        .accessibilityIdentifier("create-list")
        .animation(.easeInOut(duration: 0.15), value: canCreate)
        .animation(.easeInOut(duration: 0.2), value: selectedColorHex)
    }

    // MARK: Subviews

    private func sheetSectionLabel(_ title: String) -> some View {
        Text(title)
            .font(.app(size: 13, weight: .semibold))
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .tracking(0.5)
    }

    @ViewBuilder
    private func colorSwatch(hex: String, name: String) -> some View {
        let isSelected = selectedColorHex == hex
        Button {
            selectedColorHex = hex
            colorManuallySet = true
        } label: {
            Circle()
                .fill(Color(hex: hex))
                .frame(width: 34, height: 34)
                .overlay {
                    if isSelected {
                        Circle()
                            .strokeBorder(Color.primary.opacity(0.7), lineWidth: 2.5)
                            .padding(3)
                        Image(systemName: "checkmark")
                            .font(.app(size: 11, weight: .bold))
                            .foregroundStyle(.white)
                    }
                }
        }
        .buttonStyle(.plain)
        .animation(.easeInOut(duration: 0.15), value: isSelected)
        .accessibilityLabel(name)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    // MARK: Actions

    /// The chosen template while it still exists: renders can run between a
    /// sync deletion and `dropDeletedTemplate`.
    private var chosenTemplate: ClearList? {
        selectedTemplate.flatMap { ListViewSafety.isAvailable($0, in: modelContext) ? $0 : nil }
    }

    /// Forgets a chosen template that has since been deleted (true if it did);
    /// the button then reads "Create List" again.
    @discardableResult
    private func dropDeletedTemplate() -> Bool {
        guard let template = selectedTemplate, !ListViewSafety.isAvailable(template, in: modelContext) else { return false }
        selectedTemplate = nil
        return true
    }

    private func createList() {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !dropDeletedTemplate() else { return }
        let newList: ClearList
        if let selectedTemplate {
            newList = ListTemplates.startList(from: selectedTemplate, named: trimmed, in: modelContext)
            newList.emoji = selectedEmoji
            newList.listType = selectedType
            newList.accentColorHex = selectedColorHex
        } else {
            newList = ClearList(
                name: trimmed,
                emoji: selectedEmoji,
                listType: selectedType,
                accentColorHex: selectedColorHex
            )
            AccountDataMigration.bindNewPersonalList(newList)
            modelContext.insert(newList)
        }
        // Parse optional budget — ignore empty / non-numeric input
        let budgetValue = CurrencyFormat.parseInput(budgetText)
        newList.budget = (budgetValue ?? 0) > 0 ? budgetValue : nil
        dismiss()
        onCreate(newList)
    }
}

// MARK: - List Type Chip

private struct ListTypeChip: View {
    let type: ListType
    let isSelected: Bool
    let accentColor: Color
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 5) {
                Text(type.defaultEmoji)
                    .font(.app(size: 24))
                Text(type.displayName)
                    .font(.app(size: 11, weight: .medium))
                    .lineLimit(1)
                    .foregroundStyle(isSelected ? Theme.current.onListColor : .secondary)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(isSelected ? accentColor : Theme.current.field)
            )
        }
        .buttonStyle(.plain)
        .animation(.easeInOut(duration: 0.15), value: isSelected)
        .animation(.easeInOut(duration: 0.15), value: accentColor)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}

// MARK: - Previews

#Preview("New List Sheet") {
    NewListSheet { _ in }
        .modelContainer(.preview)
}
