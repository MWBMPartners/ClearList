//
//  UtilitiesInboxUITestSeed.swift
//  Clearlist
//
//  Debug builds only (Smart Inbox S1-12): a small in-memory inbox server for the UI tests, so they never reach
//  Supabase. `-clearlist.uiTestSeedInbox YES` makes the inbox store read and write a fake server with:
//    • a shared link ("Kettle"), needs review: one `list.add_link` proposal (id `UITestInboxSeed.linkAction`)
//    • a scanned receipt ("Corner Shop"), needs review: one `receipt.create` proposal (`receiptAction`)
//  so the toolbar badge starts at 2. `-clearlist.uiTestSeedInboxNothingFound YES` adds a picture ("Page.png") that needs
//  review with nothing proposed (`emptyImport`), so it starts at 3. The fake answers `inbox_dismiss_import`, `inbox_state`, `inbox_decide` (confirm, correct, dismiss) and
//  `inbox_undo` (and `inbox_rule_from_action`, which answers a made-up explicit rule) the way the server does, with versions and counts; a confirmed action comes back `applied` (the
//  device-side write is covered by the unit tests, not here). Without the argument nothing in the inbox changes:
//  the toolbar icon stays hidden.
//
//  With `-clearlist.uiTestSeedDestinations YES` as well (and ClearList V2 on), it holds instead a concert and a
//  two-night stay, answers `inbox_state_v2` and the choice calls (§15), and puts a list "Days Out" on the device.
//  `-clearlist.uiTestSeedRepeats YES` adds three more concerts from the same sender, for what is learned from choices.
//
//  `-clearlist.uiTestSeedNewThing YES` adds a telescope, which no list fits and the reading would keep under
//  "stargazing" (`newThingAction`).
//
//  `-clearlist.uiTestSeedShopping <n>` adds n T-shirt links from one shop that the person put in "Days Out", and two more that wait
//  (`shoppingAction(n)` and the next), for what is offered to be filed by itself.
//
//  `-clearlist.uiTestSeedInboxFailsOnceEmpty YES`: the first look at the server after the last item has gone fails, as
//  with no connection; the next one works.
//
//  The calendar is always a fake here, refusing access (so the flow is the system editor alone). With
//  `-clearlist.uiTestSeedCalendar YES` it has not been asked, grants access, holds "Swimming" at the concert's time, and
//  a stand-in editor saves into it, so nothing reaches the simulator's calendar (ARCHITECTURE A9).
//
//  The store runs as the account `uitest-inbox`; nothing is read from or written to the real inbox cache.
//

#if DEBUG
import Foundation
import SwiftData
import SwiftUI

enum UITestInboxSeed {
    static let launchKey = "clearlist.uiTestSeedInbox"
    static let nothingFoundKey = "clearlist.uiTestSeedInboxNothingFound"
    static let newThingKey = "clearlist.uiTestSeedNewThing"
    static let newThingImport = UUID(uuidString: "11111111-0000-4000-8000-000000000005")!
    static let newThingAction = UUID(uuidString: "11111111-0000-4000-8000-0000000000a5")!
    static var shopping: Int { UserDefaults.standard.integer(forKey: "clearlist.uiTestSeedShopping") }
    static func shoppingAction(_ n: Int) -> UUID { UUID(uuidString: String(format: "11111111-0000-4000-8000-0000000001%02d", n))! }
    fileprivate static func shoppingItem(_ n: Int) -> String { String(format: "22222222-0000-4000-8000-0000000001%02d", n) }
    static let failsOnceKey = "clearlist.uiTestSeedInboxFailsOnceEmpty"
    static let scope = "uitest-inbox"

    static let linkImport = UUID(uuidString: "11111111-0000-4000-8000-000000000001")!
    static let linkAction = UUID(uuidString: "11111111-0000-4000-8000-0000000000a1")!
    static let receiptImport = UUID(uuidString: "11111111-0000-4000-8000-000000000002")!
    static let receiptAction = UUID(uuidString: "11111111-0000-4000-8000-0000000000a2")!

    static let emptyImport = UUID(uuidString: "11111111-0000-4000-8000-000000000003")!

    static var isActive: Bool { UserDefaults.standard.bool(forKey: launchKey) }
    private static var calendarSeeded: Bool { UserDefaults.standard.bool(forKey: "clearlist.uiTestSeedCalendar") }
    static let calendar = UITestPhoneCalendar(seeded: calendarSeeded)
    /// The fake calendar, when a test seeded it.
    static var seededCalendar: UITestPhoneCalendar? { isActive && calendarSeeded ? calendar : nil }
    static var choosing: Bool { UserDefaults.standard.bool(forKey: "clearlist.uiTestSeedDestinations") }

    static let concertImport = UUID(uuidString: "11111111-0000-4000-8000-000000000003")!
    static let concertAction = UUID(uuidString: "11111111-0000-4000-8000-0000000000a3")!
    static let stayImport = UUID(uuidString: "11111111-0000-4000-8000-000000000004")!
    static let stayAction = UUID(uuidString: "11111111-0000-4000-8000-0000000000a4")!
    static let daysOut = UUID(uuidString: "33333333-0000-4000-8000-000000000001")!
    fileprivate static let newThingItem = "22222222-0000-4000-8000-000000000061"
    private static let concertPlan = "22222222-0000-4000-8000-000000000031"
    private static let stayPlan = "22222222-0000-4000-8000-000000000041"
    private static let stayTrip = "22222222-0000-4000-8000-000000000042"

    /// The further concerts of `-clearlist.uiTestSeedRepeats`: import, action and plan ids end in b1 to b3.
    private static var repeats: [(importID: UUID, actionID: UUID, plan: String)] {
        guard UserDefaults.standard.bool(forKey: "clearlist.uiTestSeedRepeats") else { return [] }
        return (1...3).compactMap { n in
            guard let importID = UUID(uuidString: "11111111-0000-4000-8000-00000000001\(n)"),
                  let actionID = UUID(uuidString: "11111111-0000-4000-8000-0000000000b\(n)") else { return nil }
            return (importID, actionID, "22222222-0000-4000-8000-00000000005\(n)")
        }
    }

    /// A clean list to save to, and nothing left from an earlier run.
    @MainActor static func seedPlaces(_ context: ModelContext) {
        for id in ([concertPlan, stayPlan, newThingItem] + (0..<9).map(shoppingItem) + repeats.map(\.plan)).compactMap(UUID.init(uuidString:)) {
            for item in (try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id }))) ?? [] { context.delete(item) }
        }
        for id in [daysOut, UUID(uuidString: stayTrip)!] {
            for list in (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id }))) ?? [] { context.delete(list) }
        }
        // The list the last run made for the new thing.
        if UserDefaults.standard.bool(forKey: newThingKey) {
            for list in (try? context.fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.name == "Stargazing" }))) ?? [] { context.delete(list) }
        }
        let list = ClearList(name: "Days Out", emoji: "🎟️")
        list.id = daysOut
        context.insert(list)
        for operation in (try? context.fetch(FetchDescriptor<AppliedInboxOperation>())) ?? []
        where operation.accountScope == InboxApplier.markerScope(scope) { context.delete(operation) }
        try? context.save()
        InboxChoiceJournal.removeAll(scope: scope, defaults: .standard)
        InboxLearningStore.removeAll(scope: scope, defaults: .standard)
        InboxAppliedLedger.removeAll(scope: scope, defaults: .standard)
        InboxCalendarKept.removeAll(scope: scope, defaults: .standard)
    }

    fileprivate static func bookings() -> [(importID: UUID, actionID: UUID, title: String, payload: [String: Any], apply: [String: Any], details: [String: Any])] {
        func concert(_ importID: UUID, _ actionID: UUID, plan: String, day: String)
            -> (importID: UUID, actionID: UUID, title: String, payload: [String: Any], apply: [String: Any], details: [String: Any]) {
            let event: [String: Any] = ["kind": "event", "title": "The Lanterns", "starts_at": "\(day)T19:30:00+00:00", "place": "Town Hall"]
            return (importID, actionID, "The Lanterns tickets",
                    ["new_ids": ["plans": [plan]], "plans": [event]],
                    ["kind": "event.create", "payload": ["new_ids": ["events": [plan]], "events": [event]]],
                    ["type": "event", "subtype": "concert", "provider": "ticketmaster", "provider_claimed": true,
                     "shape": ["input": ["type": "concert", "title": "The Lanterns", "start": ["date": day, "time": "19:30", "zone": "Europe/London"]],
                               "result": ["decision": "event", "reason": "shortItem", "problems": [] as [String]]],
                     "facts": [["plan": plan, "type": "concert", "title": "The Lanterns", "startDate": day, "startTime": "19:30", "startZone": "Europe/London"]]])
        }
        let stay: [String: Any] = ["kind": "hotel", "title": "Harbour Hotel", "start_date": "2027-04-02", "end_date": "2027-04-04", "place": "Whitby"]
        let stayPayload: [String: Any] = ["new_ids": ["plans": [stayPlan], "trip": stayTrip], "new_trip": ["title": "Whitby"], "plans": [stay]]
        let further = repeats.enumerated().map { concert($0.element.importID, $0.element.actionID, plan: $0.element.plan, day: "2027-03-1\($0.offset + 3)") }
        return [
            concert(concertImport, concertAction, plan: concertPlan, day: "2027-03-12"),
            (stayImport, stayAction, "Harbour Hotel booking", stayPayload, ["kind": "trip.add_plans", "payload": stayPayload],
             ["type": "travel", "subtype": "hotel",
              "shape": ["input": ["type": "hotel", "title": "Harbour Hotel", "start": ["date": "2027-04-02"], "end": ["date": "2027-04-04"], "place": ["city": "Whitby"]],
                        "result": ["decision": "newTrip", "reason": "multiDay", "problems": [] as [String]]],
              "facts": [] as [Any]]),
        ] + further
    }

    /// Cache and server for this launch.
    @MainActor static let server = FakeInboxServer()

    static var cacheDirectory: URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-uitest", isDirectory: true)
        try? FileManager.default.removeItem(at: url)
        return url
    }
}

/// A calendar in memory.
nonisolated final class UITestPhoneCalendar: InboxPhoneCalendar, @unchecked Sendable {
    private let lock = NSLock()
    private var granted: InboxCalendarAccess
    private var saved: [String: InboxKeptEvent] = [:]
    private let others: [CalendarClashEvent]

    nonisolated init(seeded: Bool) {
        granted = seeded ? .notAsked : .refused
        // 19:00 UTC on 12 March 2027; the concert starts at 19:30.
        let start = 1_804_878_000
        others = seeded ? [CalendarClashEvent(id: "swimming", title: "Swimming", start: start, end: start + 3600,
                                              allDay: false, busy: true, declined: false, cancelled: false)] : []
    }

    nonisolated private func locked<T>(_ work: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return work()
    }

    nonisolated func access() -> InboxCalendarAccess { locked { granted } }
    nonisolated func requestAccess() async -> Bool { locked { granted = .full; return true } }

    nonisolated func events(from: Int, to: Int) async -> [CalendarClashEvent] {
        locked {
            (others + saved.values.map {
                CalendarClashEvent(id: $0.id, title: $0.title, start: $0.start, end: $0.end, allDay: $0.allDay, busy: true,
                                   declined: false, cancelled: false)
            }).filter { $0.start < to && $0.end > from }
        }
    }

    nonisolated func event(id: String) async -> InboxFoundEvent? {
        locked { saved[id].map { InboxFoundEvent(event: $0, repeats: false, hasGuests: false) } }
    }

    nonisolated func found(from: Int, to: Int) async -> [InboxFoundEvent] {
        locked {
            saved.values.filter { $0.start < to && $0.end > from }.map { InboxFoundEvent(event: $0, repeats: false, hasGuests: false) }
        }
    }

    nonisolated func remove(id: String) async -> Bool { locked { saved.removeValue(forKey: id) != nil } }

    nonisolated func add(_ draft: CalendarDraft) -> String {
        locked {
            let id = UUID().uuidString
            saved[id] = InboxKeptEvent(id: id, title: draft.title, start: draft.eventKitStart, end: draft.eventKitEnd,
                                       allDay: draft.allDay)
            return id
        }
    }
}

#if canImport(EventKitUI) && canImport(UIKit)
/// Stands in for the system's event editor with the seeded calendar.
struct UITestCalendarEditor: View {
    let calendar: UITestPhoneCalendar
    let draft: CalendarDraft
    let onFinish: (CalendarEventEditor.Outcome, String?) -> Void

    var body: some View {
        VStack(spacing: 24) {
            Text(draft.title)
            Button("Add") { onFinish(.saved, calendar.add(draft)) }
                .accessibilityIdentifier("uitest-calendar-add")
            Button("Cancel") { onFinish(.cancelled, nil) }
                .accessibilityIdentifier("uitest-calendar-cancel")
        }
        .frame(minHeight: 44)
        .padding()
    }
}
#endif

/// `inbox_state`, `inbox_decide` and `inbox_undo` over a handful of rows, as JSON the real decoder reads.
@MainActor
final class FakeInboxServer: InboxTransport {
    private var imports: [UUID: [String: Any]] = [:]
    private var actions: [UUID: [String: Any]] = [:]
    private var failsOnceEmpty = UserDefaults.standard.bool(forKey: UITestInboxSeed.failsOnceKey)

    init() {
        if UITestInboxSeed.choosing {
            for (index, booking) in UITestInboxSeed.bookings().enumerated() {
                let now = ISO8601DateFormatter().string(from: Date().addingTimeInterval(-300 * Double(index + 1)))
                imports[booking.importID] = ["id": booking.importID.uuidString.lowercased(), "channel": "ios_share", "kind": "file",
                                             "status": "needs_review", "source": ["title": booking.title], "captured_at": now,
                                             "created_at": now, "details": booking.details]
                actions[booking.actionID] = ["id": booking.actionID.uuidString.lowercased(),
                                             "import_id": booking.importID.uuidString.lowercased(), "ordinal": 0,
                                             "kind": "trip.add_plans", "payload": booking.payload, "apply": booking.apply,
                                             "policy": "review", "state": "proposed", "version": 1, "created_at": now]
            }
            if UserDefaults.standard.bool(forKey: UITestInboxSeed.newThingKey) {
                let id = UITestInboxSeed.newThingImport, action = UITestInboxSeed.newThingAction
                let now = ISO8601DateFormatter().string(from: Date())
                imports[id] = ["id": id.uuidString.lowercased(), "channel": "ios_share", "kind": "file", "status": "needs_review",
                               "source": ["title": "Photo.jpg"], "captured_at": now, "created_at": now,
                               "understanding": ["subjects": [["belongs": ["stargazing", "hobbies"]]]]]
                let payload: [String: Any] = ["new_ids": ["item": UITestInboxSeed.newThingItem], "title": "Telescope", "facts": ["v": 1]]
                actions[action] = ["id": action.uuidString.lowercased(), "import_id": id.uuidString.lowercased(), "ordinal": 0, "kind": "item.save",
                                   "payload": payload, "apply": ["kind": "item.save", "payload": payload],
                                   "policy": "review", "state": "proposed", "version": 1, "created_at": now]
            }
            let shopping = UITestInboxSeed.shopping
            for (n, name) in ["Graphic", "Heavyweight", "Striped", "Vintage", "Ribbed", "Soft", "Boxy"].enumerated().prefix(shopping > 0 ? shopping + 2 : 0) {
                let id = UITestInboxSeed.shoppingAction(n).uuidString.lowercased(), isPlaced = n < shopping
                let now = ISO8601DateFormatter().string(from: Date().addingTimeInterval(-3600 + 60 * Double(n)))
                imports[UITestInboxSeed.shoppingAction(n)] = ["id": id, "channel": "ios_safari", "kind": "url", "status": isPlaced ? "filed" : "needs_review",
                                                              "source": ["title": "\(name) T-Shirt"], "captured_at": now, "created_at": now]
                let payload: [String: Any] = ["new_ids": ["item": UITestInboxSeed.shoppingItem(n)], "url": "https://www.example.com/p/\(n)",
                                              "title": "\(name) T-Shirt | Harbour & Pine"]
                var action: [String: Any] = ["id": id, "import_id": id, "ordinal": 0, "kind": "list.add_link", "payload": payload, "policy": "review",
                                             "apply": ["kind": "list.add_link", "payload": payload], "state": isPlaced ? "applied" : "proposed",
                                             "version": 1, "created_at": now, "updated_at": now]
                if isPlaced { action["destination"] = ["calendar": false, "kind": "list", "id": UITestInboxSeed.daysOut.uuidString.lowercased()] as [String: Any] }
                actions[UITestInboxSeed.shoppingAction(n)] = action
            }
            return
        }
        // The link arrived five minutes ago and the receipt ten, so the sheet lists the link first.
        func add(_ importID: UUID, _ actionID: UUID, minutes: Double, kind: String, channel: String, title: String, payload: [String: Any]) {
            let now = ISO8601DateFormatter().string(from: Date().addingTimeInterval(-60 * minutes))
            imports[importID] = ["id": importID.uuidString.lowercased(), "channel": channel, "kind": kind == "list.add_link" ? "url" : "file",
                                 "status": "needs_review", "source": ["title": title], "captured_at": now, "created_at": now]
            actions[actionID] = ["id": actionID.uuidString.lowercased(), "import_id": importID.uuidString.lowercased(), "ordinal": 0,
                                 "kind": kind, "payload": payload, "policy": "review", "state": "proposed", "version": 1, "created_at": now]
        }
        add(UITestInboxSeed.linkImport, UITestInboxSeed.linkAction, minutes: 5, kind: "list.add_link", channel: "ios_safari", title: "Kettle",
            payload: ["new_ids": ["item": "22222222-0000-4000-8000-000000000001"], "url": "https://www.example.com/kettle", "title": "Kettle"])
        add(UITestInboxSeed.receiptImport, UITestInboxSeed.receiptAction, minutes: 10, kind: "receipt.create", channel: "ios_share", title: "Corner Shop",
            payload: ["new_ids": ["receipt": "22222222-0000-4000-8000-000000000002", "items": ["22222222-0000-4000-8000-000000000003"]],
                      "merchant": "Corner Shop", "purchased_on": "2026-12-01", "currency": "GBP", "total_minor": 350,
                      "items": [["name": "Milk", "total_minor": 350]]])
        if UserDefaults.standard.bool(forKey: UITestInboxSeed.nothingFoundKey) {
            let id = UITestInboxSeed.emptyImport, now = ISO8601DateFormatter().string(from: Date())
            imports[id] = ["id": id.uuidString.lowercased(), "channel": "ios_share", "kind": "file", "status": "needs_review",
                           "source": ["title": "Page.png"], "captured_at": now, "created_at": now]
        }
    }

    private var unresolved: Int {
        imports.values.filter { ["needs_review", "failed", "quota_held", "consent_held"].contains($0["status"] as? String ?? "") }.count
    }

    private func json(_ object: Any) -> (status: Int, data: Data) {
        (200, (try? JSONSerialization.data(withJSONObject: object)) ?? Data())
    }

    private func refusal(_ hint: String) -> (status: Int, data: Data) {
        (409, (try? JSONSerialization.data(withJSONObject: ["hint": hint])) ?? Data())
    }

    func rpc(_ name: String, _ body: [String: Any]) async throws -> (status: Int, data: Data) {
        if UITestInboxSeed.choosing, let reply = choiceCall(name, body) { return reply }
        switch name {
        case "inbox_state":
            if failsOnceEmpty, unresolved == 0 {
                failsOnceEmpty = false
                throw URLError(.notConnectedToInternet)
            }
            return json(["cursor": "1", "more": false, "unresolved": unresolved, "counts": [:] as [String: Int],
                         "imports": Array(imports.values), "actions": Array(actions.values)])
        case "inbox_decide":
            guard let id = (body["p_action"] as? String).flatMap(UUID.init(uuidString:)), var action = actions[id],
                  let decision = body["p_decision"] as? String else { return refusal("invalid_request") }
            guard action["version"] as? Int == body["p_version"] as? Int else { return refusal("stale_version") }
            guard action["state"] as? String == "proposed" else { return refusal("invalid_state") }
            switch decision {
            case "dismiss":
                action["state"] = "dismissed"
                settle(action, import: "dismissed")
            case "confirm", "correct":
                if decision == "correct", let payload = body["p_payload"] { action["payload"] = payload }
                action["state"] = "applied"
                settle(action, import: "filed")
            default:
                return refusal("invalid_request")
            }
            return reply(id)
        case "inbox_mark_reviewed":
            guard let id = (body["p_action"] as? String).flatMap(UUID.init(uuidString:)), var action = actions[id] else { return refusal("not_found") }
            guard action["version"] as? Int == body["p_version"] as? Int else { return refusal("stale_version") }
            action["state"] = "dismissed"
            settle(action, import: "dismissed")
            return reply(id)
        case "inbox_dismiss_import":
            guard let id = (body["p_import"] as? String).flatMap(UUID.init(uuidString:)), imports[id] != nil else { return refusal("not_found") }
            imports[id]?["status"] = "dismissed"
            return json(["import": imports[id] as Any, "unresolved": unresolved])
        case "inbox_undo":
            guard let id = (body["p_action"] as? String).flatMap(UUID.init(uuidString:)), var action = actions[id] else { return refusal("not_found") }
            guard action["version"] as? Int == body["p_version"] as? Int else { return refusal("stale_version") }
            guard action["state"] as? String == "applied" else { return refusal("invalid_state") }
            action["state"] = "undone"
            action["undo_id"] = UUID().uuidString.lowercased()
            settle(action, import: "undone")
            return reply(id)
        case "inbox_rule_from_action":
            guard let id = (body["p_action"] as? String).flatMap(UUID.init(uuidString:)), let action = actions[id] else { return refusal("not_found") }
            guard action["state"] as? String == "applied" else { return refusal("invalid_state") }
            let receipt = action["kind"] as? String == "receipt.create"
            return json(["rule": ["id": UUID().uuidString.lowercased(), "origin": "explicit", "domain": receipt ? "receipt" : "link",
                                  "signal": receipt ? "merchant" : "host", "value_key": receipt ? "cornershop" : "example.com",
                                  "label": receipt ? "Corner Shop" : "example.com", "outcome": body["p_outcome"] as? String ?? "file",
                                  "fields": [:] as [String: Any], "version": 1, "state": "active", "needed": 0, "support": 1, "against": 0,
                                  "explanation": "You said to always file this. You still confirm each one while automatic filing is off."]])
        default:
            return refusal("invalid_request")
        }
    }

    private func choiceCall(_ name: String, _ body: [String: Any]) -> (status: Int, data: Data)? {
        let id = (body["p_action"] as? String).flatMap(UUID.init(uuidString:))
        switch name {
        case "inbox_state_v2":
            return json(["cursor": "1", "more": false, "unresolved": unresolved, "counts": [:] as [String: Int],
                         "imports": Array(imports.values), "actions": Array(actions.values), "v": 2, "destinations": true])
        case "inbox_autonomy":
            return json(["event", "travel"].map { ["type": $0, "level": NSNull(), "can_file": $0 == "travel"] as [String: Any] })
        case "inbox_choose":
            guard let id, var action = actions[id] else { return refusal("not_found") }
            var destination = body["p_destination"] as? [String: Any] ?? [:]
            destination["shared"] = false
            action["destination"] = destination
            action["state"] = "applying"
            action["claim_device"] = body["p_device"]
            action["version"] = (action["version"] as? Int ?? 1) + 1
            actions[id] = action
            return reply(id)
        case "inbox_ack_choice":
            guard let id, var action = actions[id], var destination = action["destination"] as? [String: Any] else { return refusal("not_chosen") }
            let calendar = body["p_calendar"] as? String
            if calendar == "cancelled", destination["kind"] is NSNull {
                action["asked_again"] = destination.merging(["reason": "cancelled"]) { _, new in new }
                action["destination"] = NSNull()
                action["state"] = "proposed"
                action["version"] = (action["version"] as? Int ?? 1) + 1
                actions[id] = action
                return reply(id)
            }
            if let calendar { destination["calendar_outcome"] = calendar }
            action["destination"] = destination
            if let applied = body["p_applied"] { action["applied_ids"] = applied }
            action["state"] = "applied"
            actions[id] = action
            settle(action, import: "filed")
            return reply(id)
        default:
            return nil
        }
    }

    private func settle(_ action: [String: Any], import status: String) {
        var action = action
        action["version"] = (action["version"] as? Int ?? 1) + 1
        guard let id = (action["id"] as? String).flatMap(UUID.init(uuidString:)),
              let importID = (action["import_id"] as? String).flatMap(UUID.init(uuidString:)) else { return }
        actions[id] = action
        imports[importID]?["status"] = status
    }

    private func reply(_ id: UUID) -> (status: Int, data: Data) {
        guard let action = actions[id], let importID = (action["import_id"] as? String).flatMap(UUID.init(uuidString:)) else { return refusal("not_found") }
        let row: Any = imports[importID] ?? NSNull()
        return json(["action": action, "import": row, "unresolved": unresolved])
    }
}
#endif
