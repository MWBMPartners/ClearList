//
//  UtilitiesInboxMultipart.swift
//  Clearlist
//
//  The Smart Inbox request: the v1 envelope (docs/universal-inbox/CONTRACT.md) and
//  the multipart body written to a FILE, so a background `URLSession` can upload it
//  (`uploadTask(with:fromFile:)`) and nothing large sits in memory. Shared with the
//  share extension, so Foundation only; files are copied in 64 KiB
//  chunks. Nothing here logs.
//

import Foundation

// MARK: - Envelope

nonisolated struct InboxEnvelope: Codable, Equatable, Sendable {
    struct Source: Codable, Equatable, Sendable {
        var title: String?
        var url: String?
    }

    struct Item: Codable, Equatable, Sendable {
        var itemID: String
        /// `file`, `url` or `text`.
        var kind: String
        var part: String?
        var name: String?
        var declaredMime: String?
        var byteSize: Int64?
        var sha256: String?
        var pages: Int?
        var text: String?
        var url: String?
        var title: String?

        enum CodingKeys: String, CodingKey {
            case itemID = "item_id", kind, part, name, declaredMime = "declared_mime", byteSize = "byte_size"
            case sha256, pages, text, url, title
        }
    }

    var v = 1
    var captureID: String
    var channel: String
    var deviceID: String
    var capturedAt: String
    var timeZone: String
    var locale: String
    var source: Source?
    /// Where the capture was started (API_CONTRACT §19); left out when it wasn't from a list.
    var origin: InboxOrigin? = nil
    var items: [Item]

    enum CodingKeys: String, CodingKey {
        case v, captureID = "capture_id", channel, deviceID = "device_id", capturedAt = "captured_at"
        case timeZone = "time_zone", locale, source, origin, items
    }

    /// The JSON the server parses. Optional fields are left out, never `null` (v1 rejects unknown shapes).
    func encoded() throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return try encoder.encode(self)
    }
}

// MARK: - Limits (CONTRACT.md section 5)

nonisolated enum InboxLimits {
    static let maxItems = 10
    static let maxFileBytes: Int64 = 10_000_000
    static let maxRequestFileBytes: Int64 = 30_000_000
    static let maxEnvelopeBytes = 64 * 1024
    /// Kept under the cap so a request never lands on it.
    static let envelopeBudgetBytes = 56 * 1024
    static let maxTextCharacters = 100_000
    /// Text longer than this goes as a `text/plain` file part, so the envelope stays small.
    static let maxInlineTextBytes = 2_000
    static let allowedMimes: Set<String> = ["application/pdf", "image/jpeg", "image/png", "image/heic", "image/heif", "text/plain"]

    /// `value` cut to at most `limit` Unicode scalars, keeping whole characters: the server counts code points
    /// (CONTRACT section 5), and `prefix` counts characters, so a title of flags or combining marks passed the
    /// device and was refused as a whole envelope (S2-18, P1-L2). As `ServerBounds.text`, which the extensions don't build.
    static func clip(_ value: String, scalars limit: Int) -> String {
        guard value.unicodeScalars.count > limit else { return value }
        var scalars = 0
        var end = value.startIndex
        for character in value {
            scalars += character.unicodeScalars.count
            guard scalars <= limit else { break }
            end = value.index(after: end)
        }
        return String(value[..<end])
    }

    /// Lower case, without parameters such as `; charset=utf-8`.
    static func normalizeMime(_ mime: String?) -> String {
        guard let mime else { return "" }
        let base = mime.split(separator: ";", maxSplits: 1).first.map(String.init) ?? mime
        return base.trimmingCharacters(in: .whitespaces).lowercased()
    }
}

// MARK: - Multipart writer

/// The sidecar's bounds, and the cut that applies them.
nonisolated enum InboxTextSidecar {
    /// CONTRACT.md: `text` on a file item, in characters (code points).
    static let maxCharacters = 50_000
    /// The sidecar's JSON-encoded size, so one item always fits the envelope (56 KiB budget) with room for its other fields.
    static let maxEncodedBytes = 40_000
    /// Less than this many letters or digits is noise (a blank scan), not a text.
    static let minUsefulCharacters = 8

    /// `text` tidied and cut to the bounds, or nil when nothing useful is left.
    static func bounded(_ raw: String) -> String? {
        var lines: [Substring] = []
        var blank = 0
        for line in raw.split(separator: "\n", omittingEmptySubsequences: false) {
            let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
            if trimmed.isEmpty { blank += 1; if blank == 1, !lines.isEmpty { lines.append("") }; continue }
            blank = 0
            lines.append(Substring(trimmed))
        }
        var text = lines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
        // Control characters other than tab, LF are noise (and JSON would escape them to six bytes).
        text = String(String.UnicodeScalarView(text.unicodeScalars.filter { $0 == "\t" || $0 == "\n" || $0.value >= 32 }))
        if text.unicodeScalars.count > maxCharacters {
            text = String(String.UnicodeScalarView(text.unicodeScalars.prefix(maxCharacters)))
        }
        // Halve the overshoot until the encoded form fits (escapes and multi-byte letters make it larger than the count).
        while encodedBytes(text) > maxEncodedBytes {
            let scalars = text.unicodeScalars
            let keep = max(1, scalars.count * maxEncodedBytes / max(encodedBytes(text), 1) - 1)
            text = String(String.UnicodeScalarView(scalars.prefix(keep)))
        }
        text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        let useful = text.unicodeScalars.filter { CharacterSet.alphanumerics.contains($0) }.count
        return useful >= minUsefulCharacters ? text : nil
    }

    /// True when `text` is within both bounds.
    static func fits(_ text: String) -> Bool {
        text.unicodeScalars.count <= maxCharacters && encodedBytes(text) <= maxEncodedBytes
    }

    /// Bytes of `text` as a JSON string (quotes included).
    static func encodedBytes(_ text: String) -> Int {
        (try? JSONEncoder().encode(text).count) ?? Int.max
    }
}

nonisolated struct InboxFilePart: Equatable, Sendable {
    /// `file-0` ... `file-99`, matching the envelope item's `part`.
    let part: String
    let url: URL
    let fileName: String
    let mimeType: String
}

nonisolated enum InboxMultipart {
    private static let chunkSize = 64 * 1024

    static func newBoundary() -> String { "clearlist-" + UUID().uuidString.replacingOccurrences(of: "-", with: "") }

    static func contentType(boundary: String) -> String { "multipart/form-data; boundary=\(boundary)" }

    /// A header-safe file name: no quotes, backslashes, control characters or path parts.
    static func headerFileName(_ name: String) -> String {
        let last = (name as NSString).lastPathComponent
        let cleaned = String(String.UnicodeScalarView(last.unicodeScalars.filter {
            $0.value >= 32 && $0.value != 127 && $0 != "\"" && $0 != "\\" && $0 != "/"
        }))
        return cleaned.isEmpty ? "file" : String(cleaned.prefix(120))
    }

    /// Writes the body to `destination` (replacing it) and returns its length. The envelope part
    /// comes first, then each file part in order, streamed from disk.
    @discardableResult
    static func writeBody(envelope: Data, files: [InboxFilePart], boundary: String, to destination: URL) throws -> Int64 {
        guard envelope.count <= InboxLimits.maxEnvelopeBytes else { throw InboxOutboxError.tooLarge }
        try? FileManager.default.removeItem(at: destination)
        #if os(iOS) || os(watchOS)
        let attributes: [FileAttributeKey: Any] = [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication,
                                                   .posixPermissions: 0o600]
        #else
        let attributes: [FileAttributeKey: Any] = [.posixPermissions: 0o600]
        #endif
        guard FileManager.default.createFile(atPath: destination.path, contents: nil, attributes: attributes)
        else { throw InboxOutboxError.unavailable }
        var total: Int64 = 0
        do {
            let writer = try FileHandle(forWritingTo: destination)
            defer { try? writer.close() }
            func write(_ string: String) throws {
                let data = Data(string.utf8)
                total += Int64(data.count)
                try writer.write(contentsOf: data)
            }
            try write("--\(boundary)\r\nContent-Disposition: form-data; name=\"envelope\"\r\nContent-Type: application/json\r\n\r\n")
            total += Int64(envelope.count)
            try writer.write(contentsOf: envelope)
            for file in files {
                try write("\r\n--\(boundary)\r\nContent-Disposition: form-data; name=\"\(file.part)\"; "
                          + "filename=\"\(headerFileName(file.fileName))\"\r\nContent-Type: \(file.mimeType)\r\n\r\n")
                let reader = try FileHandle(forReadingFrom: file.url)
                defer { try? reader.close() }
                while true {
                    let chunk = try autoreleasepool { try reader.read(upToCount: chunkSize) } ?? Data()
                    if chunk.isEmpty { break }
                    total += Int64(chunk.count)
                    try writer.write(contentsOf: chunk)
                }
            }
            try write("\r\n--\(boundary)--\r\n")
        } catch {
            try? FileManager.default.removeItem(at: destination)
            throw error
        }
        return total
    }
}

// MARK: - Building a request from outbox items

/// One HTTP request: an envelope, its file parts, and the outbox items it carries.
nonisolated struct InboxRequestPlan: Sendable {
    let envelope: InboxEnvelope
    let files: [InboxFilePart]
    let itemIDs: [UUID]
    let rejected: [(id: UUID, code: String)]

    var captureID: String { envelope.captureID }
}

nonisolated enum InboxEnvelopeBuilder {
    /// Groups waiting items into requests: one capture per request where it fits, at most 10 items,
    /// 30,000,000 file bytes and ~56 KiB of envelope each. Item and capture ids come from the outbox, so
    /// every retry (and a replay after a crash) sends the same ids.
    static func plans(for items: [InboxOutboxItem], outbox: InboxOutbox, deviceID: UUID, now: Date = .now,
                      timeZone: TimeZone = .current, locale: Locale = .current) -> [InboxRequestPlan] {
        var plans: [InboxRequestPlan] = []
        let byCapture = Dictionary(grouping: items, by: \.captureID)
        let groups = byCapture.map { (id: $0.key, items: $0.value.sorted { $0.createdAt < $1.createdAt }) }
            .sorted { ($0.items.first?.createdAt ?? now) < ($1.items.first?.createdAt ?? now) }
        for (captureID, group) in groups {
            var rejected: [(id: UUID, code: String)] = []
            var prepared: [Prepared] = []
            for item in group {
                switch envelopeItem(for: item, outbox: outbox) {
                case .success(let value): prepared.append(Prepared(item: item, envelopeItem: value.item, file: value.file))
                case .failure(let failure): rejected.append((item.id, failure.code))
                }
            }
            var current: [Prepared] = []
            func flush() {
                guard !current.isEmpty else { return }
                plans.append(plan(captureID: captureID, entries: current, rejected: rejected, deviceID: deviceID,
                                  now: now, timeZone: timeZone, locale: locale))
                rejected = []
                current = []
            }
            for entry in prepared {
                let candidate = current + [entry]
                if !current.isEmpty, !fits(candidate, captureID: captureID, deviceID: deviceID, now: now,
                                           timeZone: timeZone, locale: locale) { flush() }
                current.append(entry)
            }
            flush()
            if prepared.isEmpty, !rejected.isEmpty {
                // Only rejects: still reported, with no request to send.
                plans.append(InboxRequestPlan(envelope: envelopeShell(captureID: captureID.uuidString.lowercased(), group: group, deviceID: deviceID,
                                                                      now: now, timeZone: timeZone, locale: locale, items: []),
                                              files: [], itemIDs: [], rejected: rejected))
            }
        }
        return plans
    }

    private struct Failure: Error { let code: String }
    private struct Prepared { let item: InboxOutboxItem; let envelopeItem: InboxEnvelope.Item; let file: URL? }

    private static func envelopeItem(for item: InboxOutboxItem, outbox: InboxOutbox) -> Result<(item: InboxEnvelope.Item, file: URL?), Failure> {
        let id = item.id.uuidString.lowercased()
        switch item.kind {
        case .url:
            guard let url = item.url else { return .failure(Failure(code: "invalid_item")) }
            return .success((InboxEnvelope.Item(itemID: id, kind: "url", url: url, title: item.title.flatMap(clip500)), nil))
        case .text:
            guard let payload = outbox.payloadURL(for: item), FileManager.default.fileExists(atPath: payload.path)
            else { return .failure(Failure(code: "payload_missing")) }
            if item.byteCount <= Int64(InboxLimits.maxInlineTextBytes),
               let data = try? Data(contentsOf: payload), let text = String(data: data, encoding: .utf8),
               text.count <= InboxLimits.maxTextCharacters {
                return .success((InboxEnvelope.Item(itemID: id, kind: "text", text: text), nil))
            }
            return fileItem(item, payload: payload, id: id, name: "text.txt", mime: "text/plain")
        case .file:
            guard let payload = outbox.payloadURL(for: item), FileManager.default.fileExists(atPath: payload.path)
            else { return .failure(Failure(code: "payload_missing")) }
            let mime = InboxLimits.normalizeMime(item.mimeType)
            var result = fileItem(item, payload: payload, id: id, name: item.fileName ?? "file", mime: mime)
            // The device's text for a PDF or image (S2-07), when it fits the envelope: the server then skips the image path.
            if case .success(var value) = result, mime != "text/plain" {
                if let text = outbox.sidecarText(for: item), InboxTextSidecar.fits(text) { value.item.text = text }
                value.item.pages = item.pages
                result = .success(value)
            }
            return result
        }
    }

    private static func fileItem(_ item: InboxOutboxItem, payload: URL, id: String, name: String,
                                 mime: String) -> Result<(item: InboxEnvelope.Item, file: URL?), Failure> {
        guard InboxLimits.allowedMimes.contains(mime) else { return .failure(Failure(code: "unsupported_type")) }
        guard item.byteCount >= 1, item.byteCount <= InboxLimits.maxFileBytes else { return .failure(Failure(code: "too_large")) }
        guard let sha = item.sha256 else { return .failure(Failure(code: "invalid_item")) }
        // `part` is assigned when the request is assembled.
        return .success((InboxEnvelope.Item(itemID: id, kind: "file", part: nil, name: String(name.prefix(255)),
                                            declaredMime: mime, byteSize: item.byteCount, sha256: sha), payload))
    }

    private static func clip500(_ title: String) -> String? {
        let clipped = InboxLimits.clip(title, scalars: 500)
        return clipped.isEmpty ? nil : clipped
    }

    private static func fits(_ entries: [Prepared], captureID: UUID,
                             deviceID: UUID, now: Date, timeZone: TimeZone, locale: Locale) -> Bool {
        guard entries.count <= InboxLimits.maxItems else { return false }
        let bytes = entries.reduce(Int64(0)) { $0 + ($1.file == nil ? 0 : ($1.envelopeItem.byteSize ?? 0)) }
        guard bytes <= InboxLimits.maxRequestFileBytes else { return false }
        let shell = envelopeShell(captureID: captureID.uuidString.lowercased(), group: entries.map { $0.item }, deviceID: deviceID,
                                  now: now, timeZone: timeZone, locale: locale, items: entries.map { $0.envelopeItem })
        return ((try? shell.encoded().count) ?? .max) <= InboxLimits.envelopeBudgetBytes
    }

    private static func plan(captureID: UUID, entries: [Prepared],
                             rejected: [(id: UUID, code: String)], deviceID: UUID, now: Date, timeZone: TimeZone,
                             locale: Locale) -> InboxRequestPlan {
        var files: [InboxFilePart] = []
        var items: [InboxEnvelope.Item] = []
        for entry in entries {
            var envelopeItem = entry.envelopeItem
            if let file = entry.file {
                let part = "file-\(files.count)"
                envelopeItem.part = part
                files.append(InboxFilePart(part: part, url: file, fileName: envelopeItem.name ?? "file",
                                           mimeType: envelopeItem.declaredMime ?? "application/octet-stream"))
            }
            items.append(envelopeItem)
        }
        let envelope = envelopeShell(captureID: captureID.uuidString.lowercased(), group: entries.map { $0.item }, deviceID: deviceID,
                                     now: now, timeZone: timeZone, locale: locale, items: items)
        return InboxRequestPlan(envelope: envelope, files: files, itemIDs: entries.map { $0.item.id }, rejected: rejected)
    }

    private static func envelopeShell(captureID: String, group: [InboxOutboxItem], deviceID: UUID, now: Date, timeZone: TimeZone,
                                      locale: Locale, items: [InboxEnvelope.Item]) -> InboxEnvelope {
        let captured = group.map(\.createdAt).min() ?? now
        return InboxEnvelope(captureID: captureID, channel: group.first?.channel ?? "ios_share",
                             deviceID: deviceID.uuidString.lowercased(), capturedAt: timestamp(captured),
                             timeZone: String(timeZone.identifier.prefix(64)), locale: localeTag(locale), source: nil,
                             origin: group.first?.origin, items: items)
    }

    /// `2026-12-18T09:30:00Z`: ISO 8601 with a zone and no fractional seconds.
    static func timestamp(_ date: Date) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter.string(from: date)
    }

    /// `en_GB`, or `fr`: the language and region only (the contract allows letters, digits, `_` and `-`).
    static func localeTag(_ locale: Locale) -> String {
        let language = locale.language.languageCode?.identifier ?? "en"
        guard let region = locale.region?.identifier, region.count == 2 else { return language }
        return "\(language)_\(region)"
    }
}

extension InboxEnvelope.Item {
    nonisolated init(itemID: String, kind: String, part: String? = nil, name: String? = nil, declaredMime: String? = nil,
         byteSize: Int64? = nil, sha256: String? = nil, text: String? = nil, url: String? = nil, title: String? = nil) {
        self.itemID = itemID
        self.kind = kind
        self.part = part
        self.name = name
        self.declaredMime = declaredMime
        self.byteSize = byteSize
        self.sha256 = sha256
        self.pages = nil
        self.text = text
        self.url = url
        self.title = title
    }
}
