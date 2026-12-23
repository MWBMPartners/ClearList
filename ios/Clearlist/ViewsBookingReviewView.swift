//
//  ViewsBookingReviewView.swift
//  Clearlist
//
//  Import bookings with AI (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.11): phase 3, Review
//  Booking. A `Form` of the proposals and one row per plan the booking made; nothing is written until Add. Every
//  string from the booking is shown with `Text(verbatim:)` (plain text: no markdown, no links). Android:
//  `feature/trip` `BookingReviewScreen.kt`.
//

#if canImport(UIKit)
import SwiftData
import SwiftUI

struct BookingReviewView: View {
    @ObservedObject var model: BookingImportModel
    let lists: [ClearList]
    let onAdd: () -> Void

    @State private var editing: String?

    private var isShared: Bool { if case .shared = model.target { true } else { false } }

    var body: some View {
        if let review = model.review {
            Form {
                Group {
                    Section {
                        Text("Read by AI from what you shared. Check times and places before you travel.")
                            .font(.app(.footnote)).foregroundStyle(.secondary)
                            .accessibilityIdentifier("booking-note")
                        if model.read?.truncated == true {
                            Text("Only the first 20 bookings were read.")
                                .font(.app(.footnote)).foregroundStyle(.secondary)
                                .accessibilityIdentifier("booking-truncated")
                        }
                    }
                    if isShared { targetSection }
                    if let dates = review.tripDates { tripDatesSection(review, dates) }
                    if !review.stops.isEmpty { stopsSection(review) }
                    plansSection(review)
                }
                .styledRow()
            }
            .styledList()
            .accessibilityIdentifier("booking-review")
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button(action: onAdd) { Text(verbatim: review.addLabel).bold() }
                        // While another "Add to" trip is being prepared the review is still the old trip's.
                        .disabled(!review.canAdd || model.adding || model.findingPlaces)
                        .accessibilityIdentifier("booking-add")
                }
            }
            .sheet(item: Binding(get: { editing.map(EditKey.init) }, set: { editing = $0?.key })) { item in
                BookingRowEditor(model: model, key: item.key, index: index(of: item.key))
            }
        }
    }

    private struct EditKey: Identifiable {
        let key: String
        var id: String { key }
    }

    private func index(of key: String) -> Int { model.review?.drafts.firstIndex { $0.key == key } ?? 0 }

    // MARK: Sections

    /// "Add to": the person's trips, then New Trip. The row says "Trip", so the header isn't said twice.
    private var targetSection: some View {
        Section("Add to") {
            Picker("Trip", selection: Binding(get: { model.tripChoice },
                                                set: { choice in Task { await model.choose(choice, lists: lists) } })) {
                ForEach(BookingTripContext.importableTrips(in: lists), id: \.id) { trip in
                    Text(verbatim: trip.name).tag(BookingTripChoice.trip(trip.id))
                }
                Text("New Trip").tag(BookingTripChoice.newTrip)
            }
            .accessibilityIdentifier("booking-target")
        }
    }

    private func tripDatesSection(_ review: BookingReview, _ dates: BookingTripDates) -> some View {
        Section("Trip Dates") {
            Toggle(isOn: Binding(get: { review.acceptsTripDates }, set: { on in model.mutate { $0.setTripDates(on) } })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: "Set the trip's dates to \(TripText.dayRange(first: dates.firstDay, last: dates.lastDay))")
                    if let city = dates.city {
                        Text(verbatim: "in \(city)").font(.app(.footnote)).foregroundStyle(.secondary)
                    }
                }
            }
            // A new trip always takes its dates.
            .disabled(model.tripChoice == .newTrip)
            .accessibilityIdentifier("booking-trip-dates")
        }
    }

    private func stopsSection(_ review: BookingReview) -> some View {
        Section("New Stops") {
            ForEach(Array(review.stops.enumerated()), id: \.offset) { index, stop in
                Toggle(isOn: Binding(get: { review.acceptsStop(index) }, set: { on in model.mutate { $0.setStop(index, on) } })) {
                    Text(verbatim: "Add a stop for \(stop.name), \(TripText.dayRange(first: stop.firstDay, last: stop.lastDay))")
                }
                .accessibilityIdentifier("booking-stop-\(index)")
            }
        }
    }

    private func plansSection(_ review: BookingReview) -> some View {
        Section("Plans") {
            let drafts = review.drafts
            ForEach(Array(drafts.enumerated()), id: \.element.key) { index, draft in
                row(draft, index: index, review: review)
            }
        }
    }

    // MARK: A plan row

    private func row(_ draft: BookingDraft, index: Int, review: BookingReview) -> some View {
        let target = BookingRowText.targetLine(draft, choices: review.choices, tripName: tripName(review))
        // F8 §2: a hotel near another stop than its dates says so, one tap from moving there (in its editor).
        let near = review.nearStop(draft)
        let label = BookingRowText.spokenLabel(draft, targetLine: target, nearStop: near?.name)
        return HStack(alignment: .top, spacing: 12) {
            Button { model.mutate { $0.setIncluded(draft.key, !draft.included) } } label: {
                Image(systemName: draft.included ? "checkmark.circle.fill" : "circle")
                    .font(.app(size: 22))
                    .foregroundStyle(draft.included ? Theme.current.accent : .secondary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            // One name for the control and its state as the value: "Include in Trip, On, switch button".
            .accessibilityLabel("Include in Trip")
            .accessibilityValue(draft.included ? "On" : "Off")
            .accessibilityAddTraits(.isToggle)
            .accessibilityIdentifier("booking-row-toggle-\(index)")

            Button { editing = draft.key } label: {
                HStack(alignment: .top, spacing: 10) {
                    Image(systemName: BookingText.symbol(draft.kind)).foregroundStyle(.secondary).frame(width: 24)
                        .accessibilityHidden(true)
                    BookingRowWords(draft: draft, target: target, index: index, nearStop: near?.name)
                        .frame(maxWidth: .infinity, alignment: .leading)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(label)
            .accessibilityValue(draft.included ? "included" : "not included")
            .accessibilityAddTraits(.isButton)
            .accessibilityAction(named: draft.included ? "Exclude" : "Include") {
                model.mutate { $0.setIncluded(draft.key, !draft.included) }
            }
            .accessibilityAction(named: "Edit") { editing = draft.key }
            .accessibilityActions {
                if let near {
                    Button { model.mutate { $0.moveToNearStop(draft.key) } } label: { Text(verbatim: "Move to \(near.name)") }
                }
            }
            .accessibilityIdentifier("booking-row-\(index)")
        }
    }

    private func tripName(_ review: BookingReview) -> String {
        review.choices.first { $0.target == .notInStop }?.name ?? review.choices.first?.name ?? "Trip"
    }
}

/// A plan row's words: the name (17 pt, scaling with Dynamic Type, 2 lines), line 2, the target line and the badges.
/// Every booking string is `Text(verbatim:)`, so markdown in it stays as typed and nothing in it becomes a link
/// (`BookingImportFlowTests.rowWordsRenderAsTypedNotAsMarkdown` renders this view to check).
struct BookingRowWords: View {
    let draft: BookingDraft
    let target: String
    let index: Int
    /// F8 §2: the stop the hotel is near, when its dates put it elsewhere.
    var nearStop: String?
    var locale: Locale = .current

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            Text(verbatim: draft.name).appFont(size: 17).foregroundStyle(.primary).lineLimit(2)
            Text(verbatim: BookingRowText.detailLine(draft, locale: locale)).font(.app(.subheadline)).foregroundStyle(.secondary)
            Text(verbatim: target).font(.app(.subheadline)).foregroundStyle(.secondary)
            if draft.flags.duplicate {
                Text("Already in the trip").font(.app(.caption)).foregroundStyle(Color.warningText)
                    .accessibilityIdentifier("booking-duplicate-\(index)")
            }
            if draft.flags.zoneGuessed {
                Text("Check the time: the time zone was guessed").font(.app(.caption)).foregroundStyle(Color.warningText)
            }
            if let nearStop {
                Text(verbatim: "Near \(nearStop): check the stop").font(.app(.caption)).foregroundStyle(Color.warningText)
                    .accessibilityIdentifier("booking-near-stop-\(index)")
            }
        }
    }
}

// MARK: - The row editor

struct BookingRowEditor: View {
    @ObservedObject var model: BookingImportModel
    let key: String
    let index: Int

    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var loaded = false

    private var draft: BookingDraft? { model.review?.drafts.first { $0.key == key } }

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    Section("Name") {
                        TextField("Name", text: $name)
                            .onChange(of: name) { _, new in
                                let cut = ServerBounds.text(new, limit: ServerBounds.nameLength)
                                if cut != new { name = cut }
                                model.mutate { $0.rename(key, to: cut) }
                            }
                            .accessibilityIdentifier("booking-edit-name")
                    }
                    if let review = model.review {
                        Section {
                            Picker("Stop", selection: Binding(get: { draft?.target ?? .notInStop },
                                                              set: { target in model.mutate { $0.retarget(key, to: target) } })) {
                                ForEach(review.choices, id: \.target) { choice in
                                    Text(verbatim: choice.target == .notInStop ? "\(choice.name) · not in a stop" : choice.name)
                                        .tag(choice.target)
                                }
                            }
                            .accessibilityIdentifier("booking-edit-stop")
                            // F8 §2: the hotel's stop by where it is, one tap away; its check-in and check-out move together.
                            if let draft, let near = review.nearStop(draft) {
                                Button { model.mutate { $0.moveToNearStop(key) } } label: { Text(verbatim: "Move to \(near.name)") }
                                    .accessibilityIdentifier("booking-edit-near-stop")
                            }
                        } header: {
                            Text("Stop")
                        } footer: {
                            if let draft, let near = review.nearStop(draft) {
                                Text(verbatim: "The hotel is near \(near.name), not the stop its dates are in.")
                            }
                        }
                    }
                    Section {
                        Toggle("Include", isOn: Binding(get: { draft?.included ?? false },
                                                        set: { on in model.mutate { $0.setIncluded(key, on) } }))
                            .accessibilityIdentifier("booking-edit-include")
                    }
                }
                .styledRow()
            }
            .styledList()
            .navigationTitle("Edit Plan")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }.bold().accessibilityIdentifier("booking-edit-done")
                }
            }
            .onAppear {
                guard !loaded else { return }
                loaded = true
                name = draft?.name ?? ""
            }
        }
        .accessibilityIdentifier("booking-row-edit-\(index)")
        .presentationDetents([.medium, .large])
    }
}
#endif
