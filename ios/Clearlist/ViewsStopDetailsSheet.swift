//
//  ViewsStopDetailsSheet.swift
//  Clearlist
//
//  Add a stop, edit one, or edit the trip itself (holiday plan M5, docs/plans/designs/M5-trips.md §6.3): a name, a
//  place (M4's picker), and first and last day, stored at local noon in the place's zone. The days are two taps on a
//  range calendar, and Add Stop opens on Find a Place (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §4.2-4.3).
//  Saving a shorter range
//  moves the plans on the lost days to Ideas (the presenting screen shows the undo toast); changing the place keeps
//  every plan's wall-clock time (`TripTime.rezone`). Add Stay (F5 §3, docs/plans/designs/F5-trip-setup.md) is the same
//  sheet for a hotel and its nights: it writes a check-in and a check-out, as booking import names them. The hotel
//  picks the leg it goes in, wherever in the trip the sheet was opened
//  (F6, docs/plans/designs/F6-stay-finds-its-leg.md).
//

import SwiftData
import SwiftUI

enum StopDetailsMode {
    case add(parent: ClearList)
    case edit(node: ClearList)
    /// F5 §3: a hotel and its nights in a stop (or a trip without stops). F6 §2: `stop` is where the sheet was opened,
    /// a leg or a node with legs below it; the stay goes in the leg the hotel picks.
    case stay(stop: ClearList)
}

struct StopSaveResult {
    var stop: ClearList?
    var undo: TripPlanEdits.Undo?
    /// An added stop was the node's first, and the node already had plans of its own.
    var parentHadPlansBeforeFirstStop = false
    /// F7 §4: after a stay, the leg the next one would be suggested in (its name), for Add Next Stay; nil when every
    /// night of the trip has a stay.
    var nextStay: String?
}

struct StopDetailsSheet: View {
    let mode: StopDetailsMode
    let lists: [ClearList]
    let onSaved: (StopSaveResult) -> Void

    @Environment(\.dismiss) private var dismiss
    @Environment(\.modelContext) private var modelContext

    @State private var name = ""
    @State private var place: Place?
    @State private var hasDates = true
    @State private var range = DateRangePick()
    /// The pages pushed on the form. Find a Place is pushed by value: as `navigationDestination(isPresented:)` that is
    /// already true when the sheet opens, it can keep SwiftUI asking for the same page for up to a minute.
    @State private var path: [Page]
    private enum Page { case placeSearch }
    @State private var loaded = false
    /// F6 §2: the leg shown and the leg the user chose. The app only suggests: a leg the user hasn't chosen (the
    /// hotel's, or the first with nights left when Add Stay was opened on the trip) shows greyed until it is tapped.
    @State private var stayPick = TripStay.Pick(leg: nil, chosen: nil)
    /// F7 §2: counts the suggestions made the user's, for a light tap each time.
    @State private var stayConfirmations = 0
    /// F8 §4 (docs/plans/designs/F8-suggestions-you-can-trust.md): what a confirmation replaced, for 5 s of Undo.
    @State private var stayUndo: StayUndo?
    @State private var stayUndoTask: Task<Void, Never>?
    /// F8 §3: each stop suggestion resolved here (kept, or changed), counted on this device when the stay is added.
    @State private var stayResolutions: [StayResolution] = []

    private struct StayUndo {
        var pick: TripStay.Pick
        var range: DateRangePick
        var resolutions: [StayResolution]
    }

    private struct StayResolution {
        var kind: SuggestionTally.Kind
        var kept: Bool
    }

    init(mode: StopDetailsMode, lists: [ClearList], onSaved: @escaping (StopSaveResult) -> Void) {
        self.mode = mode
        self.lists = lists
        self.onSaved = onSaved
        // F2 §4.2: a new stop starts on Find a Place, already pushed, so the first result is one tap away. Back leaves
        // the form to fill by hand. Editing opens on the form.
        // Add Stay (F5 §3) starts there too: the hotel's result names the stay.
        if case .edit = mode { _path = State(initialValue: []) } else { _path = State(initialValue: [.placeSearch]) }
        // F7 §3: the opening leg is known before Find a Place, pushed above, keeps its first search: it looks near it.
        if case .stay(let stop) = mode {
            _stayPick = State(initialValue: Self.openingPick(from: stop, in: lists))
        }
    }

    /// F6 §2: the node itself when it's a leg (chosen), else the first of its legs with nights left (suggested).
    private static func openingPick(from stop: ClearList, in lists: [ClearList]) -> TripStay.Pick {
        let legs = TripSheet.stayLegs(under: stop, in: lists).map { TripSheet.stayLeg($0, in: lists) }
        return TripStay.Pick.opening(from: stop.id.uuidString, legs: legs)
    }

    private var node: ClearList? {
        if case .edit(let node) = mode { return node }
        return nil
    }
    private var parent: ClearList? {
        if case .add(let parent) = mode { return parent }
        return nil
    }
    /// Where Add Stay was opened.
    private var stayFrom: ClearList? {
        if case .stay(let stop) = mode { return stop }
        return nil
    }

    /// F6 §1: every leg of the trip, in its order: the hotel can go in any of them.
    private var stayLegs: [ClearList] {
        guard let stayFrom else { return [] }
        return TripSheet.stayLegs(under: TripTree.root(of: stayFrom, in: lists) ?? stayFrom, in: lists)
    }

    /// The leg shown: the stay goes in it once the user has chosen it.
    private var stayLeg: ClearList? { stayLegs.first { $0.id.uuidString == stayPick.leg } }

    /// F6 §1: where the picked hotel is among the legs; nil before one is picked.
    private var stayMatch: TripStay.Match? {
        guard stayFrom != nil, let place else { return nil }
        let legs = stayLegs.map { TripSheet.stayLeg($0, in: lists) }
        return TripStay.leg(for: place, among: legs, current: stayPick.chosen ?? stayPick.leg)
    }

    private var title: String {
        if stayFrom != nil { return "Add Stay" }
        guard let node else { return "Add Stop" }
        return node.isStop ? "Stop Details" : "Trip Details"
    }

    /// The zone the dates read in: the picked place's, else the node's / parent's. A stay's are its leg's: its plans
    /// read at 15:00 and 11:00 on the leg's agenda, whatever zone the hotel's result names.
    private var zone: TimeZone {
        if let stayFrom { return TripTree.zone(of: stayLeg ?? stayFrom, in: lists) }
        if let id = place?.timeZoneID, let zone = TimeZone(identifier: id) { return zone }
        return TripTree.zone(of: node ?? parent ?? ClearList(name: ""), in: lists)
    }

    /// F7 §3: where Find a Place looks first for the stay's hotel: the leg shown's place, else its parent's.
    private var stayNear: TravelPoint? { stayLeg.flatMap { TripSheet.stayLeg($0, in: lists).point } }

    /// The leg's days, for a stay's nights.
    private var stayDays: [String] { stayLeg.map { TripTree.days(of: $0, in: lists) } ?? [] }

    private var canSave: Bool {
        if stayFrom != nil {
            // F6 §2: a suggested leg waits for a tap.
            let named = !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            return named && stayLeg != nil && !stayPick.isSuggestion && TripStay.canAdd(range, stopDays: stayDays)
        }
        return node != nil || !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || place != nil
    }

    var body: some View {
        NavigationStack(path: $path) {
            Form {
                Section {
                    TextField("Name", text: $name)
                        .accessibilityIdentifier("stop-name")
                }
                placeSection
                if stayFrom != nil {
                    staySection
                } else {
                    Section {
                        Toggle("Add Dates", isOn: $hasDates)
                            .accessibilityIdentifier("stop-dates-toggle")
                        if hasDates {
                            RangeCalendar(pick: $range, today: TripTime.localDate(Date(), zone: zone))
                        }
                    }
                }
            }
            .styledList()
            // F7 §2: a light tap when a suggestion becomes the user's. On the form, not a row or section: the suggested
            // row is gone by then, and a list may hand a section's modifiers to each of its rows (one tap each).
            .sensoryFeedback(.selection, trigger: stayConfirmations)
            .navigationTitle(title)
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton(node == nil ? "Add" : "Done", systemImage: node == nil ? "plus" : "checkmark") { save() }
                        .fontWeight(.semibold)
                        .disabled(!canSave)
                        .accessibilityIdentifier("stop-save")
                }
            }
            .navigationDestination(for: Page.self) { _ in
                // F7 §3: a hotel is looked for near the stay's leg first (its place, else its parent's).
                PlaceSearchView(initialQuery: place?.name ?? name, near: stayNear) { picked in
                    place = picked
                    if name.trimmingCharacters(in: .whitespaces).isEmpty { name = picked.name }
                    if stayFrom != nil { followHotel(picked) }
                    path = []
                }
            }
        }
        // On the stack, not the form: the form may first appear only after Find a Place is popped.
        .onAppear(perform: load)
        .accessibilityIdentifier("stop-details-sheet")
        .presentationDetents([.medium, .large])
    }

    private var placeSection: some View {
        Section("Place") {
            if let picked = place {
                Button { path = [.placeSearch] } label: {
                    HStack(spacing: 10) {
                        Image(systemName: "mappin.and.ellipse").foregroundStyle(.secondary)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(picked.name).font(.app(.body)).foregroundStyle(.primary)
                            if let address = picked.address, !address.isEmpty {
                                Text(address).font(.app(.footnote)).foregroundStyle(.secondary).lineLimit(2)
                            }
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel([picked.name, picked.address].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", "))
                .accessibilityAddTraits(.isButton)
                .accessibilityHint("Changes the place")
                .accessibilityIdentifier("stop-place")
                Button("Remove Place", role: .destructive) {
                    place = nil
                    // F6 §9: a removed hotel's suggestion goes with it.
                    if stayFrom != nil { followHotel(nil) }
                }
                    .accessibilityIdentifier("stop-place-remove")
            } else {
                Button { path = [.placeSearch] } label: { Label("Find on Map", systemImage: "magnifyingglass") }
                    .accessibilityIdentifier("stop-place")
            }
        }
    }

    /// F5 §3: the nights, always on (a stay has dates), and what Add writes. F6 §2: the leg, as a menu when the trip
    /// has two or more; a suggested one greyed, confirmed with a tap; and whether the hotel is far from them all.
    private var staySection: some View {
        Section {
            if stayPick.isSuggestion, let stayLeg {
                suggestedStayLeg(stayLeg)
                if stayLegs.count >= 2 { otherStayLegs }
            } else if stayLegs.count >= 2 {
                Picker("Stop", selection: stayLegSelection) {
                    ForEach(stayLegs, id: \.id) { leg in
                        Text(verbatim: stayLegLabel(leg)).tag(leg.id as UUID?)
                    }
                }
                .pickerStyle(.menu)
                .accessibilityIdentifier("stay-stop")
            }
            RangeCalendar(pick: stayRangeSelection, today: TripTime.localDate(Date(), zone: zone))
        } footer: {
            VStack(alignment: .leading, spacing: 4) {
                // What needs fixing comes first, above the fixed note.
                if range.saved != nil, !TripStay.isInside(range, stopDays: stayDays) {
                    Text("Pick nights within this stop's days.")
                        .foregroundStyle(Color.warningText)
                        .accessibilityIdentifier("stay-outside")
                }
                Text("Adds a check-in on the first day and a check-out on the last.")
                    .accessibilityIdentifier("stay-note")
                if stayPick.isSuggestion, let stayLeg {
                    // F7 §2: the suggestion says why. F8 §1: from a stay of the user's, when that is nearer.
                    Group {
                        if stayPick.byHotel, let place {
                            if let near = stayNearness(from: place, to: stayLeg) {
                                let distance = near.distance
                                if let stay = near.stay {
                                    let leg = stayLeg.name
                                    Text("Suggested because the hotel is \(distance) from \(stay), your stay in \(leg). Tap it to confirm.")
                                } else {
                                    Text("Suggested because the hotel is \(distance) from \(stayLeg.name). Tap it to confirm.")
                                }
                            } else {
                                let leg = stayLeg.name
                                Text("Suggested because the hotel's name or address mentions \(leg). Tap it to confirm.")
                            }
                        } else {
                            Text("A suggestion to start from. Tap it to confirm.")
                        }
                    }
                    .accessibilityIdentifier("stay-stop-suggested")
                }
                if stayUndo != nil, !stayPick.isSuggestion, let stayLeg {
                    // F8 §4: a confirmation can be taken back for 5 s: the suggestion comes back as it was.
                    HStack(spacing: 6) {
                        Text("\(stayLeg.name) confirmed.")
                            .accessibilityIdentifier("stay-stop-confirmed")
                        Button(action: undoStayConfirmation) { Text("Undo").frame(minWidth: 44, minHeight: 44).contentShape(Rectangle()) }
                            .font(.app(.footnote).weight(.semibold))
                            .buttonStyle(.borderless)
                            .accessibilityHint("Makes the stop a suggestion again")
                            .accessibilityIdentifier("stay-stop-undo")
                    }
                }
                if let match = stayMatch, match.far {
                    // Not red: a stopover hotel between stops is fine.
                    Text("This hotel isn't near any of the trip's stops.")
                        .accessibilityIdentifier("stay-far")
                }
            }
        }
    }

    /// F7 §2: "3 km", or "2 mi" where roads are signed in miles; nil for a leg without a place.
    /// F8 §1: and from what: the leg's own place (`stay` nil), or a stay of the user's there when that is nearer. Nil past
    /// `TripStay.nearMeters`: then the leg's name chose it, not a distance.
    private func stayNearness(from place: Place, to leg: ClearList) -> (distance: String, stay: String?)? {
        let hotel = TravelPoint(lat: place.latitude, lng: place.longitude)
        guard let near = TripStay.near(hotel, to: TripSheet.stayLeg(leg, in: lists)), near.meters <= TripStay.nearMeters else {
            return nil
        }
        return (TripStay.distanceText(meters: near.meters, miles: TripStay.usesMiles(region: Locale.current.region?.identifier)),
                near.stay)
    }

    /// "Cape Town · Sun 8 – Mon 15 Mar".
    private func stayLegLabel(_ leg: ClearList) -> String {
        let days = TripTree.days(of: leg, in: lists)
        guard let first = days.first else { return leg.name }
        return "\(leg.name) · \(TripText.dayRange(first: first, last: days.last))"
    }

    /// F6 §2: the suggested leg, greyed with an empty check and captioned "Suggested". A tap confirms it, with a light tap
    /// back (F7 §2); touch and hold lists the others.
    private func suggestedStayLeg(_ leg: ClearList) -> some View {
        Menu {
            ForEach(stayLegs, id: \.id) { other in
                Button { chooseStayLeg(other.id) } label: { Text(verbatim: stayLegLabel(other)) }
            }
        } label: {
            HStack(spacing: 8) {
                Text("Stop").foregroundStyle(.primary)
                Spacer(minLength: 8)
                VStack(alignment: .trailing, spacing: 2) {
                    Text(verbatim: stayLegLabel(leg)).foregroundStyle(.secondary).multilineTextAlignment(.trailing)
                    // Not by grey alone: the row says it is a suggestion (VoiceOver hears it as the value below).
                    Text("Suggested")
                        .font(.app(.caption))
                        .foregroundStyle(.secondary)
                }
                Image(systemName: "checkmark.circle").foregroundStyle(.secondary)
            }
            .contentShape(Rectangle())
        } primaryAction: {
            resolveStaySuggestion(kept: true)
            stayPick = stayPick.confirmed()
            stayConfirmations += 1
        }
        .accessibilityLabel(Text("\(Text("Stop")), \(stayLegLabel(leg))"))
        // Not by grey alone: VoiceOver says it is a suggestion.
        .accessibilityValue(Text("Suggested"))
        .accessibilityHint("Confirms the suggested stop")
        .accessibilityActions {
            ForEach(stayLegs, id: \.id) { other in
                Button { chooseStayLeg(other.id) } label: { Text(verbatim: stayLegLabel(other)) }
            }
        }
        .accessibilityIdentifier("stay-stop")
    }

    /// F7 §2: the other legs, in plain sight under the suggestion; touch and hold on it lists them too.
    private var otherStayLegs: some View {
        Menu {
            ForEach(stayLegs.filter { $0.id.uuidString != stayPick.leg }, id: \.id) { other in
                Button { chooseStayLeg(other.id) } label: { Text(verbatim: stayLegLabel(other)) }
            }
        } label: {
            // The whole row opens the menu, not just the words: a tap in the row's middle must land.
            Text("Pick Another Stop…")
                .frame(maxWidth: .infinity, alignment: .leading)
                .contentShape(Rectangle())
        }
        .accessibilityIdentifier("stay-stop-other")
    }

    /// F8 §4: nights tapped after a confirmation are the user's: Undo no longer offers to put the old ones back.
    private var stayRangeSelection: Binding<DateRangePick> {
        Binding(get: { range }, set: { picked in
            range = picked
            dropStayUndo()
        })
    }

    /// The Stop row: a leg the user picks is chosen.
    private var stayLegSelection: Binding<UUID?> {
        Binding(get: { stayLeg?.id }, set: { id in
            if let id { chooseStayLeg(id) }
        })
    }

    /// F6 §2: a leg picked from the Stop menu is chosen. Another leg proposes its own nights, unless the nights were
    /// tapped and fit it: the user's dates are theirs too.
    private func chooseStayLeg(_ id: UUID) {
        if stayPick.isSuggestion {
            stayConfirmations += 1
            resolveStaySuggestion(kept: id.uuidString == stayPick.leg)
        } else {
            dropStayUndo()
        }
        let moved = id.uuidString != stayPick.leg
        let days = stayLegs.first { $0.id == id }.map { TripTree.days(of: $0, in: lists) } ?? []
        stayPick = stayPick.choosing(id.uuidString)
        if moved, range.proposed || range.saved == nil || !TripStay.isInside(range, stopDays: days) { proposeNights() }
    }

    /// F8 §3, §4: the suggestion shown is made the user's (`kept`) or swapped for another leg: it is counted when the
    /// stay is added, and the change can be undone for 5 s.
    private func resolveStaySuggestion(kept: Bool) {
        stayUndo = StayUndo(pick: stayPick, range: range, resolutions: stayResolutions)
        stayResolutions.append(StayResolution(kind: stayPick.byHotel ? .hotelStop : .nextStop, kept: kept))
        stayUndoTask?.cancel()
        stayUndoTask = Task {
            do { try await Task.sleep(for: .seconds(Self.undoSeconds)) } catch { return }
            // A sleep that ended just as a new confirmation cancelled it: that one's Undo stays.
            guard !Task.isCancelled else { return }
            withAnimation { stayUndo = nil }
        }
    }

    /// F8 §4: how long Undo is offered. UI tests only (`-clearlist.uiTestUndoWindow <seconds>`): a test's steps between the
    /// confirmation and its Undo tap can take longer than 5 s on a slow runner, so the test widens it.
    static var undoSeconds: Double {
        #if DEBUG
        let override = UserDefaults.standard.double(forKey: "clearlist.uiTestUndoWindow")
        if override > 0 { return override }
        #endif
        return 5
    }

    /// F8 §4: the suggestion back as it was, with its nights; not counted.
    private func undoStayConfirmation() {
        guard let undo = stayUndo else { return }
        stayPick = undo.pick
        range = undo.range
        stayResolutions = undo.resolutions
        dropStayUndo()
    }

    /// A later change of the user's is theirs: Undo no longer offers to replace it.
    private func dropStayUndo() {
        stayUndoTask?.cancel()
        stayUndoTask = nil
        stayUndo = nil
    }

    /// F6 §2: the hotel suggests its leg; the user confirms it with a tap. The nights follow the suggestion unless
    /// they've been tapped.
    private func followHotel(_ hotel: Place?) {
        dropStayUndo()
        let legs = stayLegs.map { TripSheet.stayLeg($0, in: lists) }
        let next = stayPick.hotel(TripStay.leg(for: hotel, among: legs, current: stayPick.chosen ?? stayPick.leg))
        let moved = next.leg != stayPick.leg
        stayPick = next
        if moved, range.proposed || range.saved == nil { proposeNights() }
    }

    /// F5 §3: from the leg's last check-out, else its first day, to its last day.
    private func proposeNights() {
        guard let stayLeg else {
            range = DateRangePick()
            return
        }
        let plans = TripPlanEdits.plans(of: stayLeg).map { (name: $0.name, day: $0.dayDate) }
        range = TripStay.proposal(stopDays: stayDays, plans: plans) ?? DateRangePick()
    }

    // MARK: Load and save

    private func load() {
        guard !loaded else { return }
        loaded = true
        if let node {
            name = node.name
            place = node.effectivePlace
            let days = TripTree.days(of: node, in: lists)
            hasDates = !days.isEmpty
            let today = TripTime.localDate(Date(), zone: zone)
            range = DateRangePick(first: days.first ?? today, last: days.last ?? days.first ?? today)
        } else if let parent {
            let siblings = TripTree.children(of: parent.id, in: lists)
            let parentDays = TripTree.days(of: parent, in: lists)
            let today = TripTime.localDate(Date(), zone: zone)
            let first = siblings.last.flatMap { TripTree.days(of: $0, in: lists).last } ?? parentDays.first ?? today
            // F5 §2: to the parent's last day when it has one on or after the first, else 3 days; a draft, so one tap
            // on a later day moves the last day.
            let last: String
            if let parentLast = parentDays.last, parentLast >= first {
                last = parentLast
            } else {
                last = TripTime.addingDays(2, to: first) ?? first
            }
            range = DateRangePick(first: first, last: last, proposed: true)
            hasDates = true
        } else if stayFrom != nil {
            // The opening leg was picked in init (F7 §3); its nights are proposed here.
            proposeNights()
        }
    }

    /// The days to save: none with Add Dates off; an unset last day is the first (one day).
    private var savedDays: (first: String, last: String)? { hasDates ? range.saved : nil }

    private func save() {
        let first = savedDays?.first
        let last = savedDays?.last
        if stayFrom != nil {
            if let stayLeg { saveStay(in: stayLeg) }
        } else if let parent {
            let hadPlans = TripTree.children(of: parent.id, in: lists).isEmpty && !TripPlanEdits.plans(of: parent).isEmpty
            let stop = TripTreeEdits.addStop(named: name, place: place, firstDay: first, lastDay: last, under: parent,
                                             lists: lists, in: modelContext)
            try? modelContext.save()
            if let stop { SharedListSyncEngine.shared.treeListAdded(stop) }
            onSaved(StopSaveResult(stop: stop, undo: nil, parentHadPlansBeforeFirstStop: hadPlans && stop != nil))
        } else if let node {
            onSaved(StopSaveResult(stop: nil, undo: saveEdit(node), parentHadPlansBeforeFirstStop: false))
        }
        dismiss()
    }

    /// F5 §3: the check-in and check-out through booking import's writer (bounds, day order and sync alike).
    private func saveStay(in stop: ClearList) {
        guard TripStay.canAdd(range, stopDays: stayDays), let nights = range.saved else { return }
        let drafts = TripStay.drafts(name: name, place: place, first: nights.first, last: nights.last, zone: zone,
                                     stopID: stop.id.uuidString.lowercased())
        for draft in drafts { _ = TripPlanEdits.addImported(draft, to: stop, zone: zone, in: modelContext) }
        (TripTree.root(of: stop, in: lists) ?? stop).markAsUpdated()
        try? modelContext.save()
        // F8 §3: on this device only; nothing is sent.
        for resolution in stayResolutions { SuggestionTally.recordOnDevice(resolution.kind, kept: resolution.kept) }
        let next = TripStay.nextLeg(afterStay: name, in: stop.id.uuidString, checkOut: nights.last,
                                    among: stayLegs.map { TripSheet.stayLeg($0, in: lists) })
        onSaved(StopSaveResult(stop: nil, undo: nil, nextStay: next?.name))
    }

    private func saveEdit(_ node: ClearList) -> TripPlanEdits.Undo? {
        TripPlanEdits.saveDetails(node, name: name, place: place, firstDay: savedDays?.first,
                                  lastDay: savedDays?.last, lists: lists, in: modelContext)
    }
}
