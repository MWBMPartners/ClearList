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
//  sheet for a hotel and its nights: it writes a check-in and a check-out, as booking import names them.
//

import SwiftData
import SwiftUI

enum StopDetailsMode {
    case add(parent: ClearList)
    case edit(node: ClearList)
    /// F5 §3: a hotel and its nights in a stop (or a trip without stops).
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
    private var stayStop: ClearList? {
        if case .stay(let stop) = mode { return stop }
        return nil
    }

    private var title: String {
        if stayStop != nil { return "Add Stay" }
        guard let node else { return "Add Stop" }
        return node.isStop ? "Stop Details" : "Trip Details"
    }

    /// The zone the dates read in: the picked place's, else the node's / parent's. A stay's are the stop's: its plans
    /// read at 15:00 and 11:00 on the stop's agenda, whatever zone the hotel's result names.
    private var zone: TimeZone {
        if let stayStop { return TripTree.zone(of: stayStop, in: lists) }
        if let id = place?.timeZoneID, let zone = TimeZone(identifier: id) { return zone }
        return TripTree.zone(of: node ?? parent ?? ClearList(name: ""), in: lists)
    }

    /// The stop's days, for a stay's nights.
    private var stayDays: [String] { stayStop.map { TripTree.days(of: $0, in: lists) } ?? [] }

    private var canSave: Bool {
        if stayStop != nil {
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
                if stayStop != nil {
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

    /// F5 §3: the nights, always on (a stay has dates), and what Add writes.
    private var staySection: some View {
        Section {
            RangeCalendar(pick: $range, today: TripTime.localDate(Date(), zone: zone))
        } footer: {
            VStack(alignment: .leading, spacing: 4) {
                Text("Adds a check-in on the first day and a check-out on the last.")
                    .accessibilityIdentifier("stay-note")
                if range.saved != nil, !TripStay.isInside(range, stopDays: stayDays) {
                    Text("Pick nights within this stop's days.")
                        .foregroundStyle(Color.red)
                        .accessibilityIdentifier("stay-outside")
                }
            }
        }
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
        } else if let stayStop {
            let plans = TripPlanEdits.plans(of: stayStop).map { (name: $0.name, day: $0.dayDate) }
            range = TripStay.proposal(stopDays: stayDays, plans: plans) ?? DateRangePick()
        }
    }

    /// The days to save: none with Add Dates off; an unset last day is the first (one day).
    private var savedDays: (first: String, last: String)? { hasDates ? range.saved : nil }

    private func save() {
        let first = savedDays?.first
        let last = savedDays?.last
        if let stayStop {
            saveStay(in: stayStop)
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
