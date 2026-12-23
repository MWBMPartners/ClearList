package com.mwbm.clearlist.feature.groups

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.GroupText
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/** The group page's view model over the real Room store and sync engine: each list's open count, and the group's feed. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class GroupViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val t0 = Instant.parse("2026-10-28T09:00:00Z")

    private val holiday =
        ClearList(id = UUID(0, 1), name = "Holiday", layout = GroupLayout.GROUP, createdAt = t0, updatedAt = t0)
    private val packing =
        ClearList(id = UUID(0, 2), name = "Packing", groupId = holiday.id, listType = ListType.GENERAL, createdAt = t0, updatedAt = t0)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    private class Page(
        val vm: GroupViewModel,
        val engine: SharedListSyncEngine,
    )

    private suspend fun TestScope.page(
        group: ClearList = holiday,
        lists: Map<ClearList, List<ListItem>> = emptyMap(),
    ): Page {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        store.insertList(group, emptyList())
        lists.forEach { (list, items) -> store.insertList(list, items) }
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase())),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        engine.configure()
        runCurrent()
        val repository = ListRepository(store, engine, auth, clock = { t0 })
        val vm = GroupViewModel(group.id, store, auth, GroupRepository(store, repository, engine), repository, engine)
        runCurrent()
        return Page(vm, engine)
    }

    private fun item(
        n: Long,
        checked: Boolean = false,
        same: UUID? = null,
        crossedOut: Boolean = false,
    ) = ListItem(
        id = UUID(1, n),
        name = "Thing $n",
        isChecked = checked,
        sameItemId = same,
        crossedOutAt = t0.takeIf { crossedOut },
        createdAt = t0,
    )

    @Test
    fun `each list says what is still open, a linked thing once`() =
        runTest {
            val items =
                listOf(
                    item(1),
                    item(2, checked = true),
                    item(3, crossedOut = true),
                    item(4),
                    // Item 4 again, on the same list.
                    item(5, same = UUID(1, 4)),
                )
            val page = page(lists = mapOf(packing to items))
            assertEquals(
                listOf(2),
                page.vm.state.value
                    ?.page
                    ?.lists
                    ?.map { it.remaining },
            )
        }

    /** Holiday, shared by its owner, as the server has it too. */
    private fun sharedHoliday(): ClearList {
        val shared =
            holiday.copy(isSharedRemotely = true, sharedAccountScope = account, shareRole = ShareRole.OWNER, shareOwnerId = account)
        backend.members = listOf(ListShareMember("m-1", holiday.id.toString(), account, "owner", "Sam"))
        backend.remoteLists[holiday.id] =
            RemoteList(
                holiday.id.toString(),
                account,
                holiday.name,
                holiday.emoji,
                holiday.listType.raw,
                holiday.accentColorHex,
                updatedAt = "2026-10-28T09:00:00+00:00",
                layout = holiday.layout,
            )
        return shared
    }

    private fun row(
        id: String,
        name: String,
    ) = ListActivityRow(id, "u-2", "Alex", "added", name, "🧴", "2026-10-28T08:00:00+00:00")

    @Test
    fun `a shared group's feed is read as the page opens, and again when refreshed`() =
        runTest {
            val shared = sharedHoliday()
            backend.activityRows = listOf(row("a-1", "Sunscreen"))
            val page = page(shared)
            assertEquals(1, page.vm.activity.value.size)

            backend.activityRows = listOf(row("a-2", "Passport"), row("a-1", "Sunscreen"))
            page.engine.refreshActivity(holiday.id)
            runCurrent()
            assertEquals(2, page.vm.activity.value.size)
            assertEquals(
                page.vm.activity.value,
                backend.activityRows.mapNotNull { ActivityEntry.from(it) },
            )
        }

    @Test
    fun `a refused change says why until the next one`() =
        runTest {
            val group = sharedHoliday()
            val page = page(group, mapOf(packing.copy(sharedAccountScope = account) to emptyList()))

            fun state() = checkNotNull(page.vm.state.value).page
            assertNull(state().problem)
            // The stand-in server takes no group calls.
            page.vm.removeList(packing.id)
            runCurrent()
            assertEquals(GroupText.OFFLINE, state().problem)
            assertEquals(listOf(packing.id), state().lists.map { it.id })
            page.vm.addLists(emptySet())
            runCurrent()
            assertNull(state().problem)
        }

    @Test
    fun `a personal group asks for no feed`() =
        runTest {
            val page = page()
            assertEquals(emptyList<ActivityEntry>(), page.vm.activity.value)
            assertEquals(0, backend.calls.count { it == "activity" })
        }
}
