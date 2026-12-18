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
    /// The account export's pages, by cursor index. Empty means the server lacks the RPC (404 PGRST202).
    var accountPages: [[String: Any]] = []
    var accountStatus = 200
    /// Every link the export downloaded, in order, and what each answers (status 200 and these bytes unless listed).
    private(set) var downloads: [URL] = []
    var downloadStatus: [String: Int] = [:]
    var downloadBytes = Data("original".utf8)
    var downloadThrows: Set<String> = []

    func download(_ url: URL) async throws -> (status: Int, file: URL) {
        downloads.append(url)
        if downloadThrows.contains(url.lastPathComponent) { throw URLError(.networkConnectionLost) }
        let file = FileManager.default.temporaryDirectory.appendingPathComponent("export-test-download-\(UUID().uuidString)")
        try downloadBytes.write(to: file)
        return (downloadStatus[url.lastPathComponent] ?? 200, file)
    }

    var api: InboxExportAPI { InboxExportAPI(send: send, download: download) }

    func send(_ path: String, _ body: [String: Any]) async throws -> (status: Int, data: Data) {
        calls.append((path, body))
        if path.hasSuffix("inbox_delete_my_data") { return (deleteStatus, Data("{}".utf8)) }
        if path.hasSuffix("clearlist_account_export") {
            if accountPages.isEmpty { return (404, Data(#"{"code":"PGRST202","message":"no function"}"#.utf8)) }
            if accountStatus != 200 { return (accountStatus, Data(#"{"code":"XX000"}"#.utf8)) }
            let cursor = body["p_cursor"] as? String
            return (200, try JSONSerialization.data(withJSONObject: accountPages[Int(cursor ?? "0") ?? 0]))
        }
        if status != 200 { return (status, Data(#"{"hint":"unknown"}"#.utf8)) }
        let index = body["cursor"] as? String == nil ? 0 : Int((body["cursor"] as? String) ?? "0") ?? 0
        return (200, try JSONSerialization.data(withJSONObject: pages[index]))
    }

    /// Two account pages: `lists` on both, `items` and an unknown section on one; `account` on the first only.
    func twoAccountPages(inbox: Bool) {
        accountPages = [
            ["v": 1, "generated_at": "2026-12-18T10:00:00Z", "user_id": "u1", "cursor": "1", "more": true,
             "account": ["profile": ["id": "u1"], "betas": ["smart_inbox": inbox ? ["user_id": "u1"] : NSNull(), "trip_ai": NSNull()],
                         "inbox": ["imports": inbox ? 3 : 0]],
             "sections": ["lists": [["id": "l1"]], "items": [["id": "i1"], ["id": "i2"]]]],
            ["v": 1, "generated_at": "2026-12-18T10:00:01Z", "user_id": "u1", "cursor": NSNull(), "more": false, "account": NSNull(),
             "sections": ["lists": [["id": "l2"]], "future_section": [["x": 1]]]],
        ]
    }

    /// Three pages of one import each; the middle cursor is "1", then "2".
    static func threePages() -> ExportFakeServer {
        let server = ExportFakeServer()
        func page(_ n: Int, more: Bool) -> [String: Any] {
            var object: [String: Any] = ["v": 1, "generated_at": "2026-12-18T10:00:00Z", "owner_id": "owner",
                                         "more": more, "imports": [["import": ["id": "import-\(n)"]]],
                                         "originals": [["import_id": "import-\(n)", "attachment_id": "a\(n)", "mime": "application/pdf",
                                                        "byte_size": 8, "url": "https://signed.example/\(n)?token=secret", "expires_in": 600]]]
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
        let folder = try scratch()
        defer { try? FileManager.default.removeItem(at: folder) }
        let built = try await InboxExportBuilder.build(api: server.api, folder: folder)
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
        let folder = try scratch()
        defer { try? FileManager.default.removeItem(at: folder) }
        let built = try await InboxExportBuilder.build(api: server.api, folder: folder)
        let text = String(decoding: built.json, as: UTF8.self)
        #expect(!text.contains("signed.example") && !text.contains("token=secret") && !text.contains("expires_in"))
        #expect(text.contains("attachment_id"))
    }

    @Test func aCursorThatDoesNotMoveStopsTheExport() async throws {
        let server = ExportFakeServer()
        server.pages = [["more": true, "cursor": "0", "imports": []]]
        let folder = try scratch()
        defer { try? FileManager.default.removeItem(at: folder) }
        await #expect(throws: InboxAPIError.self) { try await InboxExportBuilder.build(api: server.api, folder: folder) }
        #expect(server.calls.count == 2)
    }

    @Test func eachRetainedOriginalIsDownloadedThroughItsLinkIntoTheFolderWithTheLinkDropped() async throws {
        let server = ExportFakeServer.threePages()
        let folder = try scratch()
        defer { try? FileManager.default.removeItem(at: folder) }
        let built = try await InboxExportBuilder.build(api: server.api, folder: folder)
        #expect(server.downloads.map(\.absoluteString) == (0..<3).map { "https://signed.example/\($0)?token=secret" })
        #expect(built.included == 3 && built.missing.isEmpty)
        for n in 0..<3 {
            let file = folder.appendingPathComponent("originals/a\(n).pdf")
            #expect(try Data(contentsOf: file) == Data("original".utf8))
        }
        let document = try #require(try JSONSerialization.jsonObject(with: built.json) as? [String: Any])
        let originals = try #require(document["originals"] as? [[String: Any]])
        #expect(originals.map { $0["file"] as? String } == ["originals/a0.pdf", "originals/a1.pdf", "originals/a2.pdf"])
        #expect(originals.allSatisfy { $0["url"] == nil && $0["not_included"] == nil })
    }

    @Test func anOriginalThatFailsIsListedAndTheExportCarriesOn() async throws {
        let server = ExportFakeServer.threePages()
        // The download is keyed by the last path component of its link: "1" and "2".
        server.downloadStatus["1"] = 500
        server.downloadThrows = ["2"]
        let folder = try scratch()
        defer { try? FileManager.default.removeItem(at: folder) }
        let built = try await InboxExportBuilder.build(api: server.api, folder: folder)
        #expect(built.imports == 3 && built.included == 1)
        #expect(built.missing == [InboxExportMissing(importID: "import-1", attachmentID: "a1", reason: .failed),
                                  InboxExportMissing(importID: "import-2", attachmentID: "a2", reason: .failed)])
        #expect(!FileManager.default.fileExists(atPath: folder.appendingPathComponent("originals/a1.pdf").path))
        let readme = InboxExportFiles.readme(missing: built.missing)
        #expect(readme.contains("import import-1, attachment a1") && readme.contains("import import-2, attachment a2"))
        #expect(!readme.contains("signed.example") && !readme.contains("secret"))
        let document = try #require(try JSONSerialization.jsonObject(with: built.json) as? [String: Any])
        let originals = try #require(document["originals"] as? [[String: Any]])
        #expect(originals[0]["file"] != nil && originals[1]["file"] == nil && originals[1]["not_included"] as? String == "couldn't be downloaded")
    }

    @Test func theTotalSizeIsBoundedAndAnOverflowIsListedNotFetched() async throws {
        let server = ExportFakeServer.threePages()
        var pages = server.pages
        // The second original says it is over the per-file bound, the third over what is left of the total.
        func size(_ page: Int, _ bytes: Int64) {
            var object = pages[page]
            var originals = object["originals"] as! [[String: Any]]
            originals[0]["byte_size"] = bytes
            object["originals"] = originals
            pages[page] = object
        }
        size(0, InboxExportBuilder.maxOriginalBytes)
        size(1, InboxExportBuilder.maxOriginalBytes + 1)
        size(2, InboxExportBuilder.maxTotalBytes)
        server.pages = pages
        let folder = try scratch()
        defer { try? FileManager.default.removeItem(at: folder) }
        let built = try await InboxExportBuilder.build(api: server.api, folder: folder)
        #expect(built.missing.map(\.reason) == [.tooLarge, .tooLarge])
        #expect(server.downloads.count == 1, "only the one that fits is fetched")
    }

    @Test func aLinkThatIsMissingOrNotHttpsIsNeverFetched() async throws {
        let server = ExportFakeServer.threePages()
        var pages = server.pages
        func set(_ page: Int, _ key: String, _ value: Any?) {
            var object = pages[page]
            var originals = object["originals"] as! [[String: Any]]
            originals[0][key] = value
            object["originals"] = originals
            pages[page] = object
        }
        set(0, "url", NSNull())
        set(1, "url", "http://signed.example/1")
        set(2, "attachment_id", "../escape")
        server.pages = pages
        let folder = try scratch()
        defer { try? FileManager.default.removeItem(at: folder) }
        let built = try await InboxExportBuilder.build(api: server.api, folder: folder)
        #expect(server.downloads.isEmpty && built.missing.count == 3 && built.missing.allSatisfy { $0.reason == .noLink })
    }

    @Test func theExportIsOneZipThatIsRemovedWhenTheSheetCloses() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let server = ExportFakeServer.threePages()
        let model = InboxDataModel(api: server.api, tempDirectory: base, forgetDevice: {})
        await model.export()
        let files = try #require(model.shareFiles)
        #expect(files.urls.map(\.lastPathComponent) == [InboxExportFiles.zipName])
        #expect(FileManager.default.fileExists(atPath: files.urls[0].path))
        // The zip's signature, "PK": the system made it from the folder.
        #expect(try Data(contentsOf: files.urls[0]).prefix(2) == Data("PK".utf8))
        // The folder it was made from is already gone; only the zip is left to share.
        #expect(try FileManager.default.contentsOfDirectory(atPath: files.directory.path) == [InboxExportFiles.zipName])
        model.exportFinished()
        #expect(model.shareFiles == nil)
        #expect(!FileManager.default.fileExists(atPath: files.directory.path))
        #expect(try FileManager.default.contentsOfDirectory(atPath: base.path).isEmpty)
        #expect(!model.isBusy && model.message == nil)
    }

    @Test func theFolderHoldsTheJSONTheReadmeAndTheOriginalsBeforeItIsZipped() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let folders = try InboxExportFiles.makeFolders(in: base)
        let server = ExportFakeServer.threePages()
        let built = try await InboxExportBuilder.build(api: server.api, folder: folders.content)
        try Data(built.json).write(to: folders.content.appendingPathComponent(InboxExportFiles.jsonName))
        try Data(InboxExportFiles.readme(missing: built.missing).utf8).write(to: folders.content.appendingPathComponent(InboxExportFiles.readmeName))
        let names = try FileManager.default.contentsOfDirectory(atPath: folders.content.path).sorted()
        #expect(names == ["README.txt", "clearlist-smart-inbox-export.json", "originals"])
        #expect(InboxExportFiles.readme.contains("\"file\" path") && !InboxExportFiles.readme.contains("without the files themselves"))
    }

    @Test func aLeftoverExportFolderIsClearedBeforeTheNextOne() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let stale = base.appendingPathComponent(InboxExportFiles.folderPrefix + "old", isDirectory: true)
        try FileManager.default.createDirectory(at: stale, withIntermediateDirectories: true)
        let other = base.appendingPathComponent("keep-me", isDirectory: true)
        try FileManager.default.createDirectory(at: other, withIntermediateDirectories: true)
        let model = InboxDataModel(api: ExportFakeServer.threePages().api, tempDirectory: base, forgetDevice: {})
        await model.export()
        #expect(!FileManager.default.fileExists(atPath: stale.path) && FileManager.default.fileExists(atPath: other.path))
        model.exportFinished()
    }

    @Test func aFailedExportWritesNothingAndSaysSo() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let server = ExportFakeServer()
        server.status = 503
        let model = InboxDataModel(api: server.api, tempDirectory: base, forgetDevice: {})
        await model.export()
        #expect(model.shareFiles == nil && model.isFailure && model.message != nil)
        #expect(try FileManager.default.contentsOfDirectory(atPath: base.path).isEmpty)
    }

    // MARK: Download My Data (GDPR E-01)

    /// What the download's folder holds (the zip is made from it), built as the model builds it.
    private func folderFor(_ server: ExportFakeServer, in base: URL) async throws -> (names: Set<String>, readme: String, calls: [String]) {
        let folders = try InboxExportFiles.makeFolders(in: base)
        var account: AccountExportBuilder.Built?
        do { account = try await AccountExportBuilder.build(api: server.api) } catch AccountExportError.unavailable { account = nil }
        let built = (account?.inboxEnabled ?? true) ? try await InboxExportBuilder.build(api: server.api, folder: folders.content) : nil
        try InboxExportFiles.writeFiles(json: built?.json, accountJSON: account?.json, unavailable: account == nil,
                                        missing: built?.missing ?? [], content: folders.content)
        let names = Set(try FileManager.default.contentsOfDirectory(atPath: folders.content.path))
        let readme = try String(contentsOf: folders.content.appendingPathComponent(InboxExportFiles.readmeName), encoding: .utf8)
        return (names, readme, server.calls.map(\.path))
    }

    @Test func theAccountExportPagesWithTheCursorAndJoinsTheSections() async throws {
        let server = ExportFakeServer()
        server.twoAccountPages(inbox: false)
        let built = try await AccountExportBuilder.build(api: server.api)
        #expect(server.calls.map { $0.path } == Array(repeating: "/rest/v1/rpc/clearlist_account_export", count: 2))
        #expect(server.calls.map { $0.body["p_cursor"] as? String } == [nil, "1"])
        #expect(server.calls.allSatisfy { $0.body["p_limit"] as? Int == 500 })
        #expect(built.pages == 2 && built.rows == 5 && !built.inboxEnabled)
        let document = try #require(try JSONSerialization.jsonObject(with: built.json) as? [String: Any])
        #expect(document["user_id"] as? String == "u1" && (document["account"] as? [String: Any])?["profile"] != nil)
        let sections = try #require(document["sections"] as? [String: [[String: Any]]])
        #expect(sections["lists"]?.map { $0["id"] as? String } == ["l1", "l2"])
        #expect(sections["items"]?.count == 2)
        // A section this app doesn't know is kept.
        #expect(sections["future_section"]?.count == 1)
    }

    @Test func aMissingRPCIsUnavailableAndACursorThatStaysStopsTheExport() async throws {
        let server = ExportFakeServer()
        await #expect(throws: AccountExportError.unavailable) { try await AccountExportBuilder.build(api: server.api) }
        server.accountPages = [["more": true, "cursor": "0", "sections": [String: Any]()]]
        await #expect(throws: InboxAPIError.self) { try await AccountExportBuilder.build(api: server.api) }
        #expect(server.calls.count == 3)
    }

    @Test func theDownloadIsOneZipWithTheAccountJSONTheInboxFilesAndAReadmeForBoth() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let server = ExportFakeServer.threePages()
        server.twoAccountPages(inbox: true)
        let model = InboxDataModel(api: server.api, tempDirectory: base, forgetDevice: {})
        await model.export()
        let files = try #require(model.shareFiles)
        #expect(files.urls.map(\.lastPathComponent) == [InboxExportFiles.zipName])
        #expect(try Data(contentsOf: files.urls[0]).prefix(2) == Data("PK".utf8))
        model.exportFinished()
        let probe = ExportFakeServer.threePages()
        probe.twoAccountPages(inbox: true)
        let folder = try await folderFor(probe, in: base)
        #expect(folder.names == [InboxExportFiles.accountJSONName, InboxExportFiles.jsonName, InboxExportFiles.readmeName, "originals"])
        #expect(folder.readme.contains(InboxExportFiles.accountJSONName) && folder.readme.contains(InboxExportFiles.jsonName)
                && !folder.readme.contains("can't produce it yet"))
    }

    @Test func anAccountWithoutTheInboxGetsNoInboxFilesAndNoInboxCall() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let server = ExportFakeServer.threePages()
        server.twoAccountPages(inbox: false)
        let folder = try await folderFor(server, in: base)
        #expect(folder.names == [InboxExportFiles.accountJSONName, InboxExportFiles.readmeName])
        #expect(!folder.calls.contains { $0.hasSuffix("inbox-api") })
        #expect(!folder.readme.contains(InboxExportFiles.jsonName))
    }

    @Test func aServerWithoutTheRPCFallsBackToTheInboxOnlyZipAndTheReadmeSaysSo() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let folder = try await folderFor(ExportFakeServer.threePages(), in: base)
        #expect(folder.names == [InboxExportFiles.jsonName, InboxExportFiles.readmeName, "originals"])
        #expect(folder.readme.contains("can't produce it yet"))
        let model = InboxDataModel(api: ExportFakeServer.threePages().api, tempDirectory: base, forgetDevice: {})
        await model.export()
        #expect(model.shareFiles != nil && !model.isFailure)
        model.exportFinished()
    }

    @Test func anAccountExportFailureThatIsNotMissingStopsTheDownload() async throws {
        let base = try scratch()
        defer { try? FileManager.default.removeItem(at: base) }
        let server = ExportFakeServer.threePages()
        server.twoAccountPages(inbox: true)
        server.accountStatus = 503
        let model = InboxDataModel(api: server.api, tempDirectory: base, forgetDevice: {})
        await model.export()
        #expect(model.shareFiles == nil && model.isFailure)
        #expect(try FileManager.default.contentsOfDirectory(atPath: base.path).isEmpty)
    }

    @Test func theReadmeNamesEachFilePresent() {
        let both = InboxExportFiles.readme(parts: .init(account: true, inbox: true))
        #expect(both.contains("clearlist-account-export.json") && both.contains("clearlist-smart-inbox-export.json"))
        let accountOnly = InboxExportFiles.readme(parts: .init(account: true, inbox: false))
        #expect(!accountOnly.contains("clearlist-smart-inbox-export.json"))
        let missing = [InboxExportMissing(importID: "i", attachmentID: "a", reason: .failed)]
        #expect(InboxExportFiles.readme(parts: .init(account: true, inbox: true, missing: missing)).contains("attachment a"))
    }

    @Test func deleteCallsTheServerThenTheDevice() async {
        let server = ExportFakeServer()
        var order: [String] = []
        let api = InboxExportAPI(send: { path, body in
            order.append("server")
            return try await server.send(path, body)
        })
        let model = InboxDataModel(api: api, tempDirectory: FileManager.default.temporaryDirectory, forgetDevice: { order.append("device") })
        await model.deleteAll()
        #expect(order == ["server", "device"])
        #expect(server.calls.map(\.path) == ["/rest/v1/rpc/inbox_delete_my_data"])
        #expect(!model.isFailure && model.message?.contains("deleted") == true && !model.isBusy)
    }

    @Test func deleteStopsUploadsInFlightBeforeItCallsTheServer() async {
        let server = ExportFakeServer()
        var order: [String] = []
        let api = InboxExportAPI(send: { path, body in
            order.append("server")
            return try await server.send(path, body)
        })
        let model = InboxDataModel(api: api, tempDirectory: FileManager.default.temporaryDirectory, forgetDevice: { order.append("device") },
                                   stopUploads: { order.append("uploads") })
        await model.deleteAll()
        #expect(order == ["uploads", "server", "device"])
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
