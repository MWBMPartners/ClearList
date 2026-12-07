package com.mwbm.clearlist.di

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.MainActivity
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.DisplayNamePrompter
import com.mwbm.clearlist.core.data.GoogleCredentialResult
import com.mwbm.clearlist.core.data.SignInFlow
import com.mwbm.clearlist.core.data.SignInProviders
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Provider
import kotlin.time.Duration

/**
 * Invites on the app's own Hilt graph, with only the server scripted (iOS ClearlistApp.swift:189-209,
 * ContentView.swift `handleJoinToken`, `join(token:)`
 * and `redeemPendingInviteIfPossible`): an invite kept on the sign-in screen is joined once M8b's sign-in completes;
 * one kept while using the app without an account is joined once the account signs in, after the name prompt; and a
 * join that fails says why in iOS's words. Each join opens the joined list over Home.
 */
@HiltAndroidTest
@UninstallModules(SignInProvidersModule::class)
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class InviteGraphTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    private val project = Project()

    private val transport: HttpTransport = project

    @BindValue
    @JvmField
    val providers: SignInProviders = SignInProviders("1234-web.apps.googleusercontent.com")

    /** The graph's server, offline until [transport] scripts it. */
    @Inject lateinit var testServer: TestServer

    @Inject lateinit var sessions: SessionStore

    // Through providers, so a test can store a session before the auth client first reads it.
    @Inject lateinit var auth: Provider<AuthClient>

    @Inject lateinit var prompters: Provider<DisplayNamePrompter>

    @Inject lateinit var signIn: Provider<SignInFlow>

    @Inject lateinit var settings: AppSettings

    @Inject @ApplicationScope
    lateinit var main: CoroutineScope

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
        testServer.script(transport)
    }

    private fun launch(link: String) {
        scenario = ActivityScenario.launch(Intent(Intent.ACTION_VIEW, Uri.parse(link), context, MainActivity::class.java))
        compose.waitForIdle()
    }

    private fun open(link: String) {
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
        compose.waitForIdle()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            MainLooper.idle()
            condition()
        }

    private fun <T> onMain(block: suspend () -> T): T {
        val result = main.async { block() }
        waitFor { result.isCompleted }
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        return result.getCompleted()
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun accepts() = project.sent.filter { it.first == "POST /rest/v1/rpc/accept_invite" }

    /** The joined list, open over Home: its own screen (empty), Home's row for it covered. */
    private fun partyIsOpen() = shows("Your list is empty") && compose.onAllNodesWithTag("list-Party").fetchSemanticsNodes().isEmpty()

    private fun tabsShown() =
        compose
            .onAllNodes(hasText("Lists") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
            .fetchSemanticsNodes()
            .isNotEmpty()

    @Test
    fun `an invite opened on the sign-in screen is joined once Sign in with Google completes, and its list opens`() {
        launch("https://clearl1st.mwbm.io/join?token=abc123")
        waitFor { settings[AppSetting.PENDING_INVITE_TOKEN] == "abc123" }
        assertFalse("kept quietly", shows("Couldn't Join List"))
        assertTrue(accepts().isEmpty())

        compose.onNode(hasText("Sign in with Google") and hasClickAction()).performScrollTo().assertExists()
        // What the gate's button does once Credential Manager answers (its sheet is the platform's).
        scenario!!.onActivity {
            signIn.get().beginGoogle()
            signIn.get().finishGoogle(GoogleCredentialResult.Credential("google-jwt", null, null))
        }
        waitFor { auth.get().isAuthenticated }

        // Sign-in shows the confirmation. Nothing is joined until Confirm.
        waitFor { shows("Join this shared list?") }
        assertTrue(accepts().isEmpty())
        compose.onNodeWithText("Join").performClick()
        waitFor { accepts().isNotEmpty() }
        assertEquals(listOf("""{"p_token":"abc123"}"""), accepts().map { it.second })
        assertEquals("b", accepts().single().third)
        assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
        waitFor { partyIsOpen() }
        assertFalse(shows("Couldn't Join List"))
        assertEquals(1, accepts().size)
    }

    @Test
    fun `using the app without an account, an invite waits, and is joined after the name prompt once the account signs in`() {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        project.displayName = null
        launch("clearlist://joinList?token=t1")
        waitFor { shows("Couldn't Join List") }
        compose
            .onNodeWithText(
                "Sign in to join this shared list — open Settings → Account to sign in. You'll be asked to confirm before you join.",
            ).assertExists()
        assertEquals("t1", settings[AppSetting.PENDING_INVITE_TOKEN])
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        assertFalse(shows("Couldn't Join List"))

        // Signing in (Settings ▸ Account or Share List's Sign In; here the exchange itself) rebuilds the tabs for the
        // account, whose start-up finds the invite. The profile has no name, so the prompt comes first.
        onMain { auth.get().signInWithIdToken(IdTokenProvider.GOOGLE, "google-jwt", "nonce") }
        waitFor { tabsShown() }
        val prompter = prompters.get()
        waitFor { shows("Join this shared list?") }
        assertEquals("t1", settings[AppSetting.PENDING_INVITE_TOKEN])
        assertTrue(accepts().isEmpty())
        assertTrue(prompter.prompt.value == null)
        compose.onNodeWithText("Join").performClick()
        waitFor { prompter.prompt.value != null }
        assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
        assertTrue("no join before the prompt is answered", accepts().isEmpty())

        // Cancel: the join goes ahead without a name (iOS's NameGatedAction).
        onMain { prompter.dismissed() }
        waitFor { accepts().isNotEmpty() }
        assertEquals("""{"p_token":"t1"}""", accepts().single().second)
        waitFor { partyIsOpen() }
    }

    @Test
    fun `signed in, a join that fails says why in iOS's words, and nothing opens`() {
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT_B.uppercase())))
        project.accept = { HttpResponse(200, """{"success":false,"error":"This invite has expired"}""") }
        launch("https://clearl1st.mwbm.io/join?token=old")
        waitFor { shows("Join this shared list?") }
        assertTrue(accepts().isEmpty())
        compose.onNodeWithText("Join").performClick()
        waitFor { shows("This invite has expired") }
        compose.onNodeWithText("Couldn't Join List").assertExists()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        assertFalse(shows("Couldn't Join List"))

        // No reply: the alert says what iOS says for a phone that is offline (`ErrorText`), not the exception's text.
        project.accept = { throw UnknownHostException("Unable to resolve host \"awflqeelefizohkgcopn.supabase.co\"") }
        open("clearlist://joinList?token=t2")
        waitFor { shows("Join this shared list?") }
        compose.onNodeWithText("Join").performClick()
        waitFor { shows("Check your connection and try again.") }
        compose.onNodeWithText("Couldn't Join List").assertExists()
        assertFalse(shows("Unable to resolve host"))
        assertEquals("", settings[AppSetting.OPEN_LIST_ID])
        assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
    }

    /**
     * Supabase: a session for the code (account B), the profile's [displayName], [accept]'s answer to the invite, and
     * the joined list [LIST] (its row and our membership) for the pulls that follow; success for anything else.
     */
    class Project : HttpTransport {
        /** Method and path, body, and the bearer token sent. */
        val sent = CopyOnWriteArrayList<Triple<String, String, String>>()

        @Volatile var displayName: String? = "Sam"

        @Volatile var accept: () -> HttpResponse = {
            HttpResponse(
                200,
                """{"success":true,"list_id":"$LIST","list_name":"Party","list_emoji":"🎉","role":"editor","list_type":"general"}""",
            )
        }

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            val url = request.url
            val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
            val path = url.encodedPath
            sent += Triple("${request.method} $path", body, request.header("Authorization")?.removePrefix("Bearer ").orEmpty())
            return withContext(Dispatchers.IO) {
                when {
                    path == "/auth/v1/token" ->
                        HttpResponse(
                            200,
                            """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"${ACCOUNT_B.uppercase()}"}}""",
                        )
                    path == "/rest/v1/rpc/accept_invite" -> accept()
                    request.method == "GET" && path == "/rest/v1/clearlist_profiles" ->
                        HttpResponse(200, """[{"display_name":${displayName?.let { "\"$it\"" } ?: "null"}}]""")
                    request.method == "GET" && path == "/rest/v1/grocery_lists" ->
                        HttpResponse(
                            200,
                            """[{"id":"$LIST","user_id":"$OWNER","name":"Party","emoji":"🎉","list_type":"general",""" +
                                """"accent_color_hex":"#FF9500","updated_at":"2026-10-29T09:00:00.000000+00:00"}]""",
                        )
                    request.method == "GET" && path == "/rest/v1/list_shares" ->
                        HttpResponse(
                            200,
                            """[{"id":"m1","list_id":"$LIST","user_id":"$OWNER","role":"owner"},""" +
                                """{"id":"m2","list_id":"$LIST","user_id":"$ACCOUNT_B","role":"editor"}]""",
                        )
                    request.method == "GET" -> HttpResponse(200, "[]")
                    else -> HttpResponse(204, "")
                }
            }
        }
    }

    private companion object {
        const val ACCOUNT_B = "9f1c6a3e-0000-4000-8000-00000000000b"
        const val OWNER = "9f1c6a3e-0000-4000-8000-00000000000a"
        const val LIST = "00000000-0000-4000-8000-0000000000aa"
    }
}
