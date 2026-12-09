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
    @State private var showPlaceSearch: Bool
    @State private var loaded = false
    /// F6 §2: the leg the stay goes in: the hotel's, else the one chosen in the Stop row, else where the sheet opened.
    @State private var stayLegID: UUID?

    init(mode: StopDetailsMode, lists: [ClearList], onSaved: @escaping (StopSaveResult) -> Void) {
        self.mode = mode
        self.lists = lists
        self.onSaved = onSaved
        // F2 §4.2: a new stop starts on Find a Place, already pushed, so the first result is one tap away. Back leaves
        // the form to fill by hand. Editing opens on the form.
        // Add Stay (F5 §3) starts there too: the hotel's result names the stay.
        if case .edit = mode { _showPlaceSearch = State(initialValue: false) } else {
            _showPlaceSearch = State(initialValue: true)
        }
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

    /// The leg the stay goes in.
    private var stayLeg: ClearList? { stayLegs.first { $0.id == stayLegID } }

    /// F6 §1: where the picked hotel is among the legs; nil before one is picked.
    private var stayMatch: TripStay.Match? {
        guard stayFrom != nil, let place else { return nil }
        return TripStay.leg(for: place, among: stayLegs.map { TripSheet.stayLeg($0, in: lists) }, current: stayLegID?.uuidString)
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

    /// The leg's days, for a stay's nights.
    private var stayDays: [String] { stayLeg.map { TripTree.days(of: $0, in: lists) } ?? [] }

    private var canSave: Bool {
        if stayFrom != nil {
            return !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && TripStay.canAdd(range, stopDays: stayDays)
        }
        return node != nil || !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || place != nil
    }

    var body: some View {
        NavigationStack {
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
            .navigationTitle(title)
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(node == nil ? "Add" : "Done") { save() }
                        .fontWeight(.semibold)
                        .disabled(!canSave)
                        .accessibilityIdentifier("stop-save")
                }
            }
            .navigationDestination(isPresented: $showPlaceSearch) {
                PlaceSearchView(initialQuery: place?.name ?? name) { picked in
                    place = picked
                    if name.trimmingCharacters(in: .whitespaces).isEmpty { name = picked.name }
                    if stayFrom != nil { followHotel(picked) }
                    showPlaceSearch = false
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
                Button { showPlaceSearch = true } label: {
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
                Button("Remove Place", role: .destructive) { place = nil }
                    .accessibilityIdentifier("stop-place-remove")
            } else {
                Button { showPlaceSearch = true } label: { Label("Find on Map", systemImage: "magnifyingglass") }
                    .accessibilityIdentifier("stop-place")
            }
        }
    }

    /// F5 §3: the nights, always on (a stay has dates), and what Add writes. F6 §2: the leg, as a menu when the trip
    /// has two or more, and whether the hotel chose it or is far from them all.
    private var staySection: some View {
        Section {
            if stayLegs.count >= 2 {
                Picker("Stop", selection: stayLegSelection) {
                    ForEach(stayLegs, id: \.id) { leg in
                        Text(verbatim: stayLegLabel(leg)).tag(leg.id as UUID?)
                    }
                }
                .pickerStyle(.menu)
                .accessibilityIdentifier("stay-stop")
            }
            RangeCalendar(pick: $range, today: TripTime.localDate(Date(), zone: zone))
        } footer: {
            VStack(alignment: .leading, spacing: 4) {
                Text("Adds a check-in on the first day and a check-out on the last.")
                    .accessibilityIdentifier("stay-note")
                if let match = stayMatch, match.far {
                    // Not red: a stopover hotel between stops is fine.
                    Text("This hotel isn't near any of the trip's stops.")
                        .accessibilityIdentifier("stay-far")
                } else if let match = stayMatch, match.byPlace, match.leg == stayLegID?.uuidString, stayLegs.count >= 2 {
                    Text("Chosen from where the hotel is.")
                        .accessibilityIdentifier("stay-stop-matched")
                }
                if range.saved != nil, !TripStay.isInside(range, stopDays: stayDays) {
                    Text("Pick nights within this stop's days.")
                        .foregroundStyle(Color.red)
                        .accessibilityIdentifier("stay-outside")
                }
            }
        }
    }

    /// "Cape Town · Sun 8 – Mon 15 Mar".
    private func stayLegLabel(_ leg: ClearList) -> String {
        let days = TripTree.days(of: leg, in: lists)
        guard let first = days.first else { return leg.name }
        return "\(leg.name) · \(TripText.dayRange(first: first, last: days.last))"
    }

    /// The Stop row: another leg proposes its own nights.
    private var stayLegSelection: Binding<UUID?> {
        Binding(get: { stayLegID }, set: { id in
            guard let id, id != stayLegID else { return }
            stayLegID = id
            proposeNights()
        })
    }

    /// F6 §2: the hotel picks its leg. The nights follow the move unless they've been tapped.
    private func followHotel(_ hotel: Place) {
        let legs = stayLegs.map { TripSheet.stayLeg($0, in: lists) }
        guard let match = TripStay.leg(for: hotel, among: legs, current: stayLegID?.uuidString),
              let id = UUID(uuidString: match.leg), id != stayLegID else { return }
        stayLegID = id
        if range.proposed || range.saved == nil { proposeNights() }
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
        } else if let stayFrom {
            // F6 §2: the node itself when it's a leg, else the first of its legs with nights left.
            let legs = TripSheet.stayLegs(under: stayFrom, in: lists).map { TripSheet.stayLeg($0, in: lists) }
            stayLegID = TripStay.leg(for: nil, among: legs, current: stayFrom.id.uuidString).flatMap { UUID(uuidString: $0.leg) }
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
        onSaved(StopSaveResult(stop: nil, undo: nil))
    }

    private func saveEdit(_ node: ClearList) -> TripPlanEdits.Undo? {
        TripPlanEdits.saveDetails(node, name: name, place: place, firstDay: savedDays?.first,
                                  lastDay: savedDays?.last, lists: lists, in: modelContext)
    }
}
