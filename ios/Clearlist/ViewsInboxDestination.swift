//
//  ViewsInboxDestination.swift
//  Clearlist
//
//  Where a Smart Inbox item is saved (ClearList V2; API_CONTRACT §15, A10, F7 "suggest, don't decide"): the item's type
//  and who it is from, the suggested place with one reason (a dashed card that says "Suggested", never grey alone), one
//  tap to accept it, a picker to change it, and what became of a choice. Nothing here shows unless ClearList V2 is on
//  and the server offers choosing, or the item already has a choice.
//
//  Identifiers (`<id>` is the lower-case action id): `inbox-type-<id>`, `inbox-provider-<id>`, `inbox-asked-again-<id>`,
//  `inbox-suggestion-<id>`, `inbox-reason-<id>`, `inbox-save-to-<id>`, `inbox-change-<id>`, `inbox-new-list-<id>`, `inbox-saved-to-<id>`,
//  `inbox-calendar-status-<id>`, `inbox-add-calendar-<id>`, `inbox-not-now-<id>`, `inbox-finish-here-<id>`,
//  `inbox-calendar-stays-<id>`; in the picker `inbox-picker`, `inbox-picker-calendar`, `inbox-picker-none`,
//  `inbox-picker-new-trip`, `inbox-picker-new-list`, `inbox-picker-list-name`, `inbox-picker-place-<list id>`, `inbox-picker-save`, `inbox-picker-cancel`.
//

import SwiftUI

// MARK: - Proposed

/// A proposed item whose place the person chooses.
struct InboxChooserView<Extra: View>: View {
    let action: InboxActionRow
    let store: InboxStore
    let details: InboxJSON?
    let ruleNote: String?
    /// A place the person has picked already.
    var start: Destination?
    @Binding var working: Bool
    /// The person's corrections in the shape `inbox_choose` takes, or nil; throws when a field isn't valid.
    let correction: () throws -> InboxJSON?
    let finished: (InboxStore.ChoiceOutcome) -> Void
    /// The row's other buttons (Edit, Dismiss).
    @ViewBuilder let extra: Extra

    @State private var model: InboxChoiceModel?
    /// What the person picked: a suggestion never replaces it.
    @State private var picked: Picked?
    @State private var showPicker = false
    @State private var picksNewList = false
    /// What the calendar already holds at the time, while the calendar is part of the place shown.
    @State private var notices: [InboxCalendarNotice] = []
    @Environment(\.scenePhase) private var scenePhase

    struct Picked: Equatable { var destination: Destination; var inGroup: UUID? }

    private var id: String { action.id.uuidString.lowercased() }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if let model {
                header(model)
                if let again = action.handedBack {
                    Text(InboxDestinationText.askedAgain(again.reason))
                        .appFont(size: 13)
                        .foregroundStyle(Color.warningText)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("inbox-asked-again-\(id)")
                }
                if let shown = picked?.destination ?? model.offered { card(shown, model) }
                // Two rows at most when they don't fit on one, so a second item isn't pushed far down.
                VStack(alignment: .leading, spacing: 8) {
                    AdaptiveButtons { primary(model) }
                    AdaptiveButtons { extra }
                }
                .disabled(working)
            } else {
                extra
            }
        }
        .task(id: "\(action.version) \(store.levels.count) \(store.learningRevision)") { load() }
        .task(id: "\(action.version) \(showsCalendar) \(store.calendarRevision) \(scenePhase == .active)") {
            notices = showsCalendar ? await store.calendarNotices(for: action) : []
        }
        .sheet(isPresented: $showPicker) {
            if let model {
                InboxDestinationPicker(model: model, start: picksNewList ? InboxChoiceModel.newList : picked?.destination ?? model.offered) { destination, name in
                    if let name { make(name, calendar: destination.calendar); return }
                    picked = Picked(destination: destination)
                    Task { await save(destination, inGroup: nil) }
                }
            }
        }
    }

    private var showsCalendar: Bool { (picked?.destination ?? model?.suggestion?.destination)?.calendar == true }

    private func load() {
        let made = InboxChoiceModel.make(action: action, store: store, details: details)
        model = made
        // A choice that didn't go through is still theirs.
        if picked == nil, let again = action.handedBack, again.reason == "cancelled" || again.reason == "failed" {
            picked = Picked(destination: again.destination)
        }
        if picked == nil, let start { picked = Picked(destination: start) }
    }

    @ViewBuilder
    private func header(_ model: InboxChoiceModel) -> some View {
        // A thing of any kind says what it is in its own details.
        if action.kind == "item.save" { EmptyView() } else { typeHeader(model) }
    }

    @ViewBuilder
    private func typeHeader(_ model: InboxChoiceModel) -> some View {
        Text(InboxDestinationText.typeLabel(model.details?.type ?? store.itemType(of: action), subtype: model.details?.subtype))
            .appFont(size: 15, weight: .semibold)
            .accessibilityIdentifier("inbox-type-\(id)")
        if let details = model.details {
            if let line = InboxDestinationText.providerLine(details) {
                note(line).accessibilityIdentifier("inbox-provider-\(id)")
            }
            if let line = InboxDestinationText.cancelByLine(details) { note(line) }
        }
    }

    private func note(_ text: String) -> some View {
        Text(text)
            .appFont(size: 13)
            .foregroundStyle(.secondary)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func card(_ destination: Destination, _ model: InboxChoiceModel) -> some View {
        let theme = Theme.current
        let suggested = picked == nil
        let reason = suggested ? destination.kind == "newList" ? InboxDestinationText.noneFits : InboxDestinationText.oneReason(match: action.match, ruleNote: ruleNote,
                                                                suggestion: model.suggestion, shape: model.shape) : nil
        let basis = suggested ? basisWords(destination, model) : nil
        return VStack(alignment: .leading, spacing: 4) {
            Label(suggested ? "Suggested" : "Your choice", systemImage: suggested ? "sparkles" : "checkmark.circle")
                .appFont(size: 12, weight: .semibold)
                .foregroundStyle(.secondary)
            Text(model.title(destination))
                .appFont(size: 17, weight: .semibold)
                .fixedSize(horizontal: false, vertical: true)
            if let reason { note(reason).accessibilityIdentifier("inbox-reason-\(id)") }
            if let basis { note(InboxBasisText.line(basis)).accessibilityIdentifier("inbox-basis-\(id)") }
            if destination.calendar { InboxCalendarLines(notices: notices, store: store, id: id) }
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .overlay {
            RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
                .strokeBorder(Color.secondary, style: StrokeStyle(lineWidth: 1, dash: suggested ? [5, 4] : []))
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("inbox-suggestion-\(id)")
    }

    /// The item's own words the shown reason rests on.
    private func basisWords(_ destination: Destination, _ model: InboxChoiceModel) -> String? {
        guard let suggestion = model.suggestion, suggestion.destination == destination else { return nil }
        let match = action.match
        let origin = match?["rule"]?["origin"]?.string
        // The same order as the one reason shown (`oneReason`).
        let ruled = (origin == "explicit" || (origin == "learned" && suggestion.reason != "learned")) && ruleNote != nil
        let plan = action.plansPayload["plans"]?.array?.first
        let start = model.details?.shapeInput?.start
        let provider = model.details?.provider.map(InboxDestinationText.providerName)
        return InboxBasisText.words(InboxBasisInput(
            reason: ruled ? "rule" : suggestion.reason, by: suggestion.by, field: suggestion.field,
            title: plan?["title"]?.string ?? action.payload["title"]?.string, place: plan?["place"]?.string,
            sender: provider ?? store.sender(of: action),
            date: start?.date.flatMap(InboxDestinationText.day), time: start?.time, ruleLabel: match?["rule"]?["label"]?.string,
            quotes: model.details?.quotes[id]))
    }

    @ViewBuilder
    private func primary(_ model: InboxChoiceModel) -> some View {
        let change = Button("Change…") { pick() }
            .buttonStyle(.bordered)
            .frame(minHeight: 44)
            .accessibilityIdentifier("inbox-change-\(id)")
        if picked == nil, let name = model.newListName {
            Button("Make New List") { make(name) }
                .buttonStyle(.bordered)
                .frame(minHeight: 44)
                .accessibilityLabel("Make new list \u{201C}\(name)\u{201D} and save to it")
                .accessibilityIdentifier("inbox-save-to-\(id)")
            change
        } else if let destination = picked?.destination ?? model.suggestion?.destination {
            let accept = Button(destination.kind == "newTrip" ? "Make New Trip" : "Save") {
                Task { await save(destination, inGroup: picked?.inGroup) }
            }
            .frame(minHeight: 44)
            .accessibilityLabel("\(destination.kind == "newTrip" ? "Make new trip" : "Save") to \(model.title(destination))")
            .accessibilityIdentifier("inbox-save-to-\(id)")
            // Only a suggestion the engine would preselect is the standout button.
            if picked != nil || model.preselect { accept.prominentButton() }
            else { accept.buttonStyle(.bordered) }
            change
        } else {
            Button("Choose Where to Save") { pick() }
                .prominentButton()
                .frame(minHeight: 44)
                .accessibilityIdentifier("inbox-change-\(id)")
            Button("New List…") { pick(newList: true) }
                .buttonStyle(.bordered)
                .frame(minHeight: 44)
                .accessibilityIdentifier("inbox-new-list-\(id)")
        }
    }

    private func pick(newList: Bool = false) {
        picksNewList = newList
        showPicker = true
    }

    /// Makes the list, then saves to it. It stays the picked place, so another try never makes a second one.
    private func make(_ name: String, calendar: Bool = false) {
        let list = store.makeList(named: name, isGrocery: action.kind == "list.add_items")
        let destination = Destination(calendar: calendar, kind: "list", id: list.uuidString.lowercased())
        picked = Picked(destination: destination)
        load()
        Task { await save(destination, inGroup: nil) }
    }

    private func save(_ destination: Destination, inGroup: UUID?) async {
        let payload: InboxJSON?
        do { payload = try correction() }
        catch let error as InboxEditError { finished(.refused(error.message)); return }
        catch { finished(.refused("That can't be saved. Check the details.")); return }
        if destination.calendar { store.calendarTapped() }
        working = true
        defer { working = false }
        let offered = model?.suggestions.map(\.id) ?? []
        let outcome = await store.choose(action, destination, inGroup: inGroup, payload: payload)
        // No list was offered, or the person chose one that wasn't: the one time the switch is suggested (A13).
        if action.kind == "item.save", case .done = outcome, !offered.contains(where: { $0 != nil && $0 == destination.id }) {
            ListAboutReader.shared.noteMiss()
            Task { await ListAboutReader.shared.checkOffer() }
        }
        finished(outcome)
    }
}

// MARK: - Picker

/// The calendar, a list, group, project or trip, or the calendar and one of those.
struct InboxDestinationPicker: View {
    let model: InboxChoiceModel
    /// With the name of the list to make first, for a new one.
    let save: (Destination, String?) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var calendar: Bool
    @State private var choice: Choice?
    @State private var search = ""
    @State private var listName: String
    @FocusState private var isNaming: Bool

    struct Choice: Equatable {
        var kind: String
        var id: String?
    }

    /// Search shows past this many places.
    static let searchAfter = 8

    init(model: InboxChoiceModel, start: Destination?, save: @escaping (Destination, String?) -> Void) {
        self.model = model
        self.save = save
        _calendar = State(initialValue: model.calendarStartsOn(start))
        _choice = State(initialValue: start?.kind.map { Choice(kind: $0, id: start?.id) })
        _listName = State(initialValue: model.newListName ?? "")
    }

    private var eligible: [DestinationContainer] {
        DestinationSuggest.eligible(model.containers).filter { model.dated || model.takesTrips || $0.kind != "trip" }
    }

    private func matching(_ kind: String) -> [DestinationContainer] {
        let groups = Set(eligible.filter { $0.kind == "group" }.map(\.id))
        return eligible.filter {
            $0.kind == kind && (kind != "list" || !($0.groupId.map(groups.contains) ?? false)) && matches($0)
        }
        .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    private func matches(_ container: DestinationContainer) -> Bool {
        search.isEmpty || (model.name(container.id) ?? container.name).localizedCaseInsensitiveContains(search)
    }

    private func inside(_ group: DestinationContainer) -> [DestinationContainer] {
        eligible.filter { $0.kind == "list" && $0.groupId == group.id && matches($0) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    private var suggested: [DestinationContainer] {
        guard search.isEmpty, model.level != "ask" else { return [] }
        var seen: Set<String> = []
        return model.suggestions.compactMap { suggestion in
            guard let id = suggestion.id, seen.insert(id).inserted else { return nil }
            return eligible.first { $0.id == id }
        }
    }

    private static let newList = Choice(kind: "newList")
    private var newName: String? { choice == Self.newList ? listName.trimmingCharacters(in: .whitespacesAndNewlines) : nil }

    private var destination: Destination? {
        guard calendar || choice != nil, newName?.isEmpty != true else { return nil }
        return Destination(calendar: calendar, kind: choice?.kind, id: choice?.id)
    }

    var body: some View {
        NavigationStack {
            searchable(list)
                .navigationTitle("Save To")
                .inlineTitle()
                .sheetButtons(choice?.kind == "newTrip" ? "Make Trip" : newName != nil ? "Make List" : "Save", disabled: destination == nil,
                              cancelID: "inbox-picker-cancel", confirmID: "inbox-picker-save", cancel: { dismiss() }) {
                    guard let destination else { return }
                    dismiss()
                    save(destination, newName)
                }
        }
        .accessibilityIdentifier("inbox-picker")
    }

    @ViewBuilder
    private func searchable(_ content: some View) -> some View {
        if eligible.count > Self.searchAfter { content.searchable(text: $search, prompt: "Search") }
        else { content }
    }

    private var list: some View {
        List {
            if model.calendarAvailable {
                Section {
                    // OWNER REVIEW.
                    Toggle(isOn: $calendar) { Label("Phone Calendar", systemImage: "calendar") }
                        .accessibilityIdentifier("inbox-picker-calendar")
                } footer: {
                    Text("You check the entry before it's added.").sectionNote()
                }
                .styledRow()
            }
            if search.isEmpty {
                Section {
                    if model.calendarAvailable { row("No list or trip", value: nil, id: "inbox-picker-none") }
                    if model.dated {
                        row(model.newTripName.map { "New Trip \u{201C}\($0)\u{201D}" } ?? "New Trip",
                            value: Choice(kind: "newTrip"), id: "inbox-picker-new-trip")
                    }
                    newListRows
                }
                .styledRow()
            } else if newName != nil || !model.containers.contains(where: { $0.name.caseInsensitiveCompare(search) == .orderedSame }) {
                Section { newListRows }.styledRow()
            }
            section("Suggested", suggested)
            section("Lists", matching("list"))
            groupSection
            section("Projects", matching("project"))
            section("Trips", matching("trip"))
        }
        .styledList()
    }

    /// "New List…", and its name once chosen. While searching it takes the words searched for.
    @ViewBuilder
    private var newListRows: some View {
        row(search.isEmpty || newName != nil ? "New List…" : "New List \u{201C}\(search)\u{201D}", value: Self.newList, id: "inbox-picker-new-list") {
            if !search.isEmpty { listName = search }
            isNaming = true
        }
        if newName != nil {
            TextField("List name", text: $listName)
                .appFont(size: 17)
                .frame(minHeight: 44)
                .focused($isNaming)
                .accessibilityIdentifier("inbox-picker-list-name")
        }
    }

    @ViewBuilder
    private func section(_ title: String, _ containers: [DestinationContainer]) -> some View {
        if !containers.isEmpty {
            Section {
                ForEach(containers, id: \.id) { place($0, label: model.name($0.id) ?? $0.name) }
            } header: {
                StyleSectionTitle(title: title)
            }
            .styledRow()
        }
    }

    @ViewBuilder
    private var groupSection: some View {
        let groups = eligible.filter { $0.kind == "group" && (matches($0) || !inside($0).isEmpty) }
            .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        if !groups.isEmpty {
            Section {
                ForEach(groups, id: \.id) { group in
                    place(group, label: group.name)
                    ForEach(inside(group), id: \.id) { place($0, label: $0.name).padding(.leading, 20) }
                }
            } header: {
                StyleSectionTitle(title: "Folders")
            }
            .styledRow()
        }
    }

    private func place(_ container: DestinationContainer, label: String) -> some View {
        row(label, value: Choice(kind: container.kind, id: container.id), id: "inbox-picker-place-\(container.id)",
            note: container.shared == true ? "Shared: others will see it" : nil)
    }

    private func row(_ label: String, value: Choice?, id: String, note: String? = nil, chosen: @escaping () -> Void = {}) -> some View {
        Button {
            choice = value
            chosen()
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(label).appFont(size: 17).foregroundStyle(.primary)
                    if let note { Text(note).appFont(size: 13).foregroundStyle(.secondary) }
                }
                Spacer(minLength: 8)
                if choice == value { Image(systemName: "checkmark").accessibilityHidden(true) }
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(choice == value ? .isSelected : [])
        .accessibilityIdentifier(id)
    }
}

// MARK: - Chosen

/// What became of a choice: where it went, the calendar, and what Undo can't take back.
struct InboxChosenView: View {
    let action: InboxActionRow
    let destination: Destination
    let store: InboxStore
    @Binding var working: Bool
    let showCalendar: (UUID, [CalendarDraft]) -> Void
    let finished: (InboxStore.ChoiceOutcome) -> Void

    @State private var notices: [InboxCalendarNotice] = []
    @Environment(\.scenePhase) private var scenePhase

    private var id: String { action.id.uuidString.lowercased() }
    private var isMine: Bool { action.claimDevice == store.applier.deviceID() }
    private var claimRanOut: Bool { action.claimUntil.flatMap(InboxPayloads.timestamp).map { $0 < Date() } ?? false }

    private var place: String {
        var name: String?
        if let placeID = destination.id {
            name = store.places().containers.first { $0.id == placeID }?.name
        }
        return InboxDestinationText.title(destination, name: name)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if action.state != "undone" {
                Text(action.state == "applied" ? "Saved to: \(place)" : "Saving to: \(place)")
                    .appFont(size: 15)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("inbox-saved-to-\(id)")
            }
            if let line = store.calendarNotes[action.id] {
                secondary(line).accessibilityIdentifier("inbox-calendar-undone-\(id)")
            }
            if action.state == "undone" {
                EmptyView()
            } else if action.state == "applying" && !isMine {
                if claimRanOut {
                    button("Finish on This iPhone", "inbox-finish-here-\(id)") { await run { await store.resume(action) } }
                } else {
                    secondary("Being added on another device.")
                }
            } else if destination.calendar {
                calendar
            } else if action.state == "applying" {
                secondary("Adding…")
            }
            if action.state == "applied" && action.calendarStays && !store.holdsCalendarEvent(action.id) {
                secondary(InboxDestinationText.calendarStays).accessibilityIdentifier("inbox-calendar-stays-\(id)")
            }
        }
    }

    @ViewBuilder
    private var calendar: some View {
        secondary(InboxDestinationText.calendarStatus(action.calendarOutcome))
            .accessibilityIdentifier("inbox-calendar-status-\(id)")
        if action.calendarOutcome != "saved" {
            InboxCalendarLines(notices: notices, store: store, id: id)
            AdaptiveButtons {
                button("Add to Calendar", "inbox-add-calendar-\(id)") { await addToCalendar() }
                if action.state == "applying" && destination.kind == nil {
                    button("Not Now", "inbox-not-now-\(id)") { await run { await store.giveUp(action) } }
                }
            }
            .task(id: "\(action.version) \(store.calendarRevision) \(scenePhase == .active)") {
                notices = await store.calendarNotices(for: action)
            }
        }
    }

    private func addToCalendar() async {
        store.calendarTapped()
        // A choice left from before is checked again first (§15.3).
        if action.state == "applying" {
            await run { await store.resume(action) }
        } else {
            showCalendar(action.id, store.calendarDrafts(for: action))
        }
    }

    private func run(_ work: () async -> InboxStore.ChoiceOutcome) async {
        working = true
        defer { working = false }
        finished(await work())
    }

    private func button(_ title: String, _ identifier: String, _ action: @escaping () async -> Void) -> some View {
        Button(title) { Task { await action() } }
            .buttonStyle(.bordered)
            .frame(minHeight: 44)
            .disabled(working)
            .accessibilityIdentifier(identifier)
    }

    private func secondary(_ text: String) -> some View {
        Text(text)
            .appFont(size: 13)
            .foregroundStyle(.secondary)
            .fixedSize(horizontal: false, vertical: true)
    }
}
