import Foundation
import SwiftData
import Testing
@testable import Clearlist

@MainActor
@Suite(.appGroupExclusive) struct AccountLifecycleTests {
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
    /// The email a session reply's user carries (none when nil).
    var email: String?
    /// A REST path's reply status and body (IOS-T30), instead of 200 with no rows.
    var restReplies: [String: (status: Int, json: Any)] = [:]
    /// Every request, in order.
    private(set) var requests: [URLRequest] = []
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
        requests.append(request)
        guard url.path == "/auth/v1/token" else {
            bearers.append(request.value(forHTTPHeaderField: "Authorization") ?? "")
            let rest = restReplies[url.path] ?? (200, [[String: Any]]())
            return Self.reply(rest.status, rest.json)
        }
        let body = request.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: String] }
        refreshes.append(url.query == "grant_type=refresh_token" ? body?["refresh_token"] ?? "-" : "not a refresh")
        if holdsTokens { await withCheckedContinuation { held.append($0) } }
        switch tokenReplies.isEmpty ? .status(500) : tokenReplies.removeFirst() {
        case .session(let access, let refresh):
            return Self.reply(200, ["access_token": access, "refresh_token": refresh, "expires_in": 3600,
                                    "token_type": "bearer", "user": email.map { ["id": user, "email": $0] } ?? ["id": user]])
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
@Suite(.serialized, .appGroupExclusive) struct SessionRefreshTests {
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

// MARK: - IOS-T30: the profile's name (the same scripted transport)

/// A request's JSON body, compared as a dictionary.
@MainActor private func sameBody(_ request: URLRequest?, _ expected: [String: Any]) -> Bool {
    request?.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) as? NSDictionary }?.isEqual(to: expected) ?? false
}

/// "METHOD /path?query" of a request.
@MainActor private func line(_ request: URLRequest) -> String {
    "\(request.httpMethod ?? "GET") \(request.url?.path ?? "")" + (request.url?.query.map { "?\($0)" } ?? "")
}

@MainActor
@Suite(.serialized, .appGroupExclusive) struct ProfileNameTests {
    private let user = "00000000-0000-4000-8000-0000000000ab"
    private static let family = "\u{1F468}\u{200D}\u{1F469}\u{200D}\u{1F467}\u{200D}\u{1F466}"   // 7 scalars, 1 character

    private func signedIn(_ server: AuthServer) -> SupabaseManager {
        SupabaseManager(transport: { try await server.handle($0) },
                        session: SupabaseSession(accessToken: "token-0", refreshToken: "refresh-0",
                                                 expiresAt: Date().addingTimeInterval(3600), userId: user))
    }

    private func name(_ given: String?, _ family: String? = nil) -> PersonNameComponents {
        var parts = PersonNameComponents()
        parts.givenName = given
        parts.familyName = family
        return parts
    }

    /// Signing in with Apple exchanges Apple's token, then upserts the profile (merging into the row the sign-up
    /// trigger made) with the name Apple shared and the email: the given and family names joined by a space, spaces
    /// and tabs trimmed from the ends (inner ones kept), and cut to 200 Unicode scalars at a character boundary, so an
    /// emoji that would cross the limit goes whole. The display-name prompt is offered the whole trimmed name; nothing
    /// is cached as the display name yet.
    @Test func profileUpsertSendsBoundedName() async throws {
        try await keepingTheStoredSession {
            let server = AuthServer(user: user)
            server.email = "ann@example.com"
            server.tokenReplies = [.session(access: "token-1", refresh: "refresh-1")]
            let manager = signedIn(server)
            let tail = "Lee" + String(repeating: "e", count: 190) + Self.family + "Z"

            let session = try await manager.signInWithApple(identityToken: "apple-jwt", rawNonce: "nonce-1",
                                                            fullName: name(" \tAnn", tail))

            #expect(session.accessToken == "token-1" && manager.session?.accessToken == "token-1" && manager.accountScope == user)
            #expect(server.requests.map(line) == ["POST /auth/v1/token?grant_type=id_token", "POST /rest/v1/clearlist_profiles"])
            guard server.requests.count == 2 else { return }
            let token = server.requests[0], profile = server.requests[1]
            #expect(sameBody(token, ["provider": "apple", "id_token": "apple-jwt", "nonce": "nonce-1"]))
            #expect(token.value(forHTTPHeaderField: "Authorization") == nil)
            let bounded = "Ann Lee" + String(repeating: "e", count: 190)
            #expect(bounded.unicodeScalars.count == 197)
            #expect(sameBody(profile, ["id": user, "display_name": bounded, "email": "ann@example.com"]))
            #expect(profile.value(forHTTPHeaderField: "Prefer") == "resolution=merge-duplicates,return=minimal")
            #expect(profile.value(forHTTPHeaderField: "Authorization") == "Bearer token-1")
            #expect(manager.appleProvidedName == "Ann " + tail)
            #expect(manager.cachedDisplayName == nil)
            #expect(storedAuthState()?.session?.accessToken == "token-1")
        }
    }

    /// No name from Apple (a later sign-in), or one of only spaces: the profile upsert carries the id alone (and the
    /// email only when Apple gives one), so the name the profile has is kept. A failed upsert isn't retried and
    /// doesn't fail the sign-in.
    @Test func profileWithoutANameSendsNoneAndItsFailureIsNotFatal() async throws {
        try await keepingTheStoredSession {
            let server = AuthServer(user: user)
            server.tokenReplies = [.session(access: "token-1", refresh: "refresh-1"), .session(access: "token-2", refresh: "refresh-2"),
                                   .session(access: "token-3", refresh: "refresh-3")]
            let manager = signedIn(server)

            try await manager.signInWithApple(identityToken: "jwt-1", rawNonce: "n-1", fullName: nil)
            try await manager.signInWithApple(identityToken: "jwt-2", rawNonce: "n-2", fullName: name("   "))
            #expect(manager.appleProvidedName == nil)
            server.restReplies["/rest/v1/clearlist_profiles"] = (500, ["message": "unavailable"])
            let session = try await manager.signInWithApple(identityToken: "jwt-3", rawNonce: "n-3", fullName: name("Bo"))

            let profiles = server.requests.filter { $0.url?.path == "/rest/v1/clearlist_profiles" }
            #expect(profiles.count == 3)
            guard profiles.count == 3 else { return }
            #expect(sameBody(profiles[0], ["id": user]) && sameBody(profiles[1], ["id": user]))
            #expect(sameBody(profiles[2], ["id": user, "display_name": "Bo"]))
            #expect(session.accessToken == "token-3" && manager.session?.accessToken == "token-3" && manager.appleProvidedName == "Bo")
        }
    }

    /// Setting the name: trimmed of spaces and newlines, then sent alone to `set_display_name` (which renames the
    /// profile and every membership row) and cached, so it's read back without a request. A name that's blank or
    /// longer than 60 Unicode scalars (Postgres `length`, not characters) is refused in plain words before any
    /// request; the server's own `INVALID_NAME` reads the same, any other failure is passed on, and the cached name
    /// stays.
    @Test func displayNameIsTrimmedAndCheckedBeforeSending() async throws {
        let server = AuthServer(user: user)
        let manager = signedIn(server)

        try await manager.setDisplayName("  Ann Lee \n")
        #expect(server.requests.map(line) == ["POST /rest/v1/rpc/set_display_name"])
        #expect(sameBody(server.requests.first, ["p_name": "Ann Lee"]))
        #expect(server.requests.first?.value(forHTTPHeaderField: "Authorization") == "Bearer token-0")
        #expect(manager.cachedDisplayName == "Ann Lee")
        #expect(await manager.loadMyDisplayName() == "Ann Lee" && server.requests.count == 1)

        let accented = String(repeating: "e\u{301}", count: 30)                  // 30 characters, 60 scalars
        for refused in ["  \n\t ", accented + "e\u{301}"] {
            do {
                try await manager.setDisplayName(refused)
                Issue.record("\(refused.unicodeScalars.count) scalars were sent")
            } catch SupabaseError.invalidInput(let message) {
                #expect(message == "Your name must be 1 to 60 characters long.")
            }
        }
        #expect(server.requests.count == 1 && manager.cachedDisplayName == "Ann Lee")

        try await manager.setDisplayName(accented)
        let sent = server.requests.last?.httpBody.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: String] }?["p_name"]
        #expect(sent?.unicodeScalars.count == 60 && manager.cachedDisplayName?.unicodeScalars.count == 60)

        server.restReplies["/rest/v1/rpc/set_display_name"] = (400, ["code": "P0001", "message": "INVALID_NAME"])
        do {
            try await manager.setDisplayName("Zed")
            Issue.record("A refused name was kept")
        } catch SupabaseError.invalidInput(let message) {
            #expect(message == SupabaseManager.displayNameRule)
        }
        server.restReplies["/rest/v1/rpc/set_display_name"] = (503, ["message": "unavailable"])
        do {
            try await manager.setDisplayName("Zed")
            Issue.record("A failed save was kept")
        } catch SupabaseError.httpError(let status, _) {
            #expect(status == 503)
        }
        #expect(server.requests.count == 4 && manager.cachedDisplayName?.unicodeScalars.count == 60)
    }
}

// MARK: - IOS-T22: deleting the account, across a relaunch (the app's launch over a scripted server)

private func lower(_ id: UUID) -> String { id.uuidString.lowercased() }

/// The Apple proof a deletion sends. Single use: the server binds every retry to it and to the bearer it came with.
private enum Proof {
    static let code = "c1d2e3f4-single-use-authorization-code"
    static let identity = "eyJhbGciOiJSUzI1NiJ9.apple-identity-token.signature"
    static let nonce = "raw-nonce-5f2b8c1e9a7d4036"

    /// The attempt `deleteAccount` stores for `scope`, with the session's bearer.
    static func attempt(_ scope: String) -> AccountDeletionAttempt {
        AccountDeletionAttempt(scope: scope, bearer: "token-0", authorizationCode: code, identityToken: identity, nonce: nonce)
    }
}

/// What `body` did: "ok", or the error it threw, in short.
@MainActor private func outcome(_ body: @MainActor () async throws -> Void) async -> String {
    do {
        try await body()
        return "ok"
    } catch SupabaseError.notAuthenticated {
        return "not signed in"
    } catch SupabaseError.httpError(let status, let message) {
        return "http \(status): \(message)"
    } catch SupabaseError.accountLifecycle(let message) {
        return "refused: \(message)"
    } catch SupabaseError.decodingFailed(let message) {
        return "unconfirmed: \(message)"
    } catch is CancellationError {
        return "cancelled"
    } catch let error as URLError {
        return "offline \(error.code.rawValue)"
    } catch is DecodingError {
        return "undecodable"
    } catch {
        return "\(error)"
    }
}

/// A deletion request as the app sends it: POST to the Edge function with `bearer`, the anon key and the proof.
@MainActor private func isDeletion(_ request: URLRequest, bearer: String, code: String = Proof.code,
                                   identity: String = Proof.identity, nonce: String = Proof.nonce) -> Bool {
    request.httpMethod == "POST"
        && request.url?.absoluteString == SupabaseManager.Config.supabaseURL + "/functions/v1/delete-account"
        && request.value(forHTTPHeaderField: "Authorization") == "Bearer \(bearer)"
        && request.value(forHTTPHeaderField: "apikey") == SupabaseManager.Config.anonKey
        && sameBody(request, ["authorizationCode": code, "identityToken": identity, "nonce": nonce])
}

/// Whether a stored value holds no entries: absent, an empty list, or JSON whose containers are all empty.
private func holdsNothing(_ value: Any?) -> Bool {
    guard let value else { return true }
    if let data = value as? Data {
        return (try? JSONSerialization.jsonObject(with: data, options: .fragmentsAllowed)).map { holdsNothing($0) } ?? false
    }
    if let array = value as? [Any] { return array.isEmpty }
    if let object = value as? [String: Any] { return object.values.allSatisfy { holdsNothing($0) } }
    return false
}

/// What a deletion touches beyond its phone, put back after `body`: the App Group (`IntentSandbox`: a temp inbox and the
/// shared keys it holds; the Now and Next key here), the open bill and payment (it holds the open list), and the
/// Keychain's session item and the proof's item from before proofs moved into it.
@MainActor private func outsideThePhone(_ body: @MainActor (IntentSandbox) async throws -> Void) async throws {
    let sandbox = try IntentSandbox()
    let shared = try #require(UserDefaults(suiteName: AppGroup.identifier))
    let groupKeys = ["clearlist.tripNowNext"]
    let standardKeys = ["clearlist.openBillID", AlertRoute.openSettlementKey]
    let keychainItems = ["supabaseSession", "pendingAccountDeletionV1"]
    let savedGroup = groupKeys.map { shared.object(forKey: $0) }
    let savedStandard = standardKeys.map { UserDefaults.standard.object(forKey: $0) }
    let savedKeychain = keychainItems.map { KeychainService.get(account: $0) }
    defer {
        for (key, value) in zip(groupKeys, savedGroup) {
            if let value { shared.set(value, forKey: key) } else { shared.removeObject(forKey: key) }
        }
        for (key, value) in zip(standardKeys, savedStandard) {
            if let value { UserDefaults.standard.set(value, forKey: key) } else { UserDefaults.standard.removeObject(forKey: key) }
        }
        for (item, value) in zip(keychainItems, savedKeychain) { KeychainService.set(value, forAccount: item) }
        sandbox.restore()
    }
    try await body(sandbox)
}

/// One phone for an account deletion. Its app launches as the app does (`SupabaseManager(launchingWith:)`: the session
/// and any pending deletion read back from the Keychain), with a sync engine named to the manager (so a deletion clears
/// this engine's store) and bill and vote stores on temporary files; the store and the files outlive a relaunch.
/// Requests go to a `TreeServer` (offline while the engine starts, so nothing is pulled); `delete-account` gets the
/// test's replies in order (a status and body, or a connection lost first), held until `release()` when asked.
@MainActor private final class DeletionPhone {
    enum Reply { case status(Int, String), lost }

    struct App {
        let manager: SupabaseManager
        let engine: SharedListSyncEngine
        let bills: SharedBills
        let votes: SharedVotes
        let context: ModelContext
    }

    let user: String
    let server: TreeServer
    let container: ModelContainer
    let directory: URL
    var replies: [Reply] = []
    var holdsDeletions = false
    /// Every `delete-account` request, in order.
    private(set) var deletions: [URLRequest] = []
    private var held: [CheckedContinuation<Void, Never>] = []
    private(set) var app: App
    var manager: SupabaseManager { app.manager }
    var context: ModelContext { app.context }

    /// Signed in as `user` (the session stored as the app stores it, with an hour left: nothing is refreshed), with
    /// `files` (paths under the stores' directory) written first, and launched.
    init(user: String = UUID().uuidString.lowercased(), files: [String: String] = [:]) throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("deletion-\(UUID().uuidString)")
        for (path, text) in files {
            let url = directory.appendingPathComponent(path)
            try FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try Data(text.utf8).write(to: url)
        }
        let session = SupabaseSession(accessToken: "token-0", refreshToken: "refresh-0",
                                      expiresAt: Date().addingTimeInterval(3600), userId: user)
        KeychainService.set(try JSONEncoder().encode(PersistedAuthState(session: session, deletionAttempt: nil)).base64EncodedString(),
                            forAccount: "supabaseSession")
        let server = TreeServer(userID: user)
        let container = try ModelContainer(for: ClearList.self, ListItem.self, AppliedInboxOperation.self,
                                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
        self.user = user
        self.server = server
        self.container = container
        self.directory = directory
        app = Self.launch(server: server, container: container, directory: directory)
        server.intercept = { [weak self] request in try await self?.answer(request) }
    }

    private static func launch(server: TreeServer, container: ModelContainer, directory: URL) -> App {
        let manager = SupabaseManager(launchingWith: { try await server.handle($0) })
        let noRetry: (Double) async -> Bool = { _ in false }
        let bills = SharedBills(supabase: manager, cacheDirectory: directory.appendingPathComponent("bills"),
                                outboxURL: directory.appendingPathComponent("bill-outbox.json"), sleep: noRetry)
        let votes = SharedVotes(supabase: manager, cacheDirectory: directory.appendingPathComponent("votes"),
                                outboxURL: directory.appendingPathComponent("vote-outbox.json"), sleep: noRetry)
        let engine = SharedListSyncEngine(supabase: manager, realtime: RealtimeClient(), connectsRealtime: false,
                                          bills: bills, votes: votes)
        manager.syncEngineForTesting = engine
        return App(manager: manager, engine: engine, bills: bills, votes: votes, context: ModelContext(container))
    }

    /// Saves the store, and the engine starts as the app's does, with the server offline.
    func start() async throws {
        try context.save()
        server.offline = true
        app.engine.configure(context: context)
        await app.engine.settle()
        server.offline = false
    }

    /// The app launched again: a new manager reading the Keychain, and a new engine and stores on the same store and
    /// files, started with the server `online` (then every request is in its log) or not.
    func relaunch(online: Bool) async throws {
        app = Self.launch(server: server, container: container, directory: directory)
        server.clearLog()
        server.offline = !online
        app.engine.configure(context: context)
        await app.engine.settle()
        server.offline = false
    }

    private func answer(_ request: URLRequest) async throws -> (Data, URLResponse)? {
        guard request.url?.path == "/functions/v1/delete-account" else { return nil }
        deletions.append(request)
        if holdsDeletions { await withCheckedContinuation { held.append($0) } }
        switch replies.isEmpty ? .lost : replies.removeFirst() {
        case .status(let status, let body):
            return (Data(body.utf8), HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: nil)!)
        case .lost:
            throw URLError(.networkConnectionLost)
        }
    }

    func untilHolding() async { for _ in 0..<10_000 where held.isEmpty { await Task.yield() } }

    func release() {
        let waiting = held
        held = []
        for continuation in waiting { continuation.resume() }
    }

    // MARK: The store

    /// A shared copy of `scope`'s (this phone's account unless named) with `items`.
    @discardableResult
    func sharedCopy(_ name: String, id: UUID = UUID(), of scope: String? = nil, role: String = "owner",
                    items: [String] = []) -> ClearList {
        let list = ClearList(id: id, name: name)
        list.isSharedRemotely = true
        list.sharedAccountScope = scope ?? user
        list.backupAccountScope = scope ?? user
        list.shareRole = role
        list.shareOwnerId = role == "owner" ? scope ?? user : "00000000-0000-4000-8000-00000000005a"
        add(items, to: list)
        return list
    }

    /// A shared copy from before copies were kept per account (no account).
    @discardableResult
    func unscopedCopy(_ name: String, items: [String] = []) -> ClearList {
        let list = ClearList(name: name)
        list.isSharedRemotely = true
        list.sharedAccountScope = nil
        list.shareRole = "editor"
        add(items, to: list)
        return list
    }

    /// A personal list, backed up under `backup`.
    @discardableResult
    func personal(_ name: String, backup: String?, items: [String] = []) -> ClearList {
        let list = ClearList(name: name)
        list.backupAccountScope = backup
        add(items, to: list)
        return list
    }

    private func add(_ names: [String], to list: ClearList) {
        context.insert(list)
        for name in names {
            let item = ListItem(name: name)
            context.insert(item)
            item.list = list
        }
    }

    /// A companion operation `scope` applied (its receipt, so a redelivery isn't applied twice).
    func marker(_ scope: String) { context.insert(AppliedInboxOperation(operationID: UUID(), accountScope: scope)) }

    /// What the store holds, as saved.
    func listNames() throws -> [String] { try ModelContext(container).fetch(FetchDescriptor<ClearList>()).map(\.name).sorted() }
    func itemNames() throws -> [String] { try ModelContext(container).fetch(FetchDescriptor<ListItem>()).map(\.name).sorted() }
    func markerScopes() throws -> [String] {
        try ModelContext(container).fetch(FetchDescriptor<AppliedInboxOperation>()).map(\.accountScope).sorted()
    }

    /// What the engine and the backup keep for `scope` in the standard defaults: an offline item delete and edit, a
    /// list's pull cursor and full-pull window, and the backup's fingerprints.
    static func engineDefaults(scope: String, list: UUID, item: UUID) -> [String: Any] {
        ["clearlist.coopQueue.\(scope).deletes": Data(#"[{"itemID":"\#(item.uuidString)","listID":"\#(list.uuidString)"}]"#.utf8),
         "clearlist.coopQueue.\(scope).upserts": [UUID().uuidString],
         "clearlist.sharedSync.\(scope).\(list.uuidString)": Date(timeIntervalSince1970: 1_794_480_000),
         "clearlist.sharedSync.\(scope).\(list.uuidString).fullPullUntil": Date(timeIntervalSince1970: 1_794_483_600),
         "clearlist.backup.\(scope).fingerprints": [list.uuidString: "f1"]]
    }

    /// Removes the files and every standard-defaults key naming this account or `others`.
    func remove(also others: [String] = []) {
        try? FileManager.default.removeItem(at: directory)
        for scope in [user] + others { TreeDevice.removeDefaults(scope: scope) }
    }
}

@MainActor
@Suite(.serialized, .appGroupExclusive) struct AccountDeletionTests {
    /// The proof and the bearer it goes with are stored before the request goes (here the request is held, then its
    /// connection lost, as when the app is killed): the next launch reads them back, still pending. While it's pending
    /// nothing is sent (no pull, no refresh), requests and sign-out are refused, and another deletion can't replace the
    /// proof. Retry sends the same request; once the server confirms, the account's shared copy goes, the personal list
    /// stays, and the phone is signed out, also after the next launch.
    @Test func pendingDeletionSurvivesRelaunchAndResumes() async throws {
        try await outsideThePhone { _ in
            let phone = try DeletionPhone()
            defer { phone.remove() }
            let a = phone.user
            let teamID = phone.sharedCopy("Team shop", items: ["Milk"]).id
            let groceriesID = phone.personal("Groceries", backup: a, items: ["Eggs"]).id
            let someoneElses = UUID()
            let viewKeys = [teamID, groceriesID, someoneElses].map(ListDetailChoice.key)
            for key in viewKeys { UserDefaults.standard.set(Data("x".utf8), forKey: key) }
            defer { for key in viewKeys { UserDefaults.standard.removeObject(forKey: key) } }
            try await phone.start()
            #expect(phone.manager.isAuthenticated && phone.manager.accountScope == a && !phone.manager.hasPendingAccountDeletion)

            phone.holdsDeletions = true
            phone.replies = [.lost]
            let manager = phone.manager
            let first = Task {
                try await manager.deleteAccount(authorizationCode: Proof.code, identityToken: Proof.identity, nonce: Proof.nonce)
            }
            await phone.untilHolding()
            let proof = Proof.attempt(a)
            let stored = try #require(storedAuthState())
            #expect(stored.deletionAttempt == proof)
            #expect(stored.session?.userId == a && stored.session?.accessToken == "token-0" && stored.session?.refreshToken == "refresh-0")
            #expect(manager.hasPendingAccountDeletion && manager.pendingDeletionAttempt == proof)
            phone.release()
            #expect(await outcome { try await first.value } == "offline -1005")
            #expect(storedAuthState()?.deletionAttempt == proof && manager.pendingDeletionAttempt == proof)
            #expect(try phone.listNames() == ["Groceries", "Team shop"])

            // Launched again: still pending, with the same proof, and still signed in.
            try await phone.relaunch(online: true)
            let relaunched = phone.manager
            #expect(relaunched.isAuthenticated && relaunched.accountScope == a && relaunched.session?.accessToken == "token-0")
            #expect(relaunched.hasPendingAccountDeletion && relaunched.pendingDeletionAttempt == proof)
            #expect(phone.server.log.isEmpty, "A launch with a deletion pending sends nothing")
            #expect(await outcome { try await relaunched.refreshSession() } == "cancelled")
            #expect(await outcome { _ = try await relaunched.fetchMyShares() }
                    == "refused: Account deletion is in progress. Open Settings to retry deletion.")
            #expect(await outcome { try relaunched.signOut() }
                    == "refused: Account deletion is in progress. Retry deletion before signing out or changing accounts; your personal data remains available.")
            #expect(await outcome {
                try await relaunched.deleteAccount(authorizationCode: "another-code", identityToken: "another-jwt", nonce: "another-nonce-0123456789")
            } == "refused: Account deletion is already in progress. Use Retry Account Deletion to resume it.")
            #expect(phone.server.log.isEmpty && relaunched.isAuthenticated)
            #expect(storedAuthState()?.deletionAttempt == proof && relaunched.pendingDeletionAttempt == proof)

            // Retried: the same request (the first proof and its bearer); the server confirms.
            phone.holdsDeletions = false
            phone.replies = [.status(200, #"{"deleted":true}"#)]
            try await relaunched.retryAccountDeletion()
            #expect(phone.deletions.count == 2 && phone.deletions.allSatisfy { isDeletion($0, bearer: "token-0") })
            #expect(phone.server.log == ["POST /functions/v1/delete-account?"])
            #expect(!relaunched.isAuthenticated && relaunched.session == nil && relaunched.accountScope == "guest")
            #expect(!relaunched.hasPendingAccountDeletion && relaunched.pendingDeletionAttempt == nil)
            let after = try #require(storedAuthState())
            #expect(after.session == nil && after.deletionAttempt == nil)
            let lists = try ModelContext(phone.container).fetch(FetchDescriptor<ClearList>())
            #expect(lists.map(\.id) == [groceriesID] && !lists.contains { $0.id == teamID })
            #expect(try phone.itemNames() == ["Eggs"])
            // What was kept beside the account's lists went with it, the list that stays included.
            #expect(viewKeys.map { UserDefaults.standard.object(forKey: $0) != nil } == [false, false, true])

            // And after the next launch: signed out, nothing pending, nothing sent.
            try await phone.relaunch(online: true)
            #expect(!phone.manager.isAuthenticated && phone.manager.accountScope == "guest" && phone.manager.pendingDeletionAttempt == nil)
            #expect(phone.server.log.isEmpty)
        }
    }

    /// A deletion the server didn't finish (it failed, refused without asking for a fresh Apple authorization, or didn't
    /// confirm; or its reply was unreadable or lost) keeps the proof, the session and every local list, and Retry sends
    /// the same request again. A refusal that asks for a fresh authorization drops the proof (the session stays, stored
    /// without it): the account works again, there's nothing to retry, and a new deletion goes with the new proof.
    @Test func refusedOrFailedDeletionIsRetried() async throws {
        try await outsideThePhone { _ in
            let phone = try DeletionPhone()
            defer { phone.remove() }
            phone.sharedCopy("Team shop", items: ["Milk"])
            try await phone.start()
            let manager = phone.manager
            let proof = Proof.attempt(phone.user)
            let kept: [(reply: DeletionPhone.Reply, outcome: String)] = [
                (.status(500, #"{"error":"Account deletion could not finish. Keep this screen open and try again."}"#),
                 "http 500: Account deletion could not finish. Keep this screen open and try again."),
                (.status(502, #"{"error":"Your photos are still being removed. Please try again to finish deletion.","retryWithFreshAppleAuthorization":false}"#),
                 "http 502: Your photos are still being removed. Please try again to finish deletion."),
                (.status(401, #"{"error":"Sign in to delete your account."}"#), "http 401: Sign in to delete your account."),
                (.status(503, ""), "http 503: Deletion could not be completed. Retry to continue."),
                (.status(200, #"{"deleted":false}"#), "unconfirmed: Account deletion was not confirmed."),
                (.status(200, "<html>Bad gateway</html>"), "undecodable"),
                (.lost, "offline -1005"),
            ]
            for (index, attempt) in kept.enumerated() {
                phone.replies = [attempt.reply]
                let result: String
                if index == 0 {
                    result = await outcome {
                        try await manager.deleteAccount(authorizationCode: Proof.code, identityToken: Proof.identity, nonce: Proof.nonce)
                    }
                } else {
                    result = await outcome { try await manager.retryAccountDeletion() }
                }
                #expect(result == attempt.outcome)
                #expect(manager.pendingDeletionAttempt == proof && storedAuthState()?.deletionAttempt == proof, "\(attempt.outcome)")
                #expect(manager.isAuthenticated && manager.accountScope == phone.user, "\(attempt.outcome)")
                #expect(storedAuthState()?.session?.accessToken == "token-0", "\(attempt.outcome)")
                #expect(try phone.listNames() == ["Team shop"], "\(attempt.outcome)")
            }
            #expect(phone.deletions.count == kept.count && phone.deletions.allSatisfy { isDeletion($0, bearer: "token-0") })

            phone.replies = [.status(409, #"{"error":"Use the Apple account linked to this ClearList account.","retryWithFreshAppleAuthorization":true}"#)]
            #expect(await outcome { try await manager.retryAccountDeletion() } == "http 409: Use the Apple account linked to this ClearList account.")
            #expect(!manager.hasPendingAccountDeletion && manager.pendingDeletionAttempt == nil && manager.isAuthenticated)
            let reset = try #require(storedAuthState())
            #expect(reset.deletionAttempt == nil && reset.session?.accessToken == "token-0" && reset.session?.userId == phone.user)
            #expect(await outcome { try await manager.retryAccountDeletion() } == "not signed in", "Nothing to retry")
            #expect(phone.deletions.count == kept.count + 1)
            #expect(try phone.listNames() == ["Team shop"])

            phone.replies = [.status(200, #"{"deleted":true}"#)]
            try await manager.deleteAccount(authorizationCode: "fresh-code", identityToken: "fresh-identity-jwt", nonce: "fresh-nonce-0123456789")
            #expect(phone.deletions.count == kept.count + 2)
            #expect(phone.deletions.last.map {
                isDeletion($0, bearer: "token-0", code: "fresh-code", identity: "fresh-identity-jwt", nonce: "fresh-nonce-0123456789")
            } == true)
            #expect(!manager.isAuthenticated && manager.accountScope == "guest" && storedAuthState()?.deletionAttempt == nil)
            #expect(try phone.listNames().isEmpty)
        }
    }

    /// A confirmed deletion clears the deleted account's data and nobody else's. The store: its own shared copies and
    /// their items and its applied-operation receipts go; another account's copies (one of the same list), the personal
    /// lists (backed up or not) and an unscoped old copy stay, with their items and receipts. The defaults: its pull
    /// cursors and backup fingerprints go, and its queues hold nothing (the transition writes them back empty); the
    /// other account's are as they were. The App Group: no account active, the companions' snapshots gone, its pending
    /// changes gone and the other account's kept. Its bill and vote outboxes, caches and dismissed payments go, and so
    /// do the list, bill and payment it had asked to open.
    @Test func deletionClearsOnlyThatAccountsData() async throws {
        try await outsideThePhone { sandbox in
            let a = UUID().uuidString.lowercased(), b = UUID().uuidString.lowercased()
            let trip = UUID(), bill = UUID()
            let billOp = #"{"id":"\#(lower(UUID()))","kind":"notify","table":"bills","rowID":"\#(lower(bill))","listID":"\#(lower(trip))","billID":"\#(lower(bill))","body":{},"attempts":0}"#
            let vote = #"{"id":"\#(lower(UUID()))","listID":"\#(lower(trip))","itemID":"\#(lower(UUID()))","voted":true}"#
            let files = [
                "bill-outbox.json": #"{"v":1,"scope":"\#(a)","ops":[\#(billOp)]}"#,
                "bill-dismissed.json": #"{"v":1,"scope":"\#(a)","ids":["\#(lower(UUID()))"]}"#,
                "bills/\(lower(trip)).json": #"{"v":1,"scope":"\#(a)","fetchedAt":1794480000,"rows":{"bills":[]}}"#,
                "vote-outbox.json": #"{"v":1,"scope":"\#(a)","ops":[\#(vote)]}"#,
                "votes/\(lower(trip)).json": #"{"v":1,"scope":"\#(a)","fetchedAt":1794480000,"rows":[]}"#,
            ]
            let phone = try DeletionPhone(user: a, files: files)
            defer { phone.remove(also: [b]) }
            let shared = UUID()   // a list both accounts are on, each with its own copy
            phone.sharedCopy("Team shop", id: shared, items: ["Milk", "Bread"])
            phone.sharedCopy("Flat chores", role: "editor", items: ["Bins"])
            phone.sharedCopy("Team shop, Bob's copy", id: shared, of: b, items: ["Tea"])
            phone.sharedCopy("Bob's club", of: b, items: ["Dune"])
            phone.unscopedCopy("Old shop", items: ["Soap"])
            phone.personal("Groceries", backup: a, items: ["Eggs"])
            phone.personal("Notes", backup: AccountDataMigration.unassignedBackup, items: ["Pen"])
            phone.marker(a); phone.marker(a); phone.marker(b)

            let defaults = UserDefaults.standard
            let seededA = DeletionPhone.engineDefaults(scope: a, list: shared, item: UUID())
            let seededB = DeletionPhone.engineDefaults(scope: b, list: shared, item: UUID())
            for (key, value) in seededA { defaults.set(value, forKey: key) }
            for (key, value) in seededB { defaults.set(value, forKey: key) }

            let inbox = AppGroupInbox(directory: sandbox.directory)
            let toggle = ToggleQueueItem(listID: lower(shared), itemID: lower(UUID()), targetChecked: true, requestedAt: .now)
            func importing(_ name: String) -> ImportQueueItem {
                ImportQueueItem(listID: lower(shared), items: [ImportItem(name: name)], recipeSource: nil, addedAt: .now)
            }
            try inbox.activate(scope: b)
            try AppGroupService.enqueue(importing("Tea bags"), accountScope: b)
            try inbox.activate(scope: a)
            try AppGroupService.enqueue(importing("Oat milk"), accountScope: a)
            #expect(try AppGroupService.enqueueToggle(toggle, accountScope: a))
            #expect(AppGroupService.writeWidgetData([IntentSandbox.list("Team shop")], accountScope: a))
            #expect(AppGroupService.writeGroceryListID(lower(shared), accountScope: a))
            AppGroupService.syncLists([ListSummary(id: lower(shared), name: "Team shop", emoji: "🛒", accentColorHex: "#34C759",
                                                   accountScope: a)], accountScope: a)
            defaults.set(lower(shared), forKey: "clearlist.openListID")
            defaults.set(lower(bill), forKey: "clearlist.openBillID")
            defaults.set(lower(UUID()), forKey: AlertRoute.openSettlementKey)

            try await phone.start()
            #expect(phone.app.bills.outbox.count == 1 && phone.app.votes.outbox.count == 1 && phone.app.bills.dismissedDeclined.count == 1)
            phone.replies = [.status(200, #"{"deleted":true}"#)]
            try await phone.manager.deleteAccount(authorizationCode: Proof.code, identityToken: Proof.identity, nonce: Proof.nonce)
            #expect(phone.deletions.count == 1 && phone.deletions.allSatisfy { isDeletion($0, bearer: "token-0") })
            #expect(!phone.manager.isAuthenticated && phone.manager.accountScope == "guest")

            // The store.
            #expect(try phone.listNames() == ["Bob's club", "Groceries", "Notes", "Old shop", "Team shop, Bob's copy"])
            #expect(try phone.itemNames() == ["Dune", "Eggs", "Pen", "Soap", "Tea"])
            #expect(try phone.markerScopes() == [b])

            // The defaults.
            for key in seededA.keys where !key.hasPrefix("clearlist.coopQueue.") {
                #expect(defaults.object(forKey: key) == nil, "\(key)")
            }
            let leftover = defaults.dictionaryRepresentation().filter { $0.key.contains(a) }
            #expect(leftover.keys.allSatisfy { $0.hasPrefix("clearlist.coopQueue.\(a).") }, "\(leftover.keys.sorted())")
            #expect(leftover.values.allSatisfy { holdsNothing($0) }, "\(leftover)")
            for (key, value) in seededB {
                #expect((defaults.object(forKey: key) as? NSObject)?.isEqual(value) == true, "\(key)")
            }

            // The App Group.
            #expect(await outcome { _ = try AppGroupService.activeAccountScope() } == "\(AppGroupInboxError.unavailable)")
            let group = try #require(UserDefaults(suiteName: AppGroup.identifier))
            for key in ["clearlist.sharedLists", "clearlist.widgetData", "clearlist.groceryListID"] {
                #expect(group.object(forKey: key) == nil, "\(key)")
            }
            try inbox.activate(scope: b)
            #expect(try AppGroupService.readQueue(accountScope: b).flatMap { $0.payload.items.map(\.name) } == ["Tea bags"])
            try inbox.activate(scope: a)
            #expect(try AppGroupService.readQueue(accountScope: a).isEmpty && AppGroupService.readToggleQueue(accountScope: a).isEmpty)

            // The bill and vote stores, and what was asked to open.
            for path in files.keys.sorted() {
                #expect(!FileManager.default.fileExists(atPath: phone.directory.appendingPathComponent(path).path), "\(path)")
            }
            #expect(phone.app.bills.outbox.isEmpty && phone.app.votes.outbox.isEmpty && phone.app.bills.dismissedDeclined.isEmpty)
            for key in ["clearlist.openListID", "clearlist.openBillID", AlertRoute.openSettlementKey] {
                #expect(defaults.object(forKey: key) == nil, "\(key)")
            }
        }
    }

    /// A session stored before proofs moved into the same Keychain item (the bare session, the proof in an item of its
    /// own): the launch still reads the proof back for the account the session is for (its id in any case), and only
    /// for it.
    @Test func aLegacyStoredSessionKeepsOnlyItsOwnPendingDeletion() async throws {
        try await outsideThePhone { _ in
            let user = UUID().uuidString.lowercased()
            let legacy = SupabaseSession(accessToken: "token-0", refreshToken: "refresh-0",
                                         expiresAt: Date().addingTimeInterval(3600), userId: user.uppercased())
            @MainActor func launch(proofFor scope: String?) throws -> SupabaseManager {
                KeychainService.set(try JSONEncoder().encode(legacy).base64EncodedString(), forAccount: "supabaseSession")
                KeychainService.set(try scope.map { try JSONEncoder().encode(Proof.attempt($0)).base64EncodedString() },
                                    forAccount: "pendingAccountDeletionV1")
                return SupabaseManager(launchingWith: { _ in throw URLError(.notConnectedToInternet) })
            }
            let own = try launch(proofFor: user)
            #expect(own.isAuthenticated && own.accountScope == user && own.session?.accessToken == "token-0")
            #expect(own.hasPendingAccountDeletion && own.pendingDeletionAttempt == Proof.attempt(user))
            let other = try launch(proofFor: UUID().uuidString.lowercased())
            #expect(other.isAuthenticated && other.accountScope == user)
            #expect(!other.hasPendingAccountDeletion && other.pendingDeletionAttempt == nil)
            let none = try launch(proofFor: nil)
            #expect(none.isAuthenticated && none.accountScope == user && none.pendingDeletionAttempt == nil)
        }
    }
}

// MARK: - IOS-T24: the personal lists an account adopts, and recovering old unscoped copies

/// `recoverLegacyCopies` is one of the one-time migrations owner decision 9 (IOS-S20) may remove; it still runs on the
/// owner's devices, so it's pinned as it is.
@MainActor
@Suite(.serialized, .appGroupExclusive) struct AccountAdoptionTests {
    private let alice = "00000000-0000-4000-8000-0000000000a1"
    private let bob = "00000000-0000-4000-8000-0000000000b1"

    private func store() throws -> ModelContainer {
        try ModelContainer(for: ClearList.self, ListItem.self,
                           configurations: ModelConfiguration(isStoredInMemoryOnly: true, cloudKitDatabase: .none))
    }

    /// Each list's backup account, by name, as saved ("none" for nil).
    private func backups(_ container: ModelContainer) throws -> [String: String] {
        Dictionary(uniqueKeysWithValues: try ModelContext(container).fetch(FetchDescriptor<ClearList>())
            .map { ($0.name, $0.backupAccountScope ?? "none") })
    }

    /// Adopting (Settings, signed in) gives the account every personal list no account backs up (unassigned, or from
    /// before lists had one), and nothing else: another account's backup, the account's own, and shared copies (an
    /// account's or an unscoped old one, whatever their backup field says) stay as they are. It's saved. Signed out it's
    /// refused; another account adopting later finds nothing left.
    @Test func adoptAssignsOnlyUnassignedPersonal() async throws {
        let container = try store()
        let context = ModelContext(container)
        for (name, backup) in [("Old groceries", nil), ("Unassigned", AccountDataMigration.unassignedBackup),
                               ("Bob's backup", bob), ("Alice's", alice)] as [(String, String?)] {
            let list = ClearList(name: name)
            list.backupAccountScope = backup
            context.insert(list)
        }
        for (name, scope, backup) in [("Team shop", alice, nil), ("Club", bob, AccountDataMigration.unassignedBackup),
                                      ("Old shop", nil, nil)] as [(String, String?, String?)] {
            let list = ClearList(name: name)
            list.isSharedRemotely = true
            list.sharedAccountScope = scope
            list.backupAccountScope = backup
            context.insert(list)
        }
        try context.save()
        let before = try backups(container)

        #expect(await outcome { try AccountDataMigration.adoptUnassignedPersonalLists(in: context, scope: "guest") } == "not signed in")
        #expect(try backups(container) == before)

        try AccountDataMigration.adoptUnassignedPersonalLists(in: context, scope: alice)
        #expect(try backups(container) == ["Old groceries": alice, "Unassigned": alice, "Bob's backup": bob, "Alice's": alice,
                                          "Team shop": "none", "Club": "unassigned", "Old shop": "none"])
        let saved = try ModelContext(container).fetch(FetchDescriptor<ClearList>())
        #expect(saved.filter { $0.isEligibleForBackup(in: alice) }.map(\.name).sorted() == ["Alice's", "Old groceries", "Unassigned"])

        try AccountDataMigration.adoptUnassignedPersonalLists(in: context, scope: bob)
        let later = try ModelContext(container).fetch(FetchDescriptor<ClearList>())
        #expect(later.filter { $0.isEligibleForBackup(in: alice) }.count == 3)
        #expect(later.filter { $0.isEligibleForBackup(in: bob) }.map(\.name) == ["Bob's backup"])
    }

    /// Recovering (Settings, signed in) copies each old unscoped shared copy once, as a fresh personal list no account
    /// backs up yet: its items as this device last had them, with the old offline journal's edits and adds applied
    /// (`clearlist.coopQueue.itemJournal` and `.listMetadata`, which stay), and without the items that journal deleted.
    /// An account's copy, a personal list and one already recovered aren't copied; the originals keep their items and
    /// are marked recovered. Signed out, it's refused.
    @Test func recoveryCopiesItemsSkipsJournalDeletions() async throws {
        try #require(!SupabaseManager.shared.isAuthenticated, "the test host is signed out")
        let container = try store()
        let context = ModelContext(container)
        let suite = "AccountAdoptionTests-\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let server = AuthServer(user: alice)
        let manager = SupabaseManager(transport: { try await server.handle($0) },
                                      session: SupabaseSession(accessToken: "token-0", refreshToken: "refresh-0",
                                                               expiresAt: Date().addingTimeInterval(3600), userId: alice))

        func unscoped(_ name: String, emoji: String = "🛒", budget: Double? = nil, recovered: Bool = false,
                      scope: String? = nil) -> ClearList {
            let list = ClearList(name: name, emoji: emoji, listType: .grocery, accentColorHex: "#34C759")
            list.isSharedRemotely = true
            list.sharedAccountScope = scope
            list.shareRole = "editor"
            list.budget = budget
            list.legacyRecoveryCompleted = recovered
            context.insert(list)
            return list
        }
        func item(_ name: String, in list: ClearList, checkedBy: String? = nil) -> ListItem {
            let item = ListItem(name: name, isChecked: checkedBy != nil, checkedBy: checkedBy,
                                checkedAt: checkedBy.map { _ in Date(timeIntervalSince1970: 1_794_480_000) })
            context.insert(item)
            item.list = list
            return item
        }
        let team = unscoped("Team shop", budget: 40)
        let milk = item("Milk", in: team, checkedBy: "Sam")
        let eggs = item("Eggs", in: team)       // deleted offline
        let bread = item("Bread", in: team)     // edited offline
        let club = unscoped("Club", emoji: "📖")  // renamed offline
        let dune = item("Dune", in: club)
        let done = unscoped("Done before", recovered: true)
        _ = item("Kept", in: done)
        let owned = unscoped("Alice's shop", scope: alice)
        _ = item("Owned", in: owned)
        let groceries = ClearList(name: "Groceries")
        context.insert(groceries)
        _ = item("Personal", in: groceries)
        try context.save()

        // The old unscoped journals.
        var journal = OfflineItemJournal()
        var sourdough = SyncedItemFields(bread)
        sourdough.name = "Sourdough"
        sourdough.quantity = 2
        journal.record(itemID: bread.id, listID: team.id, fields: sourdough, baseline: SyncedItemFields(bread))
        journal.recordDeletion(itemID: eggs.id, listID: team.id)
        let butter = UUID(), jam = UUID(), gone = UUID()
        var butterFields = SyncedItemFields(ListItem(name: "Butter"))
        butterFields.quantity = 3
        journal.record(itemID: butter, listID: team.id, fields: butterFields, baseline: nil)
        journal.record(itemID: jam, listID: club.id, fields: SyncedItemFields(ListItem(name: "Jam")), baseline: nil)
        journal.record(itemID: gone, listID: team.id, fields: SyncedItemFields(ListItem(name: "Gone")), baseline: nil)
        var object = try #require(try JSONSerialization.jsonObject(with: JSONEncoder().encode(journal)) as? [String: Any])
        var deletions = try #require(object["deletions"] as? [String: Any])
        deletions[gone.uuidString] = team.id.uuidString   // an add the old journal also holds as deleted
        object["deletions"] = deletions
        let itemJournal = try JSONSerialization.data(withJSONObject: object)
        var metadata = ListMetadataJournal()
        var renamed = SyncedListMetadata(club)
        renamed.name = "Book club"
        renamed.emoji = "📚"
        metadata.record(renamed, listID: club.id)
        let listMetadata = try JSONEncoder().encode(metadata)
        defaults.set(itemJournal, forKey: "clearlist.coopQueue.itemJournal")
        defaults.set(listMetadata, forKey: "clearlist.coopQueue.listMetadata")
        let originals = Set([team, club, done, owned, groceries].map(\.id))
        let sourceItems = Set([milk, eggs, bread, dune].map(\.id) + [butter, jam, gone])

        #expect(await outcome { try AccountDataMigration.recoverLegacyCopies(in: context, defaults: defaults) } == "not signed in")
        #expect(try ModelContext(container).fetch(FetchDescriptor<ClearList>()).count == 5)

        try AccountDataMigration.recoverLegacyCopies(in: context, manager: manager, defaults: defaults)
        let lists = try ModelContext(container).fetch(FetchDescriptor<ClearList>())
        let copies = lists.filter { !originals.contains($0.id) }
        #expect(copies.map(\.name).sorted() == ["Book club", "Team shop (Recovered)"])
        #expect(copies.allSatisfy { !$0.isSharedRemotely && $0.sharedAccountScope == nil && $0.shareRole == nil })
        #expect(copies.allSatisfy { $0.backupAccountScope == AccountDataMigration.unassignedBackup && !$0.isEligibleForBackup(in: alice) })
        let teamCopy = try #require(copies.first { $0.name == "Team shop (Recovered)" })
        #expect(teamCopy.emoji == "🛒" && teamCopy.listType == .grocery && teamCopy.accentColorHex == "#34C759" && teamCopy.budget == 40)
        let teamItems = teamCopy.items.sorted { $0.name < $1.name }
        #expect(teamItems.map(\.name) == ["Butter", "Milk", "Sourdough"])
        #expect(teamItems.map(\.quantity) == [3, 1, 2])
        #expect(teamItems.map(\.isChecked) == [false, true, false] && teamItems[1].checkedBy == "Sam")
        #expect(teamItems.allSatisfy { !sourceItems.contains($0.id) })
        // The pending rename names the copy: today it takes the place of " (Recovered)" (notes).
        let clubCopy = try #require(copies.first { $0.name == "Book club" })
        #expect(clubCopy.emoji == "📚" && clubCopy.items.map(\.name).sorted() == ["Dune", "Jam"])

        let original = try #require(lists.first { $0.id == team.id })
        #expect(original.name == "Team shop" && original.isSharedRemotely && original.sharedAccountScope == nil)
        #expect(original.items.map(\.name).sorted() == ["Bread", "Eggs", "Milk"] && original.legacyRecoveryCompleted)
        #expect(lists.first { $0.id == club.id }.map { $0.name == "Club" && $0.legacyRecoveryCompleted } == true)
        #expect(lists.first { $0.id == owned.id }?.legacyRecoveryCompleted == false)
        #expect(defaults.data(forKey: "clearlist.coopQueue.itemJournal") == itemJournal)
        #expect(defaults.data(forKey: "clearlist.coopQueue.listMetadata") == listMetadata)

        try AccountDataMigration.recoverLegacyCopies(in: context, manager: manager, defaults: defaults)
        #expect(try ModelContext(container).fetch(FetchDescriptor<ClearList>()).count == 7, "Once")
    }
}
