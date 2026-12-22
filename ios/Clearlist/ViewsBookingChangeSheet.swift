//
//  ViewsBookingChangeSheet.swift
//  Clearlist
//
//  What a confirmation says against the plan it is about (ClearList V2 P7-3, API_CONTRACT §18.4 and §18.5): each
//  difference with what the plan says now and what the message says, accepted one at a time; nothing is written before a
//  tap. A cancellation crosses the plan out and never deletes it. The inbox opens it with a `BookingChangeRequest`; the
//  plan's own page does the same with what the last confirmation said. Only V2 screens open it. Words are OWNER REVIEW.
//
//  Identifiers: `booking-change`, `booking-change-<field>`, `booking-accept-<field>`, `booking-cancel`, `booking-done`.
//

import SwiftData
import SwiftUI

/// A message about a booking already on a trip.
struct BookingChangeRequest: Identifiable {
    var id = UUID()
    var rootID: UUID
    /// The booking's plan; a stay's check-out stands for its check-in.
    var itemID: UUID
    var captured: BookingFacts
    /// When the message was sent (seconds since 1970).
    var sentAt: Int?
    /// What the last message said, when the inbox filed it; nil reads what this device kept.
    var said: BookingSaid?
    var cancels = false
    /// The message printed no zone for its cancel-by date, so one was taken.
    var zoneAssumed = false
    /// False when the inbox filed it: the inbox keeps what it said.
    var remembers = true
}

struct BookingChangeSheet: View {
    let request: BookingChangeRequest

    var body: some View {
        TripTreeReader(rootID: request.rootID) { lists in
            BookingChangeContent(request: request, lists: lists)
        }
    }
}

private struct BookingChangeContent: View {
    let request: BookingChangeRequest
    let lists: [ClearList]

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    /// The first comparison: its fields are the rows, and only it can tell what the person edited.
    @State private var first: BookingComparison?
    @State private var said: BookingSaid?
    @State private var done: [String: BookingChangeText.State] = [:]
    @State private var cleared = false
    @State private var cancelled = false
    @State private var errorText: String?

    private var item: ListItem? {
        let item = TripTree.tree(rootID: request.rootID, in: lists).lazy.flatMap(TripPlanEdits.plans(of:))
            .first { $0.id == request.itemID }
        return item.map { TripBookingEdits.checkIn(for: $0, in: lists) }
    }

    private var root: ClearList? { lists.first { $0.id == request.rootID } }
    private var canEdit: Bool { root.map { TripAccess(isShared: $0.isSharedRemotely, role: $0.shareRole).canEdit } ?? false }

    private func input(_ item: ListItem) -> BookingPlanInput {
        TripBookingEdits.input(item, captured: request.captured, sentAt: request.sentAt, said: said, cancels: request.cancels,
                               zoneAssumed: request.zoneAssumed, in: lists)
    }

    var body: some View {
        NavigationStack {
            Form {
                Group {
                    if let item, let first {
                        content(item, first)
                    } else if item == nil {
                        Section { Text("This booking is no longer on the trip.") }
                    }
                    if let errorText {
                        Section { Text(errorText).foregroundStyle(Color.warningText) }
                    }
                }
                .styledRow()
            }
            .styledList()
            .accessibilityIdentifier("booking-change")
            .navigationTitle("Booking Changes")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Done", systemImage: "checkmark") { dismiss() }.accessibilityIdentifier("booking-done")
                }
            }
        }
        .appStyled()
        .task(id: item?.id) {
            guard first == nil, let item else { return }
            said = request.said ?? item.bookingSaid
            first = BookingPlan.compare(input(item))
        }
    }

    @ViewBuilder
    private func content(_ item: ListItem, _ first: BookingComparison) -> some View {
        let theme = Theme.current
        let verdict = first.result.verdict
        Section {
            Text(item.name).appFont(size: 17, weight: .semibold)
            Text(summary(verdict)).appFont(size: 13).foregroundStyle(theme.textSecondary)
            if root?.isSharedRemotely == true, canEdit {
                Text(TripHubText.sharedNote).appFont(size: 13).foregroundStyle(theme.textSecondary)
            }
        }
        if verdict == "cancellation" {
            Section {
                if cancelled {
                    Label("Crossed out. Nothing was deleted.", systemImage: "checkmark.circle.fill")
                } else if canEdit {
                    Button(role: .destructive) { cancel(item) } label: {
                        Label("Cross Out the Booking", systemImage: "strikethrough").frame(minHeight: 44)
                    }
                    .accessibilityIdentifier("booking-cancel")
                }
            } footer: {
                Text("It stays on the trip, crossed out. A plan you've ticked is left as it is.")
            }
        } else if verdict != "unrelated" {
            let rows = BookingChangeText.rows(first: first.result.changes, current: BookingPlan.compare(input(item)).result.changes,
                                              done: done)
            ForEach(rows) { row in changeSection(row, item) }
            if cleared {
                Section { Text("The end time was cleared, because the new start has no time.").appFont(size: 13) }
            }
            if let number = first.unplacedNumber {
                Section { Text("The message gives the number \(number). The plan has nowhere to put it.").appFont(size: 13) }
            }
        }
    }

    private func summary(_ verdict: String) -> String {
        switch verdict {
        case "cancellation": "The message says this booking is cancelled."
        case "duplicate": "Nothing new: the plan already says this."
        case "unrelated": "This message doesn't look like it's about this booking."
        default: "Accept only what you want. Nothing changes until you do."
        }
    }

    private func changeSection(_ row: BookingChangeText.Row, _ item: ListItem) -> some View {
        let change = row.change
        let name = BookingChangeText.field(change.field)
        let old = BookingChangeText.value(change.field, change.old)
        let new = BookingChangeText.value(change.field, change.new)
        let note = BookingChangeText.byHand(change.byHand)
        return Section {
            VStack(alignment: .leading, spacing: 4) {
                Text("Plan: \(old)").appFont(size: 15)
                Text("Message: \(new)").appFont(size: 15, weight: .semibold)
                if let note { Text(note).appFont(size: 13).foregroundStyle(Color.warningText) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("booking-change-\(change.field)")
            if row.state != .offered {
                Label(BookingChangeText.status(row.state),
                      systemImage: row.state == .kept ? "exclamationmark.triangle" : "checkmark.circle.fill")
                    .appFont(size: 13)
            } else if canEdit {
                Button { Task { await accept(change, item) } } label: {
                    Text("Use \(new)").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
                .accessibilityLabel("Accept the new \(name.lowercased()): \(new)")
                .accessibilityIdentifier("booking-accept-\(change.field)")
            }
        } header: {
            StyleSectionTitle(title: name)
        }
    }

    /// One change, one save. A new place is looked up first, so that it has a point on the map.
    private func accept(_ change: BookingFieldChange, _ item: ListItem) async {
        errorText = nil
        var place: Place?
        if change.field == "place" {
            place = await PlanPlaceResolver.resolve(change.new, near: item.list?.effectivePlace)
        }
        guard ListViewSafety.isAvailable(item, in: modelContext) else { return }
        do {
            let edit = try TripBookingEdits.accept([change], input(item), on: item, place: place, remembers: request.remembers,
                                                   in: lists, context: modelContext)
            done[change.field] = BookingChangeText.state(change.field, edit)
            if edit.cleared.contains("end") { cleared = true }
            AccessibilityNotification.Announcement(BookingChangeText.status(done[change.field] ?? .kept)).post()
        } catch {
            errorText = "Couldn't save the change."
        }
    }

    private func cancel(_ item: ListItem) {
        errorText = nil
        do {
            try TripBookingEdits.cancel(item, myName: SharedListSyncEngine.shared.myName, in: lists, context: modelContext)
            cancelled = true
        } catch {
            errorText = "Couldn't save the change."
        }
    }
}

// MARK: - On the plan's own page

/// A booking's cancel-by date, and the way back to what its last confirmation said where this device kept it.
struct BookingPlanRows: View {
    let item: ListItem
    let lists: [ClearList]

    @State private var request: BookingChangeRequest?

    private func offer(_ said: BookingSaid) -> BookingChangeRequest? {
        guard let stop = item.list else { return nil }
        let plan = TripBookingEdits.checkIn(for: item, in: lists)
        let input = TripBookingEdits.input(plan, captured: said.facts, sentAt: said.sentAt, said: said, in: lists)
        guard !BookingPlan.compare(input).result.changes.isEmpty else { return nil }
        return BookingChangeRequest(rootID: stop.treeRootID, itemID: plan.id, captured: said.facts, sentAt: said.sentAt, said: said)
    }

    var body: some View {
        let cancelBy = TripHubText.cancelBy(item.cancelByText, now: TripTime.epoch(Date()))
        let offered = item.bookingSaid.flatMap { offer($0) }
        if cancelBy != nil || offered != nil {
            VStack(alignment: .leading, spacing: 4) {
                Divider()
                if let cancelBy {
                    Text(cancelBy)
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, minHeight: 32, alignment: .leading)
                        .accessibilityIdentifier("plan-cancel-by")
                }
                if let offered {
                    Button { request = offered } label: {
                        Label("Compare with Its Confirmation", systemImage: "doc.on.doc")
                            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("plan-compare-booking")
                }
            }
            .sheet(item: $request) { BookingChangeSheet(request: $0) }
        }
    }
}
