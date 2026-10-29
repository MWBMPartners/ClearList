package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.network.AccountDeletionAttempt
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DisplayNames
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.NetworkErrorText
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings ▸ Account's display name and Sign Out (iOS `SettingsView`, ViewsSettingsView.swift:171-189, :262-369) over
 * the real auth client, engine and list alerts, against the engine's scripted server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsAccountTest {
    private val backend = FakeBackend()
    private val user = "6F1C2B9E-0A4D-4C55-9B1E-2F3A4B5C6D7E"

    /** The push-device calls, each with whether the account was still signed in when it was made. */
    private val unregistered = mutableListOf<Pair<String, Boolean>>()

    private class Harness(
        val auth: AuthClient,
        val engine: SharedListSyncEngine,
        val alerts: ListAlerts,
        val account: SettingsAccount,
    )

    private suspend fun TestScope.harness(deletion: AccountDeletionAttempt? = null): Harness {
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, user), deletion),
                backgroundScope,
            )
        val host =
            object : ListAlertsHost {
                override val isAuthenticated get() = auth.isAuthenticated
                override val accountScope get() = auth.accountScope

                override suspend fun notifyList(
                    listId: UUID,
                    kind: ListAlertKind,
                    itemIds: List<UUID>,
                ) = NotifyReply(200, "{}")

                override suspend fun registerPushDevice(
                    token: String,
                    environment: String,
                    platform: PushPlatform,
                ) = Unit

                override suspend fun unregisterPushDevice(token: String) {
                    unregistered += token to auth.isAuthenticated
                }

                override fun hasUnsentItems(listId: UUID) = false
            }
        val alerts = ListAlerts(InMemoryPreferenceStore(), host, backgroundScope)
        val engine = SharedListSyncEngine(auth, backend, InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
        engine.configure()
        runCurrent()
        return Harness(auth, engine, alerts, SettingsAccount(auth, engine, alerts, backgroundScope))
    }

    @Test
    fun `Sign Out stops this phone's alerts while still signed in, then signs out`() =
        runTest {
            val app = harness()
            app.alerts.didRegister("fcm-token")
            runCurrent()
            assertTrue(app.account.account.value.isAuthenticated)

            val outcome = app.account.signOut()
            runCurrent()
            assertNull(outcome.await())
            assertEquals(listOf("fcm-token" to true), unregistered, "the device is forgotten before the session goes")
            assertFalse(app.auth.isAuthenticated)
            assertFalse(app.account.account.value.isAuthenticated)
        }

    @Test
    fun `a deletion still pending keeps the account signed in and says why`() =
        runTest {
            val scope = user.lowercase()
            val app = harness(deletion = AccountDeletionAttempt(scope, "jwt", "code", "id-token", "nonce"))
            assertTrue(app.account.hasPendingAccountDeletion)

            val outcome = app.account.signOut()
            runCurrent()
            assertEquals(
                "Account deletion is in progress. Retry deletion before signing out or changing accounts; your personal data remains available.",
                outcome.await(),
            )
            assertTrue(app.auth.isAuthenticated)
        }

    @Test
    fun `the saved name is the profile's, and a new one is saved trimmed and used from then on`() =
        runTest {
            backend.displayName = "Sam"
            val app = harness()
            assertEquals("Sam", app.account.loadDisplayName())
            assertEquals("Sam", app.account.savedDisplayName)

            val outcome = app.account.saveDisplayName("  Sam Jones \n")
            runCurrent()
            assertNull(outcome.await())
            assertEquals(listOf("Sam Jones"), backend.savedNames)
            assertEquals("Sam Jones", app.account.savedDisplayName)
            assertEquals("Sam Jones", app.engine.myName)
        }

    @Test
    fun `a name the server would refuse, or no connection, comes back in iOS's words and nothing is saved`() =
        runTest {
            val app = harness()
            val tooLong = app.account.saveDisplayName("x".repeat(DisplayNames.MAX_LENGTH + 1))
            runCurrent()
            assertEquals(DisplayNames.RULE, tooLong.await())

            backend.failAt = "setName"
            val failed = app.account.saveDisplayName("Sam")
            runCurrent()
            assertEquals(NetworkErrorText.CONNECTION_LOST, failed.await())
            assertTrue(backend.savedNames.isEmpty())
        }

    @Test
    fun `a save carries on when the Settings screen that asked for it goes`() =
        runTest {
            val app = harness()
            val gate = CompletableDeferred<Unit>()
            backend.setNameGate = gate
            val screen = launch { app.account.saveDisplayName("Sam Jones").await() }
            runCurrent()
            screen.cancel()
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("Sam Jones"), backend.savedNames)
            assertEquals("Sam Jones", app.account.savedDisplayName)
        }
}
