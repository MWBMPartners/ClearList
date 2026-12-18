//
//  InboxExportTests.swift
//  ClearlistTests
//
//  Smart Inbox settings for data (S2-14): the retention choice, the export's paging and the file it writes then removes,
//  and the delete flow (server first, then this device). A fake server stands in for inbox-api and the RPCs.
//

import Foundation
import Testing
@testable import Clearlist

@MainActor
private final class ExportFakeServer {
    private(set) var calls: [(path: String, body: [String: Any])] = []
    var pages: [[String: Any]] = []
    var status = 200
    var deleteStatus = 200

    func send(_ path: String, _ body: [String: Any]) async throws -> (status: Int, data: Data) {
        calls.append((path, body))
        if path.hasSuffix("inbox_delete_my_data") { return (deleteStatus, Data("{}".utf8)) }
        if status != 200 { return (status, Data(#"{"hint":"unknown"}"#.utf8)) }
        let index = body["cursor"] as? String == nil ? 0 : Int((body["cursor"] as? String) ?? "0") ?? 0
        return (200, try JSONSerialization.data(withJSONObject: pages[index]))
    }

    /// Three pages of one import each; the middle cursor is "1", then "2".
    static func threePages() -> ExportFakeServer {
        let server = ExportFakeServer()
        func page(_ n: Int, more: Bool) -> [String: Any] {
            var object: [String: Any] = ["v": 1, "generated_at": "2026-12-18T10:00:00Z", "owner_id": "owner",
                                         "more": more, "imports": [["import": ["id": "import-\(n)"]]],
                                         "originals": [["import_id": "import-\(n)", "attachment_id": "a\(n)", "mime": "application/pdf",
                                                        "url": "https://signed.example/\(n)?token=secret", "expires_in": 600]]]
            object["cursor"] = more ? "\(n + 1)" : NSNull()
            object["account"] = n == 0 ? ["settings": ["retention_days": 30]] : NSNull()
            return object
        }
        server.pages = [page(0, more: true), page(1, more: true), page(2, more: false)]
        return server
    }
}

@MainActor
@Suite struct InboxExportTests {
    private func scratch() throws -> URL {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-export-tests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        return url
    }

    @Test func exportPagesUntilTheServerSaysThereIsNoMore() async throws {
        let server = ExportFakeServer.threePages()
        let built = try await InboxExportBuilder.build(api: InboxExportAPI(send: server.send))
        #expect(server.calls.count == 3)
        #expect(server.calls.allSatisfy { $0.path == "/functions/v1/inbox-api" && $0.body["op"] as? String == "export" && $0.body["limit"] as? Int == 25 })
        #expect(server.calls.map { $0.body["cursor"] as? String } == [nil, "1", "2"])
        #expect(built.imports == 3 && built.originals == 3)
        let document = try #require(try JSONSerialization.jsonObject(with: built.json) as? [String: Any])
        #expect(document["owner_id"] as? String == "owner")
        #expect((document["account"] as? [String: Any])?["settings"] != nil)
    }

    @Test func signedLinksNeverReachTheFile() async throws {
        let server = ExportFakeServer.threePages()
        let built = try await InboxExportBuilder.build(api: InboxExportAPI(send: server.send))
        let text = String(decoding: built.json, as: UTF8.self)
        #expect(!text.contains("signed.example") && !text.contains("token=secret") && !text.contains("expires_in"))
        #expect(text.contains("attachment_id"))
    }

    @Test func aCursorThatDoesNotMoveStopsTheExport() async {
        let server = ExportFakeServer()
        server.pages = [["more": true, "cursor": "0", "imports": []]]
        await #expect(throws: InboxAPIError.self) { try await InboxExportBuilder.build(api: InboxExportAPI(send: server.send)) }
        #expect(server.calls.count == 2)
    }

    @Test func theFileIsWrittenThenRemovedWhenTheSheetCloses() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let server = ExportFakeServer.threePages()
        let model = InboxDataModel(api: InboxExportAPI(send: server.send), tempDirectory: base, forgetDevice: {})
        await model.export()
        let files = try #require(model.shareFiles)
        #expect(files.urls.map(\.lastPathComponent) == ["clearlist-smart-inbox-export.json", "README.txt"])
        #expect(files.urls.allSatisfy { FileManager.default.fileExists(atPath: $0.path) })
        let json = try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: files.urls[0])) as? [String: Any])
        #expect((json["imports"] as? [Any])?.count == 3)
        #expect(try String(contentsOf: files.urls[1], encoding: .utf8).contains("Smart Inbox export"))
        model.exportFinished()
        #expect(model.shareFiles == nil)
        #expect(!FileManager.default.fileExists(atPath: files.directory.path))
        #expect(!model.isBusy && model.message == nil)
    }

    @Test func aLeftoverExportFolderIsClearedBeforeTheNextOne() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let stale = base.appendingPathComponent(InboxExportFiles.folderPrefix + "old", isDirectory: true)
        try FileManager.default.createDirectory(at: stale, withIntermediateDirectories: true)
        let other = base.appendingPathComponent("keep-me", isDirectory: true)
        try FileManager.default.createDirectory(at: other, withIntermediateDirectories: true)
        let model = InboxDataModel(api: InboxExportAPI(send: ExportFakeServer.threePages().send), tempDirectory: base, forgetDevice: {})
        await model.export()
        #expect(!FileManager.default.fileExists(atPath: stale.path) && FileManager.default.fileExists(atPath: other.path))
        model.exportFinished()
    }

    @Test func aFailedExportWritesNothingAndSaysSo() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let server = ExportFakeServer()
        server.status = 503
        let model = InboxDataModel(api: InboxExportAPI(send: server.send), tempDirectory: base, forgetDevice: {})
        await model.export()
        #expect(model.shareFiles == nil && model.isFailure && model.message != nil)
        #expect(try FileManager.default.contentsOfDirectory(atPath: base.path).isEmpty)
    }

    @Test func deleteCallsTheServerThenTheDevice() async {
        let server = ExportFakeServer()
        var order: [String] = []
        let api = InboxExportAPI { path, body in
            order.append("server")
            return try await server.send(path, body)
        }
        let model = InboxDataModel(api: api, tempDirectory: FileManager.default.temporaryDirectory, forgetDevice: { order.append("device") })
        await model.deleteAll()
        #expect(order == ["server", "device"])
        #expect(server.calls.map(\.path) == ["/rest/v1/rpc/inbox_delete_my_data"])
        #expect(!model.isFailure && model.message?.contains("deleted") == true && !model.isBusy)
    }

    @Test func aFailedServerDeleteLeavesTheDeviceAlone() async {
        let server = ExportFakeServer()
        server.deleteStatus = 500
        var forgot = false
        let model = InboxDataModel(api: InboxExportAPI(send: server.send), tempDirectory: FileManager.default.temporaryDirectory, forgetDevice: { forgot = true })
        await model.deleteAll()
        #expect(!forgot && model.isFailure && model.message != nil)
    }
}

@MainActor
@Suite struct InboxRetentionSettingTests {
    private func json(_ days: Int? = nil) -> Data {
        var object: [String: Any] = ["smart_filing": true, "default_lane": "instant", "auto_file": false,
                                     "consent": ["given": true, "current_version": 2]]
        if let days { object["retention_days"] = days }
        return (try? JSONSerialization.data(withJSONObject: object)) ?? Data()
    }

    @Test func retentionReadsAsThirtyDaysUntilTheServerSaysOtherwise() throws {
        #expect(try #require(InboxSettings(data: json())).retentionDays == 30)
        #expect(try #require(InboxSettings(data: json(90))).retentionDays == 90)
        #expect(try #require(InboxSettings(data: json(0))).retentionDays == 0)
        #expect(try #require(InboxSettings(data: json(45))).retentionDays == 30)
    }

    @Test func choosingARetentionSavesItThroughSetSettings() async {
        var server = 30
        var bodies: [[String: Any]] = []
        let api = InboxSettingsAPI { path, body in
            if path.hasSuffix("inbox_set_settings"), let patch = body["p_settings"] as? [String: Any] {
                bodies.append(patch)
                server = patch["retention_days"] as? Int ?? server
            }
            return (200, self.json(server))
        }
        let model = InboxSettingsModel(api: api, setDevice: { _ in })
        await model.load()
        await model.setRetention(0)
        #expect(model.settings.retentionDays == 0)
        await model.setRetention(90)
        #expect(model.settings.retentionDays == 90)
        await model.setRetention(14)
        #expect(bodies.count == 2 && bodies.allSatisfy { Set($0.keys) == ["retention_days"] })
    }

    @Test func aFailedRetentionSaveKeepsTheOldChoice() async {
        let api = InboxSettingsAPI { path, _ in path.hasSuffix("inbox_get_settings") ? (200, self.json(30)) : (500, Data()) }
        let model = InboxSettingsModel(api: api, setDevice: { _ in })
        await model.load()
        await model.setRetention(90)
        #expect(model.settings.retentionDays == 30 && model.message != nil)
    }
}

@Suite struct InboxCaptureHelpTests {
    @Test func theHelpCoversEachWayAndPromisesNoUniversalGesture() {
        let ids = InboxCaptureHelpView.topics.map(\.id)
        #expect(ids == ["action-button", "back-tap", "siri", "lock-screen", "safari"])
        let all = ([InboxCaptureHelpView.intro, InboxCaptureHelpView.footer] + InboxCaptureHelpView.topics.flatMap { [$0.note] + $0.steps }).joined(separator: " ")
        #expect(all.contains("depends on your iPhone") && all.contains("none of them works"))
        #expect(!all.lowercased().contains("any iphone") && !all.contains("Clearlist"))
        #expect(InboxCaptureHelpView.topics.allSatisfy { !$0.steps.isEmpty })
    }
}
