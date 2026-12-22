package com.mwbm.clearlist.feature.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.DinnerPlanWriter
import com.mwbm.clearlist.core.data.DinnerSaveError
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.DinnerDraft
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Review Project's save over the real Room store: together or not at all, on the phone and on a shared project. Made up. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class DinnerPlanWriterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val t0: Instant = Instant.parse("2026-12-01T09:00:00Z")
    private val clock = Clock.fixed(t0, ZoneOffset.UTC)
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    private val shared =
        ClearList(
            id = testId(30),
            name = "Supper",
            layout = ProjectLayout.PROJECT,
            projectType = ProjectType.DINNER_PARTY.raw,
            isSharedRemotely = true,
            sharedAccountScope = account,
            shareRole = ShareRole.OWNER,
            createdAt = t0,
            updatedAt = t0,
        )

    private val draft =
        DinnerDraft(
            currency = "GBP",
            title = "Supper",
            day = "2027-01-09",
            time = "19:00",
            budgetMinor = 4_000,
            dishes = listOf(DinnerDraft.Dish("n1", "Soup")),
            shopping = listOf(DinnerDraft.Buy("n2", "2 leeks", saved = false, priceMinor = 120)),
            jobs = listOf(DinnerDraft.Job("n3", "Make stock", daysBefore = 1, time = "18:00")),
        )

    private class Harness(
        val store: RoomListStore,
        val backend: FakeBackend,
        val engine: SharedListSyncEngine,
        val auth: AuthClient,
        val writer: DinnerPlanWriter,
        val failing: DinnerPlanWriter,
    ) {
        suspend fun lists() = store.activeLists(auth.accountScope).first()
    }

    @After
    fun tearDown() = opened.forEach { it.close() }

    private suspend fun TestScope.harness(vararg held: ClearList): Harness {
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase())),
                backgroundScope,
            )
        // Offline while the engine starts, so its first pull doesn't take the lists this server never had.
        val backend = FakeBackend().apply { offline = true }
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        engine.configure()
        testScheduler.runCurrent()
        backend.offline = false
        for (list in held) store.insertList(list)
        val zone = { ZoneId.of("Europe/London") }
        val remembered = RoomRememberedEmoji(db)
        return Harness(
            store,
            backend,
            engine,
            auth,
            DinnerPlanWriter(store, engine, auth, remembered, clock, zone),
            DinnerPlanWriter(store, engine, auth, remembered, clock, zone) { error("disk full") },
        )
    }

    private fun linkAdded() =
        { path: String ->
            when (path) {
                ProjectWire.ADD_PATH -> HttpResponse(200, """{"linkId":"${testId(99)}"}""")
                else -> HttpResponse(200, """{"canEdit":true,"links":[]}""")
            }
        }

    private suspend fun refused(save: suspend () -> Unit): String {
        try {
            save()
        } catch (e: DinnerSaveError) {
            return e.message.orEmpty()
        }
        throw AssertionError("saved")
    }

    @Test
    fun `a new dinner party is saved together and reads back`() =
        runTest {
            val h = harness()
            val saved = h.writer.save(draft, DinnerDraft("GBP"), null, emptyList())

            val read = h.writer.draft(saved.project, "GBP")
            assertEquals("2027-01-09", read.day)
            assertEquals(4_000L, read.budgetMinor)
            assertEquals(listOf("Soup"), read.dishes.map { it.name })
            assertEquals(listOf(120L), read.shopping.map { it.priceMinor })
            assertEquals(1, read.jobs.single().daysBefore)
            assertEquals("18:00", read.jobs.single().time)
            assertEquals(2, h.lists().size)
        }

    @Test
    fun `a save that fails leaves nothing`() =
        runTest {
            val h = harness()
            refused { h.failing.save(draft, DinnerDraft("GBP"), null, emptyList()) }
            assertEquals(emptyList<ClearList>(), h.lists())
        }

    @Test
    fun `a view only project saves nothing`() =
        runTest {
            val viewed = shared.copy(shareRole = ShareRole.VIEWER)
            val h = harness(viewed)
            val message = refused { h.writer.save(draft, DinnerDraft("GBP"), viewed, emptyList()) }
            assertTrue(message, message.contains("only view"))
            assertEquals(1, h.lists().size)
            assertTrue(h.store.items(viewed.key).isEmpty())
        }

    @Test
    fun `on a shared project the new shopping list is linked first`() =
        runTest {
            val h = harness(shared)
            h.backend.projectReply = linkAdded()

            val saved = h.writer.save(draft, h.writer.draft(shared, "GBP"), shared, emptyList())

            assertNotNull(saved.notice)
            assertTrue(h.backend.projectCalls.any { it.first == ProjectWire.ADD_PATH })
            assertEquals(2, h.lists().size)
            assertEquals(2, h.store.items(shared.key).size)
        }

    @Test
    fun `a refused link saves nothing and drops the empty list`() =
        runTest {
            val h = harness(shared)
            h.backend.projectReply = { HttpResponse(400, """{"code":"P0001"}""") }

            val message = refused { h.writer.save(draft, h.writer.draft(shared, "GBP"), shared, emptyList()) }

            assertTrue(message, message.startsWith("Nothing was saved."))
            assertEquals(listOf(shared.id), h.lists().map { it.id })
            assertTrue(h.store.items(shared.key).isEmpty())
        }

    @Test
    fun `a save that fails after the link takes the link back`() =
        runTest {
            val h = harness(shared)
            h.backend.projectReply = linkAdded()

            refused { h.failing.save(draft, h.writer.draft(shared, "GBP"), shared, emptyList()) }

            assertTrue(h.backend.projectCalls.any { it.first == ProjectWire.REMOVE_PATH })
            assertEquals(listOf(shared.id), h.lists().map { it.id })
            assertTrue(h.store.items(shared.key).isEmpty())
        }
}
