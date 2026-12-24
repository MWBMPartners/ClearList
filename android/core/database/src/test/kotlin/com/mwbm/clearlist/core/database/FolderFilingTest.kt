package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.featureslogic.TripTreeEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * Folders (docs/groups/DESIGN.md D46): a list the server can't file by `group_id` is filed by `folderID`, on this device only.
 * The bug these pin: a shared list moved into a private folder sent `group_id`, was refused and jumped back out.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class FolderFilingTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val me = ACCOUNT_A.lowercase()
    private val now: Instant = T0.plusSeconds(3_600)

    private class App(
        val store: RoomListStore,
        val engine: SharedListSyncEngine,
        val groups: GroupRepository,
    )

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    private suspend fun TestScope.start(vararg lists: ClearList): App {
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        for (list in lists) store.insertList(list, emptyList())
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
        val repository = ListRepository(store, engine, auth, clock = { now })
        return App(store, engine, GroupRepository(store, repository, engine))
    }

    private fun shared(
        n: Int,
        role: ShareRole,
    ) = ClearList(
        id = id(n),
        name = "Costco",
        createdAt = T0,
        updatedAt = T0,
        isSharedRemotely = true,
        sharedAccountScope = me,
        shareRole = role,
        shareOwnerId = if (role == ShareRole.OWNER) me else ACCOUNT_B.lowercase(),
    )

    private suspend fun App.folder(name: String): ClearList = groups.createGroup(name, "📁")!!

    private suspend fun App.stored(list: ClearList): ClearList = store.copies(list.id).single()

    private suspend fun App.inside(folder: ClearList): List<String> =
        groups.listsIn(folder, store.activeLists(me).first()).map { it.id.toString() }

    private fun sentGroupIds(): List<String> =
        (backend.metadataPatches.map { it.second } + backend.listRows)
            .mapNotNull { row -> row["group_id"]?.takeIf { it != JsonNull }?.toString() }

    private suspend fun TestScope.movesAndStays(role: ShareRole) {
        val list = shared(2, role)
        val app = start(list)
        val folder = app.folder("Home")
        runCurrent()
        assertNull(app.groups.addList(folder, list))
        runCurrent()
        assertEquals(folder.id, app.stored(list).folderId)
        assertNull(app.stored(list).groupId)

        // The server's row has no group_id: the pull leaves the list where the person put it.
        backend.remoteLists[list.id] =
            RemoteList(
                id = list.id.toString(),
                userId = list.shareOwnerId!!,
                name = "Costco run",
                emoji = list.emoji,
                listType = "general",
                accentColorHex = list.accentColorHex,
                updatedAt = "2026-12-24T09:00:00+00:00",
            )
        backend.myShares = listOf(ListShareMember("m", list.id.toString(), me, role.raw))
        backend.members = backend.myShares
        app.engine.reconcileAllShared()
        runCurrent()

        assertEquals("the pull was applied", "Costco run", app.stored(list).name)
        assertEquals(folder.id, app.stored(list).folderId)
        assertEquals(listOf(list.id.toString()), app.inside(folder))
        assertTrue(sentGroupIds().toString(), sentGroupIds().isEmpty())
    }

    @Test
    fun `a list shared by its owner moved into a private folder sends no group_id and stays there`() =
        runTest { movesAndStays(ShareRole.OWNER) }

    @Test
    fun `a list someone else owns stays in a private folder, a view-only one too`() = runTest { movesAndStays(ShareRole.VIEWER) }

    @Test
    fun `a trip moved into a folder is held by folderID, and taking it out clears it`() =
        runTest {
            val trip = ClearList(id = id(2), name = "Rome", layout = TripLayout.ITINERARY, createdAt = T0, updatedAt = T0)
            val app = start(trip)
            val folder = app.folder("Holidays")
            runCurrent()
            assertNull(app.groups.addList(folder, trip))
            runCurrent()
            assertNull(app.stored(trip).groupId)
            assertEquals(folder.id, app.stored(trip).folderId)
            assertEquals(listOf(trip.id.toString()), app.inside(folder))
            assertNull(app.groups.removeList(app.stored(trip)))
            assertNull(app.stored(trip).folderId)
        }

    @Test
    fun `a list in a private folder that becomes a trip is held by folderID`() =
        runTest {
            val list = ClearList(id = id(2), name = "Rome", createdAt = T0, updatedAt = T0)
            val app = start(list)
            val folder = app.folder("Holidays")
            runCurrent()
            assertNull(app.groups.addList(folder, list))
            assertEquals(folder.id, app.stored(list).groupId)
            val trip = TripTreeEdits.makeTrip(app.stored(list))!!
            assertNull(trip.groupId)
            assertEquals(folder.id, trip.folderId)
        }

    @Test
    fun `a list in a private folder shared on its own goes up with no group_id and stays in the folder`() =
        runTest {
            val list = ClearList(id = id(2), name = "Packing", createdAt = T0, updatedAt = T0)
            val app = start(list)
            val folder = app.folder("Holidays")
            runCurrent()
            assertNull(app.groups.addList(folder, list))
            runCurrent()
            app.engine.shareList(list.id)
            runCurrent()
            assertTrue(sentGroupIds().toString(), sentGroupIds().isEmpty())
            assertNull(app.stored(list).groupId)
            assertEquals(folder.id, app.stored(list).folderId)
            assertEquals(listOf(list.id.toString()), app.inside(folder))
        }

    @Test
    fun `sharing a private folder gives group_id to the person's own lists and leaves trips for them alone`() =
        runTest {
            val trip = ClearList(id = id(3), name = "Rome", layout = TripLayout.ITINERARY, createdAt = T0, updatedAt = T0)
            val folderId = id(5)
            val list = ClearList(id = id(2), name = "Packing", folderId = folderId, createdAt = T0, updatedAt = T0)
            val app = start(trip.copy(folderId = folderId), list)
            app.store.insertList(ClearList(id = folderId, name = "Holidays", layout = "group", createdAt = T0, updatedAt = T0), emptyList())
            app.engine.shareGroup(folderId)
            runCurrent()
            assertEquals(folderId, app.stored(list).groupId)
            assertNull(app.stored(list).folderId)
            assertNull(app.stored(trip).groupId)
            assertEquals(folderId, app.stored(trip).folderId)
            assertEquals(2, app.inside(app.stored(ClearList(id = folderId, name = ""))).size)
        }

    @Test
    fun `deleting a folder and keeping its lists clears folderID`() =
        runTest {
            val list = shared(2, ShareRole.EDITOR)
            val app = start(list)
            val folder = app.folder("Home")
            runCurrent()
            app.groups.addList(folder, list)
            app.groups.deleteGroup(folder, app.groups.listsIn(folder, app.store.activeLists(me).first()), keepLists = true)
            runCurrent()
            assertNull(app.stored(list).folderId)
        }
}
