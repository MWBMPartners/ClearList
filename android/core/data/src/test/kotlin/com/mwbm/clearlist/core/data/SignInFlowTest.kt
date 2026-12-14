package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.Nonce
import com.mwbm.clearlist.core.network.SupabaseConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import okio.Buffer
import java.net.UnknownHostException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * The sign-in screen's flow (iOS `AuthView`) over the real [AuthClient] and a scripted Supabase: Google's ID token with
 * its nonce (Android's only sign-in), cancellation, errors in iOS's wording, and the provider this build has (owner
 * decision D4).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SignInFlowTest {
    /** Supabase, answering each request in turn from [replies] (a token reply by default). */
    private class Project : HttpTransport {
        val sent = mutableListOf<Pair<String, String>>()
        val replies = ArrayDeque<suspend () -> HttpResponse>()

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
            sent += "${request.method} ${request.url.encodedPath}?${request.url.encodedQuery.orEmpty()}" to body
            delay(1)
            if (request.url.encodedPath != "/auth/v1/token") return HttpResponse(201, "")
            return replies.removeFirstOrNull()?.invoke() ?: HttpResponse(200, SIGNED_IN)
        }

        fun exchanges() = sent.filter { it.first.startsWith("POST /auth/v1/token") }
    }

    private val project = Project()
    private val settings = InMemoryAppSettings()
    private val providers = SignInProviders(googleWebClientId = "1234-web.apps.googleusercontent.com")

    private fun TestScope.flow(
        providers: SignInProviders = this@SignInFlowTest.providers,
        auth: AuthClient = auth(),
    ): SignInFlow {
        val main = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return SignInFlow(auth, providers, settings, main, makeNonce = { "raw-nonce" })
    }

    private fun TestScope.auth(): AuthClient {
        val main = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return AuthClient(CONFIG, project, InMemorySessionStore(), main)
    }

    /** Lets every reply arrive and the work it starts finish (the flow runs on the app's scope, in the background). */
    private fun TestScope.settle() {
        advanceTimeBy(1_000)
        runCurrent()
    }

    private fun body(index: Int) = Json.parseToJsonElement(project.exchanges()[index].second).jsonObject

    @Test
    fun `Google asks for the nonce's SHA-256 and exchanges the ID token with the raw nonce`() =
        runTest {
            val auth = auth()
            val flow = flow(auth = auth)
            val request = assertNotNull(flow.beginGoogle())
            assertEquals("1234-web.apps.googleusercontent.com", request.serverClientId)
            assertEquals(Nonce.sha256("raw-nonce"), request.nonce)
            assertEquals(SignInState(), flow.state.value)

            flow.finishGoogle(GoogleCredentialResult.Credential("google-jwt", "Sam", "Jones"))
            assertEquals(SignInState(isSigningIn = true), flow.state.value)
            settle()
            assertEquals(SignInState(), flow.state.value)
            assertTrue(auth.isAuthenticated)
            assertEquals("POST /auth/v1/token?grant_type=id_token", project.exchanges().single().first)
            assertEquals(Json.parseToJsonElement("""{"provider":"google","id_token":"google-jwt","nonce":"raw-nonce"}"""), body(0))
            // Google's name fills a profile that has none.
            assertTrue(project.sent.any { it.first.startsWith("PATCH /rest/v1/clearlist_profiles") && "Sam Jones" in it.second })
        }

    @Test
    fun `a closed Google sheet says nothing, and no account or another failure says why`() =
        runTest {
            val flow = flow()
            flow.beginGoogle()
            flow.finishGoogle(GoogleCredentialResult.Cancelled)
            assertEquals(SignInState(), flow.state.value)
            flow.beginGoogle()
            flow.finishGoogle(GoogleCredentialResult.NoAccount)
            assertEquals(SignInFlow.NO_GOOGLE_ACCOUNT, flow.state.value.errorMessage)
            // Starting again clears the error, as iOS clears it as Apple's sheet opens.
            flow.beginGoogle()
            assertNull(flow.state.value.errorMessage)
            flow.finishGoogle(GoogleCredentialResult.Failed("Something went wrong"))
            assertEquals("Something went wrong", flow.state.value.errorMessage)
            assertEquals(emptyList(), project.sent)
        }

    @Test
    fun `a Google credential without its request or a token is incomplete`() =
        runTest {
            val flow = flow()
            flow.finishGoogle(GoogleCredentialResult.Credential("google-jwt", null, null))
            assertEquals(SignInFlow.GOOGLE_INCOMPLETE, flow.state.value.errorMessage)
            flow.beginGoogle()
            flow.finishGoogle(GoogleCredentialResult.Credential(" ", null, null))
            assertEquals(SignInFlow.GOOGLE_INCOMPLETE, flow.state.value.errorMessage)
            // A request's nonce is used once.
            flow.beginGoogle()
            flow.finishGoogle(GoogleCredentialResult.Credential("google-jwt", null, null))
            settle()
            flow.finishGoogle(GoogleCredentialResult.Credential("google-jwt", null, null))
            assertEquals(SignInFlow.GOOGLE_INCOMPLETE, flow.state.value.errorMessage)
            assertEquals(1, project.exchanges().size)
        }

    @Test
    fun `without the build's Google client the button says so and nothing is asked`() =
        runTest {
            val flow = flow(providers = SignInProviders())
            assertNull(flow.beginGoogle())
            assertEquals("Sign in with Google isn't set up in this build of ClearList.", flow.state.value.errorMessage)
            assertEquals(emptyList(), project.sent)
        }

    @Test
    fun `a refused or unanswered exchange reads as iOS words it, and stays signed out`() =
        runTest {
            val auth = auth()
            val flow = flow(auth = auth)
            project.replies += { HttpResponse(400, """{"code":400,"error_code":"bad_jwt","msg":"Bad ID token"}""") }
            flow.beginGoogle()
            flow.finishGoogle(GoogleCredentialResult.Credential("google-jwt", null, null))
            settle()
            assertEquals(SignInState(errorMessage = "Supabase error 400: Bad ID token"), flow.state.value)

            project.replies += { throw UnknownHostException("Unable to resolve host") }
            flow.beginGoogle()
            flow.finishGoogle(GoogleCredentialResult.Credential("google-jwt", null, null))
            settle()
            assertEquals(SignInState(errorMessage = "The Internet connection appears to be offline."), flow.state.value)
            assertFalse(auth.isAuthenticated)
        }

    @Test
    fun `nothing starts while an exchange is under way`() =
        runTest {
            val flow = flow()
            flow.beginGoogle()
            flow.finishGoogle(GoogleCredentialResult.Credential("google-jwt", null, null))
            assertTrue(flow.state.value.isSigningIn)
            assertNull(flow.beginGoogle())
            settle()
            assertEquals(1, project.exchanges().size)
        }

    @Test
    fun `the list the share sheet's sign-in came from opens once signed in`() =
        runTest {
            val list = UUID.randomUUID()
            val flow = flow()
            flow.beginGoogle(returnToListId = list)
            flow.finishGoogle(GoogleCredentialResult.Credential("jwt", null, null))
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
            settle()
            assertEquals(list.toString(), settings[AppSetting.OPEN_LIST_ID])
            // A failed sign-in opens nothing.
            settings.set(AppSetting.OPEN_LIST_ID, "")
            project.replies += { HttpResponse(400, """{"msg":"no"}""") }
            flow.beginGoogle(returnToListId = list)
            flow.finishGoogle(GoogleCredentialResult.Credential("jwt", null, null))
            settle()
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
        }

    private companion object {
        val CONFIG = SupabaseConfig("https://example.invalid", "anon")
        const val SIGNED_IN =
            """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"9f1c6a3e-0000-4000-8000-00000000000b"}}"""
    }
}
