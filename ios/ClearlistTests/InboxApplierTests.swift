//
//  InboxApplierTests.swift
//  ClearlistTests
//
//  The Smart Inbox applier (S1-11) against a fake of the device RPCs (`InboxFakeServer`, which the store tests
//  share): exactly-once apply, undo by fingerprint, another account's rows, untimed date-only plans, duplicate
//  booking references, ambiguous personal trips, and the recipe JSON-LD parity vectors. SwiftData runs in
//  memory; nothing touches the network or the Keychain.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

// MARK: - Test helpers

extension InboxJSON: @retroactive ExpressibleByStringLiteral, @retroactive ExpressibleByIntegerLiteral, @retroactive ExpressibleByArrayLiteral,
                     @retroactive ExpressibleByDictionaryLiteral, @retroactive ExpressibleByBooleanLiteral, @retroactive ExpressibleByFloatLiteral {
    public init(floatLiteral value: Double) { self = .number(value) }
    public init(stringLiteral value: String) { self = .string(value) }
    public init(integerLiteral value: Int) { self = .number(Double(value)) }
    public init(booleanLiteral value: Bool) { self = .bool(value) }
    public init(arrayLiteral elements: InboxJSON...) { self = .array(elements) }
    public init(dictionaryLiteral elements: (String, InboxJSON)...) { self = .object(Dictionary(elements, uniquingKeysWith: { _, new in new })) }
}

/// The device RPCs, in memory: versions, states, leases and the import statuses that follow them (CONTRACT 11).
@MainActor
final class InboxFakeServer: InboxTransport {
    struct Action {
        var id: UUID, importID: UUID, kind: String, payload: InboxJSON
        var state: String, version = 1
        var claimDevice: UUID?, applied: [String: String]?, undoID: UUID?
        var seq = 0
    }
    struct Import { var id: UUID, itemID: UUID?, status: String, seq = 0 }

    var actions: [UUID: Action] = [:]
    var imports: [UUID: Import] = [:]
    private var clock = 0
    private(set) var calls: [(name: String, body: [String: Any])] = []
    /// One-shot failures by RPC name.
    var failures: [String: (status: Int, body: String)] = [:]
    var onCall: ((String) -> Void)?
    var registrations = 0
    var revoked: [String] = []

    var names: [String] { calls.map(\.name) }
    func count(_ name: String) -> Int { calls.filter { $0.name == name }.count }
    func bodies(_ name: String) -> [[String: Any]] { calls.filter { $0.name == name }.map(\.body) }

    private func tick() -> Int { clock += 1; return clock }

    @discardableResult
    func addImport(status: String = "queued", itemID: UUID? = nil) -> UUID {
        let id = UUID()
        imports[id] = Import(id: id, itemID: itemID, status: status, seq: tick())
        return id
    }

    @discardableResult
    func addAction(kind: String, payload: InboxJSON, state: String = "approved", importID: UUID? = nil) -> UUID {
        let importID = importID ?? addImport()
        let id = UUID()
        actions[id] = Action(id: id, importID: importID, kind: kind, payload: payload, state: state, seq: tick())
        refreshImport(importID)
        return id
    }

    func setState(_ id: UUID, _ state: String) {
        actions[id]?.state = state
        actions[id]?.version += 1
        actions[id]?.seq = tick()
        if let importID = actions[id]?.importID { refreshImport(importID) }
    }

    private func refreshImport(_ id: UUID) {
        let states = actions.values.filter { $0.importID == id }.map(\.state)
        let status: String
        if states.contains("proposed") { status = "needs_review" }
        else if states.contains("approved") || states.contains("applying") { status = "ready" }
        else if states.contains("applied") { status = "filed" }
        else if states.contains("undone") { status = "undone" }
        else if states.contains("dismissed") { status = "dismissed" }
        else { return }
        imports[id]?.status = status
        imports[id]?.seq = tick()
    }

    private var unresolved: Int {
        imports.values.filter { ["needs_review", "failed", "quota_held", "consent_held"].contains($0.status) }.count
    }

    private func importJSON(_ row: Import) -> [String: Any] {
        ["id": row.id.uuidString.lowercased(), "status": row.status, "kind": "text", "channel": "ios_share",
         "item_id": row.itemID.map { $0.uuidString.lowercased() } as Any, "captured_at": "2026-12-18T09:30:00Z",
         "created_at": "2026-12-18T09:30:00Z"]
    }

    private func actionJSON(_ a: Action) -> [String: Any] {
        ["id": a.id.uuidString.lowercased(), "import_id": a.importID.uuidString.lowercased(), "ordinal": 0, "kind": a.kind,
         "payload": a.payload.foundation, "state": a.state, "version": a.version,
         "claim_device": a.claimDevice.map { $0.uuidString.lowercased() } as Any,
         "applied_ids": a.applied.map { $0 as Any } ?? NSNull(), "undo_id": a.undoID.map { $0.uuidString.lowercased() } as Any,
         "created_at": "2026-12-18T09:30:00Z"]
    }

    private func answer(_ id: UUID) -> (status: Int, data: Data) {
        let a = actions[id]!
        let body: [String: Any] = ["action": actionJSON(a), "import": importJSON(imports[a.importID]!), "unresolved": unresolved]
        return (200, try! JSONSerialization.data(withJSONObject: body))
    }

    private func refusal(_ hint: String, details: [String: Any]? = nil, status: Int = 400) -> (status: Int, data: Data) {
        var body: [String: Any] = ["code": "P0001", "message": "refused", "hint": hint]
        if let details { body["details"] = String(data: try! JSONSerialization.data(withJSONObject: details), encoding: .utf8)! }
        return (status, try! JSONSerialization.data(withJSONObject: body))
    }

    private func uuid(_ body: [String: Any], _ key: String) -> UUID? { (body[key] as? String).flatMap(UUID.init(uuidString:)) }

    func rpc(_ name: String, _ body: [String: Any]) async throws -> (status: Int, data: Data) {
        calls.append((name, body))
        onCall?(name)
        if let failure = failures.removeValue(forKey: name) { return (failure.status, Data(failure.body.utf8)) }
        switch name {
        case "inbox_state":
            let since = (body["p_since"] as? String).flatMap(Int.init) ?? 0
            let limit = body["p_limit"] as? Int ?? 100
            let rows: [(seq: Int, imp: Import?, act: Action?)] =
                (imports.values.filter { $0.seq > since }.map { ($0.seq, $0 as Import?, nil as Action?) }
                 + actions.values.filter { $0.seq > since }.map { ($0.seq, nil as Import?, $0 as Action?) }).sorted { $0.seq < $1.seq }
            let page = Array(rows.prefix(limit))
            let cursor = page.last?.seq ?? since
            let object: [String: Any] = [
                "cursor": String(cursor), "more": rows.count > limit, "unresolved": unresolved, "counts": [:],
                "imports": page.compactMap { $0.imp.map(importJSON) }, "actions": page.compactMap { $0.act.map(actionJSON) },
                "server_time": "2026-12-18T09:30:00Z"]
            return (200, try JSONSerialization.data(withJSONObject: object))
        case "inbox_decide":
            guard let id = uuid(body, "p_action"), var a = actions[id] else { return refusal("not_found", status: 404) }
            guard body["p_version"] as? Int == a.version else { return refusal("stale_version", details: ["version": a.version, "state": a.state]) }
            switch body["p_decision"] as? String {
            case "confirm" where a.state == "proposed": a.state = "approved"
            case "correct" where a.state == "proposed" || a.state == "approved":
                a.state = "approved"
                if let payload = body["p_payload"] { a.payload = try JSONDecoder().decode(InboxJSON.self, from: JSONSerialization.data(withJSONObject: payload)) }
            case "dismiss" where a.state == "proposed" || a.state == "approved": a.state = "dismissed"
            case "needs_review" where a.state == "approved": a.state = "proposed"
            default: return refusal("invalid_state", details: ["state": a.state])
            }
            a.version += 1; a.seq = tick(); actions[id] = a
            refreshImport(a.importID)
            return answer(id)
        case "inbox_claim_apply":
            guard let id = uuid(body, "p_action"), var a = actions[id] else { return refusal("not_found", status: 404) }
            let device = uuid(body, "p_device")
            switch a.state {
            case "approved": a.state = "applying"; a.claimDevice = device; a.version += 1; a.seq = tick()
            case "applying" where a.claimDevice == device: break
            case "applying": return refusal("claimed", details: ["claim_device": a.claimDevice!.uuidString.lowercased()])
            case "applied": return refusal("already_applied")
            default: return refusal("invalid_state", details: ["state": a.state])
            }
            actions[id] = a
            refreshImport(a.importID)
            return answer(id)
        case "inbox_ack_applied":
            guard let id = uuid(body, "p_action"), var a = actions[id] else { return refusal("not_found", status: 404) }
            if a.state == "applied" || a.state == "undone" { return answer(id) }
            guard a.state == "applying", a.claimDevice == uuid(body, "p_device") else { return refusal("claimed") }
            a.state = "applied"; a.claimDevice = nil; a.applied = (body["p_applied"] as? [String: String]) ?? [:]
            a.version += 1; a.seq = tick(); actions[id] = a
            refreshImport(a.importID)
            return answer(id)
        case "inbox_undo":
            guard let id = uuid(body, "p_action"), var a = actions[id] else { return refusal("not_found", status: 404) }
            guard body["p_version"] as? Int == a.version else { return refusal("stale_version", details: ["version": a.version, "state": a.state]) }
            guard a.state == "applied" else { return refusal("invalid_state", details: ["state": a.state]) }
            a.state = "undone"; a.undoID = UUID(); a.version += 1; a.seq = tick(); actions[id] = a
            refreshImport(a.importID)
            return answer(id)
        case "inbox_register_capture_key":
            registrations += 1
            let keyID = UUID().uuidString.lowercased()
            let secret = String(repeating: "ab", count: 32)
            let object: [String: Any] = ["key_id": keyID, "secret": secret, "token": "\(keyID).\(secret)", "expires_at": "2027-12-18T00:00:00Z"]
            return (200, try JSONSerialization.data(withJSONObject: object))
        case "inbox_revoke_capture_key":
            revoked.append((body["p_key"] as? String) ?? "")
            return (200, Data(#"{"key_id":"x","revoked_at":"2026-12-18T00:00:00Z"}"#.utf8))
        default:
            return (404, Data(#"{"code":"PGRST202"}"#.utf8))
        }
    }
}

/// A person's phone: an in-memory SwiftData store, an applier on it, a fake server, an account.
@MainActor
final class InboxPhone {
    let container: ModelContainer
    let context: ModelContext
    let server = InboxFakeServer()
    let defaults: UserDefaults
    var account = "alice"
    let device = UUID()
    private(set) var applier: InboxApplier!

    init() throws {
        container = try ModelContainer(for: ClearList.self, ListItem.self, Receipt.self, ReceiptItem.self, Recipe.self,
                                       AppliedInboxOperation.self,
                                       configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        context = ModelContext(container)
        defaults = UserDefaults(suiteName: "inbox-tests-\(UUID().uuidString)")!
        applier = InboxApplier(api: InboxAPI(transport: server), scope: { [unowned self] in account }, deviceID: { [device] in device },
                               context: { [context] in context }, defaults: defaults)
    }

    /// The server's row for `id`, stamped as the store would stamp it.
    func row(_ id: UUID, scope: String? = nil) throws -> InboxActionRow {
        let a = server.actions[id]!
        let wire: [String: Any] = [
            "id": a.id.uuidString.lowercased(), "import_id": a.importID.uuidString.lowercased(), "kind": a.kind,
            "payload": a.payload.foundation, "state": a.state, "version": a.version,
            "claim_device": a.claimDevice.map { $0.uuidString.lowercased() } as Any,
            "applied_ids": a.applied.map { $0 as Any } ?? NSNull(), "undo_id": a.undoID.map { $0.uuidString.lowercased() } as Any]
        var row = try JSONDecoder().decode(InboxActionRow.self, from: JSONSerialization.data(withJSONObject: wire))
        row.accountScope = scope ?? account
        return row
    }

    func all<T: PersistentModel>(_ type: T.Type) -> [T] { (try? context.fetch(FetchDescriptor<T>())) ?? [] }

    /// A personal trip with dates and a place, as a person would have made it.
    @discardableResult
    func makeTrip(_ name: String, place: String?, from first: String, to last: String, plan: (name: String, ref: String)? = nil) -> ClearList {
        let trip = TripTreeEdits.newTrip(named: name, in: context)
        trip.backupAccountScope = account
        let zone = TimeZone.autoupdatingCurrent
        trip.eventDate = TripTime.noon(day: first, zone: zone)
        trip.eventEndDate = last > first ? TripTime.noon(day: last, zone: zone) : nil
        trip.eventPlace = place
        if let plan {
            let item = ListItem(name: plan.name, sortOrder: trip.nextSortOrder)
            item.bookingRef = plan.ref
            context.insert(item)
            trip.items.append(item)
        }
        try? context.save()
        return trip
    }
}

private func uuidString(_ id: UUID = UUID()) -> InboxJSON { .string(id.uuidString.lowercased()) }

private struct TripFixture {
    var tripID = UUID()
    var planIDs: [UUID]
    var payload: InboxJSON
}

private func tripAction(plans: [InboxJSON], newTrip: InboxJSON? = ["title": "Lisbon", "destination": "Lisbon", "start_date": "2026-12-20", "end_date": "2026-12-23"]) -> TripFixture {
    let planIDs = plans.map { _ in UUID() }
    var ids: [String: InboxJSON] = ["plans": .array(planIDs.map { uuidString($0) })]
    var object: [String: InboxJSON] = ["plans": .array(plans)]
    let fixture = TripFixture(planIDs: planIDs, payload: .null)
    if let newTrip { ids["trip"] = uuidString(fixture.tripID); object["new_trip"] = newTrip }
    object["new_ids"] = .object(ids)
    return TripFixture(tripID: fixture.tripID, planIDs: planIDs, payload: .object(object))
}

private let flightPlan: InboxJSON = ["kind": "flight", "title": "BA 501 to Lisbon", "starts_at": "2026-12-20T09:30:00+00:00",
                                      "ends_at": "2026-12-20T12:45:00+00:00", "place": "Heathrow", "reference": "QX7RTZ"]
private let hotelPlan: InboxJSON = ["kind": "hotel", "title": "Hotel Avenida", "start_date": "2026-12-20", "end_date": "2026-12-23",
                                     "place": "Lisbon", "reference": "HTL-99"]

// MARK: - Tests

@MainActor
@Suite struct InboxApplierTests {
    @Test func aSecondApplyIsANoOp() async throws {
        let phone = try InboxPhone()
        let fixture = tripAction(plans: [flightPlan, hotelPlan])
        let id = phone.server.addAction(kind: "trip.add_plans", payload: fixture.payload)
        let row = try phone.row(id)

        let first = await phone.applier.apply(row)
        guard case .applied(let created, _, let acknowledged, _) = first.outcome else { Issue.record("not applied: \(first.outcome)"); return }
        #expect(created == 3 && acknowledged)  // the trip and two plans
        #expect(phone.all(ListItem.self).count == 2 && phone.all(ClearList.self).count == 1)
        #expect(phone.server.actions[id]?.state == "applied")
        #expect(Set(phone.server.actions[id]?.applied?.keys.map { $0 } ?? []) == Set(([fixture.tripID] + fixture.planIDs).map { $0.uuidString.lowercased() }))
        #expect(phone.applier.hasMarker(id, scope: "alice"))

        // The same row again (a stale poll, a second foreground): nothing is written.
        let second = await phone.applier.apply(row)
        #expect(second.outcome == .alreadyApplied)
        #expect(phone.all(ListItem.self).count == 2 && phone.all(ClearList.self).count == 1)
        #expect(phone.all(AppliedInboxOperation.self).count == 1)
    }

    @Test func aLostAckIsSentLaterWithoutWritingAgain() async throws {
        let phone = try InboxPhone()
        let id = phone.server.addAction(kind: "list.add_link", payload: ["new_ids": ["item": uuidString()], "url": "https://example.com/a", "title": "A page"])
        let row = try phone.row(id)
        phone.server.failures["inbox_ack_applied"] = (503, "{}")
        let first = await phone.applier.apply(row)
        guard case .applied(_, _, let acknowledged, _) = first.outcome else { Issue.record("not applied"); return }
        #expect(!acknowledged)
        #expect(phone.server.actions[id]?.state == "applying")
        #expect(InboxPendingAcks(defaults: phone.defaults, scope: "alice").applied(for: id)?.count == 1)

        let again = await phone.applier.apply(try phone.row(id))
        #expect(again.outcome == .alreadyApplied)
        #expect(phone.server.actions[id]?.state == "applied")
        #expect(phone.server.actions[id]?.applied?.count == 1)  // the saved map, not `{}`
        #expect(phone.all(ListItem.self).count == 1)
        #expect(InboxPendingAcks(defaults: phone.defaults, scope: "alice").applied(for: id) == nil)
    }

    @Test func anUndoKeepsRecordsThePersonEdited() async throws {
        let phone = try InboxPhone()
        let fixture = tripAction(plans: [flightPlan, hotelPlan])
        let id = phone.server.addAction(kind: "trip.add_plans", payload: fixture.payload)
        _ = await phone.applier.apply(try phone.row(id))
        let edited = try #require(phone.all(ListItem.self).first { $0.id == fixture.planIDs[0] })
        edited.name = "BA 501 (moved to the evening)"
        try phone.context.save()

        // The server records the intent; this device compensates.
        let reply = try await InboxAPI(transport: phone.server).undo(action: id, version: phone.server.actions[id]!.version)
        #expect(reply.action.state == "undone")
        var undone = try phone.row(id)
        undone.state = "undone"
        let report = try #require(phone.applier.compensate(undone))

        #expect(report.kept.contains(fixture.planIDs[0]))
        #expect(report.removed.contains(fixture.planIDs[1]))
        // The trip still holds the edited plan, so it stays too.
        #expect(report.kept.contains(fixture.tripID))
        #expect(phone.all(ListItem.self).map(\.id) == [fixture.planIDs[0]])
        #expect(phone.all(ClearList.self).count == 1)
        #expect(phone.applier.hasMarker(try #require(undone.undoID), scope: "alice"))
        // Compensating twice does nothing more.
        #expect(phone.applier.compensate(undone) == nil)
    }

    @Test func anUndoRemovesWhatIsUnchanged() async throws {
        let phone = try InboxPhone()
        let fixture = tripAction(plans: [flightPlan])
        let id = phone.server.addAction(kind: "trip.add_plans", payload: fixture.payload)
        _ = await phone.applier.apply(try phone.row(id))
        _ = try await InboxAPI(transport: phone.server).undo(action: id, version: phone.server.actions[id]!.version)
        let report = try #require(phone.applier.compensate(try phone.row(id)))
        #expect(report.kept.isEmpty && report.removed.count == 2)
        #expect(phone.all(ListItem.self).isEmpty && phone.all(ClearList.self).isEmpty)
    }

    @Test func anotherAccountsActionsAreIgnored() async throws {
        let phone = try InboxPhone()
        let id = phone.server.addAction(kind: "list.add_link", payload: ["new_ids": ["item": uuidString()], "url": "https://example.com/a"])
        let foreign = try phone.row(id, scope: "bob")
        let results = await phone.applier.process([foreign])
        #expect(results.map(\.outcome) == [.ignored(.otherAccount)])
        #expect(phone.server.calls.isEmpty)
        #expect(phone.all(ListItem.self).isEmpty && phone.all(AppliedInboxOperation.self).isEmpty)
        let direct = await phone.applier.apply(foreign)
        #expect(direct.outcome == .ignored(.otherAccount))
        // Signed out: nothing applies for anyone.
        phone.account = "guest"
        let signedOut = await phone.applier.apply(try phone.row(id, scope: "guest"))
        #expect(signedOut.outcome == .ignored(.otherAccount))
        #expect(phone.server.calls.isEmpty)
    }

    @Test func aMarkerIsPerAccount() async throws {
        let phone = try InboxPhone()
        let id = phone.server.addAction(kind: "list.add_link", payload: ["new_ids": ["item": uuidString()], "url": "https://example.com/a"])
        _ = await phone.applier.apply(try phone.row(id))
        #expect(phone.applier.hasMarker(id, scope: "alice") && !phone.applier.hasMarker(id, scope: "bob"))
    }

    @Test func aDateOnlyPlanStaysUntimed() async throws {
        let phone = try InboxPhone()
        let fixture = tripAction(plans: [hotelPlan])
        let id = phone.server.addAction(kind: "trip.add_plans", payload: fixture.payload)
        _ = await phone.applier.apply(try phone.row(id))
        let plan = try #require(phone.all(ListItem.self).first)
        #expect(plan.startAt == nil && plan.endAt == nil)
        #expect(plan.dayDate == "2026-12-20")
        #expect(plan.bookingRef == "HTL-99")
        #expect(plan.id == fixture.planIDs[0])
        let trip = try #require(phone.all(ClearList.self).first)
        #expect(trip.id == fixture.tripID && trip.isItinerary && trip.name == "Lisbon")
        #expect(trip.eventDate != nil && trip.eventPlace == "Lisbon")
    }

    @Test func aTimedPlanKeepsItsInstantAndDay() async throws {
        let phone = try InboxPhone()
        let id = phone.server.addAction(kind: "trip.add_plans", payload: tripAction(plans: [flightPlan]).payload)
        _ = await phone.applier.apply(try phone.row(id))
        let plan = try #require(phone.all(ListItem.self).first)
        #expect(plan.startAt == ISO8601DateFormatter().date(from: "2026-12-20T09:30:00Z"))
        #expect(plan.endAt == ISO8601DateFormatter().date(from: "2026-12-20T12:45:00Z"))
        #expect(plan.dayDate != nil)
    }

    @Test func aDuplicateBookingReferenceIsSkipped() async throws {
        let phone = try InboxPhone()
        phone.makeTrip("Portugal", place: "Lisbon", from: "2026-12-19", to: "2026-12-24", plan: ("BA 501", "qx7 rtz"))
        let fixture = tripAction(plans: [flightPlan])
        let id = phone.server.addAction(kind: "trip.add_plans", payload: fixture.payload)
        let result = await phone.applier.apply(try phone.row(id))
        guard case .applied(let created, let skipped, let acknowledged, _) = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(created == 0 && skipped == 1 && acknowledged)
        #expect(phone.all(ListItem.self).count == 1 && phone.all(ClearList.self).count == 1)
        #expect(phone.server.actions[id]?.state == "applied" && phone.server.actions[id]?.applied == [:])
    }

    @Test func oneClearMatchingTripIsUsed() async throws {
        let phone = try InboxPhone()
        let trip = phone.makeTrip("Lisbon break", place: "Lisbon, Portugal", from: "2026-12-19", to: "2026-12-24")
        phone.makeTrip("Paris", place: "Paris", from: "2026-12-19", to: "2026-12-24")
        let fixture = tripAction(plans: [flightPlan, hotelPlan])
        let id = phone.server.addAction(kind: "trip.add_plans", payload: fixture.payload)
        _ = await phone.applier.apply(try phone.row(id))
        #expect(phone.all(ClearList.self).count == 2)
        #expect(trip.items.count == 2)
        // The trip was not created, so it is not among the records the apply inserted.
        #expect(phone.server.actions[id]?.applied?.keys.contains(fixture.tripID.uuidString.lowercased()) == false)
    }

    @Test func aReferenceMatchBeatsDates() async throws {
        let phone = try InboxPhone()
        let holder = phone.makeTrip("Elsewhere", place: nil, from: "2027-03-01", to: "2027-03-05", plan: ("Booked flight", "QX7RTZ"))
        phone.makeTrip("Lisbon", place: "Lisbon", from: "2026-12-19", to: "2026-12-24")
        let fixture = tripAction(plans: [flightPlan, hotelPlan])
        let id = phone.server.addAction(kind: "trip.add_plans", payload: fixture.payload)
        _ = await phone.applier.apply(try phone.row(id))
        // The flight is a duplicate; the hotel joins the trip that holds the flight's reference.
        #expect(holder.items.count == 2)
        #expect(phone.all(ClearList.self).count == 2)
    }

    @Test func severalMatchingPersonalTripsGoToReviewWithoutGuessing() async throws {
        let phone = try InboxPhone()
        phone.makeTrip("Lisbon weekend", place: "Lisbon", from: "2026-12-19", to: "2026-12-22")
        phone.makeTrip("Lisbon with family", place: "Lisbon", from: "2026-12-21", to: "2026-12-28")
        let fixture = tripAction(plans: [flightPlan])
        let id = phone.server.addAction(kind: "trip.add_plans", payload: fixture.payload)
        let result = await phone.applier.apply(try phone.row(id))
        #expect(result.outcome == .sentToReview)
        #expect(phone.server.names == ["inbox_decide"])
        #expect(phone.server.bodies("inbox_decide").first?["p_decision"] as? String == "needs_review")
        #expect(phone.server.actions[id]?.state == "proposed")
        #expect(phone.all(ListItem.self).isEmpty && phone.all(ClearList.self).count == 2)
        #expect(phone.all(AppliedInboxOperation.self).isEmpty)
    }

    @Test func aSharedTripIsNeverAMatch() async throws {
        let phone = try InboxPhone()
        let shared = phone.makeTrip("Lisbon", place: "Lisbon", from: "2026-12-19", to: "2026-12-24")
        shared.isSharedRemotely = true
        try phone.context.save()
        let id = phone.server.addAction(kind: "trip.add_plans", payload: tripAction(plans: [flightPlan]).payload)
        _ = await phone.applier.apply(try phone.row(id))
        #expect(shared.items.isEmpty)
        #expect(phone.all(ClearList.self).count == 2)  // a private trip was made
    }

    @Test func receiptCreateWritesOneReceiptWithItsLines() async throws {
        let phone = try InboxPhone()
        let receiptID = UUID(), lines = [UUID(), UUID()]
        let payload: InboxJSON = ["new_ids": ["receipt": uuidString(receiptID), "items": .array(lines.map { uuidString($0) })],
                                   "merchant": "Corner Shop", "purchased_on": "2026-12-17", "currency": "GBP", "total_minor": 650,
                                   "items": [["name": "Milk", "quantity": 2, "total_minor": 300], ["name": "Bread", "total_minor": 350]]]
        let id = phone.server.addAction(kind: "receipt.create", payload: payload)
        _ = await phone.applier.apply(try phone.row(id))
        let receipt = try #require(phone.all(Receipt.self).first)
        #expect(receipt.id == receiptID && receipt.storeName == "Corner Shop" && receipt.currency == "GBP")
        #expect(abs(receipt.total - 6.5) < 0.0001)
        #expect(receipt.uniqueItems.count == 2 && Set(receipt.uniqueItems.map(\.id)) == Set(lines))
        let milk = try #require(receipt.uniqueItems.first { $0.name == "Milk" })
        #expect(milk.quantity == 2 && abs(milk.unitPrice - 1.5) < 0.0001)
        _ = await phone.applier.apply(try phone.row(id))
        #expect(phone.all(Receipt.self).count == 1 && phone.all(ReceiptItem.self).count == 2)
    }

    @Test func recipeCreateRemarksSuggestionsAgainstTheActualLists() async throws {
        let phone = try InboxPhone()
        let groceries = ClearList(name: "Groceries")
        AccountDataMigration.bindNewPersonalList(groceries)
        phone.context.insert(groceries)
        let milk = ListItem(name: "Milk")
        phone.context.insert(milk)
        groceries.items.append(milk)
        let bought = ListItem(name: "Flour", isChecked: true)
        phone.context.insert(bought)
        groceries.items.append(bought)
        try phone.context.save()
        let recipeID = UUID()
        // The server's marks are only a hint: it said flour is on a list and milk is not.
        let payload: InboxJSON = ["new_ids": ["recipe": uuidString(recipeID)], "title": "Pancakes", "source_url": "https://recipes.example/pancakes",
                                   "servings": 4, "ingredients": ["200g flour", "300ml milk"], "steps": ["Whisk.", "Fry."],
                                   "suggested_items": [["name": "Flour", "status": "on_list"], ["name": "milk", "status": "not_on_list"],
                                                       ["name": "Eggs", "status": "not_on_list"]]]
        let id = phone.server.addAction(kind: "recipe.create", payload: payload)
        let result = await phone.applier.apply(try phone.row(id))
        guard case .applied(_, _, _, let suggestions) = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(suggestions == [InboxSuggestedItem(name: "Flour", status: .notOnList), InboxSuggestedItem(name: "milk", status: .onList),
                                InboxSuggestedItem(name: "Eggs", status: .notOnList)])
        let recipe = try #require(phone.all(Recipe.self).first)
        #expect(recipe.id == recipeID && recipe.name == "Pancakes" && recipe.servings == "4")
        #expect(recipe.sourceURL == "https://recipes.example/pancakes")
        // Nothing was added to any list.
        #expect(groceries.items.count == 2)
    }

    @Test func aRecipeWithTheSameSourceIsNotImportedTwice() async throws {
        let phone = try InboxPhone()
        let existing = Recipe(name: "Pancakes", sourceURL: "https://recipes.example/pancakes/", ingredients: ["flour"])
        phone.context.insert(existing)
        try phone.context.save()
        let payload: InboxJSON = ["new_ids": ["recipe": uuidString()], "title": "Pancakes again", "source_url": "https://recipes.example/pancakes",
                                   "ingredients": ["flour"], "steps": []]
        let id = phone.server.addAction(kind: "recipe.create", payload: payload)
        let result = await phone.applier.apply(try phone.row(id))
        guard case .applied(let created, let skipped, _, _) = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(created == 0 && skipped == 1 && phone.all(Recipe.self).count == 1)
    }

    @Test func listAddLinkUsesTheHintedListElseSavedLinks() async throws {
        let phone = try InboxPhone()
        let ideas = ClearList(name: "Gift Ideas")
        AccountDataMigration.bindNewPersonalList(ideas)
        phone.context.insert(ideas)
        try phone.context.save()
        let hinted: InboxJSON = ["new_ids": ["item": uuidString()], "url": "https://example.com/mug", "title": "A mug", "list_hint": "gift ideas"]
        let plain: InboxJSON = ["new_ids": ["item": uuidString()], "url": "https://example.com/other"]
        _ = await phone.applier.apply(try phone.row(phone.server.addAction(kind: "list.add_link", payload: hinted)))
        _ = await phone.applier.apply(try phone.row(phone.server.addAction(kind: "list.add_link", payload: plain)))
        #expect(ideas.items.map(\.name) == ["A mug"] && ideas.items.first?.link == "https://example.com/mug")
        let saved = try #require(phone.all(ClearList.self).first { $0.name == InboxApplier.savedLinksName })
        #expect(saved.items.map(\.name) == ["example.com"])
    }

    @Test func typedDraftsAreNeverApplied() async throws {
        let phone = try InboxPhone()
        for kind in ["budget.expense", "place.save", "expense.create"] {
            let id = phone.server.addAction(kind: kind, payload: ["anything": true])
            let result = await phone.applier.apply(try phone.row(id))
            #expect(result.outcome == .ignored(.notApplicable))
        }
        #expect(phone.server.calls.isEmpty && phone.all(AppliedInboxOperation.self).isEmpty)
    }

    @Test func aProposalIsNotApplied() async throws {
        let phone = try InboxPhone()
        let id = phone.server.addAction(kind: "list.add_link", payload: ["new_ids": ["item": uuidString()], "url": "https://example.com/a"], state: "proposed")
        let result = await phone.applier.apply(try phone.row(id))
        #expect(result.outcome == .ignored(.notApproved) && phone.server.calls.isEmpty)
    }

    @Test func aBadPayloadIsRefusedBeforeAnyClaim() async throws {
        let phone = try InboxPhone()
        // A plan with a time and a date for the same end.
        let bad: InboxJSON = ["new_ids": ["plans": [uuidString()]], "plans": [["kind": "hotel", "title": "X", "starts_at": "2026-12-20T09:00:00Z", "start_date": "2026-12-20"]]]
        let id = phone.server.addAction(kind: "trip.add_plans", payload: bad)
        let result = await phone.applier.apply(try phone.row(id))
        guard case .invalidPayload = result.outcome else { Issue.record("\(result.outcome)"); return }
        #expect(phone.server.calls.isEmpty)
    }

    @Test func fingerprintsFitTheContract() {
        let fingerprint = InboxFingerprint.make(["a", "b"])
        #expect(fingerprint.count <= 128 && fingerprint.hasPrefix("i1:"))
        #expect(fingerprint.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || ":+/=_.-".contains($0)) })
        #expect(fingerprint == InboxFingerprint.make(["a", "b"]) && fingerprint != InboxFingerprint.make(["a", "c"]))
    }

    // MARK: Payload reading

    @Test func payloadReaderMatchesTheContractRules() throws {
        let ok = tripAction(plans: [flightPlan, hotelPlan]).payload
        let trip = try InboxPayloads.trip(ok)
        #expect(trip.plans.count == 2 && trip.newTrip?.title == "Lisbon" && trip.plans[1].startsAt == nil)
        #expect(InboxPayloads.isValidDay("2028-02-29") && !InboxPayloads.isValidDay("2027-02-29") && !InboxPayloads.isValidDay("2026-12-1"))
        // new_trip without new_ids.trip.
        var broken = try #require(ok.object)
        broken["new_ids"] = ["plans": ok["new_ids"]?["plans"] ?? .null]
        #expect(throws: InboxPayloadError.self) { try InboxPayloads.trip(.object(broken)) }
        #expect(throws: InboxPayloadError.self) { try InboxPayloads.link(["new_ids": ["item": uuidString()], "url": "ftp://example.com"]) }
        #expect(throws: InboxPayloadError.self) {
            try InboxPayloads.recipe(["new_ids": ["recipe": uuidString()], "title": "T", "servings": 2.5, "ingredients": [], "steps": []])
        }
    }
}

// MARK: - Recipe JSON-LD parity with the server

private final class RecipeVectorsBundleToken {}

@MainActor
@Suite struct InboxRecipeParityTests {
    /// `RecipeJsonLdVectors.json` is an identical copy of `supabase/tests/recipe-jsonld-vectors.json`.
    private static let vectors: [String: Any] = {
        let url = Bundle(for: RecipeVectorsBundleToken.self).url(forResource: "RecipeJsonLdVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("RecipeJsonLdVectors.json")
        do { return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any] }
        catch { fatalError("RecipeJsonLdVectors.json: \(error)") }
    }()

    private func json(_ value: Any) -> String {
        String(data: try! JSONSerialization.data(withJSONObject: value, options: [.fragmentsAllowed, .sortedKeys]), encoding: .utf8)!
    }

    @Test func theImporterReadsEverySharedVectorAsTheServerDoes() throws {
        let source = Self.vectors["source_url"] as! String
        let cases = Self.vectors["cases"] as! [[String: Any]]
        #expect(cases.count >= 15)
        for c in cases {
            let name = c["name"] as! String
            let parsed = RecipeImportService.parseRecipeFromJSONLD(json(c["block"]!), sourceURL: source)
            guard let expect = c["expect"] as? [String: Any] else {
                #expect(parsed == nil, "\(name)")
                continue
            }
            let got = try #require(parsed, "\(name)")
            #expect(got.name == expect["name"] as? String, "\(name): name")
            #expect(got.imageURL == expect["imageURL"] as? String, "\(name): imageURL")
            #expect(got.servings == expect["servings"] as? String, "\(name): servings")
            #expect(got.prepTime == expect["prepTime"] as? String, "\(name): prepTime")
            #expect(got.cookTime == expect["cookTime"] as? String, "\(name): cookTime")
            #expect(got.ingredients == expect["ingredients"] as? [String], "\(name): ingredients")
            #expect(got.instructions == expect["instructions"] as? [String], "\(name): instructions")
            #expect(got.sourceURL == source, "\(name): sourceURL")
        }
    }

    @Test func textsThatAreNotJSONAreNothing() {
        let source = Self.vectors["source_url"] as! String
        for c in Self.vectors["texts"] as! [[String: Any]] {
            #expect(RecipeImportService.parseRecipeFromJSONLD(c["json"] as! String, sourceURL: source) == nil, "\(String(describing: c["name"] ?? ""))")
        }
    }

    @Test func durationsFollowTheSharedVectors() {
        for d in Self.vectors["durations"] as! [[String: Any]] {
            #expect(RecipeImportService.formatISODuration(d["in"] as? String) == d["out"] as? String, "\(String(describing: d["in"]))")
        }
    }
}
