//
//  InboxNotifyTests.swift
//  ClearlistTests
//
//  Smart Inbox notifications on the device (S2-13): how the preferences are read, the two RPC calls the Settings toggles
//  make against a fake server, what a tapped digest or urgent alert asks to open, and when the background pull runs.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
private final class NotifyFakeTransport: InboxTransport {
    private(set) var calls: [(name: String, body: [String: Any])] = []
    var prefs = ["digest": false, "digest_time": "08:00", "time_zone": "Europe/London", "urgent_alerts": true] as [String: Any]
    var status = 200

    func rpc(_ name: String, _ body: [String: Any]) async throws -> (status: Int, data: Data) {
        calls.append((name, body))
        if status != 200 { return (status, Data("{\"hint\":\"invalid_request\"}".utf8)) }
        if name == "inbox_set_notify_prefs", let patch = body["p_prefs"] as? [String: Any] { for (key, value) in patch { prefs[key] = value } }
        return (200, try JSONSerialization.data(withJSONObject: prefs))
    }
}

@MainActor
@Suite struct InboxNotifyTests {
    @Test func readsThePreferencesTheServerAnswers() throws {
        let data = Data(#"{"digest":true,"digest_time":"07:45","time_zone":"Europe/London","time_zone_source":"set","urgent_alerts":false,"next_digest_at":null}"#.utf8)
        let prefs = try #require(InboxNotifyPrefs(data: data))
        #expect(prefs.digest && prefs.digestTime == "07:45" && !prefs.urgentAlerts && prefs.timeZone == "Europe/London")
        // Defaults when a key is missing or wrong: the digest off, 08:00, urgent alerts on.
        let bare = try #require(InboxNotifyPrefs(data: Data(#"{"digest_time":"25:00"}"#.utf8)))
        #expect(!bare.digest && bare.digestTime == "08:00" && bare.urgentAlerts)
        #expect(InboxNotifyPrefs(data: Data("[]".utf8)) == nil)
        #expect(InboxNotifyPrefs.text(hour: 7, minute: 5) == "07:05")
        #expect(InboxNotifyPrefs.parse("7:05") == nil && InboxNotifyPrefs.parse("23:59")?.hour == 23)
    }

    @Test func theTogglesCallThePreferenceRPCs() async {
        let server = NotifyFakeTransport()
        let model = InboxNotifyModel(api: InboxNotifyAPI(transport: server))
        await model.load()
        #expect(model.isLoaded && !model.prefs.digest && model.prefs.urgentAlerts)
        await model.setDigest(true)
        await model.setDigestTime(hour: 7, minute: 30)
        await model.setUrgentAlerts(false)
        #expect(server.calls.map(\.name) == ["inbox_get_notify_prefs", "inbox_set_notify_prefs", "inbox_set_notify_prefs", "inbox_set_notify_prefs"])
        #expect(server.calls[1].body["p_prefs"] as? [String: Bool] == ["digest": true])
        #expect(server.calls[2].body["p_prefs"] as? [String: String] == ["digest_time": "07:30"])
        #expect(server.calls[3].body["p_prefs"] as? [String: Bool] == ["urgent_alerts": false])
        #expect(model.prefs.digest && model.prefs.digestTime == "07:30" && !model.prefs.urgentAlerts)
        #expect(model.message == nil)
    }

    @Test func aRefusedSaveKeepsTheOldValuesAndSaysSo() async {
        let server = NotifyFakeTransport()
        let model = InboxNotifyModel(api: InboxNotifyAPI(transport: server))
        await model.load()
        server.status = 400
        await model.setDigest(true)
        #expect(!model.prefs.digest)
        #expect(model.message == "ClearList couldn't save that. Check your connection and try again.")
        #expect(!model.isSaving)
    }

    @Test func aTappedDigestOrUrgentAlertOpensTheInbox() throws {
        let id = UUID().uuidString
        let urgent = try #require(InboxNotifyRoute(userInfo: ["inbox": "urgent", "importID": id.uppercased(), "aps": ["alert": "x"]]))
        #expect(urgent.kind == "urgent" && urgent.importID == id.lowercased())
        let digest = try #require(InboxNotifyRoute(userInfo: ["inbox": "digest", "importID": "not-a-uuid"]))
        #expect(digest.importID == nil)
        #expect(InboxNotifyRoute(userInfo: ["inbox": "other"]) == nil)
        #expect(InboxNotifyRoute(userInfo: ["listID": UUID().uuidString]) == nil, "a list alert keeps its own route")

        let defaults = try #require(UserDefaults(suiteName: "inbox-notify-\(UUID().uuidString)"))
        #expect(InboxNotifyRoute.consume(in: defaults).open == false)
        urgent.store(in: defaults)
        let first = InboxNotifyRoute.consume(in: defaults)
        #expect(first.open && first.importID == id.lowercased())
        #expect(InboxNotifyRoute.consume(in: defaults).open == false, "one tap opens it once")
        digest.store(in: defaults)
        #expect(InboxNotifyRoute.consume(in: defaults) == (true, nil))
        // An AlertRoute never reads a Smart Inbox push: it has no list.
        #expect(AlertRoute(userInfo: ["inbox": "digest"]) == nil)
    }

    @Test func theBackgroundPullRunsOnlyForASignedInAccountWithSmartFilingOn() async {
        var pulls = 0
        #expect(await InboxBackgroundRefresh.pull(enabled: false, scope: "alice") { pulls += 1 } == false)
        #expect(await InboxBackgroundRefresh.pull(enabled: true, scope: nil) { pulls += 1 } == false)
        #expect(await InboxBackgroundRefresh.pull(enabled: true, scope: "guest") { pulls += 1 } == false)
        #expect(pulls == 0)
        #expect(await InboxBackgroundRefresh.pull(enabled: true, scope: "alice") { pulls += 1 } == true)
        #expect(pulls == 1)
        #expect(InboxBackgroundRefresh.identifier == "com.mwbm.Clearlist.inbox-refresh")
    }
}
