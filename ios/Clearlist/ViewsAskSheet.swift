//
//  ViewsAskSheet.swift
//  Clearlist
//
//  The Ask ClearList sheet (ClearList V2 P5-1; BRIEF §2.5): the agreement, which record is meant, exactly what will be
//  sent, then the answer as cards. Nothing is sent without a tap, and nothing is applied without Approve.
//
//  Identifiers: `ask-sheet`, `ask-continue`, `ask-option-<n>`, `ask-send`, `ask-preview`, `ask-approve-<n>`, `ask-edit-<n>`,
//  `ask-dismiss-<n>`, `ask-undo-<n>`, `ask-state-<n>`. Words are OWNER REVIEW.
//

import SwiftUI

struct AskSheet: View {
    @Bindable var session: AskSession
    let onOpen: (UUID) -> Void
    let onAddAsItem: (String) -> Void

    @Environment(\.dismiss) private var dismiss
    @State private var editing: Editing?

    private struct Editing: Identifiable {
        let id: Int
        var fields: [AskEditField]
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    if session.stage != .composing && !session.question.isEmpty { card { body(session.question, weight: .semibold) } }
                    stage
                }
                .padding(16)
                .frame(maxWidth: 720)
                .frame(maxWidth: .infinity)
            }
            .styledCanvas()
            .accessibilityIdentifier("ask-sheet")
            .navigationTitle("Ask ClearList")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { BarButton("Done", systemImage: "checkmark") { dismiss() } }
            }
        }
        .appStyled()
        .onAppear { session.start() }
        // Only when the whole sheet goes: a review opened over it isn't leaving.
        .onDisappear { session.cancel() }
        .sheet(item: $session.review) { review in AskReviewSheet(review: review, session: session) }
        .sheet(item: $editing) { editing in
            AskEditSheet(fields: editing.fields) { fields in Task { await session.revise(editing.id, fields) } }
        }
    }

    @ViewBuilder
    private var stage: some View {
        switch session.stage {
        case .starting:
            ProgressView().frame(maxWidth: .infinity)
        case .composing:
            composing
        case .local:
            if let local = session.local {
                AskCommandCardView(card: local) { press in
                    switch press {
                    case .open(let id): onOpen(id); dismiss()
                    case .dismiss: dismiss()
                    default: session.press(press)
                    }
                }
            }
        case .consent(let version):
            consent(version)
        case .choosing(let why, let options):
            choosing(why, options)
        case .preview(let plan):
            preview(plan)
        case .sending:
            card {
                HStack(spacing: 10) {
                    ProgressView()
                    body("Asking…")
                }
                AskButton("Cancel") { session.cancel() }
            }
        case .answered(let reply):
            answered(reply)
        case .failed(let failure):
            card {
                body(failure.message)
                AskFlow {
                    if failure.retry != .none {
                        AskButton(failure.retry == .newQuestion ? "Ask Again" : "Try Again", prominent: true) { session.retry() }
                    }
                    addAsItem
                }
            }
        }
    }

    @ViewBuilder
    private var addAsItem: some View {
        if !session.question.isEmpty && session.earlier == nil {
            AskButton("Add as Item Instead") {
                onAddAsItem(session.question)
                dismiss()
            }
            .accessibilityIdentifier("ask-add-as-item")
        }
    }

    private var composing: some View {
        VStack(alignment: .leading, spacing: 16) {
            card {
                if let name = session.scopeName {
                    note("About \(name)")
                    AskButton("Not About This") { session.dropScope() }.accessibilityIdentifier("ask-drop-scope")
                }
                AskField(text: $session.draft, prompt: "What would you like to ask?") { session.submit() }
                AskFlow {
                    AskButton("Continue", prominent: true) { session.submit() }
                        .disabled(session.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        .accessibilityIdentifier("ask-compose-continue")
                }
                note("Nothing is sent yet. You see what would go first.")
            }
            if session.draft.isEmpty {
                card {
                    heading("Try")
                    ForEach(Array(session.suggestions.enumerated()), id: \.offset) { index, words in
                        AskButton(words) { session.draft = words }.accessibilityIdentifier("ask-suggestion-\(index)")
                    }
                }
            }
        }
    }

    private var followUp: some View {
        card {
            heading("Ask a follow-up")
            AskField(text: $session.draft, prompt: "One more question") { session.followUp() }
            AskFlow {
                AskButton("Continue") { session.followUp() }
                    .disabled(session.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    .accessibilityIdentifier("ask-follow-up")
            }
        }
    }

    private func consent(_ version: Int) -> some View {
        card {
            heading("Before you ask")
            body(AskConsentText.message(version: version) ?? "Update ClearList to use Ask ClearList.")
            AskFlow {
                AskButton("Continue", prominent: true) { Task { await session.agree() } }
                    .disabled(session.isWorking || AskConsentText.message(version: version) == nil)
                    .accessibilityIdentifier("ask-continue")
                AskButton("Not Now") { dismiss() }
                addAsItem
            }
        }
    }

    private func choosing(_ why: AskContext.Ask, _ options: [AskSession.Option]) -> some View {
        card {
            heading(why == .shared ? "Send this shared list?" : why == .same ? "Which one do you mean?"
                    : why == .unsure ? "Is this the one you mean?" : why == .privateList ? "Include this private list?" : "What is this about?")
            if why == .shared { body("It holds other people's words too.") }
            if why == .privateList { body(ListAboutText.askPrivate) }
            ForEach(Array(options.enumerated()), id: \.element.id) { index, option in
                AskButton("\(option.title), \(option.shared ? "a shared " : "a ")\(option.kind)\(option.detail.map { ", \($0)" } ?? "")") {
                    session.choose(option.id)
                }
                .accessibilityIdentifier("ask-option-\(index)")
            }
            AskFlow {
                AskButton("Cancel") { dismiss() }
                addAsItem
            }
        }
    }

    private func preview(_ plan: AskContext.Plan) -> some View {
        VStack(alignment: .leading, spacing: 16) {
            if session.isOffTopic {
                card {
                    body("This doesn't look like something ClearList can help with. It answers about your lists, plans, recipes and documents. You can still send it.")
                }
                .accessibilityIdentifier("ask-off-topic")
            }
            card {
                heading("What will be sent")
                ForEach(Array(plan.shows.enumerated()), id: \.offset) { _, line in body("• \(line)") }
                if let earlier = session.earlier { body("• Your earlier question: \u{201C}\(earlier)\u{201D}") }
                if plan.records.isEmpty { note("Nothing from your lists goes with it.") }
                ForEach(plan.records, id: \.ref) { record in
                    VStack(alignment: .leading, spacing: 2) {
                        body(record.title, weight: .semibold)
                        ForEach(Array(record.lines.enumerated()), id: \.offset) { _, line in note(line) }
                    }
                    .accessibilityElement(children: .combine)
                }
                if plan.leftOut > 0 { note("\(plan.leftOut) more didn't fit and won't be sent.") }
                note("Today's date, your time zone and your language go too.")
                note("This may be shared with Anthropic. Sending means you agree to that.")
            }
            .accessibilityIdentifier("ask-preview")
            AskFlow {
                AskButton(session.isOffTopic ? "Send Anyway" : "Send", prominent: true) { session.send() }
                    .accessibilityIdentifier("ask-send")
                addAsItem
            }
        }
    }

    // MARK: Answers

    private func titles(_ refs: [String]) -> [String] {
        refs.compactMap { ref in session.sent?.records.first { $0.ref == ref }?.title }
    }

    @ViewBuilder
    private func answered(_ reply: AskReply) -> some View {
        if session.canFollowUp {
            VStack(alignment: .leading, spacing: 16) {
                replyCards(reply)
                followUp
            }
        } else {
            replyCards(reply)
        }
    }

    @ViewBuilder
    private func replyCards(_ reply: AskReply) -> some View {
        switch reply {
        case .answer(let result):
            card {
                heading("Answer")
                body(result.text)
                extras(result)
                if !result.facts.isEmpty {
                    heading("From your data")
                    ForEach(Array(result.facts.enumerated()), id: \.offset) { _, fact in
                        VStack(alignment: .leading, spacing: 2) {
                            body("\(fact.name): \(fact.value)")
                            note("\u{201C}\(fact.quote)\u{201D}\(titles([fact.source]).first.map { " in \($0)" } ?? "")")
                        }
                        .accessibilityElement(children: .combine)
                    }
                }
                let sources = titles(result.sources)
                if !sources.isEmpty { note("Sources: \(AskCommandText.list(sources))") }
            }
        case .clarification(let result):
            card {
                heading("One question")
                body(result.text)
                if !session.canFollowUp { note("Ask again with that added.") }
            }
        case .notEnough(let result):
            card {
                heading("Not enough to go on")
                body(result.text)
                extras(result)
            }
        case .proposals(let result, let cards):
            VStack(alignment: .leading, spacing: 16) {
                if !result.text.isEmpty { card { body(result.text); extras(result) } }
                note("Nothing changes until you approve it.")
                ForEach(cards) { proposal($0) }
            }
        }
    }

    @ViewBuilder
    private func extras(_ result: AskResult) -> some View {
        if !result.missing.isEmpty { note("Missing: \(AskCommandText.list(result.missing))") }
        if !result.contradictions.isEmpty { note("Disagrees: \(AskCommandText.list(result.contradictions))") }
    }

    private func proposal(_ item: AskProposalCard) -> some View {
        let words = session.text(for: item.proposal)
        let listID = session.savedListID(item.index) ?? session.listID(of: item.proposal)
        let index = item.index
        return card {
            heading(words.title)
            ForEach(Array(words.lines.enumerated()), id: \.offset) { _, line in body(line) }
            if let notice = words.sharedNotice { note(notice) }
            if let note = item.note { self.note(note) }
            switch item.state {
            case .ready:
                if let unsupported = words.unsupported { note(unsupported) }
                AskFlow {
                    if !item.proposal.needsApproval {
                        if let listID {
                            AskButton(words.approve, prominent: true) { onOpen(listID); dismiss() }
                                .accessibilityIdentifier("ask-approve-\(index)")
                        }
                    } else if words.unsupported == nil, item.token != nil {
                        AskButton(words.approve, prominent: true) { Task { await session.approve(index) } }
                            .accessibilityIdentifier("ask-approve-\(index)")
                        if !AskProposalText.fields(item.proposal).isEmpty {
                            AskButton("Edit") { editing = Editing(id: index, fields: AskProposalText.fields(item.proposal)) }
                                .accessibilityIdentifier("ask-edit-\(index)")
                        }
                    }
                    AskButton("Dismiss") { session.dismiss(index) }
                        .accessibilityIdentifier("ask-dismiss-\(index)")
                }
            case .working:
                ProgressView().frame(minHeight: 44)
            case .done(let message):
                body(message, weight: .semibold).accessibilityIdentifier("ask-state-\(index)")
                AskFlow {
                    if session.canUndo(index) {
                        AskButton("Undo") { Task { await session.undo(index) } }
                            .accessibilityIdentifier("ask-undo-\(index)")
                    }
                    if let listID { AskButton("Open") { onOpen(listID); dismiss() } }
                }
            case .closed(let message):
                body(message, weight: .semibold).accessibilityIdentifier("ask-state-\(index)")
                if let listID { AskButton("Open") { onOpen(listID); dismiss() } }
            case .dismissed:
                note("Dismissed. Nothing changed.").accessibilityIdentifier("ask-state-\(index)")
            }
        }
    }

    // MARK: Pieces

    private func card(@ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 8) { content() }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .styledCard()
            .accessibilityElement(children: .contain)
    }

    private func heading(_ text: String) -> some View {
        body(text, weight: .bold).accessibilityAddTraits(.isHeader)
    }

    private func body(_ text: String, weight: Font.Weight = .regular) -> some View {
        Text(text)
            .appFont(size: 16, weight: weight)
            .foregroundStyle(Theme.current.text)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func note(_ text: String) -> some View {
        Text(text)
            .appFont(size: 13)
            .foregroundStyle(Theme.current.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
    }
}

// MARK: - Edit a proposal

private struct AskEditSheet: View {
    @State var fields: [AskEditField]
    let onSave: ([AskEditField]) -> Void
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                ForEach($fields) { $field in
                    Section(field.label) {
                        switch field.kind {
                        case .lines:
                            TextField(field.label, text: $field.value, axis: .vertical).lineLimit(3...12)
                        case .choice(let choices):
                            Picker(field.label, selection: $field.value) {
                                ForEach(choices, id: \.self) { Text($0 == "done" ? "Done" : $0 == "not_done" ? "Not done" : $0).tag($0) }
                            }
                            .pickerStyle(.inline)
                            .labelsHidden()
                        case .text:
                            TextField(field.label, text: $field.value)
                        case .day:
                            DatePicker(field.label, selection: Binding(
                                get: { AskDays.date(day: field.value) ?? Date() },
                                set: { field.value = AskDays.wireDay($0) }), displayedComponents: .date)
                                .environment(\.calendar, AskDays.calendar)
                                .environment(\.timeZone, AskDays.zone)
                        case .time:
                            Toggle("At a set time", isOn: Binding(
                                get: { !field.value.isEmpty }, set: { field.value = $0 ? "18:00" : "" })) // OWNER REVIEW
                            if !field.value.isEmpty {
                                DatePicker(field.label, selection: Binding(
                                    get: { AskDays.date(time: field.value) ?? Date() },
                                    set: { field.value = AskDays.wireTime($0) }), displayedComponents: .hourAndMinute)
                                    .environment(\.calendar, AskDays.calendar)
                                    .environment(\.timeZone, AskDays.zone)
                            }
                        }
                    }
                    .styledRow()
                }
            }
            .styledList()
            .navigationTitle("Edit")
            #if canImport(UIKit)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { BarButton("Cancel", systemImage: "xmark") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    BarButton("Save", systemImage: "checkmark") { onSave(fields); dismiss() }
                }
            }
        }
        .appStyled()
    }
}
