package com.mwbm.clearlist.core.network

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * Port of iOS `AccountDeletionTests.refusedOrFailedDeletionIsRetried` (AccountLifecycleTests.swift, TB3 IOS-T22) through [AuthClient]
 * (API_CONTRACT §3.11's retry protocol), with Google's ID token in place of Apple's authorisation code (Android signs in with Google
 * only, PLAN §6.3). The iOS case also checks the phone's lists stay; here the account's local data is [AccountTransitions]'
 * `removeDeletedAccountData`, which must not run until the server confirms. One wording differs: a 200 whose body can't be read is
 * "Account deletion was not confirmed." on Android, a decoding error on iOS; both keep the proof for a retry.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountDeletionPortTest {
    private val config = SupabaseConfig("https://example.invalid", "public")
    private val start = 1_800_000_000L

    private class Server : HttpTransport {
        val deletions = mutableListOf<Request>()
        val replies = ArrayDeque<() -> HttpResponse>()

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            deletions += request
            return replies.removeFirst()()
        }

        fun reply(
            status: Int,
            body: String,
        ) = replies.add { HttpResponse(status, body) }
    }

    /** What the account change did to the device's data. */
    private class Transitions : AccountTransitions {
        val removed = mutableListOf<String>()

        override fun prepare() = Unit

        override fun commit(scope: String) = Unit

        override suspend fun removeDeletedAccountData(scope: String) {
            removed += scope
        }
    }

    private fun Request.bodyText(): String = Buffer().also { body!!.writeTo(it) }.readUtf8()

    private fun Request.isDeletion(
        bearer: String,
        identity: String = "google-token",
        nonce: String = "raw-nonce-0123456789",
    ): Boolean {
        val body = Json.parseToJsonElement(bodyText()).jsonObject
        return url.encodedPath == "/functions/v1/delete-account" &&
            header("Authorization") == "Bearer $bearer" &&
            body["identityToken"]?.jsonPrimitive?.content == identity &&
            body["nonce"]?.jsonPrimitive?.content == nonce &&
            body["provider"]?.jsonPrimitive?.content == "google"
    }

    /** What a call ended with, as the iOS test words its outcomes. */
    private suspend fun outcome(call: suspend () -> Unit): String =
        try {
            call()
            "ok"
        } catch (e: SupabaseError.Http) {
            "http ${e.status}: ${e.serverMessage}"
        } catch (e: SupabaseError.DecodingFailed) {
            if (e.message.orEmpty().endsWith("Account deletion was not confirmed.")) "unconfirmed" else "undecodable"
        } catch (_: SupabaseError.NotAuthenticated) {
            "not signed in"
        } catch (_: IOException) {
            "offline"
        }

    private fun TestScope.client(
        server: Server,
        store: SessionStore,
        transitions: Transitions,
    ) = AuthClient(config, server, store, backgroundScope, transitions) { java.time.Instant.ofEpochSecond(start) }

    /**
     * A deletion the server didn't finish (it failed, refused without asking for a fresh sign-in proof, or didn't confirm; or its reply
     * was unreadable or lost) keeps the proof, the session and the account's data, and Retry sends the same request again. A refusal
     * that asks for a fresh proof drops it (the session stays, stored without it): the account works again, there's nothing to retry,
     * and a new deletion goes with the new proof.
     */
    @Test
    fun refusedOrFailedDeletionIsRetried() =
        runTest {
            val server = Server()
            val store = InMemorySessionStore(SupabaseSession("access-1", "refresh-1", start + 3600, "USER-A"))
            val transitions = Transitions()
            val client = client(server, store, transitions)
            val proof = AccountDeletionAttempt("user-a", "access-1", "google-token", "raw-nonce-0123456789")
            val kept =
                listOf(
                    Pair(
                        HttpResponse(500, """{"error":"Account deletion could not finish. Keep this screen open and try again."}"""),
                        "http 500: Account deletion could not finish. Keep this screen open and try again.",
                    ),
                    Pair(
                        HttpResponse(
                            502,
                            """{"error":"Your photos are still being removed. Please try again to finish deletion.","retryWithFreshAppleAuthorization":false}""",
                        ),
                        "http 502: Your photos are still being removed. Please try again to finish deletion.",
                    ),
                    Pair(HttpResponse(401, """{"error":"Sign in to delete your account."}"""), "http 401: Sign in to delete your account."),
                    Pair(HttpResponse(503, ""), "http 503: Deletion could not be completed. Retry to continue."),
                    Pair(HttpResponse(200, """{"deleted":false}"""), "unconfirmed"),
                    // iOS throws a decoding error for an unreadable 200; Android reads it as not confirmed. Both keep the proof.
                    Pair(HttpResponse(200, "<html>Bad gateway</html>"), "unconfirmed"),
                    Pair(null, "offline"),
                )
            for ((index, attempt) in kept.withIndex()) {
                val (reply, expected) = attempt
                server.replies.add { reply ?: throw IOException("The network connection was lost.") }
                val result =
                    if (index == 0) {
                        outcome { client.deleteAccount("google-token", "raw-nonce-0123456789") }
                    } else {
                        outcome { client.retryAccountDeletion() }
                    }
                assertEquals(expected, result)
                assertEquals(proof, client.pendingDeletion, expected)
                assertEquals(proof, store.loadState().deletionAttempt, expected)
                assertTrue(client.isAuthenticated && client.accountScope == "user-a", expected)
                assertEquals("access-1", store.loadState().session?.accessToken, expected)
                assertEquals(emptyList(), transitions.removed, expected)
            }
            assertEquals(kept.size, server.deletions.size)
            assertTrue(server.deletions.all { it.isDeletion(bearer = "access-1") })
            assertEquals(
                1,
                server.deletions
                    .map { it.bodyText() }
                    .distinct()
                    .size,
                "the same request every time",
            )

            server.reply(
                409,
                """{"error":"Use the Google account linked to this ClearList account.","retryWithFreshAppleAuthorization":true}""",
            )
            assertEquals("http 409: Use the Google account linked to this ClearList account.", outcome { client.retryAccountDeletion() })
            assertFalse(client.hasPendingAccountDeletion)
            assertNull(client.pendingDeletion)
            assertTrue(client.isAuthenticated)
            val reset = store.loadState()
            assertNull(reset.deletionAttempt)
            assertEquals("access-1", reset.session?.accessToken)
            assertEquals("USER-A", reset.session?.userId)
            assertEquals("not signed in", outcome { client.retryAccountDeletion() }, "Nothing to retry")
            assertEquals(kept.size + 1, server.deletions.size)
            assertEquals(emptyList(), transitions.removed)

            server.reply(200, """{"deleted":true}""")
            client.deleteAccount("fresh-google-token", "fresh-nonce-0123456789")
            assertEquals(kept.size + 2, server.deletions.size)
            assertTrue(
                server.deletions.last().isDeletion(bearer = "access-1", identity = "fresh-google-token", nonce = "fresh-nonce-0123456789"),
            )
            assertFalse(client.isAuthenticated)
            assertEquals("guest", client.accountScope)
            assertNull(store.loadState().deletionAttempt)
            assertEquals(listOf("user-a"), transitions.removed)
        }
}
