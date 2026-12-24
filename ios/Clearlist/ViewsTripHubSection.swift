//
//  ViewsTripHubSection.swift
//  Clearlist
//
//  The trip hub (ClearList V2 P7-1, API_CONTRACT §18.5), shown only with the V2 shell on, at the top of the trip's own
//  screen (its overview, or its agenda when it has no stops): the next step, travellers and budget, overlaps, bookings
//  with their cancel-by dates, packing, where to stay and copying a finished trip. What it says is `TripHub`'s. A part
//  with nothing to say is left out. Words are OWNER REVIEW.
//
//  Identifiers: `trip-hub`, `trip-hub-next`, `trip-hub-facts`, `trip-hub-edit-facts`, `trip-hub-overlap`,
//  `trip-hub-booking-<name>`, `trip-hub-packing-<name>`, `trip-hub-add-packing`, `trip-hub-list-<name>`, `trip-hub-stay`,
//  `trip-hub-copy`; in the facts sheet `trip-travellers`, `trip-budget`, `trip-budget-currency`, `trip-facts-save`.
//

import SwiftData
import SwiftUI

struct TripHubSection: View {
    /// The screen's node: the hub shows only on the trip itself.
    let node: ClearList
    let lists: [ClearList]
    let access: TripAccess
    let actions: TripNodeActions
    /// Gives the screen's add bar the keyboard, for an idea; nil where the screen has no add bar.
    var addIdea: (() -> Void)?

    @AppStorage(V2Flags.shellKey) private var v2Stored = false

    var body: some View {
        if V2Flags.isShellOn(stored: v2Stored), node.parentListID == nil, node.isItinerary {
            TripHubCards(root: node, lists: lists, access: access, actions: actions, addIdea: addIdea)
        }
    }
}

private enum TripHubSheet: String, Identifiable {
    case facts, stay, copy
    var id: String { rawValue }
}

private struct TripHubCards: View {
    let root: ClearList
    let lists: [ClearList]
    let access: TripAccess
    let actions: TripNodeActions
    let addIdea: (() -> Void)?

    @Environment(\.modelContext) private var modelContext
    /// Only so the budget follows a personal bill as it changes.
    @Query private var localBills: [Bill]
    @State private var sheet: TripHubSheet?
    @State private var detailItem: ListItem?
    @State private var errorText: String?
    @State private var allPlaces = false

    private var accent: Color { Theme.current.listBaseColor(root.accentColorHex) }

    private var bills: [BillSnapshot] {
        TripBills.scope(of: root, in: lists).flatMap { BillStores.store(for: $0, context: modelContext).bills(listID: $0.id) }
    }

    var body: some View {
        let now = Date()
        let input = TripHubFacts.input(root, in: lists, bills: bills, now: now)
        let hub = TripHub.make(input)
        let bookings = TripHubText.bookings(input.plans ?? [])
        VStack(alignment: .leading, spacing: 10) {
            if let errorText {
                Text(errorText).appFont(size: 13).foregroundStyle(Color.warningText)
            }
            nextStep(hub, input: input)
            facts(hub)
            overlaps(hub)
            if hub.phase != "over" { gettingThere() }
            bookingList(bookings, hub: hub, now: input.now)
            packing()
            savedPlaces()
            planning(hub, days: TripTree.tripDays(rootID: root.id, in: lists))
        }
        .padding(.bottom, 12)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("trip-hub")
        .sheet(item: $sheet) { sheet in
            switch sheet {
            case .facts: TripFactsSheet(root: root)
            case .stay: StaySheet(rootID: root.id, canEdit: access.canEdit)
            case .copy: TripCopySheet(rootID: root.id)
            }
        }
        .sheet(item: $detailItem) { item in
            ItemDetailSheet(item: item, accentColor: accent, forceReadOnly: !access.canEdit)
        }
    }

    // MARK: Parts

    private func card<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            StyleSectionTitle(title: title)
            content()
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .styledCard()
    }

    private func line(_ text: String, secondary: Bool = true) -> some View {
        let theme = Theme.current
        return Text(text)
            .appFont(size: secondary ? 13 : 16)
            .foregroundStyle(secondary ? theme.textSecondary : theme.text)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func actionLabel(_ title: String, symbol: String) -> some View {
        Label(title, systemImage: symbol)
            .appFont(size: 15, weight: .semibold)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
    }

    private func item(_ id: String?) -> ListItem? {
        guard let id else { return nil }
        return TripTree.tree(rootID: root.id, in: lists).lazy.flatMap(TripPlanEdits.plans(of:))
            .first { TripHubFacts.id($0.id) == id }
    }

    // MARK: Next step

    @ViewBuilder private func nextStep(_ hub: TripHubResult, input: TripHubInput) -> some View {
        if let next = hub.next {
            let step = TripHubText.step(next, planName: input.plans?.first { $0.id == next.planID }?.name,
                                        clash: hub.overlaps.first, missing: hub.bookings.first { $0.planID == next.planID }?.missing ?? [])
            card("Next step") {
                Button { take(next) } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        line(step.title, secondary: false).fontWeight(.semibold)
                        line(step.detail)
                    }
                    .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .disabled(!canTake(next))
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("trip-hub-next")
            }
        }
    }

    private func canTake(_ step: TripHubStep) -> Bool {
        switch step.kind {
        case "copyTrip": true
        case "addDates": access.canEdit
        case "addPlan": false
        case "pack": !TripHubFacts.packingLists(root, in: lists).isEmpty
        default: step.planID != nil
        }
    }

    private func take(_ step: TripHubStep) {
        switch step.kind {
        case "copyTrip": sheet = .copy
        case "addDates": actions.editStop(root)
        case "pack": detailItem = TripHubFacts.packingLists(root, in: lists).flatMap(TripPlanEdits.plans(of:)).first { $0.isOpen }
        default: detailItem = item(step.planID)
        }
    }

    // MARK: Travellers and budget

    @ViewBuilder private func facts(_ hub: TripHubResult) -> some View {
        let travellers = root.tripTravellers
        if travellers != nil || !hub.spending.isEmpty || access.canEdit {
            card("Travellers and budget") {
                VStack(alignment: .leading, spacing: 2) {
                    if let travellers { line(TripHubText.travellers(travellers), secondary: false) }
                    ForEach(hub.spending, id: \.currency) { spending in
                        ForEach(TripHubText.spending(spending), id: \.self) { text in
                            Text(text)
                                .appFont(size: 13, weight: spending.over ? .semibold : .regular)
                                .foregroundStyle(spending.over ? Color.warningText : Theme.current.textSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                    }
                    if let note = TripHubText.unknownAmounts(hub.unknownAmounts), !hub.spending.isEmpty { line(note) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("trip-hub-facts")
                if access.canEdit {
                    Button { sheet = .facts } label: {
                        actionLabel(travellers == nil && root.tripBudget == nil ? "Add Travellers and Budget" : "Edit Travellers and Budget",
                                    symbol: "person.2")
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(Theme.current.accent)
                    .accessibilityIdentifier("trip-hub-edit-facts")
                }
            }
        }
    }

    // MARK: Overlaps

    @ViewBuilder private func overlaps(_ hub: TripHubResult) -> some View {
        if !hub.overlaps.isEmpty {
            card("Overlapping plans") {
                ForEach(hub.overlaps, id: \.planID) { clash in
                    Button { detailItem = item(clash.planID) } label: {
                        Label {
                            VStack(alignment: .leading, spacing: 2) {
                                line("\(clash.planName) and \(clash.otherName)", secondary: false)
                                line(TripHubText.day(clash.day))
                            }
                        } icon: {
                            Image(systemName: "exclamationmark.triangle").foregroundStyle(Color.warningText)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("Overlap on \(TripHubText.day(clash.day)): \(clash.planName) and \(clash.otherName)")
                    .accessibilityAddTraits(.isButton)
                    .accessibilityIdentifier("trip-hub-overlap")
                }
                if hub.moreOverlaps > 0 { line("And \(hub.moreOverlaps) more") }
            }
        }
    }

    // MARK: Getting there

    @ViewBuilder private func gettingThere() -> some View {
        let travel = TripTravel.make(TripHubFacts.travel(root, in: lists))
        if !travel.legs.isEmpty || !travel.early.isEmpty {
            card("Getting there") {
                ForEach(travel.legs, id: \.self.to) { leg in
                    line("No travel planned from \(leg.from) to \(leg.to) on \(TripHubText.day(leg.day)).", secondary: false)
                        .accessibilityIdentifier("trip-hub-leg")
                }
                ForEach(travel.early, id: \.arrivalID) { early in
                    Button { detailItem = item(early.stayID) } label: {
                        line("\(early.arrivalName) arrives at \(clock(early.arrival, early.stayID)), before check-in at \(clock(early.checkIn, early.stayID)) (\(early.stayName)).",
                             secondary: false)
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("trip-hub-early")
                }
            }
        }
    }

    /// A time as the stay's stop shows it.
    private func clock(_ epoch: Int, _ stayID: String) -> String {
        let zone = item(stayID)?.list.map { TripTree.zone(of: $0, in: lists) } ?? .current
        let minute = TripTime.minuteOfDay(epoch: epoch, zone: zone)
        return String(format: "%02d:%02d", minute / 60, minute % 60)
    }

    // MARK: Bookings

    @ViewBuilder private func bookingList(_ bookings: [TripHubText.Booking], hub: TripHubResult, now: Int) -> some View {
        if !bookings.isEmpty {
            card("Bookings") {
                ForEach(bookings) { booking in
                    let missing = TripHubText.missing(hub.bookings.first { $0.planID == booking.id }?.missing ?? [])
                    let cancelBy = booking.cancelled ? nil : TripHubText.cancelBy(booking.cancelBy, now: now)
                    let notes = [booking.cancelled ? "Cancelled" : nil, booking.day.map { TripHubText.day($0) }, cancelBy, missing]
                        .compactMap { $0 }
                    Button { detailItem = item(booking.id) } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            line(booking.name, secondary: false).strikethrough(booking.cancelled)
                            ForEach(notes, id: \.self) { line($0) }
                        }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(([booking.name] + notes).joined(separator: ", "))
                    .accessibilityAddTraits(.isButton)
                    .accessibilityIdentifier("trip-hub-booking-\(booking.name)")
                }
            }
        }
    }

    // MARK: Packing and other lists

    @ViewBuilder private func packing() -> some View {
        let checklists = TripTree.tree(rootID: root.id, in: lists).filter { TripHubFacts.isChecklist($0, of: root) }
        let packingIDs = Set(TripHubFacts.packingLists(root, in: lists).map(\.id))
        let canAdd = packingIDs.isEmpty && access.canShape && root.listType != .packing && TripTree.canAddChild(to: root, in: lists)
        if !checklists.isEmpty || canAdd {
            card("Packing and lists") {
                if let progress = TripHubFacts.packing(root, in: lists) {
                    line(TripHubText.packing(progress))
                    if progress.total > 0 {
                        ProgressView(value: Double(progress.total - progress.left), total: Double(progress.total))
                            .tint(accent)
                            .accessibilityHidden(true)
                    }
                }
                ForEach(checklists, id: \.id) { list in
                    NavigationLink {
                        Pushed { ListDetailView(list: list).countsAsPushedInDetail() }
                    } label: {
                        actionLabel("\(list.emoji) \(list.name)", symbol: "list.bullet")
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("trip-hub-\(packingIDs.contains(list.id) ? "packing" : "list")-\(list.name)")
                }
                if canAdd {
                    if root.isSharedRemotely { line(TripHubText.sharedNote) }
                    Button { addPacking() } label: { actionLabel("Add Packing List", symbol: "plus.circle") }
                        .buttonStyle(.plain)
                        .foregroundStyle(Theme.current.accent)
                        .accessibilityIdentifier("trip-hub-add-packing")
                }
            }
        }
    }

    private func addPacking() {
        errorText = nil
        do {
            if try TripPacking.addList(to: root, in: lists, context: modelContext) == nil {
                errorText = "Couldn't add a packing list to this trip."
            }
        } catch {
            errorText = "Couldn't save the packing list."
        }
    }

    // MARK: Saved places

    @ViewBuilder private func savedPlaces() -> some View {
        let places = SavedPlaces.rows(TripHubFacts.savedPlaces(root, in: lists))
        if !places.isEmpty {
            card("Saved places") {
                ForEach(places.prefix(allPlaces ? places.count : SavedPlaces.shown)) { place in
                    let detail = TripHubText.savedPlace(place)
                    Button { detailItem = item(place.id) } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            line(place.title, secondary: false)
                            line(detail)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("\(place.title), \(detail)")
                    .accessibilityAddTraits(.isButton)
                    .accessibilityIdentifier("trip-hub-place-\(place.title)")
                }
                if places.count > SavedPlaces.shown, !allPlaces {
                    Button { allPlaces = true } label: { actionLabel("Show All \(places.count) Places", symbol: "chevron.down") }
                        .buttonStyle(.plain)
                        .foregroundStyle(Theme.current.accent)
                        .accessibilityIdentifier("trip-hub-all-places")
                }
                if let addIdea {
                    Button { addIdea() } label: { actionLabel("Add an Idea", symbol: "lightbulb") }
                        .buttonStyle(.plain)
                        .foregroundStyle(Theme.current.accent)
                        .accessibilityIdentifier("trip-hub-add-idea")
                }
            }
        }
    }

    // MARK: Where to stay, and copying

    @ViewBuilder private func planning(_ hub: TripHubResult, days: [String]) -> some View {
        let stay = hub.phase != "over" && days.count >= 2 && (access.canEdit || StayDrafts.read(root) != StayDraft.Reading.none)
        if stay || hub.phase == "over" {
            card("Planning") {
                if stay {
                    Button { sheet = .stay } label: { actionLabel("Where to Stay", symbol: "bed.double") }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("trip-hub-stay")
                }
                if hub.phase == "over" {
                    Button { sheet = .copy } label: { actionLabel("Copy This Trip", symbol: "doc.on.doc") }
                        .buttonStyle(.plain)
                        .accessibilityIdentifier("trip-hub-copy")
                }
            }
            .foregroundStyle(Theme.current.accent)
        }
    }
}

// MARK: - Travellers and budget

private struct TripFactsSheet: View {
    let root: ClearList

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @State private var travellers = ""
    @State private var budget = ""
    @State private var currency = CurrencyFormat.currencyCode
    @State private var errorText: String?
    @State private var loaded = false

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    if root.isSharedRemotely {
                        Section { Text(TripHubText.sharedNote).appFont(size: 13) }
                    }
                    Section {
                        TextField("Number of people", text: $travellers)
                            #if canImport(UIKit)
                            .keyboardType(.numberPad)
                            #endif
                            .accessibilityLabel("Number of people travelling")
                            .accessibilityIdentifier("trip-travellers")
                    } header: {
                        StyleSectionTitle(title: "Travellers")
                    } footer: {
                        Text("Count everyone going, whether or not they use ClearList.").sectionNote()
                    }
                    Section {
                        TextField("No budget", text: $budget)
                            #if canImport(UIKit)
                            .keyboardType(.decimalPad)
                            #endif
                            .accessibilityLabel("Budget amount")
                            .accessibilityIdentifier("trip-budget")
                        NavigationLink {
                            Pushed { CurrencyPickerView(selection: $currency) }
                        } label: {
                            LabeledContent("Currency", value: CurrencyCatalog.summary(for: currency))
                        }
                        .accessibilityIdentifier("trip-budget-currency")
                    } header: {
                        StyleSectionTitle(title: "Budget")
                    }
                    if let errorText {
                        Section { Text(errorText).foregroundStyle(Color.warningText) }
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Travellers and Budget")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") { save() }.accessibilityIdentifier("trip-facts-save")
                }
            }
        }
        .appStyled()
        .onAppear {
            guard !loaded else { return }
            loaded = true
            travellers = root.tripTravellers.map(String.init) ?? ""
            if let money = root.tripBudget, let minor = money.minor, let code = money.currency {
                currency = code
                budget = MinorUnits.plain(minor, code: code)
            }
        }
    }

    private func save() {
        guard let people = TripHubText.typedTravellers(travellers) else { errorText = "Enter a number from 1 to 99."; return }
        guard let money = TripHubText.typedBudget(budget, currency: currency) else { errorText = "Enter an amount above zero."; return }
        // The budget first: nothing may be changed when it is refused.
        if money != root.tripBudget {
            root.tripBudget = money
            // Out of bounds is refused: say so rather than keep quiet.
            guard root.tripBudget == money else { errorText = "That amount is too large."; return }
        }
        if people != root.tripTravellers { root.tripTravellers = people }
        root.markAsUpdated()
        do {
            try modelContext.save()
            dismiss()
        } catch {
            modelContext.undoUnsaved()
            errorText = "Couldn't save."
        }
    }
}
