//
//  ViewsStopDetailsSheet.swift
//  Clearlist
//
//  Add a stop, edit one, or edit the trip itself (holiday plan M5, docs/plans/designs/M5-trips.md §6.3): a name, a
//  place (M4's picker), and first and last day, stored at local noon in the place's zone. The days are two taps on a
//  range calendar, and Add Stop opens on Find a Place (F2, docs/plans/designs/F2-fewer-taps-itineraries.md §4.2-4.3).
//  Saving a shorter range
//  moves the plans on the lost days to Ideas (the presenting screen shows the undo toast); changing the place keeps
//  every plan's wall-clock time (`TripTime.rezone`).
//

import SwiftData
import SwiftUI

enum StopDetailsMode {
    case add(parent: ClearList)
    case edit(node: ClearList)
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
        if case .add = mode { _showPlaceSearch = State(initialValue: true) } else { _showPlaceSearch = State(initialValue: false) }
    }

    private var node: ClearList? {
        if case .edit(let node) = mode { return node }
        return nil
    }
    private var parent: ClearList? {
        if case .add(let parent) = mode { return parent }
        return nil
    }

    private var title: String {
        guard let node else { return "Add Stop" }
        return node.isStop ? "Stop Details" : "Trip Details"
    }

    /// The zone the dates read in: the picked place's, else the node's / parent's.
    private var zone: TimeZone {
        if let id = place?.timeZoneID, let zone = TimeZone(identifier: id) { return zone }
        return TripTree.zone(of: node ?? parent ?? ClearList(name: ""), in: lists)
    }

    private var canSave: Bool {
        node != nil || !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || place != nil
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Name", text: $name)
                        .accessibilityIdentifier("stop-name")
                }
                placeSection
                Section {
                    Toggle("Add Dates", isOn: $hasDates)
                        .accessibilityIdentifier("stop-dates-toggle")
                    if hasDates {
                        RangeCalendar(pick: $range, today: TripTime.localDate(Date(), zone: zone))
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
            var last = TripTime.addingDays(2, to: first) ?? first
            if let parentLast = parentDays.last, parentLast >= first, last > parentLast { last = parentLast }
            range = DateRangePick(first: first, last: last)
            hasDates = true
        }
    }

    /// The days to save: none with Add Dates off; an unset last day is the first (one day).
    private var savedDays: (first: String, last: String)? { hasDates ? range.saved : nil }

    private func save() {
        let first = savedDays?.first
        let last = savedDays?.last
        if let parent {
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

    private func saveEdit(_ node: ClearList) -> TripPlanEdits.Undo? {
        TripPlanEdits.saveDetails(node, name: name, place: place, firstDay: savedDays?.first,
                                  lastDay: savedDays?.last, lists: lists, in: modelContext)
    }
}
