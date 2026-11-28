package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DisplayNames
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.NetworkErrorText
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The display-name prompt before sharing or joining (iOS `displayNamePrompt(before:)` and `DisplayNamePromptSheet`,
 * ViewsComponentsDisplayNamePrompt.swift:13-172) over the real engine and auth client, against the engine's scripted
 * server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DisplayNamePrompterTest {
    private val backend = FakeBackend().apply { displayName = null }
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val user = "6F1C2B9E-0A4D-4C55-9B1E-2F3A4B5C6D7E"

    private class Harness(
        val auth: AuthClient,
        val engine: SharedListSyncEngine,
        val prompter: DisplayNamePrompter,
    )

    private suspend fun TestScope.harness(
        signedIn: Boolean = true,
        auth: AuthClient? = null,
    ): Harness {
        val client =
            auth ?: AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, user) else null),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(client, backend, store, InMemoryPreferenceStore(), backgroundScope)
        engine.configure()
        runCurrent()
        backend.nameFetches = 0
        return Harness(client, engine, DisplayNamePrompter(client, engine, prefs, backgroundScope))
    }

    private fun asked(): Boolean = prefs.getString("clearlist.sharedSync.${user.lowercase()}.displayNamePrompted") == "true"

    @Test
    fun `a signed-in account without a name is asked first, and the share goes ahead once the name is saved`() =
        runTest {
            val app = harness()
            var shared = 0
            app.prompter.request { shared++ }
            runCurrent()
            val prompt = assertNotNull(app.prompter.prompt.value)
            assertEquals("", prompt.prefill)
            assertEquals(0, shared)
            assertTrue(asked(), "asked once per account, recorded as the prompt shows")

            app.prompter.save("  Sam Jones \n")
            assertTrue(
                app.prompter.prompt.value!!
                    .isSaving,
            )
            runCurrent()
            assertEquals(listOf("Sam Jones"), backend.savedNames)
            assertTrue(
                app.prompter.prompt.value!!
                    .isSaved,
            )
            assertEquals(0, shared, "the share waits for the sheet to go")
            app.prompter.dismissed()
            runCurrent()
            assertNull(app.prompter.prompt.value)
            assertEquals(1, shared)
            // The saved name is used from now on: presence, the feed and attribution.
            assertEquals("Sam Jones", app.engine.myDisplayNameIfLoaded)

            app.prompter.request { shared++ }
            runCurrent()
            assertNull(app.prompter.prompt.value)
            assertEquals(2, shared)
        }

    @Test
    fun `Cancel lets the action go ahead and the account is never asked again`() =
        runTest {
            val app = harness()
            var shared = 0
            app.prompter.request { shared++ }
            runCurrent()
            assertNotNull(app.prompter.prompt.value)
            app.prompter.dismissed()
            runCurrent()
            assertEquals(1, shared)
            assertTrue(backend.savedNames.isEmpty())

            app.prompter.request { shared++ }
            runCurrent()
            assertNull(app.prompter.prompt.value)
            assertEquals(2, shared)
            assertEquals(1, backend.nameFetches, "an account that was asked isn't read again")
        }

    @Test
    fun `a profile with a name, an unreadable profile, or nobody signed in asks nothing`() =
        runTest {
            backend.displayName = "Sam"
            val named = harness()
            var ran = 0
            named.prompter.request { ran++ }
            runCurrent()
            assertNull(named.prompter.prompt.value)
            assertEquals(1, ran)
            assertFalse(asked(), "only a prompt that shows counts as asked")

            backend.displayName = null
            backend.failAt = "fetchName"
            val unreadable = harness()
            unreadable.prompter.request { ran++ }
            runCurrent()
            assertNull(unreadable.prompter.prompt.value)
            assertEquals(2, ran)
            assertFalse(asked(), "\"no name\" is never assumed from a failed request")
            backend.failAt = null

            val signedOut = harness(signedIn = false)
            signedOut.prompter.request { ran++ }
            runCurrent()
            assertNull(signedOut.prompter.prompt.value)
            assertEquals(3, ran)
        }

    @Test
    fun `a blank name counts as none`() =
        runTest {
            backend.displayName = " \n"
            val app = harness()
            app.prompter.request {}
            runCurrent()
            assertNotNull(app.prompter.prompt.value)
        }

    @Test
    fun `the name the identity provider shared is offered, cut to sixty characters`() =
        runTest {
            val transport =
                HttpTransport { request, _ ->
                    if (request.url.encodedPath == "/auth/v1/token") {
                        HttpResponse(
                            200,
                            """{"access_token":"a","refresh_token":"r","expires_in":3600,"user":{"id":"$user"}}""",
                        )
                    } else {
                        HttpResponse(201, "")
                    }
                }
            val auth = AuthClient(SupabaseConfig("https://example.invalid", "anon"), transport, InMemorySessionStore(), backgroundScope)
            val long = "Bartholomew Montgomery-Fitzwilliam Featherstonehaugh-Cholmondeley"
            auth.signInWithIdToken(IdTokenProvider.GOOGLE, "id-token", "nonce", long)
            val app = harness(auth = auth)
            app.prompter.request {}
            runCurrent()
            val prompt = assertNotNull(app.prompter.prompt.value)
            assertEquals(long.take(DisplayNames.MAX_LENGTH), prompt.prefill)
        }

    @Test
    fun `a second tap while the profile is being read replaces the first`() =
        runTest {
            val app = harness()
            // Read from the server (nothing cached): named by then, so neither waits for a prompt.
            backend.displayName = "Sam"
            val gate = CompletableDeferred<Unit>()
            backend.fetchNameGate = gate
            val ran = mutableListOf<String>()
            app.prompter.request { ran += "first" }
            runCurrent()
            app.prompter.request { ran += "second" }
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("second"), ran)
        }

    @Test
    fun `an account change while the profile is read asks nothing`() =
        runTest {
            val app = harness()
            // The profile has no name, so a prompt would show if the read were trusted after the account went.
            backend.displayName = null
            val gate = CompletableDeferred<Unit>()
            backend.fetchNameGate = gate
            var ran = 0
            app.prompter.request { ran++ }
            runCurrent()

            app.auth.signOut()
            gate.complete(Unit)
            runCurrent()

            assertNull(app.prompter.prompt.value)
            assertFalse(asked(), "nothing is marked as asked for the account that left")
            assertEquals(null, app.prompter.prefillIfNeeded())
            assertEquals(1, ran, "the action itself still goes ahead")
        }

    @Test
    fun `switching to another account while the profile is read asks nothing for either`() =
        runTest {
            var switching = 0
            val other = "9F1C6A3E-0000-4000-8000-000000000001"
            val transport =
                HttpTransport { _, _ ->
                    when (switching++) {
                        0 -> HttpResponse(500, "")
                        1 ->
                            HttpResponse(
                                200,
                                """{"access_token":"a","refresh_token":"r","expires_in":3600,"user":{"id":"$other","email":"b@example.com"}}""",
                            )
                        else -> HttpResponse(201, "")
                    }
                }
            val client =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    transport,
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, user)),
                    backgroundScope,
                )
            val app = harness(auth = client)
            backend.displayName = null
            val gate = CompletableDeferred<Unit>()
            backend.fetchNameGate = gate
            var ran = 0
            app.prompter.request { ran++ }
            runCurrent()

            switching = 1
            client.signInWithIdToken(IdTokenProvider.GOOGLE, "id-token", "nonce")
            assertEquals(other.lowercase(), client.accountScope)
            gate.complete(Unit)
            runCurrent()

            assertNull(app.prompter.prompt.value)
            assertFalse(asked(), "the account that left was not marked as asked")
            assertFalse(
                prefs.getString("clearlist.sharedSync.${other.lowercase()}.displayNamePrompted") == "true",
                "the account that arrived was not marked as asked either",
            )
            assertEquals(1, ran)
        }

    @Test
    fun `a name the server would refuse stays on the prompt with the rule, until it is edited`() =
        runTest {
            val app = harness()
            app.prompter.request {}
            runCurrent()
            app.prompter.save("x".repeat(DisplayNames.MAX_LENGTH + 1))
            runCurrent()
            val refused = assertNotNull(app.prompter.prompt.value)
            assertEquals(DisplayNames.RULE, refused.error)
            assertFalse(refused.isSaving)
            assertFalse(refused.isSaved)
            assertTrue(backend.savedNames.isEmpty())
            app.prompter.edited()
            assertNull(
                app.prompter.prompt.value!!
                    .error,
            )
        }

    @Test
    fun `a save that fails shows iOS's wording and can be tried again`() =
        runTest {
            val app = harness()
            app.prompter.request {}
            runCurrent()
            backend.failAt = "setName"
            app.prompter.save("Sam")
            runCurrent()
            assertEquals(
                NetworkErrorText.CONNECTION_LOST,
                app.prompter.prompt.value!!
                    .error,
            )
            backend.failAt = null
            app.prompter.save("Sam")
            runCurrent()
            assertTrue(
                app.prompter.prompt.value!!
                    .isSaved,
            )
            assertEquals("Sam", app.engine.myDisplayNameIfLoaded)
        }

    @Test
    fun `a blank name isn't saved, and the prompt can't be dismissed while saving`() =
        runTest {
            val app = harness()
            var ran = 0
            app.prompter.request { ran++ }
            runCurrent()
            app.prompter.save("   ")
            assertFalse(
                app.prompter.prompt.value!!
                    .isSaving,
            )
            val gate = CompletableDeferred<Unit>()
            backend.setNameGate = gate
            app.prompter.save("Sam")
            runCurrent()
            app.prompter.dismissed()
            assertNotNull(app.prompter.prompt.value)
            assertEquals(0, ran)
            gate.complete(Unit)
            runCurrent()
            app.prompter.dismissed()
            runCurrent()
            assertEquals(1, ran)
        }

    @Test
    fun `a join from an invite waits for the prompt`() =
        runTest {
            val app = harness()
            val listId = UUID.fromString("00000000-0000-4000-8000-000000000001")
            backend.acceptResult = AcceptInviteResult(success = true, listId = listId.toString(), listName = "Party", role = "editor")
            val settings = InMemoryAppSettings()
            val invites = InviteRedemption(app.auth, settings, app.engine, backgroundScope, app.prompter)
            invites.handleJoinToken("abc123")
            runCurrent()
            assertNotNull(app.prompter.prompt.value)
            assertFalse("accept" in backend.calls)
            app.prompter.save("Sam")
            runCurrent()
            app.prompter.dismissed()
            runCurrent()
            assertTrue("accept" in backend.calls)
            assertEquals(listId.toString(), settings[AppSetting.OPEN_LIST_ID])
            assertNull(invites.notice.value)
        }
}
