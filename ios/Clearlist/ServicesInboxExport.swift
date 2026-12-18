//
//  ServicesInboxExport.swift
//  Clearlist
//
//  Settings ▸ Smart Inbox ▸ Export and Delete (S2-14; CONTRACT 16.5, BRIEF 5, UK GDPR).
//
//  Export pages through `inbox-api` `{"op":"export"}` (25 imports a page), joins the pages into one JSON file, writes it
//  with a short README into a temporary folder, hands both to the share sheet, and removes the folder when the sheet
//  closes. The signed links the server adds to each original (valid 600 seconds) are dropped before anything is written,
//  and nothing in this file logs the export's content or a link.
//
//  Delete calls `inbox_delete_my_data()` (migration 20261218120300), then clears this device's inbox data
//  (`InboxStore.forget`). It never touches the lists and trips the inbox already filed into. If the server call
//  fails, the device's copy stays, so the person can try again.
//
//  Identifiers (see ViewsInboxSettingsSection.swift): `inbox-settings-export`, `inbox-settings-delete`.
//  Android: `core/network` (twin, A-04).
//

import Foundation
import Observation

/// The export and delete calls. `send` is the seam: production posts through the user's session.
@MainActor
struct InboxExportAPI {
    var send: (_ path: String, _ body: [String: Any]) async throws -> (status: Int, data: Data)

    static var live: InboxExportAPI {
        InboxExportAPI { path, body in
            try await SupabaseManager.shared.billRequest(path: path, method: "POST", body: body, timeout: 60)
        }
    }

    /// One page of the export (`inbox-api`, `op: export`).
    func page(cursor: String?, limit: Int) async throws -> [String: Any] {
        var body: [String: Any] = ["op": "export", "limit": limit]
        if let cursor { body["cursor"] = cursor }
        let reply: (status: Int, data: Data)
        do { reply = try await send("/functions/v1/inbox-api", body) }
        catch { throw InboxAPIError.from(thrown: error) }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
        guard let object = (try? JSONSerialization.jsonObject(with: reply.data)) as? [String: Any], object["imports"] is [Any]
        else { throw InboxAPIError.malformed }
        return object
    }

    /// Removes the person's server-side inbox data (`inbox_delete_my_data`).
    func deleteMyData() async throws {
        let reply: (status: Int, data: Data)
        do { reply = try await send("/rest/v1/rpc/inbox_delete_my_data", [:]) }
        catch { throw InboxAPIError.from(thrown: error) }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
    }
}

/// Joins the export's pages into one document.
@MainActor
enum InboxExportBuilder {
    static let pageSize = 25
    /// A stop against a server that never ends the list (400 pages is 10,000 imports).
    static let maxPages = 400

    struct Built {
        var json: Data
        var imports: Int
        var originals: Int
    }

    static func build(api: InboxExportAPI) async throws -> Built {
        var cursor: String?
        var first: [String: Any] = [:]
        var imports: [Any] = []
        var originals: [[String: Any]] = []
        for page in 0..<maxPages {
            let object = try await api.page(cursor: cursor, limit: pageSize)
            if page == 0 { first = object }
            imports += object["imports"] as? [Any] ?? []
            for var original in object["originals"] as? [[String: Any]] ?? [] {
                // A signed link is a credential for 10 minutes; it has no place in a file the person keeps.
                original.removeValue(forKey: "url")
                original.removeValue(forKey: "expires_in")
                originals.append(original)
            }
            guard object["more"] as? Bool == true else {
                let document: [String: Any] = [
                    "v": first["v"] ?? 1,
                    "generated_at": first["generated_at"] ?? ISO8601DateFormatter().string(from: Date()),
                    "owner_id": first["owner_id"] ?? NSNull(),
                    "account": first["account"] ?? NSNull(),
                    "imports": imports,
                    "originals": originals,
                ]
                let data = try JSONSerialization.data(withJSONObject: document, options: [.prettyPrinted, .sortedKeys])
                return Built(json: data, imports: imports.count, originals: originals.count)
            }
            // The next cursor must move, or the loop would never end.
            guard let next = object["cursor"] as? String, next != cursor else { throw InboxAPIError.malformed }
            cursor = next
        }
        throw InboxAPIError.malformed
    }
}

/// The files handed to the share sheet, in a folder of their own.
struct InboxExportFiles: Equatable {
    static let folderPrefix = "clearlist-inbox-export-"
    static let jsonName = "clearlist-smart-inbox-export.json"
    static let readmeName = "README.txt"

    /// One short note that travels with the file.
    static let readme = """
    ClearList Smart Inbox export

    This file is a copy of the Smart Inbox data ClearList holds for your account: what you sent, what ClearList read from it, what it proposed and what you decided, your Smart Inbox settings and the rules it learned.

    clearlist-smart-inbox-export.json is plain JSON. "imports" lists everything you sent. "originals" lists the files ClearList still keeps, without the files themselves.

    Records already filed into your lists and trips are not part of this file; they stay in ClearList.

    Keep this file somewhere private. It can contain the full text of what you sent.
    """

    var directory: URL
    var urls: [URL]

    /// Writes both files into a new folder under `base`.
    static func write(json: Data, in base: URL) throws -> InboxExportFiles {
        let directory = base.appendingPathComponent(folderPrefix + UUID().uuidString, isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        do {
            let jsonURL = directory.appendingPathComponent(jsonName)
            let readmeURL = directory.appendingPathComponent(readmeName)
            try json.write(to: jsonURL, options: [.atomic, .completeFileProtection])
            try Data(readme.utf8).write(to: readmeURL, options: [.atomic, .completeFileProtection])
            return InboxExportFiles(directory: directory, urls: [jsonURL, readmeURL])
        } catch {
            try? FileManager.default.removeItem(at: directory)
            throw error
        }
    }

    func remove() { try? FileManager.default.removeItem(at: directory) }

    /// Removes folders an earlier export left behind (the app was closed while the sheet was open).
    static func removeStale(in base: URL) {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: base.path)) ?? []
        for name in names where name.hasPrefix(folderPrefix) {
            try? FileManager.default.removeItem(at: base.appendingPathComponent(name, isDirectory: true))
        }
    }
}

/// What the export and delete rows show and do.
@MainActor @Observable
final class InboxDataModel {
    enum Phase: Equatable { case idle, exporting, deleting }

    private(set) var phase: Phase = .idle
    /// The files for the share sheet; set when an export is ready, cleared (and the files removed) when the sheet closes.
    private(set) var shareFiles: InboxExportFiles?
    /// A plain sentence for the last failure or result, or nil.
    private(set) var message: String?
    private(set) var isFailure = false

    @ObservationIgnored private let api: InboxExportAPI
    @ObservationIgnored private let tempDirectory: URL
    @ObservationIgnored private let forgetDevice: @MainActor () -> Void

    init(api: InboxExportAPI? = nil,
         tempDirectory: URL = FileManager.default.temporaryDirectory,
         forgetDevice: @escaping @MainActor () -> Void = { InboxStore.shared.forgetCurrentAccount() }) {
        self.api = api ?? .live
        self.tempDirectory = tempDirectory
        self.forgetDevice = forgetDevice
    }

    var isBusy: Bool { phase != .idle }

    /// Builds the export and offers it. The share sheet shows while `shareFiles` is set.
    func export() async {
        guard phase == .idle else { return }
        phase = .exporting
        message = nil
        defer { phase = .idle }
        InboxExportFiles.removeStale(in: tempDirectory)
        do {
            let built = try await InboxExportBuilder.build(api: api)
            shareFiles = try InboxExportFiles.write(json: built.json, in: tempDirectory)
        } catch {
            fail("ClearList couldn't prepare your export. Check your connection and try again.")
        }
    }

    /// The share sheet closed (shared or cancelled): the temporary files go.
    func exportFinished() {
        shareFiles?.remove()
        shareFiles = nil
    }

    /// Deletes the server's Smart Inbox data, then this device's. A server failure leaves both untouched.
    func deleteAll() async {
        guard phase == .idle else { return }
        phase = .deleting
        message = nil
        defer { phase = .idle }
        exportFinished()
        do { try await api.deleteMyData() }
        catch {
            fail("ClearList couldn't delete your Smart Inbox data. Nothing was removed. Check your connection and try again.")
            return
        }
        forgetDevice()
        isFailure = false
        message = "Your Smart Inbox data was deleted. What's already filed stays in your lists and trips."
    }

    private func fail(_ text: String) {
        isFailure = true
        message = text
    }
}
