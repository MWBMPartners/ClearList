//
//  TripAISheetTests.swift
//  ClearlistTests
//
//  The Suggest Itinerary sheet and the trip-admin rows (AI trips I3): the steps and what they send (over a stubbed
//  transport, no network), the scope rules, the question form's bounds, the wait for unsent changes, another admin's
//  run, regenerating, the admin actions by role, the activity entries and when the sparkle shows. Android ports these
//  under the same names (`TripAiSheetViewModelTest`, `TripAdminRowsTest`).
//

import Foundation
import Testing
@testable import Clearlist

// MARK: - Fixtures

private let base = Date(timeIntervalSince1970: 1_800_000_000)
private let tripID = UUID(uuidString: "00000000-0000-4000-a000-000000000001")!
private let londonID = UUID(uuidString: "00000000-0000-4000-a000-000000000002")!
private let parisID = UUID(uuidString: "00000000-0000-4000-a000-000000000003")!
private let meID = UUID(uuidString: "00000000-0000-4000-8000-0000000000aa")!
private let samID = UUID(uuidString: "00000000-0000-4000-8000-0000000000bb")!
private let joID = UUID(uuidString: "00000000-0000-4000-8000-0000000000cc")!
private let runID = UUID(uuidString: "00000000-0000-4000-d000-000000000001")!

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
private func json(_ object: Any) -> Data { try! JSONSerialization.data(withJSONObject: object) }

private func node(_ id: UUID, parent: UUID?, _ name: String, from start: String? = nil, to end: String? = nil) -> TripAISnapshot.Node {
    TripAISnapshot.Node(id: id, parentId: parent, name: name, zone: start == nil ? nil : "Europe/London",
                        startDate: start, endDate: end ?? start, place: nil)
}

/// The trip with two stops: London 1–3 March and Paris 4–5 March 2027.
private let twoStops: [TripAISnapshot.Node] = [
    node(tripID, parent: nil, "Spring"),
    node(londonID, parent: tripID, "London", from: "2027-03-01", to: "2027-03-03"),
    node(parisID, parent: tripID, "Paris", from: "2027-03-04", to: "2027-03-05"),
]

private func planner(_ nodes: [TripAISnapshot.Node]) -> TripAIScopePlanner {
    TripAIScopePlanner(trip: tripID, snapshot: TripAISnapshot.Snapshot(nodes: nodes, plans: []))
}

private func run(_ status: String, mine: Bool = true, stage: String? = nil, by: UUID = meID, error: String? = nil,
                 consentUntil: Date? = nil, scope: TripAIScope? = nil) -> TripAIRun {
    TripAIRun(id: runID, status: status, stage: stage, mine: mine, requestedBy: by, scope: scope, error: error,
              consentExpiresAt: mine ? consentUntil : nil, createdAt: base, updatedAt: base)
}

private func draft(_ name: String, stop: UUID = londonID, day: String? = "2027-03-01", status: String = "suggested",
                   at seconds: Double = 0) -> TripAISuggestion {
    TripAISuggestion(id: UUID(), listId: stop, name: name, dayDate: day, status: status, createdAt: base.addingTimeInterval(seconds))
}

private func aiState(mode: TripAIMode = .local, always: Bool = false, run: TripAIRun? = nil, drafts: [TripAISuggestion] = [],
                     at seconds: Double = 0, available: Bool = true, canManage: Bool = true, owner: UUID = meID,
                     admins: [UUID] = []) -> TripAIState {
    TripAIState(tripId: tripID, mode: mode, available: available, isOwner: owner == meID, canManage: canManage, ownerId: owner,
                adminIds: admins, memberCount: 4, consent: TripAIConsent(always: always, grantedAt: always ? base : nil), run: run,
                suggestions: drafts, serverTime: base.addingTimeInterval(seconds))
}

private func encoded(_ state: TripAIState, questions: [String: Any]? = nil) -> [String: Any] {
    var object = (try? JSONSerialization.jsonObject(with: JSONEncoder().encode(state))) as? [String: Any] ?? [:]
    if let questions { object["questions"] = questions }
    return object
}

private let questionsReply: [String: Any] = ["interests": ["culture", "food", "history"], "avoid": ["crowds"]]

// MARK: - A stubbed transport

@MainActor
private final class Server {
    struct Request {
        let path: String
        let body: [String: Any]
        var op: String? { body["op"] as? String }
    }

    var log: [Request] = []
    var answers: [String: (status: Int, body: Any)] = [:]
    var states: [[String: Any]] = []

    func edge(_ op: String) -> [Request] { log.filter { $0.path == TripAIWire.edgePath && $0.op == op } }
    var edgeOps: [String] { log.filter { $0.path == TripAIWire.edgePath }.compactMap(\.op) }

    func handle(_ request: URLRequest) async throws -> (Data, URLResponse) {
        let path = request.url!.path
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any] ?? [:]
        log.append(Request(path: path, body: body))
        var answer: (status: Int, body: Any)
        if path == TripAIWire.statePath, body["p_trip"] as? String == TripAIWire.zeroID {
            answer = (200, encoded(aiState()))
        } else if path == TripAIWire.edgePath, let op = body["op"] as? String, let scripted = answers["edge:\(op)"] {
            answer = scripted
        } else if path == TripAIWire.statePath, !states.isEmpty {
            answer = (200, states.count > 1 ? states.removeFirst() : states[0])
        } else if let scripted = answers[path] {
            answer = scripted
        } else {
            answer = (404, ["code": "PGRST202", "message": "Not found"])
        }
        let response = HTTPURLResponse(url: request.url!, statusCode: answer.status, httpVersion: nil, headerFields: nil)!
        return (json(answer.body), response)
    }
}

@MainActor
private final class Device {
    let server = Server()
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent("trip-ai-sheet-\(UUID().uuidString)")
    let suite = "trip-ai-sheet-\(UUID().uuidString)"
    var store: TripAIStore!

    init(state: TripAIState) {
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh",
                                      expiresAt: Date().addingTimeInterval(3600), userId: lower(meID))
        let server = server
        let manager = SupabaseManager(transport: { try await server.handle($0) }, session: session)
        store = TripAIStore(supabase: manager, cacheDirectory: directory, defaults: UserDefaults(suiteName: suite)!,
                            now: { base }, sleep: { _ in false })
        server.states = [encoded(state)]
    }

    /// The model over this device's store, after the trip's state was read.
    func model(nodes: [TripAISnapshot.Node] = twoStops, unsent: @escaping @MainActor () -> Bool = { false },
               names: [UUID: String] = [:], openedAt stop: UUID? = nil) async -> TripAISheetModel {
        await store.open(trip: tripID)
        return TripAISheetModel(trip: tripID, openedAtStop: stop, store: store,
                                snapshot: { TripAISnapshot.Snapshot(nodes: nodes, plans: []) }, hasUnsent: unsent,
                                memberName: { names[$0] }, now: { base })
    }

    func finish() {
        try? FileManager.default.removeItem(at: directory)
        UserDefaults(suiteName: suite)?.removePersistentDomain(forName: suite)
    }

    /// Scripts the consent and questions answers of a normal start.
    func scriptStart(mode: TripAIMode = .local, drafts: [TripAISuggestion] = []) {
        let questionnaire = run("questions", consentUntil: base.addingTimeInterval(1800))
        server.answers["edge:consent"] = (200, encoded(aiState(mode: mode, run: questionnaire, drafts: drafts, at: 1)))
        server.answers["edge:questions"] = (200, encoded(aiState(mode: mode, run: questionnaire, drafts: drafts, at: 2), questions: questionsReply))
        server.answers["edge:generate"] = (202, encoded(aiState(mode: mode, run: run("generating", stage: "model"), drafts: drafts, at: 3)))
        server.answers["edge:cancel"] = (200, encoded(aiState(mode: mode, run: run("cancelled"), drafts: drafts, at: 4)))
    }
}

private final class Flag { var on = true }

private func ids(_ draft: [TripAISuggestion]) -> [UUID] { draft.map(\.id) }

// MARK: - Tests

@MainActor
struct TripAISheetTests {
    @Test func consentComesBeforeQuestions() async throws {
        let device = Device(state: aiState())
        defer { device.finish() }
        device.scriptStart()
        let model = await device.model()
        #expect(model.step == .scope && model.needsConsent)

        // The scope's Next only reaches the consent: nothing is sent yet, so no trip data has left.
        await model.next()
        #expect(model.step == .consent)
        #expect(device.server.edgeOps.isEmpty)

        // A consent is recorded first (with no trip data), then the questions go with the local trip.
        await model.allow(.once)
        #expect(device.server.edgeOps == ["consent", "questions"])
        #expect(device.server.edge("consent")[0].body["mode"] as? String == "once")
        #expect(device.server.edge("consent")[0].body["localSnapshot"] == nil)
        #expect(device.server.edge("questions")[0].body["localSnapshot"] != nil)
        #expect(model.step == .questions && model.consentGiven && model.questions?.interests == ["culture", "food", "history"])
        // Generating cannot be asked from the scope or the consent.
        let early = await device.model()
        await early.generate()
        #expect(early.step == .scope && device.server.edge("generate").isEmpty)
    }

    @Test func allowOnceAsksAgainForTheNextRun() async throws {
        let now = base
        // No run, a finished run and an expired questionnaire: each needs a consent again.
        #expect(TripAISheetStep.needsConsentStep(state: nil, now: now))
        #expect(TripAISheetStep.needsConsentStep(state: aiState(run: run("ready")), now: now))
        #expect(TripAISheetStep.needsConsentStep(state: aiState(run: run("questions", consentUntil: base.addingTimeInterval(-1))), now: now))
        // Someone else's questionnaire is no consent of this person's.
        #expect(TripAISheetStep.needsConsentStep(state: aiState(run: run("questions", mine: false, by: samID)), now: now))
        // Only a questionnaire of their own with its consent in force skips it.
        #expect(!TripAISheetStep.needsConsentStep(state: aiState(run: run("questions", consentUntil: base.addingTimeInterval(60))), now: now))

        // After a run that was allowed once and finished, the next sheet shows the consent again.
        let device = Device(state: aiState(run: run("ready")))
        defer { device.finish() }
        let model = await device.model()
        await model.next()
        #expect(model.step == .consent && device.server.edgeOps.isEmpty)
    }

    @Test func alwaysAllowSkipsConsentUntilRevoked() async throws {
        let device = Device(state: aiState(always: true))
        defer { device.finish() }
        device.scriptStart()
        device.server.answers[TripAIWire.revokePath] = (200, ["revoked": true])
        let model = await device.model()
        #expect(!model.needsConsent)
        // Next goes straight to the questions: the consent is recorded quietly, as "always".
        await model.next()
        #expect(model.step == .questions)
        #expect(device.server.edgeOps == ["consent", "questions"])
        #expect(device.server.edge("consent")[0].body["mode"] as? String == "always")

        // Revoking brings the consent step back.
        device.server.states = [encoded(aiState(always: true, at: 5)), encoded(aiState(always: false, at: 6))]
        let again = await device.model()
        _ = await device.store.perform(.revokeConsent, trip: tripID)
        #expect(device.server.requests(TripAIWire.revokePath).count == 1)
        #expect(again.needsConsent)
        await again.next()
        #expect(again.step == .consent)
    }

    @Test func scopeBodiesForTripStopDayAndSelectedDays() throws {
        let plan = planner(twoStops)
        func scope(_ kind: TripAIScopeKind, stop: UUID? = nil, day: String? = nil, selected: Set<String> = []) throws -> TripAIScope {
            try plan.resolve(kind, stop: stop, day: day, selected: selected).get()
        }
        let whole = try scope(.wholeTrip)
        #expect(Set(whole.listIds) == [londonID, parisID] && whole.days == ["2027-03-01", "2027-03-02", "2027-03-03", "2027-03-04", "2027-03-05"])
        let stop = try scope(.thisStop, stop: parisID)
        #expect(stop.listIds == [parisID] && stop.days == ["2027-03-04", "2027-03-05"])
        let single = try scope(.thisDay, day: "2027-03-02")
        #expect(single.listIds == [londonID] && single.days == ["2027-03-02"])
        let picked = try scope(.selectedDays, selected: ["2027-03-05", "2027-03-03"])
        #expect(Set(picked.listIds) == [londonID, parisID] && picked.days == ["2027-03-03", "2027-03-05"])
        // The wire form is lowercase ids and each day once.
        #expect((picked.body["days"] as? [String]) == ["2027-03-03", "2027-03-05"])

        // A stop with sub-stops plans through them; "This Stop" only offers on a stop.
        let soho = UUID(), kensington = UUID()
        let nested = planner([twoStops[0], twoStops[1], twoStops[2],
                              node(soho, parent: londonID, "Soho", from: "2027-03-01", to: "2027-03-01"),
                              node(kensington, parent: londonID, "Kensington", from: "2027-03-02", to: "2027-03-03")])
        let london = try nested.resolve(.thisStop, stop: londonID, day: nil, selected: []).get()
        #expect(Set(london.listIds) == [soho, kensington])
        #expect(!plan.kinds(openedAtStop: nil).contains(.thisStop) && plan.kinds(openedAtStop: londonID).contains(.thisStop))
    }

    @Test func moreThanSevenDaysCantBeChosen() throws {
        let long = planner([node(tripID, parent: nil, "Long"), node(londonID, parent: tripID, "London", from: "2027-03-01", to: "2027-03-08")])
        #expect(long.tripDays.count == 8 && !long.wholeTripFits)
        #expect(long.resolve(.wholeTrip, stop: nil, day: nil, selected: []) == .failure(.tooManyDays(8)))
        #expect(long.resolve(.thisStop, stop: londonID, day: nil, selected: []) == .failure(.tooManyDays(8)))
        var chosen: Set<String> = []
        for day in long.tripDays where long.canSelect(day, in: chosen) { chosen.insert(day) }
        #expect(chosen.count == 7 && !long.canSelect(long.tripDays[7], in: chosen) && long.canSelect(long.tripDays[0], in: chosen))
        #expect(long.resolve(.selectedDays, stop: nil, day: nil, selected: chosen).isSuccess)
        #expect(long.resolve(.selectedDays, stop: nil, day: nil, selected: Set(long.tripDays)) == .failure(.tooManyDays(8)))
        #expect(long.resolve(.selectedDays, stop: nil, day: nil, selected: []) == .failure(.nothingChosen))
        // The model opens on Selected Days when the whole trip is too long, and never holds an eighth day.
        let device = Device(state: aiState())
        defer { device.finish() }
        let model = TripAISheetModel(trip: tripID, store: device.store,
                                     snapshot: { TripAISnapshot.Snapshot(nodes: [node(tripID, parent: nil, "Long"), node(londonID, parent: tripID, "London", from: "2027-03-01", to: "2027-03-08")], plans: []) })
        #expect(model.kind == .selectedDays)
        for day in model.planner.tripDays { model.toggle(day: day) }
        #expect(model.selectedDays.count == 7 && model.scope != nil)
    }

    @Test func preferenceControlsStayInsideTheServersBounds() {
        var answers = TripAIPreferenceDraft()
        #expect(!answers.canGenerate, "an interest is needed")
        answers.toggleInterest("food")
        #expect(answers.canGenerate)
        for start in -3...30 {
            answers.setStartHour(start)
            #expect((6...20).contains(answers.startHour))
            #expect(answers.endHours.contains(answers.endHour) && answers.endHour <= 23 && answers.endHour >= answers.startHour + 2)
            for end in [-5, 0, 12, 22, 23, 40] {
                answers.setEndHour(end)
                #expect(answers.endHours.contains(answers.endHour) && answers.preferences.isValid)
            }
        }
        answers.setStartHour(20)
        #expect(answers.endHour >= 22 && answers.preferences.isValid)
        for minutes in [-30, 0, 7, 14, 15, 100, 239, 240, 500] {
            answers.setMaxWalk(minutes)
            #expect(answers.maxWalkMinutes % 15 == 0 && (0...240).contains(answers.maxWalkMinutes) && answers.preferences.isValid)
        }
        answers.setMaxWalk(100)
        #expect(answers.maxWalkMinutes == 90)
        #expect(TripAIPreferenceDraft.walkSteps.count == 17 && TripAIPreferenceDraft.walkSteps.last == 240)
        // At least one way to get around, at most five things to avoid, only what the taxonomy names.
        answers.toggleTransport("walk")
        #expect(answers.transport == ["walk"])
        for id in TripAITaxonomy.avoids + ["made_up"] { answers.toggleAvoid(id) }
        #expect(answers.avoid.count == 5 && answers.preferences.isValid)
        answers.toggleInterest("made_up")
        #expect(answers.interests == ["food"])
        for id in TripAITaxonomy.interests { answers.toggleInterest(id) }
        #expect(answers.preferences.interests.count >= 1 && answers.preferences.isValid)
        // Every answer the server's questions no longer offer is dropped.
        answers.restrict(to: TripAIQuestions(interests: ["food"], avoid: []))
        #expect(answers.interests.isSubset(of: ["food"]) && answers.avoid.isEmpty)
        // The body carries the nine keys.
        #expect(Set(answers.preferences.body.keys) == ["interests", "transport", "pace", "budget", "startHour", "endHour", "maxWalkMinutes", "avoid", "needs"])
    }

    @Test func generationWaitsForUnsentTripChanges() async throws {
        let device = Device(state: aiState(mode: .shared))
        defer { device.finish() }
        device.scriptStart(mode: .shared)
        let unsent = Flag()
        let model = await device.model(unsent: { unsent.on })
        #expect(model.waitingToSync && !model.canContinue)
        await model.next()
        #expect(model.step == .scope && device.server.edgeOps.isEmpty)
        #expect(TripAIText.waitingToSync == "Waiting for your changes to sync")
        // Once the changes are sent, the same sheet goes on.
        unsent.on = false
        model.refreshSync()
        #expect(!model.waitingToSync && model.canContinue)
        await model.next()
        #expect(model.step == .consent)
    }

    @Test func anotherAdminsRunShowsProgressNotGenerate() async throws {
        let other = run("generating", mine: false, stage: "places", by: samID)
        let device = Device(state: aiState(mode: .shared, run: other))
        defer { device.finish() }
        device.server.answers["edge:cancel"] = (200, encoded(aiState(mode: .shared, run: run("cancelled", mine: false, by: samID), at: 2)))
        let model = await device.model(names: [samID: "Sam"])
        #expect(TripAISheetEntry.of(aiState(run: other)) == .someoneElse(runner: samID, other))
        #expect(model.step == .progress && model.runner == samID)
        #expect(model.otherRunText == "Sam is generating suggestions")
        #expect(TripAISheetStep.openQuestionnaire(aiState(run: other), now: base) == nil)
        // No way to start another: the steps that send do nothing.
        await model.next()
        await model.generate()
        #expect(model.step == .progress && device.server.edgeOps.isEmpty)
        // Any admin can stop it, and the sheet is free again.
        await model.cancelGeneration()
        #expect(device.server.edge("cancel").count == 1 && device.server.edge("cancel")[0].body["runId"] as? String == lower(runID))
        #expect(model.step == .scope && model.runner == nil)
        // Without a name the words stay kind.
        #expect(TripAIText.someoneElseIsGenerating == "Someone else is generating suggestions")
        // Their own run on another device shows as progress too, with the caller's stage.
        #expect(TripAISheetEntry.of(aiState(run: run("generating", stage: "model"))) == .mine(run("generating", stage: "model")))
    }

    @Test func regenerateListsTheDraftsItWouldReplace() async throws {
        let a = draft("A", at: 1), b = draft("B", day: nil, at: 2)
        let state = aiState(drafts: [
            draft("Elsewhere", stop: parisID, day: "2027-03-04"), a, b,
            draft("Other day", day: "2027-03-03"), draft("Accepted", status: "accepted"), draft("Discarded", status: "discarded"),
        ])
        let scope = TripAIScope(listIds: [londonID], days: ["2027-03-01", "2027-03-02"])
        let replaced = TripAIRegenerate.replaceable(in: state, scope: scope)
        #expect(replaced.map(\.name) == ["A", "B"])
        // At most 50, oldest first.
        let many = aiState(drafts: (0..<60).map { draft("D\($0)", at: Double($0)) })
        #expect(TripAIRegenerate.replaceable(in: many, scope: scope).count == 50)
        #expect(TripAIRegenerate.replaceable(in: many, scope: scope).first?.name == "D0")
        #expect(TripAIRegenerate.replaceable(in: nil, scope: scope).isEmpty)

        // Through the sheet: the toggle sends exactly those ids, and leaving it off sends none.
        let device = Device(state: state)
        defer { device.finish() }
        device.scriptStart(drafts: state.suggestions)
        let model = await device.model(openedAt: londonID)
        model.kind = .thisStop
        #expect(Set(ids(model.replacements)) == Set(ids(TripAIRegenerate.replaceable(in: state, scope: model.scope!))))
        await model.next()
        await model.allow(.once)
        #expect(model.step == .questions)
        model.answers.toggleInterest("food")
        model.replace = true
        await model.generate()
        let sent = device.server.edge("generate")[0].body["replaceIds"] as? [String] ?? []
        #expect(Set(sent) == Set(model.replacements.map { lower($0.id) }) && !sent.isEmpty)
        #expect(model.step == .progress)
    }

    @Test func adminActionsByRole() {
        let editor = UUID(), viewer = UUID(), second = UUID()
        func state(canManage: Bool, owner: UUID = meID, available: Bool = true) -> TripAIState {
            aiState(mode: .shared, available: available, canManage: canManage, owner: owner, admins: [samID, second])
        }
        func actions(_ member: UUID, role: String, me: UUID, _ state: TripAIState) -> [TripAIAdminRules.Action] {
            TripAIAdminRules.actions(member: lower(member), role: role, me: lower(me), state: state)
        }
        // The owner makes editors and viewers admins, removes admins, and is never changed.
        let owner = state(canManage: true)
        #expect(actions(meID, role: "owner", me: meID, owner) == [])
        #expect(actions(samID, role: "editor", me: meID, owner) == [.remove])
        #expect(actions(editor, role: "editor", me: meID, owner) == [.make])
        #expect(actions(viewer, role: "viewer", me: meID, owner) == [.make])
        // An admin steps down on their own row and can't touch the owner; only the owner appoints or removes admins
        // (membership succession: the admin's controls over members are `MembershipRules`').
        let admin = state(canManage: true, owner: joID)
        #expect(actions(joID, role: "owner", me: samID, admin) == [])
        #expect(actions(samID, role: "editor", me: samID, admin) == [.stepDown])
        #expect(actions(second, role: "editor", me: samID, admin) == [])
        #expect(actions(editor, role: "editor", me: samID, admin) == [])
        #expect(actions(viewer, role: "viewer", me: samID, admin) == [])
        // Editors and viewers get nothing, not even on admins.
        let plain = state(canManage: false, owner: joID)
        for me in [editor, viewer] {
            #expect(actions(samID, role: "editor", me: me, plain) == [])
            #expect(actions(editor, role: "editor", me: me, plain) == [])
            #expect(actions(me, role: "viewer", me: me, plain) == [])
        }
        // With the switch off, admins can still be removed but nobody is added; nobody is made from a revoked member.
        let off = state(canManage: true, available: false)
        #expect(actions(samID, role: "editor", me: meID, off) == [.remove] && actions(editor, role: "editor", me: meID, off) == [])
        #expect(actions(editor, role: "revoked", me: meID, owner) == [])
        // The badges.
        #expect(TripAIAdminRules.badge(for: lower(meID), state: owner) == "Owner · Admin")
        #expect(TripAIAdminRules.badge(for: lower(samID), state: owner) == "Admin")
        #expect(TripAIAdminRules.badge(for: lower(editor), state: owner) == nil)
        #expect(TripAIAdminRules.badge(for: lower(samID).uppercased(), state: owner) == "Admin")
        // Hidden when the feature is absent, or off with nobody an admin yet.
        #expect(!TripAIAdminRules.shows(isAvailable: nil, state: owner) && !TripAIAdminRules.shows(isAvailable: false, state: owner))
        #expect(!TripAIAdminRules.shows(isAvailable: true, state: aiState(available: false)))
        #expect(TripAIAdminRules.shows(isAvailable: true, state: off) && TripAIAdminRules.shows(isAvailable: true, state: owner))
        #expect(!TripAIAdminRules.shows(isAvailable: true, state: nil))
        // The privacy row is the caller's own "always".
        #expect(TripAIAdminRules.showsPrivacyRow(isAvailable: true, state: aiState(always: true)))
        #expect(!TripAIAdminRules.showsPrivacyRow(isAvailable: true, state: aiState(always: false)))
        #expect(!TripAIAdminRules.showsPrivacyRow(isAvailable: false, state: aiState(always: true)))
        #expect(TripAIText.planningPrivacy == "AI Planning Privacy" && TripAIText.revoke == "Revoke")
        #expect(TripAIAdminRules.title(.make) == "Make Trip Admin" && TripAIAdminRules.title(.remove) == "Remove Admin"
                && TripAIAdminRules.title(.stepDown) == "Step Down as Admin")
    }

    @Test func promotingAViewerSaysTheyCanEdit() {
        let viewer = TripAIAdminRules.confirmation(.make, name: "Jo", role: "viewer")
        let editor = TripAIAdminRules.confirmation(.make, name: "Jo", role: "editor")
        #expect(viewer.title == "Make Jo a Trip Admin?")
        #expect(viewer.message.contains("They'll also be able to edit plans."))
        #expect(!editor.message.contains("edit plans"))
        // Both say what an admin can do.
        #expect(viewer.message.hasPrefix(TripAIText.adminPowers) && editor.message == TripAIText.adminPowers)
        #expect(TripAIAdminRules.confirmation(.remove, name: "Jo", role: "editor").title == "Remove Jo as Trip Admin?")
        #expect(TripAIAdminRules.confirmation(.stepDown, name: "Jo", role: "editor").title == "Step Down as Admin?")
    }

    @Test func adminActivityEntriesRead() throws {
        let engine = SharedListSyncEngine.shared
        func row(_ action: String, target: String?) throws -> ListActivityRow {
            var object: [String: Any] = ["id": UUID().uuidString, "user_id": lower(samID), "user_name": "Sam", "action": action,
                                         "item_name": NSNull(), "item_emoji": NSNull(), "created_at": "2026-12-17T10:00:00Z"]
            object["target_name"] = target ?? NSNull()
            return try JSONDecoder().decode(ListActivityRow.self, from: json(object))
        }
        let added = try #require(engine.activityEntry(from: try row("admin_added", target: "Jo")))
        #expect(added.collaboratorName == "Sam" && added.description == "made Jo a trip admin")
        #expect("\(added.collaboratorName) \(added.description)" == "Sam made Jo a trip admin")
        #expect(TripAIText.madeAdmin("Sam", "Jo") == "Sam made Jo a trip admin")
        let removed = try #require(engine.activityEntry(from: try row("admin_removed", target: "Jo")))
        #expect("\(removed.collaboratorName) \(removed.description)" == "Sam removed Jo as a trip admin")
        #expect(TripAIText.removedAdmin("Sam", "Jo") == "Sam removed Jo as a trip admin")
        // No name for the member: still a sentence.
        let nameless = try #require(engine.activityEntry(from: try row("admin_added", target: nil)))
        #expect(nameless.description == "made someone a trip admin")
        // An action this build doesn't know is dropped, as before.
        #expect(engine.activityEntry(from: try row("made_up", target: nil)) == nil)
    }

    @Test func signedOutOrUnavailableHidesTheSparkle() {
        let ready = aiState()
        func shows(signedIn: Bool = true, available: Bool? = true, state: TripAIState? = ready, readOnly: Bool = false) -> Bool {
            TripAISheetRules.showsSparkle(signedIn: signedIn, isAvailable: available, state: state, readOnly: readOnly)
        }
        #expect(shows())
        #expect(!shows(signedIn: false))
        #expect(!shows(available: nil) && !shows(available: false))
        #expect(!shows(state: nil))
        #expect(!shows(state: aiState(available: false)), "the switch is off for this person")
        #expect(!shows(state: aiState(canManage: false)), "editors and viewers never see it")
        #expect(!shows(readOnly: true))
        #expect(TripAIText.generate == "Suggest Itinerary")
    }

    @Test func incompleteTripNamesTheStopsToFix() async throws {
        let undated = UUID()
        let nodes = twoStops + [node(undated, parent: tripID, "Lisbon")]
        let plan = planner(nodes)
        #expect(plan.resolve(.wholeTrip, stop: nil, day: nil, selected: []) == .failure(.incomplete([undated])))
        #expect(plan.resolve(.thisStop, stop: undated, day: nil, selected: []) == .failure(.incomplete([undated])))
        #expect(plan.name(of: undated) == "Lisbon")
        // A day or a stop that is complete is not held up by it.
        #expect(plan.resolve(.thisStop, stop: parisID, day: nil, selected: []).isSuccess)
        #expect(plan.resolve(.thisDay, stop: nil, day: "2027-03-01", selected: []).isSuccess)
        #expect(TripAIText.fixStopsTitle == "Some stops need dates or a place")

        // In the sheet: the stop is named, and Next stays off.
        let device = Device(state: aiState())
        defer { device.finish() }
        device.scriptStart()
        let model = await device.model(nodes: nodes)
        #expect(model.incompleteStops == [undated] && !model.canContinue)
        await model.next()
        #expect(model.step == .scope && device.server.edgeOps.isEmpty)

        // The server can say it too (`trip_incomplete`, after the consent went through): the sheet returns to the scope
        // with the stops named, and a second Next carries on with the same questionnaire, with no new consent.
        let complete = await device.model(nodes: twoStops)
        let questionnaire = run("questions", consentUntil: base.addingTimeInterval(1800))
        device.server.answers["edge:questions"] = (422, ["error": "x", "code": "trip_incomplete", "listIds": [lower(parisID)]])
        device.server.states = [encoded(aiState(run: questionnaire, at: 5))]
        await complete.next()
        await complete.allow(.once)
        #expect(complete.step == .scope && complete.incompleteStops == [parisID] && complete.failure != nil)
        #expect(device.server.edge("consent").count == 1)
        device.server.answers["edge:questions"] = (200, encoded(aiState(run: questionnaire, at: 6), questions: questionsReply))
        await complete.next()
        #expect(complete.step == .questions && device.server.edge("consent").count == 1 && device.server.edge("questions").count == 2)
    }
}

private extension Result {
    var isSuccess: Bool { if case .success = self { return true } else { return false } }
}

extension Server {
    func requests(_ path: String) -> [Request] { log.filter { $0.path == path } }
}
