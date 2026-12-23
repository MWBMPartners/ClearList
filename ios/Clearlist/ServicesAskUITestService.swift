//
//  ServicesAskUITestService.swift
//  Clearlist
//
//  A stand-in for the `assistant` function for UI tests (`-clearlist.uiTestAsk YES`): nothing leaves the device.
//  Not in release builds.
//

#if DEBUG
import Foundation

@MainActor
final class UITestAskService: AskTransport {
    static let shared = UITestAskService()
    static var isActive: Bool { UserDefaults.standard.bool(forKey: "clearlist.uiTestAsk") }

    private var consented = false
    private var readsLists = false
    private var locks: [String: String] = [:]

    func post(_ body: [String: Any], timeout: TimeInterval) async throws -> (status: Int, data: Data) {
        var reply: [String: Any] = ["v": 1]
        let op = body["op"] as? String
        switch op {
        case "status", "consent":
            if op == "consent" { consented = !(body["version"] is NSNull) }
            reply.merge(["available": true, "consent": consented, "consent_version": 1]) { _, new in new }
        case "lists_status", "lists_consent":
            if op == "lists_consent" { readsLists = !(body["version"] is NSNull) }
            reply.merge(["available": true, "consent": readsLists, "consent_version": 2, "agreed": readsLists ? 2 : NSNull(), "menu": true,
                         "private": locks.map { ["id": $0.key, "state": $0.value] }] as [String: Any]) { _, new in new }
        case "lists_private":
            for row in body["set"] as? [[String: String]] ?? [] {
                if let id = row["id"] { locks[id] = row["state"] == "auto" ? nil : row["state"] }
            }
            reply["private"] = locks.map { ["id": $0.key, "state": $0.value] }
        case "lists_menu":
            reply.merge(["kept": (body["lists"] as? [Any])?.count ?? 0, "left_out": [Any]()]) { _, new in new }
        case "lists":
            let lists = body["lists"] as? [[String: Any]] ?? []
            reply["lists"] = lists.map { ["id": $0["id"] ?? "", "words": ["weekly shop", "cooking at home"]] as [String: Any] }
        case "ask":
            // `-clearlist.uiTestAskOutage YES`: the question can't get through.
            if UserDefaults.standard.bool(forKey: "clearlist.uiTestAskOutage") { throw URLError(.notConnectedToInternet) }
            let request = body["request"] as? [String: Any]
            let list = (request?["context"] as? [[String: Any]])?.first { $0["type"] as? String == "list" }
            let target: [String: Any] = ["type": "list", "id": list?["id"] ?? "", "revision": list?["revision"] ?? "",
                                         "shared": list?["shared"] ?? false]
            let proposal: [String: Any] = ["action": "item.add", "target": target, "params": ["items": ["Test olive oil"]],
                                           "risk": "private", "needsApproval": true, "sources": ["L1"]]
            reply.merge(["schemaVersion": 1, "requestId": request?["requestId"] ?? "", "kind": "action_proposals",
                         "text": "You could add olive oil.", "fields": [Any](), "proposals": [proposal], "missing": [Any](),
                         "contradictions": [Any](), "sources": ["L1"], "approvals": ["test-token"]]) { _, new in new }
        case "approve":
            reply.merge(["state": "device", "undo": NSNull(), "key": "uitest-\(body["requestId"] ?? "")"]) { _, new in new }
        default:
            return (422, Data(#"{"code":"invalid_request"}"#.utf8))
        }
        return (200, try JSONSerialization.data(withJSONObject: reply))
    }
}
#endif
