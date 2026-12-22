package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.SharedPullCursor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Clock
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Account switches and account deletion (iOS `ServicesSupabaseManager` identity transition, `removeDeletedAccountData`). */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountTransitionTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private lateinit var engine: SharedListSyncEngine
    private val listA = ClearList(name = "A's", isSharedRemotely = true, sharedAccountScope = "user-a", shareRole = ShareRole.EDITOR)
    private val listB = ClearList(name = "B's", isSharedRemotely = true, sharedAccountScope = "user-b", shareRole = ShareRole.EDITOR)
    private val milk = ListItem(name = "Milk")
    private val bread = ListItem(name = "Bread")

    private fun TestScope.auth(): AuthClient {
        // Signing in as B: the token exchange, then the profile upsert.
        val transport =
            HttpTransport { request, _ ->
                if ("grant_type=id_token" in request.url.toString()) {
                    HttpResponse(200, """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"USER-B"}}""")
                } else {
                    HttpResponse(201, "")
                }
            }
        val transitions = SharedListAccountTransitions(backgroundScope) { engine }
        return AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            transport,
            InMemorySessionStore(SupabaseSession("a", "ra", 4_102_444_800, "USER-A")),
            backgroundScope,
            transitions,
        )
    }

    @Test
    fun `switching accounts saves A's queue, then works only on B's lists`() =
        runTest {
            store.put(listA, milk)
            store.put(listB, bread)
            val auth = auth()
            engine = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope)
            backend.offline = true
            engine.configure()
            runCurrent()
            val more = milk.copy(quantity = 3.0)
            store.put(listA, more)
            engine.pushItem(more, listA)
            runCurrent()
            assertTrue(engine.hasUnsentItems(listA.id))

            auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce")
            runCurrent()
            assertEquals("user-b", auth.accountScope)
            // A's edit is kept for A; B's engine starts clean and syncs only B's copy.
            assertTrue(prefs.getString("clearlist.coopQueue.user-a.itemJournal")!!.contains(milk.id.toString()))
            assertTrue(engine.pendingUpserts.isEmpty())
            backend.offline = false
            backend.calls.clear()
            engine.pushItem(more, listA)
            engine.pushItem(bread.copy(quantity = 2.0), listB)
            runCurrent()
            assertEquals(listOf("patch"), backend.requests())
            assertEquals(bread.id, backend.patches.single().first)
        }

    @Test
    fun `an account change forgets the list asked to open, so the next account doesn't open it`() =
        runTest {
            // iOS `prepareIdentityTransition` removes `clearlist.openListID` (ServicesSupabaseManager.swift:537).
            val settings = InMemoryAppSettings()
            val transport =
                HttpTransport { request, _ ->
                    if ("grant_type=id_token" in request.url.toString()) {
                        HttpResponse(200, """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"USER-B"}}""")
                    } else {
                        HttpResponse(201, "")
                    }
                }
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    transport,
                    InMemorySessionStore(SupabaseSession("a", "ra", 4_102_444_800, "USER-A")),
                    backgroundScope,
                    SharedListAccountTransitions(backgroundScope, settings = settings) { engine },
                )
            engine = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope)
            engine.configure()
            runCurrent()
            val asked = listA.id.toString()

            settings.set(AppSetting.OPEN_LIST_ID, asked)
            // V2's Home choices name the account's lists too.
            HomeFeedStore(settings, V2Switch(settings, isOffered = true), Clock.systemUTC()).change { it.recordOpen(asked, Instant.EPOCH) }
            auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce")
            runCurrent()
            assertEquals("user-b", auth.accountScope)
            assertEquals("", settings[AppSetting.HOME_FEED])
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])

            settings.set(AppSetting.OPEN_LIST_ID, asked)
            auth.signOut()
            runCurrent()
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
        }

    @Test
    fun `a deleted account's shared copies and bookkeeping leave this device`() =
        runTest {
            val personal = ClearList(name = "Mine", backupAccountScope = "user-a")
            store.put(listA, milk)
            store.put(listB, bread)
            store.put(personal)
            val auth = auth()
            engine = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope)
            backend.offline = true
            engine.configure()
            runCurrent()
            engine.pushItem(milk.copy(quantity = 4.0), listA)
            runCurrent()
            SharedPullCursor(prefs, "user-a").advance(listA.id, Instant.parse("2026-10-27T12:00:00Z"))
            prefs.putString(PersonalBackup.ledgerKey("user-a"), "{}")
            prefs.putString("clearlist.backup.user-b.fingerprints", "{}")
            // Kept beside the account's lists (one stays on the phone), and beside someone else's.
            val viewKeys = listOf(listA.id, personal.id, listB.id).map { "clearlist.listDetails.$it" }
            viewKeys.forEach { prefs.putString(it, "{}") }

            engine.removeDeletedAccountData("user-a")
            runCurrent()
            assertNull(store.lists[listA.id])
            assertNull(store.item(milk.id))
            assertNotNull(store.lists[listB.id])
            assertNotNull(store.lists[personal.id])
            assertTrue(prefs.keys("clearlist.coopQueue.user-a.").isEmpty())
            assertTrue(prefs.keys("clearlist.sharedSync.user-a.").isEmpty())
            assertTrue(prefs.keys("clearlist.backup.user-a.").isEmpty())
            assertNotNull(prefs.getString("clearlist.backup.user-b.fingerprints"))
            // The in-memory store has no hook on deletion, as the Room stores do: the list that stays is the engine's to forget.
            assertEquals(listOf(true, false, true), viewKeys.map { prefs.getString(it) != null })
            assertTrue(engine.pendingUpserts.isEmpty())
        }

    @Test
    fun `deleting account A clears its AI consent and leaves account B's`() =
        runTest {
            val notice =
                object : AiScanNoticeStore {
                    val records = mutableMapOf<String, AiScanConsent>()

                    override fun record(scope: String) = records[scope]

                    override fun accept(scope: String) {
                        records[scope] = AiScanConsent(true, 1_798_000_000_000L, AiScanNotice.NOTICE_VERSION)
                    }

                    override fun forget(scope: String) {
                        records -= scope
                    }
                }
            notice.accept("user-a")
            notice.accept("user-b")
            val auth = auth()
            engine = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope)
            backend.offline = true
            engine.configure()
            runCurrent()
            SharedListAccountTransitions(backgroundScope, aiScanNotice = { notice }) { engine }
                .removeDeletedAccountData("user-a")
            assertNull(notice.record("user-a"))
            assertNotNull(notice.record("user-b"))
        }

    private fun TestScope.deletingAuth(reply: HttpResponse): AuthClient =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            { _, _ -> reply },
            InMemorySessionStore(SupabaseSession("a", "ra", 4_102_444_800, "USER-A")),
            backgroundScope,
            SharedListAccountTransitions(backgroundScope) { engine },
        )

    @Test
    fun `a confirmed account deletion removes the account's shared copies and signs out`() =
        runTest {
            store.put(listA, milk)
            store.put(listB, bread)
            val auth = deletingAuth(HttpResponse(200, """{"deleted":true}"""))
            engine = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope)
            backend.offline = true
            engine.configure()
            runCurrent()
            auth.deleteAccount("google-token", "raw-nonce-0123456789")
            runCurrent()
            assertNull(store.lists[listA.id])
            assertNotNull(store.lists[listB.id])
            assertEquals("guest", auth.accountScope)
        }

    @Test
    fun `a pending deletion stops the account's sync`() =
        runTest {
            store.put(listA, milk)
            val auth = deletingAuth(HttpResponse(502, """{"error":"Try again.","retryWithFreshAppleAuthorization":false}"""))
            engine = SharedListSyncEngine(auth, backend, store, prefs, backgroundScope)
            engine.configure()
            runCurrent()
            backend.calls.clear()
            engine.pushItem(milk.copy(quantity = 5.0), listA)
            assertFailsWith<com.mwbm.clearlist.core.network.SupabaseError.Http> {
                auth.deleteAccount("google-token", "raw-nonce-0123456789")
            }
            runCurrent()
            assertTrue(backend.requests().isEmpty(), backend.requests().toString())
            // Nothing is lost: the edit waits in the account's queue.
            assertNotNull(store.lists[listA.id])
            assertTrue(auth.hasPendingAccountDeletion)
        }

    @Test
    fun `account data is only ever removed for the account the engine serves`() =
        runTest {
            store.put(listB, bread)
            engine = SharedListSyncEngine(auth(), backend, store, prefs, backgroundScope)
            backend.offline = true
            engine.configure()
            assertFailsWith<CancellationException> { engine.removeDeletedAccountData("user-b") }
            assertNotNull(store.lists[listB.id])
        }
}
