package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * Personal groups over Room (docs/groups/DESIGN.md §2.4, §5.2: "personal groups: a local change"): creating a group, putting lists
 * in it so they start by following its rules, moving them out so they keep what they had, and the two ways to delete a group
 * (D17). Nothing here reaches a server: a personal group goes in the next backup.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class GroupRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now: Instant = T0.plusSeconds(3_600)
    private val groceries = ClearList(id = id(2), name = "Groceries", createdAt = T0, updatedAt = T0)
    private val chores = ClearList(id = id(3), name = "Chores", createdAt = T0, updatedAt = T0)
    private val milk = ListItem(id = id(10), name = "Milk", sortOrder = 0, createdAt = T0)

    private class App(
        val store: RoomListStore,
        val lists: ListRepository,
        val groups: GroupRepository,
    )

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    private suspend fun TestScope.start(): App {
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        store.insertList(groceries, listOf(milk))
        store.insertList(chores, emptyList())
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
        val lists = ListRepository(store, engine, auth, clock = { now })
        return App(store, lists, GroupRepository(store, lists, engine))
    }

    @Test
    fun `a new group is a top-level personal list with the group layout and no items`() =
        runTest {
            val app = start()
            val group = app.groups.createGroup("  Holiday  ", "🏖️")!!
            runCurrent()
            val stored = app.store.list(group.key)!!
            assertEquals("Holiday", stored.name)
            assertEquals(GroupLayout.GROUP, stored.layout)
            assertTrue(stored.isGroup)
            assertNull(stored.parentListId)
            assertFalse(stored.isSharedRemotely)
            assertTrue(app.store.items(group.key).isEmpty())
            assertNull("a blank name makes no group", app.groups.createGroup("   ", "x"))
        }

    @Test
    fun `a list put in a group starts by following the group's rules and stays out of the server`() =
        runTest {
            val app = start()
            val group = app.groups.createGroup("Chores", "🧹")!!
            runCurrent()
            assertNull(app.groups.addList(group, groceries))
            runCurrent()
            val inside = app.store.list(groceries.key)!!
            assertEquals(group.id, inside.groupId)
            assertTrue(inside.rulesFollowGroup)
            assertEquals(group.rules, inside.rules)
            assertEquals("its items are untouched", listOf("Milk"), app.store.items(inside.key).map { it.name })
            assertEquals(listOf(inside.id), app.groups.listsIn(group, app.store.activeLists(PERSONAL_SCOPE).first()).map { it.id })
            assertTrue(backend.calls.toString(), backend.calls.none { it == "group" || it == "list" })
        }

    @Test
    fun `taking a list out of a group keeps it and its current rules`() =
        runTest {
            val app = start()
            val group = app.groups.createGroup("G", "x")!!
            runCurrent()
            app.groups.addList(group, groceries)
            app.lists.editList(app.store.list(groceries.key)!!) { it.copy(rules = ListRules.CHORES, rulesFollowGroup = false) }
            assertNull(app.groups.removeList(app.store.list(groceries.key)!!))
            runCurrent()
            val out = app.store.list(groceries.key)!!
            assertNull(out.groupId)
            assertEquals("a list that leaves keeps its effective rules as its own", ListRules.CHORES, out.rules)
            assertEquals(listOf("Milk"), app.store.items(out.key).map { it.name })
        }

    @Test
    fun `deleting a group can keep its lists or delete them`() =
        runTest {
            val app = start()
            val keep = app.groups.createGroup("Keep", "x")!!
            val all = app.groups.createGroup("All", "x")!!
            runCurrent()
            app.groups.addList(keep, groceries)
            app.groups.addList(all, chores)
            val kept = app.groups.listsIn(keep, app.store.activeLists(PERSONAL_SCOPE).first())
            val gone = app.groups.listsIn(all, app.store.activeLists(PERSONAL_SCOPE).first())
            app.groups.deleteGroup(keep, kept, keepLists = true)
            app.groups.deleteGroup(all, gone, keepLists = false)
            runCurrent()
            assertNull("the group is gone", app.store.list(keep.key))
            assertNotNull("its list survives as a top-level list", app.store.list(groceries.key))
            assertNull(app.store.list(groceries.key)!!.groupId)
            assertNull(app.store.list(all.key))
            assertNull("Delete group and its lists", app.store.list(chores.key))
        }
}
