package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AccountDeletionAttempt
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.NetworkErrorText
import com.mwbm.clearlist.core.network.Nonce
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import java.net.UnknownHostException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * Delete Account's flow (iOS `DeleteAccountView`, ViewsDeleteAccountView.swift) over the real auth client, against a
 * scripted `delete-account`: the proof each account gives, Google's fresh nonce, iOS's words for each failure, the
 * retry, and the account the sheet opened for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeleteAccountFlowTest {
    private val config = SupabaseConfig("https://example.invalid", "anon")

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

    private fun Request.bodyText(): String = Buffer().also { body!!.writeTo(it) }.readUtf8()

    private val server = Server()
    private val nonces = ArrayDeque(listOf("raw-nonce-first-0123456789", "raw-nonce-second-0123456789"))

    private fun TestScope.flow(
        token: String = GOOGLE_TOKEN,
        providers: SignInProviders = SignInProviders(googleWebClientId = WEB_CLIENT),
        deletion: AccountDeletionAttempt? = null,
    ): Pair<AuthClient, AccountDeletion> {
        val store = InMemorySessionStore(SupabaseSession(token, "refresh", 4_102_444_800, "USER-A"), deletion)
        val auth = AuthClient(config, server, store, backgroundScope)
        return auth to AccountDeletion(auth, providers, AppleAccountDeletion.NotYet(), backgroundScope) { nonces.removeFirst() }
    }

    private suspend fun AccountDeletion.askGoogle(): GoogleDeletionRequest = assertIs<GoogleDeletionStart.Ask>(googleRequest(lease)).request

    @Test
    fun `a Google account confirms with Google, an Apple one with the stopgap`() =
        runTest {
            assertEquals(DeletionMethod.Google, flow().second.method)
            assertEquals(DeletionMethod.Apple(AppleAccountDeletion.NotYet()), flow(token = APPLE_TOKEN).second.method)
            // Linked to both: Google, which Android can confirm.
            assertEquals(DeletionMethod.Google, flow(token = BOTH_TOKEN).second.method)
            assertEquals("https://clearl1st.mwbm.io/support", AppleAccountDeletion.NotYet().supportUrl)
        }

    @Test
    fun `Continue with Google asks for a fresh nonce's SHA-256 for the web client each time`() =
        runTest {
            val deletion = flow().second
            val first = deletion.askGoogle()
            assertEquals(GoogleRequest(WEB_CLIENT, Nonce.sha256("raw-nonce-first-0123456789")), first.request)
            assertEquals("raw-nonce-first-0123456789", first.rawNonce)
            val second = deletion.askGoogle()
            assertNotEquals(first.request.nonce, second.request.nonce)
            assertEquals(Nonce.sha256(second.rawNonce), second.request.nonce)
        }

    @Test
    fun `a build without a Google client says so and asks nothing`() =
        runTest {
            val deletion = flow(providers = SignInProviders()).second
            assertEquals(GoogleDeletionStart.Failed(SignInFlow.GOOGLE_UNAVAILABLE), deletion.googleRequest(deletion.lease))
            assertEquals(2, nonces.size)
        }

    @Test
    fun `the Google proof deletes the account and signs it out`() =
        runTest {
            val (auth, deletion) = flow()
            val request = deletion.askGoogle()
            server.reply(200, """{"deleted":true}""")
            assertEquals(DeletionOutcome.Deleted, deletion.deleteWithGoogle(deletion.lease, request, "google-id-token").await())
            val sent = server.requests.single()
            assertEquals("https://example.invalid/functions/v1/delete-account", sent.url.toString())
            assertEquals("Bearer $GOOGLE_TOKEN", sent.header("Authorization"))
            assertEquals("anon", sent.header("apikey"))
            assertEquals(
                """{"identityToken":"google-id-token","nonce":"raw-nonce-first-0123456789","provider":"google"}""",
                sent.bodyText(),
            )
            assertFalse(auth.isAuthenticated)
            assertFalse(deletion.pending.value)
        }

    @Test
    fun `a failed deletion reads as iOS's words and waits to be retried`() =
        runTest {
            val (auth, deletion) = flow()
            server.reply(
                502,
                """{"error":"Google verification is unavailable. Please try again.","retryWithFreshAppleAuthorization":false}""",
            )
            val outcome = deletion.deleteWithGoogle(deletion.lease, deletion.askGoogle(), "google-id-token").await()
            assertEquals(
                DeletionOutcome.Failed(
                    "Deletion could not be completed. Your personal device data is preserved. " +
                        "Supabase error 502: Google verification is unavailable. Please try again.",
                ),
                outcome,
            )
            assertTrue(deletion.pending.value)
            assertTrue(auth.isAuthenticated)
        }

    @Test
    fun `a refused proof can be given again`() =
        runTest {
            val (_, deletion) = flow()
            server.reply(
                409,
                """{"error":"Use the Google account linked to this ClearList account.","retryWithFreshAppleAuthorization":true}""",
            )
            val outcome = deletion.deleteWithGoogle(deletion.lease, deletion.askGoogle(), "someone-else").await()
            assertEquals(
                DeletionOutcome.Failed(
                    "Deletion could not be completed. Your personal device data is preserved. " +
                        "Supabase error 409: Use the Google account linked to this ClearList account.",
                ),
                outcome,
            )
            assertFalse(deletion.pending.value)
            server.reply(200, """{"deleted":true}""")
            assertEquals(
                DeletionOutcome.Deleted,
                deletion.deleteWithGoogle(deletion.lease, deletion.askGoogle(), "google-id-token").await(),
            )
        }

    @Test
    fun `Retry Account Deletion resends the stored request, in the server's words when it fails`() =
        runTest {
            val stored =
                AccountDeletionAttempt(
                    "user-a",
                    "old-bearer",
                    "",
                    "old-google-token",
                    "raw-nonce-stored-0123456789",
                    IdTokenProvider.GOOGLE,
                )
            val (auth, deletion) = flow(deletion = stored)
            assertTrue(deletion.pending.value)
            server.reply(500, """{"error":"Account deletion could not finish. Keep this screen open and try again."}""")
            assertEquals(
                DeletionOutcome.Failed("Supabase error 500: Account deletion could not finish. Keep this screen open and try again."),
                deletion.retry(deletion.lease).await(),
            )
            server.replies.add { throw UnknownHostException("example.invalid") }
            assertEquals(
                DeletionOutcome.Failed(NetworkErrorText.of(UnknownHostException("example.invalid"))),
                deletion.retry(deletion.lease).await(),
            )
            server.reply(200, """{"deleted":true}""")
            assertEquals(DeletionOutcome.Deleted, deletion.retry(deletion.lease).await())
            assertEquals(3, server.requests.size)
            assertTrue(server.requests.all { it.header("Authorization") == "Bearer old-bearer" })
            assertTrue(server.requests.all { it.bodyText() == stored.request(config).bodyText() })
            assertFalse(auth.isAuthenticated)
        }

    @Test
    fun `a sheet opened for another account stops quietly and sends nothing`() =
        runTest {
            val (auth, deletion) = flow()
            val lease = deletion.lease
            val request = deletion.askGoogle()
            auth.signOut()
            assertEquals(GoogleDeletionStart.Stopped, deletion.googleRequest(lease))
            assertEquals(DeletionOutcome.Stopped, deletion.deleteWithGoogle(lease, request, "google-id-token").await())
            assertEquals(DeletionOutcome.Stopped, deletion.retry(lease).await())
            assertTrue(server.requests.isEmpty())
        }

    @Test
    fun `the request finishes when the sheet stops waiting for it`() =
        runTest {
            val (auth, deletion) = flow()
            val reply = CompletableDeferred<HttpResponse>()
            server.replies.add { reply.await() }
            val outcome = deletion.deleteWithGoogle(deletion.lease, deletion.askGoogle(), "google-id-token")
            val sheet = launch { outcome.await() }
            runCurrent()
            sheet.cancel()
            reply.complete(HttpResponse(200, """{"deleted":true}"""))
            runCurrent()
            assertEquals(DeletionOutcome.Deleted, outcome.await())
            assertFalse(auth.isAuthenticated)
        }

    @Test
    fun `no reply keeps the proof for a retry`() =
        runTest {
            val (auth, deletion) = flow()
            server.replies.add { throw IOException("offline") }
            val outcome =
                assertIs<DeletionOutcome.Failed>(deletion.deleteWithGoogle(deletion.lease, deletion.askGoogle(), "google-id-token").await())
            assertEquals(
                "Deletion could not be completed. Your personal device data is preserved. ${NetworkErrorText.of(IOException("offline"))}",
                outcome.message,
            )
            // Sent and unanswered: the proof stays for a retry (API_CONTRACT §3.11).
            assertTrue(deletion.pending.value)
            assertTrue(auth.isAuthenticated)
        }

    private companion object {
        const val WEB_CLIENT = "1234-web.apps.googleusercontent.com"

        /** Access tokens whose `app_metadata` names Google, Apple, and both (header and signature are placeholders). */
        const val GOOGLE_TOKEN =
            "eyJhbGciOiJIUzI1NiJ9.eyJhcHBfbWV0YWRhdGEiOnsicHJvdmlkZXIiOiJnb29nbGUiLCJwcm92aWRlcnMiOlsiZ29vZ2xlIl19fQ.sig"
        const val APPLE_TOKEN =
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4IiwiYXBwX21ldGFkYXRhIjp7InByb3ZpZGVyIjoiYXBwbGUiLCJwcm92aWRlcnMiOlsiYXBwbGUiXX0s" +
                "InJvbGUiOiJhdXRoZW50aWNhdGVkIn0.sig"
        const val BOTH_TOKEN =
            "eyJhbGciOiJIUzI1NiJ9.eyJhcHBfbWV0YWRhdGEiOnsicHJvdmlkZXIiOiJhcHBsZSIsInByb3ZpZGVycyI6WyJhcHBsZSIsImdvb2dsZSJdfX0.sig"
    }
}
