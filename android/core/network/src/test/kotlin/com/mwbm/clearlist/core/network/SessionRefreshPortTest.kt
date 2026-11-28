package com.mwbm.clearlist.core.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration

/** Ports of iOS `SessionRefreshTests` (AccountLifecycleTests.swift): a token in its last minute, a failed refresh, a late refusal. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionRefreshPortTest {
    private class Scripted : HttpTransport {
        val requests = mutableListOf<Request>()
        val replies = ArrayDeque<suspend () -> HttpResponse>()

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            requests += request
            return replies.removeFirst()()
        }
    }

    private val start = 1_800_000_000L
    private val user = "00000000-0000-4000-8000-0000000000aa"

    private fun TestScope.now() = Instant.ofEpochSecond(start + testScheduler.currentTime / 1000)

    private fun session(
        access: String,
        refresh: String,
    ) = """{"access_token":"$access","refresh_token":"$refresh","expires_in":3600,"token_type":"bearer","user":{"id":"$user"}}"""

    /** A client signed in as [user] whose access token lapses in 30 s (inside the minute: refreshed on use). */
    private fun TestScope.signedIn(
        transport: HttpTransport,
        store: InMemorySessionStore = InMemorySessionStore(SupabaseSession("token-0", "refresh-0", start + 30, user)),
    ) = AuthClient(SupabaseConfig("https://example.invalid", "anon"), transport, store, backgroundScope, clock = { now() })

    /**
     * Callers arriving while a refresh is out wait for the same one (one token request: Supabase rotates the refresh
     * token, so a second would be refused), all of them get the new token, the new session is stored and announced
     * once, and the account stays.
     */
    @Test
    fun concurrentCallersShareOneRefreshAndItIsStored() =
        runTest {
            val transport = Scripted()
            val gate = CompletableDeferred<Unit>()
            transport.replies.add {
                gate.await()
                HttpResponse(200, session("token-1", "refresh-1"))
            }
            val store = InMemorySessionStore(SupabaseSession("token-0", "refresh-0", start + 30, user))
            val client = signedIn(transport, store)
            val lease = client.accountLease
            val announced = mutableListOf<SupabaseSession>()
            backgroundScope.launch { client.sessionRefreshed.collect { announced += it } }
            runCurrent()

            val first = async { client.validToken() }
            runCurrent()
            val second = async { client.validToken() }
            val third = async { client.refreshIfNeeded() }
            runCurrent()
            assertEquals(1, transport.requests.size)
            assertTrue(announced.isEmpty())
            gate.complete(Unit)
            assertEquals(listOf("token-1", "token-1", "token-1"), awaitAll(first, second, third))
            runCurrent()

            val refreshBody = transport.requests.single().let { request -> okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8() }
            assertEquals("""{"refresh_token":"refresh-0"}""", refreshBody)
            assertEquals("token-1", client.currentAccessToken)
            assertEquals(lease, client.accountLease)
            assertEquals(listOf("token-1"), announced.map { it.accessToken })
            val stored = store.load()!!
            assertEquals("token-1", stored.accessToken)
            assertEquals("refresh-1", stored.refreshToken)
            assertEquals(user, stored.userId)
            assertEquals(null, client.pendingDeletion)

            // Fresh now: no second request.
            assertEquals("token-1", client.validToken())
            assertEquals(1, transport.requests.size)
        }

    /**
     * A refresh that fails for the network (and its one immediate retry) or for the server keeps the session for the next
     * try, and stores nothing. A refusal that lands after an account change (here a new generation of the same account)
     * isn't this session's: it's dropped, and nothing is signed out.
     */
    @Test
    fun refreshFailureKeepsSessionUnlessRejected() =
        runTest {
            val transport = Scripted()
            val store = InMemorySessionStore(SupabaseSession("token-0", "refresh-0", start + 30, user))
            val client = signedIn(transport, store)
            val stored = store.load()

            repeat(2) { transport.replies.add { throw IOException("connection lost") } }
            assertFailsWith<IOException> { client.refreshSession() }
            assertEquals(2, transport.requests.size)

            transport.replies.add { HttpResponse(503, """{"message":"unavailable"}""") }
            assertFailsWith<SupabaseError.Http> { client.refreshSession() }
            assertEquals(3, transport.requests.size)
            assertTrue(client.isAuthenticated)
            assertEquals("token-0", client.currentAccessToken)
            assertEquals(user, client.accountScope)
            assertEquals(stored, store.load())

            val gate = CompletableDeferred<Unit>()
            transport.replies.add {
                gate.await()
                HttpResponse(400, """{"error":"invalid_grant","error_description":"Invalid Refresh Token: Already Used"}""")
            }
            val late = async { runCatching { client.refreshSession() } }
            runCurrent()
            client.startNewAccountGenerationForTesting()
            gate.complete(Unit)
            assertTrue(late.await().exceptionOrNull() is CancellationException)
            assertTrue(client.isAuthenticated)
            assertEquals("token-0", client.currentAccessToken)
            assertEquals(stored, store.load())
        }
}
