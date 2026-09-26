import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite struct AccountLifecycleTests {
    @MainActor private final class SuspendedTransport {
        var requests: [URLRequest] = []
        var continuation: CheckedContinuation<(Data, URLResponse), Error>?
        func send(_ request: URLRequest) async throws -> (Data, URLResponse) {
            requests.append(request)
            return try await withCheckedThrowingContinuation { continuation = $0 }
        }
        func complete() {
            let response = HTTPURLResponse(url: requests[0].url!, statusCode: 200, httpVersion: nil, headerFields: nil)!
            continuation?.resume(returning: (Data("[]".utf8), response))
            continuation = nil
        }
    }

    @Test func suspendedAccountAResponseCannotReconcileIntoAccountB() async throws {
        let transport = SuspendedTransport()
        let gate = AccountRequestGate(scope: "account-a", transport: transport.send)
        var reconciled = false
        let send = Task {
            do {
                _ = try await gate.send(URLRequest(url: URL(string: "https://example.invalid/list")!))
                reconciled = true
            } catch is CancellationError {} catch { Issue.record(error) }
        }
        while transport.continuation == nil { await Task.yield() }
        gate.transition(to: "account-b")
        transport.complete()
        await send.value
        #expect(!reconciled)
        #expect(transport.requests.count == 1)
    }

    @Test func staleBatchCannotSendItsNextRequestWithANewAccountsCredentials() async throws {
        var requests = 0
        let gate = AccountRequestGate(scope: "account-a") { request in
            requests += 1
            return (Data(), HTTPURLResponse(url: request.url!, statusCode: 200, httpVersion: nil, headerFields: nil)!)
        }
        let original = gate.lease
        try await AccountOperation.$lease.withValue(original) {
            _ = try await gate.send(URLRequest(url: URL(string: "https://example.invalid/first")!))
            gate.transition(to: "account-b")
            do {
                _ = try await gate.send(URLRequest(url: URL(string: "https://example.invalid/must-not-send")!))
                Issue.record("An A operation sent a request after switching to B")
            } catch is CancellationError {}
        }
        #expect(requests == 1)
    }

    @Test func signingOutAndBackIntoSameAccountRejectsOldRefresh() async throws {
        let transport = SuspendedTransport()
        let gate = AccountRequestGate(scope: "account-a", transport: transport.send)
        let old = gate.lease
        let request = Task { try await gate.send(URLRequest(url: URL(string: "https://example.invalid/refresh")!)) }
        while transport.continuation == nil { await Task.yield() }
        gate.transition(to: "guest")
        gate.transition(to: "account-a")
        transport.complete()
        do { _ = try await request.value; Issue.record("Old refresh was accepted") }
        catch is CancellationError {}
        #expect(gate.lease.scope == old.scope)
        #expect(gate.lease.generation != old.generation)
    }

    @Test func sameRemoteIDsRemainSeparateAcrossSavedAccountCopies() throws {
        let container = try ModelContainer(for: ClearList.self, ListItem.self, AppliedInboxOperation.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let remoteID = UUID()
        let a = ClearList(id: remoteID, name: "A private collaboration")
        a.isSharedRemotely = true; a.sharedAccountScope = "a"
        let b = ClearList(id: remoteID, name: "B collaboration")
        b.isSharedRemotely = true; b.sharedAccountScope = "b"
        let personalA = ClearList(name: "Device and iCloud personal")
        personalA.backupAccountScope = "a"
        let personalB = ClearList(name: "B backup")
        personalB.backupAccountScope = "b"
        let unknown = ClearList(name: "Unassigned")
        unknown.backupAccountScope = AccountDataMigration.unassignedBackup
        let legacy = ClearList(name: "Unknown legacy shared")
        legacy.isSharedRemotely = true; legacy.sharedAccountScope = nil
        for list in [a, b, personalA, personalB, unknown, legacy] { context.insert(list) }
        try context.save()
        let fetched = try ModelContext(container).fetch(FetchDescriptor<ClearList>())
        #expect(fetched.filter { $0.id == remoteID }.count == 2)
        #expect(fetched.filter { $0.isVisible(in: "b") }.map(\.name).sorted() ==
                ["B backup", "B collaboration", "Device and iCloud personal", "Unassigned"].sorted())
        #expect(fetched.filter { $0.isEligibleForBackup(in: "b") }.map(\.name) == ["B backup"])
        #expect(fetched.filter { $0.isVisible(in: "guest") }.count == 3)
        #expect(!legacy.isVisible(in: "a"))
    }

    @Test func deletionRetryRestoresExactProofAndBearerWithoutCurrentSession() throws {
        let attempt = AccountDeletionAttempt(scope: "a", bearer: "original-expired-jwt",
            authorizationCode: "single-use-code", identityToken: "apple-proof", nonce: "raw-nonce")
        let original = try attempt.request(baseURL: "https://example.invalid", anonKey: "public")
        let restored = try JSONDecoder().decode(AccountDeletionAttempt.self, from: JSONEncoder().encode(attempt))
        let gate = AccountRequestGate(scope: "a")
        gate.transition(to: "guest")
        gate.transition(to: "b")
        let retry = try restored.request(baseURL: "https://example.invalid", anonKey: "public")
        #expect(retry.value(forHTTPHeaderField: "Authorization") == "Bearer original-expired-jwt")
        #expect(retry.httpBody == original.httpBody)
        #expect(restored.scope == "a")
        #expect(restored.scope != gate.lease.scope)
    }

    @Test func inboxReceiptSharesTransactionAndSurvivesReload() throws {
        let container = try ModelContainer(for: ClearList.self, AppliedInboxOperation.self,
            configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        let context = ModelContext(container)
        let operation = UUID()
        context.insert(ClearList(name: "Imported once"))
        context.insert(AppliedInboxOperation(operationID: operation, accountScope: "a"))
        try context.save()
        let reloaded = ModelContext(container)
        let receipts = try reloaded.fetch(FetchDescriptor<AppliedInboxOperation>())
        #expect(receipts.contains { $0.accountScope == "a" && $0.operationID == operation })
        #expect(!receipts.contains { $0.accountScope == "b" && $0.operationID == operation })
    }
    @Test func deletionCleanupFailureRetainsDurableProofAndSession() throws {
        enum Failure: Error { case disk }
        let session = SupabaseSession(accessToken: "original", refreshToken: "refresh", expiresAt: .distantPast, userId: "a")
        let proof = AccountDeletionAttempt(scope: "a", bearer: "original", authorizationCode: "code", identityToken: "apple", nonce: "nonce")
        var durable = try JSONEncoder().encode(PersistedAuthState(session: session, deletionAttempt: proof))
        var committed = false
        do {
            try AccountDeletionFinalizer.finish(prepare: { throw Failure.disk }, persistSignedOutState: {
                durable = try JSONEncoder().encode(PersistedAuthState(session: nil, deletionAttempt: nil))
            }, commit: { committed = true })
            Issue.record("Expected cleanup failure")
        } catch Failure.disk {}
        let restored = try JSONDecoder().decode(PersistedAuthState.self, from: durable)
        #expect(restored.deletionAttempt == proof)
        #expect(restored.session?.accessToken == "original")
        #expect(!committed)
    }

    @Test func deletionSecureStorageFailureCanRetryWithoutLosingProof() throws {
        enum Failure: Error { case keychain }
        let session = SupabaseSession(accessToken: "original", refreshToken: "refresh", expiresAt: .distantPast, userId: "a")
        let proof = AccountDeletionAttempt(scope: "a", bearer: "original", authorizationCode: "code", identityToken: "apple", nonce: "nonce")
        var durable = try JSONEncoder().encode(PersistedAuthState(session: session, deletionAttempt: proof))
        var commits = 0
        do {
            try AccountDeletionFinalizer.finish(prepare: {}, persistSignedOutState: { throw Failure.keychain }, commit: { commits += 1 })
            Issue.record("Expected storage failure")
        } catch Failure.keychain {}
        let pending = try JSONDecoder().decode(PersistedAuthState.self, from: durable)
        #expect(pending.deletionAttempt == proof)
        #expect(commits == 0)
        try AccountDeletionFinalizer.finish(prepare: {}, persistSignedOutState: {
            durable = try JSONEncoder().encode(PersistedAuthState(session: nil, deletionAttempt: nil))
        }, commit: { commits += 1 })
        let completed = try JSONDecoder().decode(PersistedAuthState.self, from: durable)
        #expect(completed.session == nil)
        #expect(completed.deletionAttempt == nil)
        #expect(commits == 1)
    }

    @Test func concurrentDeletionCannotReplaceProofDuringTokenRefresh() async throws {
        let flight = AccountDeletionFlight()
        var refresh: CheckedContinuation<Void, Never>?
        var storedProof: String?
        let first = Task {
            try await flight.run {
                await withCheckedContinuation { refresh = $0 }
                storedProof = "first-proof"
            }
        }
        while refresh == nil { await Task.yield() }
        do {
            try await flight.run { storedProof = "second-proof" }
            Issue.record("Concurrent deletion should be rejected")
        } catch SupabaseError.httpError(let status, _) { #expect(status == 409) }
        #expect(storedProof == nil)
        refresh?.resume()
        try await first.value
        #expect(storedProof == "first-proof")
        // The same coordinator allows a later explicit retry after completion.
        try await flight.run { #expect(storedProof == "first-proof") }
    }

}
