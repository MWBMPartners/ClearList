//
//  ViewsStaySheet.swift
//  Clearlist
//
//  Where to stay (ClearList V2 P7-2, API_CONTRACT §18.3 and §18.5): the places to stay the person adds (there's no hotel
//  search, so none is ever offered), the activities to plan around, `StayPlanner`'s one, two and three bases with why,
//  a draft saved on the trip, and a preview of what accepting it adds. Travel times it wasn't given are estimated from
//  straight-line distances, said so, and never stored; the map draws
//  no lines. What the person types about places, plans and journeys is optional (parts in ViewsStayParts.swift). Only V2 screens open it. Words are OWNER REVIEW.
//
//  Identifiers: `stay-sheet`, `stay-newer`, `stay-add-place`, `stay-price-<name>`, `stay-remove-<name>`,
//  `stay-activity-<name>`, `stay-compare`, `stay-option-<bases>`, `stay-choose-<bases>`, `stay-choice`, `stay-save`,
//  `stay-review`, `stay-preview`, `stay-add-to-trip`, `stay-close`, `stay-map`,
//  `stay-checkin-<name>`, `stay-checkout-<name>`, `stay-minnights-<name>`, `stay-opens-<name>`, `stay-closes-<name>`,
//  `stay-mode`, `stay-longest`, `stay-journey-from`, `stay-journey-to`, `stay-journey-minutes`, `stay-journey-add`,
//  `stay-journey-<from>-<to>`, `stay-journey-remove-<from>-<to>`.
//

import SwiftData
import SwiftUI

struct StaySheet: View {
    let rootID: UUID
    let canEdit: Bool

    var body: some View {
        TripTreeReader(rootID: rootID) { lists in
            if let root = lists.first(where: { $0.id == rootID }) {
                StayContent(root: root, lists: lists, canEdit: canEdit)
            }
        }
    }
}

private struct StayContent: View {
    let root: ClearList
    let lists: [ClearList]
    let canEdit: Bool

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    @State private var draft: StayDraft?
    @State private var newer = false
    /// The draft as it is stored, to know when there is something to save.
    @State private var stored: StayDraft?
    @State private var result: StayResult?
    @State private var comparing = false
    @State private var review: (acceptance: StayAcceptance, days: [String: String])?
    @State private var prices: [String: String] = [:]
    @State private var journeyFrom = ""
    @State private var journeyTo = ""
    @State private var journeyMinutes = ""
    @State private var path: [PlacePage] = []
    @State private var message: String?
    @State private var errorText: String?
    @State private var added = false

    private var currency: String { root.tripBudget?.currency ?? CurrencyFormat.currencyCode }
    private var trip: StayTrip { StayDrafts.trip(root, in: lists) }
    private var unsaved: Bool { canEdit && !added && draft != nil && draft != stored && draft != Self.empty(draft) }

    private static func empty(_ draft: StayDraft?) -> StayDraft? {
        draft.map { StayDraft(id: $0.id, activities: $0.activities.map { .init(item: $0.item) }) }
    }

    var body: some View {
        NavigationStack(path: $path) {
            Form {
                Group {
                    if newer {
                        Section {
                            Text("A newer version of ClearList saved this choice. Update ClearList to see or change it.")
                                .accessibilityIdentifier("stay-newer")
                        }
                    } else if added {
                        Section { Label("Added to the trip. Nothing has been booked.", systemImage: "checkmark.circle.fill") }
                    } else if let draft {
                        content(draft, trip)
                    }
                    if let errorText {
                        Section { Text(errorText).foregroundStyle(Color.warningText) }
                    }
                }
                .styledRow()
            }
            .styledList()
            .accessibilityIdentifier("stay-sheet")
            .navigationTitle("Where to Stay")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .navigationDestination(for: PlacePage.self) { page in
                PlaceSearchView(initialQuery: page.query, near: near) { place in
                    add(place)
                    path = []
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    BarButton(added || !unsaved ? "Close" : "Cancel", systemImage: "xmark") { dismiss() }.accessibilityIdentifier("stay-close")
                }
            }
        }
        .appStyled()
        .interactiveDismissDisabled(unsaved)
        .onAppear(perform: load)
    }

    private func load() {
        guard draft == nil, !newer else { return }
        switch StayDrafts.read(root) {
        case .draft(let saved):
            draft = saved
            stored = saved
            for base in saved.bases {
                if let price = base.price { prices[base.id] = MinorUnits.plain(price.minor, code: price.currency) }
            }
        case .newer:
            newer = true
        case .none, .damaged:
            // Every activity with a place is suggested; a tap leaves one out.
            draft = StayDraft(id: UUID().uuidString.lowercased(),
                              activities: activities(trip).prefix(StayDraft.maxActivities).map { .init(item: $0.id) })
        }
    }

    // MARK: Facts

    /// The plans with a place that can be planned around: not cancelled, and not a stay's own.
    private func activities(_ trip: StayTrip) -> [StayTripPlan] {
        trip.plans.filter {
            $0.cancelled != true && $0.lat != nil && $0.lng != nil
                && !$0.name.hasPrefix(StayPlanNames.checkIn) && !$0.name.hasPrefix(StayPlanNames.checkOut)
        }
    }

    private var near: TravelPoint? {
        activities(trip).first.flatMap { plan in plan.lat.flatMap { lat in plan.lng.map { TravelPoint(lat: lat, lng: $0) } } }
    }

    private func name(_ id: String, _ draft: StayDraft, _ trip: StayTrip) -> String {
        draft.bases.first { $0.id == id }?.name ?? StayDraft.booked(trip).first { $0.id == id }?.hotel
            ?? trip.plans.first { $0.id == id }?.name ?? "A place"
    }

    // MARK: Content

    @ViewBuilder
    private func content(_ draft: StayDraft, _ trip: StayTrip) -> some View {
        Section {
            Text(StayText.unchecked).appFont(size: 13)
            if root.isSharedRemotely, canEdit { Text(TripHubText.sharedNote).appFont(size: 13) }
        }
        basesSection(draft)
        activitiesSection(draft, trip)
        mapSection(draft, trip)
        travelSection(draft)
        journeysSection(draft, trip)
        Section {
            Button { Task { await compare() } } label: {
                Text(comparing ? "Comparing…" : "Compare Options").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            }
            .disabled(comparing || draft.bases.isEmpty)
            .accessibilityIdentifier("stay-compare")
        } footer: {
            Group {
                if draft.bases.isEmpty { Text("Add a place to stay first.") }
            }
            .sectionNote()
        }
        if let result { optionSections(result, draft, trip) }
        choiceSection(draft, trip)
        if let review { previewSection(review.acceptance, days: review.days, draft, trip) }
    }

    private func basesSection(_ draft: StayDraft) -> some View {
        Section {
            ForEach(draft.bases, id: \.id) { base in
                VStack(alignment: .leading, spacing: 4) {
                    Text(base.name).appFont(size: 16, weight: .semibold)
                    if let address = base.address { Text(address).appFont(size: 13).foregroundStyle(.secondary) }
                    if canEdit {
                        TextField("Price a night in \(base.price?.currency ?? currency), if you know it",
                                  text: Binding(get: { prices[base.id] ?? "" }, set: { setPrice($0, base.id) }))
                            #if canImport(UIKit)
                            .keyboardType(.decimalPad)
                            #endif
                            .frame(minHeight: 44)
                            .accessibilityLabel("Price a night at \(base.name)")
                            .accessibilityIdentifier("stay-price-\(base.name)")
                        StayClockField(title: "Check-in from, like 15:00", label: "Check-in from, at \(base.name)", value: base.checkIn) {
                            value in changeBase(base.id) { $0.checkIn = value }
                        }
                        .accessibilityIdentifier("stay-checkin-\(base.name)")
                        StayClockField(title: "Check out by, like 11:00", label: "Check out by, at \(base.name)", value: base.checkOut) {
                            value in changeBase(base.id) { $0.checkOut = value }
                        }
                        .accessibilityIdentifier("stay-checkout-\(base.name)")
                        Picker("Minimum nights", selection: Binding(get: { base.minNights ?? 0 }, set: { nights in
                            changeBase(base.id) { $0.minNights = nights == 0 ? nil : nights }
                        })) {
                            Text("Not given").tag(0)
                            ForEach(1...30, id: \.self) { Text("\($0)").tag($0) }
                        }
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("stay-minnights-\(base.name)")
                        Button(role: .destructive) { remove(base.id) } label: {
                            Text("Remove").frame(minHeight: 44)
                        }
                        .buttonStyle(.borderless)
                        .accessibilityLabel("Remove \(base.name)")
                        .accessibilityIdentifier("stay-remove-\(base.name)")
                    } else {
                        if let price = base.price { Text("\(TripHubText.money(price.minor, price.currency)) a night").appFont(size: 13) }
                        if let time = base.checkIn { Text("Check-in from \(time)").appFont(size: 13) }
                        if let time = base.checkOut { Text("Check out by \(time)").appFont(size: 13) }
                        if let nights = base.minNights { Text("At least \(StayText.nights(nights))").appFont(size: 13) }
                    }
                }
            }
            if canEdit, draft.bases.count < StayDraft.maxBases {
                Button { path = [PlacePage()] } label: {
                    Label("Add a Place to Stay", systemImage: "plus.circle").frame(minHeight: 44)
                }
                .accessibilityIdentifier("stay-add-place")
            }
        } header: {
            StyleSectionTitle(title: "Places you're considering")
        } footer: {
            Text("Add the hotels or areas you have in mind.").sectionNote()
        }
    }

    @ViewBuilder
    private func activitiesSection(_ draft: StayDraft, _ trip: StayTrip) -> some View {
        let placed = activities(trip)
        if !placed.isEmpty {
            Section {
                ForEach(placed, id: \.id) { plan in
                    Toggle(isOn: Binding(get: { draft.activities.contains { $0.item == plan.id } },
                                         set: { include(plan.id, $0) })) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(plan.name)
                            Text(plan.day.map { TripHubText.day($0) } ?? "No day yet").appFont(size: 13).foregroundStyle(.secondary)
                        }
                    }
                    .disabled(!canEdit)
                    .accessibilityIdentifier("stay-activity-\(plan.name)")
                    if let activity = draft.activities.first(where: { $0.item == plan.id }) {
                        hoursRows(activity, plan.name)
                    }
                }
            } header: {
                StyleSectionTitle(title: "Plan around")
            } footer: {
                Text("Only plans with a place are listed. A visit with no length counts as \(StayDraft.assumedMinutes) minutes. Opening hours count as the same every day, and only whether the visit fits inside them is checked.").sectionNote()
            }
        }
    }

    @ViewBuilder
    private func hoursRows(_ activity: StayDraft.Activity, _ name: String) -> some View {
        if canEdit {
            StayClockField(title: "Opens, like 09:00", label: "\(name) opens", value: activity.opens) { value in
                changeActivity(activity.item) { $0.opens = value }
            }
            .accessibilityIdentifier("stay-opens-\(name)")
            StayClockField(title: "Closes, like 17:00", label: "\(name) closes", value: activity.closes) { value in
                changeActivity(activity.item) { $0.closes = value }
            }
            .accessibilityIdentifier("stay-closes-\(name)")
        } else if activity.opens != nil || activity.closes != nil {
            Text("Open \(activity.opens ?? "?") to \(activity.closes ?? "?")").appFont(size: 13)
        }
    }

    @ViewBuilder
    private func mapSection(_ draft: StayDraft, _ trip: StayTrip) -> some View {
        let chosen = Set(draft.activities.map(\.item))
        let points = draft.bases.map { StayMapPoint(id: $0.id, name: $0.name, lat: $0.lat, lng: $0.lng, isStay: true) }
            + StayDraft.booked(trip).compactMap { stay in
                stay.lat.flatMap { lat in stay.lng.map { StayMapPoint(id: stay.id, name: stay.hotel, lat: lat, lng: $0, isStay: true) } }
            }
            + activities(trip).filter { chosen.contains($0.id) }.compactMap { plan in
                plan.lat.flatMap { lat in plan.lng.map { StayMapPoint(id: plan.id, name: plan.name, lat: lat, lng: $0, isStay: false) } }
            }
        if !points.isEmpty {
            Section {
                StayMapView(points: points, accent: Theme.current.listBaseColor(root.accentColorHex))
            } header: {
                StyleSectionTitle(title: "Map")
            } footer: {
                Text("Beds are places to stay; numbers are your plans. No routes are drawn.").sectionNote()
            }
        }
    }

    private func travelSection(_ draft: StayDraft) -> some View {
        Section {
            Picker("How you'll travel", selection: Binding(get: { draft.mode ?? "" }, set: { mode in
                change { $0.mode = mode.isEmpty ? nil : mode }
            })) {
                Text("Not given").tag("")
                ForEach(["walk", "transit", "drive"], id: \.self) { Text(StayText.mode($0)).tag($0) }
            }
            .accessibilityIdentifier("stay-mode")
            Picker(draft.mode == "walk" ? "Longest comfortable walk" : "Longest comfortable journey",
                   selection: Binding(get: { draft.longest ?? 0 }, set: { minutes in change { $0.longest = minutes == 0 ? nil : minutes } })) {
                Text("Not given").tag(0)
                ForEach(Set([10, 15, 20, 30, 45, 60, 90, 120] + [draft.longest].compactMap { $0 }).sorted(), id: \.self) {
                    Text(StayText.duration($0)).tag($0)
                }
            }
            .accessibilityIdentifier("stay-longest")
        } header: {
            StyleSectionTitle(title: "Getting around")
        }
        .disabled(!canEdit)
    }

    @ViewBuilder
    private func journeysSection(_ draft: StayDraft, _ trip: StayTrip) -> some View {
        let chosen = Set(draft.activities.map(\.item))
        let ids = draft.bases.map(\.id) + StayDraft.booked(trip).map(\.id) + activities(trip).map(\.id).filter(chosen.contains)
        if ids.count >= 2 {
            Section {
                ForEach(draft.legs, id: \.self) { leg in
                    let from = name(leg.from, draft, trip), to = name(leg.to, draft, trip)
                    HStack {
                        Text("\(from) and \(to): \(StayText.duration(leg.minutes)), typed")
                            .accessibilityIdentifier("stay-journey-\(from)-\(to)")
                        Spacer(minLength: 8)
                        if canEdit {
                            Button(role: .destructive) { change { $0.legs.removeAll { $0 == leg } } } label: {
                                Text("Remove").frame(minWidth: 44, minHeight: 44)
                            }
                            .buttonStyle(.borderless)
                            .accessibilityLabel("Remove the journey time between \(from) and \(to)")
                            .accessibilityIdentifier("stay-journey-remove-\(from)-\(to)")
                        }
                    }
                }
                if canEdit {
                    placePicker("From", $journeyFrom, ids, draft, trip).accessibilityIdentifier("stay-journey-from")
                    placePicker("To", $journeyTo, ids, draft, trip).accessibilityIdentifier("stay-journey-to")
                    TextField("Minutes", text: $journeyMinutes)
                        #if canImport(UIKit)
                        .keyboardType(.numberPad)
                        #endif
                        .frame(minHeight: 44)
                        .accessibilityLabel("Journey minutes")
                        .accessibilityIdentifier("stay-journey-minutes")
                    Button { addJourney() } label: {
                        Text("Add Journey Time").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }
                    .disabled(!canAddJourney(ids, draft))
                    .accessibilityIdentifier("stay-journey-add")
                }
            } header: {
                StyleSectionTitle(title: "Journey times you know")
            } footer: {
                Text("A time you type is used both ways, instead of an estimate.").sectionNote()
            }
        }
    }

    private func placePicker(_ title: String, _ selection: Binding<String>, _ ids: [String], _ draft: StayDraft,
                             _ trip: StayTrip) -> some View {
        Picker(title, selection: selection) {
            Text("Choose").tag("")
            ForEach(ids, id: \.self) { Text(name($0, draft, trip)).tag($0) }
        }
    }

    private func newJourney(_ ids: [String]) -> StayDraft.Leg? {
        guard ids.contains(journeyFrom), ids.contains(journeyTo), journeyFrom != journeyTo,
              let minutes = Int(journeyMinutes), (1...1440).contains(minutes) else { return nil }
        return .init(from: journeyFrom, to: journeyTo, minutes: minutes)
    }

    /// The same two places either way are one journey.
    private static func sameJourney(_ a: StayDraft.Leg, _ b: StayDraft.Leg) -> Bool {
        (a.from == b.from && a.to == b.to) || (a.from == b.to && a.to == b.from)
    }

    /// A full list still takes a new time for a journey it has.
    private func canAddJourney(_ ids: [String], _ draft: StayDraft) -> Bool {
        guard let leg = newJourney(ids) else { return false }
        return draft.legs.count < StayDraft.maxLegs || draft.legs.contains { Self.sameJourney($0, leg) }
    }

    private func addJourney() {
        guard let leg = newJourney([journeyFrom, journeyTo]) else { return }
        change { draft in
            draft.legs.removeAll { Self.sameJourney($0, leg) }
            if draft.legs.count < StayDraft.maxLegs { draft.legs.append(leg) }
        }
        journeyMinutes = ""
    }

    private func changeBase(_ id: String, _ edit: (inout StayDraft.Base) -> Void) {
        change { draft in
            if let index = draft.bases.firstIndex(where: { $0.id == id }) { edit(&draft.bases[index]) }
        }
    }

    private func changeActivity(_ id: String, _ edit: (inout StayDraft.Activity) -> Void) {
        change { draft in
            if let index = draft.activities.firstIndex(where: { $0.item == id }) { edit(&draft.activities[index]) }
        }
    }

    @ViewBuilder
    private func optionSections(_ result: StayResult, _ draft: StayDraft, _ trip: StayTrip) -> some View {
        if result.status != "ok" {
            Section { Text(StayText.refusal(result.refusal)).foregroundStyle(Color.warningText) }
        } else {
            if let ruled = result.ruledOut {
                Section {
                    ForEach(ruled, id: \.base) { Text(StayText.ruledOut(name($0.base, draft, trip), $0.nights)) }
                }
            }
            ForEach(result.options ?? [], id: \.stays) { option in
                Section {
                    if let plan = option.plan {
                        optionRows(plan, option, result, draft, trip)
                    } else {
                        Text(StayText.unavailable(option.unavailable)).appFont(size: 13).foregroundStyle(.secondary)
                    }
                } header: {
                    StyleSectionTitle(title: StayText.bases(option.stays))
                }
            }
        }
    }

    @ViewBuilder
    private func optionRows(_ plan: StayPlan, _ option: StayOption, _ result: StayResult, _ draft: StayDraft, _ trip: StayTrip) -> some View {
        let count = option.stays
        VStack(alignment: .leading, spacing: 4) {
            if let suggested = result.suggested, suggested.stays == count {
                Label(StayText.why(suggested.reasons), systemImage: "lightbulb").appFont(size: 13, weight: .semibold)
            }
            if let behind = option.behind { Text(StayText.behind(behind)).appFont(size: 13) }
            ForEach(plan.stays, id: \.from) { block in
                Text("\(name(block.baseId, draft, trip)): \(StayText.nights(block.nights)) from \(TripHubText.day(block.from))")
            }
            ForEach(StayText.travel(plan.travel) + StayText.cost(plan.cost), id: \.self) { Text($0).appFont(size: 13) }
            if plan.transfers > 0 { Text(plan.transfers == 1 ? "1 change of place" : "\(plan.transfers) changes of place").appFont(size: 13) }
            ForEach(plan.leftOut, id: \.id) { Text(StayText.leftOut(name($0.id, draft, trip), $0.reason)).appFont(size: 13) }
            ForEach(StayText.checks(plan), id: \.self) { Text($0).appFont(size: 13) }
        }
        .accessibilityElement(children: .combine)
        .accessibilityIdentifier("stay-option-\(count)")
        if canEdit {
            Button { choose(plan, trip) } label: {
                Text("Choose This").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            }
            .accessibilityLabel("Choose \(StayText.bases(count))")
            .accessibilityIdentifier("stay-choose-\(count)")
        }
    }

    @ViewBuilder
    private func choiceSection(_ draft: StayDraft, _ trip: StayTrip) -> some View {
        Section {
            if draft.stays.isEmpty {
                Text("Nothing chosen yet.").appFont(size: 13).foregroundStyle(.secondary)
            } else {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(draft.stays, id: \.from) { stay in
                        Text("\(name(stay.base, draft, trip)): \(StayText.nights(stay.nights)) from \(TripHubText.day(stay.from))")
                    }
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("stay-choice")
            }
            if canEdit {
                Button { save() } label: { Text("Save Draft").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading) }
                    .disabled(draft == stored)
                    .accessibilityIdentifier("stay-save")
                if !draft.stays.isEmpty {
                    Button { Task { await makePreview() } } label: {
                        Text("Review and Add to Trip").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }
                    .accessibilityIdentifier("stay-review")
                }
            }
            if let message { Label(message, systemImage: "checkmark.circle.fill").appFont(size: 13) }
        } header: {
            StyleSectionTitle(title: "Your choice")
        }
    }

    @ViewBuilder
    private func previewSection(_ acceptance: StayAcceptance, days: [String: String], _ draft: StayDraft, _ trip: StayTrip) -> some View {
        Section {
            if acceptance.status != "ok" {
                Text(StayText.refusal(acceptance.refusal)).foregroundStyle(Color.warningText)
            } else {
                VStack(alignment: .leading, spacing: 4) {
                    if acceptance.stays.isEmpty { Text("These stays are already on the trip.") }
                    ForEach(acceptance.stays, id: \.checkInID) { stay in
                        Text("Check in: \(name(stay.base, draft, trip)), \(TripHubText.day(stay.checkIn))")
                        Text("Check out: \(name(stay.base, draft, trip)), \(TripHubText.day(stay.checkOut))")
                    }
                    ForEach(acceptance.days, id: \.item) { write in
                        Text("\(name(write.item, draft, trip)) goes on \(TripHubText.day(write.day))")
                    }
                    if !acceptance.leftAlone.isEmpty {
                        Text("Left where they are: \(acceptance.leftAlone.map { name($0, draft, trip) }.joined(separator: ", "))")
                    }
                    Text("Nothing is booked. No price or reference is added.").appFont(size: 13).foregroundStyle(.secondary)
                }
                .accessibilityElement(children: .combine)
                .accessibilityIdentifier("stay-preview")
                Button { accept(days) } label: {
                    Text("Add to Trip").appFont(size: 17, weight: .semibold).frame(maxWidth: .infinity, minHeight: 44)
                }
                .accessibilityIdentifier("stay-add-to-trip")
            }
        } header: {
            StyleSectionTitle(title: "What will be added")
        }
    }

    // MARK: Changes to the draft

    /// Anything that changes what was compared drops the comparison and the preview.
    private func change(_ edit: (inout StayDraft) -> Void) {
        guard var next = draft else { return }
        edit(&next)
        draft = next
        result = nil
        review = nil
        message = nil
        errorText = nil
    }

    private func add(_ place: Place) {
        change { draft in
            let used = Set(draft.bases.map(\.id))
            let id = (1...).lazy.map { "b\($0)" }.first { !used.contains($0) } ?? "b1"
            draft.bases.append(.init(id: id, name: place.name, address: place.address, lat: place.latitude, lng: place.longitude,
                                     zone: place.timeZoneID))
        }
    }

    private func remove(_ id: String) {
        prices[id] = nil
        change { draft in
            draft.bases.removeAll { $0.id == id }
            draft.legs.removeAll { $0.from == id || $0.to == id }
            draft.stays.removeAll { $0.base == id }
        }
    }

    private func setPrice(_ text: String, _ id: String) {
        prices[id] = text
        change { draft in
            guard let index = draft.bases.firstIndex(where: { $0.id == id }) else { return }
            let code = draft.bases[index].price?.currency ?? currency
            // An amount that can't be read yet counts as no price.
            let minor = MinorUnits.parseExact(text, code: code).flatMap { (0...StayPlanner.maxMinor).contains($0) ? $0 : nil }
            draft.bases[index].price = minor.map { StayPrice(minor: $0, currency: code) }
        }
    }

    private func include(_ id: String, _ on: Bool) {
        change { draft in
            draft.activities.removeAll { $0.item == id }
            if on, draft.activities.count < StayDraft.maxActivities { draft.activities.append(.init(item: id)) }
        }
    }

    private func choose(_ plan: StayPlan, _ trip: StayTrip) {
        guard let draft else { return }
        let chosen = draft.choosing(plan, trip)
        self.draft = chosen
        review = nil
        message = nil
    }

    private func planned() async -> StayResult? {
        guard let draft else { return nil }
        let trip = self.trip
        let input = draft.setup(trip, estimates: draft.estimates(trip)).input
        return await Task.detached(priority: .userInitiated) { StayPlanner.plan(input) }.value
    }

    private func compare() async {
        comparing = true
        errorText = nil
        let started = draft
        let found = await planned()
        comparing = false
        // Changed while it was worked out: the outcome is about another draft.
        guard draft == started else { return }
        result = found
        if let found, found.status == "ok" { AccessibilityNotification.Announcement("Options compared").post() }
    }

    private func save() {
        errorText = nil
        do {
            guard try StayDrafts.save(draft, on: root, context: modelContext) else {
                errorText = "Couldn't save this draft."
                return
            }
            stored = draft
            message = "Draft saved on the trip."
            AccessibilityNotification.Announcement("Draft saved").post()
        } catch {
            errorText = "Couldn't save this draft."
        }
    }

    /// The stays and, from the option they came from, a day for each activity that has none.
    private func makePreview() async {
        guard let draft else { return }
        var found = result
        if found == nil { found = await planned() }
        guard self.draft == draft else { return }
        let trip = self.trip
        let option = found?.options?.compactMap(\.plan).first { draft.choosing($0, trip).stays == draft.stays }
        var days: [String: String] = [:]
        for day in option?.stays.flatMap(\.days) ?? [] {
            for place in day.places { days[place] = day.date }
        }
        review = (draft.accept(trip, days: days), days)
    }

    private func accept(_ days: [String: String]) {
        errorText = nil
        do {
            guard try StayDrafts.save(draft, on: root, context: modelContext),
                  let acceptance = try StayDrafts.accept(on: root, days: days, in: lists, context: modelContext),
                  acceptance.status == "ok" else {
                errorText = "Couldn't add these to the trip."
                return
            }
            added = true
            AccessibilityNotification.Announcement("Added to the trip. Nothing has been booked.").post()
        } catch {
            errorText = "Couldn't add these to the trip."
        }
    }
}
