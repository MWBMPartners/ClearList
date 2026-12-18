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
    /// while another kind is picked, in case Trip is picked again; used only when a trip is made. F5 §1
    /// (docs/plans/designs/F5-trip-setup.md): two or more places make a stop each, sharing the days.
    @State private var tripPlaces: [Place] = []
    /// The place row Find a Place changes; nil adds a place.
    @State private var tripPlaceIndex: Int?
    @State private var tripRange = DateRangePick()
    @State private var showTripPlaceSearch = false
    @State private var showTripCalendar = false
    /// F7 §1 (docs/plans/designs/F7-suggest-dont-decide.md): the places' days the user set, by row. The others' are a
    /// suggestion, shared around them, until tapped.
    @State private var tripPins: [Int: (first: String, last: String)] = [:]
    /// The place row whose days' calendar is open, and its pick so far.
    @State private var tripShareRow: Int?
    @State private var tripShareDraft = DateRangePick()
    /// The sheet's first appearance: coming back from Find a Place (F2 §1.1) appears again, and mustn't bring the
    /// keyboard back over the When row's calendar.
    @State private var appeared = false
    @State private var showNewGroup = false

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
    /// What's drawn on `accentColor`, and the list's colour as text (`ListColors.onBase`, `.ink`).
    private var onAccentColor: Color { Theme.current.listColors(selectedColorHex).onBase }
    private var accentInk: Color { Theme.current.listColors(selectedColorHex).ink }
    private var canCreate: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
    /// The Trip kind with no template: Where and When show under the name.
    private var makesTrip: Bool { ListKind.matching(emoji: selectedEmoji)?.id == "trip" && chosenTemplate == nil }

    private let presetColors = AppTheme.presetColors
    /// The currency badge beside the budget field: it grows with its symbol, which grows with Dynamic Type.
    @ScaledMetric(relativeTo: .body) private var currencyBadge: CGFloat = 28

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
                        // A trip shows no budget anywhere (its spending is its bills), so it isn't asked for.
                        if !makesTrip { budgetSection }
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
                // A group holds several lists (docs/groups/DESIGN.md §5.3 2). OWNER REVIEW.
                ToolbarItem(placement: .primaryAction) {
                    Button { showNewGroup = true } label: { Label("New Group", systemImage: "folder.badge.plus") }
                        .accessibilityIdentifier("new-group")
                }
            }
            .sheet(isPresented: $showNewGroup) {
                NewGroupSheet { group in
                    onCreate(group)
                    dismiss()
                }
            }
            .onAppear {
                guard !appeared else { return }
                appeared = true
                nameFieldFocused = true
                suggestedBudget = AnalyticsService.suggestedBudget(in: modelContext)
            }
            .onChange(of: showTripPlaceSearch) { _, showing in
                // Back from Find a Place the name field takes the keyboard again, and Find a Place's search bar hangs
                // over Create List, which then takes no tap: the keyboard stays down once the pop has settled.
                guard !showing else { return }
                Task {
                    try? await Task.sleep(for: .milliseconds(400))
                    nameFieldFocused = false
                }
            }
            .navigationDestination(isPresented: $showTripPlaceSearch) {
                PlaceSearchView(initialQuery: tripPlaceQuery) { picked in pickTripPlace(picked) }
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
                .foregroundStyle(onAccentColor)
                .frame(width: 60, height: 60)
                .background(accentColor, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .animation(.easeInOut(duration: 0.15), value: selectedColorHex)
                .accessibilityHidden(true)

            // Name field
            TextField("List name", text: $name)
                .accessibilityIdentifier("new-list-name")
                .appFont(size: 18, weight: .medium)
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

    // MARK: Trip Rows (F2 §1.1, F5 §1)

    /// A trip's most places: one stop each under the trip, within a tree's list limit.
    private static let maxTripPlaces = TripLayout.maxLists - 1

    private var tripRows: some View {
        let theme = Theme.current
        let shares = tripShares
        return VStack(alignment: .leading, spacing: 8) {
            VStack(alignment: .leading, spacing: 0) {
                if tripPlaces.isEmpty {
                    Button { findTripPlace(at: nil) } label: {
                        tripRow(symbol: "mappin.and.ellipse", text: "Add a place", isSet: false)
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("Finds the trip's place")
                    .accessibilityIdentifier("new-trip-place")
                } else {
                    ForEach(Array(tripPlaces.enumerated()), id: \.offset) { index, place in
                        if index > 0 { Divider().padding(.leading, 50) }
                        tripPlaceRow(place, index: index, share: shares.indices.contains(index) ? shares[index] : nil)
                    }
                    if tripPlaces.count < Self.maxTripPlaces {
                        Divider().padding(.leading, 50)
                        Button { findTripPlace(at: nil) } label: {
                            tripRow(symbol: "plus.circle", text: "Add another place", isSet: false)
                        }
                        .buttonStyle(.plain)
                        .accessibilityHint("Adds a stop to the trip")
                        .accessibilityIdentifier("new-trip-place-add")
                    }
                }
                Divider().padding(.leading, 50)
                Button {
                    showTripCalendar.toggle()
                    tripShareRow = nil
                } label: {
                    tripRow(symbol: "calendar",
                            text: tripRange.saved.map { TripText.dayRange(first: $0.first, last: $0.last) } ?? "Add dates",
                            isSet: tripRange.saved != nil, chevron: showTripCalendar ? "chevron.up" : "chevron.down")
                }
                .buttonStyle(.plain)
                .accessibilityHint(showTripCalendar ? "Hides the calendar" : "Shows the calendar")
                .accessibilityIdentifier("new-trip-dates")
                if showTripCalendar {
                    // Local days on the phone's calendar; Create stores them at noon in the place's zone (as Trip Details).
                    RangeCalendar(pick: $tripRange, today: TripTime.localDate(Date(), zone: .autoupdatingCurrent),
                                  accent: accentColor, onAccent: onAccentColor)
                        .padding(.horizontal, 14)
                        .padding(.bottom, 8)
                }
            }
            .background(theme.field)
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            if tripPlaces.count >= 2 {
                Text("Each place becomes a stop, with the days shared between them.")
                    .font(.app(.footnote))
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 4)
                    .accessibilityIdentifier("new-trip-places-note")
                if !shares.isEmpty, activeTripPins.count < tripPlaces.count {
                    Text("Grey days are a suggestion. Tap them to set a place's own.")
                        .font(.app(.footnote))
                        .foregroundStyle(.secondary)
                        .padding(.horizontal, 4)
                        .accessibilityIdentifier("new-trip-days-note")
                }
            }
        }
    }

    /// A picked place: tap to change it, ✕ to remove it. The first keeps F2's identifiers; the second and later count
    /// from 2. With two or more places and dates, its share of the days shows under its name: grey and dashed while it
    /// is a suggestion (F7 §1), tinted once the user has set it; a tap opens its calendar.
    private func tripPlaceRow(_ place: Place, index: Int, share: (first: String, last: String)?) -> some View {
        let suffix = index == 0 ? "" : "-\(index + 1)"
        return VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                VStack(alignment: .leading, spacing: 0) {
                    Button { findTripPlace(at: index) } label: {
                        tripRow(symbol: "mappin.and.ellipse", text: place.name, isSet: true)
                    }
                    .buttonStyle(.plain)
                    .accessibilityHint("Changes the place")
                    .accessibilityIdentifier("new-trip-place" + suffix)
                    if let share {
                        tripShareChip(share, index: index, suffix: suffix)
                            .padding(.leading, 50)
                            .padding(.top, -8)
                            .padding(.bottom, 4)
                    }
                }
                Button { removeTripPlace(at: index) } label: {
                    Image(systemName: "xmark.circle.fill")
                        .foregroundStyle(.secondary)
                        .frame(width: 44, height: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Remove Place")
                .accessibilityIdentifier("new-trip-place-remove" + suffix)
                .padding(.trailing, 4)
            }
            if tripShareRow == index {
                let today = TripTime.localDate(Date(), zone: .autoupdatingCurrent)
                RangeCalendar(pick: tripShareBinding(index), today: today, accent: accentColor, onAccent: onAccentColor)
                    .padding(.horizontal, 14)
                    .padding(.bottom, 8)
                if activeTripPins[index] != nil {
                    Button("Use Suggested Days") {
                        tripPins[index] = nil
                        withAnimation { tripShareRow = nil }
                    }
                    .font(.app(.footnote))
                    .padding(.horizontal, 14)
                    .padding(.bottom, 10)
                    .accessibilityIdentifier("new-trip-place-days-reset" + suffix)
                }
            }
        }
    }

    /// F7 §1: a place's days, a suggestion until the user sets them.
    private func tripShareChip(_ share: (first: String, last: String), index: Int, suffix: String) -> some View {
        let pinned = activeTripPins[index] != nil
        let open = tripShareRow == index
        let text = TripText.dayRange(first: share.first, last: share.last)
        return Button {
            if open {
                withAnimation { tripShareRow = nil }
            } else {
                // A draft, as Add Stop's: one tap on a later day than its first moves its last day.
                tripShareDraft = DateRangePick(first: share.first, last: share.last, proposed: true)
                showTripCalendar = false
                withAnimation { tripShareRow = index }
            }
        } label: {
            HStack(spacing: 4) {
                Text(verbatim: text)
                Image(systemName: open ? "chevron.up" : "chevron.down")
                    .appFont(size: 10, weight: .semibold)
                    .accessibilityHidden(true)
            }
            .appFont(size: 13)
            .foregroundStyle(pinned ? accentInk : Theme.current.textSecondary)
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            .background {
                if pinned {
                    Capsule().fill(accentColor.opacity(0.12))
                } else {
                    Capsule().strokeBorder(Color.secondary.opacity(0.5), style: StrokeStyle(lineWidth: 1, dash: [3, 2]))
                }
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(verbatim: text))
        // Not by grey alone: VoiceOver says the days are a suggestion.
        .accessibilityValue(pinned ? Text(verbatim: "") : Text("Suggested"))
        .accessibilityHint(open ? "Hides the calendar" : "Changes the place's days")
        .accessibilityIdentifier("new-trip-place-days" + suffix)
    }

    /// The open calendar's pick. A whole range the user tapped is that place's own (F7 §1); the trip widens to hold it.
    private func tripShareBinding(_ index: Int) -> Binding<DateRangePick> {
        Binding(get: { tripShareDraft }, set: { pick in
            tripShareDraft = pick
            guard !pick.proposed, pick.last != nil, let days = pick.saved else { return }
            tripPins[index] = days
            if let trip = tripRange.saved, days.first < trip.first || days.last > trip.last {
                tripRange = DateRangePick(first: min(trip.first, days.first), last: max(trip.last, days.last))
            }
            withAnimation { tripShareRow = nil }
        })
    }

    /// Removes a place; the rows after it move up, and their own days with them.
    private func removeTripPlace(at index: Int) {
        guard tripPlaces.indices.contains(index) else { return }
        _ = tripPlaces.remove(at: index)
        var moved: [Int: (first: String, last: String)] = [:]
        for (row, days) in tripPins where row != index { moved[row > index ? row - 1 : row] = days }
        tripPins = moved
        tripShareRow = nil
    }

    /// Each place's share of the trip's days (F5 §1), once there are two places and dates: the user's own where set,
    /// the rest shared around them (F7 §1).
    private var tripShares: [(first: String, last: String)] {
        guard tripPlaces.count >= 2, let days = tripRange.saved else { return [] }
        return TripSplit.ranges(first: days.first, last: days.last, count: tripPlaces.count, pinned: activeTripPins)
    }

    /// The days the user set that still fit: inside the trip's days, on a row that's still there. Others are suggested
    /// again, and come back if the trip's days grow to hold them.
    private var activeTripPins: [Int: (first: String, last: String)] {
        guard let trip = tripRange.saved else { return [:] }
        return tripPins.filter { row, days in row < tripPlaces.count && trip.first <= days.first && days.last <= trip.last }
    }

    /// Find a Place starts on the place being changed, else (the first place) the typed name, else empty.
    private var tripPlaceQuery: String {
        if let index = tripPlaceIndex, tripPlaces.indices.contains(index) { return tripPlaces[index].name }
        return tripPlaces.isEmpty ? name.trimmingCharacters(in: .whitespacesAndNewlines) : ""
    }

    private func findTripPlace(at index: Int?) {
        tripPlaceIndex = index
        showTripPlaceSearch = true
    }

    /// Changes the row Find a Place was opened from, else adds a place. The calendar then opens if no days are set
    /// (F5 §1: one tap fewer).
    private func pickTripPlace(_ picked: Place) {
        if let index = tripPlaceIndex, tripPlaces.indices.contains(index) {
            tripPlaces[index] = picked
        } else if tripPlaces.count < Self.maxTripPlaces {
            tripPlaces.append(picked)
        }
        tripPlaceIndex = nil
        // Back from Find a Place with the keyboard down: its search bar hung over Create List, which then took no tap.
        nameFieldFocused = false
        if name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { name = picked.name }
        if tripRange.saved == nil { showTripCalendar = true }
        showTripPlaceSearch = false
    }

    private func tripRow(symbol: String, text: String, isSet: Bool, chevron: String? = nil) -> some View {
        HStack(spacing: 12) {
            Image(systemName: symbol)
                .font(.app(size: 17, weight: .medium))
                .foregroundStyle(accentColor)
                .frame(width: 24)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(text)
                    .appFont(size: 16)
                    .foregroundStyle(isSet ? Color.primary : Theme.current.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let chevron {
                Image(systemName: chevron)
                    .appFont(size: 13, weight: .semibold)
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
            sheetSectionLabel("Start from a Template")

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(templates, id: \.persistentModelID) { template in
                        let isSelected = selectedTemplate === template
                        let onTemplateColor = Theme.current.listColors(template.accentColorHex).onBase
                        Button { choose(template) } label: {
                            HStack(spacing: 6) {
                                Text(template.emoji)
                                VStack(alignment: .leading, spacing: 0) {
                                    Text(template.name)
                                        .appFont(size: 13, weight: .semibold)
                                        .lineLimit(1)
                                    Text("^[\(template.totalCount) item](inflect: true)")
                                        .appFont(size: 11)
                                        .foregroundStyle(isSelected ? onTemplateColor.opacity(0.85) : Theme.current.textSecondary)
                                }
                            }
                            .foregroundStyle(isSelected ? onTemplateColor : .primary)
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
                // Room for each circle's 44 pt tap target inside the scroll view, which takes no taps past its edge.
                .padding(.vertical, 5)
            }
        }
    }

    // MARK: Budget Section

    private var budgetSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            sheetSectionLabel("Budget (Optional)")

            HStack(spacing: 10) {
                // £ prefix badge
                Text(CurrencyFormat.symbol)
                    .appFont(size: 17, weight: .medium)
                    .foregroundStyle(.secondary)
                    .frame(width: currencyBadge, height: currencyBadge)
                    .background(accentColor.opacity(0.1), in: Circle())

                TextField("e.g. 80.00", text: $budgetText)
                    .appFont(size: 16)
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
                            .appFont(size: 11)
                        Text("Suggested: \((suggested).asCurrencyWhole)")
                            .appFont(size: 12, weight: .medium)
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

            Text("Shows your estimated spend against this at the top of the list and in Shopping Mode.")
                .appFont(size: 12)
                .foregroundStyle(.secondary)
        }
        .animation(.spring(duration: 0.3), value: suggestedBudget == nil)
        .animation(.spring(duration: 0.2), value: budgetText.isEmpty)
    }

    // MARK: Create Button

    private var createButton: some View {
        Button(action: createList) {
            HStack(spacing: 8) {
                Image(systemName: chosenTemplate == nil ? "plus" : "plus.square.on.square")
                if let template = chosenTemplate {
                    Text("Create with ^[\(template.totalCount) Item](inflect: true)")
                } else {
                    Text(makesTrip ? "Create Trip" : "Create List")
                }
            }
            .accentButton(color: accentColor)
        }
        .disabled(!canCreate)
        .accessibilityIdentifier("create-list")
        .animation(.easeInOut(duration: 0.15), value: canCreate)
        .animation(.easeInOut(duration: 0.2), value: selectedColorHex)
    }

    // MARK: Subviews

    private func sheetSectionLabel(_ title: String) -> some View {
        Text(title)
            .appFont(size: 13, weight: .semibold)
            .foregroundStyle(.secondary)
            .textCase(.uppercase)
            .tracking(0.5)
            .accessibilityAddTraits(.isHeader)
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
                .frame(minWidth: 44, minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        // The circles keep their 34 pt places 12 apart; each tap target reaches 5 pt past its circle.
        .padding(-5)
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
            if tripPlaces.count >= 2 {
                // F5 §1: the trip gets the whole range and no place; each place becomes a stop, as Add Stop makes one,
                // with its share of the days.
                if let days {
                    TripPlanEdits.saveDetails(newList, name: trimmed, place: nil, firstDay: days.first, lastDay: days.last,
                                              lists: [newList], in: modelContext)
                }
                // F7 §1: the days shown, the user's own where set.
                let shares = tripShares
                var tree = [newList]
                for (index, place) in tripPlaces.enumerated() {
                    let share = shares.indices.contains(index) ? shares[index] : nil
                    if let stop = TripTreeEdits.addStop(named: place.name, place: place, firstDay: share?.first,
                                                        lastDay: share?.last, under: newList, lists: tree, in: modelContext) {
                        tree.append(stop)
                    }
                }
                try? modelContext.save()   // as Add Stop saves its stop (a new trip is personal: nothing to push)
                // F8 §3 (docs/plans/designs/F8-suggestions-you-can-trust.md): each share kept as offered, or set by the
                // user, counted on this device only.
                if !shares.isEmpty {
                    let own = activeTripPins
                    for index in tripPlaces.indices { SuggestionTally.recordOnDevice(.tripDays, kept: own[index] == nil) }
                }
            } else if !tripPlaces.isEmpty || days != nil {
                TripPlanEdits.saveDetails(newList, name: trimmed, place: tripPlaces.first, firstDay: days?.first,
                                          lastDay: days?.last, lists: [newList], in: modelContext)
            }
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
        // Parse optional budget — ignore empty / non-numeric input. A trip never shows a budget (its section is
        // hidden), so one typed before choosing Trip isn't saved.
        if !makesTrip {
            let budgetValue = CurrencyFormat.parseInput(budgetText)
            newList.budget = (budgetValue ?? 0) > 0 ? budgetValue : nil
        }
        // F2 §1.2, F3 §17: whatever was made, its first add bar takes the keyboard once (a trip's agenda, any other
        // list's own screen).
        TripStart.markFresh(newList.id)
        dismiss()
        onCreate(newList)
    }
}

// MARK: - Previews

#Preview("New List Sheet") {
    NewListSheet { _ in }
        .modelContainer(.preview)
}
