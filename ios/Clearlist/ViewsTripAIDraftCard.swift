//
//  ViewsTripAIDraftCard.swift
//  Clearlist
//
//  AI suggestions on the trip screens (AI trips I2): the draft card, its decisions (Accept, Edit, Discard, Ask Group
//  to Vote), a day's Accept Day, Discard Remaining and Undo Discard, the poll's Interested and Not for Me, and the
//  edit sheet. Placement and wording are pure (`UtilitiesTripAIPlacement.swift`); the state and every action go
//  through `TripAIStore`.
//
//  A draft never looks confirmed: a dashed border, the sparkles icon and the words "AI suggestion" and "Opening hours
//  not checked" say so (never colour alone), and VoiceOver reads "not confirmed". Names, places and reasons are the
//  server's plain text, shown with `Text(verbatim:)`, never as Markdown. Every button is 44 pt tall at least.
//

import SwiftData
import SwiftUI

// MARK: - Presence and polling

/// While a trip screen is visible (and the app active) its AI state is read once and then polled (one poller per
/// trip however many screens ask).
struct TripAIVisibility: ViewModifier {
    let trip: UUID
    @Environment(\.scenePhase) private var phase
    @State private var polling = false

    func body(content: Content) -> some View {
        content
            .onAppear { begin() }
            .onDisappear { end() }
            .onChange(of: phase) { _, new in if new == .active { begin() } else { end() } }
    }

    private func begin() {
        guard !polling, phase == .active else { return }
        polling = true
        let store = TripAIStore.shared
        store.startPolling(trip: trip)
        Task { await store.open(trip: trip) }
    }

    private func end() {
        guard polling else { return }
        polling = false
        TripAIStore.shared.stopPolling(trip: trip)
    }
}

extension View {
    func tripAIVisible(trip: UUID) -> some View { modifier(TripAIVisibility(trip: trip)) }
}

/// What a trip screen reads of the AI state: the drafts of one stop, or none when AI suggestions don't show.
@MainActor
enum TripAIScreen {
    static func state(trip: UUID) -> TripAIState? {
        let store = TripAIStore.shared
        let state = store.state(for: trip)
        return TripAIPlacement.shows(isAvailable: store.isAvailable, state: state) ? state : nil
    }

    /// The stop's visible drafts (empty when nothing shows).
    static func drafts(trip: UUID, stop: UUID) -> [TripAISuggestion] {
        TripAIPlacement.visible(state(trip: trip), stop: stop)
    }

    /// The stops a draft can be edited onto: the live stops of the trip with their days and zones.
    static func editStops(root: UUID, lists: [ClearList]) -> [TripAIEditStop] {
        TripTree.tree(rootID: root, in: lists).filter { $0.id != root || TripTree.children(of: root, in: lists).isEmpty }
            .map { TripAIEditStop(id: $0.id, name: $0.name, days: TripTree.days(of: $0, in: lists),
                                  zoneID: TripTree.zone(of: $0, in: lists).identifier) }
    }
}

extension TripAIRow: Identifiable {
    var id: String {
        switch self {
        case .plan(let id): return "plan-\(id)"
        case .draft(let draft): return "draft-\(draft.id.uuidString)"
        }
    }
}

// MARK: - A draft on a screen

/// A draft with everything it needs to act: used by the stop agenda, Ideas and the day pages.
struct TripAIDraftRow: View {
    let draft: TripAISuggestion
    let root: ClearList
    let lists: [ClearList]
    let zone: TimeZone
    let accent: Color

    @State private var editing = false
    @State private var confirmsChecks = false
    /// The request the server answered `checks_required` to: sent again, acknowledged, if the person says yes.
    @State private var unchecked: TripAIAction?
    @State private var failure: TripAIError?

    private var store: TripAIStore { TripAIStore.shared }
    private var trip: UUID { root.id }

    var body: some View {
        if let state = store.state(for: trip) {
            TripAIDraftCard(draft: draft, state: state, zone: zone, accent: accent, busy: store.isBusy(trip),
                            onAccept: accept, onEdit: { editing = true }, onDiscard: discard, onPoll: poll, onVote: vote, onUndo: undo)
                .padding(.horizontal, 16)
                .sheet(isPresented: $editing) {
                    TripAIDraftEditSheet(form: TripAIEditForm(draft: draft, stops: TripAIScreen.editStops(root: trip, lists: lists))) { changes, acknowledge in
                        await run(.edit(suggestion: draft.id, revision: draft.revision, changes: changes, acknowledgeChecks: acknowledge))
                            || unchecked != nil   // asked to confirm: the sheet closes and the question follows
                    }
                }
                .confirmationDialog(TripAIText.checksNeededTitle, isPresented: $confirmsChecks, titleVisibility: .visible) {
                    Button(TripAIText.acceptAnyway) {
                        let action = unchecked?.acknowledgingChecks ?? acceptAction(acknowledge: true)
                        unchecked = nil
                        Task { _ = await run(action) }
                    }
                    Button(TripAIText.cancel, role: .cancel) { unchecked = nil }
                } message: { Text(TripAIText.checksNeededBody) }
                .alert(TripAIText.couldntDecide, isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })) {
                    Button(TripAIText.ok, role: .cancel) {}
                } message: { Text(verbatim: failureMessage) }
        }
    }

    private var failureMessage: String {
        guard let failure else { return "" }
        if case .conflict(let conflicts) = failure {
            return TripAIDecisions.conflictMessage(conflicts, drafts: store.state(for: trip)?.suggestions ?? [draft])
        }
        return failure.message
    }

    private func acceptAction(acknowledge: Bool) -> TripAIAction {
        .accept(items: [TripAIItem(suggestionId: draft.id, revision: draft.revision)], acknowledgeChecks: acknowledge)
    }

    @discardableResult
    private func run(_ action: TripAIAction) async -> Bool {
        let outcome = await store.perform(action, trip: trip) { TripAISnapshot.make(root: root, lists: lists) }
        if outcome == nil, let error = store.error(trip) {
            if case .checksRequired = error { unchecked = action; confirmsChecks = true } else { failure = error }
        }
        return outcome != nil
    }

    private func accept() {
        if TripAIDecisions.needsChecking([draft]) { confirmsChecks = true } else { Task { await run(acceptAction(acknowledge: false)) } }
    }

    private func discard() {
        Task { await run(.discard([TripAIItem(suggestionId: draft.id, revision: draft.revision)])) }
    }

    private func undo() { Task { await run(.restore(suggestion: draft.id, revision: draft.revision)) } }

    private func poll() { Task { await run(.poll(suggestion: draft.id, revision: draft.revision, open: !draft.pollOpen)) } }

    private func vote(_ value: TripAIVote?) {
        Task { await run(.vote(suggestion: draft.id, revision: draft.revision, value: value)) }
    }
}

// MARK: - The card

struct TripAIDraftCard: View {
    let draft: TripAISuggestion
    let state: TripAIState
    let zone: TimeZone
    let accent: Color
    let busy: Bool
    let onAccept: () -> Void
    let onEdit: () -> Void
    let onDiscard: () -> Void
    let onPoll: () -> Void
    let onVote: (TripAIVote?) -> Void
    let onUndo: () -> Void

    @Environment(\.colorSchemeContrast) private var contrast

    private var uuid: String { draft.id.uuidString.lowercased() }
    private var isDiscarded: Bool { draft.statusValue == .discarded }

    var body: some View {
        let theme = Theme.current
        let shape = RoundedRectangle(cornerRadius: theme.cardRadius, style: .continuous)
        VStack(alignment: .leading, spacing: 10) {
            if isDiscarded { discardedRow } else { details; controls }
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(theme.surface.opacity(0.55), in: shape)
        .overlay(shape.strokeBorder(style: StrokeStyle(lineWidth: contrast == .increased ? 2 : 1.5, dash: [6, 4])).foregroundStyle(accent))
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("trip-ai-card-\(uuid)")
    }

    // MARK: Details

    @ViewBuilder private var details: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Image(systemName: "sparkles").accessibilityHidden(true)
                Text(TripAIText.aiSuggestion).appFont(size: 13, weight: .semibold)
                if draft.validationValue != .current {
                    Label(TripAIText.needsChecking, systemImage: "exclamationmark.triangle")
                        .appFont(size: 13, weight: .semibold)
                        .foregroundStyle(Color.warningText)
                }
            }
            .foregroundStyle(Theme.current.textSecondary)
            Text(verbatim: draft.name).appFont(size: 17, weight: .semibold)
            line(TripAIDraftText.timeRange(draft, zone: zone) ?? TripAIText.ideaLabel, systemImage: "clock")
            if let place = TripAIDraftText.place(draft) { line(place, systemImage: "mappin.and.ellipse") }
            if let travel = TripAIDraftText.travel(draft, zone: zone) { line(travel, systemImage: travelSymbol) }
            if !draft.reason.isEmpty {
                Text(verbatim: draft.reason).appFont(size: 14).foregroundStyle(Theme.current.textSecondary)
            }
            Label(TripAIText.openingHoursNotChecked, systemImage: "info.circle")
                .appFont(size: 13)
                .foregroundStyle(Theme.current.textSecondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(TripAIDraftText.accessibilityLabel(draft, zone: zone))
        .accessibilityValue(spoken)
        .accessibilityIdentifier("trip-ai-suggestion-\(uuid)")
        if let tallies = TripAIDecisions.tallies(state, draft) {
            Text(verbatim: tallies).appFont(size: 13, weight: .medium)
                .accessibilityIdentifier("trip-ai-tallies-\(uuid)")
        }
    }

    private var travelSymbol: String {
        switch draft.travelMode {
        case "drive": return "car"
        case "transit": return "tram"
        default: return "figure.walk"
        }
    }

    private func line(_ text: String, systemImage: String) -> some View {
        Label { Text(verbatim: text).appFont(size: 14) } icon: { Image(systemName: systemImage).accessibilityHidden(true) }
            .foregroundStyle(Theme.current.textSecondary)
            .labelStyle(.titleAndIcon)
    }

    /// What follows the label for VoiceOver: place, travel, reason, the unchecked notes and the tallies.
    private var spoken: String {
        var parts: [String] = []
        if let place = TripAIDraftText.place(draft) { parts.append(place) }
        if let travel = TripAIDraftText.travel(draft, zone: zone) { parts.append(travel) }
        if !draft.reason.isEmpty { parts.append(draft.reason) }
        if draft.validationValue != .current { parts.append(TripAIText.needsChecking) }
        parts.append(TripAIText.openingHoursNotChecked)
        return parts.joined(separator: ". ")
    }

    // MARK: Controls

    @ViewBuilder private var controls: some View {
        if TripAIDecisions.canVote(state, draft) {
            TripAIFlow {
                voteButton(.yes, title: TripAIText.interested, symbol: "hand.thumbsup")
                voteButton(.no, title: TripAIText.notForMe, symbol: "hand.thumbsdown")
            }
        }
        if TripAIDecisions.showsDecisions(state) {
            TripAIFlow {
                action(TripAIText.accept, "checkmark.circle", "trip-ai-accept-\(uuid)", prominent: true, onAccept)
                action(TripAIText.edit, "pencil", "trip-ai-edit-\(uuid)", onEdit)
                action(TripAIText.discard, "trash", "trip-ai-discard-\(uuid)", role: .destructive, onDiscard)
                if TripAIDecisions.canPoll(state) {
                    action(draft.pollOpen ? TripAIText.closeVoting : TripAIText.askGroupToVote,
                           draft.pollOpen ? "lock" : "person.3", "trip-ai-poll-\(uuid)", onPoll)
                }
            }
        }
    }

    private func action(_ title: String, _ symbol: String, _ id: String, prominent: Bool = false, role: ButtonRole? = nil,
                        _ run: @escaping () -> Void) -> some View {
        Button(role: role, action: run) {
            Label(title, systemImage: symbol)
                .appFont(size: 15, weight: .medium)
                .padding(.horizontal, 10)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.bordered)
        .tint(prominent ? accent : nil)
        .disabled(busy)
        .accessibilityIdentifier(id)
    }

    private func voteButton(_ value: TripAIVote, title: String, symbol: String) -> some View {
        let chosen = draft.myVoteValue == value
        return Button { onVote(chosen ? nil : value) } label: {
            Label(title, systemImage: chosen ? symbol + ".fill" : symbol)
                .appFont(size: 15, weight: .medium)
                .padding(.horizontal, 10)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.bordered)
        .tint(chosen ? accent : nil)
        .disabled(busy)
        .accessibilityValue(chosen ? TripAIText.yourVote : "")
        .accessibilityAddTraits(chosen ? .isSelected : [])
        .accessibilityIdentifier("trip-ai-vote-\(value.rawValue)-\(uuid)")
    }

    // MARK: Discarded

    private var discardedRow: some View {
        HStack(spacing: 8) {
            Image(systemName: "trash").accessibilityHidden(true)
            Text(verbatim: TripAIText.discardedName(draft.name))
                .appFont(size: 15)
                .strikethrough()
                .foregroundStyle(Theme.current.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
            if TripAIDecisions.showsDecisions(state) {
                Button(action: onUndo) {
                    Label(TripAIText.undoDiscard, systemImage: "arrow.uturn.backward")
                        .appFont(size: 15, weight: .medium)
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .disabled(busy)
                .accessibilityIdentifier("trip-ai-undo-\(uuid)")
            }
        }
        .accessibilityElement(children: .contain)
    }
}

/// Buttons laid out left to right, wrapping to the next line when they don't fit. A plain `Layout`, not a lazy grid: a lazy
/// container guesses the size of what it hasn't built, and the agenda's lazy stack never settled with these cards in it
/// (docs/IOS_RECOMMENDED_CHANGES.md 1.47; the agenda is a plain stack now).
struct TripAIFlow: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let rows = arrange(width: proposal.width ?? .infinity, subviews: subviews)
        let width = rows.map(\.width).max() ?? 0
        return CGSize(width: proposal.width.map { min(width, $0) } ?? width, height: rows.last.map { $0.y + $0.height } ?? 0)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        for row in arrange(width: bounds.width, subviews: subviews) {
            var x = bounds.minX
            for index in row.indices {
                let size = fit(subviews[index], width: bounds.width)
                subviews[index].place(at: CGPoint(x: x, y: bounds.minY + row.y), proposal: ProposedViewSize(size))
                x += size.width + spacing
            }
        }
    }

    /// A subview's size: its ideal one, unless that is wider than the whole line (a long label at a large text size), when
    /// it is offered the line's width and wraps its text instead of running off the screen.
    private func fit(_ subview: LayoutSubview, width: CGFloat) -> CGSize {
        let ideal = subview.sizeThatFits(.unspecified)
        guard ideal.width > width, width.isFinite else { return ideal }
        return subview.sizeThatFits(ProposedViewSize(width: width, height: nil))
    }

    private struct Row { var indices: [Int] = []; var width: CGFloat = 0; var height: CGFloat = 0; var y: CGFloat = 0 }

    private func arrange(width: CGFloat, subviews: Subviews) -> [Row] {
        var rows: [Row] = [Row()]
        for index in subviews.indices {
            let size = fit(subviews[index], width: width)
            let used = rows[rows.count - 1].width
            if !rows[rows.count - 1].indices.isEmpty, used + spacing + size.width > width {
                let previous = rows[rows.count - 1]
                rows.append(Row(y: previous.y + previous.height + spacing))
            }
            let last = rows.count - 1
            rows[last].width += (rows[last].indices.isEmpty ? 0 : spacing) + size.width
            rows[last].height = max(rows[last].height, size.height)
            rows[last].indices.append(index)
        }
        return rows.filter { !$0.indices.isEmpty }
    }
}

// MARK: - A day's actions

/// Accept Day, Discard Remaining and Undo Discard for one stop's day, above its drafts.
struct TripAIDayActions: View {
    let root: ClearList
    let lists: [ClearList]
    let stop: UUID
    let day: String
    let accent: Color

    @State private var confirmsChecks = false
    @State private var failure: TripAIError?

    private var store: TripAIStore { TripAIStore.shared }

    var body: some View {
        if let state = TripAIScreen.state(trip: root.id), TripAIDecisions.showsDecisions(state) {
            let live = TripAIDecisions.dayDrafts(state, stop: stop, day: day)
            let discarded = TripAIPlacement.visible(state, stop: stop).filter { $0.statusValue == .discarded && $0.dayDate == day }
            if !live.isEmpty || !discarded.isEmpty {
                TripAIFlow {
                    if !live.isEmpty {
                        button(TripAIText.acceptDay, "checkmark.circle.fill", "trip-ai-accept-day") {
                            if TripAIDecisions.needsChecking(live) { confirmsChecks = true } else { acceptDay(live, acknowledge: false) }
                        }
                        button(TripAIText.discardRemaining, "trash", "trip-ai-discard-day") { discardRemaining(live) }
                    }
                    if !discarded.isEmpty {
                        button(TripAIText.undoDiscard, "arrow.uturn.backward", "trip-ai-undo-discard") { undo(discarded) }
                    }
                }
                .padding(.horizontal, 16)
                .confirmationDialog(TripAIText.checksNeededTitle, isPresented: $confirmsChecks, titleVisibility: .visible) {
                    Button(TripAIText.acceptAnyway) { acceptDay(live, acknowledge: true) }
                    Button(TripAIText.cancel, role: .cancel) {}
                } message: { Text(TripAIText.checksNeededBody) }
                .alert(TripAIText.couldntDecide, isPresented: Binding(get: { failure != nil }, set: { if !$0 { failure = nil } })) {
                    Button(TripAIText.ok, role: .cancel) {}
                } message: { Text(verbatim: message(state)) }
            }
        }
    }

    private func message(_ state: TripAIState) -> String {
        guard let failure else { return "" }
        if case .conflict(let conflicts) = failure { return TripAIDecisions.conflictMessage(conflicts, drafts: state.suggestions) }
        return failure.message
    }

    private func button(_ title: String, _ symbol: String, _ id: String, _ run: @escaping () -> Void) -> some View {
        Button(action: run) {
            Label(title, systemImage: symbol)
                .appFont(size: 15, weight: .medium)
                .padding(.horizontal, 10)
                .frame(minHeight: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.bordered)
        .tint(accent)
        .disabled(store.isBusy(root.id))
        .accessibilityIdentifier(id)
    }

    private func perform(_ action: TripAIAction) async {
        let outcome = await store.perform(action, trip: root.id) { TripAISnapshot.make(root: root, lists: lists) }
        if outcome == nil, let error = store.error(root.id) {
            if case .checksRequired = error { confirmsChecks = true } else { failure = error }
        }
    }

    private func acceptDay(_ drafts: [TripAISuggestion], acknowledge: Bool) {
        Task { await perform(.accept(items: TripAIDecisions.items(drafts, limit: TripAITaxonomy.maxAcceptBatch), acknowledgeChecks: acknowledge)) }
    }

    private func discardRemaining(_ drafts: [TripAISuggestion]) {
        Task { await perform(.discard(TripAIDecisions.items(drafts, limit: TripAITaxonomy.maxDiscardBatch))) }
    }

    private func undo(_ drafts: [TripAISuggestion]) {
        Task { for draft in drafts { await perform(.restore(suggestion: draft.id, revision: draft.revision)) } }
    }
}

/// The Ideas section's AI drafts under a small label.
struct TripAIIdeasHeader: View {
    var body: some View {
        Label(TripAIText.aiSuggestions, systemImage: "sparkles")
            .appFont(size: 13, weight: .semibold)
            .foregroundStyle(Theme.current.textSecondary)
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
            .accessibilityIdentifier("trip-ai-ideas")
    }
}

// MARK: - The edit sheet

struct TripAIDraftEditSheet: View {
    @State var form: TripAIEditForm
    /// Sends the changes; true when the server took them (the sheet then closes).
    let save: (TripAIChanges, Bool) async -> Bool

    @Environment(\.dismiss) private var dismiss
    @State private var saving = false

    private var zone: TimeZone { form.stop?.zone ?? TimeZone(identifier: form.original.zone) ?? .current }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField(TripAIText.fieldName, text: $form.name, axis: .vertical)
                        .lineLimit(1...3)
                        .accessibilityIdentifier("trip-ai-edit-name")
                    if form.stops.count > 1 {
                        Picker(TripAIText.fieldStop, selection: $form.stopID) {
                            ForEach(form.stops) { stop in Text(verbatim: stop.name).tag(stop.id) }
                        }
                        .onChange(of: form.stopID) { _, _ in
                            if let day = form.day, form.stop?.days.contains(day) == false { form.day = form.stop?.days.first }
                        }
                    }
                    Picker(TripAIText.fieldDay, selection: $form.day) {
                        Text(TripAIText.noDay).tag(String?.none)
                        ForEach(form.stop?.days ?? [], id: \.self) { day in
                            Text(verbatim: TripText.headerDate(day)).tag(String?.some(day))
                        }
                    }
                    .accessibilityIdentifier("trip-ai-edit-day")
                    if form.day != nil {
                        Toggle(TripAIText.fieldTimed, isOn: $form.timed).accessibilityIdentifier("trip-ai-edit-timed")
                    }
                    if form.timed, form.day != nil {
                        DatePicker(TripAIText.fieldStarts, selection: minuteBinding(\.startMinute), displayedComponents: .hourAndMinute)
                        DatePicker(TripAIText.fieldEnds, selection: minuteBinding(\.endMinute), displayedComponents: .hourAndMinute)
                    }
                    Picker(TripAIText.fieldTravel, selection: $form.travelMode) {
                        ForEach(TripAITaxonomy.travelModes, id: \.self) { Text(TripAIText.travelMode($0)).tag($0) }
                    }
                } footer: {
                    VStack(alignment: .leading, spacing: 4) {
                        if let problem = form.problem {
                            Text(problemText(problem)).foregroundStyle(Color.warningText).accessibilityIdentifier("trip-ai-edit-problem")
                        }
                        if form.original.pollOpen || form.original.interested + form.original.notInterested > 0 {
                            Text(TripAIText.editNote)
                        }
                    }
                }
                .styledRow()
            }
            .styledList()
            .environment(\.timeZone, zone)
            .navigationTitle(TripAIText.editTitle)
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .barsStayPut()
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton(LocalizedStringKey(TripAIText.save), systemImage: "checkmark") { commit() }
                        .disabled(form.changes == nil || saving)
                        .accessibilityIdentifier("trip-ai-edit-save")
                }
            }
        }
    }

    private func problemText(_ problem: TripAIEditForm.Problem) -> String {
        switch problem {
        case .name: return TripAIText.problemName
        case .ends: return TripAIText.problemEnds
        case .tooLong: return TripAIText.problemLong
        case .day: return TripAIText.problemDay
        }
    }

    /// A time of day on the form's day, read and written in the stop's zone.
    private func minuteBinding(_ path: WritableKeyPath<TripAIEditForm, Int>) -> Binding<Date> {
        Binding(get: { TripTime.instant(day: form.day ?? "2027-01-04", minute: form[keyPath: path], zone: zone) ?? Date() },
                set: { form[keyPath: path] = TripTime.minuteOfDay($0, zone: zone) })
    }

    private func commit() {
        guard let changes = form.changes else { return }
        saving = true
        Task {
            let ok = await save(changes, false)
            saving = false
            if ok { dismiss() }
        }
    }
}
