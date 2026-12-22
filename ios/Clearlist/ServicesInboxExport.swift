//
//  ServicesInboxExport.swift
//  Clearlist
//
//  Settings ▸ Account ▸ Download My Data, and Settings ▸ Smart Inbox ▸ Delete (S2-14; CONTRACT 16.5, BRIEF 5, UK GDPR).
//
//  Export pages through `inbox-api` `{"op":"export"}` (25 imports a page) and joins the pages into one JSON file. The
//  server adds a signed link to each retained original (valid 600 seconds), so each page's originals are downloaded
//  straight away into the export folder (UK GDPR access: the person gets their files, not only a list). The links are
//  dropped before the JSON is written. The folder (JSON, README and `originals/`) is bundled into ONE zip with
//  `NSFileCoordinator`'s `.forUploading` reading option (no third-party zip), handed to the share sheet, and removed with
//  everything else when the sheet closes.
//
//  GDPR sweep E-01: "Download My Data" first pages `clearlist_account_export` (API_CONTRACT section 12) into
//  `clearlist-account-export.json`, then adds the inbox files when the account has the inbox. A server without the
//  RPC (`404 PGRST202`) gets today's inbox-only zip, and the README says the account data isn't there yet.
//
//  The download is bounded (`maxTotalBytes`, `maxOriginalBytes`). An original that can't be fetched, has no link or
//  doesn't fit is listed in the README by its ids, and the rest of the export carries on. Nothing in this file logs the
//  export's content, a file name or a link.
//
//  Delete calls `inbox_delete_my_data()` (migration 20261218120300), then clears this device's inbox data
//  (`InboxStore.forget`). It never touches the lists and trips the inbox already filed into. If the server call
//  fails, the device's copy stays, so the person can try again.
//
//  Identifiers: `account-download-my-data` (ViewsAccountDownloadRows.swift), `inbox-settings-delete` (ViewsInboxSettingsSection.swift).
//  Android: `core/network` (twin, A-04).
//

import Foundation
import Observation

/// The export and delete calls. `send` is the seam: production posts through the user's session.
@MainActor
struct InboxExportAPI {
    var send: (_ path: String, _ body: [String: Any]) async throws -> (status: Int, data: Data)
    /// Downloads one signed link to a temporary file the caller owns (and must move or remove).
    var download: (_ url: URL) async throws -> (status: Int, file: URL) = InboxExportAPI.liveDownload

    /// A plain GET with no cookies or cache, so a signed link is kept nowhere.
    static func liveDownload(_ url: URL) async throws -> (status: Int, file: URL) {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 60
        configuration.timeoutIntervalForResource = 300
        let session = URLSession(configuration: configuration)
        defer { session.finishTasksAndInvalidate() }
        let (file, response) = try await session.download(from: url)
        return ((response as? HTTPURLResponse)?.statusCode ?? 0, file)
    }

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

    /// One page of the account export (`clearlist_account_export`, API_CONTRACT section 12). A server without the
    /// migration answers `404 PGRST202`: that is `AccountExportError.unavailable`, not a failure.
    func accountPage(cursor: String?, limit: Int) async throws -> [String: Any] {
        let reply: (status: Int, data: Data)
        let body: [String: Any] = ["p_cursor": cursor ?? NSNull(), "p_limit": limit]
        do { reply = try await send("/rest/v1/rpc/clearlist_account_export", body) }
        catch { throw InboxAPIError.from(thrown: error) }
        if reply.status == 404, BillWire.errorCode(reply.data) == "PGRST202" { throw AccountExportError.unavailable }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
        guard let object = (try? JSONSerialization.jsonObject(with: reply.data)) as? [String: Any], object["sections"] is [String: Any]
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

/// The account export is not on this server yet (`PGRST202`, before the migration is applied).
enum AccountExportError: Error, Equatable { case unavailable }

/// Pages `clearlist_account_export` and joins the pages into one document.
@MainActor
enum AccountExportBuilder {
    static let pageSize = 500
    /// A stop against a server that never ends the list.
    static let maxPages = 2000

    struct Built {
        var json: Data
        var pages: Int
        var rows: Int
        /// Whether the account has the Smart Inbox (a beta row, or imports): the inbox export is then part of the download.
        var inboxEnabled: Bool
    }

    /// Every page, joined: sections' rows are appended in page order, unknown sections kept, `account` from the first page.
    static func build(api: InboxExportAPI) async throws -> Built {
        var cursor: String?
        var first: [String: Any] = [:]
        var order: [String] = []
        var sections: [String: [Any]] = [:]
        var rows = 0
        for page in 0..<maxPages {
            let object = try await api.accountPage(cursor: cursor, limit: pageSize)
            if page == 0 { first = object }
            for (name, value) in (object["sections"] as? [String: Any] ?? [:]).sorted(by: { $0.key < $1.key }) {
                guard let list = value as? [Any] else { continue }
                if sections[name] == nil { order.append(name); sections[name] = [] }
                sections[name]?.append(contentsOf: list)
                rows += list.count
            }
            guard object["more"] as? Bool == true else {
                let account = first["account"] ?? NSNull()
                let document: [String: Any] = [
                    "v": first["v"] ?? 1,
                    "generated_at": first["generated_at"] ?? ISO8601DateFormatter().string(from: Date()),
                    "user_id": first["user_id"] ?? NSNull(),
                    "account": account,
                    "sections": sections,
                ]
                let data = try JSONSerialization.data(withJSONObject: document, options: [.prettyPrinted, .sortedKeys])
                return Built(json: data, pages: page + 1, rows: rows, inboxEnabled: inboxEnabled(account: account))
            }
            // The next cursor must move, or the loop would never end.
            guard let next = object["cursor"] as? String, !next.isEmpty, next != cursor else { throw InboxAPIError.malformed }
            cursor = next
        }
        throw InboxAPIError.malformed
    }

    static func inboxEnabled(account: Any) -> Bool {
        guard let account = account as? [String: Any] else { return false }
        let beta = (account["betas"] as? [String: Any])?["smart_inbox"]
        if let beta, !(beta is NSNull) { return true }
        let imports = ((account["inbox"] as? [String: Any])?["imports"] as? NSNumber)?.intValue ?? 0
        return imports > 0
    }
}

/// An original left out of the export, named by ids only (never a file name or a link).
struct InboxExportMissing: Equatable {
    enum Reason: String, Equatable { case noLink = "no download link", failed = "couldn't be downloaded", tooLarge = "too large for this export" }
    var importID: String
    var attachmentID: String
    var reason: Reason
}

/// Joins the export's pages into one document and downloads the originals into a folder.
@MainActor
enum InboxExportBuilder {
    static let pageSize = 25
    /// A stop against a server that never ends the list (400 pages is 10,000 imports).
    static let maxPages = 400
    /// The originals' folder inside the export.
    static let originalsFolder = "originals"
    /// The most all originals together may take, and the most one may (bytes). Beyond either, an original is listed instead.
    static let maxTotalBytes: Int64 = 200 * 1024 * 1024
    static let maxOriginalBytes: Int64 = 50 * 1024 * 1024

    struct Built {
        var json: Data
        var imports: Int
        var originals: Int
        var included: Int
        var missing: [InboxExportMissing]
    }

    /// The file extension for a mime type the server stores.
    static func fileExtension(forMime mime: String?) -> String {
        switch mime?.lowercased() {
        case "application/pdf": return "pdf"
        case "image/jpeg": return "jpg"
        case "image/png": return "png"
        case "image/heic": return "heic"
        case "image/webp": return "webp"
        case "text/plain": return "txt"
        case "text/html": return "html"
        case "text/calendar": return "ics"
        case "message/rfc822": return "eml"
        default: return "bin"
        }
    }

    /// An attachment id is a uuid; anything else is never used as a file name.
    static func safeName(_ id: String) -> Bool {
        !id.isEmpty && id.count <= 64 && id.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") }
    }

    /// Pages the export; downloads each page's originals into `folder/originals` before its links expire.
    static func build(api: InboxExportAPI, folder: URL) async throws -> Built {
        var cursor: String?
        var first: [String: Any] = [:]
        var imports: [Any] = []
        var originals: [[String: Any]] = []
        var missing: [InboxExportMissing] = []
        var included = 0
        var bytes: Int64 = 0
        for page in 0..<maxPages {
            let object = try await api.page(cursor: cursor, limit: pageSize)
            if page == 0 { first = object }
            imports += object["imports"] as? [Any] ?? []
            for var original in object["originals"] as? [[String: Any]] ?? [] {
                // A signed link is a credential for 10 minutes; it has no place in a file the person keeps.
                let link = (original["url"] as? String).flatMap(URL.init(string:))
                original.removeValue(forKey: "url")
                original.removeValue(forKey: "expires_in")
                let importID = original["import_id"] as? String ?? ""
                let attachmentID = original["attachment_id"] as? String ?? ""
                switch try await fetch(original: original, link: link, api: api, folder: folder, bytes: &bytes) {
                case .saved(let relative):
                    original["file"] = relative
                    included += 1
                case .left(let reason):
                    original["not_included"] = reason.rawValue
                    missing.append(InboxExportMissing(importID: importID, attachmentID: attachmentID, reason: reason))
                }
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
                return Built(json: data, imports: imports.count, originals: originals.count, included: included, missing: missing)
            }
            // The next cursor must move, or the loop would never end.
            guard let next = object["cursor"] as? String, next != cursor else { throw InboxAPIError.malformed }
            cursor = next
        }
        throw InboxAPIError.malformed
    }

    private enum Outcome { case saved(String), left(InboxExportMissing.Reason) }

    /// One original: never throws except to stop the whole export (cancellation).
    private static func fetch(original: [String: Any], link: URL?, api: InboxExportAPI, folder: URL, bytes: inout Int64) async throws -> Outcome {
        let attachmentID = original["attachment_id"] as? String ?? ""
        guard let link, link.scheme?.lowercased() == "https", safeName(attachmentID) else { return .left(.noLink) }
        let declared = (original["byte_size"] as? NSNumber)?.int64Value ?? 0
        if declared > maxOriginalBytes || bytes + declared > maxTotalBytes { return .left(.tooLarge) }
        let relative = "\(originalsFolder)/\(attachmentID).\(fileExtension(forMime: original["mime"] as? String))"
        let destination = folder.appendingPathComponent(relative)
        let manager = FileManager.default
        let downloaded: (status: Int, file: URL)
        do { downloaded = try await api.download(link) }
        catch is CancellationError { throw CancellationError() }
        catch { return .left(.failed) }
        defer { try? manager.removeItem(at: downloaded.file) }
        guard (200..<300).contains(downloaded.status) else { return .left(.failed) }
        let size = (try? manager.attributesOfItem(atPath: downloaded.file.path)[.size] as? NSNumber)?.int64Value ?? 0
        if size > maxOriginalBytes || bytes + size > maxTotalBytes { return .left(.tooLarge) }
        do {
            try manager.createDirectory(at: destination.deletingLastPathComponent(), withIntermediateDirectories: true)
            try? manager.removeItem(at: destination)
            try manager.copyItem(at: downloaded.file, to: destination)
        } catch { return .left(.failed) }
        bytes += size
        return .saved(relative)
    }
}

/// The zip handed to the share sheet, in a folder of its own.
struct InboxExportFiles: Equatable {
    static let folderPrefix = "clearlist-inbox-export-"
    static let jsonName = "clearlist-smart-inbox-export.json"
    static let accountJSONName = "clearlist-account-export.json"
    static let readmeName = "README.txt"
    /// The folder the zip holds (and so the zip's own name). OWNER REVIEW: name of the download.
    static let contentName = "ClearList data export"
    static var zipName: String { contentName + ".zip" }

    /// What a download holds, for its README.
    struct Parts: Equatable {
        /// The account JSON is in the zip.
        var account = false
        /// The Smart Inbox files are in the zip.
        var inbox = true
        /// The server has no account export yet (`PGRST202`), so only the inbox files are here.
        var accountUnavailable = false
        /// V2's on-device file (`DeviceExport`) is in the zip.
        var device = false
        var missing: [InboxExportMissing] = []
    }

    /// One short note that travels with the files, saying what each is. OWNER REVIEW: wording.
    static func readme(parts: Parts) -> String {
        var text = "ClearList data export\n"
        if parts.account {
            text += """


            clearlist-account-export.json is plain JSON: a copy of the data ClearList holds for your account. "account" is your profile, sign-in details, notification settings, devices (without their tokens), plans and betas. "sections" holds your lists, trips, items, activity, bills, recipes, trip planning and usage records, each as the rows stored for you. Other people appear only where you already see them on your own rows.
            """
        }
        if parts.accountUnavailable {
            text += """


            Your account data (lists, items, bills and so on) isn't included, because ClearList's server can't produce it yet. Only your Smart Inbox data is here. Download again later to get the rest.
            """
        }
        if parts.inbox {
            text += "\n\n" + inboxParagraph
        }
        if parts.device {
            text += "\n\n" + deviceParagraph
        }
        text += "\n\nKeep these files somewhere private. They can contain personal details\(parts.inbox ? ", the full text of what you sent and your original files" : "")."
        text += missingText(parts.missing)
        return text
    }

    // OWNER REVIEW: wording.
    private static let deviceParagraph = """
    clearlist-device-export.json is plain JSON from this device (and your iCloud): your recipes with their favourites, tags and notes, your projects with their tasks and links, planned meals, what meal plans added to shopping lists, where-to-stay drafts, what ClearList learned your lists are for, and what you noted at home.
    """

    private static let inboxParagraph = """
    clearlist-smart-inbox-export.json is plain JSON: the Smart Inbox data ClearList holds for your account, which is what you sent, what ClearList read from it, what it proposed and what you decided, your Smart Inbox settings and the rules it learned. "imports" lists everything you sent. "originals" lists the files ClearList still keeps. Each one saved here has a "file" path inside the "originals" folder next to it.

    Records already filed into your lists and trips are not part of the Smart Inbox file; they are in the account file.
    """

    private static func missingText(_ missing: [InboxExportMissing]) -> String {
        guard !missing.isEmpty else { return "" }
        var text = "\n\nOriginals not included (\(missing.count)). Each is marked \"not_included\" in the JSON. Download again later to try once more.\n"
        for item in missing {
            text += "\n- import \(item.importID), attachment \(item.attachmentID): \(item.reason.rawValue)"
        }
        return text
    }

    /// The inbox-only note (before the account export existed). `missing` adds the originals that couldn't be included.
    static func readme(missing: [InboxExportMissing] = []) -> String {
        var text = """
        ClearList Smart Inbox export

        This is a copy of the Smart Inbox data ClearList holds for your account: what you sent, what ClearList read from it, what it proposed and what you decided, your Smart Inbox settings and the rules it learned.

        clearlist-smart-inbox-export.json is plain JSON. "imports" lists everything you sent. "originals" lists the files ClearList still keeps. Each one saved here has a "file" path inside the "originals" folder next to it.

        Records already filed into your lists and trips are not part of this file; they stay in ClearList.

        Keep this file somewhere private. It can contain the full text of what you sent, and your original files.
        """
        text += missingText(missing)
        return text
    }

    /// The README without a missing list.
    static var readme: String { readme(missing: []) }

    /// The folder that holds everything for one export (removed when the sheet closes).
    var directory: URL
    /// What the share sheet gets: the one zip.
    var urls: [URL]

    /// A new folder under `base` and, inside it, the folder that becomes the zip.
    static func makeFolders(in base: URL) throws -> (container: URL, content: URL) {
        let container = base.appendingPathComponent(folderPrefix + UUID().uuidString, isDirectory: true)
        let content = container.appendingPathComponent(contentName, isDirectory: true)
        try FileManager.default.createDirectory(at: content, withIntermediateDirectories: true)
        return (container, content)
    }

    /// Writes the JSON and README into `content`, bundles `content` into one zip beside it and removes `content`.
    static func bundle(json: Data?, accountJSON: Data? = nil, deviceJSON: Data? = nil, unavailable: Bool = false,
                       missing: [InboxExportMissing], container: URL, content: URL) throws -> InboxExportFiles {
        try writeFiles(json: json, accountJSON: accountJSON, deviceJSON: deviceJSON, unavailable: unavailable, missing: missing,
                       content: content)
        let zip = container.appendingPathComponent(zipName)
        try zipFolder(content, to: zip)
        try? FileManager.default.removeItem(at: content)
        return InboxExportFiles(directory: container, urls: [zip])
    }

    /// The JSON files and the README, written into `content` (which may already hold `originals/`).
    static func writeFiles(json: Data?, accountJSON: Data?, deviceJSON: Data? = nil, unavailable: Bool,
                           missing: [InboxExportMissing], content: URL) throws {
        if let json { try json.write(to: content.appendingPathComponent(jsonName), options: [.atomic, .completeFileProtection]) }
        if let accountJSON { try accountJSON.write(to: content.appendingPathComponent(accountJSONName), options: [.atomic, .completeFileProtection]) }
        if let deviceJSON { try deviceJSON.write(to: content.appendingPathComponent(DeviceExport.fileName), options: [.atomic, .completeFileProtection]) }
        let parts = Parts(account: accountJSON != nil, inbox: json != nil, accountUnavailable: unavailable,
                          device: deviceJSON != nil, missing: missing)
        let note = (accountJSON == nil && !unavailable && deviceJSON == nil) ? readme(missing: missing) : readme(parts: parts)
        try Data(note.utf8).write(to: content.appendingPathComponent(readmeName), options: [.atomic, .completeFileProtection])
    }

    /// One zip of a folder, made by the system: reading a directory with `.forUploading` gives a zip of it.
    static func zipFolder(_ folder: URL, to destination: URL) throws {
        var coordinationError: NSError?
        var copyError: Error?
        NSFileCoordinator().coordinate(readingItemAt: folder, options: .forUploading, error: &coordinationError) { zipped in
            do { try FileManager.default.copyItem(at: zipped, to: destination) } catch { copyError = error }
        }
        if let error = coordinationError ?? copyError { throw error }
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
    @ObservationIgnored private let stopUploads: @MainActor () async -> Void
    @ObservationIgnored private let withdrawAbout: @MainActor () async -> Void

    /// V2's on-device file; nil leaves the download as it was.
    @ObservationIgnored var deviceData: (@MainActor () throws -> Data)?

    init(api: InboxExportAPI? = nil,
         tempDirectory: URL = FileManager.default.temporaryDirectory,
         forgetDevice: @escaping @MainActor () -> Void = { InboxStore.shared.forgetCurrentAccount() },
         stopUploads: @escaping @MainActor () async -> Void = { await InboxStore.shared.stopCurrentUploads() },
         withdrawAbout: @escaping @MainActor () async -> Void = { await ListAboutReader.shared.turnOff() }) {
        self.api = api ?? .live
        self.tempDirectory = tempDirectory
        self.forgetDevice = forgetDevice
        self.stopUploads = stopUploads
        self.withdrawAbout = withdrawAbout
    }

    var isBusy: Bool { phase != .idle }

    /// Builds the export and offers it. The share sheet shows while `shareFiles` is set.
    func export() async {
        guard phase == .idle else { return }
        phase = .exporting
        message = nil
        defer { phase = .idle }
        InboxExportFiles.removeStale(in: tempDirectory)
        var container: URL?
        do {
            let folders = try InboxExportFiles.makeFolders(in: tempDirectory)
            container = folders.container
            // The account export first; a server without it (PGRST202) falls back to the inbox-only download.
            var account: AccountExportBuilder.Built?
            do { account = try await AccountExportBuilder.build(api: api) }
            catch AccountExportError.unavailable { account = nil }
            let withInbox = account?.inboxEnabled ?? true
            let built = withInbox ? try await InboxExportBuilder.build(api: api, folder: folders.content) : nil
            shareFiles = try InboxExportFiles.bundle(json: built?.json, accountJSON: account?.json, deviceJSON: try deviceData?(),
                                                     unavailable: account == nil, missing: built?.missing ?? [],
                                                     container: folders.container, content: folders.content)
        } catch {
            if let container { try? FileManager.default.removeItem(at: container) }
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
        // Sends still in flight are stopped first, so none lands after the delete (P1-L3).
        await stopUploads()
        do { try await api.deleteMyData() }
        catch {
            fail("ClearList couldn't delete your Smart Inbox data. Nothing was removed. Check your connection and try again.")
            return
        }
        await withdrawAbout()
        forgetDevice()
        isFailure = false
        message = "Your Smart Inbox data was deleted. What's already filed stays in your lists and trips."
    }

    private func fail(_ text: String) {
        isFailure = true
        message = text
    }
}
