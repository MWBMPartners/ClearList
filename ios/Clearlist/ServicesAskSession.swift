//
//  ServicesAskSession.swift
//  Clearlist
//
//  One question to Ask ClearList (ClearList V2 P5-1; API_CONTRACT §17): consent, which records, what goes (shown
//  before it goes), the answer's cards, and Approve, Edit, Dismiss and Undo. Held in memory only: closing the sheet
//  forgets it, and no question or answer is stored or logged. Words are OWNER REVIEW.
//
//  Android: a ViewModel over the same client and rules.
//

import Foundation
import Observation
import SwiftData

@MainActor
@Observable
final class AskSession: Identifiable {
    enum Stage: Equatable {
        case starting
        case consent(version: Int)
        case choosing(AskContext.Ask, [Option])
        /// What will be sent. Nothing has gone.
        case preview(AskContext.Plan)
        case sending
        case answered(AskReply)
        case failed(AskFailure)
    }

    nonisolated struct Option: Equatable, Identifiable, Sendable {
        let id: String
        let title: String
        let kind: String
        let shared: Bool
        /// What tells it apart from another of the same name.
        var detail: String? = nil
    }

    private enum Undo {
        case server(String, listID: UUID?)
        case device(@MainActor () -> String)
    }

    let id = UUID()
    let question: String
    private(set) var stage = Stage.starting
    private(set) var isWorking = false
    private var status: AskStatus
    private let client: AskClient
    private let actions: AskActions
    private let ledger: AskAppliedLedger
    private let onStatus: (AskStatus?) -> Void
    private let timeZone: TimeZone
    private let locale: Locale

    /// The question: kept for a retry, so it is answered and counted once.
    private(set) var commandID = UUID()
    private(set) var pickedIDs: [String] = []
    /// What was shown and sent: the sources are named from it.
    private(set) var sent: AskContext.Plan?
    private var requestID = ""
    private var undos: [Int: Undo] = [:]
    private var sending: Task<Void, Never>?

    init(question: String, status: AskStatus, client: AskClient, actions: AskActions, ledger: AskAppliedLedger,
         timeZone: TimeZone = .current, locale: Locale = .current, onStatus: @escaping (AskStatus?) -> Void = { _ in }) {
        self.question = question
        self.status = status
        self.client = client
        self.actions = actions
        self.ledger = ledger
        self.timeZone = timeZone
        self.locale = locale
        self.onStatus = onStatus
    }

    // MARK: - Before anything is sent

    func start() {
        guard stage == .starting else { return }
        if status.consent { prepare() } else { stage = .consent(version: status.consentVersion) }
    }

    func agree() async {
        guard case .consent(let version) = stage, !isWorking else { return }
        isWorking = true
        defer { isWorking = false }
        do {
            status = try await client.consent(version: version)
            onStatus(status)
            if status.consent { prepare() } else { stage = .consent(version: status.consentVersion) }
        } catch {
            fail(error)
        }
    }

    /// Chooses the records again, from the app as it is now.
    func prepare() {
        let input = actions.contextInput(question, pickedIDs: pickedIDs)
        switch AskContext.pick(input) {
        case .send(let plan): stage = .preview(plan)
        case .which(let why, let ids):
            let places = ids.isEmpty ? input.places.filter { $0.parentID == nil } : ids.compactMap { id in input.places.first { $0.id == id } }
            let twice = Dictionary(grouping: places) { $0.name.lowercased() }.filter { $0.value.count > 1 }
            stage = .choosing(why, places.map { place in
                Option(id: place.id, title: place.name, kind: place.kind.rawValue, shared: place.shared,
                       detail: twice[place.name.lowercased()] == nil ? nil : place.items.count == 1 ? "1 item" : "\(place.items.count) items") // OWNER REVIEW
            })
        case .no: stage = .failed(.tooLarge)
        }
    }

    func choose(_ id: String) {
        if !pickedIDs.contains(id) { pickedIDs.append(id) }
        prepare()
    }

    // MARK: - Sending

    private func request(_ plan: AskContext.Plan) -> [String: Any] {
        let language = locale.language.languageCode?.identifier ?? "en"
        return AskClient.request(requestID: UUID(), commandID: commandID,
                                 command: question.trimmingCharacters(in: .whitespacesAndNewlines), records: plan.records,
                                 day: TripTime.localDate(actions.now(), zone: timeZone), timeZone: timeZone.identifier,
                                 locale: locale.region.map { "\(language)-\($0.identifier)" } ?? language)
    }

    /// The person's tap: sends exactly the plan on screen.
    func send() {
        guard case .preview(let plan) = stage else { return }
        stage = .sending
        sent = plan
        let body = request(plan)
        sending = Task {
            do {
                let result = try await client.ask(request: body, picked: plan.picked)
                guard !Task.isCancelled else { return }
                requestID = result.requestID
                stage = .answered(.make(result))
            } catch is CancellationError {
                return
            } catch {
                guard !Task.isCancelled else { return }
                if case .consentRequired = error as? AskFailure { await askForConsentAgain() } else { fail(error) }
            }
        }
    }

    /// Waits for the send in hand. Tests use it.
    func settled() async { await sending?.value }

    func cancel() {
        sending?.cancel()
        if stage == .sending, let sent { stage = .preview(sent) }
    }

    private func askForConsentAgain() async {
        do {
            status = try await client.status()
            onStatus(status)
            if AskConsentText.offersAsk(status) { stage = .consent(version: status.consentVersion) } else { fail(AskFailure.unavailable) }
        } catch {
            fail(error)
        }
    }

    private func fail(_ error: Error) {
        let failure = error as? AskFailure ?? .unreachable
        if failure.hidesAsk { onStatus(nil) }
        stage = .failed(failure)
    }

    /// Try Again: the same question keeps its `commandId`; one already answered takes a new one. Either way what goes
    /// is shown again first.
    func retry() {
        guard case .failed(let failure) = stage, failure.retry != .none else { return }
        if failure.retry == .newQuestion { commandID = UUID() }
        if status.consent { prepare() } else { stage = .consent(version: status.consentVersion) }
    }

    // MARK: - Proposals

    private func card(_ index: Int) -> AskProposalCard? {
        guard case .answered(.proposals(_, let cards)) = stage else { return nil }
        return cards.first { $0.index == index }
    }

    private func update(_ index: Int, _ change: (inout AskProposalCard) -> Void) {
        guard case .answered(.proposals(let result, var cards)) = stage, let at = cards.firstIndex(where: { $0.index == index }) else { return }
        change(&cards[at])
        stage = .answered(.proposals(result, cards))
    }

    private func close(_ index: Int, _ message: String) {
        update(index) { $0.state = .closed(message); $0.note = nil }
    }

    func canUndo(_ index: Int) -> Bool { undos[index] != nil }

    func text(for proposal: AskProposal) -> AskProposalText { AskProposalText.make(proposal, subject: actions.subject) }

    /// The list a proposal's target is on, to open or fetch again.
    func listID(of proposal: AskProposal) -> UUID? {
        guard let target = proposal.target else { return nil }
        if target.type == "item" { return actions.item(target.id)?.list.id }
        return actions.list(target.id)?.id
    }

    func dismiss(_ index: Int) {
        update(index) { $0.state = .dismissed }
    }

    /// Shows a proposal again as it stands now, with a new approval.
    private func showAgain(_ index: Int, _ proposal: AskProposal, note: String) async {
        do {
            let revised = try await client.revise(requestID: requestID, index: index, proposal: proposal, timeZone: timeZone.identifier)
            update(index) { $0.proposal = revised.proposal; $0.token = revised.token; $0.state = .ready; $0.note = note }
        } catch {
            let failure = error as? AskFailure ?? .unreachable
            if failure.hidesAsk { onStatus(nil) }
            if failure == .notFound { close(index, AskStep.from(state: "not_found").closedMessage) }
            else { update(index) { $0.state = .ready; $0.note = failure.message } }
        }
    }

    /// The person's edit, checked by the server before it can be approved.
    func revise(_ index: Int, _ fields: [AskEditField]) async {
        guard let card = card(index), card.state == .ready else { return }
        update(index) { $0.state = .working }
        await showAgain(index, AskProposalText.edited(card.proposal, fields), note: "Edited. Check it, then approve.")
    }

    private static let changedNote = "This has changed since it was shown. Check it again."

    /// §17.4 step 1: a record that lives on this device is compared with what was shown.
    private func staleRevision(_ proposal: AskProposal) -> (stale: Bool, now: String?) {
        guard let target = proposal.target, !target.shared else { return (false, nil) }
        let now = actions.revision(of: target)
        return (now != target.revision, now)
    }

    func approve(_ index: Int) async {
        guard let card = card(index), card.state == .ready, let token = card.token else { return }
        update(index) { $0.state = .working }
        let proposal = card.proposal
        let before = staleRevision(proposal)
        if before.stale {
            guard let now = before.now else { return close(index, AskStep.from(state: "not_found").closedMessage) }
            return await showAgain(index, proposal.with(targetRevision: now), note: Self.changedNote)
        }
        let listID = listID(of: proposal)
        do {
            let approval = try await client.approve(requestID: requestID, index: index, proposal: proposal, token: token,
                                                    timeZone: timeZone.identifier)
            let step = AskStep.from(state: approval.state)
            switch step {
            case .done:
                if let undo = approval.undo { undos[index] = .server(undo, listID: listID) }
                update(index) { $0.state = .done("Done."); $0.note = nil }
            case .pending:
                close(index, "Sent. The tick waits for an admin.")
            case .perform:
                await perform(index, proposal, key: approval.key)
            case .stale:
                await showAgain(index, proposal, note: Self.changedNote)
            case .closed(let message):
                close(index, message)
            }
            if step.refetches, let listID { await actions.syncEngine.refetch(listID: listID) }
        } catch {
            let failure = error as? AskFailure ?? .unreachable
            if failure.hidesAsk { onStatus(nil) }
            switch failure {
            case .approvalExpired: await showAgain(index, proposal, note: "That approval ran out. Check it, then approve again.")
            // Nothing is known to have changed, and sending the same approval again carries it out once.
            default: update(index) { $0.state = .ready; $0.note = failure.message }
            }
        }
    }

    /// The server left it to the app (§17.4 `device`).
    private func perform(_ index: Int, _ proposal: AskProposal, key: String) async {
        guard !ledger.contains(key) else { return close(index, "Already done.") }
        // It may have changed while the server was asked.
        let after = staleRevision(proposal)
        if after.stale {
            guard let now = after.now else { return close(index, AskStep.from(state: "not_found").closedMessage) }
            return await showAgain(index, proposal.with(targetRevision: now), note: Self.changedNote)
        }
        switch actions.apply(proposal) {
        case .closed(let message):
            close(index, message)
        case .done(let change):
            ledger.record(key)
            if let undo = change.undo { undos[index] = .device(undo) }
            var message = change.message
            if change.needsNotifications, await !NotificationService.shared.requestAuthorizationIfNeeded() {
                message += ". Notifications are off for ClearList, so it won't ring."
            }
            update(index) { $0.state = .done(message); $0.note = nil }
        }
    }

    func undo(_ index: Int) async {
        guard let card = card(index), case .done = card.state, let undo = undos[index] else { return }
        let done = card.state
        update(index) { $0.state = .working }
        switch undo {
        case .device(let run):
            undos[index] = nil
            close(index, run())
        case .server(let token, let listID):
            do {
                let answer = try await client.undo(token)
                undos[index] = nil
                close(index, AskStep.undone(state: answer.state, kept: answer.kept))
                if let listID { await actions.syncEngine.refetch(listID: listID) }
            } catch {
                let failure = error as? AskFailure ?? .unreachable
                if failure == .undoExpired { undos[index] = nil; close(index, failure.message) }
                else { update(index) { $0.state = done; $0.note = failure.message } }
            }
        }
    }
}
