//
//  UtilitiesInboxUITestSeed.swift
//  Clearlist
//
//  Debug builds only (Smart Inbox S1-12): a small in-memory inbox server for the UI tests, so they never reach
//  Supabase. `-clearlist.uiTestSeedInbox YES` makes the inbox store read and write a fake server with:
//    • a shared link ("Kettle"), needs review: one `list.add_link` proposal (id `UITestInboxSeed.linkAction`)
//    • a scanned receipt ("Corner Shop"), needs review: one `receipt.create` proposal (`receiptAction`)
//  so the toolbar badge starts at 2. The fake answers `inbox_state`, `inbox_decide` (confirm, correct, dismiss) and
//  `inbox_undo` (and `inbox_rule_from_action`, which answers a made-up explicit rule) the way the server does, with versions and counts; a confirmed action comes back `applied` (the
//  device-side write is covered by the unit tests, not here). Without the argument nothing in the inbox changes:
//  the toolbar icon stays hidden.
//
//  The store runs as the account `uitest-inbox`; nothing is read from or written to the real inbox cache.
//

#if DEBUG
import Foundation

enum UITestInboxSeed {
    static let launchKey = "clearlist.uiTestSeedInbox"
    static let scope = "uitest-inbox"

    static let linkImport = UUID(uuidString: "11111111-0000-4000-8000-000000000001")!
    static let linkAction = UUID(uuidString: "11111111-0000-4000-8000-0000000000a1")!
    static let receiptImport = UUID(uuidString: "11111111-0000-4000-8000-000000000002")!
    static let receiptAction = UUID(uuidString: "11111111-0000-4000-8000-0000000000a2")!

    static var isActive: Bool { UserDefaults.standard.bool(forKey: launchKey) }

    /// Cache and server for this launch.
    @MainActor static let server = FakeInboxServer()

    static var cacheDirectory: URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-uitest", isDirectory: true)
        try? FileManager.default.removeItem(at: url)
        return url
    }
}

/// `inbox_state`, `inbox_decide` and `inbox_undo` over a handful of rows, as JSON the real decoder reads.
@MainActor
final class FakeInboxServer: InboxTransport {
    private var imports: [UUID: [String: Any]] = [:]
    private var actions: [UUID: [String: Any]] = [:]

    init() {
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
        switch name {
        case "inbox_state":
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
