package com.mwbm.clearlist.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * Ports of iOS AccountLifecycleTests' four deletion tests, plus the deletion
 * flow through [AuthClient] (API_CONTRACT §3.11 retry protocol).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountDeletionTest {
    private val config = SupabaseConfig("https://example.invalid", "public")

    private fun Request.bodyText(): String = Buffer().also { body!!.writeTo(it) }.readUtf8()

    @Test
    fun `deletion retry restores exact proof and bearer without current session`() =
        runTest {
            val attempt = AccountDeletionAttempt("a", "original-expired-jwt", "single-use-code", "apple-proof", "raw-nonce")
            val original = attempt.request(config)
            val restored =
                Json.decodeFromString(
                    AccountDeletionAttempt.serializer(),
                    Json.encodeToString(AccountDeletionAttempt.serializer(), attempt),
                )
            val gate = AccountRequestGate("a") { _, _ -> HttpResponse(200, "") }
            gate.transition("guest")
            gate.transition("b")
            val retry = restored.request(config)
            assertEquals("Bearer original-expired-jwt", retry.header("Authorization"))
            assertEquals(original.bodyText(), retry.bodyText())
            assertEquals("a", restored.scope)
            assertNotEquals(gate.lease.scope, restored.scope)
        }

    @Test
    fun `the request is the iPhone's for Apple and names Google for Google`() {
        val apple = AccountDeletionAttempt("a", "jwt", "code", "apple-token", "raw-nonce").request(config)
        assertEquals("https://example.invalid/functions/v1/delete-account", apple.url.toString())
        assertEquals("POST", apple.method)
        assertEquals("public", apple.header("apikey"))
        assertEquals("application/json", apple.header("Content-Type"))
        assertEquals("""{"authorizationCode":"code","identityToken":"apple-token","nonce":"raw-nonce"}""", apple.bodyText())

        val google = AccountDeletionAttempt("a", "jwt", "", "google-token", "raw-nonce", IdTokenProvider.GOOGLE).request(config)
        assertEquals("Bearer jwt", google.header("Authorization"))
        assertEquals("""{"identityToken":"google-token","nonce":"raw-nonce","provider":"google"}""", google.bodyText())
    }

    @Test
    fun `deletion cleanup failure retains durable proof and session`() =
        runTest {
            val session = SupabaseSession("original", "refresh", 0, "a")
            val proof = AccountDeletionAttempt("a", "original", "code", "apple", "nonce")
            var durable = SessionStore.encode(PersistedAuthState(session, proof))
            var committed = false
            assertFailsWith<IOException> {
                AccountDeletionFinalizer.finish(
                    prepare = { throw IOException("disk") },
                    persistSignedOutState = { durable = SessionStore.encode(PersistedAuthState.SIGNED_OUT) },
                    commit = { committed = true },
                )
            }
            val restored = SessionStore.decode(durable)
            assertEquals(proof, restored.deletionAttempt)
            assertEquals("original", restored.session?.accessToken)
            assertFalse(committed)
        }

    @Test
    fun `deletion secure storage failure can retry without losing proof`() =
        runTest {
            val session = SupabaseSession("original", "refresh", 0, "a")
            val proof = AccountDeletionAttempt("a", "original", "code", "apple", "nonce")
            var durable = SessionStore.encode(PersistedAuthState(session, proof))
            var commits = 0
            assertFailsWith<IOException> {
                AccountDeletionFinalizer.finish(prepare = {}, persistSignedOutState = { throw IOException("keychain") }, commit = {
                    commits +=
                        1
                })
            }
            assertEquals(proof, SessionStore.decode(durable).deletionAttempt)
            assertEquals(0, commits)
            AccountDeletionFinalizer.finish(
                prepare = {},
                persistSignedOutState = { durable = SessionStore.encode(PersistedAuthState.SIGNED_OUT) },
                commit = { commits += 1 },
            )
            val completed = SessionStore.decode(durable)
            assertNull(completed.session)
            assertNull(completed.deletionAttempt)
            assertEquals(1, commits)
        }

    @Test
    fun `concurrent deletion cannot replace proof during token refresh`() =
        runTest {
            val flight = AccountDeletionFlight()
            val refresh = CompletableDeferred<Unit>()
            var storedProof: String? = null
            val first =
                async {
                    flight.run {
                        refresh.await()
                        storedProof = "first-proof"
                    }
                }
            runCurrent()
            assertFailsWith<SupabaseError.AccountLifecycle> { flight.run { storedProof = "second-proof" } }
            assertNull(storedProof)
            refresh.complete(Unit)
            first.await()
            assertEquals("first-proof", storedProof)
            // The same coordinator allows a later explicit retry after completion.
            flight.run { assertEquals("first-proof", storedProof) }
            // A failed run frees it too.
            assertFailsWith<IOException> { flight.run { throw IOException("offline") } }
            flight.run { }
        }

    // Through AuthClient

    private class Server : HttpTransport {
        val requests = mutableListOf<Request>()
        val replies = ArrayDeque<suspend (Request) -> HttpResponse>()

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            requests += request
            return replies.removeFirst()(request)
        }

        fun reply(
            status: Int,
            body: String,
        ) = replies.add { HttpResponse(status, body) }
    }

    private class RecordingTransitions : AccountTransitions {
        val events = mutableListOf<String>()
        var failCleanup = false

        override fun prepare() {
            events += "prepare"
        }

        override fun commit(scope: String) {
            events += "commit:$scope"
        }

        override suspend fun removeDeletedAccountData(scope: String) {
            if (failCleanup) throw IOException("disk full")
            events += "remove:$scope"
        }

        override fun deletionStarted() {
            events += "suspend"
        }

        override fun deletionProofDiscarded() {
            events += "discarded"
        }
    }

    private val start = 1_800_000_000L

    private fun TestScope.now() = Instant.ofEpochSecond(start + testScheduler.currentTime / 1000)

    private fun TestScope.client(
        server: Server,
        store: SessionStore,
        transitions: AccountTransitions = AccountTransitions.NONE,
    ) = AuthClient(config, server, store, backgroundScope, transitions, { now() })

    private fun signedIn(expiresIn: Long = 3600) =
        InMemorySessionStore(SupabaseSession("access-1", "refresh-1", start + expiresIn, "USER-A"))

    @Test
    fun `the proof is stored before the first send and the account signs out once deleted`() =
        runTest {
            val server = Server()
            val store = signedIn()
            val transitions = RecordingTransitions()
            val client = client(server, store, transitions)
            server.replies.add {
                assertEquals("access-1", store.loadState().deletionAttempt?.bearer)
                HttpResponse(200, """{"deleted":true}""")
            }
            client.deleteAccount(IdTokenProvider.APPLE, "apple-token", "raw-nonce-0123456789", authorizationCode = "code")

            assertEquals("Bearer access-1", server.requests.single().header("Authorization"))
            assertEquals(listOf("suspend", "remove:user-a", "prepare", "commit:guest"), transitions.events)
            assertEquals(PersistedAuthState.SIGNED_OUT, store.loadState())
            assertFalse(client.isAuthenticated)
            assertNull(client.pendingDeletion)
            assertEquals(AuthClient.GUEST_SCOPE, client.accountScope)
        }

    @Test
    fun `a failed deletion blocks the account and retries the identical request after a restart`() =
        runTest {
            val server = Server()
            val store = signedIn(expiresIn = 90)
            val client = client(server, store)
            server.reply(502, """{"error":"Apple couldn't be reached.","retryWithFreshAppleAuthorization":false}""")
            val failure =
                assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.GOOGLE, "google-token", "raw-nonce-0123456789") }
            assertEquals(502, failure.status)
            assertEquals("Apple couldn't be reached.", failure.serverMessage)

            // Pending: nothing else may run for this account.
            assertTrue(client.hasPendingAccountDeletion)
            assertFailsWith<SupabaseError.AccountLifecycle> { client.validToken() }
            assertFailsWith<SupabaseError.AccountLifecycle> { client.signOut() }
            assertFailsWith<CancellationException> { client.refreshSession() }
            val second =
                assertFailsWith<SupabaseError.AccountLifecycle> {
                    client.deleteAccount(
                        IdTokenProvider.GOOGLE,
                        "other",
                        "raw-nonce-0123456789",
                    )
                }
            assertEquals("Account deletion is already in progress. Use Retry Account Deletion to resume it.", second.message)

            // Long after the token expired, a relaunched app resends exactly the same request without refreshing.
            advanceTimeBy(3_600_000)
            runCurrent()
            assertEquals(1, server.requests.size)
            val relaunched = client(server, store)
            assertTrue(relaunched.hasPendingAccountDeletion)
            server.reply(200, """{"deleted":true}""")
            relaunched.retryAccountDeletion()
            assertEquals(2, server.requests.size)
            assertEquals(server.requests[0].bodyText(), server.requests[1].bodyText())
            assertEquals("Bearer access-1", server.requests[1].header("Authorization"))
            assertEquals(PersistedAuthState.SIGNED_OUT, store.loadState())
        }

    @Test
    fun `a refused proof is discarded so the account works again`() =
        runTest {
            val server = Server()
            val store = signedIn()
            val client = client(server, store)
            server.reply(
                409,
                """{"error":"Use the Google account linked to this ClearList account.","retryWithFreshAppleAuthorization":true}""",
            )
            assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.GOOGLE, "google-token", "raw-nonce-0123456789") }
            assertNull(client.pendingDeletion)
            assertNull(store.loadState().deletionAttempt)
            assertEquals("access-1", client.validToken())
            assertFailsWith<SupabaseError.NotAuthenticated> { client.retryAccountDeletion() }
            client.signOut()
            assertFalse(client.isAuthenticated)
        }

    @Test
    fun `unclear replies keep the proof for a retry`() =
        runTest {
            val server = Server()
            val client = client(server, signedIn())
            server.reply(500, "<html>gateway</html>")
            val failure =
                assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.APPLE, "t", "raw-nonce-0123456789", "code") }
            assertEquals("Deletion could not be completed. Retry to continue.", failure.serverMessage)
            assertTrue(client.hasPendingAccountDeletion)
            // No `error` field: not a refusal either.
            server.reply(401, """{"retryWithFreshAppleAuthorization":true}""")
            assertFailsWith<SupabaseError.Http> { client.retryAccountDeletion() }
            assertTrue(client.hasPendingAccountDeletion)
            for (body in listOf("""{"deleted":false}""", "not json", "{}")) {
                server.reply(200, body)
                val unconfirmed = assertFailsWith<SupabaseError.DecodingFailed> { client.retryAccountDeletion() }
                assertTrue(unconfirmed.message!!.endsWith("Account deletion was not confirmed."), body)
                assertTrue(client.hasPendingAccountDeletion, body)
            }
            server.replies.add { throw IOException("offline") }
            assertFailsWith<IOException> { client.retryAccountDeletion() }
            assertTrue(client.hasPendingAccountDeletion)
        }

    @Test
    fun `a local cleanup failure keeps the proof and the session for a retry`() =
        runTest {
            val server = Server()
            val store = signedIn()
            val transitions = RecordingTransitions().apply { failCleanup = true }
            val client = client(server, store, transitions)
            server.reply(200, """{"deleted":true}""")
            assertFailsWith<IOException> { client.deleteAccount(IdTokenProvider.APPLE, "t", "raw-nonce-0123456789", "code") }
            assertTrue(client.isAuthenticated)
            assertTrue(client.hasPendingAccountDeletion)
            assertEquals("access-1", store.loadState().session?.accessToken)

            // The server finished already; it answers the same proof with `deleted` again.
            transitions.failCleanup = false
            server.reply(200, """{"deleted":true}""")
            client.retryAccountDeletion()
            assertFalse(client.isAuthenticated)

            // The signed-out write itself failing keeps everything too.
            val failing = signedIn()
            val other = client(server, failing)
            server.replies.add {
                failing.failWrites = true
                HttpResponse(200, """{"deleted":true}""")
            }
            val storage =
                assertFailsWith<SupabaseError.Http> { other.deleteAccount(IdTokenProvider.APPLE, "t", "raw-nonce-0123456789", "code") }
            assertEquals(500, storage.status)
            assertTrue(other.isAuthenticated)
            assertTrue(other.hasPendingAccountDeletion)
            assertTrue(failing.loadState().deletionAttempt != null)
        }

    @Test
    fun `a proof stored for another account is never sent`() =
        runTest {
            val server = Server()
            val stray = AccountDeletionAttempt("user-a", "jwt-a", "code", "t", "raw-nonce-0123456789")
            val store = InMemorySessionStore(SupabaseSession("access-b", "refresh-b", start + 3600, "USER-B"), stray)
            val client = client(server, store)
            assertFalse(client.hasPendingAccountDeletion)
            assertFailsWith<SupabaseError.NotAuthenticated> { client.retryAccountDeletion() }
            assertTrue(server.requests.isEmpty())
            assertEquals("access-b", client.validToken())
        }

    @Test
    fun `signing in to the same account again keeps the pending proof`() =
        runTest {
            val server = Server()
            val store = signedIn()
            val client = client(server, store)
            server.reply(502, """{"error":"Try again.","retryWithFreshAppleAuthorization":false}""")
            assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.APPLE, "t", "raw-nonce-0123456789", "code") }
            server.reply(200, """{"access_token":"a2","refresh_token":"ra2","expires_in":3600,"user":{"id":"USER-A","email":null}}""")
            client.signInWithIdToken(IdTokenProvider.APPLE, "id", "nonce")
            assertEquals("a2", store.loadState().session?.accessToken)
            assertEquals("access-1", store.loadState().deletionAttempt?.bearer)
            assertTrue(client.hasPendingAccountDeletion)
        }

    @Test
    fun `starting a deletion stops a refresh in flight, and a refused proof restarts refreshing`() =
        runTest {
            val server = Server()
            val store = signedIn()
            val client = client(server, store)
            val refreshReply = CompletableDeferred<HttpResponse>()
            server.replies.add { refreshReply.await() }
            val refreshing = async { runCatching { client.refreshSession() } }
            runCurrent()
            server.reply(409, """{"error":"Sign in with Google again to delete your account.","retryWithFreshAppleAuthorization":true}""")
            assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.GOOGLE, "t", "raw-nonce-0123456789") }
            refreshReply.complete(
                HttpResponse(200, """{"access_token":"late","refresh_token":"r","expires_in":3600,"user":{"id":"USER-A"}}"""),
            )
            assertTrue(refreshing.await().exceptionOrNull() is CancellationException)
            assertEquals("access-1", store.loadState().session?.accessToken)

            // The proof was refused, so the session is in use again and refreshes before it expires.
            assertEquals(2, server.requests.size)
            server.reply(200, """{"access_token":"next","refresh_token":"r2","expires_in":3600,"user":{"id":"USER-A"}}""")
            advanceTimeBy(3_600_000)
            runCurrent()
            assertEquals(3, server.requests.size)
            assertEquals("next", store.loadState().session?.accessToken)
        }

    @Test
    fun `nothing is sent when the proof can't be stored`() =
        runTest {
            val server = Server()
            val store = signedIn().apply { failWrites = true }
            val client = client(server, store)
            val failure =
                assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.APPLE, "t", "raw-nonce-0123456789", "code") }
            assertEquals(
                "Supabase error 500: Secure account storage could not be updated. Your previous session and deletion retry have been retained; try again.",
                failure.message,
            )
            assertTrue(server.requests.isEmpty())
            assertFalse(client.hasPendingAccountDeletion)
            assertEquals("access-1", client.validToken())
        }

    @Test
    fun `another account can't sign in while a deletion is pending`() =
        runTest {
            val server = Server()
            val store = signedIn()
            val client = client(server, store)
            server.reply(502, """{"error":"Try again.","retryWithFreshAppleAuthorization":false}""")
            assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.APPLE, "t", "raw-nonce-0123456789", "code") }
            server.reply(
                200,
                """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"USER-B","email":null}}""",
            )
            val refused =
                assertFailsWith<SupabaseError.AccountLifecycle> { client.signInWithIdToken(IdTokenProvider.GOOGLE, "id", "nonce") }
            assertEquals(
                "Account deletion is in progress. Retry deletion before signing out or changing accounts; your personal data remains available.",
                refused.message,
            )
            assertEquals("user-a", client.accountScope)
            assertEquals("access-1", store.loadState().session?.accessToken)
            assertTrue(store.loadState().deletionAttempt != null)
        }

    // M12e: what Settings and the sheet follow, and the engine starting again once a refused proof has gone.

    @Test
    fun `the pending deletion is published as a proof is stored, refused and confirmed`() =
        runTest {
            val server = Server()
            val client = client(server, signedIn())
            val seen = mutableListOf<Boolean>()
            backgroundScope.launch { client.pendingAccountDeletion.toList(seen) }
            runCurrent()
            assertEquals(listOf(false), seen)
            server.replies.add {
                assertTrue(client.pendingAccountDeletion.value, "pending before the first send")
                HttpResponse(
                    409,
                    """{"error":"Sign in with Google again to delete your account.","retryWithFreshAppleAuthorization":true}""",
                )
            }
            assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.GOOGLE, "google-token", "raw-nonce-0123456789") }
            assertFalse(client.pendingAccountDeletion.value)
            server.reply(502, """{"error":"Try again.","retryWithFreshAppleAuthorization":false}""")
            assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.GOOGLE, "google-token-2", "raw-nonce-9876543210") }
            runCurrent()
            assertEquals(true, seen.last())
            server.reply(200, """{"deleted":true}""")
            client.retryAccountDeletion()
            runCurrent()
            assertEquals(false, seen.last())
            assertFalse(client.pendingAccountDeletion.value)
        }

    @Test
    fun `a relaunch with a stored proof starts out pending`() =
        runTest {
            val store = signedIn()
            val proof = AccountDeletionAttempt("user-a", "access-1", "", "t", "raw-nonce-0123456789", IdTokenProvider.GOOGLE)
            store.saveState(store.loadState().copy(deletionAttempt = proof))
            assertTrue(client(Server(), store).pendingAccountDeletion.value)
            // Another account's stray proof isn't this one's.
            store.saveState(store.loadState().copy(deletionAttempt = proof.copy(scope = "user-b")))
            assertFalse(client(Server(), store).pendingAccountDeletion.value)
        }

    @Test
    fun `only a discarded proof tells the app to start again`() =
        runTest {
            val server = Server()
            val transitions = RecordingTransitions()
            val client = client(server, signedIn(), transitions)
            server.reply(
                409,
                """{"error":"Use the Google account linked to this ClearList account.","retryWithFreshAppleAuthorization":true}""",
            )
            assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.GOOGLE, "google-token", "raw-nonce-0123456789") }
            assertEquals(listOf("suspend", "discarded"), transitions.events)

            transitions.events.clear()
            server.reply(502, """{"error":"Try again.","retryWithFreshAppleAuthorization":false}""")
            assertFailsWith<SupabaseError.Http> { client.deleteAccount(IdTokenProvider.GOOGLE, "google-token", "raw-nonce-0123456789") }
            server.reply(200, """{"deleted":true}""")
            client.retryAccountDeletion()
            assertEquals(listOf("suspend", "remove:user-a", "prepare", "commit:guest"), transitions.events)
        }

    @Test
    fun `the account's providers come from its access token`() =
        runTest {
            // `{"app_metadata":{"provider":"google","providers":["google"]}}`.
            val google = "eyJhbGciOiJIUzI1NiJ9.eyJhcHBfbWV0YWRhdGEiOnsicHJvdmlkZXIiOiJnb29nbGUiLCJwcm92aWRlcnMiOlsiZ29vZ2xlIl19fQ.sig"
            val store = InMemorySessionStore(SupabaseSession(google, "refresh-1", start + 3600, "USER-A"))
            assertEquals(setOf("google"), client(Server(), store).accountProviders)
            assertEquals(emptySet(), client(Server(), signedIn()).accountProviders)
            assertEquals(emptySet(), client(Server(), InMemorySessionStore()).accountProviders)
        }
}
