//
//  InboxUploaderTests.swift
//  ClearlistTests
//
//  The Smart Inbox uploader against a stub `URLProtocol` on an ephemeral session (a background
//  session can't be stubbed; the delegate, outbox and state logic are the same). Covers offline,
//  401, 2xx with the import id, a 200 replay, retry with backoff, and cancel.
//

import Foundation
import Testing
@testable import Clearlist

/// Answers each request from `handler`. Requests are recorded; `.hang` never answers until cancelled.
nonisolated final class InboxStubProtocol: URLProtocol {
    enum Behavior: Sendable {
        case respond(status: Int, body: String, headers: [String: String])
        case fail(URLError.Code)
        case hang
    }

    private static let lock = NSLock()
    nonisolated(unsafe) private static var handler: (@Sendable (URLRequest) -> Behavior)?
    nonisolated(unsafe) private static var seen: [URLRequest] = []

    static func install(_ handler: @escaping @Sendable (URLRequest) -> Behavior) {
        lock.lock(); defer { lock.unlock() }
        self.handler = handler
        seen = []
    }

    static var requests: [URLRequest] { lock.lock(); defer { lock.unlock() }; return seen }

    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }

    override func startLoading() {
        Self.lock.lock()
        Self.seen.append(request)
        let handler = Self.handler
        Self.lock.unlock()
        switch handler?(request) ?? .fail(.cannotConnectToHost) {
        case .respond(let status, let body, let headers):
            let response = HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: "HTTP/1.1", headerFields: headers)!
            client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
            client?.urlProtocol(self, didLoad: Data(body.utf8))
            client?.urlProtocolDidFinishLoading(self)
        case .fail(let code):
            client?.urlProtocol(self, didFailWithError: URLError(code))
        case .hang:
            break
        }
    }

    override func stopLoading() {}
}

/// A mutable clock the uploader reads, so backoff is tested without waiting.
nonisolated final class InboxTestClock: @unchecked Sendable {
    private let lock = NSLock()
    private var current: Date
    init(_ start: Date = Date()) { current = start }
    var now: Date { lock.lock(); defer { lock.unlock() }; return current }
    func advance(_ seconds: TimeInterval) { lock.lock(); current = current.addingTimeInterval(seconds); lock.unlock() }
}

@Suite(.serialized)
struct InboxUploaderTests {
    private let scope = "alice"

    private struct Harness {
        let outbox: InboxOutbox
        let uploader: InboxUploader
        let clock: InboxTestClock
        let defaults: UserDefaults
        let suite: String
        var flag: InboxCaptureKeyFlag { InboxCaptureKeyFlag(defaults: defaults) }

        func cleanUp() {
            uploader.invalidate()
            try? FileManager.default.removeItem(at: outbox.directory)
            defaults.removePersistentDomain(forName: suite)
        }
    }

    private func harness(key: InboxCaptureKey? = InboxCaptureKey(keyID: "kid", secret: "s3cret")) -> Harness {
        let suite = "inbox-uploader-tests-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        let outbox = InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("inbox-up-\(UUID().uuidString)"))
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [InboxStubProtocol.self]
        let clock = InboxTestClock()
        let uploader = InboxUploader(outbox: outbox, sessionConfiguration: configuration, keyProvider: { _ in key },
                                     defaults: defaults, clock: { clock.now }, jitter: { 1.0 })
        return Harness(outbox: outbox, uploader: uploader, clock: clock, defaults: defaults, suite: suite)
    }

    private func queueText(_ box: InboxOutbox, _ text: String = "Hotel Lisbon, 1 March") throws -> InboxOutboxItem {
        try box.enqueueText(text, scope: scope, captureID: UUID())
    }

    private func okBody(for item: InboxOutboxItem, importID: UUID) -> String {
        #"{"imports":[{"item_id":"\#(item.id.uuidString.lowercased())","import_id":"\#(importID.uuidString.lowercased())"}]}"#
    }

    // MARK: 2xx

    @Test func aTwoHundredTwoMakesTheItemReceivedWithItsImportID() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        let importID = UUID()
        let body = okBody(for: item, importID: importID)
        InboxStubProtocol.install { _ in .respond(status: 202, body: body, headers: [:]) }

        let report = await h.uploader.drain(scope: scope)
        #expect(report.started == 1)
        // Nothing claims "Received" before the answer arrives.
        await h.uploader.waitUntilIdle()
        let stored = try #require(try h.outbox.item(id: item.id, scope: scope))
        #expect(stored.status == .received)
        #expect(stored.importID == importID)
        #expect(try h.outbox.pendingUpload(scope: scope).isEmpty)

        let request = try #require(InboxStubProtocol.requests.first)
        #expect(request.httpMethod == "POST")
        #expect(request.value(forHTTPHeaderField: "X-ClearList-Capture") == "kid.s3cret")
        #expect(request.value(forHTTPHeaderField: "apikey") == InboxEndpoint.production.anonKey)
        #expect(request.value(forHTTPHeaderField: "Content-Type")?.hasPrefix("multipart/form-data; boundary=") == true)
        #expect(request.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(request.url == InboxEndpoint.production.url)
    }

    @Test func aReplayThatReturnsTwoHundredForTheSameIDsStillConfirmsTheItem() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        let importID = UUID()
        let body = okBody(for: item, importID: importID)
        // First the answer is lost (a network error after the server stored it), then the replay answers 200.
        let calls = LockedCounter()
        InboxStubProtocol.install { _ in
            calls.increment() == 1 ? .fail(.networkConnectionLost) : .respond(status: 200, body: body, headers: [:])
        }
        await h.uploader.drain(scope: scope)
        await h.uploader.waitUntilIdle()
        #expect(try h.outbox.item(id: item.id, scope: scope)?.status == .localPending)

        h.clock.advance(60)
        await h.uploader.drain(scope: scope)
        await h.uploader.waitUntilIdle()
        let stored = try #require(try h.outbox.item(id: item.id, scope: scope))
        #expect(stored.status == .received && stored.importID == importID)
        // Same item and capture ids both times: the server deduplicates on them.
        #expect(InboxStubProtocol.requests.count == 2)
    }

    @Test func aBodyThatDoesNotParseStillConfirmsOnTheTwoHundredOne() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        InboxStubProtocol.install { _ in .respond(status: 202, body: "ok", headers: [:]) }
        await h.uploader.drain(scope: scope)
        await h.uploader.waitUntilIdle()
        let stored = try #require(try h.outbox.item(id: item.id, scope: scope))
        #expect(stored.status == .received && stored.importID == nil)
    }

    // MARK: Offline

    @Test func offlineLeavesTheItemSavedOnDeviceAndWaitsBeforeTryingAgain() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        InboxStubProtocol.install { _ in .fail(.notConnectedToInternet) }
        await h.uploader.drain(scope: scope)
        await h.uploader.waitUntilIdle()
        let stored = try #require(try h.outbox.item(id: item.id, scope: scope))
        #expect(stored.status == .localPending)
        #expect(stored.attempts == 1)
        #expect(stored.status.label == "Saved on Device")
        // Backing off: an immediate drain sends nothing.
        let again = await h.uploader.drain(scope: scope)
        #expect(again.started == 0 && again.waiting == 1)
        #expect(InboxStubProtocol.requests.count == 1)
    }

    // MARK: 401

    @Test func aFourOhOneKeepsTheItemPendingAndFlagsTheKeyForReRegistration() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        InboxStubProtocol.install { _ in .respond(status: 401, body: #"{"error":"unauthenticated","retryable":true}"#, headers: [:]) }
        await h.uploader.drain(scope: scope)
        await h.uploader.waitUntilIdle()
        let stored = try #require(try h.outbox.item(id: item.id, scope: scope))
        #expect(stored.status == .localPending)
        #expect(h.flag.isFlagged(scope: scope))
        #expect(!h.flag.isFlagged(scope: "bob"))

        // Nothing more is sent for this account until the key is re-registered.
        let held = await h.uploader.drain(scope: scope)
        #expect(held.skipped == .needsRegistration && held.started == 0)
        #expect(InboxStubProtocol.requests.count == 1)

        // S1-11 registers a new key, clears the flag and drains: the item goes.
        let body = okBody(for: item, importID: UUID())
        InboxStubProtocol.install { _ in .respond(status: 202, body: body, headers: [:]) }
        h.flag.clear(scope: scope)
        let resumed = await h.uploader.drain(scope: scope)
        #expect(resumed.started == 1)
        await h.uploader.waitUntilIdle()
        #expect(try h.outbox.item(id: item.id, scope: scope)?.status == .received)
    }

    @Test func withoutACaptureKeyNothingIsSentAndTheItemStaysPending() async throws {
        let h = harness(key: nil); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        InboxStubProtocol.install { _ in .respond(status: 202, body: "{}", headers: [:]) }
        let report = await h.uploader.drain(scope: scope)
        #expect(report.skipped == .noKey)
        #expect(InboxStubProtocol.requests.isEmpty)
        #expect(try h.outbox.item(id: item.id, scope: scope)?.status == .localPending)
    }

    // MARK: Retry and backoff

    @Test func serverErrorsBackOffThirtySecondsThenDoubleAndThenSucceed() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        let body = okBody(for: item, importID: UUID())
        let calls = LockedCounter()
        InboxStubProtocol.install { _ in
            calls.increment() < 3 ? .respond(status: 503, body: #"{"error":"unavailable","retryable":true}"#, headers: [:])
                                  : .respond(status: 202, body: body, headers: [:])
        }
        await h.uploader.drain(scope: scope); await h.uploader.waitUntilIdle()
        #expect(try h.outbox.item(id: item.id, scope: scope)?.attempts == 1)

        h.clock.advance(29)
        #expect(await h.uploader.drain(scope: scope).started == 0)   // still inside the 30 s wait
        h.clock.advance(2)
        #expect(await h.uploader.drain(scope: scope).started == 1)   // 31 s: sent again, fails again
        await h.uploader.waitUntilIdle()
        #expect(try h.outbox.item(id: item.id, scope: scope)?.attempts == 2)

        h.clock.advance(59)
        #expect(await h.uploader.drain(scope: scope).started == 0)   // the second wait is 60 s
        h.clock.advance(2)
        #expect(await h.uploader.drain(scope: scope).started == 1)
        await h.uploader.waitUntilIdle()
        #expect(try h.outbox.item(id: item.id, scope: scope)?.status == .received)
        #expect(InboxStubProtocol.requests.count == 3)
    }

    @Test func aRetryAfterLongerThanTheBackoffIsHonoured() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        InboxStubProtocol.install { _ in .respond(status: 429, body: #"{"error":"rate_limited","retryable":true}"#, headers: ["Retry-After": "600"]) }
        await h.uploader.drain(scope: scope); await h.uploader.waitUntilIdle()
        h.clock.advance(300)
        #expect(await h.uploader.drain(scope: scope).started == 0)
        h.clock.advance(301)
        #expect(await h.uploader.drain(scope: scope).started == 1)
        await h.uploader.waitUntilIdle()
        #expect(try h.outbox.item(id: item.id, scope: scope)?.status == .localPending)
    }

    @Test func afterADayOfFailuresTheItemBecomesFailedSoTheUserIsAsked() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        InboxStubProtocol.install { _ in .respond(status: 503, body: "", headers: [:]) }
        await h.uploader.drain(scope: scope); await h.uploader.waitUntilIdle()
        h.clock.advance(InboxBackoff.giveUpAfter + 120)
        await h.uploader.drain(scope: scope); await h.uploader.waitUntilIdle()
        let stored = try #require(try h.outbox.item(id: item.id, scope: scope))
        #expect(stored.status == .failed)
        #expect(stored.lastError == "unavailable")
    }

    @Test func aRequestTheServerRefusesForGoodFailsAtOnceWithTheErrorCode() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        InboxStubProtocol.install { _ in .respond(status: 413, body: #"{"error":"too_large","retryable":false}"#, headers: [:]) }
        await h.uploader.drain(scope: scope); await h.uploader.waitUntilIdle()
        let stored = try #require(try h.outbox.item(id: item.id, scope: scope))
        #expect(stored.status == .failed && stored.lastError == "too_large")
        #expect(try h.outbox.pendingUpload(scope: scope).isEmpty)
        // "Try Again" puts it back in the queue.
        try h.uploader.retry(itemID: item.id, scope: scope)
        #expect(try h.outbox.item(id: item.id, scope: scope)?.status == .localPending)
    }

    // MARK: Cancel

    @Test func cancelStopsTheUploadAndTheItemIsNotSentAgain() async throws {
        let h = harness(); defer { h.cleanUp() }
        let item = try queueText(h.outbox)
        InboxStubProtocol.install { _ in .hang }
        #expect(await h.uploader.drain(scope: scope).started == 1)
        await h.uploader.cancel(itemIDs: [item.id], scope: scope)
        await h.uploader.waitUntilIdle()
        let stored = try #require(try h.outbox.item(id: item.id, scope: scope))
        #expect(stored.status == .failed && stored.lastError == "cancelled")
        #expect(stored.attempts == 0)
        #expect(await h.uploader.drain(scope: scope).started == 0)
        #expect(InboxStubProtocol.requests.count == 1)
    }

    @Test func cancelAllStopsOnlyThatAccountsSendsAndRemovesTheirBodyFiles() async throws {
        let h = harness(); defer { h.cleanUp() }
        let mine = try queueText(h.outbox, "my own hotel booking")
        let theirs = try h.outbox.enqueueText("bob's note", scope: "bob", captureID: UUID())
        InboxStubProtocol.install { _ in .hang }
        #expect(await h.uploader.drain(scope: scope).started == 1)
        #expect(await h.uploader.drain(scope: "bob").started == 1)
        let bodies = h.outbox.directory.appendingPathComponent("uploads")
        #expect(((try? FileManager.default.contentsOfDirectory(atPath: bodies.path)) ?? []).count == 2)

        await h.uploader.cancelAll(scope: scope)
        for _ in 0..<100 where ((try? FileManager.default.contentsOfDirectory(atPath: bodies.path)) ?? []).count > 1 { try await Task.sleep(nanoseconds: 20_000_000) }
        // Alice's task is cancelled and its body is gone; Bob's send and body are untouched; nothing moved to "failed".
        #expect(((try? FileManager.default.contentsOfDirectory(atPath: bodies.path)) ?? []).count == 1)
        #expect(try h.outbox.item(id: mine.id, scope: scope)?.status == .localPending)
        #expect(try h.outbox.item(id: theirs.id, scope: "bob")?.status == .localPending)
    }

    @Test func cancellingOneItemOfARequestSendsTheOthersAgain() async throws {
        let h = harness(); defer { h.cleanUp() }
        let capture = UUID()
        let first = try h.outbox.enqueueText("first note", scope: scope, captureID: capture)
        let second = try h.outbox.enqueueText("second note", scope: scope, captureID: capture)
        InboxStubProtocol.install { _ in .hang }
        #expect(await h.uploader.drain(scope: scope).started == 1)   // one request carries both
        await h.uploader.cancel(itemIDs: [first.id], scope: scope)
        await h.uploader.waitUntilIdle()
        #expect(try h.outbox.item(id: first.id, scope: scope)?.status == .failed)
        #expect(try h.outbox.item(id: second.id, scope: scope)?.status == .localPending)

        let body = okBody(for: second, importID: UUID())
        InboxStubProtocol.install { _ in .respond(status: 202, body: body, headers: [:]) }
        #expect(await h.uploader.drain(scope: scope).started == 1)
        await h.uploader.waitUntilIdle()
        #expect(try h.outbox.item(id: second.id, scope: scope)?.status == .received)
        #expect(try h.outbox.item(id: first.id, scope: scope)?.status == .failed)
    }

    // MARK: Pure mapping and helpers

    @Test func responsesMapToTheContractsClientActions() {
        func map(_ status: Int, _ body: String = "", retryAfter: String? = nil) -> InboxUploadOutcome {
            InboxUploadOutcome.map(status: status, body: Data(body.utf8), retryAfter: retryAfter)
        }
        #expect(map(202) == .confirmed(imports: [:]))
        #expect(map(200) == .confirmed(imports: [:]))
        #expect(map(401) == .unauthenticated)
        #expect(map(403, #"{"error":"not_enabled"}"#) == .retry(after: nil, code: "not_enabled"))
        #expect(map(429, "", retryAfter: "120") == .retry(after: 120, code: "rate_limited"))
        #expect(map(503) == .retry(after: nil, code: "unavailable"))
        #expect(map(400, #"{"error":"invalid_envelope"}"#) == .rejected(code: "invalid_envelope"))
        #expect(map(409, #"{"error":"idempotency_conflict"}"#) == .rejected(code: "idempotency_conflict"))
        #expect(map(413) == .rejected(code: "too_large"))
        #expect(map(415) == .rejected(code: "unsupported_type"))
        // An error body can't smuggle a message in: odd codes are ignored.
        #expect(map(400, #"{"error":"Bad thing: user@example.com"}"#) == .rejected(code: "invalid_envelope"))
    }

    @Test func backoffDoublesFromThirtySecondsAndCapsAtAnHour() {
        #expect(InboxBackoff.delay(afterFailures: 1) == 30)
        #expect(InboxBackoff.delay(afterFailures: 2) == 60)
        #expect(InboxBackoff.delay(afterFailures: 3) == 120)
        #expect(InboxBackoff.delay(afterFailures: 8) == 3600)
        #expect(InboxBackoff.delay(afterFailures: 99) == 3600)
    }

    @Test func smartFilingIsOffUnlessTheSettingWritesIt() {
        let suite = "inbox-smart-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        #expect(!InboxSmartFiling.isEnabled(in: defaults))
        InboxSmartFiling.setEnabled(true, in: defaults)
        #expect(InboxSmartFiling.isEnabled(in: defaults))
        InboxSmartFiling.setEnabled(false, in: defaults)
        #expect(!InboxSmartFiling.isEnabled(in: defaults))
    }
}

nonisolated final class LockedCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0
    func increment() -> Int { lock.lock(); defer { lock.unlock() }; value += 1; return value }
}
