//
//  ViewsTripAISheet.swift
//  Clearlist
//
//  The Suggest Itinerary sparkle and sheet (AI trips I3). The sparkle sits in the trip's toolbar and shows only to
//  a signed-in owner or admin of a trip on a server that has the feature with the switch on, so ordinary users see
//  no change. The sheet walks `TripAISheetModel`'s steps: scope, consent, questions, progress, done; each step is a
//  small view of its own (type-checker time) and every word is `TripAIText`.
//
//  Accessibility: every button is 44 pt tall at least, words come with the icons, the progress stage is read as a
//  frequently updating label, and the warnings use `Color.warningText`. Names of stops, places and plans render
//  verbatim, never as Markdown.
//

import SwiftData
import SwiftUI

// MARK: - The sparkle

/// "Suggest Itinerary" in a trip's toolbar.
struct TripAIButton: View {
    let trip: UUID
    var readOnly = false
    let action: () -> Void

    private var store: TripAIStore { .shared }

    var body: some View {
        if TripAISheetRules.showsSparkle(signedIn: store.isSignedIn, isAvailable: store.isAvailable,
                                         state: store.state(for: trip), readOnly: readOnly) {
            Button(action: action) {
                BarIcon("Suggest Itinerary", systemImage: "sparkles")
            }
            .accessibilityLabel(TripAIText.generate)
            .accessibilityIdentifier("trip-ai-generate")
        }
    }
}

// MARK: - The sheet

struct TripAISheet: View {
    let root: ClearList
    let lists: [ClearList]
    @State private var model: TripAISheetModel
    @State private var fixing: ClearList?
    @Environment(\.dismiss) private var dismiss

    /// `openedAt` is the stop the sparkle was tapped on (nil on the trip itself).
    init(root: ClearList, lists: [ClearList], openedAt: ClearList? = nil) {
        self.root = root
        self.lists = lists
        let tree = TripTree.tree(rootID: root.id, in: lists)
        let shared = root.isSharedRemotely
        let rootID = root.id
        let made = TripAISheetModel(
            trip: root.id, openedAtStop: openedAt?.id,
            snapshot: { TripAISnapshot.snapshot(root: root, lists: lists) },
            hasUnsent: { shared && tree.contains { SharedListSyncEngine.shared.hasUnsentItems(in: $0.id) } },
            memberName: { id in
                SharedListSyncEngine.shared.members(of: rootID).first { $0.userId.lowercased() == TripAIStamp.lower(id) }?.displayName
            })
        #if DEBUG
        // A seeded UI-test run moves a stage a second.
        if UITestTripAISeed.isOn { made.pollInterval = .seconds(1) }
        #endif
        _model = State(initialValue: made)
    }

    var body: some View {
        NavigationStack {
            content
                .navigationTitle(TripAIText.sheetTitle)
                #if canImport(UIKit)
                .navigationBarTitleDisplayMode(.inline)
                #endif
                .toolbar { toolbar }
        }
        .presentationDetents([.large])
        .presentationDragIndicator(.visible)
        .interactiveDismissDisabled(model.working)
        .sheet(item: $fixing, onDismiss: { model.refreshTrip() }) { stop in
            StopDetailsSheet(mode: .edit(node: stop), lists: lists) { _ in }
        }
    }

    @ViewBuilder
    private var content: some View {
        switch model.step {
        case .scope: TripAIScopeStep(model: model) { id in fixing = lists.first { $0.id == id } }
        case .consent: TripAIConsentStep(model: model)
        case .questions: TripAIQuestionsStep(model: model)
        case .progress: TripAIProgressStep(model: model)
        case .done: TripAIDoneStep(model: model)
        }
    }

    // MARK: Toolbar

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        if model.step == .scope || model.step == .consent || model.step == .questions {
            ToolbarItem(placement: .cancellationAction) {
                BarButton("Cancel", systemImage: "xmark") { close() }
                    .accessibilityIdentifier("trip-ai-cancel")
            }
        }
        ToolbarItem(placement: .confirmationAction) { primary }
    }

    @ViewBuilder
    private var primary: some View {
        switch model.step {
        case .scope:
            BarButton("Next", systemImage: "chevron.right") { Task { await model.next() } }
                .disabled(!model.canContinue)
                .accessibilityIdentifier("trip-ai-next")
        case .questions:
            BarButton("Generate Suggestions", systemImage: "sparkles") { Task { await model.generate() } }
                .disabled(!model.answers.canGenerate || model.working)
                .accessibilityIdentifier("trip-ai-start")
        case .progress, .done:
            BarButton("Done", systemImage: "checkmark") { dismiss() }
                .accessibilityIdentifier("trip-ai-done")
        case .consent:
            EmptyView()
        }
    }

    private func close() {
        Task {
            await model.abandon()
            dismiss()
        }
    }
}

// MARK: - Shared pieces

/// A full-width row button, 44 pt tall at least, with a check when chosen.
private struct TripAIChoiceRow: View {
    let title: String
    var detail: String?
    let isOn: Bool
    var enabled = true
    var multiple = false
    let id: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: title).appFont(size: 16)
                    if let detail {
                        Text(verbatim: detail).appFont(size: 13).foregroundStyle(Color.warningText)
                    }
                }
                Spacer(minLength: 8)
                Image(systemName: isOn ? (multiple ? "checkmark.square.fill" : "checkmark.circle.fill") : (multiple ? "square" : "circle"))
                    .foregroundStyle(isOn ? Theme.current.accent : Theme.current.textSecondary)
                    .accessibilityHidden(true)
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .accessibilityAddTraits(isOn ? .isSelected : [])
        .accessibilityIdentifier(id)
    }
}

private struct TripAIFailureText: View {
    let text: String?

    var body: some View {
        if let text {
            Text(verbatim: text)
                .appFont(size: 14)
                .foregroundStyle(Color.warningText)
                .accessibilityIdentifier("trip-ai-failure")
        }
    }
}

// MARK: - Scope

private struct TripAIScopeStep: View {
    @Bindable var model: TripAISheetModel
    let fixStop: (UUID) -> Void

    var body: some View {
        List {
            Group {
            Section {
                ForEach(model.scopeKinds) { kind in
                    TripAIChoiceRow(title: kind.title, detail: detail(kind), isOn: model.kind == kind,
                                    id: "trip-ai-scope-\(kind.rawValue)") { model.kind = kind }
                }
            } header: {
                Text(TripAIText.scopeTitle)
            }
            if model.kind == .thisDay { dayPicker }
            if model.kind == .selectedDays { daysSection }
            problemSection
            if model.waitingToSync { syncSection }
            }
            .styledRow()
        }
        .styledList()
        .task {
            // The wait for unsent changes ends by itself.
            model.refreshTrip()
            while !Task.isCancelled, model.step == .scope {
                try? await Task.sleep(for: .seconds(2))
                model.refreshSync()
            }
        }
    }

    private func detail(_ kind: TripAIScopeKind) -> String? {
        guard kind == .wholeTrip, model.kind == .wholeTrip, case .tooManyDays(let count)? = model.problem else { return nil }
        return TripAIText.scopeWholeTripTooLong(count)
    }

    private var dayPicker: some View {
        Section {
            Picker(TripAIText.scopeDayPrompt, selection: $model.day) {
                ForEach(model.planner.tripDays, id: \.self) { day in
                    Text(verbatim: TripText.longDate(day)).tag(Optional(day))
                }
            }
            .frame(minHeight: 44)
            .accessibilityIdentifier("trip-ai-day-picker")
        }
    }

    private var daysSection: some View {
        Section {
            ForEach(model.planner.tripDays, id: \.self) { day in
                TripAIChoiceRow(title: TripText.longDate(day), isOn: model.selectedDays.contains(day),
                                enabled: model.planner.canSelect(day, in: model.selectedDays), multiple: true,
                                id: "trip-ai-day-\(day)") { model.toggle(day: day) }
            }
        } header: {
            Text(TripAIText.scopeDaysHeader)
        } footer: {
            Text(TripAIText.scopeTooManyDays)
        }
    }

    @ViewBuilder
    private var problemSection: some View {
        let stops = model.incompleteStops
        if !stops.isEmpty {
            Section {
                ForEach(stops, id: \.self) { id in
                    HStack {
                        Text(verbatim: model.planner.name(of: id)).appFont(size: 16)
                        Spacer(minLength: 8)
                        Button(TripAIText.fixStop) { fixStop(id) }
                            .frame(minHeight: 44)
                            .accessibilityLabel("\(TripAIText.fixStop), \(model.planner.name(of: id))")
                            .accessibilityIdentifier("trip-ai-fix-stop")
                    }
                }
            } header: {
                Text(TripAIText.fixStopsTitle).foregroundStyle(Color.warningText)
            } footer: {
                Text(TripAIText.fixStopsDetail)
            }
        } else if let problem = model.problem, problem != .nothingChosen {
            Section {
                Text(verbatim: TripAISheetRules.message(for: problem))
                    .appFont(size: 14).foregroundStyle(Color.warningText)
                    .accessibilityIdentifier("trip-ai-scope-problem")
            }
        }
        if model.failure != nil { Section { TripAIFailureText(text: model.failure) } }
    }

    private var syncSection: some View {
        Section {
            HStack(spacing: 12) {
                ProgressView()
                Text(TripAIText.waitingToSync).appFont(size: 15)
            }
            .frame(minHeight: 44)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("trip-ai-waiting")
        } footer: {
            Text(TripAIText.syncingNote)
        }
    }
}

// MARK: - Consent

private struct TripAIConsentStep: View {
    let model: TripAISheetModel

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Image(systemName: "sparkles").appFont(size: 34).foregroundStyle(Theme.current.accent).accessibilityHidden(true)
                Text(TripAIText.consentTitle).appFont(size: 22, weight: .bold).accessibilityAddTraits(.isHeader)
                Text(TripAIText.consentBody).appFont(size: 16)
                if model.state?.mode == .shared { Text(TripAIText.consentSharedNote).appFont(size: 15) }
                Text(TripAIText.consentRetention).appFont(size: 14).foregroundStyle(Theme.current.textSecondary)
                NavigationLink {
                    Pushed { TripAIDataPreview(rows: TripAISnapshot.preview(model.snapshot, trip: model.trip)) }
                } label: {
                    Label(TripAIText.viewDataShared, systemImage: "list.bullet.rectangle")
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("trip-ai-view-data")
                TripAIFailureText(text: model.failure)
                Button { Task { await model.allow(.once) } } label: {
                    Text(TripAIText.allowOnce).frame(maxWidth: .infinity, minHeight: 44)
                }
                .prominentButton()
                .disabled(model.working)
                .accessibilityIdentifier("trip-ai-allow-once")
                Button { Task { await model.allow(.always) } } label: {
                    Text(TripAIText.alwaysAllow).frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .disabled(model.working)
                .accessibilityIdentifier("trip-ai-allow-always")
            }
            .padding(16)
        }
        .background(Theme.current.canvas.ignoresSafeArea())
    }
}

/// "View Data Being Shared": exactly what the upload carries, in words.
private struct TripAIDataPreview: View {
    let rows: [TripAISnapshot.PreviewRow]

    var body: some View {
        List {
            Section {
                if rows.isEmpty { Text(TripAIText.consentPreviewEmpty) }
                ForEach(rows) { row in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: row.title).appFont(size: 16, weight: .medium)
                        if let detail = row.detail {
                            Text(verbatim: detail).appFont(size: 13).foregroundStyle(Theme.current.textSecondary)
                        }
                    }
                    .frame(minHeight: 44, alignment: .leading)
                    .accessibilityElement(children: .combine)
                    .accessibilityLabel("\(kindWord(row.kind)), \(row.title)")
                    .accessibilityValue(row.detail ?? "")
                }
            } footer: {
                Text(TripAIText.consentPreviewNote)
            }
            .styledRow()
        }
        .styledList()
        .navigationTitle(TripAIText.consentPreviewTitle)
        #if canImport(UIKit)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }

    private func kindWord(_ kind: TripAISnapshot.PreviewRow.Kind) -> String {
        switch kind {
        case .trip: return TripAIText.consentPreviewTrip
        case .stop: return TripAIText.consentPreviewStop
        case .plan: return TripAIText.consentPreviewPlan
        }
    }
}

// MARK: - Questions

private struct TripAIQuestionsStep: View {
    @Bindable var model: TripAISheetModel

    var body: some View {
        List {
            Group {
            interests
            transport
            Section { pace; budget }
            hours
            walking
            avoid
            needs
            replacing
            if model.failure != nil { Section { TripAIFailureText(text: model.failure) } }
            }
            .styledRow()
        }
        .styledList()
    }

    private var interests: some View {
        Section {
            ForEach(model.questions?.interests ?? [], id: \.self) { id in
                TripAIChoiceRow(title: TripAIText.interest(id), isOn: model.answers.interests.contains(id), multiple: true,
                                id: "trip-ai-interest-\(id)") { model.answers.toggleInterest(id) }
            }
        } header: {
            Text(TripAIText.questionsInterests)
        } footer: {
            if model.answers.interests.isEmpty { Text(TripAIText.questionsNeedInterest) }
        }
    }

    private var transport: some View {
        Section {
            ForEach(TripAITaxonomy.transports, id: \.self) { id in
                TripAIChoiceRow(title: TripAIText.transport(id), isOn: model.answers.transport.contains(id), multiple: true,
                                id: "trip-ai-transport-\(id)") { model.answers.toggleTransport(id) }
            }
        } header: {
            Text(TripAIText.questionsTransport)
        }
    }

    private var pace: some View {
        Picker(TripAIText.questionsPace, selection: $model.answers.pace) {
            ForEach(TripAITaxonomy.paces, id: \.self) { Text(TripAIText.pace($0)).tag($0) }
        }
        .frame(minHeight: 44)
        .accessibilityIdentifier("trip-ai-pace")
    }

    private var budget: some View {
        Picker(TripAIText.questionsBudget, selection: $model.answers.budget) {
            ForEach(TripAITaxonomy.budgets, id: \.self) { Text(TripAIText.budget($0)).tag($0) }
        }
        .frame(minHeight: 44)
        .accessibilityIdentifier("trip-ai-budget")
    }

    private var hours: some View {
        Section {
            Stepper(value: Binding(get: { model.answers.startHour }, set: { model.answers.setStartHour($0) }),
                    in: TripAIPreferenceDraft.startHours) {
                labelled(TripAIText.questionsHoursStart, TripAIText.hour(model.answers.startHour))
            }
            .styledStepper()
            .accessibilityIdentifier("trip-ai-start-hour")
            Stepper(value: Binding(get: { model.answers.endHour }, set: { model.answers.setEndHour($0) }),
                    in: model.answers.endHours) {
                labelled(TripAIText.questionsHoursEnd, TripAIText.hour(model.answers.endHour))
            }
            .styledStepper()
            .accessibilityIdentifier("trip-ai-end-hour")
        } header: {
            Text(TripAIText.questionsHours)
        }
    }

    private var walking: some View {
        Section {
            Stepper(value: Binding(get: { model.answers.maxWalkMinutes }, set: { model.answers.setMaxWalk($0) }),
                    in: 0...240, step: 15) {
                labelled(TripAIText.questionsWalking,
                         model.answers.maxWalkMinutes == 0 ? TripAIText.questionsWalkNone : TripAIText.walkMinutes(model.answers.maxWalkMinutes))
            }
            .styledStepper()
            .accessibilityIdentifier("trip-ai-walking")
        }
    }

    private var avoid: some View {
        Section {
            ForEach(model.questions?.avoid ?? [], id: \.self) { id in
                TripAIChoiceRow(title: TripAIText.avoid(id), isOn: model.answers.avoid.contains(id), multiple: true,
                                id: "trip-ai-avoid-\(id)") { model.answers.toggleAvoid(id) }
            }
        } header: {
            Text(TripAIText.questionsAvoid)
        }
    }

    private var needs: some View {
        Section {
            Toggle(TripAIText.needsChildren, isOn: $model.answers.children).frame(minHeight: 44)
                .accessibilityIdentifier("trip-ai-needs-children")
            Toggle(TripAIText.needsStepFree, isOn: $model.answers.stepFree).frame(minHeight: 44)
                .accessibilityIdentifier("trip-ai-needs-step-free")
            Toggle(TripAIText.needsMeals, isOn: $model.answers.meals).frame(minHeight: 44)
                .accessibilityIdentifier("trip-ai-needs-meals")
        } header: {
            Text(TripAIText.questionsNeeds)
        }
    }

    /// Regenerating: the drafts this run would replace are listed before Generate.
    @ViewBuilder
    private var replacing: some View {
        let drafts = model.replacements
        if !drafts.isEmpty {
            Section {
                Toggle(TripAIText.replaceUnaccepted, isOn: $model.replace).frame(minHeight: 44)
                    .accessibilityIdentifier("trip-ai-replace")
                if model.replace {
                    ForEach(drafts) { draft in
                        Text(verbatim: draft.name).appFont(size: 15).frame(minHeight: 44, alignment: .leading)
                    }
                }
            } footer: {
                Text(TripAIText.replaceWouldReplace)
            }
        }
    }

    private func labelled(_ title: String, _ value: String) -> some View {
        HStack {
            Text(title)
            Spacer(minLength: 8)
            Text(value).foregroundStyle(Theme.current.textSecondary)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(title)
        .accessibilityValue(value)
    }
}

// MARK: - Progress

private struct TripAIProgressStep: View {
    let model: TripAISheetModel

    private static let stages = ["model", "places", "schedule", "publish"]

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                if model.runner != nil {
                    HStack(spacing: 12) {
                        ProgressView()
                        Text(verbatim: model.otherRunText).appFont(size: 18, weight: .semibold)
                    }
                    .accessibilityElement(children: .combine)
                    .accessibilityIdentifier("trip-ai-other-run")
                } else {
                    ForEach(Self.stages, id: \.self) { stage in stageRow(stage) }
                }
                Text(TripAIText.progressNote).appFont(size: 14).foregroundStyle(Theme.current.textSecondary)
                TripAIFailureText(text: model.failure)
                Button(role: .destructive) { Task { await model.cancelGeneration() } } label: {
                    Text(TripAIText.cancelGeneration).frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .disabled(model.working)
                .accessibilityIdentifier("trip-ai-cancel-generation")
            }
            .padding(16)
        }
        .background(Theme.current.canvas.ignoresSafeArea())
        .task { await model.watch() }
    }

    private enum Phase { case done, current, waiting }

    private func phase(of stage: String) -> Phase {
        let current = model.state?.run?.stage.flatMap(Self.stages.firstIndex(of:)) ?? -1
        let mine = Self.stages.firstIndex(of: stage) ?? 0
        return mine < current ? .done : (mine == current || (current == -1 && mine == 0) ? .current : .waiting)
    }

    private func stageRow(_ stage: String) -> some View {
        let phase = phase(of: stage)
        return HStack(spacing: 12) {
            Group {
                switch phase {
                case .done: Image(systemName: "checkmark.circle.fill").foregroundStyle(Theme.current.accent)
                case .current: ProgressView()
                case .waiting: Image(systemName: "circle").foregroundStyle(Theme.current.textSecondary)
                }
            }
            .iconColumn(28)
            Text(TripAIText.stage(stage)).appFont(size: 17, weight: phase == .current ? .semibold : .regular)
        }
        .frame(minHeight: 44, alignment: .leading)
        .accessibilityElement(children: .combine)
        .accessibilityValue(phase == .done ? "Done" : (phase == .current ? "In progress" : "Waiting"))
        .accessibilityAddTraits(phase == .current ? .updatesFrequently : [])
        .accessibilityIdentifier("trip-ai-stage-\(stage)")
    }
}

// MARK: - Done

private struct TripAIDoneStep: View {
    let model: TripAISheetModel

    var body: some View {
        VStack(spacing: 16) {
            Image(systemName: icon).appFont(size: 44).foregroundStyle(tint).accessibilityHidden(true)
            Text(verbatim: headline).appFont(size: 20, weight: .bold).multilineTextAlignment(.center)
                .accessibilityIdentifier("trip-ai-result")
            if case .ready? = model.result {
                Text(TripAIText.readyNote).appFont(size: 15).foregroundStyle(Theme.current.textSecondary).multilineTextAlignment(.center)
            }
            TripAIFailureText(text: model.failure)
            if case .failed? = model.result {
                Button { Task { await model.retry() } } label: {
                    Text(TripAIText.tryAgainButton).frame(minWidth: 160, minHeight: 44)
                }
                .prominentButton()
                .disabled(model.working)
                .accessibilityIdentifier("trip-ai-try-again")
            }
        }
        .padding(24)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Theme.current.canvas.ignoresSafeArea())
    }

    private var headline: String {
        switch model.result {
        case .ready(let count)?: return TripAIText.suggestionsReady(count)
        case .cancelled?: return TripAIText.runError("cancelled")
        case .failed(let text)?: return text
        case nil: return ""
        }
    }

    private var icon: String {
        switch model.result {
        case .ready?: return "checkmark.seal"
        case .cancelled?: return "xmark.circle"
        default: return "exclamationmark.triangle"
        }
    }

    private var tint: Color {
        switch model.result {
        case .ready?: return Theme.current.accent
        default: return Color.warningText
        }
    }
}
