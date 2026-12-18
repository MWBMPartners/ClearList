//
//  InboxURLSanitizerTests.swift
//  ClearlistTests
//
//  The link cleaner against the shared vectors (supabase/tests/url-sanitize-vectors.json, which the
//  Android test reads too), and the outbox queuing the cleaned link (GDPR sweep DEV-07).
//

import Foundation
import Testing
@testable import Clearlist

struct InboxURLSanitizerTests {
    private static let cases: [(name: String, input: String, expected: String)] = {
        // The repository's own file, found from this source file (tests run from a checkout).
        let url = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent()
            .deletingLastPathComponent().appendingPathComponent("supabase/tests/url-sanitize-vectors.json")
        do {
            let root = try JSONSerialization.jsonObject(with: Data(contentsOf: url)) as! [String: Any]
            return (root["cases"] as! [[String: String]]).map { ($0["name"]!, $0["input"]!, $0["expected"]!) }
        } catch { fatalError("url-sanitize-vectors.json: \(error)") }
    }()

    @Test func everySharedVectorGetsTheSameAnswer() {
        #expect(Self.cases.count >= 20)
        for vector in Self.cases {
            #expect(InboxURLSanitizer.clean(vector.input) == vector.expected, "\(vector.name)")
        }
    }

    @Test func theOutboxQueuesTheCleanedLink() throws {
        let box = InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("outbox-\(UUID().uuidString)"))
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let item = try box.enqueueURL("https://shop.example/p/1?utm_source=a&color=red&token=zz#top", scope: "alice", captureID: UUID())
        #expect(item.url == "https://shop.example/p/1?color=red")
        #expect(try box.items(scope: "alice").first?.url == "https://shop.example/p/1?color=red")
    }
}
