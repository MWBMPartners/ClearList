package com.mwbm.clearlist.di

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AccountDeletion
import com.mwbm.clearlist.core.data.AppStartup
import com.mwbm.clearlist.core.data.AppleAccountDeletion
import com.mwbm.clearlist.core.data.DeletionMethod
import com.mwbm.clearlist.core.data.DeletionOutcome
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AccountDeletionAttempt
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Provider
import kotlin.time.Duration

/**
 * Account deletion's start-up resume on the app's own Hilt graph (M12e): an app relaunched with a deletion proof stored
 * (the server never confirmed it) starts its pipeline, opens a shared list and comes back to the foreground without
 * sending anything or joining a channel for the account (iOS `launch`/`openChannel` guards); Settings ▸ Resume Account
 * Deletion's Retry, through the graph's [AccountDeletion], resends exactly the stored request and, once confirmed,
 * signs out and removes the account's shared copy, keeping its personal list. (The sheet's buttons are tested in place:
 * Robolectric never settles Settings' signed-in name field in a dialog window, SettingsFlowTest.) The graph binds the
 * Apple stopgap (AppleAccountDeletion.NotYet) for accounts that sign in with Apple.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class AccountDeletionGraphTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var testServer: TestServer

    @Inject lateinit var sockets: FakeRealtimeSockets

    @Inject lateinit var sessions: SessionStore

    // Through providers, so a test can store a session before the auth client first reads it.
    @Inject lateinit var auth: Provider<AuthClient>

    @Inject lateinit var deletion: Provider<AccountDeletion>

    @Inject lateinit var startup: Provider<AppStartup>

    @Inject lateinit var engine: Provider<SharedListSyncEngine>

    @Inject lateinit var lists: Provider<ListStore>

    @Inject lateinit var stored: Provider<SharedListStore>

    @Inject @ApplicationScope
    lateinit var main: CoroutineScope

    private val sent = CopyOnWriteArrayList<Request>()

    @Volatile private var confirm = false

    @Before
    fun start() {
        hilt.inject()
        testServer.script(
            object : HttpTransport {
                override suspend fun send(
                    request: Request,
                    timeout: Duration,
                ): HttpResponse {
                    sent += request
                    return if (confirm && request.url.encodedPath == "/functions/v1/delete-account") {
                        HttpResponse(200, """{"deleted":true}""")
                    } else {
                        HttpResponse(503, """{"error":"Unavailable"}""")
                    }
                }
            },
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> onMain(block: suspend () -> T): T {
        val result = main.async { block() }
        waitFor { result.isCompleted }
        result.getCompletionExceptionOrNull()?.let { throw it }
        return result.getCompleted()
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out; sent ${sent.map { "${it.method} ${it.url.encodedPath}" }}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /** Whatever the main looper has queued runs, and what it started reaches the network if it would. */
    private fun settle() =
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }

    private fun Request.bodyText(): String = Buffer().also { body!!.writeTo(it) }.readUtf8()

    @Test
    fun `relaunched with a deletion pending, nothing goes out until Retry, which deletes the account and its shared copy`() {
        sessions.saveState(PersistedAuthState(SupabaseSession(GOOGLE_TOKEN, "refresh", 4_102_444_800, ACCOUNT.uppercase()), PROOF))
        val shared = ClearList(name = "Party", isSharedRemotely = true, sharedAccountScope = ACCOUNT, shareRole = ShareRole.EDITOR)
        val personal = ClearList(name = "Mine", backupAccountScope = ACCOUNT)
        onMain {
            lists.get().insertList(shared, listOf(ListItem(name = "Crisps")))
            lists.get().insertList(personal, listOf(ListItem(name = "Milk")))
        }

        assertTrue(auth.get().hasPendingAccountDeletion)
        onMain { startup.get().launch(auth.get().accountLease, isActive = true)?.join() }
        onMain { engine.get().subscribe(shared) }
        onMain { startup.get().foreground()?.join() }
        settle()
        assertEquals(emptyList<String>(), sent.map { "${it.method} ${it.url.encodedPath}" })
        assertEquals(emptyList<String>(), sockets.opened.toList())

        val sheet = deletion.get()
        assertEquals(DeletionMethod.Google, sheet.method)
        assertTrue(sheet.pending.value)
        confirm = true
        assertEquals(DeletionOutcome.Deleted, onMain { sheet.retry(sheet.lease).await() })
        val request = sent.single()
        assertEquals("${SupabaseConfig.PRODUCTION.url}/functions/v1/delete-account", request.url.toString())
        assertEquals("Bearer stored-bearer", request.header("Authorization"))
        assertEquals(
            """{"identityToken":"stored-google-token","nonce":"raw-nonce-stored-0123456789","provider":"google"}""",
            request.bodyText(),
        )
        assertFalse(auth.get().isAuthenticated)
        assertFalse(sheet.pending.value)
        assertEquals(PersistedAuthState.SIGNED_OUT, sessions.loadState())
        assertNull(onMain { stored.get().list(shared.id, ACCOUNT) })
        assertNotNull(onMain { stored.get().list(personal.id, ClearList.GUEST_SCOPE) })
    }

    @Test
    fun `an account that signs in with Apple gets the stopgap the graph binds`() {
        sessions.saveState(PersistedAuthState(SupabaseSession(APPLE_TOKEN, "refresh", 4_102_444_800, ACCOUNT.uppercase())))
        assertEquals(DeletionMethod.Apple(AppleAccountDeletion.NotYet("https://clearl1st.mwbm.io/support")), deletion.get().method)
        assertFalse(deletion.get().pending.value)
    }

    private companion object {
        const val ACCOUNT = "9f1c6a3e-0000-4000-8000-00000000000a"

        /** Access tokens whose `app_metadata` names Google, or Apple (header and signature are placeholders). */
        const val GOOGLE_TOKEN =
            "eyJhbGciOiJIUzI1NiJ9.eyJhcHBfbWV0YWRhdGEiOnsicHJvdmlkZXIiOiJnb29nbGUiLCJwcm92aWRlcnMiOlsiZ29vZ2xlIl19fQ.sig"
        const val APPLE_TOKEN =
            "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ4IiwiYXBwX21ldGFkYXRhIjp7InByb3ZpZGVyIjoiYXBwbGUiLCJwcm92aWRlcnMiOlsiYXBwbGUiXX0s" +
                "InJvbGUiOiJhdXRoZW50aWNhdGVkIn0.sig"

        val PROOF =
            AccountDeletionAttempt(
                ACCOUNT,
                "stored-bearer",
                "",
                "stored-google-token",
                "raw-nonce-stored-0123456789",
                IdTokenProvider.GOOGLE,
            )
    }
}
