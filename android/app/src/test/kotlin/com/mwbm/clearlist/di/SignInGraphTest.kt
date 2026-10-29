package com.mwbm.clearlist.di

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.MainActivity
import com.mwbm.clearlist.core.data.SignInProviders
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.Pkce
import com.mwbm.clearlist.core.network.PkceVerifierStore
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlin.time.Duration

/**
 * Signing in from the gate on the app's own Hilt graph, with this build's providers configured (D4) and only the server
 * scripted: Sign in with Apple opens Supabase's page in a Custom Tab, the browser's callback arrives as a link the
 * Activity receives, and the code is exchanged with the page's verifier, after which the app shows the tabs for the
 * new account (M8a's transition configures the engine for it).
 */
@HiltAndroidTest
@UninstallModules(SignInProvidersModule::class)
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class SignInGraphTest {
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
    val providers: SignInProviders = SignInProviders("1234-web.apps.googleusercontent.com", "com.mwbm.clearlist.web")

    /** The graph's server, offline until [transport] scripts it. */
    @Inject lateinit var testServer: TestServer

    @Inject lateinit var auth: AuthClient

    @Inject lateinit var verifiers: PkceVerifierStore

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
        testServer.script(transport)
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun button(label: String) = compose.onNode(hasText(label) and hasClickAction())

    @Test
    fun `Sign in with Apple opens Supabase's page, and its callback signs in and opens the tabs for the account`() {
        scenario = ActivityScenario.launch(Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java))
        compose.waitForIdle()
        // Below the fold on Robolectric's small screen.
        button("Sign in with Apple").performScrollTo().performClick()
        compose.waitForIdle()

        // A Custom Tab (a VIEW intent with the Custom Tabs session extra) for Supabase's page, bound to the kept verifier.
        lateinit var opened: Intent
        scenario!!.onActivity { opened = shadowOf(it).nextStartedActivity }
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertTrue(opened.hasExtra("android.support.customtabs.extra.SESSION"))
        val verifier = verifiers.load()!!
        val page = opened.dataString!!
        assertTrue(page, page.startsWith("https://awflqeelefizohkgcopn.supabase.co/auth/v1/authorize?provider=apple"))
        assertTrue(page, "code_challenge=${Pkce.challenge(verifier)}" in page)

        // The browser returns to the app with the code.
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://auth/callback?code=the-code"))) }
        waitFor { auth.isAuthenticated }
        val exchange = project.sent.first { it.first == "POST /auth/v1/token?grant_type=pkce" }
        assertEquals("""{"auth_code":"the-code","code_verifier":"$verifier"}""", exchange.second)
        assertNull(verifiers.load())
        assertEquals("9f1c6a3e-0000-4000-8000-00000000000b", auth.accountScope)
        waitFor {
            compose
                .onAllNodes(
                    hasText("Lists") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(0, compose.onAllNodes(hasText("Sign in with Apple")).fetchSemanticsNodes().size)
    }

    @Test
    fun `a callback link with no sign-in under way is ignored, and isn't taken for another link`() {
        scenario = ActivityScenario.launch(Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java))
        compose.waitForIdle()
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://auth/callback?code=forged"))) }
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(auth.isAuthenticated)
        assertEquals(emptyList<Pair<String, String>>(), project.sent.toList())
        button("Sign in with Apple").assertExists()
    }

    /** Supabase: a session for the code, success for whatever the new account's start-up asks. */
    class Project : HttpTransport {
        val sent = CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            val url = request.url
            val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
            sent += "${request.method} ${url.encodedPath}${url.encodedQuery?.let { "?$it" }.orEmpty()}" to body
            return when {
                url.encodedPath == "/auth/v1/token" ->
                    HttpResponse(
                        200,
                        """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"9f1c6a3e-0000-4000-8000-00000000000b"}}""",
                    )
                request.method == "GET" -> HttpResponse(200, "[]")
                else -> HttpResponse(201, "")
            }
        }
    }
}
