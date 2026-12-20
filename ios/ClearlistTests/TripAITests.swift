//
//  TripAITests.swift
//  ClearlistTests
//
//  AI trip itineraries, the client layer (AI trips I1; API_CONTRACT §3.22–§3.28, §3.30): the wire (exactly the
//  13-key state and the 27-key Suggestion, whole-second UTC, lowercase ids), the bodies and the refusals' mapping,
//  the snapshot rules (the shared vectors in TripAISnapshotVectors.json, once over plain rows and once through
//  the SwiftData models), the store (probe, cache, polling, what it sends and when) over a stubbed transport (no
//  network), and a local trip's accepted drafts becoming plans. Android ports these under the same names
//  (`TripAiWireTest`, `TripAiSnapshotTest`, `TripAiStoreTest`, `TripAiLocalApplyTest`).
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

private final class TripAIVectorsBundleToken {}

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

// MARK: - Fixtures

private let tripID = UUID(uuidString: "00000000-0000-4000-a000-000000000001")!
private let stopID = UUID(uuidString: "00000000-0000-4000-a000-000000000002")!
private let meID = UUID(uuidString: "00000000-0000-4000-8000-0000000000aa")!
private let draftID = UUID(uuidString: "00000000-0000-4000-c000-000000000001")!
private let runID = UUID(uuidString: "00000000-0000-4000-d000-000000000001")!

/// The §3.22 state with a run and a suggestion, as the server prints it (every key present).
private func exampleState(mode: String = "shared", suggestions: [[String: Any]]? = nil, run: [String: Any]? = nil,
                          serverTime: String = "2026-12-16T12:00:00Z", trip: UUID = tripID) -> [String: Any] {
    [
        "tripId": lower(trip), "mode": mode, "available": true, "policyVersion": 1, "isOwner": false, "canManage": true,
        "ownerId": lower(meID), "adminIds": ["00000000-0000-4000-8000-0000000000bb"], "memberCount": 4,
        "consent": ["always": false, "grantedAt": NSNull()],
        "run": run ?? exampleRun(),
        "suggestions": suggestions ?? [exampleSuggestion()],
        "serverTime": serverTime,
    ]
}

/// What the zero uuid answers: a local trip with nothing in it.
private func emptyLocalState(trip: UUID = tripID) -> [String: Any] {
    var state = exampleState(mode: "local", suggestions: [], trip: trip)
    state["run"] = NSNull()
    return state
}

private func exampleRun(status: String = "ready", stage: Any = NSNull(), mine: Bool = true) -> [String: Any] {
    ["id": lower(runID), "status": status, "stage": stage, "mine": mine, "requestedBy": lower(meID),
     "scope": ["listIds": [lower(stopID)], "days": ["2027-03-01"]], "error": NSNull(),
     "consentExpiresAt": mine ? "2026-12-16T12:30:00Z" : NSNull(),
     "createdAt": "2026-12-16T11:59:00Z", "updatedAt": "2026-12-16T11:59:30Z"]
}

private func exampleSuggestion(id: UUID = draftID, status: String = "suggested", timed: Bool = true, pollOpen: Bool = false,
                               acceptedItem: UUID? = nil, name: String = "Musée d'Orsay") -> [String: Any] {
    [
        "id": lower(id), "revision": 1, "listId": lower(stopID), "name": name, "category": "culture",
        "dayDate": "2027-03-01", "startAt": timed ? "2027-03-01T09:00:00Z" : NSNull(),
        "endAt": timed ? "2027-03-01T11:00:00Z" : NSNull(), "zone": "Europe/Paris",
        "place": ["name": "Musée d'Orsay", "address": "1 Rue de la Légion d'Honneur, Paris", "lat": 48.86, "lng": 2.3266,
                  "tz": "Europe/Paris", "mapsId": "I1234"] as [String: Any],
        "reason": "Impressionist masterpieces", "travelMinutes": 12, "travelMode": "walk", "transport": "walk",
        "routeSource": "apple", "routeCheckedAt": "2027-02-27T10:00:00Z", "validation": "current", "status": status,
        "pollOpen": pollOpen, "pollRevisedAt": NSNull(), "interested": 2, "notInterested": 1, "myVote": "yes",
        "acceptedItemId": acceptedItem.map { lower($0) as Any } ?? NSNull(), "decidedBy": NSNull(), "decidedAt": NSNull(),
        "createdAt": "2027-02-27T10:00:00Z",
    ]
}

private func json(_ object: Any) -> Data { try! JSONSerialization.data(withJSONObject: object) }

private func decodeState(_ object: [String: Any]) throws -> TripAIState {
    try JSONDecoder().decode(TripAIState.self, from: json(object))
}

private func keys(_ data: Data) -> Set<String> {
    Set(((try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]).keys)
}

private func at(_ text: String) -> Date { TripAIStamp.parse(text)! }

/// A stub of PostgREST and the `trip-ai` function: scripted answers by path, every request logged.
@MainActor
private final class TripAIServer {
    struct Request {
        let path: String
        let body: [String: Any]
        var op: String? { body["op"] as? String }
    }

    let userID = lower(meID)
    var log: [Request] = []
    var offline = false
    /// Answers by path (and `op` for the Edge function): status and JSON.
    var answers: [String: (status: Int, body: Any)] = [:]
    var probe: (status: Int, body: Any) = (200, emptyLocalState(trip: UUID(uuidString: TripAIWire.zeroID)!))
    /// The next states the state RPC answers with (the last one repeats).
    var states: [[String: Any]] = []

    func requests(_ path: String) -> [Request] { log.filter { $0.path == path } }
    func edge(_ op: String) -> [Request] { log.filter { $0.path == TripAIWire.edgePath && $0.op == op } }
    var stateReads: Int { requests(TripAIWire.statePath).filter { ($0.body["p_trip"] as? String) != TripAIWire.zeroID }.count }

    func handle(_ request: URLRequest) async throws -> (Data, URLResponse) {
        let path = request.url!.path
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any] ?? [:]
        log.append(Request(path: path, body: body))
        if offline { throw URLError(.notConnectedToInternet) }
        var answer: (status: Int, body: Any)
        if path == TripAIWire.statePath, body["p_trip"] as? String == TripAIWire.zeroID {
            answer = probe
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
private final class TripAIDevice {
    let server = TripAIServer()
    let manager: SupabaseManager
    let directory: URL
    let defaults: UserDefaults
    let suite: String
    let gate = TripAIPollGate()
    var store: TripAIStore!

    init() {
        let userID = lower(meID)
        let session = SupabaseSession(accessToken: "token", refreshToken: "refresh",
                                      expiresAt: Date().addingTimeInterval(3600), userId: userID)
        let server = server
        manager = SupabaseManager(transport: { try await server.handle($0) }, session: session)
        directory = FileManager.default.temporaryDirectory.appendingPathComponent("trip-ai-\(UUID().uuidString)")
        suite = "trip-ai-tests-\(UUID().uuidString)"
        defaults = UserDefaults(suiteName: suite)!
        store = makeStore()
    }

    func makeStore() -> TripAIStore {
        let gate = gate
        return TripAIStore(supabase: manager, cacheDirectory: directory, defaults: defaults,
                           now: { Date(timeIntervalSince1970: 1_800_000_000) }, sleep: { await gate.sleep($0) })
    }

    func finish() {
        try? FileManager.default.removeItem(at: directory)
        defaults.removePersistentDomain(forName: suite)
    }
}

/// A polling clock the test ticks by hand: `sleep` waits until `tick()` (or a cancel).
@MainActor
private final class TripAIPollGate {
    private var waiters: [CheckedContinuation<Bool, Never>] = []
    var durations: [Duration] = []

    func sleep(_ duration: Duration) async -> Bool {
        durations.append(duration)
        return await withTaskCancellationHandler {
            await withCheckedContinuation { waiters.append($0) }
        } onCancel: {
            Task { @MainActor in self.release(false) }
        }
    }

    var isWaiting: Bool { !waiters.isEmpty }

    func tick() { release(true) }

    private func release(_ answer: Bool) {
        let all = waiters
        waiters = []
        for waiter in all { waiter.resume(returning: answer) }
    }
}

@MainActor
private func waitUntil(_ what: String = "condition", _ condition: () -> Bool) async {
    for _ in 0..<2_000 {
        if condition() { return }
        try? await Task.sleep(for: .milliseconds(5))
    }
    Issue.record("never happened: \(what)")
}

// MARK: - The shared snapshot vectors

private enum SnapshotVectors {
    static let root: [String: Any] = {
        let url = Bundle(for: TripAIVectorsBundleToken.self).url(forResource: "TripAISnapshotVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("TripAISnapshotVectors.json")
        do {
            return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
        } catch {
            fatalError("TripAISnapshotVectors.json: \(error)")
        }
    }()

    static var cases: [[String: Any]] { root["cases"] as! [[String: Any]] }

    static func place(_ value: Any?) -> Place? {
        guard let p = value as? [String: Any] else { return nil }
        return Place(name: p["name"] as! String, address: p["address"] as? String, latitude: p["lat"] as! Double,
                     longitude: p["lng"] as! Double, appleMapsID: p["mapsId"] as? String, timeZoneID: p["tz"] as? String)
    }

    static func nodeRows(_ c: [String: Any]) -> [TripAISnapshot.NodeRow] {
        (c["lists"] as! [[String: Any]]).map { l in
            TripAISnapshot.NodeRow(id: UUID(uuidString: l["id"] as! String)!, parentId: (l["parentId"] as? String).flatMap(UUID.init(uuidString:)),
                                   name: l["name"] as! String, eventAt: (l["eventAt"] as? String).flatMap(SupabaseTimestamp.parse),
                                   eventEndAt: (l["eventEndAt"] as? String).flatMap(SupabaseTimestamp.parse), place: place(l["place"]),
                                   deleted: l["deleted"] as! Bool)
        }
    }

    static func planRows(_ c: [String: Any]) -> [TripAISnapshot.PlanRow] {
        (c["plans"] as! [[String: Any]]).map { p in
            TripAISnapshot.PlanRow(id: UUID(uuidString: p["id"] as! String)!, listId: UUID(uuidString: p["listId"] as! String)!,
                                   name: p["name"] as! String, dayDate: p["dayDate"] as? String,
                                   startAt: (p["startAt"] as? String).flatMap(SupabaseTimestamp.parse),
                                   endAt: (p["endAt"] as? String).flatMap(SupabaseTimestamp.parse),
                                   durationMinutes: p["durationMinutes"] as? Int, place: place(p["place"]),
                                   travelMode: p["travelMode"] as? String, hasBooking: p["bookingRef"] is String,
                                   checked: p["checked"] as! Bool, crossedOut: p["crossedOut"] as! Bool, deleted: p["deleted"] as! Bool)
        }
    }

    /// The case's live rows as SwiftData models (a deleted row isn't on the device at all).
    static func models(_ c: [String: Any], in context: ModelContext) -> (root: ClearList, lists: [ClearList]) {
        var lists: [ClearList] = []
        var byID: [UUID: ClearList] = [:]
        let trip = UUID(uuidString: c["trip"] as! String)!
        for row in nodeRows(c) where !row.deleted {
            let list = ClearList(id: row.id, name: row.name)
            list.layout = TripLayout.itinerary
            list.eventDate = row.eventAt
            list.eventEndDate = row.eventEndAt
            list.place = row.place
            list.parentListID = row.parentId
            list.rootListID = row.parentId == nil ? nil : trip
            context.insert(list)
            lists.append(list)
            byID[row.id] = list
        }
        for row in planRows(c) where !row.deleted {
            guard let list = byID[row.listId] else { continue }
            let item = ListItem(id: row.id, name: row.name)
            item.dayDate = row.dayDate
            item.startAt = row.startAt
            item.endAt = row.endAt
            item.durationMinutes = row.durationMinutes
            item.place = row.place
            item.travelModeToNext = row.travelMode
            item.bookingRef = row.hasBooking ? "REF123" : nil
            item.isChecked = row.checked
            item.crossedOutAt = row.crossedOut ? Date() : nil
            context.insert(item)
            list.items.append(item)
        }
        return (byID[trip] ?? lists[0], lists)
    }
}

private func container() throws -> ModelContext {
    let config = ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none)
    return ModelContext(try ModelContainer(for: ClearList.self, ListItem.self, configurations: config))
}

/// JSON compared as parsed values, never as text.
private func sameJSON(_ a: Any, _ b: Any) -> Bool {
    let first = try! JSONSerialization.jsonObject(with: JSONSerialization.data(withJSONObject: a, options: [.fragmentsAllowed]), options: [.fragmentsAllowed])
    let second = try! JSONSerialization.jsonObject(with: JSONSerialization.data(withJSONObject: b, options: [.fragmentsAllowed]), options: [.fragmentsAllowed])
    return (first as AnyObject).isEqual(second)
}

// MARK: - Suite

@MainActor
struct TripAITests {
    // MARK: The wire

    @Test func stateDecodesTheContractExample() throws {
        let state = try decodeState(exampleState())
        #expect(state.tripId == tripID && state.mode == .shared && state.available && state.policyVersion == 1)
        #expect(!state.isOwner && state.canManage && state.ownerId == meID && state.memberCount == 4)
        #expect(state.adminIds == [UUID(uuidString: "00000000-0000-4000-8000-0000000000bb")!])
        #expect(!state.consent.always && state.consent.grantedAt == nil)
        let run = try #require(state.run)
        #expect(run.id == runID && run.statusValue == .ready && run.stage == nil && run.mine && run.requestedBy == meID)
        #expect(run.scope == TripAIScope(listIds: [stopID], days: ["2027-03-01"]))
        #expect(run.consentExpiresAt == at("2026-12-16T12:30:00Z") && run.error == nil)
        let draft = try #require(state.suggestions.first)
        #expect(draft.id == draftID && draft.revision == 1 && draft.listId == stopID && draft.name == "Musée d'Orsay")
        #expect(draft.category == "culture" && draft.dayDate == "2027-03-01" && draft.zone == "Europe/Paris")
        #expect(draft.startAt == at("2027-03-01T09:00:00Z") && draft.endAt == at("2027-03-01T11:00:00Z"))
        #expect(draft.place?.mapsId == "I1234" && draft.place?.lat == 48.86 && draft.place?.tz == "Europe/Paris")
        #expect(draft.travelMinutes == 12 && draft.travelMode == "walk" && draft.transport == "walk" && draft.routeSource == "apple")
        #expect(draft.validationValue == .current && draft.statusValue == .suggested && !draft.pollOpen)
        #expect(draft.interested == 2 && draft.notInterested == 1 && draft.myVoteValue == .yes && draft.acceptedItemId == nil)
        #expect(state.notVoted(draft) == 1)
        #expect(state.serverTime == at("2026-12-16T12:00:00Z"))
    }

    @Test func decodingTheExactKeySets() throws {
        let example = exampleState()
        #expect(Set(example.keys) == Set(TripAIState.keys) && TripAIState.keys.count == 13)
        let draft = exampleSuggestion()
        #expect(Set(draft.keys) == Set(TripAISuggestion.keys) && TripAISuggestion.keys.count == 27)
        // What's decoded prints back with exactly those keys (nothing dropped, nothing invented), lowercase and whole-second.
        let state = try decodeState(example)
        let printed = try JSONEncoder().encode(state)
        #expect(keys(printed) == Set(TripAIState.keys))
        let printedDraft = try JSONEncoder().encode(state.suggestions[0])
        #expect(keys(printedDraft) == Set(TripAISuggestion.keys))
        #expect(sameJSON(try JSONSerialization.jsonObject(with: printed), example))
        // A missing key refuses the object.
        var missing = draft
        missing["revision"] = nil
        #expect(throws: (any Error).self) { try JSONDecoder().decode(TripAISuggestion.self, from: json(missing)) }
        var short = example
        short["memberCount"] = nil
        #expect(throws: (any Error).self) { try decodeState(short) }
    }

    @Test func timesAreWholeSecondUTCAndParseWithFractionsToo() throws {
        #expect(TripAIStamp.string(Date(timeIntervalSince1970: 1_800_000_000.999)) == "2027-01-15T08:00:00Z")
        #expect(TripAIStamp.parse("2027-03-01T09:00:00.750Z") == at("2027-03-01T09:00:00Z"))
        #expect(TripAIStamp.parse("2027-03-01T09:00:00.999999+00:00") == at("2027-03-01T09:00:00Z"))
        #expect(TripAIStamp.parse("2027-03-01T10:00:00+01:00") == at("2027-03-01T09:00:00Z"))
        #expect(TripAIStamp.parse("infinity") == nil && TripAIStamp.parse("soon") == nil)
        var draft = exampleSuggestion()
        draft["startAt"] = "2027-03-01T09:00:00.750Z"
        draft["createdAt"] = "2027-02-27T10:00:00.5Z"
        let decoded = try JSONDecoder().decode(TripAISuggestion.self, from: json(draft))
        #expect(decoded.startAt == at("2027-03-01T09:00:00Z"))
        let printed = try JSONSerialization.jsonObject(with: JSONEncoder().encode(decoded)) as! [String: Any]
        #expect(printed["startAt"] as? String == "2027-03-01T09:00:00Z" && printed["createdAt"] as? String == "2027-02-27T10:00:00Z")
        // Ids print in lowercase whatever case they came in.
        var shouting = exampleState()
        shouting["tripId"] = lower(tripID).uppercased()
        let reprinted = try JSONSerialization.jsonObject(with: JSONEncoder().encode(decodeState(shouting))) as! [String: Any]
        #expect(reprinted["tripId"] as? String == lower(tripID))
    }

    @Test func unknownKeysAndStatusesAreIgnored() throws {
        var extra = exampleSuggestion()
        extra["somethingNew"] = ["a": 1]
        var future = exampleSuggestion(id: UUID(), status: "archived")
        future["alsoNew"] = true
        var broken = exampleSuggestion(id: UUID())
        broken["createdAt"] = "not a time"
        var superseded = exampleSuggestion(id: UUID(), status: "superseded")
        superseded["extra"] = 1
        var state = exampleState(suggestions: [extra, future, broken, superseded])
        state["newTopLevel"] = "x"
        var run = exampleRun(status: "paused")
        run["newRunKey"] = 1
        state["run"] = run
        let decoded = try decodeState(state)
        // The unreadable draft is dropped; the unknown and superseded statuses are held but hidden.
        #expect(decoded.suggestions.count == 3)
        #expect(decoded.shownSuggestions.map(\.id) == [draftID])
        #expect(decoded.run?.status == "paused" && decoded.run?.statusValue == nil)
        // A run of someone else's carries no expiry, as a key or as null.
        var absent = exampleRun(mine: false)
        absent["consentExpiresAt"] = nil
        #expect(try decodeState(exampleState(run: absent)).run?.consentExpiresAt == nil)
        #expect(try decodeState(exampleState(run: exampleRun(mine: false))).run?.consentExpiresAt == nil)
    }

    @Test func rpcBodiesAreExact() {
        let suggestion = UUID(uuidString: "AAAAAAAA-0000-4000-8000-000000000001")!
        #expect(sameJSON(TripAIWire.stateBody(trip: tripID), ["p_trip": lower(tripID)]))
        #expect(sameJSON(TripAIWire.probeBody, ["p_trip": "00000000-0000-0000-0000-000000000000"]))
        #expect(sameJSON(TripAIWire.voteBody(suggestion: suggestion, revision: 2, value: .yes),
                         ["p_suggestion": "aaaaaaaa-0000-4000-8000-000000000001", "p_revision": 2, "p_value": "yes"]))
        #expect(sameJSON(TripAIWire.voteBody(suggestion: suggestion, revision: 2, value: nil),
                         ["p_suggestion": "aaaaaaaa-0000-4000-8000-000000000001", "p_revision": 2, "p_value": NSNull()]))
        #expect(sameJSON(TripAIWire.pollBody(suggestion: suggestion, revision: 2, open: true),
                         ["p_suggestion": "aaaaaaaa-0000-4000-8000-000000000001", "p_revision": 2, "p_open": true]))
        #expect(sameJSON(TripAIWire.discardBody(items: [TripAIItem(suggestionId: suggestion, revision: 2)]),
                         ["p_items": [["suggestionId": "aaaaaaaa-0000-4000-8000-000000000001", "revision": 2]]]))
        #expect(sameJSON(TripAIWire.restoreBody(suggestion: suggestion, revision: 3),
                         ["p_suggestion": "aaaaaaaa-0000-4000-8000-000000000001", "p_revision": 3]))
        #expect(sameJSON(TripAIWire.revokeBody(trip: tripID), ["p_trip": lower(tripID)]))
        #expect(sameJSON(TripAIWire.adminBody(trip: tripID, member: suggestion, enabled: false),
                         ["p_trip": lower(tripID), "p_member": "aaaaaaaa-0000-4000-8000-000000000001", "p_enabled": false]))
        #expect(TripAIWire.statePath == "/rest/v1/rpc/clearlist_trip_ai_state" && TripAIWire.edgePath == "/functions/v1/trip-ai")
    }

    @Test func edgeBodiesAreExact() {
        let snapshot: [String: Any] = ["nodes": [], "plans": []]
        let prefs = TripAIPreferences(interests: ["food", "culture"], transport: ["walk", "transit"], pace: "balanced", budget: "medium",
                                      startHour: 9, endHour: 18, maxWalkMinutes: 45, avoid: ["crowds"], children: false, stepFree: true, meals: true)
        #expect(prefs.isValid)
        #expect(sameJSON(TripAIWire.consentBody(trip: tripID, mode: .once), ["op": "consent", "tripId": lower(tripID), "mode": "once"]))
        #expect(sameJSON(TripAIWire.consentBody(trip: tripID, mode: .always), ["op": "consent", "tripId": lower(tripID), "mode": "always"]))
        #expect(sameJSON(TripAIWire.questionsBody(trip: tripID, run: runID, scope: TripAIScope(listIds: [stopID, stopID], days: ["2027-03-01", "2027-03-01"]), localSnapshot: nil),
                         ["op": "questions", "tripId": lower(tripID), "runId": lower(runID),
                          "scope": ["listIds": [lower(stopID)], "days": ["2027-03-01"]]]))
        #expect(sameJSON(TripAIWire.questionsBody(trip: tripID, run: runID, scope: TripAIScope(listIds: [stopID], days: ["2027-03-01"]), localSnapshot: snapshot),
                         ["op": "questions", "tripId": lower(tripID), "runId": lower(runID),
                          "scope": ["listIds": [lower(stopID)], "days": ["2027-03-01"]], "localSnapshot": snapshot]))
        let generate = TripAIWire.generateBody(trip: tripID, run: runID, preferences: prefs, replaceIds: [draftID, draftID], localSnapshot: nil)
        #expect(sameJSON(generate, ["op": "generate", "tripId": lower(tripID), "runId": lower(runID), "replaceIds": [lower(draftID)],
                                    "preferences": ["interests": ["food", "culture"], "transport": ["walk", "transit"], "pace": "balanced",
                                                    "budget": "medium", "startHour": 9, "endHour": 18, "maxWalkMinutes": 45,
                                                    "avoid": ["crowds"], "needs": ["children": false, "stepFree": true, "meals": true]]]))
        #expect(TripAIWire.generateBody(trip: tripID, run: runID, preferences: prefs, replaceIds: [], localSnapshot: nil)["replaceIds"] == nil)
        #expect(sameJSON(TripAIWire.cancelBody(trip: tripID, run: runID), ["op": "cancel", "tripId": lower(tripID), "runId": lower(runID)]))
        #expect(sameJSON(TripAIWire.acceptBody(trip: tripID, items: [TripAIItem(suggestionId: draftID, revision: 1)], acknowledgeChecks: true, localSnapshot: nil),
                         ["op": "accept", "tripId": lower(tripID), "items": [["suggestionId": lower(draftID), "revision": 1]], "acknowledgeChecks": true]))
        #expect(TripAIWire.acceptBody(trip: tripID, items: [], acknowledgeChecks: false, localSnapshot: nil)["acknowledgeChecks"] == nil)
        let changes = TripAIChanges(name: "Louvre", listId: stopID, travelMode: "transit",
                                    time: .init(dayDate: "2027-03-02", startAt: at("2027-03-02T09:00:00Z"), endAt: at("2027-03-02T10:30:00Z")))
        #expect(sameJSON(TripAIWire.editBody(trip: tripID, suggestion: draftID, revision: 2, changes: changes, acknowledgeChecks: false, localSnapshot: nil),
                         ["op": "edit", "tripId": lower(tripID), "suggestionId": lower(draftID), "revision": 2,
                          "changes": ["name": "Louvre", "listId": lower(stopID), "travelMode": "transit", "dayDate": "2027-03-02",
                                      "startAt": "2027-03-02T09:00:00Z", "endAt": "2027-03-02T10:30:00Z"]]))
        let idea = TripAIChanges(name: nil, listId: nil, travelMode: nil, time: .init(dayDate: nil, startAt: nil, endAt: nil))
        #expect(sameJSON(idea.body, ["dayDate": NSNull(), "startAt": NSNull(), "endAt": NSNull()]))
        #expect(TripAIChanges(name: "Only a name", listId: nil, travelMode: nil, time: nil).body.keys.sorted() == ["name"])
        // Preferences outside the bounds are the server's `invalid_preferences`.
        var bad = prefs
        bad.maxWalkMinutes = 50
        #expect(!bad.isValid)
        bad = prefs; bad.endHour = 10
        #expect(!bad.isValid)
        bad = prefs; bad.interests = []
        #expect(!bad.isValid)
        bad = prefs; bad.transport = ["walk", "walk"]
        #expect(!bad.isValid)
    }

    @Test func refusalsMapToTheirCodes() {
        func map(_ status: Int, _ body: [String: Any]) -> TripAIError { TripAIError.from(status: status, data: json(body)) }
        func rest(_ code: String, _ message: String, hint: String? = nil, status: Int = 400) -> TripAIError {
            var body: [String: Any] = ["code": code, "message": message, "details": NSNull()]
            body["hint"] = hint
            return map(status, body)
        }
        // PostgREST (§3.2)
        #expect(rest("42501", "Not a member of this trip", hint: "forbidden", status: 403) == .forbidden)
        #expect(rest("42501", "Not a member of this trip", hint: "account_unavailable", status: 403) == .accountUnavailable)
        #expect(rest("42501", "Only trip admins can do this", hint: "forbidden", status: 403) == .adminsOnly)
        #expect(rest("22023", "Invalid trip AI request", hint: "invalid_request") == .invalidRequest)
        let hints: [(String, TripAIError)] = [("revision_changed", .revisionChanged), ("not_suggested", .notSuggested), ("poll_closed", .pollClosed),
                                             ("local_draft", .localDraft), ("not_restorable", .notRestorable), ("owner", .owner),
                                             ("not_member", .notMember), ("not_trip", .notTrip), ("too_many", .tooMany)]
        for (hint, expected) in hints { #expect(rest("23514", "clearlist_trip_ai: \(hint)", hint: hint) == expected) }
        // A CHECK of another table isn't an AI refusal.
        #expect(rest("23514", "new row violates check constraint \"x\"", hint: "revision_changed") == .unknown(status: 400, code: "23514"))
        #expect(rest("PGRST202", "Could not find the function", status: 404) == .unavailable)
        #expect(map(401, ["error": "Invalid JWT"]) == .unauthorized)
        #expect(map(503, ["message": "down"]) == .server(status: 503))
        // The Edge function (§3.30): read `code`, never `error`.
        func edge(_ status: Int, _ code: String, _ extra: [String: Any] = [:]) -> TripAIError {
            map(status, extra.merging(["error": "text we never read", "code": code]) { first, _ in first })
        }
        #expect(edge(400, "invalid_body") == .invalidBody && edge(413, "body_too_large") == .bodyTooLarge)
        #expect(edge(403, "account_unavailable") == .accountUnavailable && edge(403, "forbidden") == .forbidden)
        #expect(edge(403, "consent_required") == .consentRequired)
        #expect(edge(409, "trip_changed") == .tripChanged)
        #expect(edge(422, "invalid_request") == .invalidRequest && edge(422, "invalid_snapshot") == .invalidSnapshot)
        #expect(edge(422, "snapshot_required") == .snapshotRequired && edge(422, "snapshot_not_allowed") == .snapshotNotAllowed)
        #expect(edge(422, "invalid_preferences") == .invalidPreferences && edge(422, "run_not_found") == .runNotFound)
        #expect(edge(422, "scope_invalid", ["reason": "day_outside"]) == .scopeInvalid(reason: "day_outside"))
        #expect(edge(422, "trip_incomplete", ["listIds": [lower(stopID)]]) == .tripIncomplete(listIds: [stopID]))
        #expect(edge(422, "checks_required", ["suggestionIds": [lower(draftID)]]) == .checksRequired(suggestionIds: [draftID]))
        #expect(edge(429, "rate_limited", ["retryAfter": 120]) == .rateLimited(retryAfter: 120))
        #expect(edge(503, "generation_unavailable", ["retryAfter": 3600]) == .generationUnavailable(retryAfter: 3600))
        #expect(edge(503, "budget_exhausted", ["retryAfter": 600]) == .budgetExhausted(retryAfter: 600))
        #expect(edge(409, "conflict", ["conflicts": [["suggestionId": lower(draftID), "reason": "overlap"], ["suggestionId": "junk", "reason": "x"]]])
                == .conflict([TripAIConflict(suggestionId: draftID, reason: "overlap")]))
        #expect(edge(418, "teapot") == .unknown(status: 418, code: "teapot") && edge(502, "teapot") == .server(status: 502))
        // run_active carries the other admin's run.
        if case .runActive(let other?) = edge(409, "run_active", ["state": exampleState(run: exampleRun(status: "generating", stage: "places", mine: false))]) {
            #expect(other.run?.mine == false && other.run?.stageValue == .places)
        } else {
            Issue.record("run_active lost its state")
        }
        // Trouble reaching the server, and the words people read.
        #expect(TripAIError.from(thrown: URLError(.notConnectedToInternet)) == .offline)
        #expect(TripAIError.from(thrown: CancellationError()) == .cancelled)
        #expect(TripAIError.from(thrown: SupabaseError.notAuthenticated) == .unauthorized)
        #expect(TripAIError.revisionChanged.refreshesState && TripAIError.conflict([]).refreshesState && !TripAIError.offline.refreshesState)
        #expect(!TripAIError.offline.message.isEmpty && TripAIError.adminsOnly.message == "Only trip admins can do this.")
    }

    // MARK: The availability probe

    @Test func aServerWithoutTheFeatureHidesIt() async throws {
        let device = TripAIDevice()
        defer { device.finish() }
        device.server.probe = (404, ["code": "PGRST202", "message": "Could not find the function public.clearlist_trip_ai_state"])
        await device.store.probeIfNeeded()
        #expect(device.store.isAvailable == false)
        await device.store.probeIfNeeded()
        #expect(device.server.requests(TripAIWire.statePath).count == 1, "asked once per session")
        await device.store.refresh(trip: tripID)
        await device.store.open(trip: tripID)
        #expect(device.server.stateReads == 0, "a server without the feature is never asked for a trip's state")
        // The probe is the zero uuid, as a bare RPC.
        #expect(device.server.log.first?.body["p_trip"] as? String == "00000000-0000-0000-0000-000000000000")
        // 200 and 403 mean it's there; anything else asks again next time.
        for (status, expected) in [(200, true), (403, true), (503, nil), (500, nil)] as [(Int, Bool?)] {
            let other = TripAIDevice()
            defer { other.finish() }
            other.server.probe = (status, status == 200 ? emptyLocalState()
                                  : status == 403 ? ["code": "42501", "message": "Not a member of this trip", "hint": "forbidden"]
                                  : ["message": "down"])
            await other.store.probeIfNeeded()
            #expect(other.store.isAvailable == expected, "status \(status)")
        }
        let offline = TripAIDevice()
        defer { offline.finish() }
        offline.server.offline = true
        await offline.store.probeIfNeeded()
        #expect(offline.store.isAvailable == nil)
        offline.server.offline = false
        await offline.store.probeIfNeeded()
        #expect(offline.store.isAvailable == true, "an inconclusive answer is asked again")
    }

    // MARK: Snapshot rules

    @Test func snapshotMatchesTheSharedVectors() {
        #expect(SnapshotVectors.cases.count == 11)
        for c in SnapshotVectors.cases {
            let trip = UUID(uuidString: c["trip"] as! String)!
            let built = TripAISnapshot.build(trip: trip, lists: SnapshotVectors.nodeRows(c), plans: SnapshotVectors.planRows(c))
            #expect(sameJSON(built.json, c["expected"]!), "\(c["name"] as? String ?? "")")
        }
    }

    @Test func snapshotMatchesTheSharedVectorsThroughTheModels() throws {
        for c in SnapshotVectors.cases {
            let context = try container()
            let (root, lists) = SnapshotVectors.models(c, in: context)
            let expected = c["expected"] as! [String: Any]
            // Rows that are deleted aren't on the device, so the models start from the live rows only.
            #expect(sameJSON(TripAISnapshot.make(root: root, lists: lists), expected), "\(c["name"] as? String ?? "")")
        }
    }

    @Test func snapshotCutsNamesAtTwoHundredScalarsAndAcceptsOnlyNamedZones() {
        let cut = TripAISnapshot.cut(String(repeating: "a", count: 199) + "😀tail", to: 200)
        #expect(cut.unicodeScalars.count == 200 && cut.hasSuffix("😀"))
        // A family emoji is several scalars: the cut falls inside it, as Postgres and Kotlin code points do.
        let family = String(repeating: "b", count: 198) + "👨‍👩‍👧"
        #expect(TripAISnapshot.cut(family, to: 200).unicodeScalars.count == 200)
        #expect(TripAISnapshot.knownZones.contains("Europe/Paris") && !TripAISnapshot.knownZones.contains("GMT+9"))
        #expect(!TripAISnapshot.knownZones.contains("Mars/Olympus"))
        let place = TripAISnapshot.place(Place(name: "Tokyo", latitude: 35.68, longitude: 139.65, timeZoneID: "GMT+9"))
        #expect(place?.tz == nil, "an offset form never counts as a zone")
        #expect(TripAISnapshot.place(Place(name: "Tokyo", latitude: 35.68, longitude: 139.65, appleMapsID: "I123", timeZoneID: "Asia/Tokyo"))?.tz == "Asia/Tokyo")
    }

    @Test func snapshotLeavesOutNotesBookingReferencesCostsLinksAndAssignees() throws {
        let context = try container()
        let trip = ClearList(id: tripID, name: "Berlin")
        trip.layout = TripLayout.itinerary
        trip.place = Place(name: "Berlin", latitude: 52.52, longitude: 13.405, appleMapsID: "ISECRETMAPS", timeZoneID: "Europe/Berlin")
        let plan = ListItem(id: draftID, name: "Philharmonie")
        plan.notes = "Door code 4521"
        plan.bookingRef = "ABC123"
        plan.costMinor = 9500
        plan.currency = "EUR"
        plan.link = "https://example.com/tickets"
        plan.assignedTo = "Sam"
        plan.addedBy = "Jo"
        plan.placeName = "Philharmonie"; plan.placeLatitude = 52.5; plan.placeLongitude = 13.3; plan.placeMapsID = "IABC123"
        plan.startAt = Date(timeIntervalSince1970: 1_800_000_000)
        context.insert(trip); context.insert(plan)
        trip.items.append(plan)
        let snapshot = TripAISnapshot.make(root: trip, lists: [trip])
        let text = String(decoding: json(snapshot), as: UTF8.self)
        for secret in ["Door code", "4521", "ABC123", "9500", "EUR", "example.com", "Sam", "Jo", "ISECRETMAPS", "IABC123", "mapsId", "notes"] {
            #expect(!text.contains(secret), "\(secret) must not be uploaded")
        }
        let plans = snapshot["plans"] as! [[String: Any]]
        #expect(Set(plans[0].keys) == ["id", "listId", "name", "dayDate", "startAt", "endAt", "durationMinutes", "place", "travelMode", "booked"])
        #expect(plans[0]["booked"] as? Bool == true)
        let nodes = snapshot["nodes"] as! [[String: Any]]
        #expect(Set(nodes[0].keys) == ["id", "parentId", "name", "zone", "startDate", "endDate", "place"])
        #expect(Set((nodes[0]["place"] as! [String: Any]).keys) == ["name", "address", "lat", "lng", "tz"])
    }

    @Test func snapshotZonesInheritAndNeverUseTheDeviceZone() throws {
        let context = try container()
        // No zone anywhere: no days, whatever zone this device is in.
        let bare = ClearList(name: "Bare")
        bare.layout = TripLayout.itinerary
        bare.eventDate = Date(timeIntervalSince1970: 1_800_000_000)
        bare.eventEndDate = Date(timeIntervalSince1970: 1_800_000_000 + 86_400)
        let stop = ClearList(name: "Stop")
        stop.layout = TripLayout.itinerary
        stop.parentListID = bare.id; stop.rootListID = bare.id
        stop.eventDate = Date(timeIntervalSince1970: 1_800_000_000)
        context.insert(bare); context.insert(stop)
        var snapshot = TripAISnapshot.snapshot(root: bare, lists: [bare, stop])
        #expect(snapshot.nodes.allSatisfy { $0.zone == nil && $0.startDate == nil && $0.endDate == nil })
        // A named zone on the root reaches a stop with no place, and the stop's days read in it.
        bare.place = Place(name: "Auckland", latitude: -36.85, longitude: 174.76, timeZoneID: "Pacific/Auckland")
        snapshot = TripAISnapshot.snapshot(root: bare, lists: [bare, stop])
        let inherited = try #require(snapshot.nodes.first { $0.id == stop.id })
        #expect(inherited.zone == "Pacific/Auckland" && inherited.startDate == "2027-01-15" && inherited.place == nil)
        // An offset form is no zone: the stop inherits instead.
        stop.place = Place(name: "Tokyo", latitude: 35.68, longitude: 139.65, timeZoneID: "GMT+9")
        snapshot = TripAISnapshot.snapshot(root: bare, lists: [bare, stop])
        let kept = try #require(snapshot.nodes.first { $0.id == stop.id })
        #expect(kept.zone == "Pacific/Auckland" && kept.place?.name == "Tokyo" && kept.place?.tz == nil)
        // The server's own check on an upload: zone == place.tz ?? the parent's zone.
        for node in snapshot.nodes {
            let parentZone = snapshot.nodes.first { $0.id == node.parentId }?.zone
            #expect(node.zone == (node.place?.tz ?? parentZone))
        }
    }

    @Test func crossedOutPlansAreLeftOutAndTickedOnesKept() throws {
        let context = try container()
        let trip = ClearList(name: "Lisbon")
        trip.layout = TripLayout.itinerary
        context.insert(trip)
        func plan(_ name: String, checked: Bool = false, crossedOut: Bool = false) {
            let item = ListItem(name: name)
            item.isChecked = checked
            item.crossedOutAt = crossedOut ? Date() : nil
            context.insert(item)
            trip.items.append(item)
        }
        plan("Tram 28"); plan("Fado night", crossedOut: true); plan("Pastéis", checked: true); plan("Ticked and crossed", checked: true, crossedOut: true)
        let names = TripAISnapshot.snapshot(root: trip, lists: [trip]).plans.map(\.name)
        #expect(Set(names) == ["Tram 28", "Pastéis", "Ticked and crossed"])
    }

    @Test func snapshotPreviewListsWhatIsSent() throws {
        let c = SnapshotVectors.cases[5]
        let context = try container()
        let (root, lists) = SnapshotVectors.models(c, in: context)
        let rows = TripAISnapshot.preview(root: root, lists: lists)
        #expect(rows.first?.kind == .trip && rows.first?.title == "Berlin" && rows.first?.detail?.contains("52.5200") == true)
        #expect(rows.contains { $0.kind == .plan && $0.title == "Philharmonie" })
        #expect(!rows.contains { ($0.detail ?? "").contains("ABC123") || ($0.detail ?? "").contains("Door code") })
    }

    // MARK: The store: what it sends and when

    private func shared(_ device: TripAIDevice, run: [String: Any]? = nil) {
        device.server.states = [exampleState(mode: "shared", run: run)]
    }

    private func local(_ device: TripAIDevice, suggestions: [[String: Any]] = [], run: [String: Any]? = nil) {
        device.server.states = [exampleState(mode: "local", suggestions: suggestions, run: run)]
    }

    @Test func localSnapshotIsSentOnlyForUnsharedTrips() async throws {
        let scope = TripAIScope(listIds: [stopID], days: ["2027-03-01"])
        let prefs = TripAIPreferences(interests: ["food"], transport: ["walk"], pace: "relaxed", budget: "low", startHour: 9, endHour: 17, maxWalkMinutes: 30, avoid: [])
        var built = 0
        let provider: @MainActor () -> [String: Any]? = { built += 1; return ["nodes": [], "plans": []] }

        // A shared trip: the snapshot is never built, never sent, on any op.
        let sharedDevice = TripAIDevice()
        defer { sharedDevice.finish() }
        shared(sharedDevice)
        sharedDevice.server.answers["edge:questions"] = (200, exampleState().merging(["questions": ["interests": ["food"], "avoid": ["crowds"]]]) { a, _ in a })
        sharedDevice.server.answers["edge:generate"] = (202, exampleState(run: exampleRun(status: "generating", stage: "model")))
        sharedDevice.server.answers["edge:accept"] = (200, exampleState().merging(["acceptedItemIds": [lower(draftID): lower(UUID())]]) { a, _ in a })
        sharedDevice.server.answers["edge:edit"] = (200, exampleState())
        let questions = await sharedDevice.store.perform(.questions(run: runID, scope: scope), trip: tripID, localSnapshot: provider)
        #expect(questions?.questions == TripAIQuestions(interests: ["food"], avoid: ["crowds"]))
        await sharedDevice.store.perform(.generate(run: runID, preferences: prefs, replaceIds: []), trip: tripID, localSnapshot: provider)
        await sharedDevice.store.perform(.accept(items: [TripAIItem(suggestionId: draftID, revision: 1)], acknowledgeChecks: false), trip: tripID, localSnapshot: provider)
        await sharedDevice.store.perform(.edit(suggestion: draftID, revision: 1, changes: TripAIChanges(name: "x", listId: nil, travelMode: nil, time: nil), acknowledgeChecks: false), trip: tripID, localSnapshot: provider)
        #expect(built == 0)
        #expect(sharedDevice.server.log.filter { $0.path == TripAIWire.edgePath }.count == 4)
        #expect(sharedDevice.server.log.allSatisfy { $0.body["localSnapshot"] == nil })

        // A local trip: consent and cancel carry none (nothing leaves before consent); the others carry it.
        let localDevice = TripAIDevice()
        defer { localDevice.finish() }
        local(localDevice)
        localDevice.server.answers["edge:consent"] = (200, exampleState(mode: "local", run: exampleRun(status: "questions", mine: true)))
        localDevice.server.answers["edge:questions"] = (200, exampleState(mode: "local").merging(["questions": ["interests": ["food"], "avoid": []]]) { a, _ in a })
        localDevice.server.answers["edge:generate"] = (202, exampleState(mode: "local", run: exampleRun(status: "generating", stage: "model")))
        localDevice.server.answers["edge:cancel"] = (200, exampleState(mode: "local", run: exampleRun(status: "cancelled")))
        built = 0
        await localDevice.store.perform(.consent(.once), trip: tripID, localSnapshot: provider)
        #expect(built == 0 && localDevice.server.edge("consent").count == 1 && localDevice.server.edge("consent")[0].body["localSnapshot"] == nil,
                "no trip data before consent")
        await localDevice.store.perform(.cancel(run: runID), trip: tripID, localSnapshot: provider)
        #expect(built == 0 && localDevice.server.edge("cancel")[0].body["localSnapshot"] == nil)
        await localDevice.store.perform(.questions(run: runID, scope: scope), trip: tripID, localSnapshot: provider)
        await localDevice.store.perform(.generate(run: runID, preferences: prefs, replaceIds: [draftID]), trip: tripID, localSnapshot: provider)
        #expect(built == 2)
        #expect(sameJSON(localDevice.server.edge("questions")[0].body["localSnapshot"] as Any, ["nodes": [], "plans": []]))
        #expect(localDevice.server.edge("generate")[0].body["localSnapshot"] != nil)

        // A local trip with no snapshot to give sends nothing at all.
        let empty = TripAIDevice()
        defer { empty.finish() }
        local(empty)
        let none = await empty.store.perform(.questions(run: runID, scope: scope), trip: tripID, localSnapshot: { nil })
        #expect(none == nil && empty.store.error(tripID) == .snapshotRequired && empty.server.edge("questions").isEmpty)
        // Without the mode known (the state can't be read) nothing is sent either.
        let blind = TripAIDevice()
        defer { blind.finish() }
        blind.server.offline = true
        let unknown = await blind.store.perform(.questions(run: runID, scope: scope), trip: tripID, localSnapshot: provider)
        #expect(unknown == nil && blind.store.error(tripID) == .offline && blind.server.edge("questions").isEmpty)
    }

    @Test func aRefusalReadsTheStateAgainInsteadOfRetrying() async throws {
        let device = TripAIDevice()
        defer { device.finish() }
        shared(device)
        device.server.answers["edge:accept"] = (409, ["error": "x", "code": "conflict", "conflicts": [["suggestionId": lower(draftID), "reason": "overlap"]]])
        let before = device.server.stateReads
        let outcome = await device.store.perform(.accept(items: [TripAIItem(suggestionId: draftID, revision: 1)], acknowledgeChecks: false), trip: tripID)
        #expect(outcome == nil)
        #expect(device.store.error(tripID) == .conflict([TripAIConflict(suggestionId: draftID, reason: "overlap")]))
        #expect(device.server.edge("accept").count == 1, "never retried")
        #expect(device.server.stateReads == before + 2, "the state is read once to learn the mode and once after the refusal")
        #expect(device.store.state(for: tripID) != nil && !device.store.isBusy(tripID))
        // Trouble reaching the server is not a refusal: no refresh.
        let offline = TripAIDevice()
        defer { offline.finish() }
        shared(offline)
        await offline.store.refresh(trip: tripID)
        offline.server.offline = true
        let reads = offline.server.stateReads
        await offline.store.perform(.discard([TripAIItem(suggestionId: draftID, revision: 1)]), trip: tripID)
        #expect(offline.store.error(tripID) == .offline && offline.server.stateReads == reads, "no refresh after trouble reaching the server")
    }

    @Test func aVoteReplacesOneSuggestionAndOtherRepliesReplaceTheState() async throws {
        let device = TripAIDevice()
        defer { device.finish() }
        let other = UUID(uuidString: "00000000-0000-4000-c000-000000000002")!
        device.server.states = [exampleState(suggestions: [exampleSuggestion(pollOpen: true), exampleSuggestion(id: other, name: "Louvre")])]
        await device.store.refresh(trip: tripID)
        var voted = exampleSuggestion(pollOpen: true)
        voted["myVote"] = "no"
        voted["interested"] = 1
        voted["notInterested"] = 2
        device.server.answers[TripAIWire.votePath] = (200, voted)
        await device.store.perform(.vote(suggestion: draftID, revision: 1, value: .no), trip: tripID)
        let held = try #require(device.store.state(for: tripID))
        #expect(held.suggestions.count == 2 && held.suggestions[0].myVoteValue == .no && held.suggestions[0].notInterested == 2)
        #expect(held.suggestions[1].name == "Louvre")
        #expect(sameJSON(device.server.requests(TripAIWire.votePath)[0].body, ["p_suggestion": lower(draftID), "p_revision": 1, "p_value": "no"]))
        // Discard answers the whole state.
        device.server.answers[TripAIWire.discardPath] = (200, exampleState(suggestions: [exampleSuggestion(status: "discarded")], serverTime: "2026-12-16T12:05:00Z"))
        await device.store.perform(.discard([TripAIItem(suggestionId: draftID, revision: 1)]), trip: tripID)
        #expect(device.store.state(for: tripID)?.suggestions.count == 1 && device.store.state(for: tripID)?.suggestions[0].statusValue == .discarded)
        // revoke answers `{"revoked": bool}`.
        device.server.answers[TripAIWire.revokePath] = (200, ["revoked": true])
        let revoked = await device.store.perform(.revokeConsent, trip: tripID)
        #expect(revoked?.revoked == true)
        device.server.answers[TripAIWire.adminPath] = (200, ["tripId": lower(tripID), "adminIds": [lower(meID)], "memberRole": "editor"])
        let admin = await device.store.perform(.setAdmin(member: meID, enabled: true), trip: tripID)
        #expect(admin?.admins == TripAIAdmins(tripId: tripID, adminIds: [meID], memberRole: "editor"))
    }

    @Test func anOlderReplyNeverReplacesANewerState() async throws {
        let device = TripAIDevice()
        defer { device.finish() }
        device.server.states = [exampleState(suggestions: [], serverTime: "2026-12-16T12:10:00Z")]
        await device.store.refresh(trip: tripID)
        device.server.states = [exampleState(serverTime: "2026-12-16T12:00:00Z")]
        await device.store.refresh(trip: tripID)
        #expect(device.store.state(for: tripID)?.suggestions.isEmpty == true)
        device.server.states = [exampleState(serverTime: "2026-12-16T12:20:00Z")]
        await device.store.refresh(trip: tripID)
        #expect(device.store.state(for: tripID)?.suggestions.count == 1)
    }

    // MARK: Cache and the account

    @Test func cachedStateIsReadableOffline() async throws {
        let device = TripAIDevice()
        defer { device.finish() }
        shared(device)
        await device.store.refresh(trip: tripID)
        let file = device.directory.appendingPathComponent(device.manager.accountScope).appendingPathComponent("\(lower(tripID)).json")
        let stored = try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: file)) as? [String: Any])
        #expect(stored["v"] as? Int == 1 && stored["scope"] as? String == device.manager.accountScope)
        #expect(Set((stored["state"] as! [String: Any]).keys) == Set(TripAIState.keys))
        // The app launches again with no network: the trip still shows its suggestions.
        let relaunched = device.makeStore()
        device.server.offline = true
        #expect(relaunched.state(for: tripID) == nil)
        await relaunched.open(trip: tripID)
        #expect(relaunched.state(for: tripID)?.suggestions.map(\.id) == [draftID])
        #expect(relaunched.error(tripID) == nil)
        // Another trip's file is never read for this one.
        try FileManager.default.copyItem(at: file, to: file.deletingLastPathComponent().appendingPathComponent("\(lower(stopID)).json"))
        await relaunched.open(trip: stopID)
        #expect(relaunched.state(for: stopID) == nil)
    }

    @Test func accountChangeDropsStateCacheAndLedger() async throws {
        let device = TripAIDevice()
        defer { device.finish() }
        shared(device)
        await device.store.probeIfNeeded()
        await device.store.refresh(trip: tripID)
        TripAILedger.save([lower(UUID())], scope: device.manager.accountScope, trip: tripID, defaults: device.defaults)
        TripAILedger.save([lower(UUID())], scope: "someone-else", trip: stopID, defaults: device.defaults)
        #expect(device.store.state(for: tripID) != nil && device.store.isAvailable == true)
        device.store.resetForAccountTransition()
        #expect(device.store.state(for: tripID) == nil && device.store.isAvailable == nil && !device.store.isPolling(trip: tripID))
        #expect(!FileManager.default.fileExists(atPath: device.directory.path))
        #expect(TripAILedger.load(scope: device.manager.accountScope, trip: tripID, defaults: device.defaults).isEmpty)
        #expect(TripAILedger.load(scope: "someone-else", trip: stopID, defaults: device.defaults).isEmpty)
        // Account deletion only for the account's own scope.
        shared(device)
        await device.store.refresh(trip: tripID)
        device.store.removeDeletedAccountData(scope: "someone-else")
        #expect(device.store.state(for: tripID) != nil)
        device.store.removeDeletedAccountData(scope: device.manager.accountScope)
        #expect(device.store.state(for: tripID) == nil)
    }

    // MARK: Polling

    @Test func pollingIsFastOnlyWhileARunOrPollIsActive() throws {
        #expect(TripAIPolling.active == .seconds(30) && TripAIPolling.idle == .seconds(120))
        #expect(TripAIPolling.interval(for: nil) == .seconds(120))
        #expect(TripAIPolling.interval(for: try decodeState(exampleState())) == .seconds(120))
        #expect(TripAIPolling.interval(for: try decodeState(exampleState(run: exampleRun(status: "generating", stage: "places")))) == .seconds(30))
        #expect(TripAIPolling.interval(for: try decodeState(exampleState(run: exampleRun(status: "questions")))) == .seconds(120))
        #expect(TripAIPolling.interval(for: try decodeState(exampleState(suggestions: [exampleSuggestion(pollOpen: true)]))) == .seconds(30))
        #expect(TripAIPolling.interval(for: try decodeState(exampleState(suggestions: [exampleSuggestion(status: "accepted", pollOpen: true)]))) == .seconds(120))
        // Someone else's generating run counts too.
        #expect(TripAIPolling.interval(for: try decodeState(exampleState(run: exampleRun(status: "generating", stage: "model", mine: false)))) == .seconds(30))
    }

    @Test func pollingStopsWhenTheTripLeavesTheScreen() async throws {
        let device = TripAIDevice()
        defer { device.finish() }
        shared(device, run: exampleRun(status: "generating", stage: "model"))
        let store = device.store!
        store.startPolling(trip: tripID)
        store.startPolling(trip: tripID)   // a second screen of the same trip shares the one poller
        await waitUntil("first read") { device.server.stateReads == 1 && device.gate.isWaiting }
        #expect(device.gate.durations == [.seconds(30)], "a generating run is polled every 30 s")
        device.server.states = [exampleState(mode: "shared", serverTime: "2026-12-16T12:01:00Z")]
        device.gate.tick()
        await waitUntil("second read") { device.server.stateReads == 2 && device.gate.isWaiting }
        #expect(device.gate.durations == [.seconds(30), .seconds(120)], "a ready run is polled every 120 s")
        store.stopPolling(trip: tripID)
        #expect(store.isPolling(trip: tripID), "one screen still shows the trip")
        device.gate.tick()
        await waitUntil("third read") { device.server.stateReads == 3 && device.gate.isWaiting }
        store.stopPolling(trip: tripID)
        #expect(!store.isPolling(trip: tripID))
        for _ in 0..<50 { await Task.yield() }
        try await Task.sleep(for: .milliseconds(50))
        #expect(device.server.stateReads == 3 && !device.gate.isWaiting, "off screen, nothing is read and nothing is waiting")
        device.gate.tick()
        try await Task.sleep(for: .milliseconds(30))
        #expect(device.server.stateReads == 3)
        // Back on screen, it starts again, and a server without the feature is never polled.
        store.startPolling(trip: tripID)
        await waitUntil("fourth read") { device.server.stateReads == 4 }
        store.stopPolling(trip: tripID)
        let absent = TripAIDevice()
        defer { absent.finish() }
        absent.server.probe = (404, ["code": "PGRST202", "message": "no"])
        absent.store.startPolling(trip: tripID)
        await waitUntil("probe") { absent.store.isAvailable == false && !absent.store.isPolling(trip: tripID) }
        #expect(absent.server.stateReads == 0)
    }

    // MARK: Local trips: accepted drafts become plans

    /// A local trip "Paris" with a stop and two plans of the person's own.
    private func localTrip(_ context: ModelContext) -> (root: ClearList, stop: ClearList, lists: [ClearList], morning: ListItem, noon: ListItem) {
        let root = ClearList(id: tripID, name: "Paris")
        root.layout = TripLayout.itinerary
        let stop = ClearList(id: stopID, name: "Paris stop")
        stop.layout = TripLayout.itinerary
        stop.parentListID = tripID; stop.rootListID = tripID
        stop.place = Place(name: "Paris", latitude: 48.85, longitude: 2.35, timeZoneID: "Europe/Paris")
        stop.eventDate = TripTime.noon(day: "2027-03-01", zone: TimeZone(identifier: "Europe/Paris")!)
        stop.eventEndDate = TripTime.noon(day: "2027-03-03", zone: TimeZone(identifier: "Europe/Paris")!)
        context.insert(root); context.insert(stop)
        func plan(_ name: String, hour: Int, order: Int) -> ListItem {
            let item = ListItem(name: name, sortOrder: order)
            item.dayDate = "2027-03-01"
            item.startAt = at("2027-03-01T\(String(format: "%02d", hour)):00:00Z")
            item.endAt = at("2027-03-01T\(String(format: "%02d", hour + 1)):00:00Z")
            context.insert(item)
            stop.items.append(item)
            return item
        }
        let morning = plan("Breakfast", hour: 7, order: 0)
        let noon = plan("Lunch", hour: 11, order: 1)
        return (root, stop, [root, stop], morning, noon)
    }

    private func acceptedState(_ drafts: [(UUID, UUID?, String)]) throws -> TripAIState {
        try decodeState(exampleState(mode: "local", suggestions: drafts.map { id, item, status in
            var draft = exampleSuggestion(id: id, status: status, acceptedItem: item, name: "Draft \(id.uuidString.prefix(4))")
            draft["startAt"] = "2027-03-01T13:00:00Z"
            draft["endAt"] = "2027-03-01T14:30:00Z"
            return draft
        }))
    }

    @Test func localAcceptInsertsEachPlanOnce() throws {
        let context = try container()
        let trip = localTrip(context)
        let itemID = UUID()
        let state = try acceptedState([(draftID, itemID, "accepted")])
        var ledger: Set<String> = []
        let added = try TripAILocalApply.apply(state, lists: trip.lists, context: context, ledger: &ledger)
        #expect(added.count == 1 && added[0].id == itemID, "the plan keeps the id the server returned")
        let plan = added[0]
        #expect(plan.name.hasPrefix("Draft") && plan.dayDate == "2027-03-01" && plan.startAt == at("2027-03-01T13:00:00Z") && plan.endAt == at("2027-03-01T14:30:00Z"))
        #expect(plan.placeName == "Musée d'Orsay" && plan.placeTimeZoneID == "Europe/Paris" && plan.travelModeToNext == "walk")
        #expect(plan.notes == nil && plan.addedBy == nil && plan.list?.id == stopID && trip.stop.items.count == 3)
        #expect(ledger == [lower(itemID)])
        // The same reply again, or a later poll that still lists the draft, adds nothing.
        #expect(try TripAILocalApply.apply(state, lists: trip.lists, context: context, ledger: &ledger).isEmpty)
        #expect(trip.stop.items.count == 3)
        // A fresh run of the app with the ledger gone still finds the plan on the stop.
        var empty: Set<String> = []
        #expect(try TripAILocalApply.apply(state, lists: trip.lists, context: context, ledger: &empty).isEmpty)
        #expect(empty == [lower(itemID)] && trip.stop.items.count == 3)
    }

    @Test func aDeletedAcceptedPlanIsNeverAddedBack() throws {
        let context = try container()
        let trip = localTrip(context)
        let itemID = UUID()
        let state = try acceptedState([(draftID, itemID, "accepted")])
        let defaults = UserDefaults(suiteName: "trip-ai-apply-\(UUID().uuidString)")!
        let first = try TripAILocalApply.applyAndRecord(state, scope: "acct", lists: trip.lists, context: context, defaults: defaults)
        #expect(first.count == 1)
        #expect(TripAILedger.load(scope: "acct", trip: tripID, defaults: defaults) == [lower(itemID)])
        // The person deletes the plan; the next poll still lists the accepted draft (the server keeps it 90 days).
        let plan = try #require(trip.stop.items.first { $0.id == itemID })
        trip.stop.items.removeAll { $0.id == itemID }
        context.delete(plan)
        try context.save()
        #expect(try TripAILocalApply.applyAndRecord(state, scope: "acct", lists: trip.lists, context: context, defaults: defaults).isEmpty)
        #expect(!trip.stop.items.contains { $0.id == itemID })
        // Signed out, nothing is recorded or applied.
        #expect(try TripAILocalApply.applyAndRecord(state, scope: "guest", lists: trip.lists, context: context, defaults: defaults).isEmpty)
    }

    @Test func localAcceptKeepsOtherPlansWhereTheyAre() throws {
        let context = try container()
        let trip = localTrip(context)
        // A draft that lands between the two plans: nothing is re-flowed.
        var draft = exampleSuggestion(id: draftID, status: "accepted", acceptedItem: UUID())
        draft["startAt"] = "2027-03-01T07:30:00Z"
        draft["endAt"] = "2027-03-01T11:30:00Z"
        let state = try decodeState(exampleState(mode: "local", suggestions: [draft]))
        struct Where: Equatable { var id: UUID; var day: String?; var start: Date?; var end: Date?; var duration: Int? }
        func places() -> [Where] { [trip.morning, trip.noon].map { Where(id: $0.id, day: $0.dayDate, start: $0.startAt, end: $0.endAt, duration: $0.durationMinutes) } }
        let before = places()
        var ledger: Set<String> = []
        let added = try TripAILocalApply.apply(state, lists: trip.lists, context: context, ledger: &ledger)
        #expect(added.count == 1)
        #expect(places() == before)
        #expect(trip.stop.items.count == 3 && trip.morning.startAt == at("2027-03-01T07:00:00Z") && trip.noon.startAt == at("2027-03-01T11:00:00Z"))
    }

    @Test func unacceptedDraftsNeverBecomePlans() throws {
        let context = try container()
        let trip = localTrip(context)
        let a = UUID(), b = UUID(), c = UUID(), d = UUID()
        // Suggested, discarded and superseded drafts, a status from the future, and an accepted draft with no plan id yet.
        let state = try acceptedState([(a, nil, "suggested"), (b, UUID(), "discarded"), (c, UUID(), "superseded"), (d, UUID(), "archived"), (UUID(), nil, "accepted")])
        var ledger: Set<String> = []
        #expect(try TripAILocalApply.apply(state, lists: trip.lists, context: context, ledger: &ledger).isEmpty)
        #expect(trip.stop.items.count == 2 && ledger.isEmpty)
        // A shared trip's accepted drafts are real plans already: the apps insert nothing.
        var sharedState = try acceptedState([(draftID, UUID(), "accepted")])
        sharedState.mode = .shared
        #expect(try TripAILocalApply.apply(sharedState, lists: trip.lists, context: context, ledger: &ledger).isEmpty)
        // A draft on a stop that's gone can't be placed, and isn't recorded either.
        var orphan = exampleSuggestion(id: draftID, status: "accepted", acceptedItem: UUID())
        orphan["listId"] = lower(UUID())
        #expect(try TripAILocalApply.apply(decodeState(exampleState(mode: "local", suggestions: [orphan])), lists: trip.lists, context: context, ledger: &ledger).isEmpty)
        #expect(ledger.isEmpty && trip.stop.items.count == 2)
    }

    @Test func theStoreHandsAFreshLocalStateToTheApplier() async throws {
        let device = TripAIDevice()
        defer { device.finish() }
        var seen: [TripAIState] = []
        device.store.onLocalState = { seen.append($0) }
        local(device, suggestions: [exampleSuggestion(status: "accepted", acceptedItem: UUID())])
        await device.store.refresh(trip: tripID)
        #expect(seen.count == 1 && seen[0].mode == .local)
        // Not for a shared trip, and not for a copy read from the cache.
        let shared = TripAIDevice()
        defer { shared.finish() }
        var sharedSeen = 0
        shared.store.onLocalState = { _ in sharedSeen += 1 }
        self.shared(shared)
        await shared.store.refresh(trip: tripID)
        #expect(sharedSeen == 0)
        let relaunched = device.makeStore()
        var cachedSeen = 0
        relaunched.onLocalState = { _ in cachedSeen += 1 }
        device.server.offline = true
        await relaunched.open(trip: tripID)
        #expect(relaunched.state(for: tripID) != nil && cachedSeen == 0)
    }
}
