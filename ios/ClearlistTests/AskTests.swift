import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// A stand-in for the `assistant` function: it answers by op and keeps every body it was sent.
@MainActor
private final class StubAsk: AskTransport {
    var bodies: [[String: Any]] = []
    var replies: [String: [(Int, [String: Any])]] = [:]
    var offline = false

    func on(_ op: String, _ reply: [String: Any], status: Int = 200) {
        replies[op, default: []].append((status, reply.merging(["v": 1]) { a, _ in a }))
    }

    var ops: [String] { bodies.compactMap { $0["op"] as? String } }

    func post(_ body: [String: Any], timeout: TimeInterval) async throws -> (status: Int, data: Data) {
        bodies.append(body)
        if offline { throw URLError(.notConnectedToInternet) }
        let op = body["op"] as? String ?? ""
        guard var queue = replies[op], !queue.isEmpty else { return (404, Data("{}".utf8)) }
        let next = queue.count > 1 ? queue.removeFirst() : queue[0]
        replies[op] = queue
        return (next.0, try JSONSerialization.data(withJSONObject: next.1))
    }
}

/// An in-memory store with one Groceries list holding Milk.
@MainActor
private struct Fixture {
    let container: ModelContainer
    let list: ClearList
    let milk: ListItem
    let defaults: UserDefaults
    var context: ModelContext { container.mainContext }
    var actions: AskActions { AskActions(context: context, smartSuggestions: false) }

    init() throws {
        container = try ModelContainer(
            for: ClearList.self, ListItem.self, AppliedInboxOperation.self, StoreLayout.self, PurchaseHistory.self, Receipt.self,
            ReceiptItem.self, HouseholdMember.self, UserCustomItem.self, CustomEmojiMapping.self, Recipe.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        list = ClearList(name: "Groceries", listType: .grocery)
        container.mainContext.insert(list)
        milk = ListItem(name: "Milk", emoji: "", quantity: 1, unit: "each", category: .dairy, sortOrder: 0)
        container.mainContext.insert(milk)
        list.items.append(milk)
        try container.mainContext.save()
        let name = "AskTests.\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: name)!
    }

    var names: [String] { actions.items(of: list).map(\.name) }

    func session(_ stub: StubAsk, question: String = "What should I buy for my groceries?", consent: Bool = true) -> AskSession {
        AskSession(question: question, status: AskStatus(available: true, consent: consent, consentVersion: 1),
                   client: AskClient(transport: stub), actions: actions,
                   ledger: AskAppliedLedger(defaults: defaults, scope: "test"),
                   timeZone: TimeZone(identifier: "Europe/London")!, locale: Locale(identifier: "en_GB"))
    }

    func listTarget(revision: String? = nil) -> [String: Any] {
        ["type": "list", "id": list.id.uuidString.lowercased(),
         "revision": revision ?? actions.revision(of: AskBound(type: "list", id: list.id.uuidString.lowercased(), revision: "", shared: false))!,
         "shared": false]
    }

    func addProposal(revision: String? = nil, items: [String] = ["Olive oil"]) -> [String: Any] {
        ["action": "item.add", "target": listTarget(revision: revision), "params": ["items": items], "risk": "private",
         "needsApproval": true, "sources": ["L1"]]
    }

    static func answer(_ kind: String, proposals: [[String: Any]] = [], text: String = "Here you are.") -> [String: Any] {
        ["schemaVersion": 1, "requestId": "11111111-1111-1111-1111-111111111111", "kind": kind, "text": text, "fields": [Any](),
         "proposals": proposals, "missing": [Any](), "contradictions": [Any](), "sources": ["L1"],
         "approvals": proposals.indices.map { "token-\($0)" }]
    }
}

private func cards(_ session: AskSession) async -> [AskProposalCard] {
    await session.settled()
    if case .answered(.proposals(_, let cards)) = await session.stage { return cards }
    return []
}

// MARK: - The client

@MainActor
@Suite struct AskClientTests {
    @Test func statusAndConsentAreRead() async throws {
        let stub = StubAsk()
        stub.on("status", ["available": true, "consent": false, "consent_version": 1])
        stub.on("consent", ["available": true, "consent": false, "consent_version": 1])
        let client = AskClient(transport: stub)
        #expect(try await client.status() == AskStatus(available: true, consent: false, consentVersion: 1))
        _ = try await client.consent(version: nil)
        #expect(stub.bodies.last?["version"] is NSNull)
    }

    @Test func noFunctionNoNetworkAndNonsenseAllMeanUnreachable() async {
        let stub = StubAsk()
        await #expect(throws: AskFailure.unreachable) { try await AskClient(transport: stub).status() }
        stub.offline = true
        await #expect(throws: AskFailure.unreachable) { try await AskClient(transport: stub).status() }
        stub.offline = false
        stub.on("status", ["hello": true])
        await #expect(throws: AskFailure.unreachable) { try await AskClient(transport: stub).status() }
    }

    @Test(arguments: [
        (401, nil, AskFailure.signedOut), (400, "invalid_body", .rejected), (403, "ask_unavailable", .unavailable),
        (403, "consent_required", .consentRequired(version: 2)), (403, "account_unavailable", .accountUnavailable),
        (404, "not_found", .notFound), (409, "approval_expired", .approvalExpired), (409, "approval_invalid", .approvalExpired),
        (409, "undo_expired", .undoExpired), (409, "undo_invalid", .undoExpired), (409, "in_progress", .inProgress),
        (409, "already_answered", .alreadyAnswered), (413, "body_too_large", .tooLarge), (413, "too_large", .tooLarge),
        (422, "invalid_request", .rejected), (422, "list_not_picked", .listNotPicked), (422, "cannot_send", .cannotSend),
        (422, "no_answer", .noAnswer), (502, "no_answer", .noAnswer), (429, "limit_reached", .limitReached),
        (429, "rate_limited", .rateLimited(seconds: 60)), (503, "paused", .paused), (503, "try_again", .tryAgain),
        (504, "try_again", .tryAgain), (500, nil, .tryAgain), (404, nil, .unreachable),
    ] as [(Int, String?, AskFailure)])
    func everyRefusalIsRead(status: Int, code: String?, expected: AskFailure) throws {
        var body: [String: Any] = ["error": "x", "consent_version": 2, "retryAfter": 60]
        body["code"] = code
        #expect(AskFailure.from(status: status, data: try JSONSerialization.data(withJSONObject: body)) == expected)
    }

    @Test func onlySomeFailuresCanBeTriedAgainAndOnlyTwoHideAsk() {
        #expect(AskFailure.tryAgain.retry == .sameQuestion && AskFailure.inProgress.retry == .sameQuestion)
        #expect(AskFailure.alreadyAnswered.retry == .newQuestion)
        #expect(AskFailure.limitReached.retry == .none && AskFailure.cannotSend.retry == .none)
        #expect(AskFailure.unavailable.hidesAsk && AskFailure.accountUnavailable.hidesAsk && !AskFailure.paused.hidesAsk)
    }

    @Test func approvingSendsTheProposalBackUnchanged() async throws {
        let stub = StubAsk()
        stub.on("approve", ["state": "done", "undo": "u1.x", "key": "k"])
        let raw: [String: Any] = ["action": "item.add", "target": ["type": "list", "id": "a", "revision": "r", "shared": true],
                                  "params": ["items": ["Milk"]], "risk": "shared", "needsApproval": true, "sources": ["L1"]]
        let proposal = AskProposal(raw: try JSONDecoder().decode(InboxJSON.self, from: JSONSerialization.data(withJSONObject: raw)))
        let reply = try await AskClient(transport: stub).approve(requestID: "q", index: 0, proposal: proposal, token: "t", timeZone: "UTC")
        #expect(reply == AskApproval(state: "done", undo: "u1.x", key: "k"))
        #expect(NSDictionary(dictionary: stub.bodies[0]["proposal"] as? [String: Any] ?? [:]).isEqual(to: raw))
    }

    @Test func aRequestIsInTheContractsShape() {
        let record = AskContext.Record(ref: "L1", type: "list", id: "a", revision: "r", shared: false, title: "Groceries", lines: ["Milk"])
        let id = UUID()
        let body = AskClient.request(requestID: id, commandID: id, command: "What?", records: [record], day: "2026-12-22",
                                     timeZone: "Europe/London", locale: "en-GB")
        #expect(Set(body.keys) == ["schemaVersion", "requestId", "commandId", "purpose", "command", "context", "evidence", "day", "timeZone", "locale"])
        #expect(body["requestId"] as? String == id.uuidString.lowercased())
        #expect(Set((body["context"] as? [[String: Any]])?.first?.keys.map { $0 } ?? []) == ["ref", "type", "id", "revision", "shared", "title", "lines"])
    }
}

// MARK: - The pure rules

@Suite struct AskCardTests {
    @Test func plainWordsAreAddedAndOnlyQuestionsAreAsked() {
        let not = NativeCommand.Outcome.notUnderstood(.unknown)
        #expect(AskRouting.route("milk", not, askAvailable: true) == .add)
        #expect(AskRouting.route("plan B", not, askAvailable: true) == .add)
        #expect(AskRouting.route("what should I cook tonight", not, askAvailable: true) == .ask)
        #expect(AskRouting.route("enough for eight?", not, askAvailable: true) == .ask)
        // No Ask: quick add as it was.
        #expect(AskRouting.route("what should I cook tonight?", not, askAvailable: false) == .add)
        #expect(AskRouting.route("x", .open(id: "a"), askAvailable: false) == .command(.open(id: "a")))
    }

    @Test(arguments: [("answer", "answer"), ("draft", "answer"), ("clarification", "clarification"), ("abstain", "notEnough"),
                      ("insufficient_evidence", "notEnough"), ("something_new", "notEnough"), ("action_proposals", "notEnough")])
    func kindsBecomeCards(kind: String, card: String) {
        let reply = AskReply.make(AskResult(requestID: "r", kind: kind, text: "t"))
        let name: String = switch reply {
        case .answer: "answer"
        case .clarification: "clarification"
        case .proposals: "proposals"
        case .notEnough: "notEnough"
        }
        #expect(name == card)
    }

    @Test func eachProposalGetsItsOwnToken() {
        let proposal = AskProposal(raw: .object(["action": .string("item.add")]))
        var result = AskResult(requestID: "r", kind: "action_proposals", text: "")
        result.proposals = [proposal, proposal]
        result.approvals = [nil, "b"]
        guard case .proposals(_, let cards) = AskReply.make(result) else { Issue.record("not proposals"); return }
        #expect(cards.map(\.token) == [nil, "b"])
        #expect(cards.map(\.index) == [0, 1])
    }

    @Test func everyApprovalStateHasAStep() {
        #expect(AskStep.from(state: "done") == .done && AskStep.from(state: "device") == .perform)
        #expect(AskStep.from(state: "pending") == .pending && AskStep.from(state: "changed") == .stale)
        for state in ["already", "not_found", "read_only", "refused", "dates", "needs_app", "new_state"] {
            guard case .closed(let message) = AskStep.from(state: state) else { Issue.record("\(state) isn't closed"); continue }
            #expect(!message.isEmpty)
        }
        #expect(AskStep.done.refetches && AskStep.pending.refetches && !AskStep.perform.refetches && !AskStep.stale.refetches)
        for state in ["undone", "partly", "changed", "refused", "not_found"] { #expect(!AskStep.undone(state: state, kept: 2).isEmpty) }
    }

    @Test func aProposalSaysWhatWillChangeAndCanBeEdited() {
        let target = AskBound(type: "item", id: "i", revision: "1", shared: false)
        let mark = AskProposal(raw: .object(["action": .string("item.mark"), "target": target.json, "params": .object(["state": .string("done")])]))
        let words = AskProposalText.make(mark) { _ in .init(name: "Milk", current: ["state": "not done"]) }
        #expect(words.title == "Tick off \u{201C}Milk\u{201D}" && words.lines == ["Now: not done"] && words.unsupported == nil)

        let add = AskProposal(raw: .object(["action": .string("item.add"), "target": target.json,
                                            "params": .object(["items": .array([.string("Eggs")])])]))
        var fields = AskProposalText.fields(add)
        fields[0].value = "Eggs\n\n Bread "
        #expect(AskProposalText.edited(add, fields).lines("items") == ["Eggs", "Bread"])
        #expect(AskProposalText.edited(add, fields).target == target)

        let reminder = AskProposal(raw: .object(["action": .string("reminder.propose"), "params":
            .object(["title": .string("Buy"), "day": .string("2027-01-02"), "time": .null])]))
        #expect(AskProposalText.edited(reminder, AskProposalText.fields(reminder)).raw == reminder.raw)

        for action in ["filing.propose", "who.knows"] {
            let other = AskProposal(raw: .object(["action": .string(action)]))
            #expect(AskProposalText.make(other) { _ in nil }.unsupported != nil, "\(action)")
        }
    }

    @Test func anApprovalIsRecordedOnceAndTheListStaysBounded() {
        let name = "AskCardTests.\(UUID().uuidString)"
        let ledger = AskAppliedLedger(defaults: UserDefaults(suiteName: name)!, scope: "a")
        ledger.record("first")
        ledger.record("first")
        #expect(ledger.contains("first"))
        #expect(!AskAppliedLedger(defaults: ledger.defaults, scope: "b").contains("first"))
        for n in 0..<AskAppliedLedger.limit { ledger.record("k\(n)") }
        #expect(!ledger.contains("first") && ledger.contains("k\(AskAppliedLedger.limit - 1)"))
        ledger.defaults.removePersistentDomain(forName: name)
    }

    @Test func aRevisionMovesWithAnyPart() {
        #expect(AskRevision.make(["a", "b"]) == AskRevision.make(["a", "b"]))
        #expect(AskRevision.make(["a", "b"]) != AskRevision.make(["ab", ""]))
        #expect(AskRevision.make(["x"]).allSatisfy { $0.isLetter || $0.isNumber })
    }

    @Test func theConsentWordingPromisesNoRemoval() {
        let words = AskConsentText.message(version: 1) ?? ""
        #expect(words.contains("may be shared with Anthropic") && words.contains("By continuing, you agree"))
        #expect(!words.lowercased().contains("remov"))
        #expect(!AskConsentText.offersAsk(AskStatus(available: true, consent: true, consentVersion: 2)))
        #expect(!AskConsentText.offersAsk(AskStatus(available: false, consent: true, consentVersion: 1)))
        #expect(!AskConsentText.offersAsk(nil))
    }
}

// MARK: - A question, start to finish

@MainActor
@Suite(.serialized) struct AskSessionTests {
    @Test func nothingIsSentBeforeAgreeingAndTapping() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        stub.on("consent", ["available": true, "consent": true, "consent_version": 1])
        stub.on("ask", Fixture.answer("answer"))
        let session = fixture.session(stub, consent: false)
        session.start()
        #expect(session.stage == .consent(version: 1) && stub.bodies.isEmpty)
        await session.agree()
        guard case .preview(let plan) = session.stage else { Issue.record("no preview: \(session.stage)"); return }
        #expect(stub.ops == ["consent"])
        #expect(plan.records.first?.title == "Groceries" && plan.records.first?.lines == ["Milk"])
        session.send()
        await session.settled()
        #expect(stub.ops == ["consent", "ask"])
        let request = stub.bodies[1]["request"] as? [String: Any]
        #expect(request?["locale"] as? String == "en-GB" && request?["timeZone"] as? String == "Europe/London")
        guard case .answered(.answer) = session.stage else { Issue.record("no answer"); return }
    }

    @Test func aRetryKeepsTheQuestionsIdAndAnAnsweredOneTakesANewOne() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        stub.on("ask", ["code": "try_again"], status: 503)
        stub.on("ask", ["code": "already_answered"], status: 409)
        stub.on("ask", Fixture.answer("answer"))
        let session = fixture.session(stub)
        session.start()
        for _ in 0..<3 {
            session.send()
            await session.settled()
            session.retry()
        }
        let ids = stub.bodies.compactMap { ($0["request"] as? [String: Any])?["commandId"] as? String }
        #expect(ids.count == 3 && ids[0] == ids[1] && ids[1] != ids[2])
    }

    @Test func consentTakenBackElsewhereAsksAgain() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        stub.on("ask", ["code": "consent_required", "consent_version": 1], status: 403)
        stub.on("status", ["available": true, "consent": false, "consent_version": 1])
        let session = fixture.session(stub)
        session.start()
        session.send()
        await session.settled()
        #expect(session.stage == .consent(version: 1))
    }

    @Test func approvingAddsOnceAndUndoTakesItBack() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        stub.on("ask", Fixture.answer("action_proposals", proposals: [fixture.addProposal(), fixture.addProposal()]))
        stub.on("approve", ["state": "device", "undo": NSNull(), "key": "same-key"])
        let session = fixture.session(stub)
        session.start()
        session.send()
        #expect(await cards(session).count == 2)
        #expect(fixture.names == ["Milk"], "Nothing is applied without approval")
        await session.approve(0)
        #expect(fixture.names == ["Milk", "Olive oil"])
        #expect(session.canUndo(0))
        // The same approval again, as a lost reply would send it.
        await session.approve(1)
        #expect(fixture.names == ["Milk", "Olive oil"])
        #expect(await cards(session)[1].state == .closed("Already done."))
        await session.undo(0)
        #expect(fixture.names == ["Milk"])
        #expect(await cards(session)[0].state == .closed("Undone."))
    }

    /// Security review 2, note: a crash between the change and its record must not let a repeat make it twice.
    @Test func anApprovalIsRecordedBeforeItsChangeIsSaved() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        stub.on("ask", Fixture.answer("action_proposals", proposals: [fixture.addProposal()]))
        stub.on("approve", ["state": "device", "undo": NSNull(), "key": "one-key"])
        let session = fixture.session(stub)
        session.start()
        session.send()
        #expect(await cards(session).count == 1)
        let ledger = AskAppliedLedger(defaults: fixture.defaults, scope: "test")
        nonisolated(unsafe) var recordedAtSave: [Bool] = []
        let watch = NotificationCenter.default.addObserver(forName: ModelContext.willSave, object: fixture.context, queue: nil) { _ in
            recordedAtSave.append(ledger.contains("one-key"))
        }
        defer { NotificationCenter.default.removeObserver(watch) }
        await session.approve(0)
        #expect(fixture.names == ["Milk", "Olive oil"])
        #expect(recordedAtSave.first == true)
    }

    @Test func aPrivateRecordThatChangedIsShownAgainAndNotApplied() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        stub.on("ask", Fixture.answer("action_proposals", proposals: [fixture.addProposal()]))
        let session = fixture.session(stub)
        session.start()
        session.send()
        #expect(await cards(session).count == 1)
        fixture.list.name = "Big shop"
        stub.on("revise", ["proposal": fixture.addProposal(), "approval": "fresh"])
        await session.approve(0)
        #expect(stub.ops == ["ask", "revise"], "Not approved until it is seen again")
        let target = (stub.bodies[1]["proposal"] as? [String: Any])?["target"] as? [String: Any]
        #expect(target?["revision"] as? String == fixture.listTarget()["revision"] as? String)
        let card = await cards(session)[0]
        #expect(card.state == .ready && card.token == "fresh" && card.note != nil)
        #expect(fixture.names == ["Milk"])
    }

    @Test func anExpiredApprovalIsShownAgainAndARefusalChangesNothing() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        stub.on("ask", Fixture.answer("action_proposals", proposals: [fixture.addProposal()]))
        stub.on("approve", ["code": "approval_expired"], status: 409)
        stub.on("approve", ["state": "read_only", "undo": NSNull(), "key": "k"])
        stub.on("revise", ["proposal": fixture.addProposal(), "approval": "fresh"])
        let session = fixture.session(stub)
        session.start()
        session.send()
        _ = await cards(session)
        await session.approve(0)
        #expect(await cards(session)[0].token == "fresh")
        await session.approve(0)
        #expect(await cards(session)[0].state == .closed(AskStep.from(state: "read_only").closedMessage))
        #expect(fixture.names == ["Milk"])
    }

    @Test func theServersOwnChangeIsUndoneThroughTheServer() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        stub.on("ask", Fixture.answer("action_proposals", proposals: [fixture.addProposal()]))
        stub.on("approve", ["state": "done", "undo": "u1.token", "key": "k"])
        stub.on("undo", ["state": "partly", "kept": 1])
        let session = fixture.session(stub)
        session.start()
        session.send()
        _ = await cards(session)
        await session.approve(0)
        #expect(fixture.names == ["Milk"], "The server wrote it; the device doesn't write it again")
        await session.undo(0)
        #expect(stub.bodies.last?["undo"] as? String == "u1.token")
        #expect(await cards(session)[0].state == .closed(AskStep.undone(state: "partly", kept: 1)))
    }

    @Test func aDismissedProposalDoesNothing() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        stub.on("ask", Fixture.answer("action_proposals", proposals: [fixture.addProposal()]))
        let session = fixture.session(stub)
        session.start()
        session.send()
        _ = await cards(session)
        session.dismiss(0)
        await session.approve(0)
        #expect(stub.ops == ["ask"] && fixture.names == ["Milk"])
    }
}

// MARK: - Commands with no model

@MainActor
@Suite(.serialized) struct AskCommandTests {
    private func run(_ text: String, _ fixture: Fixture, chosen: Bool = false) -> (NativeCommand.Outcome, AskCommandCard?) {
        let actions = fixture.actions
        let outcome = NativeCommand.read(actions.commandInput(text, defaultListID: fixture.list.id, locale: Locale(identifier: "en_GB")))
        guard case .card(let card) = AskCommands(actions: actions).result(for: outcome, boxListID: fixture.list.id, chosen: chosen)
        else { return (outcome, nil) }
        return (outcome, card)
    }

    @Test func addingToTheListInTheBoxHappensAndCanBeUndone() throws {
        let fixture = try Fixture()
        let card = run("add eggs", fixture).1
        #expect(fixture.names == ["Milk", "eggs"])
        #expect(card?.buttons.map(\.title) == ["Open", "Undo"])
        #expect(card?.undo?() == "Undone.")
        #expect(fixture.names == ["Milk"])
    }

    @Test func undoLeavesWhatWasTickedSince() throws {
        let fixture = try Fixture()
        let card = run("add eggs", fixture).1
        fixture.actions.items(of: fixture.list).last?.isChecked = true
        #expect(card?.undo?().hasPrefix("Partly") == true)
        #expect(fixture.names == ["Milk", "eggs"])
    }

    @Test func aTickIsOfferedAndThenDoneWithUndo() throws {
        let fixture = try Fixture()
        let (outcome, offered) = run("tick off milk", fixture)
        #expect(!fixture.milk.isChecked && offered?.buttons.map(\.title) == ["Tick Off"])
        guard case .card(let done) = AskCommands(actions: fixture.actions).result(for: outcome, boxListID: nil, chosen: true)
        else { Issue.record("no card"); return }
        #expect(fixture.milk.isChecked)
        #expect(done.undo?() == "Undone.")
        #expect(!fixture.milk.isChecked)
    }

    @Test func twoListsOfOneNameAreToldApart() throws {
        let fixture = try Fixture()
        fixture.context.insert(ClearList(name: "Groceries", listType: .grocery))
        try fixture.context.save()
        let actions = fixture.actions
        let outcome = NativeCommand.read(actions.commandInput("add eggs to groceries", defaultListID: nil,
                                                             locale: Locale(identifier: "en_GB")))
        guard case .card(let card) = AskCommands(actions: actions).result(for: outcome, boxListID: nil) else {
            Issue.record("no card"); return
        }
        #expect(card.buttons.map(\.title).sorted() == ["Groceries \u{00B7} 0", "Groceries \u{00B7} 1"])
    }

    @Test func aRefusalSaysWhoAndOpensTheRightScreen() throws {
        let fixture = try Fixture()
        let card = run("share groceries", fixture).1
        #expect(card?.title == AskCommandText.refusal(.share))
        #expect(card?.buttons.map(\.title) == ["Share Groceries"])
        #expect(fixture.names == ["Milk"])
    }

    @Test func theContextSentIsOnlyWhatIsNamed() throws {
        let fixture = try Fixture()
        let other = ClearList(name: "Presents", listType: .gift)
        fixture.context.insert(other)
        guard case .send(let plan) = AskContext.pick(fixture.actions.contextInput("What is on my groceries list?"))
        else { Issue.record("not sent"); return }
        #expect(plan.records.map(\.title) == ["Groceries"] && plan.picked.isEmpty)
    }
}

// MARK: - Amounts, undo, and what a card shows

@MainActor
@Suite(.serialized) struct AskUndoSafetyTests {
    private func proposal(_ action: String, _ params: [String: InboxJSON], target: AskBound? = nil, risk: String = "private") -> AskProposal {
        var raw: [String: InboxJSON] = ["action": .string(action), "params": .object(params), "risk": .string(risk)]
        if let target { raw["target"] = target.json }
        return AskProposal(raw: .object(raw))
    }

    private func change(_ applied: AskApplied) throws -> AskChange {
        guard case .done(let change) = applied else { throw CocoaError(.featureUnsupported) }
        return change
    }

    private func bound(_ type: String, _ id: UUID) -> AskBound {
        AskBound(type: type, id: id.uuidString.lowercased(), revision: "1", shared: false)
    }

    private func created(_ change: AskChange, _ fixture: Fixture) throws -> ClearList {
        try #require(fixture.actions.lists.first { $0.id == change.listID })
    }

    private func makeViewer(_ list: ClearList) {
        list.isSharedRemotely = true
        list.sharedAccountScope = "uitest-votes"   // visible while signed out (DEBUG, `isVisible`)
        list.shareRole = "viewer"
    }

    @Test func aNewListKeepsItsAmounts() throws {
        let fixture = try Fixture()
        let made = try change(fixture.actions.apply(proposal("list.create", ["title": .string("Bake"), "items": .array([.string("2 kg flour")])])))
        let item = try #require(fixture.actions.items(of: created(made, fixture)).first)
        #expect(item.name == "flour" && item.quantity == 2 && item.unit == "kg")
    }

    @Test func undoKeepsAnItemGivenANoteSince() throws {
        let fixture = try Fixture()
        let made = try change(fixture.actions.add([.init(name: "Eggs")], to: fixture.list, typed: false))
        fixture.actions.items(of: fixture.list).last?.notes = "Free range"
        #expect(made.undo?().hasPrefix("Partly") == true)
        #expect(fixture.names == ["Milk", "Eggs"])
    }

    @Test func undoKeepsANewListWhoseItemWasGivenADueDate() throws {
        let fixture = try Fixture()
        let made = try change(fixture.actions.apply(proposal("list.create", ["title": .string("Bake"), "items": .array([.string("Flour")])])))
        let list = try created(made, fixture)
        fixture.actions.items(of: list).first?.dueDate = Date(timeIntervalSince1970: 2_000_000_000)
        #expect(made.undo?() != "Undone.")
        #expect(fixture.actions.lists.contains { $0.id == made.listID })
    }

    @Test func undoOfTripDatesLeavesANewerEndDate() throws {
        let fixture = try Fixture()
        let trip = ClearList(name: "Spain", listType: .general)
        trip.layout = TripLayout.itinerary
        trip.eventDate = TripTime.noon(day: "2027-03-01", zone: .current)
        trip.eventEndDate = TripTime.noon(day: "2027-03-05", zone: .current)
        fixture.context.insert(trip)
        #expect(trip.isTripNode)
        let made = try change(fixture.actions.apply(proposal("trip.change", ["field": .string("start_day"), "value": .string("2027-03-02")],
                                                             target: bound("list", trip.id))))
        let newer = TripTime.noon(day: "2027-03-09", zone: .current)
        trip.eventEndDate = newer
        #expect(made.undo?() != "Undone.")
        #expect(trip.eventEndDate == newer)
    }

    @Test func nothingIsUndoneByAViewer() throws {
        let fixture = try Fixture()
        let day = proposal("reminder.propose", ["day": .string("2099-01-02")], target: bound("item", fixture.milk.id))
        let reminder = try change(fixture.actions.apply(day))
        let trip = ClearList(name: "Spain", listType: .general)
        trip.layout = TripLayout.itinerary
        fixture.context.insert(trip)
        let rename = try change(fixture.actions.apply(proposal("trip.change", ["field": .string("title"), "value": .string("Portugal")],
                                                               target: bound("list", trip.id))))
        makeViewer(fixture.list)
        makeViewer(trip)
        #expect(reminder.undo?().hasPrefix("You can only view") == true && fixture.milk.dueDate != nil)
        #expect(rename.undo?().hasPrefix("You can only view") == true && trip.name == "Portugal")
    }

    @Test func anAssignmentIsNotUndoneByAViewer() throws {
        let fixture = try Fixture()
        let list = fixture.list
        list.isSharedRemotely = true
        list.sharedAccountScope = "uitest-votes"
        list.shareRole = "editor"
        let member = "22222222-2222-2222-2222-222222222222"
        SharedListSyncEngine.shared.seedMembershipForUITests(
            MembersState(listId: list.id.uuidString.lowercased(), ownerId: member, isTrip: false, myRole: "editor",
                         members: [.init(userId: member, role: "owner", displayName: "Sam")]), of: list.id)
        let made = try change(fixture.actions.apply(proposal("assignment.propose", ["assignee": bound("person", UUID(uuidString: member)!).json],
                                                             target: bound("item", fixture.milk.id))))
        list.shareRole = "viewer"
        #expect(made.undo?().hasPrefix("You can only view") == true && fixture.milk.assignedTo == "Sam")
    }

    @Test func aProjectIsMadeAndOnlyAnUntouchedOneIsRemoved() throws {
        let fixture = try Fixture()
        let create = proposal("project.create", ["title": .string("Kitchen")])
        let first = try change(fixture.actions.apply(create))
        #expect(try created(first, fixture).isProject)
        #expect(first.undo?() == "Undone." && !fixture.actions.lists.contains { $0.id == first.listID })

        let second = try change(fixture.actions.apply(create))
        let project = try created(second, fixture)
        _ = fixture.actions.add([.init(name: "Paint")], to: project, typed: false)
        #expect(second.undo?() != "Undone." && fixture.actions.lists.contains { $0.id == second.listID })
    }

    @Test func aChangeToASharedRecordSaysOthersWillSeeIt() {
        let shared = AskBound(type: "list", id: "l", revision: "1", shared: true)
        for card in [proposal("item.add", ["items": .array([.string("Eggs")])], target: shared),
                     proposal("item.add", ["items": .array([.string("Eggs")])], risk: "shared")] {
            #expect(AskProposalText.make(card) { _ in nil }.sharedNotice != nil)
        }
        #expect(AskProposalText.make(proposal("item.add", [:])) { _ in nil }.sharedNotice == nil)
    }

    /// Security review 2, F4: two lists can hold "Milk".
    @Test func aCardAboutOneItemNamesItsList() {
        let target = AskBound(type: "item", id: "i", revision: "1", shared: false)
        for action in ["item.mark", "reminder.propose", "assignment.propose"] {
            let card = AskProposal(raw: .object(["action": .string(action), "target": target.json, "params": .object([:])]))
            let words = AskProposalText.make(card) { _ in .init(name: "Milk", list: "Flat shop") }
            #expect(words.lines.first == "On Flat shop", "\(action)")
        }
    }

    @Test func daysAndTimesAreShownAsThePersonWritesThemAndSentAsTheWireDoes() {
        let locale = Locale(identifier: "en_GB")
        let card = AskProposalText.make(proposal("reminder.propose", ["day": .string("2026-12-24"), "time": .string("18:00")]),
                                        locale: locale) { _ in nil }
        #expect(card.lines == ["On 24 Dec 2026 at 18:00"])
        #expect(AskDays.date(day: "2026-12-24").map(AskDays.wireDay) == "2026-12-24")
        #expect(AskDays.date(time: "07:05").map(AskDays.wireTime) == "07:05")
    }

    @Test func deletingAnAccountForgetsItsAppliedApprovalsOnly() {
        let name = "AskUndoSafetyTests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: name)!
        AskAppliedLedger(defaults: defaults, scope: "a").record("k")
        AskAppliedLedger(defaults: defaults, scope: "b").record("k")
        AccountDataMigration.removeDeletedAccountConsent(scope: "a", defaults: defaults)
        #expect(defaults.object(forKey: "clearlist.ask.applied.a") == nil)
        #expect(AskAppliedLedger(defaults: defaults, scope: "b").contains("k"))
        defaults.removePersistentDomain(forName: name)
    }
}

// MARK: - Private lists (A13)

@MainActor
@Suite struct AskPrivateListTests {
    @Test func askHoldsBackWhatTheAccountKeepsPrivateWithTheSwitchOff() async throws {
        let fixture = try Fixture()
        let stub = StubAsk()
        let reader = ListAboutReader(
            client: AskClient(transport: stub), places: { InboxPlaces(lists: [fixture.list], scope: "ada", canAdd: { _ in true }) },
            store: { FilingMemoryStore(defaults: fixture.defaults, scope: "ada") })
        var actions = fixture.actions
        actions.listAbout = reader
        let id = fixture.list.id.uuidString.lowercased()
        func outcome() -> AskContext.Outcome { AskContext.pick(actions.contextInput("What is on my groceries list?")) }
        // The locks can't be read: found by its name, it is asked about first.
        await reader.readLocks(with: AskClient(transport: stub))
        #expect(outcome() == .which(.unsure, options: [id]))
        stub.on("lists_status", ["available": true, "consent": false, "consent_version": 2, "private": [["id": id, "state": "private"]]])
        await reader.readLocks(with: AskClient(transport: stub))
        #expect(outcome() == .which(.privateList, options: [id]))
    }

    @Test func homeReadsTheLocksBeforeAskCanBeOpened() async {
        let stub = StubAsk()
        stub.on("status", ["available": true, "consent": true, "consent_version": 1])
        let home = AskHome()
        home.makeClient = { AskClient(transport: stub) }
        var readWhileClosed: [Bool] = []
        home.readLocks = { _ in readWhileClosed.append(!home.available) }
        await home.refresh()
        #expect(readWhileClosed == [true] && home.available)
    }
}

// MARK: - Home, when the account changes

@MainActor
@Suite(.serialized) struct AskHomeTests {
    private func ready(_ stub: StubAsk) async -> AskHome {
        stub.on("status", ["available": true, "consent": true, "consent_version": 1])
        let home = AskHome()
        home.makeClient = { AskClient(transport: stub) }
        home.accountChanged(to: "a")
        await home.refresh()
        return home
    }

    @Test func theStatusAndCardGoWhenTheAccountChanges() async throws {
        let fixture = try Fixture()
        let home = await ready(StubAsk())
        #expect(home.submit("add eggs", to: fixture.list, actions: fixture.actions))
        #expect(home.ask("What is on my groceries?", actions: fixture.actions))
        home.card = AskCommandCard(title: "Added")
        home.accountChanged(to: "a")
        #expect(home.available && home.card != nil && home.session != nil)
        home.accountChanged(to: "b")
        #expect(home.status == nil && !home.available && home.card == nil && home.session == nil)
    }

    @Test func theWordsStayWhenAskCannotOpen() async throws {
        let fixture = try Fixture()
        let home = await ready(StubAsk())
        home.makeClient = { nil }
        #expect(!home.ask("What is on my groceries?", actions: fixture.actions))
        #expect(!home.submit("what should I cook tonight?", to: fixture.list, actions: fixture.actions))
        #expect(home.session == nil && fixture.names == ["Milk"])
    }
}
