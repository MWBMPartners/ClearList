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
        } catch SupabaseError.accountLifecycle { }
        #expect(storedProof == nil)
        refresh?.resume()
        try await first.value
        #expect(storedProof == "first-proof")
        // The same coordinator allows a later explicit retry after completion.
        try await flight.run { #expect(storedProof == "first-proof") }
    }

}

// MARK: - IOS-T19: refreshing the session (a manager with a scripted transport)

/// The token endpoint and REST as a refresh meets them: the token endpoint's replies in order (a session, a refusal
/// status, or a network error; held until `release()` when `holdsTokens`), and what each request carried.
@MainActor private final class AuthServer {
    enum TokenReply {
        case session(access: String, refresh: String)
        case status(Int)
        case offline(URLError.Code)
    }

    let user: String
    var tokenReplies: [TokenReply] = []
    var holdsTokens = false
    /// The refresh token each token request sent (`grant_type=refresh_token` only).
    private(set) var refreshes: [String] = []
    /// The Authorization header of each REST request.
    private(set) var bearers: [String] = []
    private var held: [CheckedContinuation<Void, Never>] = []
    var isHolding: Bool { !held.isEmpty }

    init(user: String) { self.user = user }

    func release() {
        let waiting = held
        held = []
        for continuation in waiting { continuation.resume() }
    }

    func handle(_ request: URLRequest) async throws -> (Data, URLResponse) {
        let url = request.url!
        guard url.path == "/auth/v1/token" else {
            bearers.append(request.value(forHTTPHeaderField: "Authorization") ?? "")
            return Self.reply(200, [[String: Any]]())
        }
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: String] }
        refreshes.append(url.query == "grant_type=refresh_token" ? body?["refresh_token"] ?? "-" : "not a refresh")
        if holdsTokens { await withCheckedContinuation { held.append($0) } }
        switch tokenReplies.isEmpty ? .status(500) : tokenReplies.removeFirst() {
        case .session(let access, let refresh):
            return Self.reply(200, ["access_token": access, "refresh_token": refresh, "expires_in": 3600,
                                    "token_type": "bearer", "user": ["id": user]])
        case .status(let status):
            return Self.reply(status, ["error": "invalid_grant", "error_description": "Invalid Refresh Token: Already Used"])
        case .offline(let code):
            throw URLError(code)
        }
    }

    private static func reply(_ status: Int, _ json: Any) -> (Data, URLResponse) {
        ((try? JSONSerialization.data(withJSONObject: json)) ?? Data(),
         HTTPURLResponse(url: URL(string: "https://example.invalid")!, statusCode: status, httpVersion: nil, headerFields: nil)!)
    }
}

@MainActor private final class Counter { var value = 0 }

/// The Keychain item a refresh or a sign-out writes (`supabaseSession`), put back as it was after the test.
@MainActor private func keepingTheStoredSession(_ body: @MainActor () async throws -> Void) async rethrows {
    let account = "supabaseSession"
    let stored = KeychainService.get(account: account)
    defer { KeychainService.set(stored, forAccount: account) }
    try await body()
}

/// The auth state the manager stored in the Keychain.
@MainActor private func storedAuthState() -> PersistedAuthState? {
    KeychainService.get(account: "supabaseSession").flatMap { Data(base64Encoded: $0) }
        .flatMap { try? JSONDecoder().decode(PersistedAuthState.self, from: $0) }
}

@MainActor
@Suite(.serialized) struct SessionRefreshTests {
    private let user = "00000000-0000-4000-8000-0000000000aa"

    /// A manager signed in as `user` whose access token lapses in `seconds` (inside the minute: refreshed on use).
    private func signedIn(_ server: AuthServer, expiresIn seconds: TimeInterval = 30) -> SupabaseManager {
        SupabaseManager(transport: { try await server.handle($0) },
                        session: SupabaseSession(accessToken: "token-0", refreshToken: "refresh-0",
                                                 expiresAt: Date().addingTimeInterval(seconds), userId: user))
    }

    /// A token in its last minute is refreshed before a request goes. Callers arriving meanwhile wait for the same
    /// refresh (one token request: Supabase rotates the refresh token, so a second would be refused), every request
    /// carries the new token, and the new session is stored in the Keychain and announced once. The account stays.
    @Test func concurrentCallersShareOneRefreshAndItIsStored() async throws {
        try await keepingTheStoredSession {
            let server = AuthServer(user: user)
            server.tokenReplies = [.session(access: "token-1", refresh: "refresh-1")]
            server.holdsTokens = true
            let manager = signedIn(server)
            let lease = manager.accountLease
            let announced = Counter()
            let observer = NotificationCenter.default.addObserver(forName: .supabaseSessionRefreshed, object: nil, queue: nil) { _ in
                MainActor.assumeIsolated { announced.value += 1 }
            }
            defer { NotificationCenter.default.removeObserver(observer) }

            let first = Task { try await manager.fetchMyShares() }
            for _ in 0..<10_000 where !server.isHolding { await Task.yield() }
            let second = Task { try await manager.fetchMyShares() }
            let third = Task { await manager.refreshIfNeeded() }
            for _ in 0..<500 { await Task.yield() }
            #expect(server.refreshes == ["refresh-0"] && server.bearers.isEmpty)
            server.release()
            _ = try await first.value
            _ = try await second.value
            let token = await third.value
            #expect(token == "token-1")
            #expect(server.refreshes == ["refresh-0"] && server.bearers == ["Bearer token-1", "Bearer token-1"])
            #expect(manager.session?.accessToken == "token-1" && manager.session?.refreshToken == "refresh-1")
            #expect(manager.accountLease == lease && announced.value == 1)
            let stored = try #require(storedAuthState())
            #expect(stored.session?.accessToken == "token-1" && stored.session?.refreshToken == "refresh-1")
            #expect(stored.session?.userId == user && stored.deletionAttempt == nil)

            _ = try await manager.fetchMyShares()
            #expect(server.refreshes.count == 1 && server.bearers.last == "Bearer token-1")
        }
    }

    /// A refresh that fails for the network (and its one immediate retry) or for the server keeps the session for
    /// the next try, and stores nothing. A refusal that lands after an account change (here a new generation of the
    /// same account) isn't this session's: it's dropped, and nothing is signed out.
    @Test func refreshFailureKeepsSessionUnlessRejected() async {
        await keepingTheStoredSession {
            let stored = KeychainService.get(account: "supabaseSession")
            let server = AuthServer(user: user)
            let manager = signedIn(server)
            server.tokenReplies = [.offline(.networkConnectionLost), .offline(.timedOut)]
            await #expect(throws: URLError.self) { try await manager.refreshSession() }
            #expect(server.refreshes == ["refresh-0", "refresh-0"])
            server.tokenReplies = [.status(503)]
            await #expect(throws: SupabaseError.self) { try await manager.refreshSession() }
            #expect(server.refreshes.count == 3)
            #expect(manager.isAuthenticated && manager.session?.accessToken == "token-0" && manager.accountScope == user)
            #expect(KeychainService.get(account: "supabaseSession") == stored)

            server.tokenReplies = [.status(400)]
            server.holdsTokens = true
            let late = Task { try await manager.refreshSession() }
            for _ in 0..<10_000 where !server.isHolding { await Task.yield() }
            manager.startNewAccountGenerationForTesting()
            server.release()
            await #expect(throws: CancellationError.self) { try await late.value }
            #expect(manager.isAuthenticated && manager.session?.refreshToken == "refresh-0")
            #expect(KeychainService.get(account: "supabaseSession") == stored)
        }
    }

    /// The server refuses the refresh token itself (revoked, or already rotated elsewhere): this account is signed
    /// out (no session, the signed-out state stored) instead of retrying forever, and the refusal is passed on.
    /// Signing out deactivates the companions' account, so it runs on a sandboxed App Group (`IntentSandbox`) with
    /// the keys it clears put back; it also resets the app's shared sync engine, idle in the signed-out test host.
    @Test func aRefusedRefreshTokenSignsOut() async throws {
        try #require(!SupabaseManager.shared.isAuthenticated, "the test host is signed out")
        let sandbox = try IntentSandbox()
        let shared = try #require(UserDefaults(suiteName: AppGroup.identifier))
        let groupKeys = ["clearlist.tripNowNext"]
        let standardKeys = ["clearlist.openBillID", AlertRoute.openSettlementKey]
        let savedGroup = groupKeys.map { shared.object(forKey: $0) }
        let savedStandard = standardKeys.map { UserDefaults.standard.object(forKey: $0) }
        defer {
            for (key, value) in zip(groupKeys, savedGroup) {
                if let value { shared.set(value, forKey: key) } else { shared.removeObject(forKey: key) }
            }
            for (key, value) in zip(standardKeys, savedStandard) {
                if let value { UserDefaults.standard.set(value, forKey: key) } else { UserDefaults.standard.removeObject(forKey: key) }
            }
            sandbox.restore()
        }
        try await keepingTheStoredSession {
            let server = AuthServer(user: user)
            let manager = signedIn(server)
            server.tokenReplies = [.status(400)]
            do {
                try await manager.refreshSession()
                Issue.record("A refused refresh token was accepted")
            } catch SupabaseError.httpError(let status, _) {
                #expect(status == 400)
            }
            #expect(!manager.isAuthenticated && manager.session == nil && manager.accountScope == "guest")
            let state = try #require(storedAuthState())
            #expect(state.session == nil && state.deletionAttempt == nil)
            #expect(server.refreshes == ["refresh-0"])
        }
    }
}
