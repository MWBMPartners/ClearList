//
//  ServicesInboxOutbox.swift
//  Clearlist
//
//  Durable Smart Inbox outbox in the App Group (`InboxOutbox/`). Shared with the
//  share extension, so Foundation and CryptoKit only, and small in memory:
//  files are streamed in chunks, never loaded whole. Every process opens the
//  same lock file; the index is replaced atomically while the lock is held
//  (the `AppGroupInbox` pattern).
//

import CryptoKit
import Foundation
#if canImport(Darwin)
import Darwin
#endif

nonisolated enum InboxOutboxError: LocalizedError, Equatable {
    case unavailable, tooLarge, full, notFound, invalidMove, invalidInput, signInRequired
    var errorDescription: String? {
        switch self {
        case .signInRequired: return InboxOutbox.signInMessage
        case .unavailable: return "ClearList couldn't reach its shared storage."
        case .tooLarge: return "This item is too large to save."
        case .full: return "Too many items are waiting. Open ClearList to send them."
        case .notFound: return "That item is no longer waiting."
        case .invalidMove: return "That status change isn't allowed."
        case .invalidInput: return "There was nothing to save."
        }
    }
}

/// The list, group, project or trip a capture was started from (the envelope's `origin`, API_CONTRACT §19): evidence for
/// where to suggest it, never access to anything.
nonisolated struct InboxOrigin: Codable, Equatable, Sendable {
    var kind: String
    var id: String
}

nonisolated struct InboxOutboxItem: Codable, Identifiable, Equatable, Sendable {
    enum Kind: String, Codable, Sendable { case text, url, file }
    /// The envelope `item_id`.
    let id: UUID
    let captureID: UUID
    let accountScope: String
    let kind: Kind
    var url: String?
    var title: String?
    var fileName: String?
    var mimeType: String?
    var byteCount: Int64
    var sha256: String?
    var status: InboxStatus
    var attempts: Int
    var lastError: String?
    var importID: UUID?
    let createdAt: Date
    var updatedAt: Date
    /// The envelope `channel` (`ios_share`, `ios_app`, ...). nil reads as `ios_share`, which is what S1-04 wrote.
    var channel: String?
    /// Page count of a PDF or scan, sent as the envelope's `pages`. nil when unknown.
    var pages: Int?
    /// Where the capture was started, when it was from a list. nil in indexes written before it.
    var origin: InboxOrigin?
}

nonisolated struct InboxOutbox: Sendable {
    struct State: Codable {
        var version = 1
        var items: [InboxOutboxItem] = []
    }

    /// The scope of a device with no account. Smart Inbox needs an account to send to: a capture made in guest mode would
    /// stay on the device and never be sent, so it is refused (S2-22, P1-L16).
    static let guestScope = "guest"
    static let signInMessage = "Sign in to ClearList to use Smart Inbox. Nothing was saved."
    static func isGuest(_ scope: String?) -> Bool { scope == guestScope }

    static let folderName = "InboxOutbox"
    static let maxItems = 500
    static let maxFileBytes: Int64 = 10 * 1024 * 1024
    static let maxTextBytes = 400 * 1024
    private static let chunkSize = 64 * 1024

    let directory: URL
    private var indexURL: URL { directory.appendingPathComponent("outbox.json") }
    private var filesDirectory: URL { directory.appendingPathComponent("files", isDirectory: true) }

    init(directory: URL) { self.directory = directory }

    /// The App Group outbox; nil without the container.
    static func appGroup() -> InboxOutbox? {
        guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: AppGroup.identifier)
        else { return nil }
        return InboxOutbox(directory: container.appendingPathComponent(folderName, isDirectory: true))
    }

    // MARK: Enqueue

    @discardableResult
    func enqueueText(_ text: String, scope: String, captureID: UUID, title: String? = nil,
                     itemID: UUID = UUID(), channel: String = "ios_share", origin: InboxOrigin? = nil) throws -> InboxOutboxItem {
        guard !Self.isGuest(scope) else { throw InboxOutboxError.signInRequired }
        let data = Data(text.utf8)
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { throw InboxOutboxError.invalidInput }
        guard data.count <= Self.maxTextBytes else { throw InboxOutboxError.tooLarge }
        try prepareDirectories()
        let part = filesDirectory.appendingPathComponent("\(itemID.uuidString).part")
        try data.write(to: part, options: Self.writeOptions)
        let item = InboxOutboxItem(id: itemID, captureID: captureID, accountScope: scope, kind: .text, title: title,
                                   fileName: "text.txt", mimeType: "text/plain", byteCount: Int64(data.count),
                                   sha256: Self.hex(SHA256.hash(data: data)), status: .localPending, attempts: 0,
                                   createdAt: .now, updatedAt: .now, channel: channel, origin: origin)
        return try commit(item, part: part)
    }

    @discardableResult
    func enqueueURL(_ link: String, scope: String, captureID: UUID, title: String? = nil,
                    itemID: UUID = UUID(), channel: String = "ios_share", origin: InboxOrigin? = nil) throws -> InboxOutboxItem {
        guard !Self.isGuest(scope) else { throw InboxOutboxError.signInRequired }
        // No fragment, tracker or token parameter is kept (GDPR sweep DEV-07).
        let url = InboxURLSanitizer.clean(link)
        guard url.count <= 2048, let parsed = URL(string: url), ["http", "https"].contains(parsed.scheme?.lowercased())
        else { throw InboxOutboxError.invalidInput }
        let item = InboxOutboxItem(id: itemID, captureID: captureID, accountScope: scope, kind: .url, url: url,
                                   title: title, byteCount: 0, status: .localPending, attempts: 0,
                                   createdAt: .now, updatedAt: .now, channel: channel, origin: origin)
        return try commit(item, part: nil)
    }

    /// Streams `source` into the outbox in 64 KiB chunks (hashing as it goes) and stops
    /// as soon as it passes the size cap.
    @discardableResult
    func enqueueFile(copying source: URL, name: String? = nil, mimeType: String?, scope: String, captureID: UUID,
                     itemID: UUID = UUID(), channel: String = "ios_share", sidecar: String? = nil,
                     pages: Int? = nil, holdForText: Bool = false, origin: InboxOrigin? = nil) throws -> InboxOutboxItem {
        guard !Self.isGuest(scope) else { throw InboxOutboxError.signInRequired }
        try prepareDirectories()
        let part = filesDirectory.appendingPathComponent("\(itemID.uuidString).part")
        FileManager.default.createFile(atPath: part.path, contents: nil, attributes: Self.fileAttributes)
        var hasher = SHA256()
        var total: Int64 = 0
        do {
            let reader = try FileHandle(forReadingFrom: source)
            let writer = try FileHandle(forWritingTo: part)
            defer { try? reader.close(); try? writer.close() }
            while true {
                let chunk = try autoreleasepool { try reader.read(upToCount: Self.chunkSize) } ?? Data()
                if chunk.isEmpty { break }
                total += Int64(chunk.count)
                guard total <= Self.maxFileBytes else { throw InboxOutboxError.tooLarge }
                hasher.update(data: chunk)
                try writer.write(contentsOf: chunk)
            }
            guard total > 0 else { throw InboxOutboxError.invalidInput }
            // A photo or screenshot loses its EXIF, GPS, XMP and maker notes before anything is hashed or sent (DEV-03). The
            // size and SHA-256 below are those of the stripped file, which the envelope and the server's check carry.
            if InboxImageMetadata.isImage(mimeType: mimeType) {
                switch InboxImageMetadata.strip(at: part, maxBytes: Self.maxFileBytes) {
                case .unreadable: break
                case .failed: throw InboxOutboxError.invalidInput
                case .stripped:
                    try? FileManager.default.setAttributes(Self.fileAttributes, ofItemAtPath: part.path)
                    (total, hasher) = try Self.measure(part)
                }
            }
        } catch {
            try? FileManager.default.removeItem(at: part)
            throw error
        }
        let item = InboxOutboxItem(id: itemID, captureID: captureID, accountScope: scope, kind: .file,
                                   fileName: Self.safeName(name ?? source.lastPathComponent), mimeType: mimeType,
                                   byteCount: total, sha256: Self.hex(hasher.finalize()), status: .localPending,
                                   attempts: 0, createdAt: .now, updatedAt: .now, channel: channel, pages: pages, origin: origin)
        // The device's text for the file (S2-07) is written before the index entry, so an upload never
        // sees the file without it. A sidecar that can't be written is dropped: the file still goes.
        let sidecarFile = sidecarURL(forID: itemID)
        var wroteSidecar = false
        if let sidecar, !sidecar.isEmpty {
            wroteSidecar = (try? Data(sidecar.utf8).write(to: sidecarFile, options: Self.writeOptions)) != nil
        }
        // DV-03: a file whose text the capturing process could not read cheaply (an image, a scanned PDF in the share
        // extension) is held: it is not sent until the app has read it (`attachSidecar`/`release`), so its bytes never go
        // to the server as the only copy of what they say when the phone could have read the text.
        let holdFile = holdURL(forID: itemID)
        var wroteHold = false
        if holdForText {
            wroteHold = FileManager.default.createFile(atPath: holdFile.path, contents: Data(), attributes: Self.fileAttributes)
        }
        do { return try commit(item, part: part) } catch {
            if wroteSidecar { try? FileManager.default.removeItem(at: sidecarFile) }
            if wroteHold { try? FileManager.default.removeItem(at: holdFile) }
            throw error
        }
    }

    /// The device-read text stored beside a file item, if any (never more than the contract's sidecar bound is written).
    func sidecarText(for item: InboxOutboxItem) -> String? {
        guard item.kind == .file, let data = try? Data(contentsOf: sidecarURL(forID: item.id)) else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private func holdURL(forID id: UUID) -> URL { filesDirectory.appendingPathComponent("\(id.uuidString).hold") }

    /// True while the item waits for the app to read its text (see `enqueueFile(holdForText:)`).
    func isHeld(_ id: UUID) -> Bool { FileManager.default.fileExists(atPath: holdURL(forID: id).path) }

    /// Items waiting for the app to read their text, oldest first.
    func heldItems(scope: String) throws -> [InboxOutboxItem] {
        try items(scope: scope).filter { $0.status == .localPending && $0.kind == .file && isHeld($0.id) }
            .sorted { $0.createdAt < $1.createdAt }
    }

    /// Stores the app's reading of a held file (nil: nothing readable) and lets the item go. Without text the file goes
    /// as it is: the phone could read nothing from it (documented in `docs/gdpr/IMAGE_REDACTION.md`, section 13).
    func attachSidecar(_ text: String?, pages: Int?, to id: UUID, scope: String) throws {
        if let text, !text.isEmpty { try? Data(text.utf8).write(to: sidecarURL(forID: id), options: Self.writeOptions) }
        try access(write: true) { state in
            guard let index = state.items.firstIndex(where: { $0.id == id && $0.accountScope == scope })
            else { throw InboxOutboxError.notFound }
            if let pages { state.items[index].pages = pages }
        }
        try? FileManager.default.removeItem(at: holdURL(forID: id))
    }

    private func sidecarURL(forID id: UUID) -> URL { filesDirectory.appendingPathComponent("\(id.uuidString).text") }

    private func commit(_ item: InboxOutboxItem, part: URL?) throws -> InboxOutboxItem {
        do {
            try access(write: true) { state in
                guard state.items.count < Self.maxItems else { throw InboxOutboxError.full }
                guard !state.items.contains(where: { $0.id == item.id }) else { throw InboxOutboxError.invalidInput }
                if let part { try FileManager.default.moveItem(at: part, to: payloadURL(forID: item.id)) }
                state.items.append(item)
            }
        } catch {
            if let part { try? FileManager.default.removeItem(at: part) }
            throw error
        }
        return item
    }

    // MARK: Read

    func items(scope: String, status: InboxStatus? = nil) throws -> [InboxOutboxItem] {
        try access(write: false) { state in
            state.items.filter { $0.accountScope == scope && (status == nil || $0.status == status) }
        }
    }

    func item(id: UUID, scope: String) throws -> InboxOutboxItem? {
        try items(scope: scope).first { $0.id == id }
    }

    /// Items waiting to upload, oldest first.
    func pendingUpload(scope: String) throws -> [InboxOutboxItem] {
        try items(scope: scope).filter { $0.status == .localPending && !isHeld($0.id) }.sorted { $0.createdAt < $1.createdAt }
    }

    func unresolvedCount(scope: String) throws -> Int {
        try items(scope: scope).filter { $0.status.isUnresolved }.count
    }

    /// The stored bytes of a text or file item (nil for a URL).
    func payloadURL(for item: InboxOutboxItem) -> URL? {
        item.kind == .url ? nil : payloadURL(forID: item.id)
    }

    private func payloadURL(forID id: UUID) -> URL { filesDirectory.appendingPathComponent(id.uuidString) }

    // MARK: Change

    @discardableResult
    func move(id: UUID, scope: String, to status: InboxStatus, error: String? = nil,
              importID: UUID? = nil) throws -> InboxOutboxItem {
        try access(write: true) { state in
            guard let index = state.items.firstIndex(where: { $0.id == id && $0.accountScope == scope })
            else { throw InboxOutboxError.notFound }
            guard state.items[index].status.canMove(to: status) else { throw InboxOutboxError.invalidMove }
            state.items[index].status = status
            state.items[index].lastError = status == .failed ? error : nil
            if let importID { state.items[index].importID = importID }
            state.items[index].updatedAt = .now
            return state.items[index]
        }
    }

    func recordAttempt(id: UUID, scope: String) throws {
        try access(write: true) { state in
            guard let index = state.items.firstIndex(where: { $0.id == id && $0.accountScope == scope })
            else { throw InboxOutboxError.notFound }
            state.items[index].attempts += 1
            state.items[index].updatedAt = .now
        }
    }

    @discardableResult
    func remove(id: UUID, scope: String) throws -> Bool {
        try access(write: true) { state in
            guard let index = state.items.firstIndex(where: { $0.id == id && $0.accountScope == scope }) else { return false }
            state.items.remove(at: index)
            try? FileManager.default.removeItem(at: payloadURL(forID: id))
            try? FileManager.default.removeItem(at: sidecarURL(forID: id)); try? FileManager.default.removeItem(at: holdURL(forID: id))
            return true
        }
    }

    /// Sign-out or account deletion: drops every item (and its bytes) for `scope`.
    func removeAccountData(scope: String) throws {
        try access(write: true) { state in
            for item in state.items where item.accountScope == scope {
                try? FileManager.default.removeItem(at: payloadURL(forID: item.id))
                try? FileManager.default.removeItem(at: sidecarURL(forID: item.id)); try? FileManager.default.removeItem(at: holdURL(forID: item.id))
            }
            state.items.removeAll { $0.accountScope == scope }
        }
    }

    /// Frees the stored bytes of filed items older than `age`; returns how many were dropped.
    @discardableResult
    func sweepFiled(olderThan age: TimeInterval = 7 * 86_400, now: Date = .now) throws -> Int {
        try access(write: true) { state in
            let stale = state.items.filter { $0.status == .filed && now.timeIntervalSince($0.updatedAt) > age }
            for item in stale {
                try? FileManager.default.removeItem(at: payloadURL(forID: item.id))
                try? FileManager.default.removeItem(at: sidecarURL(forID: item.id)); try? FileManager.default.removeItem(at: holdURL(forID: item.id))
            }
            let ids = Set(stale.map(\.id))
            state.items.removeAll { ids.contains($0.id) }
            return stale.count
        }
    }

    // MARK: Storage

    private static var fileAttributes: [FileAttributeKey: Any] {
        #if os(iOS) || os(watchOS)
        [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication, .posixPermissions: 0o600]
        #else
        [.posixPermissions: 0o600]
        #endif
    }

    private static var writeOptions: Data.WritingOptions {
        #if os(iOS) || os(watchOS)
        [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
        #else
        [.atomic]
        #endif
    }

    private static var directoryAttributes: [FileAttributeKey: Any] {
        #if os(iOS) || os(watchOS)
        [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication, .posixPermissions: 0o700]
        #else
        [.posixPermissions: 0o700]
        #endif
    }

    private func prepareDirectories() throws {
        try FileManager.default.createDirectory(at: filesDirectory, withIntermediateDirectories: true,
                                               attributes: Self.directoryAttributes)
        // Intermediate folders get the same protection (the call above only sets the leaf).
        try? FileManager.default.setAttributes(Self.directoryAttributes, ofItemAtPath: directory.path)
    }

    /// Readers share the lock, writers hold it exclusively. A corrupt or unknown-version
    /// index reads as empty; the next writer moves it aside (kept for recovery) and starts fresh.
    private func access<T>(write: Bool, _ action: (inout State) throws -> T) throws -> T {
        if write { try prepareDirectories() }
        else if !FileManager.default.fileExists(atPath: directory.path) { var empty = State(); return try action(&empty) }
        let descriptor = open(directory.appendingPathComponent("outbox.lock").path, O_CREAT | O_RDWR, 0o600)
        guard descriptor >= 0 else { throw InboxOutboxError.unavailable }
        defer { close(descriptor) }
        while flock(descriptor, write ? LOCK_EX : LOCK_SH) != 0 {
            if errno == EINTR { continue }
            throw InboxOutboxError.unavailable
        }
        defer { flock(descriptor, LOCK_UN) }
        var state = State()
        var stored: Data?
        if FileManager.default.fileExists(atPath: indexURL.path) {
            let data = try Data(contentsOf: indexURL)
            if let decoded = try? JSONDecoder().decode(State.self, from: data), decoded.version == 1 {
                state = decoded
                stored = data
            } else if write {
                let aside = directory.appendingPathComponent("outbox.corrupt-\(Int(Date().timeIntervalSince1970)).json")
                try? FileManager.default.moveItem(at: indexURL, to: aside)
            }
        }
        let result = try action(&state)
        if write {
            let encoder = JSONEncoder()
            encoder.outputFormatting = .sortedKeys
            let data = try encoder.encode(state)
            if data != stored { try data.write(to: indexURL, options: Self.writeOptions) }
        }
        return result
    }

    /// The size and running hash of the file at `url`, read in chunks.
    private static func measure(_ url: URL) throws -> (Int64, SHA256) {
        var hasher = SHA256()
        var total: Int64 = 0
        let reader = try FileHandle(forReadingFrom: url)
        defer { try? reader.close() }
        while true {
            let chunk = try autoreleasepool { try reader.read(upToCount: chunkSize) } ?? Data()
            if chunk.isEmpty { break }
            total += Int64(chunk.count)
            hasher.update(data: chunk)
        }
        guard total > 0, total <= maxFileBytes else { throw InboxOutboxError.tooLarge }
        return (total, hasher)
    }

    private static func hex(_ digest: SHA256.Digest) -> String { digest.map { String(format: "%02x", $0) }.joined() }

    private static func safeName(_ name: String) -> String {
        let last = (name as NSString).lastPathComponent
        let cleaned = String(last.unicodeScalars.filter { $0.value >= 32 && $0 != "/" && $0 != "\\" }).prefix(120)
        return cleaned.isEmpty ? "file" : String(cleaned)
    }
}
