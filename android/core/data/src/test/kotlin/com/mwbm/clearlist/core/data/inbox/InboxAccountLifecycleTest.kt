package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryStore
import com.mwbm.clearlist.core.data.RecordingListAlertsHost
import com.mwbm.clearlist.core.data.SettingsAccount
import com.mwbm.clearlist.core.data.SharedListAccountTransitions
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AccountState
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInboxCaptureKeyStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.network.inbox.InboxApi
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import com.mwbm.clearlist.core.network.inbox.InboxFakeServer
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import java.util.UUID
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the Smart Inbox does as accounts come and go (iOS `InboxStore.start`, `foreground`, `willSignOut` and `forget`; S1-L7): a key is
 * registered when someone is signed in and after a 401, and an account that leaves, by any road, takes its outbox and key with it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InboxAccountLifecycleTest {
    private val roots = ArrayList<File>()
    private val user = "6F1C2B9E-0A4D-4C55-9B1E-2F3A4B5C6D7E"
    private val alice = user.lowercase()

    @AfterTest
    fun cleanUp() {
        roots.forEach { it.deleteRecursively() }
    }

    private class Rig(
        val server: InboxFakeServer,
        val keys: InMemoryInboxCaptureKeyStore,
        val flag: InboxCaptureKeyFlag,
        val outbox: InboxOutbox,
        val manager: InboxCaptureKeyManager,
        val drains: MutableList<String>,
    )

    private fun rig(): Rig {
        val server = InboxFakeServer()
        val keys = InMemoryInboxCaptureKeyStore()
        val prefs = InMemoryPreferenceStore()
        val flag = InboxCaptureKeyFlag(prefs)
        val outbox = InboxOutbox(createTempDirectory("inbox-life").toFile().also { roots.add(it) })
        val drains = ArrayList<String>()
        val manager = InboxCaptureKeyManager(InboxApi(server), keys, flag, { UUID.randomUUID() }, "Android", drain = { drains += it })
        return Rig(server, keys, flag, outbox, manager, drains)
    }

    private fun state(scope: String?) = AccountState(AccountLease(scope ?: "guest"), scope != null)

    @Test
    fun `signing in registers a key and drains, signing in again does not`() =
        runTest {
            val rig = rig()
            val account = MutableStateFlow(state(null))
            InboxAccountLifecycle(account, rig.manager, rig.outbox, backgroundScope).follow()
            runCurrent()
            assertEquals(0, rig.server.registrations)

            account.value = state("alice")
            waitUntil { rig.drains.isNotEmpty() }
            assertNotNull(rig.keys.load("alice"))
            assertEquals(listOf("alice"), rig.drains)

            account.value = state("alice").copy(lease = AccountLease("alice"))
            runCurrent()
            assertEquals(1, rig.server.registrations)
        }

    @Test
    fun `an account that leaves takes its outbox and key, and another account's stay`() =
        runTest {
            val rig = rig()
            rig.keys.save(InboxCaptureKey("k1", "s"), "alice")
            rig.keys.save(InboxCaptureKey("k2", "s"), "bob")
            rig.flag.set("alice")
            rig.outbox.enqueueText("alice's text", "alice", UUID.randomUUID())
            rig.outbox.enqueueText("bob's text", "bob", UUID.randomUUID())
            val account = MutableStateFlow(state("alice"))
            InboxAccountLifecycle(account, rig.manager, rig.outbox, backgroundScope).follow()
            runCurrent()

            // A forced sign-out: no revoke, the session is gone, but nothing of the account stays here.
            account.value = state(null)
            waitUntil { rig.keys.load("alice") == null }
            assertTrue(rig.outbox.items("alice").isEmpty())
            assertFalse(rig.flag.isFlagged("alice"))
            assertEquals(1, rig.outbox.items("bob").size)
            assertNotNull(rig.keys.load("bob"))
            assertTrue(rig.server.revoked.isEmpty())
        }

    // P1-L4: a previewed original must not outlive the account it showed.
    @Test
    fun `an account that leaves removes the previewed originals`() =
        runTest {
            val rig = rig()
            var originalsRemoved = 0
            val account = MutableStateFlow(state("alice"))
            InboxAccountLifecycle(account, rig.manager, rig.outbox, backgroundScope, removeOriginals = { originalsRemoved++ }).follow()
            runCurrent()
            assertEquals(0, originalsRemoved)
            account.value = state(null)
            waitUntil { originalsRemoved > 0 }
            assertEquals(1, originalsRemoved)
        }

    // P1-L3: sign-out, a forced sign-out and account deletion stop the account's uploads before they forget its local state.
    @Test
    fun `an account that leaves stops its uploads before its outbox goes`() =
        runTest {
            val rig = rig()
            val stopped = ArrayList<Pair<String, Int>>()
            rig.outbox.enqueueText("alice's text", "alice", UUID.randomUUID())
            val life =
                InboxAccountLifecycle(
                    MutableStateFlow(state("alice")),
                    rig.manager,
                    rig.outbox,
                    backgroundScope,
                    cancelUploads = { stopped += it to rig.outbox.items(it).size },
                )
            life.willSignOut("alice")
            life.forget("guest")
            assertEquals(listOf("alice" to 1), stopped)
        }

    @Test
    fun `signing out removes the previewed originals too`() =
        runTest {
            val rig = rig()
            var originalsRemoved = 0
            InboxAccountLifecycle(
                MutableStateFlow(state("alice")),
                rig.manager,
                rig.outbox,
                backgroundScope,
                removeOriginals = { originalsRemoved++ },
            ).willSignOut("alice")
            assertEquals(1, originalsRemoved)
        }

    @Test
    fun `a rejected key is replaced at once for the signed in account only`() =
        runTest {
            val rig = rig()
            rig.keys.save(InboxCaptureKey("old", "s"), "alice")
            rig.flag.set("alice")
            val account = MutableStateFlow(state("alice"))
            val life = InboxAccountLifecycle(account, rig.manager, rig.outbox, backgroundScope)
            life.keyRejected("bob")
            life.keyRejected("guest")
            runCurrent()
            assertEquals(0, rig.server.registrations)

            life.keyRejected("alice")
            waitUntil { rig.drains.isNotEmpty() }
            assertFalse(rig.flag.isFlagged("alice"))
            assertEquals(listOf("alice"), rig.drains)
        }

    @Test
    fun `signing out revokes the key then forgets the account`() =
        runTest {
            val rig = rig()
            val keyId = UUID.randomUUID().toString()
            rig.keys.save(InboxCaptureKey(keyId, "s"), "alice")
            rig.outbox.enqueueText("waiting", "alice", UUID.randomUUID())
            val life = InboxAccountLifecycle(MutableStateFlow(state("alice")), rig.manager, rig.outbox, backgroundScope)
            life.willSignOut("alice")
            assertEquals(listOf(keyId), rig.server.revoked)
            assertNull(rig.keys.load("alice"))
            assertTrue(rig.outbox.items("alice").isEmpty())
            // Guest has nothing to revoke or forget, and a second call is harmless.
            life.willSignOut("guest")
            life.forget("alice")
        }

    @Test
    fun `Sign Out revokes the capture key while still signed in`() =
        runTest {
            val rig = rig()
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    HttpTransport { _, _ -> HttpResponse(500, "") },
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, user)),
                    backgroundScope,
                )
            val keyId = UUID.randomUUID().toString()
            rig.keys.save(InboxCaptureKey(keyId, "s"), auth.accountScope)
            rig.outbox.enqueueText("waiting", auth.accountScope, UUID.randomUUID())
            var signedInAtRevoke: Boolean? = null
            rig.server.onCall = { if (it == "inbox_revoke_capture_key") signedInAtRevoke = auth.isAuthenticated }
            val engine = SharedListSyncEngine(auth, FakeBackend(), InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
            val alerts = ListAlerts(InMemoryPreferenceStore(), RecordingListAlertsHost(), backgroundScope)
            val life = InboxAccountLifecycle(auth.account, rig.manager, rig.outbox, backgroundScope)
            val settings = SettingsAccount(auth, engine, alerts, backgroundScope, life)

            val outcome = settings.signOut()
            waitUntil { outcome.isCompleted }
            assertNull(outcome.await())
            assertEquals(true, signedInAtRevoke, "revoked before the session went")
            assertEquals(listOf(keyId), rig.server.revoked)
            assertFalse(auth.isAuthenticated)
            assertNull(rig.keys.load(alice))
            assertTrue(rig.outbox.items(alice).isEmpty())
        }

    @Test
    fun `a deleted account's outbox and key go with its data`() =
        runTest {
            val rig = rig()
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    HttpTransport { _, _ -> HttpResponse(500, "") },
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, user)),
                    backgroundScope,
                )
            rig.keys.save(InboxCaptureKey("k", "s"), alice)
            rig.outbox.enqueueText("waiting", alice, UUID.randomUUID())
            rig.outbox.enqueueText("someone else's", "bob", UUID.randomUUID())
            val life = InboxAccountLifecycle(auth.account, rig.manager, rig.outbox, backgroundScope)
            val engine = SharedListSyncEngine(auth, FakeBackend(), InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
            engine.configure()
            runCurrent()
            SharedListAccountTransitions(backgroundScope, inbox = { life }) { engine }.removeDeletedAccountData(alice)
            assertNull(rig.keys.load(alice))
            assertTrue(rig.outbox.items(alice).isEmpty())
            assertEquals(1, rig.outbox.items("bob").size)
        }

    /** The key store and outbox are used on the IO dispatcher, so the test waits in real time. */
    private suspend fun TestScope.waitUntil(condition: () -> Boolean) {
        val limit = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            runCurrent()
            if (System.nanoTime() > limit) throw AssertionError("timed out")
            Thread.sleep(5)
        }
    }
}
