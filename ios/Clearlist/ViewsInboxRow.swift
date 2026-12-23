//
//  ViewsInboxRow.swift
//  Clearlist
//
//  One item in the Smart Inbox sheet (S1-12): where it came from, where it is going, how far it got, and what the
//  person can do about it (confirm, edit, dismiss, undo, answer a question, open the result or the original).
//  The words and rules are in `InboxSheetModel`; the store does the deciding.
//
//  Identifiers (kebab-case, `<id>` is the lower-case import or action id): `inbox-row-<id>`, `inbox-status-<id>`,
//  `inbox-confirm-<id>`, `inbox-edit-<id>`, `inbox-save-<id>`, `inbox-cancel-edit-<id>`, `inbox-dismiss-<id>`,
//  `inbox-undo-<id>`, `inbox-kept-<id>`, `inbox-question-<id>`, `inbox-option-<trip id>`, `inbox-new-trip-<id>`,
//  `inbox-dismiss-capture-<import id>` and its swipe `inbox-swipe-dismiss-<import id>` (a capture with nothing to decide),
//  `inbox-open-<id>`, `inbox-original-<id>`, `inbox-note-<id>`, `inbox-field-<id>-<field>`; S2-02 rules:
//  `inbox-rules-note-<id>` ("Filed by your rule: …"), `inbox-rules-always-<id>` and `inbox-rules-saved-<id>`.
//  S2-11: `inbox-alternatives-<bill id>` with `inbox-alternative-just-me-`, `-split-` and `-dismiss-<bill id>`,
//  `inbox-list-question-<id>`, `inbox-list-option-<list id>`, `inbox-flag-<id>` and `inbox-saved-later-<id>`.
//

import SwiftData
import SwiftUI

/// Where an applied action's result is on this device.
@MainActor
enum InboxDestination {
    case list(UUID)
    case receipt(Receipt)
    case recipe(Recipe)

    var buttonTitle: String {
        switch self {
        case .list, .recipe: return "Open"
        case .receipt: return "Open Receipt"
        }
    }

    /// Looks the new records up by the ids the server allocated (the same on every device).
    static func resolve(_ action: InboxActionRow, in context: ModelContext) -> InboxDestination? {
        guard action.state == "applied" else { return nil }
        let ids = action.payload["new_ids"]
        // A thing of any kind opens at the list its item is on.
        if action.kind == "item.save" || action.kind == "item.set_details" {
            let target = action.kind == "item.save" ? ids?["item"] : action.payload["target"]?["item"]
            guard let id = target?.string.flatMap({ UUID(uuidString: $0) }),
                  let list = (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id })))?.first?.list
            else { return nil }
            return .list(list.treeRootID)
        }
        func uuid(_ json: InboxJSON?) -> UUID? { json?.string.flatMap { UUID(uuidString: $0) } }
        func item(_ id: UUID) -> ListItem? {
            (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id })))?.first
        }
        // A chosen place is what opens; the trip the server proposed only when that new trip was the choice.
        if let chosen = action.chosen, chosen.kind != "newTrip" {
            guard chosen.kind != nil, let id = chosen.id.flatMap(UUID.init(uuidString:)),
                  let list = (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id })))?.first
            else { return nil }
            return .list(list.treeRootID)
        }
        switch action.kind {
        case "trip.add_plans":
            if let trip = uuid(ids?["trip"]) {
                let found = (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == trip })))?.first
                if let found { return .list(found.treeRootID) }
            }
            for plan in ids?["plans"]?.array ?? [] {
                if let id = uuid(plan), let list = item(id)?.list { return .list(list.treeRootID) }
            }
        case "receipt.create":
            guard let id = uuid(ids?["receipt"]) else { return nil }
            if let receipt = (try? context.fetch(FetchDescriptor<Receipt>(predicate: #Predicate { $0.id == id })))?.first { return .receipt(receipt) }
        case "recipe.create":
            guard let id = uuid(ids?["recipe"]) else { return nil }
            if let recipe = Recipe.find(id, in: context) {
                // V2's library keeps a recipe off every list, so it opens its own page.
                if V2Flags.shell() { return .recipe(recipe) }
                if let list = recipe.list { return .list(list.id) }
            }
        case "list.add_link":
            if let id = uuid(ids?["item"]), let list = item(id)?.list { return .list(list.id) }
        case "trip.update_plans", "trip.cancel_plans":
            for plan in action.payload["plans"]?.array ?? [] {
                if let id = uuid(plan["id"]), let list = item(id)?.list { return .list(list.treeRootID) }
            }
        case "receipt.refund":
            guard let id = uuid(action.payload["target"]?["receipt"]) else { return nil }
            if let receipt = (try? context.fetch(FetchDescriptor<Receipt>(predicate: #Predicate { $0.id == id })))?.first { return .receipt(receipt) }
        default:
            break
        }
        return nil
    }
}

private struct ReviewedCapture: Identifiable { var id: UUID }

/// The Booking Changes sheet opened for one action.
private struct ReviewedChange: Identifiable {
    var action: UUID
    var request: BookingChangeRequest
    var id: UUID { action }
}

struct InboxRowView: View {
    let row: InboxRow
    let store: InboxStore
    /// Opens a list or trip on Home (the sheet closes first).
    let openList: (UUID) -> Void
    let openReceipt: (Receipt) -> Void
    var openRecipe: (Recipe) -> Void = { _ in }
    /// Shows the calendar's editor for a chosen action (the sheet owns it: the row moves when it is filed).
    var showCalendar: (UUID, [CalendarDraft]) -> Void = { _, _ in }

    @Environment(\.modelContext) private var modelContext
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var original: InboxOriginalFile?
    /// ClearList V2: the waiting capture being filed by hand.
    @State private var byHand: ReviewedCapture?

    @State private var editingAction: UUID?
    @State private var edits: [String: String] = [:]
    @State private var working = false
    @State private var note: String?
    /// The device's trips an ambiguous booking could belong to, by action.
    @State private var candidates: [UUID: [(id: UUID, name: String)]] = [:]
    /// The lists a shopping action could go on, by action, while the person hasn't picked one (S2-11).
    @State private var listOptions: [UUID: [(id: UUID, name: String)]] = [:]
    /// ClearList V2: confirmations about a booking already on a trip, with something to ask, by action.
    @State private var changes: [UUID: (review: InboxBooking.Review, request: BookingChangeRequest?)] = [:]
    @State private var reviewing: ReviewedChange?
    /// What a rule made from an action says, by action ("Always do this").
    @State private var ruleSaved: [UUID: String] = [:]

    private var rowID: String { row.id.uuidString.lowercased() }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            header
            if row.importID == nil, let id = row.outboxItemID, V2Flags.shell() {
                Button("File by Hand") { byHand = ReviewedCapture(id: id) }
                    .buttonStyle(.borderless)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("inbox-by-hand-\(rowID)")
                    .sheet(item: $byHand) { capture in
                        FileByHandSheet(itemID: capture.id) { Task { await store.refresh() } }
                    }
            }
            if let hold = InboxSheetModel.holdNote(row) {
                Text(hold)
                    .appFont(size: 13)
                    .foregroundStyle(Color.warningText)
                    .fixedSize(horizontal: false, vertical: true)
            }
            let pairs = InboxSheetModel.alternatives(in: row.actions)
            let paired = Set(pairs.flatMap { [$0.expense.id, $0.split.id] })
            ForEach(pairs, id: \.bill) { pair in
                alternativeCard(pair)
            }
            ForEach(row.actions.filter { !paired.contains($0.id) && !InboxSheetModel.isHiddenAlternative($0) }) { action in
                actionCard(action)
            }
            if row.original != nil, let importID = row.importID {
                Button {
                    Task { await showOriginal(importID) }
                } label: {
                    Label("View Original", systemImage: "doc")
                }
                .buttonStyle(.borderless)
                .frame(minHeight: 44)
                .accessibilityIdentifier("inbox-original-\(rowID)")
            }
            if row.canDismiss {
                Button { Task { await dismissCapture() } } label: {
                    // With the bordered style's own padding, 44 points to tap; iOS 26 also draws a half-height sheet 4% smaller.
                    Text("Dismiss").frame(minHeight: 32)
                }
                .buttonStyle(.bordered)
                .disabled(working)
                .accessibilityLabel(InboxSheetModel.dismissLabel(row))
                .accessibilityIdentifier("inbox-dismiss-capture-\(rowID)")
            }
            if let note {
                Text(note)
                    .appFont(size: 13)
                    .foregroundStyle(Color.warningText)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("inbox-note-\(rowID)")
            }
        }
        .padding(.vertical, 6)
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            if row.canDismiss {
                // Not the destructive role: it takes the row away at once, and a refusal or no connection has to leave it.
                Button("Dismiss") { Task { await dismissCapture() } }
                    .tint(.red)
                    .disabled(working)
                    .accessibilityIdentifier("inbox-swipe-dismiss-\(rowID)")
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("inbox-row-\(rowID)")
        .task(id: row.actions.map { "\($0.id)\($0.version)" }) { loadCandidates() }
        .sheet(item: $reviewing) { review in
            BookingChangeSheet(request: review.request) { _ in
                loadCandidates()
                // Closed only once every part is answered; otherwise the next one is still offered.
                if let action = row.actions.first(where: { $0.id == review.action }), let closes = changes[action.id]?.review.closes {
                    Task { await decide(action, closes == "reviewed" ? .reviewed : .dismiss, announce: "Done") }
                }
            }
        }
        .sheet(item: $original) { file in
            InboxOriginalPreview(file: file.url)
                .ignoresSafeArea()
        }
    }

    // MARK: Header

    private var header: some View {
        VStack(alignment: .leading, spacing: 2) {
            // At the largest text the status goes under the name, which shows whole.
            let large = typeSize.isAccessibilitySize
            let layout = large ? AnyLayout(VStackLayout(alignment: .leading, spacing: 2))
                : AnyLayout(HStackLayout(alignment: .firstTextBaseline))
            layout {
                Text(InboxSheetModel.title(row))
                    .appFont(size: 17, weight: .semibold)
                    .lineLimit(large ? nil : 2)
                if !large { Spacer(minLength: 8) }
                Text(InboxSheetModel.statusLabel(row))
                    .appFont(size: 13, weight: .medium)
                    .foregroundStyle(row.isUnresolved ? Color.warningText : Color.secondary)
                    .accessibilityIdentifier("inbox-status-\(rowID)")
            }
            Text(InboxSheetModel.sourceLine(row))
                .appFont(size: 13)
                .foregroundStyle(.secondary)
        }
        .accessibilityElement(children: .combine)
    }

    // MARK: Actions

    @ViewBuilder
    private func actionCard(_ action: InboxActionRow) -> some View {
        if InboxSheetModel.isSavedForLater(action) {
            // A typed draft the server keeps for a module the app doesn't have yet: a quiet note, nothing to confirm.
            Text(InboxSheetModel.savedForLaterNote)
                .appFont(size: 13)
                .foregroundStyle(.secondary)
                .accessibilityIdentifier("inbox-saved-later-\(action.id.uuidString.lowercased())")
        } else if action.kind.hasPrefix("item.") && action.state == "dismissed" {
            // Nothing is shown for what was turned down.
            EmptyView()
        } else if action.kind == "item.save" && action.state == "proposed" {
            InboxItemSaveCard(action: action, store: store, working: $working, finished: { finish($0, of: action.id) }) {
                dismissButton(action)
            }
        } else if action.kind == "item.set_details" && action.state == "proposed" {
            InboxSetDetailsCard(action: action, store: store, working: $working, finished: { finish($0, of: action.id) }) {
                dismissButton(action)
            }
        } else {
            proposalCard(action)
        }
    }

    private func dismissButton(_ action: InboxActionRow) -> some View {
        Button("Dismiss") { Task { await decide(action, .dismiss) } }
            .buttonStyle(.bordered)
            .frame(minHeight: 44)
            .disabled(working)
            .accessibilityIdentifier("inbox-dismiss-\(action.id.uuidString.lowercased())")
    }

    /// An expense and a draft split of one receipt, shown as one choice: "Just Me" or "Split It" (CONTRACT section 8).
    @ViewBuilder
    private func alternativeCard(_ pair: InboxSheetModel.AlternativePair) -> some View {
        let bill = pair.bill.uuidString.lowercased()
        VStack(alignment: .leading, spacing: 8) {
            Text(InboxSheetModel.alternativePrompt)
                .appFont(size: 15, weight: .semibold)
                .accessibilityIdentifier("inbox-alternatives-\(bill)")
            ForEach([pair.expense, pair.split]) { action in
                Label(InboxSheetModel.destination(action), systemImage: icon(for: action.kind))
                    .appFont(size: 15)
                    .fixedSize(horizontal: false, vertical: true)
                fieldList(action, id: action.id.uuidString.lowercased())
                flagNotes(action, id: action.id.uuidString.lowercased())
            }
            HStack {
                Button(InboxSheetModel.justMeLabel) { Task { await decide(pair.expense, .confirm) } }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("inbox-alternative-just-me-\(bill)")
                Button(InboxSheetModel.splitItLabel) { Task { await decide(pair.split, .confirm) } }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("inbox-alternative-split-\(bill)")
                Button("Dismiss") {
                    Task {
                        await decide(pair.expense, .dismiss)
                        await decide(pair.split, .dismiss)
                    }
                }
                .buttonStyle(.bordered)
                .accessibilityIdentifier("inbox-alternative-dismiss-\(bill)")
            }
            .frame(minHeight: 44)
            .disabled(working)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .styledCard()
    }

    /// One line each for the flags that keep a proposal in review (`zone_assumed`, `recurrence_ignored`, `not_booked`,
    /// `truncated`).
    @ViewBuilder
    private func flagNotes(_ action: InboxActionRow, id: String) -> some View {
        ForEach(InboxSheetModel.reviewFlagNotes(action), id: \.self) { note in
            Text(note)
                .appFont(size: 13)
                .foregroundStyle(Color.warningText)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("inbox-flag-\(id)")
        }
    }

    @ViewBuilder
    private func proposalCard(_ action: InboxActionRow) -> some View {
        let id = action.id.uuidString.lowercased()
        let choosing = store.canChoose && action.takesDestination && action.state == "proposed"
            && changes[action.id]?.review.holdsConfirm != true
        VStack(alignment: .leading, spacing: 8) {
            // Where it goes is the chooser's to say, or the choice's.
            if !choosing && action.chosen == nil {
                Label(InboxSheetModel.destination(action), systemImage: icon(for: action.kind))
                    .appFont(size: 15)
                    .fixedSize(horizontal: false, vertical: true)
            }
            if InboxActionKind(rawValue: action.kind)?.isReconciling == true { InboxReconcileDetail(action: action, id: id) }
            else { fieldList(action, id: id) }
            flagNotes(action, id: id)
            if let booking = changes[action.id], action.state == "proposed", booking.request != nil || !booking.review.add.isEmpty {
                Text("This is about a booking already on a trip.")
                    .appFont(size: 13)
                    .fixedSize(horizontal: false, vertical: true)
                if let request = booking.request {
                    Button("Review Booking Changes") { reviewing = ReviewedChange(action: action.id, request: request) }
                        .buttonStyle(.borderedProminent)
                        .frame(minHeight: 44)
                        .disabled(working)
                        .accessibilityIdentifier("inbox-review-booking-\(id)")
                } else {
                    Text("Only the plans that aren't on a trip yet will be added.")
                        .appFont(size: 13)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("inbox-only-new-\(id)")
                }
            }
            // The chooser shows one reason, which may be this note.
            if !choosing, let ruleNote = InboxRulesText.ruleNote(action) {
                Text(ruleNote)
                    .appFont(size: 13)
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("inbox-rules-note-\(id)")
            }
            if let destination = action.chosen, action.state != "proposed" {
                InboxChosenView(action: action, destination: destination, store: store, working: $working,
                                showCalendar: showCalendar, finished: { finish($0, of: action.id) })
            }
            switch action.state {
            case "proposed":
                if choosing { chooser(action, id: id) } else { proposalControls(action, id: id) }
            case "approved", "applying":
                if action.chosen == nil { Text("Adding…").appFont(size: 13).foregroundStyle(.secondary) }
            case "applied": appliedControls(action, id: id)
            default: EmptyView()
            }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .styledCard()
    }

    /// A proposal whose place the person chooses: the fields can still be edited first.
    @ViewBuilder
    private func chooser(_ action: InboxActionRow, id: String) -> some View {
        if let question = InboxSheetModel.question(of: action) {
            Text(question.prompt)
                .appFont(size: 15, weight: .semibold)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("inbox-question-\(id)")
        }
        InboxChooserView(action: action, store: store, details: row.details, ruleNote: InboxRulesText.ruleNote(action),
                         working: $working, correction: { try correction(of: action) }, finished: { outcome in
                             if case .done = outcome { editingAction = nil; edits = [:] }
                             finish(outcome, of: action.id)
                         }) {
            if editingAction == action.id {
                Button("Cancel Editing") { editingAction = nil; edits = [:] }
                    .buttonStyle(.bordered)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("inbox-cancel-edit-\(id)")
            } else if InboxSheetModel.fields(action).contains(where: \.isEditable) {
                Button("Edit…") { edits = [:]; editingAction = action.id }
                    .buttonStyle(.bordered)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("inbox-edit-\(id)")
            }
            Button("Dismiss") { Task { await decide(action, .dismiss) } }
                .buttonStyle(.bordered)
                .frame(minHeight: 44)
                .accessibilityIdentifier("inbox-dismiss-\(id)")
        }
    }

    private func correction(of action: InboxActionRow) throws -> InboxJSON? {
        guard editingAction == action.id, !edits.isEmpty else { return nil }
        return action.inApplyShape(try InboxSheetModel.corrected(action.payload, edits: edits))
    }

    private func finish(_ outcome: InboxStore.ChoiceOutcome, of action: UUID) {
        switch outcome {
        case .refused(let message):
            note = message
            AccessibilityNotification.Announcement(message).post()
        case .done(let drafts):
            note = nil
            if !drafts.isEmpty { showCalendar(action, drafts) }
        }
    }

    private func icon(for kind: String) -> String {
        switch kind {
        case "trip.add_plans": return "airplane"
        case "receipt.create": return "receipt"
        case "recipe.create": return "fork.knife"
        case "list.add_link": return "link"
        case "trip.update_plans": return "arrow.triangle.2.circlepath"
        case "trip.cancel_plans": return "xmark.circle"
        case "receipt.refund": return "arrow.uturn.backward.circle"
        case "expense.create": return "creditcard"
        case "bill.draft_split": return "person.2"
        case "list.add_items": return "cart"
        case "item.save": return "square.and.arrow.down"
        case "item.set_details": return "list.bullet.rectangle"
        default: return "tray"
        }
    }

    @ViewBuilder
    private func fieldList(_ action: InboxActionRow, id: String) -> some View {
        let editing = editingAction == action.id
        // With the place being chosen, the trip the server proposed isn't the answer.
        let choosing = store.canChoose && action.takesDestination && action.state == "proposed"
        let elsewhere = action.chosen.map { $0.kind != "newTrip" } ?? false
        let fields = InboxSheetModel.fields(action, readable: choosing || action.chosen != nil).filter { field in
            !((choosing || elsewhere) && (field.id.hasPrefix("new_trip.") || field.id == "list_hint"))
        }
        ForEach(fields) { field in
            if editing && field.isEditable {
                VStack(alignment: .leading, spacing: 2) {
                    Text(field.label).appFont(size: 12).foregroundStyle(.secondary)
                    TextField(field.label, text: Binding(get: { edits[field.id] ?? field.value }, set: { edits[field.id] = $0 }))
                        .textFieldStyle(.roundedBorder)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("inbox-field-\(id)-\(field.id)")
                }
            } else {
                HStack(alignment: .firstTextBaseline) {
                    Text(field.label).appFont(size: 13).foregroundStyle(.secondary)
                    Spacer(minLength: 8)
                    Text(field.value).appFont(size: 15).multilineTextAlignment(.trailing).fixedSize(horizontal: false, vertical: true)
                }
                .accessibilityElement(children: .combine)
            }
        }
    }

    @ViewBuilder
    private func proposalControls(_ action: InboxActionRow, id: String) -> some View {
        let trips = candidates[action.id] ?? []
        let question = InboxSheetModel.question(of: action)
        if editingAction == action.id {
            HStack {
                Button("Save and Confirm") { Task { await saveCorrection(action) } }
                    .buttonStyle(.borderedProminent)
                    .accessibilityIdentifier("inbox-save-\(id)")
                Button("Cancel") { editingAction = nil; edits = [:] }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("inbox-cancel-edit-\(id)")
            }
            .frame(minHeight: 44)
            .disabled(working)
        } else {
            // While a change to a booking is unanswered, nothing here may file the whole message.
            let held = changes[action.id]?.review.holdsConfirm == true
            if !held && (question != nil || !trips.isEmpty) {
                questionControls(action, id: id, question: question, trips: trips)
            }
            let lists = listOptions[action.id]
            if let lists { listQuestionControls(action, id: id, lists: lists) }
            HStack {
                // A changed booking is accepted field by field, never all at once.
                if !held && trips.isEmpty && lists == nil && !InboxReconcileReports.holdsForReview(action) {
                    Button("Confirm") { Task { await decide(action, .confirm) } }
                        .buttonStyle(.borderedProminent)
                        .accessibilityIdentifier("inbox-confirm-\(id)")
                }
                if !held && InboxSheetModel.fields(action).contains(where: \.isEditable) {
                    Button("Edit…") { edits = [:]; editingAction = action.id }
                        .buttonStyle(.bordered)
                        .accessibilityIdentifier("inbox-edit-\(id)")
                }
                Button("Dismiss") { Task { await decide(action, .dismiss) } }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("inbox-dismiss-\(id)")
            }
            .frame(minHeight: 44)
            .disabled(working)
        }
    }

    /// A grouped question: pick one of the trips it could be, or make a new one. Nothing is filed until the person answers.
    @ViewBuilder
    private func questionControls(_ action: InboxActionRow, id: String, question: InboxSheetModel.Question?,
                                  trips: [(id: UUID, name: String)]) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(question?.prompt ?? "Which trip does this belong to?")
                .appFont(size: 15, weight: .semibold)
                .accessibilityIdentifier("inbox-question-\(id)")
            ForEach(trips, id: \.id) { trip in
                Button(trip.name) { Task { await answer(action, .trip(trip.id)) } }
                    .buttonStyle(.bordered)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("inbox-option-\(trip.id.uuidString.lowercased())")
            }
            if question?.allowsNew ?? true {
                Button("Make a New Trip") { Task { await answer(action, .newTrip) } }
                    .buttonStyle(.bordered)
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("inbox-new-trip-\(id)")
            }
        }
        .disabled(working)
    }

    /// Shopping items with no list to go to: pick one of the person's lists. Nothing is added until they answer.
    @ViewBuilder
    private func listQuestionControls(_ action: InboxActionRow, id: String, lists: [(id: UUID, name: String)]) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(lists.isEmpty ? InboxSheetModel.noListNote : InboxSheetModel.listQuestionPrompt)
                .appFont(size: 15, weight: .semibold)
                .accessibilityIdentifier("inbox-list-question-\(id)")
            ForEach(lists, id: \.id) { list in
                Button(list.name) {
                    InboxListChoices(defaults: .standard).set(list.id, for: action.id)
                    Task { await decide(action, .confirm, announce: "Answered") }
                }
                .buttonStyle(.bordered)
                .frame(minHeight: 44)
                .accessibilityIdentifier("inbox-list-option-\(list.id.uuidString.lowercased())")
            }
        }
        .disabled(working)
    }

    @ViewBuilder
    private func appliedControls(_ action: InboxActionRow, id: String) -> some View {
        if let kept = store.keptByUndo[action.id], !kept.isEmpty {
            Text(InboxSheetModel.keptNote(count: kept.count))
                .appFont(size: 13)
                .foregroundStyle(.secondary)
                .accessibilityIdentifier("inbox-kept-\(id)")
        }
        HStack {
            if let destination = InboxDestination.resolve(action, in: modelContext) {
                Button(destination.buttonTitle) {
                    switch destination {
                    case .list(let list): openList(list)
                    case .receipt(let receipt): openReceipt(receipt)
                    case .recipe(let recipe): openRecipe(recipe)
                    }
                }
                .buttonStyle(.bordered)
                .accessibilityIdentifier("inbox-open-\(id)")
            }
            // A rule can't remember a chosen place (A10), so none is offered for one.
            if action.chosen == nil && InboxRulesText.canOfferAlways(action) && ruleSaved[action.id] == nil {
                Button("Always Do This") { Task { await alwaysDo(action) } }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("inbox-rules-always-\(id)")
            }
            if InboxSheetModel.canUndo(action) {
                Button("Undo") { Task { await undo(action) } }
                    .buttonStyle(.bordered)
                    .accessibilityIdentifier("inbox-undo-\(id)")
            }
        }
        .frame(minHeight: 44)
        .disabled(working)
        if let saved = ruleSaved[action.id] {
            Text(saved)
                .appFont(size: 13)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("inbox-rules-saved-\(id)")
        }
    }

    // MARK: Doing things

    private func decide(_ action: InboxActionRow, _ decision: InboxDecision, announce: String? = nil) async {
        working = true
        defer { working = false }
        let outcome = await store.decide(action, decision)
        finish(outcome, announce: announce ?? (decision == .dismiss ? "Dismissed" : "Confirmed"))
    }

    /// Dismisses the capture itself, which has no action to decide.
    private func dismissCapture() async {
        guard !working else { return }
        working = true
        defer { working = false }
        finish(await store.dismiss(row), announce: "Dismissed")
    }

    private func answer(_ action: InboxActionRow, _ choice: InboxTripChoice) async {
        InboxTripChoices(defaults: .standard).set(choice, for: action.id)
        await decide(action, .confirm, announce: "Answered")
    }

    private func saveCorrection(_ action: InboxActionRow) async {
        do {
            let payload = try InboxSheetModel.corrected(action.payload, edits: edits)
            editingAction = nil
            edits = [:]
            await decide(action, .correct(payload), announce: "Corrected and confirmed")
        } catch let error as InboxEditError {
            note = error.message
        } catch {
            note = "That can't be saved. Check the details."
        }
    }

    private func undo(_ action: InboxActionRow) async {
        working = true
        defer { working = false }
        finish(await store.undo(action), announce: "Undone")
    }

    /// Makes a rule of what the person just confirmed: from now on, items like this one are filed the same way. The
    /// server decides what "like this" means (a receipt's merchant, a link's site) and writes the explanation.
    private func alwaysDo(_ action: InboxActionRow) async {
        working = true
        defer { working = false }
        do {
            let rule = try await InboxRulesAPI.live.fromAction(action.id, fields: InboxRulesText.fieldsFor(action))
            ruleSaved[action.id] = rule.explanation.isEmpty ? "Saved as a rule." : rule.explanation
            note = nil
            AccessibilityNotification.Announcement("Rule saved").post()
        } catch let error as InboxAPIError {
            note = InboxRulesText.message(for: error)
        } catch {
            note = InboxRulesText.message(for: .offline)
        }
    }

    private func finish(_ outcome: InboxDecisionOutcome, announce: String) {
        note = InboxSheetModel.message(for: outcome)
        if note == nil { AccessibilityNotification.Announcement(announce).post() }
    }

    private func showOriginal(_ importID: UUID) async {
        do {
            // The signed link stays in the app: checked against our storage host, fetched here, shown in Quick Look.
            let link = try await InboxSettingsAPI.live.originalLink(importID: importID)
            original = InboxOriginalFile(url: try await InboxOriginalFetcher.live.fetch(link))
        } catch let error as InboxOriginalError where error == .unsupported || error == .tooLarge {
            note = "ClearList can't show this original here."
        } catch {
            note = "ClearList couldn't open the original. It may have been removed."
        }
    }

    /// The trips an ambiguous booking could belong to, worked out the way the applier will.
    private func loadCandidates() {
        changes = Dictionary(row.actions.compactMap { action in store.bookingReview(for: action).map { (action.id, $0) } },
                             uniquingKeysWith: { first, _ in first })
        var found: [UUID: [(id: UUID, name: String)]] = [:]
        let proposed = row.actions.filter { $0.kind == "trip.add_plans" && $0.state == "proposed" }
        if !proposed.isEmpty {
            let lists = (try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? []
            for action in proposed {
                guard let payload = try? InboxPayloads.trip(action.payload),
                      case .ambiguous(let ids) = InboxTripMatcher.resolve(payload, lists: lists, scope: action.accountScope,
                                                                          existingItemIDs: [], choice: nil) else { continue }
                found[action.id] = ids.compactMap { id in lists.first { $0.id == id }.map { (id: id, name: $0.name) } }
            }
        }
        candidates = found
        // Shopping items: the lists to offer while no list is named or picked.
        var options: [UUID: [(id: UUID, name: String)]] = [:]
        let shopping = row.actions.filter { $0.kind == "list.add_items" && $0.state == "proposed" }
        if !shopping.isEmpty {
            let lists = (try? modelContext.fetch(FetchDescriptor<ClearList>())) ?? []
            for action in shopping {
                guard let payload = try? InboxPayloads.items(action.payload),
                      case .needsAnswer = InboxListMatcher.resolve(payload, lists: lists, scope: action.accountScope,
                                                                   choice: InboxListChoices(defaults: .standard).choice(for: action.id))
                else { continue }
                options[action.id] = InboxListMatcher.options(for: payload, lists: lists, scope: action.accountScope).map { (id: $0.id, name: $0.name) }
            }
        }
        listOptions = options
    }
}
