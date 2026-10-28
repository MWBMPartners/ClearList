package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Links that open the app and invites (iOS ClearlistApp.swift:185-205, ContentView.swift:661-723). */
@OptIn(ExperimentalCoroutinesApi::class)
class AppLinksTest {
    private val settings = InMemoryAppSettings()
    private val outgoing = OutgoingShare()
    private val backend = FakeBackend()
    private val store = InMemoryStore()
    private val imported = mutableListOf<DeepLink>()
    private val imports =
        object : LinkedItemImports {
            override suspend fun addItems(link: DeepLink.AddItems) {
                imported += link
            }

            override suspend fun importRecipe(link: DeepLink.Recipe) {
                imported += link
            }
        }

    private class App(
        val auth: AuthClient,
        val invites: InviteRedemption,
        val router: AppLinkRouter,
    )

    private fun TestScope.app(signedIn: Boolean): App {
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        val session = if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, "USER-A") else null
        val auth = AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
        val engine = SharedListSyncEngine(auth, backend, store, InMemoryPreferenceStore(), backgroundScope)
        val invites = InviteRedemption(auth, settings, engine, backgroundScope)
        return App(auth, invites, AppLinkRouter(settings, outgoing, invites, imports))
    }

    private val invite = "https://clearl1st.mwbm.io/join?token=abc123"

    @Test
    fun `on the sign-in screen an invite is kept quietly for after sign-in, and nothing else is`() =
        runTest {
            val app = app(signedIn = false)
            app.router.openOnSignIn("clearlist://list?id=L1")
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
            app.router.openOnSignIn("clearlist://joinList?token=t1")
            assertEquals("t1", settings[AppSetting.PENDING_INVITE_TOKEN])
            app.router.openOnSignIn(invite)
            assertEquals("abc123", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertNull(app.invites.notice.value)
        }

    @Test
    fun `a join while signed out waits for sign-in and says so`() =
        runTest {
            val app = app(signedIn = false)
            app.router.open(invite)
            assertEquals("abc123", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertEquals(JoinNotice.SignInToJoin, app.invites.notice.value)
            app.invites.dismissNotice()
            assertNull(app.invites.notice.value)
            // Still signed out at the next launch: it keeps waiting.
            app.invites.redeemPendingIfPossible()
            assertEquals("abc123", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `an invite this device is sending is not taken as a join`() =
        runTest {
            val app = app(signedIn = false)
            outgoing.suppress("abc123")
            app.router.open(invite)
            app.router.openOnSignIn(invite)
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertNull(app.invites.notice.value)
        }

    @Test
    fun `a widget link asks Home for its list, and item links go to their importers`() =
        runTest {
            val app = app(signedIn = false)
            app.router.open("clearlist://list?id=ABC")
            assertEquals("ABC", settings[AppSetting.OPEN_LIST_ID])
            app.router.open("clearlist://addItems?listId=L1&items=Milk,Eggs")
            app.router.open("clearlist://recipe?code=XYZ")
            app.router.open("clearlist://settings")
            assertEquals(listOf(DeepLink.AddItems("L1", listOf("Milk", "Eggs"), null), DeepLink.Recipe("XYZ")), imported)
        }

    @Test
    fun `signed in, a join opens the joined list`() =
        runTest {
            val app = app(signedIn = true)
            val listId = UUID.randomUUID()
            backend.acceptResult = AcceptInviteResult(success = true, role = "editor", listId = listId.toString(), listName = "Holiday")
            backend.remoteLists[listId] = RemoteList(listId.toString(), "user-b", "Holiday", "🧳", "packing", "#FF9500", updatedAt = "t")
            backend.members = listOf(ListShareMember("row-a", listId.toString(), "user-a", "editor"))
            app.router.open("clearlist://joinList?token=t1")
            runCurrent()
            assertEquals(listId.toString(), settings[AppSetting.OPEN_LIST_ID])
            assertTrue(store.lists.getValue(listId).isSharedRemotely)
            assertNull(app.invites.notice.value)
        }

    @Test
    fun `signed in, a refused join says why`() =
        runTest {
            val app = app(signedIn = true)
            backend.acceptResult = AcceptInviteResult(error = "This invite has expired")
            app.router.open(invite)
            runCurrent()
            assertEquals(JoinNotice.Failed("This invite has expired"), app.invites.notice.value)
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
        }

    @Test
    fun `an invite kept from before sign-in is redeemed once, at the next launch`() =
        runTest {
            val app = app(signedIn = true)
            settings.set(AppSetting.PENDING_INVITE_TOKEN, "t1")
            backend.acceptResult = AcceptInviteResult(error = "This invite has expired")
            app.invites.redeemPendingIfPossible()
            runCurrent()
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertEquals(1, backend.calls.count { it == "accept" })
            app.invites.redeemPendingIfPossible()
            runCurrent()
            assertEquals(1, backend.calls.count { it == "accept" })
        }

    @Test
    fun `the name prompt comes before the join`() =
        runTest {
            val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    offline,
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                    backgroundScope,
                )
            val engine = SharedListSyncEngine(auth, backend, store, InMemoryPreferenceStore(), backgroundScope)
            val order = mutableListOf<String>()
            val gate =
                DisplayNameGate { join ->
                    order += "prompt:${backend.calls.count { it == "accept" }}"
                    join()
                    order += "joined:${backend.calls.count { it == "accept" }}"
                }
            val invites = InviteRedemption(auth, settings, engine, backgroundScope, gate)
            invites.handleJoinToken("t1")
            runCurrent()
            assertEquals(listOf("prompt:0", "joined:1"), order)
        }
}
