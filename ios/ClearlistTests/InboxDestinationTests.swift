//
//  InboxDestinationTests.swift
//  ClearlistTests
//
//  Choosing where a Smart Inbox item is saved (ClearList V2; API_CONTRACT §15) against a fake of the choice RPCs:
//  lenient decoding, the fall back to `inbox_state`, filing into each kind of destination, the release reasons, a
//  double tap, a kill between filing and acknowledging, another account and device, and what is learned. SwiftData
//  runs in memory; nothing touches the network.
//

import Foundation
import SwiftData
import Testing
@testable import Clearlist

/// The choice RPCs in memory: one item per action, with the states, claims and answers of §15.
@MainActor
final class ChoiceServer: InboxTransport {
    struct Row {
        var id = UUID(), importID = UUID()
        var kind: String, payload: InboxJSON
        var apply: InboxJSON?
        var details: InboxJSON?
        var match: InboxJSON?
        var state = "proposed", version = 1
        var claimDevice: UUID?
        var destination: [String: Any]?
        var askedAgain: [String: Any]?
        var applied: [String: String]?
        var outcome: String?
        var undoID: UUID?
    }

    var rows: [UUID: Row] = [:]
    var destinationsOn = true
    var missing = false
    /// The server has `inbox_mark_reviewed` (20261231100000).
    var reviews = true
    /// A correction is approved and then claimed and applied by the device, not only closed.
    var applies = false
    private(set) var calls: [(name: String, body: [String: Any])] = []
    var failures: [String: Error] = [:]
    var onCall: ((String) -> Void)?
    var levels: [[String: Any]] = [["type": "travel", "level": NSNull(), "can_file": true]]

    func count(_ name: String) -> Int { calls.filter { $0.name == name }.count }
    func body(_ name: String) -> [String: Any]? { calls.last { $0.name == name }?.body }

    @discardableResult
    func add(_ kind: String, _ payload: InboxJSON, apply: InboxJSON? = nil, details: InboxJSON? = nil, match: InboxJSON? = nil) -> UUID {
        let row = Row(kind: kind, payload: payload, apply: apply, details: details, match: match)
        rows[row.id] = row
        return row.id
    }

    private static func json(_ value: Any) -> InboxJSON? {
        guard JSONSerialization.isValidJSONObject(value), let data = try? JSONSerialization.data(withJSONObject: value) else { return nil }
        return try? JSONDecoder().decode(InboxJSON.self, from: data)
    }

    /// When each row last changed, one second after another.
    private var stamps: [UUID: (version: String, at: Int)] = [:]
    private func updated(_ r: Row) -> String {
        let version = "\(r.state) \(r.version)"
        if stamps[r.id]?.version != version { stamps[r.id] = (version, stamps.values.map(\.at).max().map { $0 + 1 } ?? Int(Date().timeIntervalSince1970) - 600) }
        return Date(timeIntervalSince1970: TimeInterval(stamps[r.id]!.at)).ISO8601Format()
    }

    private func action(_ r: Row) -> [String: Any] {
        ["updated_at": updated(r), "id": lower(r.id), "import_id": lower(r.importID), "kind": r.kind, "payload": r.payload.foundation,
         "state": r.state, "version": r.version, "claim_device": r.claimDevice.map(lower) as Any? ?? NSNull(),
         "applied_ids": r.applied as Any? ?? NSNull(), "undo_id": r.undoID.map(lower) as Any? ?? NSNull(),
         "apply": (r.apply ?? ["kind": .string(r.kind), "payload": r.payload]).foundation,
         "destination": r.destination.map { d in d.merging(["calendar_outcome": r.outcome as Any? ?? NSNull()]) { _, new in new } } as Any? ?? NSNull(),
         "match": r.match?.foundation ?? NSNull(),
         "asked_again": r.askedAgain as Any? ?? NSNull(), "new_field": ["x": 1]]
    }

    private func item(_ r: Row) -> [String: Any] {
        let status = ["proposed": "needs_review", "applying": "ready", "applied": "filed"][r.state] ?? r.state
        return ["id": lower(r.importID), "status": status, "kind": "text", "channel": "ios_share",
                "captured_at": "2026-12-18T09:30:00Z", "details": r.details?.foundation ?? NSNull(), "booking": NSNull()]
    }

    private func ok(_ object: Any) -> (status: Int, data: Data) { (200, try! JSONSerialization.data(withJSONObject: object)) }
    private func answer(_ id: UUID) -> (status: Int, data: Data) {
        ok(["action": action(rows[id]!), "import": item(rows[id]!), "unresolved": 0])
    }
    private func refuse(_ hint: String, _ details: String? = nil) -> (status: Int, data: Data) {
        (400, try! JSONSerialization.data(withJSONObject: ["code": "P0001", "hint": hint, "details": details as Any? ?? NSNull()]))
    }

    private func page(_ extra: [String: Any]) -> (status: Int, data: Data) {
        ok(["cursor": "1", "more": false, "unresolved": 0, "counts": [:] as [String: Int],
            "imports": rows.values.map(item), "actions": rows.values.map(action)].merging(extra) { _, new in new })
    }

    func askAgain(_ id: UUID, _ reason: String) {
        var r = rows[id]!
        r.askedAgain = (r.destination ?? [:]).merging(["reason": reason]) { _, new in new }
        r.destination = nil
        r.state = "proposed"
        r.claimDevice = nil
        r.version += 1
        rows[id] = r
    }

    func rpc(_ name: String, _ body: [String: Any]) async throws -> (status: Int, data: Data) {
        calls.append((name, body))
        onCall?(name)
        if let failure = failures.removeValue(forKey: name) { throw failure }
        let id = (body["p_action"] as? String).flatMap(UUID.init(uuidString:))
        let device = (body["p_device"] as? String).flatMap(UUID.init(uuidString:))
        switch name {
        case "inbox_state_v2":
            if missing { return (404, Data(#"{"code":"PGRST202"}"#.utf8)) }
            return page(["v": 2, "destinations": destinationsOn])
        case "inbox_state": return page([:])
        case "inbox_autonomy": return ok(levels)
        case "inbox_choose":
            guard let id, var r = rows[id] else { return refuse("not_found") }
            let wanted = body["p_destination"] as! [String: Any]
            if r.claimDevice == device, r.state == "applying" || r.state == "applied" { return answer(id) }
            guard r.version == body["p_version"] as? Int else { return refuse("stale_version") }
            // As the server: a choice with corrections is a `correct` of the action, then the choice.
            if let corrected = body["p_payload"].flatMap(Self.json) { (r.payload, r.apply) = (corrected, nil) }
            r.destination = wanted.merging(["shared": false, "checked": false]) { _, new in new }
            r.askedAgain = nil
            r.state = "applying"
            r.claimDevice = device
            r.version += 1
            rows[id] = r
            return answer(id)
        case "inbox_resume":
            guard let id, rows[id]?.state == "applying" else { return refuse("not_chosen") }
            rows[id]?.claimDevice = device
            return answer(id)
        case "inbox_release":
            guard let id, rows[id] != nil else { return refuse("not_found") }
            askAgain(id, body["p_reason"] as! String)
            return answer(id)
        case "inbox_ack_choice":
            guard let id, var r = rows[id], r.destination != nil else { return refuse("not_chosen") }
            let calendar = body["p_calendar"] as? String
            if calendar == "cancelled", r.destination?["kind"] is NSNull {
                askAgain(id, "cancelled")
                return answer(id)
            }
            r.state = "applied"
            if let applied = body["p_applied"] as? [String: String] { r.applied = applied }
            if let calendar { r.outcome = calendar }
            r.claimDevice = nil
            r.version += 1
            rows[id] = r
            return answer(id)
        case "inbox_decide" where applies && ["confirm", "correct"].contains(body["p_decision"] as? String):
            guard let id, var r = rows[id] else { return refuse("not_found") }
            guard r.version == body["p_version"] as? Int else { return refuse("stale_version") }
            r.payload = body["p_payload"].flatMap(Self.json) ?? r.payload
            r.state = "approved"
            r.version += 1
            rows[id] = r
            return answer(id)
        case "inbox_claim_apply" where applies:
            guard let id, rows[id] != nil else { return refuse("not_found") }
            rows[id]?.state = "applying"
            rows[id]?.claimDevice = device
            rows[id]?.version += 1
            return answer(id)
        case "inbox_ack_applied" where applies:
            guard let id, rows[id] != nil else { return refuse("not_found") }
            rows[id]?.state = "applied"
            rows[id]?.applied = body["p_applied"] as? [String: String]
            rows[id]?.claimDevice = nil
            rows[id]?.version += 1
            return answer(id)
        case "inbox_mark_reviewed" where reviews, "inbox_decide":
            guard let id, var r = rows[id] else { return refuse("not_found") }
            guard r.version == body["p_version"] as? Int else { return refuse("stale_version") }
            guard r.state == "proposed" else { return refuse("invalid_state") }
            r.state = "dismissed"
            r.version += 1
            rows[id] = r
            return answer(id)
        case "inbox_undo":
            guard let id, rows[id]?.state == "applied" else { return refuse("invalid_state") }
            rows[id]?.state = "undone"
            rows[id]?.undoID = UUID()
            rows[id]?.version += 1
            return answer(id)
        default:
            return (404, Data(#"{"code":"PGRST202"}"#.utf8))
        }
    }
}

@MainActor
final class ChoiceRig {
    let phone: InboxPhone
    let server = ChoiceServer()
    var v2 = true
    let calendar = FakePhoneCalendar()
    let cache = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-cache-\(UUID().uuidString)")
    private(set) var store: InboxStore!

    init() throws {
        phone = try InboxPhone()
        relaunch()
    }

    /// A new applier and store over the same data, as after the app is killed.
    func relaunch() {
        let phone = phone
        let applier = InboxApplier(api: InboxAPI(transport: server), scope: { phone.account }, deviceID: { phone.device },
                                   context: { phone.context }, defaults: phone.defaults)
        store = InboxStore(api: InboxAPI(transport: server), scope: { phone.account }, applier: applier, cacheDirectory: cache,
                           drain: { _ in }, waitForUploads: {}, destinations: { [unowned self] in v2 }, phoneCalendar: calendar)
    }

    func action(_ id: UUID) -> InboxActionRow {
        store.rows.flatMap(\.actions).first { $0.id == id }!
    }

    func list(_ name: String, layout: String? = nil, group: UUID? = nil, archived: Bool = false) -> ClearList {
        let list = ClearList(name: name)
        list.backupAccountScope = phone.account
        list.layout = layout
        list.groupID = group
        list.isArchived = archived
        phone.context.insert(list)
        try? phone.context.save()
        return list
    }

    var items: [ListItem] { phone.all(ListItem.self) }
    var learned: DestinationLearningState { InboxLearningStore(defaults: phone.defaults, scope: "alice").state }
}

private func text(_ id: UUID) -> InboxJSON { .string(id.uuidString.lowercased()) }
private func place(_ list: ClearList, _ kind: String, calendar: Bool = false) -> Destination {
    Destination(calendar: calendar, kind: kind, id: list.id.uuidString.lowercased())
}

private struct Concert {
    let plan = UUID(), trip = UUID()
    var payload: InboxJSON {
        ["new_ids": ["plans": [text(plan)], "trip": text(trip)], "new_trip": ["title": "Leeds"],
         "plans": [["kind": "event", "title": "The Lanterns", "starts_at": "2027-03-12T19:30:00+00:00", "place": "Town Hall", "reference": "LN-204"]]]
    }
    var apply: InboxJSON {
        ["kind": "event.create", "payload": ["new_ids": ["events": [text(plan)]],
         "events": [["kind": "event", "title": "The Lanterns", "starts_at": "2027-03-12T19:30:00+00:00", "place": "Town Hall", "reference": "LN-204"]]]]
    }
    var details: InboxJSON {
        ["type": "event", "subtype": "concert", "provider": "ticketmaster", "provider_claimed": false, "colour": "new",
         "shape": ["input": ["type": "concert", "title": "The Lanterns", "start": ["date": "2027-03-12", "time": "19:30", "zone": "Europe/London"]],
                   "result": ["decision": "event", "reason": "shortItem", "problems": []]],
         "facts": [["plan": text(plan), "type": "concert", "title": "The Lanterns", "startDate": "2027-03-12", "startTime": "19:30", "startZone": "Europe/London"]]]
    }
    @MainActor func add(to server: ChoiceServer) -> UUID { server.add("trip.add_plans", payload, apply: apply, details: details) }
}

@MainActor
@Suite(.appGroupExclusive) struct InboxDestinationTests {
    // MARK: Reading

    @Test func unknownTypesKindsAndFieldsDoNotBreakAPage() throws {
        let json = #"""
        {"cursor":"9","more":false,"unresolved":1,"destinations":true,"v":2,"extra":[1],
         "imports":[{"id":"11111111-0000-4000-8000-000000000001","status":"needs_review","details":{"type":"hologram","subtype":"zeppelin","shape":"oops","facts":[5,{"plan":"a","type":"x"}]}},
                    {"id":"11111111-0000-4000-8000-000000000002","status":"filed","details":null}],
         "actions":[{"id":"11111111-0000-4000-8000-0000000000a1","import_id":"11111111-0000-4000-8000-000000000001","kind":"trip.teleport",
                     "payload":{},"state":"proposed","version":1,"destination":{"calendar":false,"kind":"hangar","id":null},"apply":"?"}]}
        """#
        let reply = try JSONDecoder().decode(InboxStateReply.self, from: Data(json.utf8))
        #expect(reply.destinations && reply.imports.count == 2 && reply.actions.count == 1)
        let details = try #require(InboxDetails(reply.imports[0].details))
        #expect(details.type == "hologram" && details.shapeInput == nil && details.facts.count == 1)
        #expect(InboxDestinationText.typeLabel(details.type, subtype: details.subtype) == "Not sure what this is")
        #expect(InboxDetails(reply.imports[1].details) == nil)
        #expect(reply.actions[0].applyKind == "trip.teleport" && !reply.actions[0].takesDestination)
    }

    @Test func eventCreateReadsAsPlansAndACorrectionGoesBackAsEvents() throws {
        let concert = Concert()
        let plans = InboxActionRow.asPlans(concert.apply["payload"]!)
        let parsed = try InboxPayloads.trip(plans)
        #expect(parsed.planIDs == [concert.plan] && parsed.tripID == nil && parsed.plans[0].title == "The Lanterns")
        var row = try #require(try? JSONDecoder().decode(InboxActionRow.self, from: Data(#"{"id":"11111111-0000-4000-8000-0000000000a1","import_id":"11111111-0000-4000-8000-000000000001","kind":"trip.add_plans","payload":{},"state":"proposed","version":1}"#.utf8)))
        row.apply = concert.apply
        let corrected = row.inApplyShape(concert.payload)
        #expect(corrected["events"]?.array?.count == 1 && corrected["plans"] == nil && corrected["new_trip"] == nil)
        #expect(corrected["new_ids"]?["events"] != nil && corrected["new_ids"]?["trip"] == nil)
    }

    @Test func aServerWithoutTheCallFallsBackAndTheSwitchOffNeverAsks() async throws {
        let rig = try ChoiceRig()
        rig.server.missing = true
        Concert().add(to: rig.server)
        await rig.store.refresh()
        await rig.store.refresh()
        #expect(rig.server.count("inbox_state_v2") == 1 && rig.server.count("inbox_state") == 2)
        #expect(!rig.store.canChoose && rig.store.rows.count == 1)

        let off = try ChoiceRig()
        off.v2 = false
        Concert().add(to: off.server)
        await off.store.refresh()
        #expect(off.server.count("inbox_state_v2") == 0 && off.server.count("inbox_autonomy") == 0 && !off.store.canChoose)
    }

    @Test func theServersFlagOffOffersNoChoosing() async throws {
        let rig = try ChoiceRig()
        rig.server.destinationsOn = false
        Concert().add(to: rig.server)
        await rig.store.refresh()
        #expect(!rig.store.canChoose && rig.server.count("inbox_autonomy") == 0)
    }

    // MARK: Suggestion

    @Test func aShortEventSuggestsTheCalendarAndAnEarlierBookingsTripComesFirst() async throws {
        let rig = try ChoiceRig()
        let concert = Concert()
        let id = concert.add(to: rig.server)
        await rig.store.refresh()
        var model = InboxChoiceModel.make(action: rig.action(id), store: rig.store, details: rig.store.rows[0].details)
        #expect(model.suggestion?.destination == Destination(calendar: true) && model.suggestion?.reason == "dated" && model.preselect)

        let trip = rig.phone.makeTrip("Leeds", place: "Leeds", from: "2027-03-11", to: "2027-03-14")
        trip.id = concert.trip
        try rig.phone.context.save()
        model = InboxChoiceModel.make(action: rig.action(id), store: rig.store, details: rig.store.rows[0].details)
        #expect(model.suggestion?.id == concert.trip.uuidString.lowercased() && model.suggestion?.calendar == true)
    }

    @Test func alwaysAskPreselectsNothing() async throws {
        let rig = try ChoiceRig()
        rig.server.levels = [["type": "event", "level": "ask", "can_file": false]]
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        let model = InboxChoiceModel.make(action: rig.action(id), store: rig.store, details: rig.store.rows[0].details)
        #expect(rig.store.levels["event"] == "ask" && model.suggestion == nil && !model.preselect && !model.suggestions.isEmpty)
    }

    @Test func theReasonShownIsTheFirstThatApplies() {
        let learned = DestinationSuggestion(calendar: true, kind: nil, reason: "learned", count: 3, by: "sender")
        let dated = DestinationSuggestion(calendar: true, kind: nil, reason: "dated")
        func match(_ origin: String) -> InboxJSON { ["rule": ["origin": .string(origin)]] }
        func said(_ match: InboxJSON?, _ suggestion: DestinationSuggestion) -> String? {
            InboxDestinationText.oneReason(match: match, ruleNote: "Rule", suggestion: suggestion, shape: nil)
        }
        #expect(said(match("explicit"), learned) == "Rule")
        #expect(said(match("learned"), learned) == "You saved the last 3 from this sender here.")
        #expect(said(match("learned"), dated) == "Rule")
        #expect(said(nil, dated) == "It has a date.")
    }

    // MARK: Filing

    @Test func aListGetsTheBookingWithItsDayAndTimeInTheNotes() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let concert = Concert()
        let id = concert.add(to: rig.server)
        await rig.store.refresh()
        let outcome = await rig.store.choose(rig.action(id), place(list, "list"))
        #expect(outcome == .done(calendar: []))
        let item = try #require(rig.items.first)
        #expect(item.id == concert.plan && item.list?.id == list.id && item.name == "The Lanterns")
        #expect(item.notes?.contains("12 Mar 2027 at") == true)
        #expect(item.bookingRef == "LN-204")
        #expect(rig.server.rows[id]?.state == "applied")
        #expect(rig.server.rows[id]?.applied?.keys.sorted() == [concert.plan.uuidString.lowercased()])
        #expect(rig.phone.all(ClearList.self).count == 1, "no trip was made on the side")
        #expect(rig.store.filed?.place == "Days Out" && rig.store.canUndoFiled)
        await rig.store.undoFiled()
        #expect(rig.store.filed?.note == "Undone" && rig.items.isEmpty, "one tap takes it back, and says so")
    }

    @Test func aGroupTakesItsMostRecentListOrTheOnePicked() async throws {
        let rig = try ChoiceRig()
        let group = rig.list("Home", layout: "group")
        let old = rig.list("Old", group: group.id), new = rig.list("New", group: group.id)
        old.updatedAt = .distantPast
        try rig.phone.context.save()
        let first = Concert(), second = Concert()
        let a = first.add(to: rig.server)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(a), place(group, "group"))
        #expect(rig.items.first { $0.id == first.plan }?.list?.id == new.id)
        let b = second.add(to: rig.server)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(b), place(group, "group"), inGroup: old.id)
        #expect(rig.items.first { $0.id == second.plan }?.list?.id == old.id)
    }

    @Test func aProjectATripAndANewTripEachTakeThePlan() async throws {
        let rig = try ChoiceRig()
        let project = rig.list("Party", layout: "project")
        let trip = rig.phone.makeTrip("Leeds", place: "Leeds", from: "2027-03-11", to: "2027-03-14")
        let one = Concert(), two = Concert(), three = Concert()
        var ids: [UUID] = []
        for concert in [one, two, three] { ids.append(concert.add(to: rig.server)) }
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(ids[0]), place(project, "project"))
        #expect(rig.items.first { $0.id == one.plan }?.list?.id == project.id)
        _ = await rig.store.choose(rig.action(ids[1]), place(trip, "trip"))
        #expect(rig.items.first { $0.id == two.plan }?.list?.id == trip.id)
        #expect(rig.server.rows[ids[1]]?.applied?.keys.sorted() == [two.plan.uuidString.lowercased()], "no trip id for an existing trip")
        _ = await rig.store.choose(rig.action(ids[2]), Destination(calendar: false, kind: "newTrip", id: nil))
        let made = try #require(rig.phone.all(ClearList.self).first { $0.id == three.trip })
        #expect(made.isItinerary && made.name == "Leeds" && rig.items.first { $0.id == three.plan }?.list?.id == made.id)
        #expect(Set(rig.server.rows[ids[2]]?.applied?.keys.map { $0 } ?? []) == [three.trip.uuidString.lowercased(), three.plan.uuidString.lowercased()])
    }

    @Test func theCalendarAloneFilesNothingUntilTheEditorSaysSaved() async throws {
        let rig = try ChoiceRig()
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        let outcome = await rig.store.choose(rig.action(id), Destination(calendar: true))
        guard case .done(let drafts) = outcome, let draft = drafts.first else { Issue.record("no entry: \(outcome)"); return }
        #expect(draft.title == "The Lanterns" && !draft.allDay && draft.startZone == "Europe/London" && draft.location == "Town Hall")
        #expect(rig.items.isEmpty && rig.server.count("inbox_ack_choice") == 0 && rig.learned.entries.isEmpty)
        await rig.store.calendarFinished(id, saved: true)
        #expect(rig.server.body("inbox_ack_choice")?["p_calendar"] as? String == "saved")
        #expect(rig.server.body("inbox_ack_choice")?["p_applied"] == nil)
        #expect(!rig.learned.entries.isEmpty)
    }

    @Test func cancellingTheCalendarAloneAsksAgain() async throws {
        let rig = try ChoiceRig()
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(id), Destination(calendar: true))
        await rig.store.calendarFinished(id, saved: false)
        #expect(rig.action(id).state == "proposed" && rig.action(id).handedBack?.reason == "cancelled")
        #expect(rig.items.isEmpty && rig.learned.entries.isEmpty)
    }

    @Test func theCalendarAndAListFileTheListFirstThenTellTheCalendar() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        let outcome = await rig.store.choose(rig.action(id), place(list, "list", calendar: true))
        guard case .done(let drafts) = outcome else { Issue.record("refused"); return }
        #expect(drafts.count == 1 && rig.items.count == 1 && rig.server.body("inbox_ack_choice")?["p_calendar"] == nil)
        await rig.store.calendarFinished(id, saved: false)
        #expect(rig.server.rows[id]?.state == "applied" && rig.server.rows[id]?.outcome == "cancelled" && rig.items.count == 1)
    }

    // MARK: The phone's calendar (A9)

    /// Chooses the calendar alone, and saves as the editor would, with the event `e`.
    private func addedToCalendar(_ rig: ChoiceRig) async throws -> UUID {
        rig.calendar.state = .full
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(id), Destination(calendar: true))
        rig.calendar.put("e")
        await rig.store.calendarAdded("e", for: id)
        await rig.store.calendarFinished(id, saved: true)
        return id
    }

    @Test func choosingAndRefreshingNeverAskForTheCalendar() async throws {
        let rig = try ChoiceRig()
        rig.calendar.state = .notAsked
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        #expect(await rig.store.calendarNotices(for: rig.action(id)).isEmpty)
        let outcome = await rig.store.choose(rig.action(id), Destination(calendar: true))
        #expect(!rig.store.holdsCalendarEvent(id) && rig.calendar.requests == 0 && rig.calendar.reads == 0)
        // Only the tap asks.
        guard case .done(let drafts) = outcome, let draft = drafts.first else { Issue.record("no entry"); return }
        rig.store.calendarTapped()
        #expect(await rig.store.prepareCalendar(draft) == nil)
        #expect(rig.calendar.requests == 1)
    }

    @Test func aClashNotSeenIsAskedAboutAndOneSeenIsNot() async throws {
        let rig = try ChoiceRig()
        rig.calendar.state = .full
        rig.calendar.clashEvents = [CalendarClashEvent(id: "s", title: "Swimming", start: 1_804_878_000, end: 1_804_881_600,
                                                       allDay: false, busy: true, declined: false, cancelled: false)]
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        let draft = try #require(rig.store.calendarDrafts(for: rig.action(id)).first)
        rig.store.calendarTapped()
        #expect(await rig.store.prepareCalendar(draft)?.result.clashes.map(\.id) == ["s"])
        let notices = await rig.store.calendarNotices(for: rig.action(id))
        notices.forEach(rig.store.calendarNoticeShown)
        rig.store.calendarTapped()
        #expect(await rig.store.prepareCalendar(draft) == nil)
    }

    @Test func withClearListV2OffTheCalendarIsNeitherAskedForNorRead() async throws {
        let rig = try ChoiceRig()
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        let draft = try #require(rig.store.calendarDrafts(for: rig.action(id)).first)
        rig.v2 = false
        rig.calendar.state = .notAsked
        rig.store.calendarTapped()
        #expect(await rig.store.prepareCalendar(draft) == nil)
        #expect(await rig.store.calendarNotices(for: rig.action(id)).isEmpty)
        #expect(rig.calendar.requests == 0 && rig.calendar.reads == 0)
    }

    @Test func undoAlsoRemovesTheEntryAndSaysSo() async throws {
        let rig = try ChoiceRig()
        let id = try await addedToCalendar(rig)
        #expect(rig.store.holdsCalendarEvent(id))
        _ = await rig.store.undo(rig.action(id))
        #expect(rig.calendar.removed == ["e"] && rig.store.calendarNotes[id] == "Removed from your calendar.")
        #expect(rig.store.filed?.note == "Undone. Removed from your calendar.")
        #expect(rig.store.calendarAsk == nil && !rig.store.holdsCalendarEvent(id))
    }

    @Test func undoSaysTheEntryStaysWhenAccessWasRefused() async throws {
        let rig = try ChoiceRig()
        rig.calendar.state = .refused
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(id), Destination(calendar: true))
        rig.calendar.put("e")
        await rig.store.calendarAdded("e", for: id)
        await rig.store.calendarFinished(id, saved: true)
        #expect(!rig.store.holdsCalendarEvent(id))
        _ = await rig.store.undo(rig.action(id))
        #expect(rig.calendar.removed.isEmpty && rig.store.calendarAsk == nil)
        #expect(rig.store.filed?.note == "Undone. Undo can't remove a calendar entry. You can delete it in Calendar.")
    }

    @Test func undoSaysNothingOfACalendarThatWasTurnedDown() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(id), place(list, "list", calendar: true))
        await rig.store.calendarFinished(id, saved: false)
        _ = await rig.store.undo(rig.action(id))
        #expect(rig.store.calendarNotes[id] == nil && rig.items.isEmpty)
    }

    @Test func undoAsksAboutAChangedEntryAndKeepLeavesIt() async throws {
        let rig = try ChoiceRig()
        let id = try await addedToCalendar(rig)
        rig.calendar.put("e", "Renamed")
        _ = await rig.store.undo(rig.action(id))
        let ask = try #require(rig.store.calendarAsk)
        #expect(rig.calendar.removed.isEmpty && ask.events.map(\.id) == ["e"])
        await rig.store.answerCalendarAsk(ask, remove: false)
        #expect(rig.calendar.saved["e"] != nil && rig.store.calendarNotes[id] == "Left in your calendar.")
        #expect(rig.store.calendarAsk == nil)
    }

    @Test func undoRemovesAChangedEntryWhenTheAnswerIsRemove() async throws {
        let rig = try ChoiceRig()
        let id = try await addedToCalendar(rig)
        rig.calendar.put("e", "Renamed")
        _ = await rig.store.undo(rig.action(id))
        await rig.store.answerCalendarAsk(try #require(rig.store.calendarAsk), remove: true)
        #expect(rig.calendar.removed == ["e"] && rig.store.calendarNotes[id] == "Removed from your calendar.")
    }

    @Test func signingOutAndWithdrawingConsentForgetTheAddedEntry() async throws {
        let rig = try ChoiceRig()
        let id = try await addedToCalendar(rig)
        rig.store.forgetKeptCalendar()
        #expect(!rig.store.holdsCalendarEvent(id))
        rig.calendar.put("f")
        await rig.store.calendarAdded("f", for: id)
        #expect(rig.store.holdsCalendarEvent(id))
        rig.store.forget(scope: rig.phone.account)
        #expect(InboxCalendarKept(defaults: rig.phone.defaults, scope: rig.phone.account).events(id).isEmpty)
        #expect(rig.calendar.removed.isEmpty, "the calendar itself is the person's")
    }

    @Test func aBookingWithNoPrintedTimeIsAllDay() async throws {
        let rig = try ChoiceRig()
        let plan = UUID()
        let id = rig.server.add("trip.add_plans", ["new_ids": ["plans": [text(plan)]], "plans": [["kind": "event", "title": "Fete", "start_date": "2027-06-05"]]])
        await rig.store.refresh()
        let draft = try #require(rig.store.calendarDrafts(for: rig.action(id)).first)
        #expect(draft.allDay && draft.startDate == "2027-06-05" && draft.lastDate == "2027-06-05")
    }

    @Test func linksAndShoppingGoWhereChosen() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Reading")
        let item = UUID(), milk = UUID()
        let link = rig.server.add("list.add_link", ["new_ids": ["item": text(item)], "url": "https://example.com/a", "title": "A page"])
        let shop = rig.server.add("list.add_items", ["new_ids": ["items": [text(milk)]], "items": [["name": "Milk"]]])
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(link), place(list, "list"))
        _ = await rig.store.choose(rig.action(shop), place(list, "list"))
        #expect(Set(rig.items.map(\.id)) == [item, milk] && rig.items.allSatisfy { $0.list?.id == list.id })
    }

    // MARK: Receipts and recipes save themselves

    private func receipt(_ shop: String = "Corner Shop") -> InboxJSON {
        ["new_ids": ["receipt": text(UUID()), "items": [text(UUID())]], "merchant": .string(shop), "purchased_on": "2026-12-01", "currency": "GBP",
         "total_minor": 350, "items": [["name": "Milk", "total_minor": 350]]]
    }
    private let recipe: InboxJSON = ["new_ids": ["recipe": text(UUID())], "title": "Leek pie", "ingredients": ["3 leeks"], "steps": ["Bake it."]]

    @Test func receiptsAndRecipesAreSavedWithoutATapAndNothingElseIs() async throws {
        let rig = try ChoiceRig()
        rig.server.applies = true
        // What the server says of nearly everything it can't file itself is no reason to ask.
        let paid = rig.server.add("receipt.create", receipt(), match: ["policy_reasons": ["low_evidence", "not_opted_in"], "field_flags": []])
        let pie = rig.server.add("recipe.create", recipe, match: ["policy_reasons": ["no_action"], "field_flags": [], "show_both": true])
        let link = rig.server.add("list.add_link", ["new_ids": ["item": text(UUID())], "url": "https://example.com/a", "title": "A page"])
        await rig.store.refresh()
        #expect(rig.server.rows[paid]?.state == "applied" && rig.server.rows[pie]?.state == "applied" && rig.server.rows[link]?.state == "proposed")
        #expect(rig.phone.all(Receipt.self).map(\.storeName) == ["Corner Shop"] && rig.phone.all(Recipe.self).map(\.name) == ["Leek pie"])
        #expect(rig.store.filed?.place == "Receipts" || rig.store.filed?.place == "Recipes")
        // They are listed as filed without asking, and Undo leaves them undone.
        #expect(Set(InboxSheetModel.filedByItself(rig.store.rows, now: Date()).flatMap(\.actions).map(\.id)) == [paid, pie])
        _ = await rig.store.undo(rig.action(paid))
        await rig.store.refresh()
        #expect(rig.server.rows[paid]?.state == "undone" && rig.phone.all(Receipt.self).isEmpty)
    }

    @Test(arguments: [["policy_reasons": ["possible_duplicate"]], ["policy_reasons": ["validation_failed"], "field_flags": ["total_minor"]],
                      ["possible_amendment": true], ["policy_reasons": ["rule_dismiss"]]] as [InboxJSON])
    func aReceiptAPersonShouldLookAtFirstWaits(_ match: InboxJSON) async throws {
        let rig = try ChoiceRig()
        rig.server.applies = true
        let id = rig.server.add("receipt.create", receipt(), match: match)
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed" && rig.server.count("inbox_decide") == 0)
    }

    /// "Always ask" is kept to, also while the levels can't be read, and with ClearList V2 off nothing changes.
    @Test func receiptsWaitWhereThePersonSaysSo() async throws {
        let rig = try ChoiceRig()
        rig.server.applies = true
        let id = rig.server.add("receipt.create", receipt())
        rig.server.levels = [["type": "receipt", "level": "ask", "can_file": true]]
        await rig.store.refresh()
        rig.server.levels = []
        rig.server.failures["inbox_autonomy"] = URLError(.notConnectedToInternet)
        await rig.store.refresh()
        rig.v2 = false
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed" && rig.server.count("inbox_decide") == 0)
        rig.v2 = true
        // Offline when it is confirmed, it is saved the next time.
        rig.server.failures["inbox_decide"] = URLError(.notConnectedToInternet)
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed")
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "applied")
    }

    /// A refresh that is refused something reads again by asking itself to: it never waits for itself.
    @Test(.timeLimit(.minutes(1))) func aRefusalDuringARefreshDoesNotHangTheInbox() async throws {
        let rig = try ChoiceRig()
        rig.server.applies = true
        let id = rig.server.add("receipt.create", receipt())
        rig.server.onCall = { [server = rig.server] in if $0 == "inbox_autonomy" { server.rows[id]?.version += 1 } }
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "proposed")
        rig.server.onCall = nil
        await rig.store.refresh()
        #expect(rig.server.rows[id]?.state == "applied")
    }

    // MARK: Levels, opening, retries

    @Test func alwaysAskStartsTheCalendarSwitchOff() async throws {
        var model = InboxChoiceModel(details: nil, dated: true, containers: [], level: "ask")
        model.calendarAvailable = true
        #expect(!model.calendarStartsOn(nil))
        #expect(model.calendarStartsOn(Destination(calendar: true)), "what the person chose before is still theirs")
        model.level = nil
        #expect(model.calendarStartsOn(nil))
    }

    @Test func levelsAreNotReadWhereChoosingIsOff() async throws {
        let rig = try ChoiceRig()
        rig.server.destinationsOn = false
        await rig.store.refresh()
        #expect(await rig.store.levelRows().isEmpty && rig.server.count("inbox_autonomy") == 0)
        rig.server.destinationsOn = true
        rig.relaunch()
        await rig.store.refresh()
        #expect(await !rig.store.levelRows().isEmpty)
    }

    @Test func openGoesToTheChosenPlaceNotTheProposedTrip() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let concert = Concert()
        let proposed = rig.phone.makeTrip("Leeds", place: nil, from: "2027-03-11", to: "2027-03-14")
        proposed.id = concert.trip
        try rig.phone.context.save()
        let id = concert.add(to: rig.server)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(id), place(list, "list"))
        guard case .list(let opened) = InboxDestination.resolve(rig.action(id), in: rig.phone.context) else {
            Issue.record("nothing to open"); return
        }
        #expect(opened == list.id)
    }

    @Test func aTripAlreadyThereForThisChoiceIsUsedNotMadeAgain() async throws {
        let rig = try ChoiceRig()
        let concert = Concert()
        // What a filing that stopped after making the trip would leave: the trip under the reserved id, no plans.
        let half = rig.phone.makeTrip("Leeds", place: nil, from: "2027-03-12", to: "2027-03-12")
        half.id = concert.trip
        try rig.phone.context.save()
        let id = concert.add(to: rig.server)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(id), Destination(calendar: false, kind: "newTrip", id: nil))
        #expect(rig.phone.all(ClearList.self).map(\.id) == [concert.trip])
        #expect(rig.items.map(\.list?.id) == [concert.trip])
    }

    // MARK: Dates

    @Test func aPrintedDateReadsAsAPersonWouldAndNeverMoves() {
        let british = Locale(identifier: "en_GB")
        func shown(_ raw: String) -> String { InboxSheetModel.readableWhen(raw, locale: british) }
        // The printed time, whatever the offset beside it and wherever the phone is.
        for raw in ["2027-03-12T19:30", "2027-03-12 19:30", "2027-03-12T19:30:00+05:00", "2027-03-12T19:30:00Z"] {
            #expect(shown(raw).contains("12 Mar 2027") && shown(raw).contains("19:30") && shown(raw).hasPrefix("Fri"), "\(shown(raw))")
        }
        #expect(shown("2027-03-12").contains("12 Mar 2027") && !shown("2027-03-12").contains(":"))
        #expect(InboxSheetModel.readableWhen("2027-03-12T19:30", locale: Locale(identifier: "en_US")).contains("7:30"))
        for raw in ["Friday evening", "2027-02-31", "2027-03-12T25:00", "12/03/2027"] { #expect(shown(raw) == raw) }
    }

    @Test func onlyTheChoosingRowRewordsTheDate() async throws {
        let rig = try ChoiceRig()
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        func when(readable: Bool) -> String? {
            InboxSheetModel.fields(rig.action(id), readable: readable, locale: Locale(identifier: "en_GB"))
                .first { $0.id == "plans.0.when" }?.value
        }
        #expect(when(readable: false) == "2027-03-12 19:30", "V1's words")
        #expect(when(readable: true)?.contains("12 Mar 2027") == true)
    }

    // MARK: Refusals

    @Test func aPlaceThatCannotTakeItSaysWhy() throws {
        let rig = try ChoiceRig()
        let gone = UUID().uuidString.lowercased()
        let archived = rig.list("Old", archived: true), locked = rig.list("Locked"), trip = rig.phone.makeTrip("Rome", place: nil, from: "2027-03-01", to: "2027-03-02")
        let mine = rig.list("Theirs")
        mine.backupAccountScope = "bob"
        let places = InboxPlaces.load(rig.phone.context, scope: "alice") { $0.name != "Locked" }
        func why(_ destination: Destination) -> String? {
            if case .unavailable(let reason) = places.target(destination) { return reason }
            return nil
        }
        #expect(why(Destination(calendar: false, kind: "list", id: gone)) == "gone")
        #expect(why(place(mine, "list")) == "gone")
        #expect(why(place(archived, "list")) == "archived")
        #expect(why(place(locked, "list")) == "view_only")
        #expect(why(place(trip, "list")) == "wrong_kind")
    }

    @Test func aTargetThatWentAfterChoosingIsReleasedWithItsReason() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        rig.server.onCall = { [phone = rig.phone] name in
            if name == "inbox_choose" { list.isArchived = true; try? phone.context.save() }
        }
        let outcome = await rig.store.choose(rig.action(id), place(list, "list"))
        #expect(rig.server.body("inbox_release")?["p_reason"] as? String == "archived")
        #expect(outcome == .refused(InboxDestinationText.askedAgain("archived")))
        #expect(rig.items.isEmpty && rig.action(id).handedBack?.reason == "archived")
    }

    @Test func aTargetAlreadyBadIsNeverClaimed() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Old", archived: true)
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        let outcome = await rig.store.choose(rig.action(id), place(list, "list"))
        #expect(outcome == .refused(InboxDestinationText.askedAgain("archived")) && rig.server.count("inbox_choose") == 0)
    }

    // MARK: Exactly once

    @Test func aDoubleTapChoosesOnce() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        let action = rig.action(id)
        async let first = rig.store.choose(action, place(list, "list"))
        async let second = rig.store.choose(action, place(list, "list"))
        _ = await (first, second)
        #expect(rig.server.count("inbox_choose") == 1 && rig.items.count == 1)
    }

    @Test func aKillBetweenFilingAndAcknowledgingFilesOnce() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        rig.server.failures["inbox_ack_choice"] = URLError(.notConnectedToInternet)
        _ = await rig.store.choose(rig.action(id), place(list, "list"))
        #expect(rig.items.count == 1 && rig.server.rows[id]?.state == "applying")
        rig.relaunch()
        await rig.store.refresh()
        await rig.store.refresh()
        #expect(rig.items.count == 1 && rig.server.rows[id]?.state == "applied")
        #expect(rig.server.rows[id]?.applied?.count == 1)
    }

    @Test func aKillBetweenChoosingAndFilingFinishesOnTheNextRefresh() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let id = Concert().add(to: rig.server)
        rig.server.rows[id]?.state = "applying"
        rig.server.rows[id]?.claimDevice = rig.phone.device
        rig.server.rows[id]?.destination = ["calendar": false, "kind": "list", "id": list.id.uuidString.lowercased()]
        await rig.store.refresh()
        #expect(rig.server.count("inbox_resume") == 1 && rig.items.count == 1 && rig.server.rows[id]?.state == "applied")
        #expect(rig.server.count("inbox_claim_apply") == 0)
    }

    @Test func aChosenActionNeverGoesDownTheOlderPath() async throws {
        let rig = try ChoiceRig()
        rig.v2 = false
        let id = Concert().add(to: rig.server)
        rig.server.rows[id]?.state = "applying"
        rig.server.rows[id]?.claimDevice = rig.phone.device
        rig.server.rows[id]?.destination = ["calendar": true, "kind": NSNull(), "id": NSNull()]
        await rig.store.refresh()
        #expect(rig.items.isEmpty && rig.phone.all(ClearList.self).isEmpty)
        #expect(rig.server.count("inbox_claim_apply") == 0 && rig.server.count("inbox_ack_applied") == 0)
    }

    /// The choice never reached the server, and the item was approved some other way: it is not left waiting for ever.
    @Test func aChoiceThatNeverLandedDoesNotHoldBackAnApprovedItem() async throws {
        let rig = try ChoiceRig()
        let id = Concert().add(to: rig.server)
        let journal = InboxChoiceJournal(defaults: rig.phone.defaults, scope: "alice")
        journal.update(id) { $0.list = UUID() }
        rig.server.rows[id]?.state = "approved"
        await rig.store.refresh()
        #expect(journal.entry(id) == nil && rig.server.count("inbox_claim_apply") == 1)
    }

    @Test func aChoiceStillOwedToTheServerIsLeftToIt() async throws {
        let rig = try ChoiceRig()
        let id = Concert().add(to: rig.server)
        rig.server.failures["inbox_ack_choice"] = URLError(.notConnectedToInternet)
        InboxChoiceJournal(defaults: rig.phone.defaults, scope: "alice").update(id) { $0.applied = [:]; $0.unsent = true }
        rig.server.rows[id]?.state = "approved"
        await rig.store.refresh()
        #expect(rig.items.isEmpty && rig.server.count("inbox_claim_apply") == 0)
    }

    @Test func anotherDevicesClaimIsRespected() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let id = Concert().add(to: rig.server)
        rig.server.rows[id]?.state = "applying"
        rig.server.rows[id]?.claimDevice = UUID()
        rig.server.rows[id]?.destination = ["calendar": false, "kind": "list", "id": list.id.uuidString.lowercased()]
        await rig.store.refresh()
        #expect(rig.items.isEmpty && rig.server.count("inbox_resume") == 0 && rig.server.count("inbox_ack_choice") == 0)
    }

    @Test func anAccountThatChangesDuringTheChoiceFilesNothing() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let id = Concert().add(to: rig.server)
        await rig.store.refresh()
        let action = rig.action(id)
        rig.server.onCall = { [phone = rig.phone] name in if name == "inbox_choose" { phone.account = "bob" } }
        _ = await rig.store.choose(action, place(list, "list"))
        #expect(rig.items.isEmpty && rig.server.count("inbox_ack_choice") == 0 && rig.learned.entries.isEmpty)
    }

    // MARK: Bookings and the filed notice (G8, G1)

    @Test func aFiledBookingKeepsItsCancelByDateAndSaysWhereItWent() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        let concert = Concert()
        var details = try #require(concert.details.foundation as? [String: Any])
        details["cancel_by"] = "2027-03-10 18:00 Europe/London"
        let decoded = try JSONDecoder().decode(InboxJSON.self, from: JSONSerialization.data(withJSONObject: details))
        let id = rig.server.add("trip.add_plans", concert.payload, apply: concert.apply, details: decoded)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(id), place(list, "list"))
        let item = try #require(rig.items.first)
        #expect(item.cancelByText == "2027-03-10 18:00 Europe/London")
        #expect(item.bookingSaid?.facts.title == "The Lanterns" && item.bookingSaid?.facts.cancelBy == item.cancelByText)
    }

    @Test func aChangedConfirmationAsksAboutTheBookingAlreadyOnATrip() async throws {
        let rig = try ChoiceRig()
        let trip = rig.phone.makeTrip("Leeds", place: "Leeds", from: "2027-03-11", to: "2027-03-14")
        let first = Concert()
        let a = first.add(to: rig.server)
        await rig.store.refresh()
        _ = await rig.store.choose(rig.action(a), place(trip, "trip"))
        #expect(rig.store.bookingRequest(for: rig.action(a)) == nil, "a filed action asks nothing")

        let second = Concert()
        var details = try #require(second.details.foundation as? [String: Any])
        details["facts"] = [["plan": second.plan.uuidString.lowercased(), "type": "concert", "title": "The Lanterns", "reference": "LN-204",
                             "startDate": "2027-03-12", "startTime": "20:30", "startZone": "Europe/London"]]
        let decoded = try JSONDecoder().decode(InboxJSON.self, from: JSONSerialization.data(withJSONObject: details))
        let b = rig.server.add("trip.add_plans", second.payload, apply: second.apply, details: decoded)
        await rig.store.refresh()
        let request = rig.store.bookingRequest(for: rig.action(b))
        #expect(request?.itemID == first.plan && request?.rootID == trip.id)
        #expect(rig.items.count == 1, "asking writes nothing")
    }

    /// A trip with "Hotel Avenida" on it, then a confirmation with that stay on another night and a flight not on the trip.
    private func stayAndFlight(_ rig: ChoiceRig, flightReference: String = "QX7RTZ") async throws -> (action: UUID, flight: InboxJSON) {
        let trip = rig.phone.makeTrip("Lisbon", place: "Lisbon", from: "2027-03-11", to: "2027-03-14")
        let plan = ListItem(name: "Hotel Avenida", sortOrder: 0)
        plan.bookingRef = "HTL-99"
        plan.dayDate = "2027-03-11"
        rig.phone.context.insert(plan)
        trip.items.append(plan)
        try rig.phone.context.save()
        let stay = UUID(), flight = UUID()
        let flightPlan: InboxJSON = ["kind": "flight", "title": "BA 501 to Lisbon", "start_date": "2027-03-11", "reference": .string(flightReference)]
        let payload: InboxJSON = ["new_ids": ["plans": [text(stay), text(flight)]],
                                  "plans": [["kind": "hotel", "title": "Hotel Avenida", "start_date": "2027-03-12", "reference": "HTL-99"], flightPlan]]
        let details: InboxJSON = ["type": "travel", "facts": [
            ["plan": text(stay), "type": "hotel", "title": "Hotel Avenida", "startDate": "2027-03-12", "reference": "HTL-99"],
            ["plan": text(flight), "type": "flight", "title": "BA 501", "number": "BA501", "startDate": "2027-03-11", "reference": .string(flightReference),
             "costMinor": 12_450, "currency": "EUR"],
        ]]
        let action = rig.server.add("trip.add_plans", payload, details: details)
        await rig.store.refresh()
        return (action, flightPlan)
    }

    @Test func anUnansweredChangeHoldsConfirmAndThenOnlyTheNewPlanIsAdded() async throws {
        let rig = try ChoiceRig()
        let (id, flight) = try await stayAndFlight(rig)
        let asked = try #require(rig.store.bookingReview(for: rig.action(id)))
        #expect(asked.request != nil && asked.review.holdsConfirm && asked.review.closes == nil)

        for part in asked.review.open { rig.store.bookingAnswers().record(part, accepted: false, for: id) }
        let left = try #require(rig.store.bookingReview(for: rig.action(id)))
        #expect(left.request == nil && !left.review.holdsConfirm && left.review.closes == nil && left.review.add.count == 1)

        _ = await rig.store.decide(rig.action(id), .confirm)
        let body = try #require(rig.server.body("inbox_decide"))
        #expect(body["p_decision"] as? String == "correct")
        let sent = try #require(body["p_payload"] as? [String: Any])
        let plans = try #require(sent["plans"] as? [[String: Any]])
        #expect(plans.count == 1 && plans.first?["title"] as? String == flight["title"]?.string)
    }

    @Test func theBookingsPriceIsWrittenToTheNewPlanAndUndoTakesItBack() async throws {
        let rig = try ChoiceRig()
        rig.server.applies = true
        let (id, _) = try await stayAndFlight(rig)
        for part in try #require(rig.store.bookingReview(for: rig.action(id))).review.open {
            rig.store.bookingAnswers().record(part, accepted: false, for: id)
        }
        _ = await rig.store.decide(rig.action(id), .confirm)
        let added = try #require(rig.items.first { $0.name == "BA 501 to Lisbon" })
        #expect(added.costMinor == 12_450 && added.currency == "EUR")
        #expect(rig.items.first { $0.name == "Hotel Avenida" }?.costMinor == nil)
        _ = await rig.store.undo(rig.action(id))
        #expect(rig.items.map(\.name) == ["Hotel Avenida"])
    }

    @Test func dismissingAfterAnAcceptedPartClosesAsReviewed() async throws {
        let rig = try ChoiceRig()
        let (id, _) = try await stayAndFlight(rig)
        let part = try #require(rig.store.bookingReview(for: rig.action(id))?.review.open.first)
        rig.store.bookingAnswers().record(part, accepted: true, for: id)
        // Answered once: answering the other way changes nothing, and it isn't asked again.
        rig.store.bookingAnswers().record(part, accepted: false, for: id)
        #expect(rig.store.bookingAnswers().answers(for: id)[part] == true)
        #expect(rig.store.bookingReview(for: rig.action(id))?.review.open.contains(part) == false)

        _ = await rig.store.decide(rig.action(id), .dismiss)
        #expect(rig.server.count("inbox_mark_reviewed") == 1 && rig.server.count("inbox_decide") == 0)
        #expect(rig.store.bookingAnswers().answers(for: id).isEmpty)
    }

    /// Both ways of filing: confirming (the device applies the correction) and choosing the trip.
    @Test(arguments: [false, true]) func undoingAfterOnlyTheNewPlanWasAddedRemovesJustThat(chosen: Bool) async throws {
        let rig = try ChoiceRig()
        rig.server.applies = true
        // The flight shares the stay's reference: it is added all the same, and Undo still knows it from the stay.
        let (id, _) = try await stayAndFlight(rig, flightReference: "HTL-99")
        let trip = try #require(rig.phone.all(ClearList.self).first)
        let stay = try #require(rig.items.first)

        // Accept the stay's new night, as the sheet does.
        let request = try #require(rig.store.bookingReview(for: rig.action(id))?.request)
        let lists = rig.phone.all(ClearList.self)
        let input = TripBookingEdits.input(stay, captured: request.captured, sentAt: request.sentAt, said: request.said, in: lists)
        let change = try #require(BookingPlan.compare(input).result.changes.first)
        try TripBookingEdits.accept([change], input, on: stay, remembers: false, in: lists, context: rig.phone.context)
        let part = try #require(rig.store.bookingReview(for: rig.action(id)) == nil ? nil : "\(stay.id.uuidString.lowercased())|start|\(change.new)")
        rig.store.bookingAnswers().record(part, accepted: true, for: id)
        #expect(stay.dayDate == "2027-03-12")

        if chosen {
            _ = await rig.store.choose(rig.action(id), place(trip, "trip"))
        } else {
            _ = await rig.store.decide(rig.action(id), .confirm)
        }
        #expect(rig.action(id).state == "applied")
        #expect(Set(rig.items.map(\.name)) == ["Hotel Avenida", "BA 501 to Lisbon"])

        _ = await rig.store.undo(rig.action(id))
        #expect(rig.items.map(\.name) == ["Hotel Avenida"])
        #expect(stay.dayDate == "2027-03-12", "an accepted change is the person's, not the filing's")
        #expect(rig.phone.all(ClearList.self).map(\.id) == [trip.id])

        _ = await rig.store.undo(rig.action(id))
        #expect(rig.items.map(\.name) == ["Hotel Avenida"] && stay.dayDate == "2027-03-12")
        #expect(rig.phone.all(ClearList.self).map(\.id) == [trip.id])
    }

    // MARK: Learning

    @Test func threeChoicesAreSuggestedFirstAndUndoOrSignOutForgetThem() async throws {
        let rig = try ChoiceRig()
        let list = rig.list("Days Out")
        var last = UUID()
        for _ in 0..<3 {
            last = Concert().add(to: rig.server)
            await rig.store.refresh()
            _ = await rig.store.choose(rig.action(last), place(list, "list"))
        }
        let next = Concert().add(to: rig.server)
        await rig.store.refresh()
        func suggested() -> DestinationSuggestion? {
            let row = rig.store.rows.first { $0.actions.contains { $0.id == next } }!
            return InboxChoiceModel.make(action: rig.action(next), store: rig.store, details: row.details).suggestion
        }
        #expect(suggested()?.reason == "learned" && suggested()?.id == list.id.uuidString.lowercased())
        let revision = rig.store.learningRevision
        #expect(revision >= 3, "each choice moves it, so what is on screen is worked out again")
        _ = await rig.store.undo(rig.action(last))
        #expect(rig.store.learningRevision > revision)
        #expect(suggested()?.reason != "learned")
        #expect(rig.items.count == 2, "the undone item went")
        rig.store.forget(scope: "alice")
        #expect(rig.learned.entries.isEmpty)
        #expect(InboxChoiceJournal(defaults: rig.phone.defaults, scope: "alice").actionIDs.isEmpty)
    }

    @Test func levelsAreReadLeniently() async throws {
        let server = ChoiceServer()
        server.levels = [["type": "travel", "level": "auto", "can_file": true], ["level": "ask"], ["type": "new", "level": NSNull()]]
        let levels = try await InboxAPI(transport: server).autonomy()
        #expect(levels == [InboxAutonomy(type: "travel", level: "auto", canFile: true), InboxAutonomy(type: "new", level: nil, canFile: false)])
    }

    // MARK: Reviewed changes, printed quotes, learned filing

    @Test func aReviewedChangeClosesAsReviewedAndNeverAsDismissed() async throws {
        let rig = try ChoiceRig()
        let a = Concert().add(to: rig.server)
        await rig.store.refresh()
        let action = rig.action(a)
        guard case .done(let closed) = await rig.store.decide(action, .reviewed) else { Issue.record("not closed"); return }
        #expect(closed.state == "dismissed" && closed.version == 2)
        #expect(rig.server.count("inbox_mark_reviewed") == 1 && rig.server.count("inbox_decide") == 0)
        #expect(Set(rig.server.body("inbox_mark_reviewed")!.keys) == ["p_action", "p_version"], "which changes were accepted is never sent")
        #expect(rig.items.isEmpty, "closing files nothing")
        // A refusal is a refusal: it never falls back to dismissing.
        #expect(await rig.store.decide(action, .reviewed) == .stale)
        #expect(rig.server.count("inbox_decide") == 0)
    }

    @Test func anOlderServerDismissesInsteadButAFailureDoesNot() async throws {
        let rig = try ChoiceRig()
        rig.server.reviews = false
        let a = Concert().add(to: rig.server), b = Concert().add(to: rig.server)
        await rig.store.refresh()
        guard case .done(let closed) = await rig.store.decide(rig.action(a), .reviewed) else { Issue.record("not closed"); return }
        #expect(closed.state == "dismissed" && rig.server.body("inbox_decide")?["p_decision"] as? String == "dismiss")

        rig.server.failures["inbox_mark_reviewed"] = URLError(.notConnectedToInternet)
        #expect(await rig.store.decide(rig.action(b), .reviewed) == .failed(.offline))
        #expect(rig.server.count("inbox_decide") == 1 && rig.server.rows[b]?.state == "proposed")
    }

    @Test func printedQuotesAreReadForTheirOwnAction() throws {
        let json = #"""
        {"type":"event","quotes":[{"action":"11111111-0000-4000-8000-0000000000A1","field":"date","text":"Fri 12 March 2027"},
          {"action":"11111111-0000-4000-8000-0000000000a2","field":"title","text":"Another"},{"action":"x","field":7},"?",
          {"action":"11111111-0000-4000-8000-0000000000a1","field":"colour","text":"red"}]}
        """#
        let details = try #require(InboxDetails(try JSONDecoder().decode(InboxJSON.self, from: Data(json.utf8))))
        #expect(details.quotes["11111111-0000-4000-8000-0000000000a1"] == ["date": "Fri 12 March 2027", "colour": "red"])
        #expect(details.quotes.count == 2)
        #expect(try #require(InboxDetails(Concert().details)).quotes.isEmpty, "a server that sends none")
    }

    @Test func theLearnedSwitchStopsOnlyLearnedFilingWhereTheServerCan() async {
        var learned: Bool? = true
        var sent: [String] = [], failing = false
        let api = InboxSettingsAPI { path, body in
            let name = path.components(separatedBy: "/").last ?? ""
            sent.append(name)
            if failing { throw URLError(.notConnectedToInternet) }
            switch name {
            case "inbox_get_settings", "inbox_set_settings":
                return (200, Data(#"{"smart_filing":true,"auto_file":true,"auto_file_available":true}"#.utf8))
            case "inbox_learned_filing", "inbox_set_learned_filing":
                guard learned != nil else { return (404, Data(#"{"code":"PGRST202"}"#.utf8)) }
                if let on = body["p_on"] as? Bool { learned = on }
                return (200, Data(#"{"learned_filing":\#(learned!)}"#.utf8))
            default: return (400, Data())
            }
        }
        let model = InboxSettingsModel(api: api, setDevice: { _ in })
        await model.loadWithLearned()
        #expect(model.isLoaded && model.learnedFiling == true && model.settings.autoFile)
        await model.setLearnedFiling(false)
        #expect(model.learnedFiling == false && model.settings.autoFile && !sent.contains("inbox_set_settings"))
        #expect(InboxLearnedText.approvalNote(filesByItself: true, learned: false) != InboxLearnedText.approvalNote(filesByItself: true))
        #expect(InboxLearnedText.approvalNote(filesByItself: false, learned: false) == InboxLearnedText.approvalNote(filesByItself: false))
        failing = true
        await model.setLearnedFiling(true)
        #expect(model.learnedFiling == false && model.message != nil, "a failure keeps what the server last said")

        // Offline at first, no switch is offered; an older server keeps the one for all filing by itself.
        let offline = InboxSettingsModel(api: api, setDevice: { _ in })
        await offline.loadWithLearned()
        #expect(!offline.isLoaded && offline.learnedFiling == nil && offline.message != nil)
        failing = false
        learned = nil
        await offline.loadWithLearned()
        #expect(offline.isLoaded && offline.learnedFiling == nil && offline.message == nil)
    }

    @Test func onlyRecentAutomaticFilingsAreListed() {
        func row(_ policy: String, _ updated: String) -> InboxRow {
            var action = try! JSONDecoder().decode(InboxActionRow.self, from: Data(#"{"id":"11111111-0000-4000-8000-0000000000a1","import_id":"11111111-0000-4000-8000-000000000001","kind":"receipt.create","payload":{},"state":"applied","version":1}"#.utf8))
            action.policy = .string(policy)
            action.updatedAt = updated
            return InboxRow(id: UUID(), actions: [action])
        }
        let now = InboxPayloads.timestamp("2027-03-10T12:00:00Z")!
        let rows = [row("auto", "2027-03-08T12:00:00Z"), row("review", "2027-03-08T12:00:00Z"), row("auto", "2027-02-01T12:00:00Z")]
        #expect(InboxSheetModel.filedByItself(rows, now: now).map(\.id) == [rows[0].id])
    }
}
