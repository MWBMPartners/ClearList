//
//  ViewsStopDetailsSheet.swift
//  Clearlist
//
//  Add a stop, edit one, or edit the trip itself (holiday plan M5, docs/plans/designs/M5-trips.md §6.3): a name, a
//  place (M4's picker), and first and last day, stored at local noon in the place's zone. Saving a shorter range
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
    @State private var firstDay = ""
    @State private var lastDay = ""
    @State private var showPlaceSearch = false
    @State private var loaded = false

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
                        DatePicker("First Day", selection: dateBinding($firstDay), displayedComponents: .date)
                            .accessibilityIdentifier("stop-first-day")
                        DatePicker("Last Day", selection: dateBinding($lastDay), in: dateBinding($firstDay).wrappedValue..., displayedComponents: .date)
                            .accessibilityIdentifier("stop-last-day")
                    }
                }
                .environment(\.timeZone, zone)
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
            .onAppear(perform: load)
            .onChange(of: firstDay) { _, new in if lastDay < new { lastDay = new } }
        }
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

    /// A day string as the date picker's value (local noon in the zone) and back.
    private func dateBinding(_ day: Binding<String>) -> Binding<Date> {
        Binding(get: { TripTime.noon(day: day.wrappedValue, zone: zone) ?? Date() },
                set: { day.wrappedValue = TripTime.localDate($0, zone: zone) })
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
            firstDay = days.first ?? today
            lastDay = days.last ?? firstDay
        } else if let parent {
            let siblings = TripTree.children(of: parent.id, in: lists)
            let parentDays = TripTree.days(of: parent, in: lists)
            let today = TripTime.localDate(Date(), zone: zone)
            let first = siblings.last.flatMap { TripTree.days(of: $0, in: lists).last } ?? parentDays.first ?? today
            var last = TripTime.addingDays(2, to: first) ?? first
            if let parentLast = parentDays.last, parentLast >= first, last > parentLast { last = parentLast }
            firstDay = first
            lastDay = last
            hasDates = true
        }
    }

    private func save() {
        let first = hasDates ? firstDay : nil
        let last = hasDates ? lastDay : nil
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
        let oldDays = TripTree.days(of: node, in: lists)
        let oldStart = node.eventDate, oldEnd = node.eventEndDate
        let oldZone = TripTree.zone(of: node, in: lists)
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty, node.name != trimmed { node.name = trimmed }
        let bounded = ServerBounds.place(place)
        if node.eventPlace != bounded?.name { node.eventPlace = bounded?.name }
        node.place = bounded
        let newZone = bounded?.timeZoneID.flatMap(TimeZone.init(identifier:)) ?? TripTree.zone(of: node, in: lists)
        if hasDates, let start = TripTime.noon(day: firstDay, zone: newZone) {
            node.eventDate = start
            node.eventEndDate = lastDay > firstDay ? TripTime.noon(day: lastDay, zone: newZone) : nil
        } else {
            node.eventDate = nil
            node.eventEndDate = nil
        }
        if oldZone.identifier != newZone.identifier { rezonePlans(of: node, from: oldZone, to: newZone) }
        node.markAsUpdated()
        let newDays = TripTree.days(of: node, in: lists)
        let undo = TripPlanEdits.shrink(node, oldDays: oldDays, newDays: newDays, oldStart: oldStart, oldEnd: oldEnd)
        try? modelContext.save()
        return undo
    }

    /// Keeps wall-clock times when the zone changes: the stop's plans, and those of sub-stops that inherit its zone.
    private func rezonePlans(of node: ClearList, from old: TimeZone, to new: TimeZone) {
        var affected = [node]
        for child in TripTree.descendants(of: node.id, in: lists) where child.effectivePlace?.timeZoneID == nil {
            affected.append(child)
        }
        for list in affected {
            // The stop's own range was just stored in the new zone; inheriting sub-stops keep their local dates.
            if list.id != node.id {
                if let start = list.eventDate, let moved = TripTime.rezone(start, from: old, to: new) { list.eventDate = moved }
                if let end = list.eventEndDate, let moved = TripTime.rezone(end, from: old, to: new) { list.eventEndDate = moved }
                list.markAsUpdated()
            }
            for item in list.items {
                guard let start = item.startAt, let moved = TripTime.rezone(start, from: old, to: new) else { continue }
                if let end = item.endAt { item.endAt = moved.addingTimeInterval(end.timeIntervalSince(start)) }
                item.startAt = moved
            }
        }
    }
}
