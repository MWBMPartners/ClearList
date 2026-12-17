package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AccountLease
import com.mwbm.clearlist.core.network.AccountOperation
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * Ports of iOS `SharedItemDeleteTests`' lease cases (SharedItemDeleteTests.swift:751-790, IOS-S06's `leased` and
 * `validatedLease`): an entry point called with no enclosing lease, as the UI calls it, runs as the account generation
 * it was called in. Android's entry points bind the engine's configured lease ([AccountOperation] in `withLease`), which
 * is the account's current one while the engine is configured for it. The real auth client, PostgREST client and
 * backend over a scripted project, so [com.mwbm.clearlist.core.network.AccountRequestGate] checks every request. The
 * rest of iOS's suite is ported elsewhere.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedItemDeleteLeasePortTest {
    /** The Supabase project, answered by path below `/rest/v1/`; it logs each request and the lease it ran under. */
    private class Project : HttpTransport {
        val sent = mutableListOf<String>()
        val leases = mutableListOf<AccountLease?>()
        var offline = false

        /** The next request to this path waits, its reply on the way, until [held] completes. */
        var holdNext: String? = null
        var held: CompletableDeferred<Unit>? = null

        override suspend fun send(
            request: Request,
            timeout: Duration,
        ): HttpResponse {
            val path = request.url.encodedPath.removePrefix("/rest/v1/")
            sent += "${request.method} $path"
            leases += currentCoroutineContext()[AccountOperation]?.lease
            if (offline) throw IOException("offline")
            if (path == holdNext) {
                holdNext = null
                CompletableDeferred<Unit>().also { held = it }.await()
            }
            return when {
                path == "rpc/accept_invite" -> HttpResponse(200, """{"success":false,"error":"This invite has expired"}""")
                // A server without the membership RPCs (the probe the first members call makes, once per session).
                path == "rpc/clearlist_list_members" -> HttpResponse(404, """{"code":"PGRST202","message":"not found"}""")
                request.method == "DELETE" -> HttpResponse(204, "")
                else -> HttpResponse(200, "[]")
            }
        }
    }

    private class App(
        val project: Project,
        val auth: AuthClient,
        val engine: SharedListSyncEngine,
    )

    /** Signed in as user A, the engine configured (its start-up reads fail offline, so nothing is cached). */
    private suspend fun TestScope.app(seed: InMemoryStore.() -> Unit = {}): App {
        val project = Project()
        val config = SupabaseConfig("https://example.invalid", "anon")
        val auth =
            AuthClient(config, project, InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")), backgroundScope)
        val rest = SupabaseRest(config, auth, InMemoryInviteTokenStore())
        val backend = SupabaseSharedListBackend(rest, SupabaseRpc(config, auth, rest))
        val engine = SharedListSyncEngine(auth, backend, InMemoryStore().apply(seed), InMemoryPreferenceStore(), backgroundScope)
        project.offline = true
        engine.configure()
        runCurrent()
        project.offline = false
        project.sent.clear()
        project.leases.clear()
        return App(project, auth, engine)
    }

    /**
     * iOS: started with no enclosing lease, `joinList` binds the account's current lease; its profile read is in flight
     * when the account moves on, so the lease it holds is superseded and the invite is never accepted (it would be
     * accepted for the next account).
     */
    @Test
    fun `a call from the UI holds the lease of its account generation`() =
        runTest {
            val app = app()
            assertNull(currentCoroutineContext()[AccountOperation])
            app.project.holdNext = "clearlist_profiles"

            val join = async { runCatching { app.engine.joinList("token") } }
            runCurrent()
            val held = assertNotNull(app.project.held, "the profile read is in flight")
            app.auth.startNewAccountGenerationForTesting()
            held.complete(Unit)

            assertIs<CancellationException>(join.await().exceptionOrNull(), "joinList went on under a superseded lease")
            runCurrent()
            assertEquals(listOf("GET clearlist_profiles"), app.project.sent)
            assertEquals(0, app.project.sent.count { it == "POST rpc/accept_invite" })
        }

    /**
     * iOS: with no enclosing lease, a leased entry point's requests carry the lease the account has at the call (its
     * example is `refreshMembers`). Android's `refreshMembers` takes no lease of its own: on its own its one request is
     * held to the lease the account had when the request started ([SupabaseRest.request]), and the engine checks it is
     * still current before using the reply. So this calls `removeMember`, an entry point that binds the lease, whose
     * second request is `refreshMembers`' own read of the members.
     */
    @Test
    fun `an unleased entry point's requests carry the account's current lease`() =
        runTest {
            val list =
                ClearList(
                    name = "Groceries",
                    isSharedRemotely = true,
                    sharedAccountScope = "user-a",
                    shareRole = ShareRole.OWNER,
                    shareOwnerId = "user-a",
                )
            val app = app { put(list) }
            assertNull(currentCoroutineContext()[AccountOperation])
            val expected = app.auth.accountLease

            app.engine.removeMember(ListShareMember("m-sam", list.id.toString(), "user-b", "editor", "Sam"), list.id)

            // The probe, the DELETE, the members' read, and (this owner is on no row of it) the list's own row, which says whether it
            // is still theirs.
            assertEquals(
                listOf("POST rpc/clearlist_list_members", "DELETE list_shares", "GET list_shares", "GET grocery_lists"),
                app.project.sent,
            )
            assertEquals(listOf<AccountLease?>(expected, expected, expected, expected), app.project.leases)
            assertTrue(app.project.leases.all { it == app.auth.accountLease })
        }
}
