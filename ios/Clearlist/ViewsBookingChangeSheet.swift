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
    /// The inbox action this is part of. Each part can then be declined too, and the answers are kept with it.
    var action: UUID?
}

struct BookingChangeSheet: View {
    let request: BookingChangeRequest
    /// On closing: whether the person accepted anything.
    var closed: (Bool) -> Void = { _ in }

    var body: some View {
        TripTreeReader(rootID: request.rootID) { lists in
            BookingChangeContent(request: request, lists: lists, closed: closed)
        }
    }
}

private struct BookingChangeContent: View {
    let request: BookingChangeRequest
    let lists: [ClearList]
    let closed: (Bool) -> Void

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dismiss) private var dismiss
    /// The first comparison: its fields are the rows, and only it can tell what the person edited.
    @State private var first: BookingComparison?
    @State private var said: BookingSaid?
    @State private var done: [String: BookingChangeText.State] = [:]
    @State private var cleared = false
    @State private var cancelled = false
    @State private var declinedCancel = false
    @State private var errorText: String?

    private var item: ListItem? {
        let item = TripTree.tree(rootID: request.rootID, in: lists).lazy.flatMap(TripPlanEdits.plans(of:))
            .first { $0.id == request.itemID }
        return item.map { TripBookingEdits.checkIn(for: $0, in: lists) }
    }

    private var answers: [String: Bool] { request.action.map { InboxStore.shared.bookingAnswers().answers(for: $0) } ?? [:] }

    private func part(_ item: ListItem, _ change: BookingFieldChange) -> String {
        InboxBooking.keys(plan: item.id.uuidString.lowercased(),
                          BookingChangeResult(verdict: "amendment", reasons: [], changes: [change], ask: false))[0]
    }

    private func cancelPart(_ item: ListItem) -> String {
        InboxBooking.keys(plan: item.id.uuidString.lowercased(),
                          BookingChangeResult(verdict: "cancellation", reasons: [], changes: [], ask: true))[0]
    }

    private func record(_ part: String, accepted: Bool) {
        if let action = request.action { InboxStore.shared.bookingAnswers().record(part, accepted: accepted, for: action) }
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
        .onDisappear { closed(cancelled || done.values.contains { $0 != .offered }) }
        .task(id: item?.id) {
            guard first == nil, let item else { return }
            said = request.said ?? item.bookingSaid
            let comparison = BookingPlan.compare(input(item))
            // What was answered before stays answered, so nothing is applied twice.
            let answers = answers
            for change in comparison.result.changes {
                if let accepted = answers[part(item, change)] { done[change.field] = accepted ? .kept : .declined }
            }
            cancelled = answers[cancelPart(item)] == true
            declinedCancel = answers[cancelPart(item)] == false
            first = comparison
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
                } else if declinedCancel {
                    Label(BookingChangeText.status(.declined), systemImage: "minus.circle")
                } else {
                    if canEdit {
                        Button(role: .destructive) { cancel(item) } label: {
                            Label("Cross Out the Booking", systemImage: "strikethrough").frame(minHeight: 44)
                        }
                        .accessibilityIdentifier("booking-cancel")
                    }
                    if request.action != nil {
                        Button {
                            record(cancelPart(item), accepted: false)
                            declinedCancel = true
                        } label: {
                            Label("Keep the Booking", systemImage: "minus.circle").frame(minHeight: 44)
                        }
                        .accessibilityIdentifier("booking-keep-booking")
                    }
                }
            } footer: {
                Text("It stays on the trip, crossed out. A plan you've ticked is left as it is.").sectionNote()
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
                      systemImage: row.state == .kept ? "exclamationmark.triangle"
                          : row.state == .declined ? "minus.circle" : "checkmark.circle.fill")
                    .appFont(size: 13)
            } else {
                if canEdit {
                Button { Task { await accept(change, item) } } label: {
                    Text("Use \(new)").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
                .accessibilityLabel("Accept the new \(name.lowercased()): \(new)")
                .accessibilityIdentifier("booking-accept-\(change.field)")
                }
                if request.action != nil {
                    Button {
                        record(part(item, change), accepted: false)
                        done[change.field] = .declined
                        remember(item)
                    } label: {
                        Text("Keep as It Is").frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }
                    .accessibilityLabel("Keep the \(name.lowercased()) as it is")
                    .accessibilityIdentifier("booking-keep-\(change.field)")
                }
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
            // For an inbox action, what the message said is kept only once nothing on this plan is left to answer: kept
            // sooner, the changes still to answer would read as the person's own edits.
            let edit = try TripBookingEdits.accept([change], input(item), on: item, place: place,
                                                   remembers: request.remembers && request.action == nil,
                                                   in: lists, context: modelContext)
            done[change.field] = BookingChangeText.state(change.field, edit)
            if edit.cleared.contains("end") { cleared = true }
            record(part(item, change), accepted: done[change.field] != .kept)
            remember(item)
            AccessibilityNotification.Announcement(BookingChangeText.status(done[change.field] ?? .kept)).post()
        } catch {
            errorText = "Couldn't save the change."
        }
    }

    /// Once every change on this plan is answered and one was accepted, what the message said is kept on it.
    private func remember(_ item: ListItem) {
        guard request.action != nil, request.remembers else { return }
        let id = item.id.uuidString.lowercased()
        guard InboxBooking.remembers(plan: id, BookingPlan.compare(input(item)).result, answers: answers) else { return }
        item.bookingSaid = BookingSaid(facts: request.captured, sentAt: request.sentAt)
        do { try modelContext.save() } catch { errorText = "Couldn't save the change." }
    }

    private func cancel(_ item: ListItem) {
        errorText = nil
        do {
            try TripBookingEdits.cancel(item, myName: SharedListSyncEngine.shared.myName, in: lists, context: modelContext)
            cancelled = true
            record(cancelPart(item), accepted: true)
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
        let offered = item.bookingSaid.flatMap { offer($0) }
        let canEdit = item.list.flatMap { stop in lists.first { $0.id == stop.treeRootID } }
            .map { TripAccess(isShared: $0.isSharedRemotely, role: $0.shareRole).canEdit } ?? false
        // Nothing to draw, not even the divider, on a view-only trip with no date and nothing to compare.
        if let stop = item.list, canEdit || offered != nil || TripHubText.cancelBy(item.cancelByText, now: TripTime.epoch(Date())) != nil {
            VStack(alignment: .leading, spacing: 4) {
                Divider()
                CancelByRow(item: item, zone: TripTree.zone(of: stop, in: lists), canEdit: canEdit)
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
