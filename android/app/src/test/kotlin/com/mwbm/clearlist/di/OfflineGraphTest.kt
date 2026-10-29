package com.mwbm.clearlist.di

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID
import javax.inject.Inject
import javax.inject.Provider

/**
 * No test reaches a real server: on the app's Hilt graph, unchanged but for [TestServerModule] and
 * [FakeRealtimeSocketsModule], a signed-in app opening a shared list's live channel and pulling it reaches only the
 * fakes (`:testing:network-guard` would fail this test if anything looked up a real host).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class OfflineGraphTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var transport: HttpTransport

    @Inject lateinit var server: TestServer

    @Inject lateinit var socketFactory: RealtimeSocketFactory

    @Inject lateinit var sockets: FakeRealtimeSockets

    @Inject lateinit var config: SupabaseConfig

    // Through providers, so the session is stored before the auth client first reads it.
    @Inject lateinit var auths: Provider<AuthClient>

    @Inject lateinit var engines: Provider<SharedListSyncEngine>

    @Inject lateinit var store: SharedListStore

    @Inject lateinit var sessions: SessionStore

    @Inject @ApplicationScope
    lateinit var main: CoroutineScope

    private val list =
        ClearList(
            id = LIST,
            name = "Party",
            isSharedRemotely = true,
            sharedAccountScope = ACCOUNT,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = "owner",
        )

    @Before
    fun inject() {
        hilt.inject()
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
            check(System.currentTimeMillis() < deadline) { "Timed out; refused ${server.refused}, sent ${sockets.sent}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    @Test
    fun `the graph's server is offline and its realtime socket a fake`() {
        assertSame(server, transport)
        assertSame(sockets, socketFactory)
        // Still the production project's addresses: only the transport and the socket are replaced.
        assertEquals(SupabaseConfig.PRODUCTION, config)
    }

    @Test
    fun `a signed-in app opening a shared list's live channel and pulling it reaches only the fakes`() {
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT.uppercase())))
        runBlocking { store.saveList(list) }
        assertEquals(ACCOUNT, auths.get().accountScope)
        onMain { engines.get().configure() }

        onMain { engines.get().subscribe(list) }
        waitFor { sockets.sent.any { "phx_join" in it && "realtime:coop:$LIST" in it } }
        val socket = sockets.opened.single()
        assertTrue(socket, socket.startsWith(config.url.replace("https://", "wss://") + "/realtime/v1/websocket?"))
        // The channel's first pull asked the project for the list, and the offline server refused it.
        waitFor { server.refused.any { it.startsWith("GET ${config.url}/rest/v1/grocery_lists?") } }
    }

    private companion object {
        const val ACCOUNT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val LIST: UUID = UUID.fromString("00000000-0000-4000-8000-000000000001")
    }
}
