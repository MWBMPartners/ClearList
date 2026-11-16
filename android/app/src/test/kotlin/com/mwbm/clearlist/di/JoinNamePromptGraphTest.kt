package com.mwbm.clearlist.di

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.DisplayNamePrompter
import com.mwbm.clearlist.core.data.InviteRedemption
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Provider
import kotlin.time.Duration

/**
 * The name prompt before a join on the app's own Hilt graph (iOS ContentView.swift's `.displayNamePrompt(before:)` and
 * `join(token:)`): the invites the app
 * redeems wait for the prompter the shell shows, signed in to an account whose profile has no name, with only the
 * server scripted. (The sheet itself is `:feature:sharing`'s; Robolectric can't settle its text field in a dialog.)
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class JoinNamePromptGraphTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    private val project = Project()

    private val transport: HttpTransport = project

    /** The graph's server, offline until [transport] scripts it. */
    @Inject lateinit var testServer: TestServer

    @Inject lateinit var sessions: SessionStore

    // Through providers, so the session is stored before the auth client first reads it.
    @Inject lateinit var invites: Provider<InviteRedemption>

    @Inject lateinit var prompters: Provider<DisplayNamePrompter>

    @Inject lateinit var settings: AppSettings

    @Inject @ApplicationScope
    lateinit var main: CoroutineScope

    @Before
    fun inject() {
        hilt.inject()
        testServer.script(transport)
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT.uppercase())))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> onMain(block: suspend () -> T): T {
        val result = main.async { block() }
        waitFor { result.isCompleted }
        return result.getCompleted()
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out; sent ${project.sent}" }
            MainLooper.idle()
            Thread.sleep(5)
        }
    }

    @Test
    fun `a join asks a nameless account for its name first, and joins once the name is saved`() {
        val prompter = prompters.get()
        assertSame("one prompter: the one the shell shows", prompter, prompters.get())
        onMain { invites.get().handleJoinToken("abc123") }
        waitFor { prompter.prompt.value != null }
        assertEquals("", prompter.prompt.value!!.prefill)
        assertFalse(project.sent.any { it.first == "POST rpc/accept_invite" })

        onMain { prompter.save("Sam") }
        waitFor { prompter.prompt.value?.isSaved == true }
        onMain { prompter.dismissed() }
        waitFor { project.sent.any { it.first == "POST rpc/accept_invite" } }
        val names = project.sent.indexOfFirst { it.first == "POST rpc/set_display_name" }
        val accept = project.sent.indexOfFirst { it.first == "POST rpc/accept_invite" }
        assertTrue("the name is saved before the join", names in 0 until accept)
        assertEquals("""{"p_name":"Sam"}""", project.sent[names].second)
        waitFor { settings[AppSetting.OPEN_LIST_ID] == LIST }
        assertNotNull(settings[AppSetting.OPEN_LIST_ID])
    }

    /** Supabase: a profile with no name, an invite that joins [LIST], and success for anything else. */
    class Project : HttpTransport {
        val sent = CopyOnWriteArrayList<Pair<String, String>>()

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            val url = request.url
            val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }.orEmpty()
            val path = url.encodedPath.removePrefix("/rest/v1/")
            sent += "${request.method} $path" to body
            return withContext(Dispatchers.IO) {
                when {
                    request.method == "GET" && path == "clearlist_profiles" -> HttpResponse(200, """[{"display_name":null}]""")
                    path == "rpc/accept_invite" ->
                        HttpResponse(
                            200,
                            """{"success":true,"list_id":"$LIST","list_name":"Party","role":"editor","list_type":"general"}""",
                        )
                    request.method == "GET" -> HttpResponse(200, "[]")
                    else -> HttpResponse(204, "")
                }
            }
        }
    }

    private companion object {
        const val ACCOUNT = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
        const val LIST = "00000000-0000-4000-8000-000000000001"
    }
}
