package com.mwbm.clearlist.feature.settings

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AccountDeletion
import com.mwbm.clearlist.core.data.AppleAccountDeletion
import com.mwbm.clearlist.core.data.DeletionMethod
import com.mwbm.clearlist.core.data.GoogleCredentialResult
import com.mwbm.clearlist.core.data.GoogleRequest
import com.mwbm.clearlist.core.data.SignInFlow
import com.mwbm.clearlist.core.data.SignInProviders
import com.mwbm.clearlist.core.network.AccountDeletionAttempt
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.Nonce
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Request
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration

/**
 * Delete Account's view model (iOS `DeleteAccountView`'s state and its `complete`/Retry, ViewsDeleteAccountView.swift)
 * over the real auth client and [AccountDeletion], against a scripted `delete-account`: Google's answers, the request
 * under way, iOS's words for failures, Retry, a pending deletion followed as it changes, and a request outliving the sheet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class DeleteAccountViewModelTest {
    private val viewModels = ViewModelStore()
    private val requests = mutableListOf<Request>()
    private val replies = ArrayDeque<suspend () -> HttpResponse>()
    private val server =
        object : HttpTransport {
            override suspend fun send(
                request: Request,
                timeout: Duration,
            ): HttpResponse {
                requests += request
                return replies.removeFirst()()
            }
        }

    private lateinit var auth: AuthClient

    @After
    fun tearDown() {
        viewModels.clear()
        Dispatchers.resetMain()
    }

    private fun TestScope.sheet(
        token: String = GOOGLE_TOKEN,
        proof: AccountDeletionAttempt? = null,
    ): DeleteAccountViewModel {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val store = InMemorySessionStore(SupabaseSession(token, "refresh", 4_102_444_800, "USER-A"), proof)
        auth = AuthClient(SupabaseConfig("https://example.invalid", "anon"), server, store, backgroundScope)
        val deletion =
            AccountDeletion(
                auth,
                SignInProviders(googleWebClientId = WEB_CLIENT),
                AppleAccountDeletion.NotYet(),
                backgroundScope,
            ) { RAW_NONCE }
        val factory = viewModelFactory { initializer { DeleteAccountViewModel(deletion) } }
        return ViewModelProvider.create(viewModels, factory)[DeleteAccountViewModel::class]
    }

    private fun reply(
        status: Int,
        body: String,
    ) = replies.add { HttpResponse(status, body) }

    private fun Request.bodyText(): String = Buffer().also { body!!.writeTo(it) }.readUtf8()

    @Test
    fun `a Google account's sheet asks Google for a token carrying a fresh nonce, then deletes and closes`() =
        runTest {
            val sheet = sheet()
            assertEquals(DeletionMethod.Google, sheet.state.value.method)
            assertFalse(sheet.state.value.pending)
            val request = sheet.beginGoogle()!!
            assertEquals(GoogleRequest(WEB_CLIENT, Nonce.sha256(RAW_NONCE)), request.request)
            reply(200, """{"deleted":true}""")
            sheet.finishGoogle(request, GoogleCredentialResult.Credential("google-id-token", "Sam", null))
            runCurrent()
            assertEquals("""{"identityToken":"google-id-token","nonce":"$RAW_NONCE","provider":"google"}""", requests.single().bodyText())
            assertTrue(sheet.state.value.finished)
            assertFalse(sheet.state.value.isDeleting)
            assertFalse(auth.isAuthenticated)
        }

    @Test
    fun `closing Google's sheet says nothing, anything else is shown as worded`() =
        runTest {
            val sheet = sheet()
            val request = sheet.beginGoogle()!!
            sheet.finishGoogle(request, GoogleCredentialResult.Cancelled)
            assertNull(sheet.state.value.errorMessage)
            sheet.finishGoogle(request, GoogleCredentialResult.NoAccount)
            assertEquals(SignInFlow.NO_GOOGLE_ACCOUNT, sheet.state.value.errorMessage)
            sheet.finishGoogle(request, GoogleCredentialResult.Failed("Google Play services is updating."))
            assertEquals("Google Play services is updating.", sheet.state.value.errorMessage)
            // iOS throws `SupabaseError.encodingFailed` for credentials without a token.
            sheet.finishGoogle(request, GoogleCredentialResult.Credential("", null, null))
            assertEquals("Failed to encode the request.", sheet.state.value.errorMessage)
            assertTrue(requests.isEmpty())
        }

    @Test
    fun `while the request is under way the sheet says so, and a failure reads as iOS's then waits for a retry`() =
        runTest {
            val sheet = sheet()
            val request = sheet.beginGoogle()!!
            val answer = CompletableDeferred<HttpResponse>()
            replies.add { answer.await() }
            sheet.finishGoogle(request, GoogleCredentialResult.Credential("google-id-token", null, null))
            runCurrent()
            assertTrue(sheet.state.value.isDeleting)
            assertTrue(sheet.state.value.pending)
            // Nothing else starts meanwhile.
            assertNull(sheet.beginGoogle())
            answer.complete(
                HttpResponse(
                    502,
                    """{"error":"Google verification is unavailable. Please try again.","retryWithFreshAppleAuthorization":false}""",
                ),
            )
            runCurrent()
            assertFalse(sheet.state.value.isDeleting)
            assertEquals(
                "Deletion could not be completed. Your personal device data is preserved. " +
                    "Supabase error 502: Google verification is unavailable. Please try again.",
                sheet.state.value.errorMessage,
            )
            assertTrue(sheet.state.value.pending)

            reply(500, """{"error":"Account deletion could not finish. Keep this screen open and try again."}""")
            sheet.retry()
            runCurrent()
            assertEquals(
                "Supabase error 500: Account deletion could not finish. Keep this screen open and try again.",
                sheet.state.value.errorMessage,
            )
            reply(200, """{"deleted":true}""")
            sheet.retry()
            runCurrent()
            assertNull(sheet.state.value.errorMessage)
            assertTrue(sheet.state.value.finished)
            assertEquals(3, requests.size)
            assertEquals(requests[0].bodyText(), requests[2].bodyText())
        }

    @Test
    fun `a refused proof takes the sheet back to Continue with Google`() =
        runTest {
            val sheet = sheet()
            reply(409, """{"error":"Use the Google account linked to this ClearList account.","retryWithFreshAppleAuthorization":true}""")
            sheet.finishGoogle(sheet.beginGoogle()!!, GoogleCredentialResult.Credential("someone-else", null, null))
            runCurrent()
            assertFalse(sheet.state.value.pending)
            assertFalse(sheet.state.value.isDeleting)
            assertEquals(
                "Deletion could not be completed. Your personal device data is preserved. " +
                    "Supabase error 409: Use the Google account linked to this ClearList account.",
                sheet.state.value.errorMessage,
            )
        }

    @Test
    fun `opened after a relaunch with a deletion pending, it retries the stored request`() =
        runTest {
            val stored =
                AccountDeletionAttempt("user-a", "old-bearer", "", "old-token", "raw-nonce-stored-0123456789", IdTokenProvider.GOOGLE)
            val sheet = sheet(proof = stored)
            assertTrue(sheet.state.value.pending)
            reply(200, """{"deleted":true}""")
            sheet.retry()
            runCurrent()
            assertEquals("Bearer old-bearer", requests.single().header("Authorization"))
            assertTrue(sheet.state.value.finished)
        }

    @Test
    fun `an Apple account gets the stopgap`() =
        runTest {
            val sheet = sheet(token = APPLE_TOKEN)
            assertEquals(DeletionMethod.Apple(AppleAccountDeletion.NotYet()), sheet.state.value.method)
        }

    @Test
    fun `the deletion finishes after the sheet has gone`() =
        runTest {
            val sheet = sheet()
            val answer = CompletableDeferred<HttpResponse>()
            replies.add { answer.await() }
            sheet.finishGoogle(sheet.beginGoogle()!!, GoogleCredentialResult.Credential("google-id-token", null, null))
            runCurrent()
            viewModels.clear()
            answer.complete(HttpResponse(200, """{"deleted":true}"""))
            runCurrent()
            assertFalse(auth.isAuthenticated)
        }

    private companion object {
        const val WEB_CLIENT = "1234-web.apps.googleusercontent.com"
        const val RAW_NONCE = "raw-nonce-0123456789abcdef"

        /** Access tokens whose `app_metadata` names Google, or Apple (header and signature are placeholders). */
        const val GOOGLE_TOKEN =
            "eyJhbGciOiJIUzI1NiJ9.eyJhcHBfbWV0YWRhdGEiOnsicHJvdmlkZXIiOiJnb29nbGUiLCJwcm92aWRlcnMiOlsiZ29vZ2xlIl19fQ.sig"
        const val APPLE_TOKEN =
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4IiwiYXBwX21ldGFkYXRhIjp7InByb3ZpZGVyIjoiYXBwbGUiLCJwcm92aWRlcnMiOlsiYXBwbGUiXX0s" +
                "InJvbGUiOiJhdXRoZW50aWNhdGVkIn0.sig"
    }
}
