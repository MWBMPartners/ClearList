//
//  InboxOriginalTests.swift
//  ClearlistTests
//
//  S1-L8: the signed link to an original stays in the app: only our storage host, no redirects, a protected
//  temporary file, and only the types Quick Look can show. No network: the download is a stub.
//

import Foundation
import Testing
@testable import Clearlist

@Suite struct InboxOriginalTests {
    private func fetcher(status: Int = 200, mime: String? = "application/pdf", bytes: Int = 64,
                         calls: Calls = Calls()) -> InboxOriginalFetcher {
        InboxOriginalFetcher(storageHost: "abc.supabase.co", download: { request in
            calls.urls.append(request.url!)
            let file = FileManager.default.temporaryDirectory.appendingPathComponent("dl-\(UUID().uuidString)")
            try Data(repeating: 1, count: bytes).write(to: file)
            let headers = mime.map { ["Content-Type": $0] }
            return (file, HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: headers)!)
        }, directory: FileManager.default.temporaryDirectory.appendingPathComponent("inbox-original-\(UUID().uuidString)"))
    }

    final class Calls: @unchecked Sendable { var urls: [URL] = [] }

    @Test func onlyTheProjectsStorageHostOverHTTPSIsAllowed() {
        let f = fetcher()
        #expect(f.isAllowed(URL(string: "https://abc.supabase.co/storage/v1/object/sign/inbox-private/x?token=t")!))
        for bad in ["http://abc.supabase.co/x", "https://evil.example/x", "https://abc.supabase.co.evil.example/x",
                    "https://user:pw@abc.supabase.co/x", "https://abc.supabase.co:8443/x", "file:///etc/passwd"] {
            #expect(!f.isAllowed(URL(string: bad)!), "\(bad)")
        }
    }

    @Test func aLinkToAnotherHostIsNeverRequested() async {
        let calls = Calls()
        await #expect(throws: InboxOriginalError.notAllowed) { try await fetcher(calls: calls).fetch(URL(string: "https://evil.example/x")!) }
        #expect(calls.urls.isEmpty)
    }

    @Test func aGoodDownloadBecomesAProtectedFileWithAnExtension() async throws {
        let f = fetcher(mime: "application/pdf; charset=binary")
        let file = try await f.fetch(URL(string: "https://abc.supabase.co/x?token=t")!)
        defer { f.removeAll() }
        #expect(file.pathExtension == "pdf" && FileManager.default.fileExists(atPath: file.path))
        #expect(file.deletingLastPathComponent().path == f.directory.path)
    }

    @Test func refusalsLeaveNoFile() async {
        let url = URL(string: "https://abc.supabase.co/x?token=t")!
        await #expect(throws: InboxOriginalError.failed) { try await fetcher(status: 302).fetch(url) }
        await #expect(throws: InboxOriginalError.unsupported) { try await fetcher(mime: "text/html").fetch(url) }
        await #expect(throws: InboxOriginalError.unsupported) { try await fetcher(mime: nil).fetch(url) }
        var big = fetcher(bytes: 2048)
        big.maxBytes = 1024
        await #expect(throws: InboxOriginalError.tooLarge) { try await big.fetch(url) }
    }
}
