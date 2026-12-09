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
    /// True once the user picks a kind (or a template). Until then the kind
    /// follows the name: "Sam's wedding" picks Wedding.
    @State private var kindManuallySet = false
    /// True once the colour comes from the user (Settings default accent, a swatch
    /// or a template). When false, the colour follows the selected type.
    @State private var colorManuallySet: Bool
    /// Optional budget string — converted to Double on save.
    @State private var budgetText: String = ""
    /// Template the new list copies its items from, if any.
    @State private var selectedTemplate: ClearList?
    /// F2 §1 (docs/plans/designs/F2-fewer-taps-itineraries.md): a trip's place and days, set before it exists. Kept
    /// while another kind is picked, in case Trip is picked again; used only when a trip is made.
    @State private var tripPlace: Place?
    @State private var tripRange = DateRangePick()
    @State private var showTripPlaceSearch = false
    @State private var showTripCalendar = false
    /// The sheet's first appearance: coming back from Find a Place (F2 §1.1) appears again, and mustn't bring the
    /// keyboard back over the When row's calendar.
    @State private var appeared = false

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
        let kind = ListKind.standard(for: type)
        let colorHex = savedHex.isEmpty ? kind.colorHex : savedHex
        _name            = State(initialValue: "")
        _selectedType    = State(initialValue: kind.type)
        _selectedEmoji   = State(initialValue: kind.emoji)
        _selectedColorHex = State(initialValue: colorHex)
        _colorManuallySet = State(initialValue: !savedHex.isEmpty)
    }

    @FocusState private var nameFieldFocused: Bool

    /// The chosen colour as this style draws it (Ledger: its ink).
    private var accentColor: Color { Theme.current.listBaseColor(selectedColorHex) }
    private var canCreate: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
    /// The Trip kind with no template: Where and When show under the name.
    private var makesTrip: Bool { ListKind.matching(emoji: selectedEmoji)?.id == "trip" && chosenTemplate == nil }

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
                        VStack(alignment: .leading, spacing: 12) {
                            nameRow
                            if makesTrip { tripRows }
                        }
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
                    BarButton("Cancel", systemImage: "xmark") { dismiss() }
                        .foregroundStyle(.secondary)
                }
            }
            .onAppear {
                guard !appeared else { return }
                appeared = true
                nameFieldFocused = true
                suggestedBudget = AnalyticsService.suggestedBudget(in: modelContext)
            }
            .navigationDestination(isPresented: $showTripPlaceSearch) {
                PlaceSearchView(initialQuery: tripPlace?.name ?? name.trimmingCharacters(in: .whitespacesAndNewlines)) { picked in
                    tripPlace = picked
                    if name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { name = picked.name }
                    showTripPlaceSearch = false
                }
            }
            // A chosen template that sync deletes must not be read again.
            .onReceive(NotificationCenter.default.publisher(for: ModelContext.didSave).receive(on: RunLoop.main)) { _ in
                dropDeletedTemplate()
            }
        }
        .presentationDetents([.fraction(0.68), .large])
        .presentationDragIndicator(.visible)
    }

    // MARK: Name Row

    private var nameRow: some View {
        HStack(spacing: 0) {
            // The list's icon, from its kind below
            Image(systemName: ListIcon.symbol(for: selectedEmoji, type: selectedType))
                .font(.app(size: 26, weight: .semibold))
                .foregroundStyle(Theme.current.onListColor)
                .frame(width: 60, height: 60)
                .background(accentColor, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .animation(.easeInOut(duration: 0.15), value: selectedColorHex)
                .accessibilityHidden(true)

            // Name field
            TextField("List name", text: $name)
                .accessibilityIdentifier("new-list-name")
                .font(.app(size: 18, weight: .medium))
                .focused($nameFieldFocused)
                .onChange(of: name) { suggestKind() }
                // Return creates the list, as Create does (F3 §4); on a Trip it only closes the keyboard,
                // because Where and When are below.
                .submitLabel(makesTrip ? .done : .go)
                .onSubmit { if !makesTrip { createList() } }
                .padding(.leading, 14)
                .padding(.trailing, 16)
                .padding(.vertical, 18)
                .frame(maxWidth: .infinity, minHeight: 60)
                .background(Theme.current.field)
                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                .padding(.leading, 10)
        }
    }

    // MARK: Trip Rows (F2 §1.1)

    private var tripRows: some View {
        let theme = Theme.current
        return VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                Button { showTripPlaceSearch = true } label: {
                    tripRow(symbol: "mappin.and.ellipse", text: tripPlace?.name ?? "Add a place", isSet: tripPlace != nil)
                }
                .buttonStyle(.plain)
                .accessibilityHint("Finds the trip's place")
                .accessibilityIdentifier("new-trip-place")
                if tripPlace != nil {
                    Button { tripPlace = nil } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(.secondary)
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Remove Place")
                    .accessibilityIdentifier("new-trip-place-remove")
                    .padding(.trailing, 4)
                }
            }
            Divider().padding(.leading, 50)
            Button { showTripCalendar.toggle() } label: {
                tripRow(symbol: "calendar",
                        text: tripRange.saved.map { TripText.dayRange(first: $0.first, last: $0.last) } ?? "Add dates",
                        isSet: tripRange.saved != nil, chevron: showTripCalendar ? "chevron.up" : "chevron.down")
            }
            .buttonStyle(.plain)
            .accessibilityHint(showTripCalendar ? "Hides the calendar" : "Shows the calendar")
            .accessibilityIdentifier("new-trip-dates")
            if showTripCalendar {
                // Local days on the phone's calendar; Create stores them at noon in the place's zone (as Trip Details).
                RangeCalendar(pick: $tripRange, today: TripTime.localDate(Date(), zone: .autoupdatingCurrent), accent: accentColor)
                    .padding(.horizontal, 14)
                    .padding(.bottom, 8)
            }
        }
        .background(theme.field)
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private func tripRow(symbol: String, text: String, isSet: Bool, chevron: String? = nil) -> some View {
        HStack(spacing: 12) {
            Image(systemName: symbol)
                .font(.app(size: 17, weight: .medium))
                .foregroundStyle(accentColor)
                .frame(width: 24)
                .accessibilityHidden(true)
            Text(text)
                .font(.app(size: 16))
                .foregroundStyle(isSet ? Color.primary : Color.secondary)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            if let chevron {
                Image(systemName: chevron)
                    .font(.app(size: 13, weight: .semibold))
                    .foregroundStyle(.tertiary)
                    .accessibilityHidden(true)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 12)
        .frame(minHeight: 52)
        .contentShape(Rectangle())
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
                                    .fill(isSelected ? Theme.current.listBaseColor(template.accentColorHex) : Theme.current.field)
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
        kindManuallySet = true
        budgetText = template.budget.map { String(format: "%.2f", $0) } ?? ""
    }

    // MARK: Type Section

    private var typeSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            sheetSectionLabel("Type")
            ListKindPicker(selectedEmoji: selectedEmoji, tint: accentColor) { apply($0, manually: true) }
        }
    }

    /// Takes a kind's icon, behaviour and (unless the user chose one) colour.
    private func apply(_ kind: ListKind, manually: Bool) {
        selectedEmoji = kind.emoji
        selectedType = kind.type
        if manually { kindManuallySet = true }
        if !colorManuallySet { selectedColorHex = kind.colorHex }
    }

    /// Follows the name until a kind is picked: "Sam's wedding" picks Wedding.
    private func suggestKind() {
        guard !kindManuallySet, let kind = ListKind.suggested(forName: name),
              kind != ListKind.matching(emoji: selectedEmoji) else { return }
        apply(kind, manually: false)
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
            .opacity(canCreate ? 1 : 0.5)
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
        } else if ListKind.matching(emoji: selectedEmoji)?.id == "trip" {
            // The Trip kind makes an itinerary (M5 design 6.2): stops, days and plans instead of items.
            newList = TripTreeEdits.newTrip(named: trimmed, emoji: selectedEmoji, listType: selectedType,
                                            accentColorHex: selectedColorHex, in: modelContext)
            // F2 §1.2: the place and days through Trip Details' own edit (zones, noon storage and bounds alike), and the
            // first add bar takes the keyboard.
            let days = tripRange.saved
            if tripPlace != nil || days != nil {
                TripPlanEdits.saveDetails(newList, name: trimmed, place: tripPlace, firstDay: days?.first, lastDay: days?.last,
                                          lists: [newList], in: modelContext)
            }
            TripStart.markFresh(newList.id)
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

// MARK: - Previews

#Preview("New List Sheet") {
    NewListSheet { _ in }
        .modelContainer(.preview)
}
