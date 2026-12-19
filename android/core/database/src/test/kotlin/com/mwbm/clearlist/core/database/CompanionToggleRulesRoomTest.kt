package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.featureslogic.ToggleRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * The repository's half of "companion writes obey the List Rules" (docs/widgets/DESIGN.md W11; iOS bug 1.54): over Room and the real
 * sync engine, a queued tick the rules refuse changes nothing, one that needs approval is ticked locally and sent as an in-app tick is
 * (so it shows as waiting at once), and an allowed one stands. Signed in as account A, an editor of the shared list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class CompanionToggleRulesRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now: Instant = T0.plusSeconds(3_600)
    private val other = "a0b1c2d3-e4f5-4a6b-8c7d-9e0f1a2b3c4d"

    @After
    fun close() {
        opened.forEach { it.close() }
    }

    private class World(
        val store: RoomListStore,
        val repository: ListRepository,
        val engine: SharedListSyncEngine,
    )

    private suspend fun TestScope.world(
        rules: ListRules,
        item: ListItem,
    ): Pair<World, ClearList> {
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        val list =
            ClearList(
                id = id(1),
                name = "Chores",
                isSharedRemotely = true,
                sharedAccountScope = ACCOUNT_A,
                shareRole = ShareRole.EDITOR,
                rules = rules,
                createdAt = T0,
                updatedAt = T0,
            )
        store.insertList(list, listOf(item))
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
        return World(store, ListRepository(store, engine, auth, clock = { now }), engine) to list
    }

    private fun milk(addedBy: String) = ListItem(id = id(10), name = "Milk", addedByUserId = addedBy, createdAt = T0)

    private fun tick(checked: Boolean) = ToggleRequest(id(1).toString(), id(10).toString(), checked, now)

    @Test
    fun `a tick the rules refuse changes nothing`() =
        runTest {
            val (w, list) = world(ListRules(membersTick = false), milk(other))
            assertNull(w.repository.applyCompanionToggle(list, tick(true)))
            assertFalse(
                w.store
                    .items(list.key)
                    .single()
                    .isChecked,
            )
            assertTrue(
                w.engine.optimisticPendingTickIds.value
                    .isEmpty(),
            )
        }

    @Test
    fun `a tick under approval shows as waiting at once`() =
        runTest {
            val (w, list) = world(ListRules(tickApproval = true), milk(other))
            val (before, after) = checkNotNull(w.repository.applyCompanionToggle(list, tick(true)))
            assertFalse(before.isChecked)
            assertTrue(after.isChecked)
            assertEquals(setOf(id(10)), w.engine.optimisticPendingTickIds.value)
        }

    @Test
    fun `an allowed tick stands and shows no waiting`() =
        runTest {
            val (w, list) = world(ListRules(), milk(other))
            assertTrue(checkNotNull(w.repository.applyCompanionToggle(list, tick(true))).second.isChecked)
            assertTrue(
                w.engine.optimisticPendingTickIds.value
                    .isEmpty(),
            )
        }

    @Test
    fun `an untick the rules refuse leaves the item ticked`() =
        runTest {
            val (w, list) = world(ListRules(membersTick = false), milk(other).copy(isChecked = true, checkedAt = T0))
            assertNull(w.repository.applyCompanionToggle(list, tick(false)))
            assertTrue(
                w.store
                    .items(list.key)
                    .single()
                    .isChecked,
            )
        }
}
