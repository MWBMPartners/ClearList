package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListScheduleResets
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Recurring lists' resets on Room with the real repository and engine (iOS `NotificationService.reconcile(in:)`,
 * ServicesNotificationService.swift, and `ClearList.resetForNewCycle(due:now:)`, ModelsList.swift): the lists the store offers
 * as scheduled; a reset due since the last one unticks what was ticked before it (keeping the items and who
 * ticked nothing since), once per cycle; a shared list resets only on its owner's copy, its unticks sent to everyone as
 * `(is_checked, checked_by, checked_at)` with nothing in the feed; a member's copy only reminds. Ports ListAssignmentsTests'
 * recurring-reset cases on Android's store (J2 ported them on the pure rules).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListScheduleResetsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()

    /** Wednesday 28 October 2026, 21:00 UTC: Monday's 20:00 reset has passed since the last one on Sunday. */
    private var now: Instant = Instant.parse("2026-10-28T21:00:00Z")
    private var zone: ZoneId = ZoneOffset.UTC

    private val weekly =
        ClearList(
            id = id(1),
            name = "Chores",
            recurrence = RecurrenceFrequency.WEEKLY,
            recurrenceWeekday = 2,
            recurrenceHour = 20,
            lastResetAt = Instant.parse("2026-10-25T12:00:00Z"),
            createdAt = T0,
            updatedAt = T0,
        )
    private val tickedBefore =
        ListItem(id = id(10), name = "Hoover", isChecked = true, checkedAt = Instant.parse("2026-10-26T09:00:00Z"), sortOrder = 0)
    private val tickedSince =
        ListItem(
            id = id(11),
            name = "Bins",
            isChecked = true,
            checkedAt = Instant.parse("2026-10-27T09:00:00Z"),
            checkedBy = "Sam",
            sortOrder = 1,
        )
    private val open = ListItem(id = id(12), name = "Dust", sortOrder = 2)

    private class App(
        val store: RoomListStore,
        val repository: ListRepository,
        val resets: ListScheduleResets,
        val engine: SharedListSyncEngine,
    )

    @After
    fun close() {
        opened.forEach { it.close() }
    }

    private suspend fun TestScope.start(seed: suspend RoomListStore.() -> Unit): App {
        val db =
            inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
                .also { opened += it }
        val store = RoomListStore(db)
        store.seed()
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase())),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        val repository = ListRepository(store, engine, auth, clock = { now })
        val resets = ListScheduleResets(store::scheduledLists, { ACCOUNT_A }, repository, { now }, { zone })
        return App(store, repository, resets, engine)
    }

    @Test
    fun `the store offers the lists that recur or remind, not archived, with their items`() =
        runTest {
            val reminding = ClearList(id = id(2), name = "Party", reminderEnabled = true, createdAt = T0, updatedAt = T0)
            val archived = weekly.copy(id = id(3), name = "Old", isArchived = true)
            val plain = ClearList(id = id(4), name = "Plain", createdAt = T0, updatedAt = T0)
            val app =
                start {
                    insertList(weekly, listOf(tickedBefore, open))
                    insertList(reminding, emptyList())
                    insertList(archived, emptyList())
                    insertList(plain, emptyList())
                }
            val scheduled =
                app.store
                    .scheduledLists(ACCOUNT_A)
                    .first()
                    .associate { (list, items) -> list.name to items.map { it.name } }
            assertEquals(mapOf("Chores" to listOf("Hoover", "Dust"), "Party" to emptyList()), scheduled)
        }

    @Test
    fun `a reset due since the last one unticks what was ticked before it, once per cycle`() =
        runTest {
            val app = start { insertList(weekly, listOf(tickedBefore, tickedSince, open)) }
            assertEquals(1, app.resets.reconcile())
            runCurrent()
            val items = app.store.items(weekly.key).associateBy { it.name }
            assertFalse(items.getValue("Hoover").isChecked)
            assertNull(items.getValue("Hoover").checkedAt)
            // Ticked after Monday's reset: the new cycle's, kept.
            assertTrue(items.getValue("Bins").isChecked)
            assertEquals("Sam", items.getValue("Bins").checkedBy)
            val list = checkNotNull(app.store.list(weekly.key))
            assertEquals(now, list.lastResetAt)
            assertNull(list.completedAt)
            assertEquals(now, list.updatedAt)

            // Again at once, or later the same week: nothing more to reset.
            assertEquals(0, app.resets.reconcile())
            now = Instant.parse("2026-11-01T10:00:00Z")
            assertEquals(0, app.resets.reconcile())
            // The next Monday's has passed: the next cycle.
            now = Instant.parse("2026-11-02T20:00:00Z")
            assertEquals(1, app.resets.reconcile())
        }

    /**
     * The night the clocks go back (25 October 2026 in London: 01:30 BST, then 01:30 GMT an hour later): a daily 01:30 list
     * reset at the first 01:30 has nothing due at 01:40 GMT, past the second, so what was ticked between the two stays ticked
     * (iOS matches a repeated time at its first only; the old Android rule reset it again and unticked it).
     */
    @Test
    fun `a list reset at the first half past one of the fall-back night has nothing due after the second`() =
        runTest {
            zone = ZoneId.of("Europe/London")
            val first = Instant.parse("2026-10-25T00:30:00Z")
            val nightly =
                weekly.copy(
                    recurrence = RecurrenceFrequency.DAILY,
                    recurrenceWeekday = null,
                    recurrenceHour = 1,
                    recurrenceMinute = 30,
                    lastResetAt = first,
                )
            val between = tickedBefore.copy(checkedAt = Instant.parse("2026-10-25T00:50:00Z"))
            val app = start { insertList(nightly, listOf(between, open)) }
            now = Instant.parse("2026-10-25T01:40:00Z")

            assertEquals(0, app.resets.reconcile())
            runCurrent()

            val hoover = app.store.items(nightly.key).first { it.name == "Hoover" }
            assertTrue(hoover.isChecked)
            assertEquals(between.checkedAt, hoover.checkedAt)
            assertEquals(first, app.store.list(nightly.key)?.lastResetAt)
        }

    @Test
    fun `a list made after the last reset time waits for the next one`() =
        runTest {
            val fresh = weekly.copy(lastResetAt = null, createdAt = Instant.parse("2026-10-27T08:00:00Z"))
            val app = start { insertList(fresh, listOf(tickedBefore.copy(checkedAt = Instant.parse("2026-10-27T09:00:00Z")))) }
            assertEquals(0, app.resets.reconcile())
            assertTrue(
                app.store
                    .items(fresh.key)
                    .single()
                    .isChecked,
            )
        }

    @Test
    fun `the owner's copy of a shared list resets it for everyone, and a member's only reminds`() =
        runTest {
            val owned =
                weekly.copy(
                    isSharedRemotely = true,
                    sharedAccountScope = ACCOUNT_A,
                    shareRole = ShareRole.OWNER,
                    shareOwnerId = ACCOUNT_A,
                )
            val app = start { insertList(owned, listOf(tickedBefore.copy(checkedBy = "Jo"), open)) }
            backend.patches.clear()
            backend.activity.clear()
            assertEquals(1, app.resets.reconcile())
            advanceTimeBy(1_000)
            runCurrent()
            // Sent as iOS's save observer sends it: the tick's three columns together, nothing in the feed.
            val sent =
                backend.patches.filter { it.first == tickedBefore.id }.map { it.second } +
                    backend.upserted.filter { it["id"]?.jsonPrimitive?.content == tickedBefore.id.toString() }
            val row = sent.last()
            assertEquals(JsonPrimitive(false), row["is_checked"])
            assertTrue("checked_by" in row && "checked_at" in row)
            assertEquals(JsonNull, row["checked_by"])
            assertEquals(emptyList<Any>(), backend.activity)

            val membership = weekly.copy(id = id(5), isSharedRemotely = true, sharedAccountScope = ACCOUNT_A, shareRole = ShareRole.EDITOR)
            val member = start { insertList(membership, listOf(tickedBefore)) }
            assertEquals(0, member.resets.reconcile())
            assertNull(member.repository.resetForNewCycle(membership, now))
            assertTrue(
                member.store
                    .items(membership.key)
                    .single()
                    .isChecked,
            )
        }
}
