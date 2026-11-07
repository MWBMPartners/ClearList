package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

/** Session refresh rules (API_CONTRACT §1.2) on virtual time, with ports of iOS RefreshRetryTests. */
@OptIn(ExperimentalCoroutinesApi::class)
class AuthClientTest {
    private class ScriptedTransport : HttpTransport {
        val requests = mutableListOf<Request>()
        val replies = ArrayDeque<suspend () -> HttpResponse>()

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            requests += request
            return replies.removeFirst()()
        }

        fun reply(body: String) = replies.add { HttpResponse(200, body) }
    }

    private class RecordingTransitions : AccountTransitions {
        val events = mutableListOf<String>()
        var refuse = false

        override fun prepare() {
            if (refuse) throw IllegalStateException("couldn't save")
            events += "prepare"
        }

        override fun commit(scope: String) {
            events += "commit:$scope"
        }
    }

    private val start = 1_800_000_000L

    private fun TestScope.now() = Instant.ofEpochSecond(start + testScheduler.currentTime / 1000)

    private fun auth(
        access: String,
        refresh: String,
        user: String = "USER-A",
        expiresIn: Long = 3600,
    ) = """{"access_token":"$access","refresh_token":"$refresh","expires_in":$expiresIn,"token_type":"bearer",""" +
        """"user":{"id":"$user","email":null}}"""

    private fun TestScope.client(
        transport: HttpTransport,
        expiresIn: Long = 30,
        transitions: AccountTransitions = AccountTransitions.NONE,
        store: SessionStore = InMemorySessionStore(SupabaseSession("old-access", "old-refresh", start + expiresIn, "user-a")),
    ) = AuthClient(SupabaseConfig("https://example.invalid", "anon"), transport, store, backgroundScope, transitions, { now() })

    @Test
    fun `a lost response is retried once immediately`() =
        runTest {
            var calls = 0
            val value =
                AuthClient.retryingOnceOnNetworkLoss {
                    calls += 1
                    if (calls == 1) throw IOException("connection lost")
                    42
                }
            assertEquals(42, value)
            assertEquals(2, calls)
        }

    @Test
    fun `refusals and cancellation are not retried`() =
        runTest {
            listOf(SupabaseError.Http(400, "Invalid Refresh Token"), CancellationException("cancelled")).forEach { error ->
                var calls = 0
                assertFailsWith<Exception> {
                    AuthClient.retryingOnceOnNetworkLoss<Int> {
                        calls += 1
                        throw error
                    }
                }
                assertEquals(1, calls)
            }
        }

    @Test
    fun `a second network failure keeps the session for later`() =
        runTest {
            val transport = ScriptedTransport()
            repeat(2) { transport.replies.add { throw IOException("timed out") } }
            val client = client(transport)
            assertFailsWith<IOException> { client.refreshSession() }
            assertEquals(2, transport.requests.size)
            assertTrue(client.isAuthenticated)
            assertEquals("user-a", client.accountScope)
        }

    @Test
    fun `concurrent callers share one refresh`() =
        runTest {
            val transport = ScriptedTransport()
            val gate = CompletableDeferred<Unit>()
            transport.replies.add {
                gate.await()
                HttpResponse(200, auth("new-access", "new-refresh", "user-a"))
            }
            val client = client(transport)
            val tokens = List(3) { async { client.validToken() } }
            runCurrent()
            gate.complete(Unit)
            assertEquals(List(3) { "new-access" }, tokens.awaitAll())
            assertEquals(1, transport.requests.size)
            assertEquals("new-access", client.validToken())
            assertEquals(1, transport.requests.size)
        }

    @Test
    fun `tokens are refreshed only within a minute of expiry`() =
        runTest {
            val transport = ScriptedTransport()
            val client = client(transport, expiresIn = 61)
            assertEquals("old-access", client.validToken())
            assertTrue(transport.requests.isEmpty())
            advanceTimeBy(2_000)
            transport.reply(auth("new-access", "new-refresh", "user-a"))
            assertEquals("new-access", client.validToken())
        }

    @Test
    fun `a revoked refresh token signs out`() =
        runTest {
            val transport = ScriptedTransport()
            transport.replies.add { HttpResponse(400, """{"error":"invalid_grant","error_description":"Invalid Refresh Token"}""") }
            val transitions = RecordingTransitions()
            val store = InMemorySessionStore(SupabaseSession("old-access", "old-refresh", start, "user-a"))
            val client = client(transport, transitions = transitions, store = store)
            val error = assertFailsWith<SupabaseError.Http> { client.validToken() }
            assertEquals(400, error.status)
            assertEquals("invalid_grant", error.serverMessage)
            assertFalse(client.isAuthenticated)
            assertEquals(ClearList.GUEST_SCOPE, client.accountScope)
            assertEquals(null, store.load())
            assertEquals(listOf("prepare", "commit:guest"), transitions.events)
        }

    @Test
    fun `a refusal for a token already replaced keeps the new session`() =
        runTest {
            val transport = ScriptedTransport()
            val gate = CompletableDeferred<Unit>()
            transport.replies.add {
                gate.await()
                HttpResponse(401, """{"msg":"Invalid Refresh Token: Already Used"}""")
            }
            val client = client(transport)
            val stale = async { runCatching { client.refreshSession() } }
            runCurrent()
            transport.reply(auth("signed-in", "signed-in-refresh", "user-a"))
            client.signInWithIdToken(IdTokenProvider.GOOGLE, "id-token", "nonce")
            gate.complete(Unit)
            assertTrue(stale.await().isFailure)
            assertTrue(client.isAuthenticated)
        }

    @Test
    fun `sessions are refreshed two minutes before they expire`() =
        runTest {
            val transport = ScriptedTransport()
            transport.reply(auth("second", "second-refresh", "user-a"))
            val client = client(transport, expiresIn = 3600)
            val refreshed = mutableListOf<String>()
            backgroundScope.launch { client.sessionRefreshed.collect { refreshed += it.accessToken } }
            advanceTimeBy(3_479_000)
            assertTrue(transport.requests.isEmpty())
            advanceTimeBy(2_000)
            assertEquals(1, transport.requests.size)
            assertEquals(listOf("second"), refreshed)
            // And the new session gets its own proactive refresh.
            transport.reply(auth("third", "third-refresh", "user-a"))
            advanceTimeBy(3_481_000)
            assertEquals(listOf("second", "third"), refreshed)
        }

    @Test
    fun `a nearly expired session waits at least thirty seconds before its proactive refresh`() =
        runTest {
            val transport = ScriptedTransport()
            client(transport, expiresIn = 10)
            advanceTimeBy(29_000)
            assertTrue(transport.requests.isEmpty())
            transport.reply(auth("new", "new-refresh", "user-a"))
            advanceTimeBy(2_000)
            assertEquals(1, transport.requests.size)
        }

    @Test
    fun `a rotated token is saved even when the caller that asked for it is cancelled`() =
        runTest {
            val transport = ScriptedTransport()
            val gate = CompletableDeferred<Unit>()
            transport.replies.add {
                gate.await()
                HttpResponse(200, auth("new-access", "new-refresh", "user-a"))
            }
            val store = InMemorySessionStore(SupabaseSession("old-access", "old-refresh", start, "user-a"))
            val client = client(transport, store = store)
            val caller = launch { client.refreshSession() }
            runCurrent()
            caller.cancel()
            gate.complete(Unit)
            runCurrent()
            assertEquals("new-refresh", store.load()?.refreshToken)
            assertEquals("new-access", client.validToken())
        }

    @Test
    fun `signing in as another account switches scope after saving`() =
        runTest {
            val transport = ScriptedTransport()
            transport.reply(auth("b-access", "b-refresh", "USER-B"))
            transport.replies.add { HttpResponse(201, "") }
            val transitions = RecordingTransitions()
            val client = client(transport, expiresIn = 3600, transitions = transitions)
            val oldLease = client.accountLease
            client.signInWithIdToken(IdTokenProvider.GOOGLE, "id-token", "nonce", "  Sam  ")
            assertEquals("user-b", client.accountScope)
            assertEquals(listOf("prepare", "commit:user-b"), transitions.events)
            assertEquals("Sam", client.providedName)
            assertFailsWith<CancellationException> { client.validate(oldLease) }
        }

    @Test
    fun `an account switch that can't save its queues keeps the old session`() =
        runTest {
            val transport = ScriptedTransport()
            transport.reply(auth("b-access", "b-refresh", "user-b"))
            val transitions = RecordingTransitions().apply { refuse = true }
            val store = InMemorySessionStore(SupabaseSession("a-access", "a-refresh", start + 3600, "user-a"))
            val client = client(transport, transitions = transitions, store = store)
            assertFailsWith<IllegalStateException> { client.signInWithIdToken(IdTokenProvider.GOOGLE, "id-token", "nonce") }
            assertEquals("user-a", client.accountScope)
            assertEquals("a-refresh", store.load()?.refreshToken)
        }

    @Test
    fun `signed out, there is no token to give`() =
        runTest {
            val client = client(ScriptedTransport(), store = InMemorySessionStore())
            assertFalse(client.isAuthenticated)
            assertFailsWith<SupabaseError.NotAuthenticated> { client.validToken() }
            assertEquals(null, client.refreshIfNeeded())
        }

    @Test
    fun `account changes are published once complete, and a refresh of the same account publishes nothing`() =
        runTest {
            val transport = ScriptedTransport()
            // A refresh of user A, then signing in as user B (its token, then the profile upsert).
            transport.reply(auth("a-new-access", "a-new-refresh", "user-a"))
            transport.reply(auth("b-access", "b-refresh", "USER-B"))
            transport.replies.add { HttpResponse(201, "") }
            val client = client(transport)
            val seen = mutableListOf<AccountState>()
            val watcher = launch { client.account.collect { seen += it } }
            runCurrent()
            assertEquals(listOf(AccountState(client.accountLease, true)), seen)

            client.refreshSession()
            runCurrent()
            assertEquals(1, seen.size)

            client.signInWithIdToken(IdTokenProvider.GOOGLE, "id-token", "nonce")
            runCurrent()
            assertEquals(AccountState(client.accountLease, true), seen.last())
            assertEquals("user-b", seen.last().lease.scope)

            client.signOut()
            runCurrent()
            assertEquals(AccountState(client.accountLease, false), seen.last())
            assertEquals(ClearList.GUEST_SCOPE, seen.last().lease.scope)
            assertEquals(3, seen.size)
            // Each change is a new generation, even back to an account seen before.
            assertEquals(3, seen.map { it.lease.generation }.toSet().size)
            watcher.cancel()
        }

    @Test
    fun `a revoked refresh is published as signed out`() =
        runTest {
            val transport = ScriptedTransport()
            transport.replies.add { HttpResponse(401, """{"error":"invalid_grant"}""") }
            val client = client(transport, store = InMemorySessionStore(SupabaseSession("old-access", "old-refresh", start, "user-a")))
            assertTrue(client.account.value.isAuthenticated)
            assertFailsWith<SupabaseError.Http> { client.validToken() }
            assertEquals(AccountState(client.accountLease, false), client.account.value)
        }
}
