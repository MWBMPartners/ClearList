//
//  InboxContractVectorTests.swift
//  ClearlistTests
//
//  The Smart Inbox request against the shared contract vectors (InboxContractVectors.json,
//  an identical copy of supabase/tests/inbox-contract-vectors.json): envelope encoding, the
//  multipart body, and how outbox items become requests (CONTRACT.md sections 2, 5 and 6).
//

import Foundation
import Testing
@testable import Clearlist

private final class InboxVectorsBundleToken {}

private enum InboxVectors {
    static let root: [String: Any] = {
        let url = Bundle(for: InboxVectorsBundleToken.self).url(forResource: "InboxContractVectors", withExtension: "json")
            ?? URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("InboxContractVectors.json")
        do { return try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any] }
        catch { fatalError("InboxContractVectors.json: \(error)") }
    }()

    static var validEnvelopes: [(name: String, envelope: [String: Any])] {
        let rows = (root["envelopes"] as! [String: Any])["valid"] as! [[String: Any]]
        return rows.map { ($0["name"] as! String, $0["envelope"] as! [String: Any]) }
    }
}

/// One part of a multipart body: its headers and its bytes.
private struct MultipartPart {
    let headers: String
    let body: Data

    var name: String? { value(of: "name") }
    var fileName: String? { value(of: "filename") }
    var contentType: String? {
        headers.components(separatedBy: "\r\n").first { $0.lowercased().hasPrefix("content-type:") }
            .map { String($0.dropFirst("content-type:".count)).trimmingCharacters(in: .whitespaces) }
    }

    private func value(of key: String) -> String? {
        guard let range = headers.range(of: "; \(key)=\"") ?? headers.range(of: " \(key)=\"") else { return nil }
        let rest = headers[range.upperBound...]
        return rest.firstIndex(of: "\"").map { String(rest[..<$0]) }
    }
}

private func parseMultipart(_ data: Data, boundary: String) throws -> [MultipartPart] {
    let delimiter = Data("--\(boundary)".utf8)
    var ranges: [Range<Data.Index>] = []
    var cursor = data.startIndex
    while let found = data.range(of: delimiter, in: cursor..<data.endIndex) {
        ranges.append(found)
        cursor = found.upperBound
    }
    #expect(ranges.count >= 2)
    var parts: [MultipartPart] = []
    for index in 0..<(ranges.count - 1) {
        // After a delimiter: CRLF, headers, a blank line, the body, then CRLF before the next delimiter.
        var chunk = data[ranges[index].upperBound..<ranges[index + 1].lowerBound]
        #expect(chunk.starts(with: Data("\r\n".utf8)))
        chunk = chunk.dropFirst(2)
        #expect(chunk.suffix(2) == Data("\r\n".utf8))
        chunk = chunk.dropLast(2)
        let split = try #require(chunk.range(of: Data("\r\n\r\n".utf8)))
        let headers = String(decoding: chunk[chunk.startIndex..<split.lowerBound], as: UTF8.self)
        parts.append(MultipartPart(headers: headers, body: Data(chunk[split.upperBound...])))
    }
    // The closing delimiter ends in "--".
    #expect(data[ranges.last!.upperBound...].starts(with: Data("--".utf8)))
    return parts
}

private func makeBox() -> InboxOutbox {
    InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("inbox-vectors-\(UUID().uuidString)"))
}

@Suite(.serialized)
struct InboxContractVectorTests {
    // MARK: Envelope encoding

    @Test func everyValidVectorEnvelopeRoundTripsUnchanged() throws {
        for (name, raw) in InboxVectors.validEnvelopes {
            let data = try JSONSerialization.data(withJSONObject: raw)
            let envelope = try JSONDecoder().decode(InboxEnvelope.self, from: data)
            let again = try JSONSerialization.jsonObject(with: envelope.encoded()) as! [String: Any]
            #expect((again as NSDictionary).isEqual(to: raw), "round trip: \(name)")
        }
    }

    @Test func encodingLeavesOutEmptyOptionalFieldsAndUsesTheWireNames() throws {
        let item = InboxEnvelope.Item(itemID: "00000000-0000-4000-8000-000000000010", kind: "text", text: "Hello")
        let envelope = InboxEnvelope(captureID: "00000000-0000-4000-8000-000000000001", channel: "ios_share",
                                     deviceID: "00000000-0000-4000-8000-000000000002", capturedAt: "2026-12-18T09:30:00Z",
                                     timeZone: "Europe/London", locale: "en_GB", source: nil, items: [item])
        let object = try JSONSerialization.jsonObject(with: envelope.encoded()) as! [String: Any]
        #expect(Set(object.keys) == ["v", "capture_id", "channel", "device_id", "captured_at", "time_zone", "locale", "items"])
        #expect(object["v"] as? Int == 1)
        let first = (object["items"] as! [[String: Any]])[0]
        #expect(Set(first.keys) == ["item_id", "kind", "text"])
        // v1 refuses an owner field anywhere; nothing here can carry one.
        #expect(!String(decoding: try envelope.encoded(), as: UTF8.self).lowercased().contains("owner"))
    }

    @Test func timestampAndLocaleFollowTheContract() {
        let date = Date(timeIntervalSince1970: 1_766_050_200)
        let stamp = InboxEnvelopeBuilder.timestamp(date)
        #expect(stamp.hasSuffix("Z"))
        #expect(stamp.range(of: #"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z$"#, options: .regularExpression) != nil)
        #expect(InboxEnvelopeBuilder.localeTag(Locale(identifier: "en_GB")) == "en_GB")
        #expect(InboxEnvelopeBuilder.localeTag(Locale(identifier: "fr")) == "fr")
        #expect(InboxEnvelopeBuilder.localeTag(Locale(identifier: "de_DE@calendar=gregorian")) == "de_DE")
    }

    @Test func mimeNormalizationMatchesTheVectorForCharsetAndCase() {
        #expect(InboxLimits.normalizeMime("Application/PDF") == "application/pdf")
        #expect(InboxLimits.normalizeMime("text/plain; charset=utf-8") == "text/plain")
        #expect(InboxLimits.allowedMimes == ["application/pdf", "image/jpeg", "image/png", "image/heic", "image/heif", "text/plain"])
        // The vector with "declared mime with charset" is valid once the parameter is ignored.
        let row = InboxVectors.validEnvelopes.first { $0.name == "declared mime with charset" }
        let item = ((row?.envelope["items"] as? [[String: Any]])?.first)
        #expect(InboxLimits.allowedMimes.contains(InboxLimits.normalizeMime(item?["declared_mime"] as? String)))
    }

    // MARK: Multipart body

    @Test func multipartBodyHoldsTheEnvelopeFirstThenEachFileInOrder() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-mp-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        for (name, raw) in InboxVectors.validEnvelopes {
            let data = try JSONSerialization.data(withJSONObject: raw)
            let envelope = try JSONDecoder().decode(InboxEnvelope.self, from: data)
            var files: [InboxFilePart] = []
            var contents: [String: Data] = [:]
            for item in envelope.items where item.kind == "file" {
                let part = try #require(item.part)
                // Content bigger than one 64 KiB chunk, so chunk edges are crossed.
                let bytes = Data((0..<150_000).map { UInt8(($0 &* 7 &+ files.count) % 251) })
                let url = directory.appendingPathComponent("\(UUID().uuidString).bin")
                try bytes.write(to: url)
                contents[part] = bytes
                files.append(InboxFilePart(part: part, url: url, fileName: item.name ?? "file", mimeType: item.declaredMime ?? ""))
            }
            let boundary = InboxMultipart.newBoundary()
            let destination = directory.appendingPathComponent("\(UUID().uuidString).body")
            let length = try InboxMultipart.writeBody(envelope: envelope.encoded(), files: files, boundary: boundary, to: destination)
            let body = try Data(contentsOf: destination)
            #expect(Int64(body.count) == length, "length: \(name)")

            let parts = try parseMultipart(body, boundary: boundary)
            #expect(parts.count == 1 + files.count, "part count: \(name)")
            #expect(parts[0].name == "envelope")
            #expect(parts[0].contentType == "application/json")
            let sent = try JSONSerialization.jsonObject(with: parts[0].body) as! [String: Any]
            #expect((sent as NSDictionary).isEqual(to: raw), "envelope part: \(name)")
            for (index, file) in files.enumerated() {
                let part = parts[index + 1]
                #expect(part.name == file.part)
                #expect(part.fileName == file.fileName)
                #expect(part.contentType == file.mimeType)
                #expect(part.body == contents[file.part], "file bytes: \(name) \(file.part)")
            }
            // The first line is the boundary and the header names the same one.
            #expect(body.starts(with: Data("--\(boundary)\r\n".utf8)))
            #expect(InboxMultipart.contentType(boundary: boundary) == "multipart/form-data; boundary=\(boundary)")
        }
    }

    @Test func unsafeFileNamesCannotBreakOutOfTheHeader() {
        #expect(InboxMultipart.headerFileName("a\"b\r\nX-Evil: 1.pdf") == "abX-Evil: 1.pdf")
        #expect(InboxMultipart.headerFileName("../../etc/passwd") == "passwd")
        #expect(InboxMultipart.headerFileName("") == "file")
        #expect(InboxMultipart.headerFileName(String(repeating: "x", count: 300)).count == 120)
    }

    @Test func anOversizeEnvelopeIsRefusedBeforeAnythingIsWritten() throws {
        let destination = FileManager.default.temporaryDirectory.appendingPathComponent("inbox-big-\(UUID().uuidString).body")
        defer { try? FileManager.default.removeItem(at: destination) }
        let big = Data(repeating: 0x61, count: InboxLimits.maxEnvelopeBytes + 1)
        #expect(throws: InboxOutboxError.tooLarge) {
            try InboxMultipart.writeBody(envelope: big, files: [], boundary: "b", to: destination)
        }
        #expect(!FileManager.default.fileExists(atPath: destination.path))
    }

    // MARK: Outbox items to requests

    @Test func requestsKeepTheOutboxIdsSoARetryReplaysTheSameItems() throws {
        let box = makeBox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let capture = UUID()
        let text = try box.enqueueText("Booking ref ABC123", scope: "alice", captureID: capture)
        let link = try box.enqueueURL("https://example.com/recipe", scope: "alice", captureID: capture, title: "Dal")
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("src-\(UUID().uuidString).pdf")
        defer { try? FileManager.default.removeItem(at: source) }
        try Data("%PDF-1.7 hello".utf8).write(to: source)
        let file = try box.enqueueFile(copying: source, name: "Booking.pdf", mimeType: "application/pdf", scope: "alice", captureID: capture)
        let device = UUID()
        let pending = try box.pendingUpload(scope: "alice")

        let first = InboxEnvelopeBuilder.plans(for: pending, outbox: box, deviceID: device)
        let second = InboxEnvelopeBuilder.plans(for: pending, outbox: box, deviceID: device)
        #expect(first.count == 1)
        let plan = try #require(first.first)
        #expect(plan.envelope.items == second.first?.envelope.items)
        #expect(plan.envelope.captureID == capture.uuidString.lowercased())
        #expect(plan.envelope.deviceID == device.uuidString.lowercased())
        #expect(plan.envelope.channel == "ios_share")
        #expect(plan.envelope.v == 1)
        #expect(Set(plan.itemIDs) == [text.id, link.id, file.id])
        #expect(plan.envelope.items.map(\.itemID) == plan.itemIDs.map { $0.uuidString.lowercased() })

        let kinds = Dictionary(uniqueKeysWithValues: plan.envelope.items.map { ($0.itemID, $0) })
        let fileItem = try #require(kinds[file.id.uuidString.lowercased()])
        #expect(fileItem.kind == "file" && fileItem.part == "file-0" && fileItem.name == "Booking.pdf")
        #expect(fileItem.declaredMime == "application/pdf" && fileItem.byteSize == file.byteCount && fileItem.sha256 == file.sha256)
        #expect(plan.files.map(\.part) == ["file-0"])
        let linkItem = try #require(kinds[link.id.uuidString.lowercased()])
        #expect(linkItem.kind == "url" && linkItem.url == "https://example.com/recipe" && linkItem.title == "Dal")
        let textItem = try #require(kinds[text.id.uuidString.lowercased()])
        #expect(textItem.kind == "text" && textItem.text == "Booking ref ABC123" && textItem.part == nil)
        // Short text goes inline, never as a file part.
        #expect(plan.files.count == 1)
    }

    @Test func longTextTravelsAsAPlainTextFilePartSoTheEnvelopeStaysSmall() throws {
        let box = makeBox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let long = String(repeating: "Gate B12, boarding 09:40. ", count: 400)
        let item = try box.enqueueText(long, scope: "a", captureID: UUID())
        let plan = try #require(InboxEnvelopeBuilder.plans(for: [item], outbox: box, deviceID: UUID()).first)
        let sent = try #require(plan.envelope.items.first)
        #expect(sent.kind == "file" && sent.declaredMime == "text/plain" && sent.text == nil && sent.part == "file-0")
        #expect(try plan.envelope.encoded().count < InboxLimits.envelopeBudgetBytes)
    }

    @Test func aCaptureOfMoreThanTenItemsSplitsIntoRequestsOfAtMostTen() throws {
        let box = makeBox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let capture = UUID()
        let items = try (0..<23).map { try box.enqueueText("note \($0)", scope: "a", captureID: capture) }
        let plans = InboxEnvelopeBuilder.plans(for: items, outbox: box, deviceID: UUID())
        #expect(plans.map { $0.itemIDs.count }.reduce(0, +) == 23)
        #expect(plans.allSatisfy { $0.itemIDs.count <= InboxLimits.maxItems })
        #expect(plans.allSatisfy { $0.envelope.captureID == capture.uuidString.lowercased() })
        #expect(Set(plans.flatMap(\.itemIDs)) == Set(items.map(\.id)))
    }

    @Test func requestsStayUnderThirtyMillionFileBytesAndTwoCapturesNeverShareARequest() throws {
        let box = makeBox()
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("big-\(UUID().uuidString).pdf")
        defer { try? FileManager.default.removeItem(at: box.directory); try? FileManager.default.removeItem(at: source) }
        try Data(repeating: 0x25, count: 9_000_000).write(to: source)
        let capture = UUID()
        let files = try (0..<4).map { _ in
            try box.enqueueFile(copying: source, name: "a.pdf", mimeType: "application/pdf", scope: "a", captureID: capture)
        }
        let other = try box.enqueueText("other", scope: "a", captureID: UUID())
        let plans = InboxEnvelopeBuilder.plans(for: files + [other], outbox: box, deviceID: UUID())
        for plan in plans {
            let bytes = plan.envelope.items.reduce(Int64(0)) { $0 + ($1.byteSize ?? 0) }
            #expect(bytes <= InboxLimits.maxRequestFileBytes)
            #expect(plan.envelope.items.count <= InboxLimits.maxItems)
        }
        #expect(plans.count == 3) // 3 + 1 files of the first capture, then the other capture alone
    }

    @Test func anItemTheServerCouldNeverTakeIsRejectedHereAndNotSent() throws {
        let box = makeBox()
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("anim-\(UUID().uuidString).gif")
        defer { try? FileManager.default.removeItem(at: box.directory); try? FileManager.default.removeItem(at: source) }
        try Data("GIF89a".utf8).write(to: source)
        let gif = try box.enqueueFile(copying: source, name: "a.gif", mimeType: "image/gif", scope: "a", captureID: UUID())
        let plans = InboxEnvelopeBuilder.plans(for: [gif], outbox: box, deviceID: UUID())
        #expect(plans.flatMap(\.itemIDs).isEmpty)
        #expect(plans.flatMap(\.rejected).map(\.code) == ["unsupported_type"])
    }

    @Test func theEndpointMatchesTheAppsSupabaseConfiguration() {
        #expect(InboxEndpoint.production.url.absoluteString == "\(SupabaseManager.Config.edgeFunctionURL)/inbox-ingest")
        #expect(InboxEndpoint.production.anonKey == SupabaseManager.Config.anonKey)
    }

    /// S1-L6: the device's payload check gives the server's answer on every shared action vector.
    @Test func everySharedActionVectorGetsTheServersAnswerFromTheSwiftValidator() throws {
        let actions = try #require(InboxVectors.root["actions"] as? [String: Any])
        for (group, expectValid) in [("valid", true), ("invalid", false)] {
            let rows = try #require(actions[group] as? [[String: Any]])
            #expect(!rows.isEmpty)
            for row in rows {
                let name = row["name"] as? String ?? "?"
                let kind = try #require(row["kind"] as? String)
                let data = try JSONSerialization.data(withJSONObject: try #require(row["payload"]))
                let payload = try JSONDecoder().decode(InboxJSON.self, from: data)
                let error = InboxPayloads.validate(kind: kind, payload: payload)
                #expect((error == nil) == expectValid, "\(group): \(name) \(error?.reason ?? "accepted")")
            }
        }
    }
}
