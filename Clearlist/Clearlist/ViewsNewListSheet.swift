//
//  NewListSheet.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import SwiftUI
import Combine
import SwiftData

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
    /// Optional budget string — converted to Double on save.
    @State private var budgetText: String = ""

    init() {
        let type = ListType(rawValue: UserDefaults.standard.string(
            forKey: "clearlist.defaultListType") ?? "grocery") ?? .grocery
        let savedHex = UserDefaults.standard.string(forKey: "clearlist.defaultAccentHex") ?? ""
        let colorHex = savedHex.isEmpty ? AppTheme.defaultAccentHex(for: type) : savedHex
        _name            = State(initialValue: "")
        _selectedType    = State(initialValue: type)
        _selectedEmoji   = State(initialValue: type.defaultEmoji)
        _selectedColorHex = State(initialValue: colorHex)
    }

    @FocusState private var nameFieldFocused: Bool

    private var accentColor: Color { Color(hex: selectedColorHex) }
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
                        .font(.system(size: 34))
                }
                .overlay(alignment: .bottomTrailing) {
                    Image(systemName: "pencil.circle.fill")
                        .symbolRenderingMode(.palette)
                        .foregroundStyle(.white, accentColor)
                        .font(.system(size: 16))
                        .offset(x: 4, y: 4)
                }
            }
            .buttonStyle(.plain)
            .animation(.easeInOut(duration: 0.15), value: selectedColorHex)

            // Name field
            TextField("List name", text: $name)
                .font(.system(size: 18, weight: .medium))
                .focused($nameFieldFocused)
                .padding(.leading, 14)
                .padding(.trailing, 16)
                .padding(.vertical, 18)
                .frame(maxWidth: .infinity, minHeight: 60)
                .background(Color.secondarySystemBackground)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                .padding(.leading, 10)
        }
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
                            selectedColorHex = AppTheme.defaultAccentHex(for: type)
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
                        colorSwatch(hex: item.hex)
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
                Text("£")
                    .font(.system(size: 17, weight: .medium))
                    .foregroundStyle(.secondary)
                    .frame(width: 28, height: 28)
                    .background(accentColor.opacity(0.1), in: Circle())

                TextField("e.g. 80.00", text: $budgetText)
                    .font(.system(size: 16))
                    #if canImport(UIKit)
                    .keyboardType(.decimalPad)
                    #endif
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(Color.secondarySystemBackground,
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
                            .font(.system(size: 11))
                        Text("Suggested: £\(suggested, specifier: "%.0f")")
                            .font(.system(size: 12, weight: .medium))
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
                .font(.system(size: 12))
                .foregroundStyle(.tertiary)
        }
        .animation(.spring(duration: 0.3), value: suggestedBudget == nil)
        .animation(.spring(duration: 0.2), value: budgetText.isEmpty)
    }

    // MARK: Create Button

    private var createButton: some View {
        Button(action: createList) {
            HStack(spacing: 8) {
                Image(systemName: "plus")
                Text("Create List")
            }
            .accentButton(color: canCreate ? accentColor : Color.systemFill)
        }
        .disabled(!canCreate)
        .animation(.easeInOut(duration: 0.15), value: canCreate)
        .animation(.easeInOut(duration: 0.2), value: selectedColorHex)
    }

    // MARK: Subviews

    private func sheetSectionLabel(_ title: String) -> some View {
        Text(title)
            .font(.system(size: 13, weight: .semibold))
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .tracking(0.5)
    }

    @ViewBuilder
    private func colorSwatch(hex: String) -> some View {
        let isSelected = selectedColorHex == hex
        Button { selectedColorHex = hex } label: {
            Circle()
                .fill(Color(hex: hex))
                .frame(width: 34, height: 34)
                .overlay {
                    if isSelected {
                        Circle()
                            .strokeBorder(Color.primary.opacity(0.7), lineWidth: 2.5)
                            .padding(3)
                        Image(systemName: "checkmark")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundStyle(.white)
                    }
                }
        }
        .buttonStyle(.plain)
        .animation(.easeInOut(duration: 0.15), value: isSelected)
    }

    // MARK: Actions

    private func createList() {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let newList = ClearList(
            name: trimmed,
            emoji: selectedEmoji,
            listType: selectedType,
            accentColorHex: selectedColorHex
        )
        // Parse optional budget — ignore empty / non-numeric input
        let budgetValue = Double(budgetText.trimmingCharacters(in: .whitespaces))
        if let b = budgetValue, b > 0 {
            newList.budget = b
        }
        modelContext.insert(newList)
        dismiss()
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
                    .font(.system(size: 24))
                Text(type.displayName)
                    .font(.system(size: 11, weight: .medium))
                    .lineLimit(1)
                    .foregroundStyle(isSelected ? .white : .secondary)
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .fill(isSelected ? accentColor : Color.secondarySystemBackground)
            )
        }
        .buttonStyle(.plain)
        .animation(.easeInOut(duration: 0.15), value: isSelected)
        .animation(.easeInOut(duration: 0.15), value: accentColor)
    }
}

// MARK: - Previews

#Preview("New List Sheet") {
    NewListSheet()
        .modelContainer(.preview)
}
