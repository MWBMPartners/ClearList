import Foundation
import Testing
@testable import Clearlist

struct InboxOutboxTests {
    private func outbox() -> InboxOutbox {
        InboxOutbox(directory: FileManager.default.temporaryDirectory.appendingPathComponent("outbox-\(UUID().uuidString)"))
    }

    @Test func enqueuePersistsAcrossReopen() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let capture = UUID()
        let text = try box.enqueueText("Booking ref ABC123", scope: "alice", captureID: capture)
        let link = try box.enqueueURL("https://example.com/recipe", scope: "alice", captureID: capture)
        let reopened = InboxOutbox(directory: box.directory)
        let items = try reopened.pendingUpload(scope: "alice")
        #expect(Set(items.map(\.id)) == [text.id, link.id])
        #expect(items.allSatisfy { $0.status == .localPending && $0.captureID == capture })
        let payload = try #require(reopened.payloadURL(for: text))
        #expect(try String(contentsOf: payload, encoding: .utf8) == "Booking ref ABC123")
        #expect(reopened.payloadURL(for: link) == nil)
    }

    @Test func rejectsEmptyTextAndNonWebURLs() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        #expect(throws: InboxOutboxError.invalidInput) { try box.enqueueText("  \n", scope: "a", captureID: UUID()) }
        #expect(throws: InboxOutboxError.invalidInput) { try box.enqueueURL("file:///etc/passwd", scope: "a", captureID: UUID()) }
    }

    @Test func fileIsStreamedWithHashAndSizeCap() throws {
        let box = outbox()
        let source = FileManager.default.temporaryDirectory.appendingPathComponent("src-\(UUID().uuidString).pdf")
        defer { try? FileManager.default.removeItem(at: box.directory); try? FileManager.default.removeItem(at: source) }
        let bytes = Data((0..<200_000).map { UInt8($0 % 251) })
        try bytes.write(to: source)
        let item = try box.enqueueFile(copying: source, name: "../Booking.pdf", mimeType: "application/pdf",
                                       scope: "alice", captureID: UUID())
        #expect(item.fileName == "Booking.pdf")
        #expect(item.byteCount == 200_000)
        #expect(item.sha256?.count == 64)
        let stored = try #require(box.payloadURL(for: item))
        #expect(try Data(contentsOf: stored) == bytes)
        // Over the cap: refused and nothing left behind.
        let big = FileManager.default.temporaryDirectory.appendingPathComponent("big-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: big) }
        FileManager.default.createFile(atPath: big.path, contents: nil)
        let handle = try FileHandle(forWritingTo: big)
        try handle.truncate(atOffset: UInt64(InboxOutbox.maxFileBytes) + 1)
        try handle.close()
        #expect(throws: InboxOutboxError.tooLarge) {
            try box.enqueueFile(copying: big, mimeType: nil, scope: "alice", captureID: UUID())
        }
        #expect(try box.items(scope: "alice").count == 1)
        let leftovers = try FileManager.default.contentsOfDirectory(atPath: box.directory.appendingPathComponent("files").path)
        #expect(leftovers.count == 1)
    }

    @Test func statesMoveForwardAndFiledIsFinal() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let item = try box.enqueueText("hello", scope: "alice", captureID: UUID())
        let importID = UUID()
        #expect(try box.move(id: item.id, scope: "alice", to: .received, importID: importID).importID == importID)
        try box.move(id: item.id, scope: "alice", to: .processing)
        try box.move(id: item.id, scope: "alice", to: .needsReview)
        #expect(try box.unresolvedCount(scope: "alice") == 1)
        try box.move(id: item.id, scope: "alice", to: .filed)
        #expect(throws: InboxOutboxError.invalidMove) { try box.move(id: item.id, scope: "alice", to: .queued) }
        #expect(try box.pendingUpload(scope: "alice").isEmpty)
    }

    @Test func failedItemKeepsErrorAndCanRetry() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let item = try box.enqueueText("hello", scope: "alice", captureID: UUID())
        try box.recordAttempt(id: item.id, scope: "alice")
        let failed = try box.move(id: item.id, scope: "alice", to: .failed, error: "unavailable")
        #expect(failed.lastError == "unavailable" && failed.attempts == 1)
        let retried = try box.move(id: item.id, scope: "alice", to: .localPending)
        #expect(retried.lastError == nil)
        #expect(!InboxStatus.localPending.isConfirmedByServer)
    }

    @Test func statusModelRules() {
        #expect(InboxStatus.allCases.count == 9)
        #expect(InboxStatus(serverStatus: "needs_review") == .needsReview)
        #expect(InboxStatus(serverStatus: "ready") == nil)
        #expect(InboxStatus(serverStatus: "consent_held") == .consentHeld)
        #expect(InboxStatus.consentHeld.isUnresolved && InboxStatus.consentHeld.isConfirmedByServer)
        #expect(InboxStatus(rawValue: "quota_held") == .quotaHeld)
        #expect(InboxStatus.localPending.label == "Saved on Device")
        #expect(InboxStatus.received.label == "Received")
        #expect(InboxStatus.filed.label == "Organised")
        #expect(!InboxStatus.localPending.canMove(to: .filed))
        #expect(InboxStatus.quotaHeld.canMove(to: .queued))
        for status in InboxStatus.allCases { #expect(!InboxStatus.filed.canMove(to: status) || status == .filed) }
    }

    @Test func concurrentWritersThroughTheLockLoseNothing() async throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let writers = 8, perWriter = 10
        try await withThrowingTaskGroup(of: Void.self) { group in
            for writer in 0..<writers {
                group.addTask {
                    // Each task opens its own handle on the same directory, as a separate process would.
                    let mine = InboxOutbox(directory: box.directory)
                    for n in 0..<perWriter {
                        try mine.enqueueText("w\(writer)-\(n)", scope: "alice", captureID: UUID())
                    }
                }
            }
            try await group.waitForAll()
        }
        let items = try box.items(scope: "alice")
        #expect(items.count == writers * perWriter)
        #expect(Set(items.map(\.id)).count == writers * perWriter)
    }

    @Test func corruptIndexReadsEmptyAndIsPreservedOnNextWrite() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        try box.enqueueText("first", scope: "alice", captureID: UUID())
        let index = box.directory.appendingPathComponent("outbox.json")
        try Data("{not json".utf8).write(to: index)
        #expect(try box.items(scope: "alice").isEmpty)
        let fresh = try box.enqueueText("second", scope: "alice", captureID: UUID())
        #expect(try box.items(scope: "alice").map(\.id) == [fresh.id])
        let names = try FileManager.default.contentsOfDirectory(atPath: box.directory.path)
        #expect(names.contains { $0.hasPrefix("outbox.corrupt-") })
    }

    @Test func accountsAreScoped() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let alice = try box.enqueueText("a", scope: "alice", captureID: UUID())
        let bob = try box.enqueueText("b", scope: "bob", captureID: UUID())
        #expect(try box.items(scope: "alice").map(\.id) == [alice.id])
        #expect(try box.item(id: alice.id, scope: "bob") == nil)
        #expect(throws: InboxOutboxError.notFound) { try box.move(id: alice.id, scope: "bob", to: .received) }
        #expect(try box.remove(id: alice.id, scope: "bob") == false)
        try box.removeAccountData(scope: "alice")
        #expect(try box.items(scope: "alice").isEmpty)
        #expect(box.payloadURL(for: alice).map { !FileManager.default.fileExists(atPath: $0.path) } == true)
        #expect(try box.items(scope: "bob").map(\.id) == [bob.id])
    }

    @Test func filedItemsAreSweptAfterTheirRetention() throws {
        let box = outbox()
        defer { try? FileManager.default.removeItem(at: box.directory) }
        let item = try box.enqueueText("x", scope: "alice", captureID: UUID())
        try box.move(id: item.id, scope: "alice", to: .received)
        try box.move(id: item.id, scope: "alice", to: .filed)
        #expect(try box.sweepFiled(olderThan: 3600) == 0)
        #expect(try box.sweepFiled(olderThan: 3600, now: .now.addingTimeInterval(7200)) == 1)
        #expect(try box.items(scope: "alice").isEmpty)
    }

    @Test func captureKeyRoundTripsInTheKeychain() throws {
        let keychain = InboxKeychain(service: "com.mwbm.Clearlist.tests.\(UUID().uuidString)", accessGroup: nil)
        defer { keychain.delete(scope: "alice") }
        #expect(keychain.load(scope: "alice") == nil)
        try keychain.save(InboxCaptureKey(keyID: "k1", secret: "s3cret.with.dots"), scope: "alice")
        try keychain.save(InboxCaptureKey(keyID: "k2", secret: "newer"), scope: "alice")
        #expect(keychain.load(scope: "alice")?.headerValue == "k2.newer")
        #expect(keychain.load(scope: "bob") == nil)
        #expect(keychain.delete(scope: "alice"))
        #expect(keychain.load(scope: "alice") == nil)
        #expect(InboxCaptureKey(headerValue: "nodot") == nil)
        #expect(InboxCaptureKey(headerValue: "id.a.b")?.secret == "a.b")
    }
}
