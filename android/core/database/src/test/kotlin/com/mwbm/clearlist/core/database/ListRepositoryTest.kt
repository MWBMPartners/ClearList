package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ItemDeleteUndoFactory
import com.mwbm.clearlist.core.data.ListDeleterFactory
import com.mwbm.clearlist.core.data.ListLinkImports
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.Logged
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.RecipeFetch
import com.mwbm.clearlist.core.data.RecipeImports
import com.mwbm.clearlist.core.data.RecipeLinkImports
import com.mwbm.clearlist.core.data.RecipeLinkNotice
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SharedRecipes
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.ListTemplates
import com.mwbm.clearlist.core.featureslogic.ParsedRecipe
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.RecipePage
import com.mwbm.clearlist.core.network.RecipePageFetcher
import com.mwbm.clearlist.core.network.SharedRecipe
import com.mwbm.clearlist.core.network.SharedRecipeIngredient
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.UnknownHostException
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Every write a screen makes, through [ListRepository] over Room, with the real sync engine against its scripted
 * server: what each write sends (SYNC_SPEC §2.9), what it leaves on this device, and which copy it can reach.
 * Room and the engine run on the test scheduler, so `runCurrent()` lets every write and request finish.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()
    private var now: Instant = T0.plusSeconds(3_600)

    private val shared =
        ClearList(
            id = id(1),
            name = "Party",
            isSharedRemotely = true,
            sharedAccountScope = ACCOUNT_A,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = "owner",
            createdAt = T0,
            updatedAt = T0,
        )
    private val personal = ClearList(id = id(2), name = "Groceries", createdAt = T0, updatedAt = T0)
    private val milk = ListItem(id = id(10), name = "Milk", category = AisleCategory.DAIRY, sortOrder = 0, createdAt = T0)
    private val eggs = ListItem(id = id(11), name = "Eggs", sortOrder = 1, createdAt = T0)

    private inner class App(
        val db: ClearlistDatabase,
        val engine: SharedListSyncEngine,
        val prefs: InMemoryPreferenceStore,
        val scope: TestScope,
    ) {
        val store = RoomListStore(db)
        val repository = ListRepository(store, engine, auth, clock = { now })

        suspend fun list(list: ClearList) = store.list(list.key)

        suspend fun items(list: ClearList) = store.items(list.key)
    }

    private lateinit var auth: AuthClient

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    /**
     * Starts the app signed in as [account] (or signed out) over what [seed] stored, the engine configured offline
     * so the server says nothing until a test asks; then online, with the profile name loaded.
     */
    private suspend fun TestScope.start(
        account: String? = ACCOUNT_A,
        engineStore: (SharedListStore) -> SharedListStore = { it },
        seed: suspend RoomListStore.() -> Unit = {},
    ): App {
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        RoomListStore(db).seed()
        auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(account?.let { SupabaseSession("jwt", "r", 4_102_444_800, it.uppercase()) }),
                backgroundScope,
            )
        val prefs = InMemoryPreferenceStore()
        val engine = SharedListSyncEngine(auth, backend, engineStore(RoomSharedListStore(db)), prefs, backgroundScope)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        if (account != null) engine.loadMyDisplayName()
        backend.calls.clear()
        backend.pulls.clear()
        return App(db, engine, prefs, this)
    }

    private suspend fun RoomListStore.put(
        list: ClearList,
        vararg items: ListItem,
    ) = insertList(list, items.toList())

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content

    /**
     * The engine's own store, holding its next write of an item ([holdItem]) or a list ([holdList]) until [release]:
     * the engine has read the row and merged the server's copy into it, and a screen can write meanwhile.
     */
    private class HeldWrites(
        private val room: SharedListStore,
    ) : SharedListStore by room {
        var holdItem = false
        var holdList = false
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        private suspend fun hold() {
            held.complete(Unit)
            release.await()
        }

        override suspend fun saveItem(
            listId: UUID,
            item: ListItem,
            scope: String,
        ) {
            if (holdItem) {
                holdItem = false
                hold()
            }
            room.saveItem(listId, item, scope)
        }

        override suspend fun saveList(list: ClearList) {
            if (holdList) {
                holdList = false
                hold()
            }
            room.saveList(list)
        }
    }

    private fun serverList(
        list: ClearList,
        budget: Double? = null,
    ) = RemoteList(
        id = list.id.toString(),
        userId = "owner",
        name = list.name,
        emoji = list.emoji,
        listType = list.listType.raw,
        accentColorHex = list.accentColorHex,
        budget = budget,
        updatedAt = "2026-10-28T12:00:00+00:00",
    )

    private fun serverItem(
        item: ListItem,
        quantity: Double = item.quantity,
    ) = RemoteListItem(
        id = item.id.toString(),
        listId = shared.id.toString(),
        name = item.name,
        emoji = item.emoji,
        quantity = quantity,
        unit = item.unit,
        category = item.category.raw,
        sortOrder = item.sortOrder,
        isChecked = item.isChecked,
        updatedAt = "2026-10-28T12:00:00.000001+00:00",
        lastModifiedBy = "owner",
    )

    // A screen's write while the engine applies a server row (iOS does both on the main actor, one after the other)

    @Test
    fun `a tick made while the engine applies a pulled row is kept, and only the tick is sent`() =
        runTest {
            lateinit var held: HeldWrites
            val app = start(engineStore = { HeldWrites(it).also { held = it } }) { put(shared, milk) }
            // Someone else made it two pints.
            backend.remoteLists[shared.id] = serverList(shared)
            backend.remoteItems[shared.id] = listOf(serverItem(milk, quantity = 2.0))
            held.holdItem = true
            val pull = launch { app.engine.reconcile(shared.id) }
            runCurrent()
            assertTrue("The engine is about to write Milk back", held.held.isCompleted)

            val tick = async { app.repository.toggle(shared, milk.id) }
            runCurrent()
            held.release.complete(Unit)
            runCurrent()
            pull.join()
            assertTrue(tick.await()!!.isChecked)

            val stored = app.items(shared).single()
            assertTrue("The tick survives the pull", stored.isChecked)
            assertEquals("Sam", stored.checkedBy)
            assertEquals(2.0, stored.quantity, 0.0)
            val (patched, sent) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("is_checked", "checked_by", "checked_at"), sent.keys)
            assertEquals("true", sent.text("is_checked"))
            assertFalse(app.engine.hasUnsentItems(shared.id))
        }

    @Test
    fun `a rename made while the engine applies the pulled list row is kept, and only the name is sent`() =
        runTest {
            lateinit var held: HeldWrites
            val app = start(engineStore = { HeldWrites(it).also { held = it } }) { put(shared, milk) }
            // Someone else gave it a budget.
            backend.remoteLists[shared.id] = serverList(shared, budget = 25.0)
            backend.remoteItems[shared.id] = listOf(serverItem(milk))
            held.holdList = true
            val pull = launch { app.engine.reconcile(shared.id) }
            runCurrent()
            assertTrue("The engine is about to write the list back", held.held.isCompleted)

            val renamed = async { app.repository.rename(shared, "Picnic") }
            runCurrent()
            held.release.complete(Unit)
            runCurrent()
            pull.join()
            assertEquals("Picnic", renamed.await()?.name)

            val stored = checkNotNull(app.list(shared))
            assertEquals("Picnic", stored.name)
            assertEquals(25.0, stored.budget!!, 0.0)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE + SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            val (patched, sent) = backend.metadataPatches.single()
            assertEquals(shared.id, patched)
            assertEquals(mapOf("name" to "Picnic"), sent.mapValues { (it.value as JsonPrimitive).content })
        }

    // What each write sends

    @Test
    fun `an item added to a shared list goes at once, attributed, and the feed says added`() =
        runTest {
            val app = start { put(shared) }
            val cake = ListItem(id = id(12), name = "Cake", createdAt = now)

            val added = app.repository.addItem(shared, cake)
            runCurrent()

            assertEquals(cake, added)
            assertEquals(listOf("upsert"), backend.requests())
            assertEquals("Cake", backend.upserted.single().text("name"))
            assertEquals("Sam", backend.upserted.single().text("added_by"))
            assertEquals(listOf(Logged(ActivityAction.ADDED, "Cake")), backend.activity)
            assertEquals(listOf("Cake"), app.items(shared).map { it.name })
            // The list was updated (iOS `markAsUpdated`), which sends no metadata of its own.
            assertEquals(now, app.list(shared)?.updatedAt)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE + SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertTrue(backend.metadataPatches.isEmpty())
        }

    @Test
    fun `ticking sends the tick with who and when together, and unticking clears all three`() =
        runTest {
            val app = start { put(shared, milk) }

            val ticked = app.repository.toggle(shared, milk.id)
            runCurrent()

            assertTrue(ticked!!.isChecked)
            assertEquals("Sam", ticked.checkedBy)
            assertEquals(now, ticked.checkedAt)
            val (patched, tick) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("is_checked", "checked_by", "checked_at"), tick.keys)
            assertEquals("true", tick.text("is_checked"))
            assertEquals("Sam", tick.text("checked_by"))
            assertEquals(listOf(Logged(ActivityAction.CHECKED, "Milk")), backend.activity)

            app.repository.toggle(shared, milk.id)
            runCurrent()
            val untick = backend.patches.last().second
            assertEquals(setOf("is_checked", "checked_by", "checked_at"), untick.keys)
            assertEquals(JsonNull, untick["checked_by"])
            assertEquals(JsonNull, untick["checked_at"])
            assertEquals(ActivityAction.UNCHECKED, backend.activity.last().action)
            val stored = app.items(shared).single()
            assertFalse(stored.isChecked)
            assertNull(stored.checkedBy)
        }

    @Test
    fun `an edit waits out the pause and goes as a field patch, without a feed entry`() =
        runTest {
            val app = start { put(shared, milk) }

            app.repository.editItem(shared, milk.id) { it.copy(name = "Oat milk", notes = "Barista") }
            runCurrent()
            assertTrue(backend.requests().isEmpty())

            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertEquals(listOf("patch"), backend.requests())
            assertEquals(
                setOf("name", "notes"),
                backend.patches
                    .single()
                    .second.keys,
            )
            assertTrue(backend.activity.isEmpty())
            assertEquals("Oat milk", app.items(shared).single().name)
            // An item's details don't move the list on Home (iOS ItemDetailSheet leaves the list alone).
            assertEquals(T0, app.list(shared)?.updatedAt)
        }

    @Test
    fun `a chip's bump goes at once with the new quantity only`() =
        runTest {
            val app = start { put(shared, milk) }

            assertEquals(2.0, app.repository.bump(shared, milk.id)?.quantity)
            runCurrent()

            assertEquals(
                setOf("quantity"),
                backend.patches
                    .single()
                    .second.keys,
            )
            assertTrue(backend.activity.isEmpty())
        }

    /**
     * Crossing out (docs/plans/designs/M2-cross-out.md §5.2, §9.2; iOS `CrossOutModelTests.sharedListsNameWhoCrossedItOutAndPersonalListsDont`
     * through the list screen's write): on a shared list it's signed with the user's name and goes at once as the pair
     * alone, with no feed entry; crossing out again restores it with both as null; a personal list stores it unsigned
     * and tells the server nothing; a collected item, or a view-only copy, takes none.
     */
    @Test
    fun `shared lists name who crossed it out and personal lists don't`() =
        runTest {
            val bread = ListItem(id = id(12), name = "Bread", createdAt = T0)
            val app =
                start {
                    put(shared, milk, eggs.copy(isChecked = true))
                    put(personal, bread)
                }

            val crossed = app.repository.toggleCrossedOut(shared, milk.id)
            runCurrent()
            assertTrue(crossed!!.isCrossedOut)
            assertEquals("Sam", crossed.crossedOutBy)
            assertEquals(now, crossed.crossedOutAt)
            val stored = app.items(shared).first { it.id == milk.id }
            assertEquals("Sam", stored.crossedOutBy)
            assertEquals(now, stored.crossedOutAt)
            assertEquals(now, app.list(shared)?.updatedAt)
            val (patched, pair) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("crossed_out_at", "crossed_out_by"), pair.keys)
            assertEquals("Sam", pair.text("crossed_out_by"))
            assertTrue(backend.activity.isEmpty())

            val restored = app.repository.toggleCrossedOut(shared, milk.id)
            runCurrent()
            assertFalse(restored!!.isCrossedOut)
            assertNull(app.items(shared).first { it.id == milk.id }.crossedOutAt)
            val restore = backend.patches.last().second
            assertEquals(JsonNull, restore["crossed_out_at"])
            assertEquals(JsonNull, restore["crossed_out_by"])
            // A collected item can't be crossed out.
            assertNull(app.repository.toggleCrossedOut(shared, eggs.id))
            runCurrent()
            assertEquals(2, backend.patches.size)
            assertTrue(backend.activity.isEmpty())

            backend.calls.clear()
            val personalCrossed = app.repository.toggleCrossedOut(personal, bread.id)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertTrue(personalCrossed!!.isCrossedOut)
            assertNull(personalCrossed.crossedOutBy)
            assertEquals(now, app.items(personal).single().crossedOutAt)
            assertNull(app.items(personal).single().crossedOutBy)
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a view-only copy can't cross out, and a chip restores a crossed-out item instead of adding one`() =
        runTest {
            val viewing = shared.copy(id = id(3), shareRole = ShareRole.VIEWER)
            val cake = ListItem(id = id(13), name = "Cake", createdAt = T0)
            val app =
                start {
                    put(viewing, cake)
                    put(shared, milk.withCrossedOut(true, "Olive", T0))
                }
            assertNull(app.repository.toggleCrossedOut(viewing, cake.id))
            runCurrent()
            assertTrue(backend.calls.isEmpty())
            assertNull(app.items(viewing).single().crossedOutAt)

            val bumped = app.repository.bump(shared, milk.id)
            runCurrent()
            assertFalse(bumped!!.isCrossedOut)
            assertEquals(1.0, bumped.quantity, 0.0)
            assertEquals(
                setOf("crossed_out_at", "crossed_out_by"),
                backend.patches
                    .single()
                    .second.keys,
            )
            assertEquals(2.0, app.repository.bump(shared, milk.id)?.quantity)
        }

    @Test
    fun `a reorder sends each item that moved after the pause`() =
        runTest {
            val bread = ListItem(id = id(12), name = "Bread", sortOrder = 2, createdAt = T0)
            val app = start { put(shared, milk, eggs, bread) }

            val moved = app.repository.reorder(shared, AisleCategory.OTHER, listOf(eggs.id, bread.id), from = setOf(1), to = 0)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            // Numbered 0… within the aisle: Eggs keeps 1, so only Bread moved (Milk is in another aisle).
            assertEquals(mapOf(bread.id to 0), moved.associate { it.id to it.sortOrder })
            assertEquals(listOf(bread.id), backend.patches.map { it.first })
            assertEquals(
                setOf("sort_order"),
                backend.patches
                    .single()
                    .second.keys,
            )
            assertEquals(
                listOf("Bread", "Eggs"),
                app
                    .items(shared)
                    .filter { it.category == AisleCategory.OTHER }
                    .sortedBy { it.sortOrder }
                    .map { it.name },
            )
            assertEquals(now, app.list(shared)?.updatedAt)
            // An invalid drag changes nothing.
            assertTrue(app.repository.reorder(shared, AisleCategory.OTHER, listOf(eggs.id), from = setOf(3), to = 0).isEmpty())
        }

    @Test
    fun `deleting an item sends its deletion first and the feed says deleted`() =
        runTest {
            val app = start { put(shared, milk, eggs) }

            assertTrue(app.repository.deleteItem(shared, milk.id))
            runCurrent()

            assertEquals(listOf("delete"), backend.requests())
            assertEquals(listOf(Logged(ActivityAction.DELETED, "Milk")), backend.activity)
            assertEquals(listOf("Eggs"), app.items(shared).map { it.name })
            assertEquals(now, app.list(shared)?.updatedAt)
            assertFalse(app.repository.deleteItem(shared, milk.id))
        }

    @Test
    fun `Clear Collected sends a deletion for each collected item, and the list is no longer complete`() =
        runTest {
            val done = milk.copy(isChecked = true, checkedAt = T0)
            val alsoDone = eggs.copy(isChecked = true, checkedAt = T0)
            val bread = ListItem(id = id(12), name = "Bread", sortOrder = 2, createdAt = T0)
            val app = start { put(shared.copy(completedAt = T0), done, alsoDone, bread) }

            assertEquals(2, app.repository.clearCollected(shared))
            runCurrent()

            assertEquals(listOf("delete", "delete"), backend.requests())
            assertEquals(setOf("Milk", "Eggs"), backend.activity.map { it.itemName }.toSet())
            assertEquals(listOf("Bread"), app.items(shared).map { it.name })
            assertNull(app.list(shared)?.completedAt)
        }

    @Test
    fun `renaming a shared list sends the new name, while pinning, locking and archiving stay on this device`() =
        runTest {
            val app = start { put(shared) }

            assertEquals("After party", app.repository.rename(shared, " \tAfter party  ")?.name)
            assertNull(app.repository.rename(shared, "  "))
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            val (listId, patch) = backend.metadataPatches.single()
            assertEquals(shared.id, listId)
            assertEquals(mapOf("name" to JsonPrimitive("After party")), patch)

            app.repository.setPinned(shared, true)
            app.repository.setPermanent(shared, true)
            app.repository.setPermanent(shared, false)
            app.repository.archive(shared, "Seasonal")
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertEquals(1, backend.metadataPatches.size)
            val stored = app.list(shared)!!
            assertTrue(stored.isPinned && stored.isArchived)
            assertEquals("Seasonal", stored.archiveReason)
            assertEquals(now, stored.updatedAt)
        }

    /**
     * The Event sheet's Done and Remove Event Details (iOS `ListEventSheet.save`): the date and place go together as
     * one field patch after the pause, the date a whole-second `Z`; an unchanged event writes and sends nothing; a
     * removed one sends explicit nulls (SYNC_SPEC: `event_*` stay out of rows until set, then clear with `null`).
     */
    @Test
    fun `an event's date and place go as one patch, unchanged ones write nothing, and removing them sends nulls`() =
        runTest {
            val app = start { put(shared) }
            val party = Instant.parse("2026-11-01T19:00:00.750Z")

            val saved = app.repository.setEvent(shared, party, null, "Southbank Centre", null)
            assertEquals(party, saved?.eventDate)
            assertEquals(now, saved?.updatedAt)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            val (listId, patch) = backend.metadataPatches.single()
            assertEquals(shared.id, listId)
            assertEquals(
                mapOf("event_at" to JsonPrimitive("2026-11-01T19:00:00Z"), "event_place" to JsonPrimitive("Southbank Centre")),
                patch,
            )

            // The same again: nothing is written, so the list isn't marked updated, and nothing goes.
            now = now.plusSeconds(60)
            assertNull(app.repository.setEvent(shared, party, null, "Southbank Centre", null))
            assertEquals(now.minusSeconds(60), app.list(shared)!!.updatedAt)

            assertEquals(null, app.repository.setEvent(shared, null, null, null, null)?.eventDate)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertEquals(2, backend.metadataPatches.size)
            assertEquals(mapOf("event_at" to JsonNull, "event_place" to JsonNull), backend.metadataPatches.last().second)
            val stored = app.list(shared)!!
            assertNull(stored.eventDate)
            assertNull(stored.eventPlace)
        }

    @Test
    fun `a view-only copy's event can't be changed, and a personal list's stays on this device`() =
        runTest {
            val viewing = shared.copy(shareRole = ShareRole.VIEWER)
            val app =
                start {
                    put(viewing)
                    put(personal)
                }
            val party = Instant.parse("2026-11-01T19:00:00Z")

            assertNull(app.repository.setEvent(viewing, party, null, "Home", null))
            assertEquals("Home", app.repository.setEvent(personal, party, null, "Home", null)?.eventPlace)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertTrue(backend.calls.isEmpty())
            assertNull(app.list(viewing)!!.eventDate)
            assertEquals(party, app.list(personal)!!.eventDate)
        }

    @Test
    fun `an owner deleting a shared list stops sharing and never tombstones its items`() =
        runTest {
            val owned = shared.copy(shareRole = ShareRole.OWNER)
            val app = start { put(owned, milk, eggs) }

            app.repository.deleteList(owned)
            runCurrent()

            assertEquals(listOf("unshare", "softDeleteList"), backend.requests())
            assertNull(app.list(owned))
            assertTrue(
                app.db
                    .clearListDao()
                    .allLists()
                    .isEmpty(),
            )
        }

    @Test
    fun `a member deleting a shared list leaves it, the feed saying so first`() =
        runTest {
            val app = start { put(shared, milk) }

            app.repository.deleteList(shared)
            runCurrent()

            assertEquals(listOf("leave"), backend.requests())
            assertEquals(ActivityAction.LEFT, backend.activity.single().action)
            assertNull(app.list(shared))
        }

    @Test
    fun `personal lists change here and tell the server nothing`() =
        runTest {
            val app = start { put(personal, milk) }

            app.repository.addItem(personal, eggs)
            app.repository.toggle(personal, milk.id)
            app.repository.editItem(personal, eggs.id) { it.copy(quantity = 6.0) }
            app.repository.rename(personal, "Weekly shop")
            app.repository.clearCollected(personal)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            assertTrue(backend.calls.isEmpty())
            assertTrue(backend.activity.isEmpty())
            assertEquals("Weekly shop", app.list(personal)?.name)
            assertEquals(listOf(6.0), app.items(personal).map { it.quantity })
            // Ticked on a personal list: no name to record.
            assertNull(app.store.edit(personal.key) { item(eggs.id) }?.checkedBy)

            app.repository.deleteList(personal)
            runCurrent()
            assertNull(app.list(personal))
            assertTrue(backend.calls.isEmpty())
        }

    /**
     * What docs/PLAY_DATA_SAFETY.md says about deletion: deleting a personal item here sends nothing (the personal
     * backup only ever upserts, API_CONTRACT §8), so the server copy goes only with the account.
     */
    @Test
    fun `deleting one item of a personal list tells the server nothing`() =
        runTest {
            val app = start { put(personal, milk, eggs) }

            assertTrue(app.repository.deleteItem(personal, milk.id))
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            assertEquals(listOf(eggs.id), app.items(personal).map { it.id })
            assertTrue(backend.calls.isEmpty())
            assertTrue(backend.activity.isEmpty())
        }

    // Which copy a write reaches

    @Test
    fun `a write reaches only the copy that was read, and never another account's`() =
        runTest {
            val copyB = shared.copy(sharedAccountScope = ACCOUNT_B, name = "B's party")
            val app =
                start {
                    put(shared, milk)
                    put(copyB, milk.copy(name = "B's milk"))
                }

            app.repository.toggle(shared, milk.id)
            runCurrent()
            assertTrue(app.items(shared).single().isChecked)
            assertFalse(app.items(copyB).single().isChecked)

            // Signed in as A, B's copy is out of reach: nothing is written or sent.
            backend.calls.clear()
            assertNull(app.repository.toggle(copyB, milk.id))
            assertNull(app.repository.rename(copyB, "Mine now"))
            assertNull(app.repository.addItem(copyB, eggs))
            assertFalse(app.repository.deleteItem(copyB, milk.id))
            assertEquals(0, app.repository.clearCollected(copyB))
            app.repository.deleteList(copyB)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertTrue(backend.calls.isEmpty())
            assertEquals("B's party", app.list(copyB)?.name)
            assertEquals(listOf("B's milk"), app.items(copyB).map { it.name })
        }

    @Test
    fun `signed out, shared copies are out of reach and personal lists still change`() =
        runTest {
            val app =
                start(account = null) {
                    put(shared, milk)
                    put(personal)
                }

            assertNull(app.repository.toggle(shared, milk.id))
            assertNotNull(app.repository.addItem(personal, eggs))
            runCurrent()
            assertFalse(app.items(shared).single().isChecked)
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a view-only copy takes only this device's flags`() =
        runTest {
            val viewing = shared.copy(shareRole = ShareRole.VIEWER)
            val app = start { put(viewing, milk.copy(isChecked = true)) }

            assertNull(app.repository.addItem(viewing, eggs))
            assertNull(app.repository.toggle(viewing, milk.id))
            assertNull(app.repository.editItem(viewing, milk.id) { it.copy(name = "Mine") })
            assertNull(app.repository.rename(viewing, "Mine"))
            assertNull(app.repository.setPermanent(viewing, true))
            assertFalse(app.repository.deleteItem(viewing, milk.id))
            assertFalse(app.repository.setPhoto(viewing, milk.id, byteArrayOf(1, 2)))
            assertEquals(0, app.repository.clearCollected(viewing))
            assertNotNull(app.repository.setPinned(viewing, true))
            assertNotNull(app.repository.archive(viewing, null))
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            assertTrue(backend.calls.isEmpty())
            assertEquals(listOf("Milk"), app.items(viewing).map { it.name })
            assertTrue(app.list(viewing)!!.isPinned)
            assertNull(app.store.observePhoto(viewing.key, milk.id).first())
        }

    @Test
    fun `an Undo window's end deletes the item even from a copy made view-only meanwhile, sending nothing, but never another account's`() =
        runTest {
            val viewing = shared.copy(shareRole = ShareRole.VIEWER)
            val revoked = shared.copy(id = id(7), name = "Left", shareRole = ShareRole.REVOKED, isArchived = true)
            val copyB = shared.copy(id = id(8), sharedAccountScope = ACCOUNT_B, name = "B's party")
            val app =
                start {
                    put(viewing, milk)
                    put(revoked, eggs)
                    put(copyB, milk.copy(id = id(30)))
                }

            // Item Details' Delete is refused on a view-only copy; the end of a window opened before it was isn't.
            assertFalse(app.repository.deleteItem(viewing, milk.id))
            assertTrue(app.repository.commitPendingDelete(viewing, milk.id))
            assertTrue(app.repository.commitPendingDelete(revoked, eggs.id))
            assertFalse(app.repository.commitPendingDelete(copyB, id(30)))
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            assertTrue(app.items(viewing).isEmpty())
            assertTrue(app.items(revoked).isEmpty())
            assertEquals(1, app.items(copyB).size)
            assertTrue(backend.calls.isEmpty())
            assertTrue(backend.activity.isEmpty())
        }

    @Test
    fun `an item's photo is kept on this device only, replaced, removed, and only for an item of that copy`() =
        runTest {
            val app = start { put(shared, milk) }

            assertTrue(app.repository.setPhoto(shared, milk.id, byteArrayOf(1, 2, 3)))
            assertArrayEquals(byteArrayOf(1, 2, 3), app.store.observePhoto(shared.key, milk.id).first())
            assertTrue(app.repository.setPhoto(shared, milk.id, byteArrayOf(4)))
            assertArrayEquals(byteArrayOf(4), app.store.observePhoto(shared.key, milk.id).first())
            // Not an item of this list.
            assertFalse(app.repository.setPhoto(shared, eggs.id, byteArrayOf(5)))
            assertNull(app.store.observePhoto(shared.key, eggs.id).first())

            assertTrue(app.repository.setPhoto(shared, milk.id, null))
            assertNull(app.store.observePhoto(shared.key, milk.id).first())
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE + SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            // Photos aren't synced: nothing was sent, and the list didn't move on Home.
            assertTrue(backend.calls.isEmpty())
            assertEquals(T0, app.list(shared)?.updatedAt)
        }

    @Test
    fun `a permanent list is neither archived nor deleted`() =
        runTest {
            val locked = personal.copy(isPermanent = true)
            val app = start { put(locked, milk) }

            assertNull(app.repository.archive(locked, "Completed"))
            app.repository.deleteList(locked)
            runCurrent()

            assertFalse(app.list(locked)!!.isArchived)
            assertEquals(1, app.items(locked).size)
        }

    @Test
    fun `a list that has gone takes no writes`() =
        runTest {
            val app = start()
            assertNull(app.repository.toggle(personal, milk.id))
            assertNull(app.repository.rename(personal, "Back"))
            assertTrue(app.repository.addItems(personal) { _, _ -> listOf(eggs) }.isEmpty())
            assertNull(app.list(personal))
        }

    @Test
    fun `a new list is personal and backed up by the signed-in account`() =
        runTest {
            val app = start()
            val created = app.repository.createList(shared.copy(id = id(3), name = "New"), listOf(eggs))

            assertFalse(created.isSharedRemotely)
            assertNull(created.sharedAccountScope)
            assertEquals(ACCOUNT_A, created.backupAccountScope)
            assertEquals(listOf("Eggs"), app.items(created).map { it.name })
            assertTrue(backend.calls.isEmpty())

            val guest = start(account = null)
            assertEquals(ClearList.UNASSIGNED_SCOPE, guest.repository.createList(personal).backupAccountScope)
        }

    @Test
    fun `a list started from a template copies the template's items as stored now, and leaves the template alone`() =
        runTest {
            val template = personal.copy(id = id(4), name = "Basics", isTemplate = true, budget = 30.0)
            val ticked = milk.copy(isChecked = true, checkedBy = "Sam", checkedAt = T0)
            val app = start { put(template, ticked) }
            // An item added after the sheet read the template still comes along.
            app.store.edit(template.key) { saveItem(eggs) }

            val started =
                app.repository.startList(template) { stored, items ->
                    ListTemplates.startList(stored, items, "Weekend", now)
                }!!

            assertEquals("Weekend", started.name)
            assertFalse(started.isTemplate)
            assertEquals(30.0, started.budget)
            assertEquals(ACCOUNT_A, started.backupAccountScope)
            val copies = app.items(started)
            assertEquals(listOf("Milk", "Eggs"), copies.sortedBy { it.sortOrder }.map { it.name })
            assertTrue(copies.none { it.isChecked || it.id == milk.id || it.id == eggs.id })
            assertEquals(listOf(ticked, eggs), app.items(template).sortedBy { it.sortOrder })
            assertTrue(app.list(template)!!.isTemplate)
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a template that has gone, or another account's, starts nothing`() =
        runTest {
            val template = personal.copy(id = id(4), name = "Basics", isTemplate = true)
            val theirs = shared.copy(id = id(5), sharedAccountScope = ACCOUNT_B, isTemplate = true)
            val app = start { put(template, milk) }
            app.store.edit(template.key) { deleteList() }
            var asked = 0
            val make = { stored: ClearList, items: List<ListItem> ->
                asked++
                ListTemplates.startList(stored, items, now = now)
            }

            assertNull(app.repository.startList(template, make))
            assertNull(app.repository.startList(theirs, make))
            assertEquals(0, asked)
            assertTrue(
                app.store
                    .activeLists(ACCOUNT_A)
                    .first()
                    .isEmpty(),
            )
        }

    @Test
    fun `a copy saved as a template is a new personal template with every item unticked, and the list stays`() =
        runTest {
            val ticked = milk.copy(isChecked = true, checkedBy = "Sam", checkedAt = T0)
            val list = personal.copy(isPinned = true, budget = 45.0)
            val app = start { put(list, ticked, eggs) }

            val template = app.repository.saveAsTemplate(list)!!

            assertTrue(template.isTemplate)
            assertFalse(template.isPinned)
            assertEquals("Groceries", template.name)
            assertEquals(45.0, template.budget)
            assertEquals(ACCOUNT_A, template.backupAccountScope)
            val copies = app.items(template).sortedBy { it.sortOrder }
            assertEquals(listOf("Milk", "Eggs"), copies.map { it.name })
            assertTrue(copies.none { it.isChecked || it.checkedBy != null || it.id == milk.id || it.id == eggs.id })
            // The list is as it was.
            assertEquals(list, app.list(list))
            assertEquals(listOf(ticked, eggs), app.items(list).sortedBy { it.sortOrder })
            assertEquals(
                "Groceries",
                app.store
                    .templates(ACCOUNT_A)
                    .first()
                    .single()
                    .name,
            )
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a shared list's copy as a template is the person's own, even from a view-only copy, and nothing is sent`() =
        runTest {
            val viewing = shared.copy(shareRole = ShareRole.VIEWER)
            val app = start { put(viewing, milk.copy(isChecked = true)) }

            val template = app.repository.saveAsTemplate(viewing)!!

            assertFalse(template.isSharedRemotely)
            assertNull(template.sharedAccountScope)
            assertNull(template.shareRole)
            assertEquals(ACCOUNT_A, template.backupAccountScope)
            assertEquals(listOf(false), app.items(template).map { it.isChecked })
            assertEquals(listOf(true), app.items(viewing).map { it.isChecked })
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertTrue(backend.calls.isEmpty())
            // Gone, or another account's copy: nothing is made.
            assertNull(app.repository.saveAsTemplate(personal))
            assertNull(app.repository.saveAsTemplate(viewing.copy(sharedAccountScope = ACCOUNT_B)))
            assertEquals(
                1,
                app.store
                    .templates(ACCOUNT_A)
                    .first()
                    .size,
            )
        }

    @Test
    fun `moving a list to templates unticks it, unpins and unlocks it, and it can move back`() =
        runTest {
            val list = personal.copy(isPinned = true, isPermanent = true, completedAt = T0)
            val ticked = milk.copy(isChecked = true, checkedBy = "Sam", checkedAt = T0)
            val app = start { put(list, ticked, eggs) }

            val template = app.repository.moveToTemplates(list)!!

            assertEquals(list.id, template.id)
            val stored = app.list(list)!!
            assertTrue(stored.isTemplate)
            assertFalse(stored.isPinned || stored.isPermanent)
            assertNull(stored.completedAt)
            assertEquals(now, stored.updatedAt)
            val items = app.items(list).sortedBy { it.sortOrder }
            assertEquals(listOf(milk.id, eggs.id), items.map { it.id })
            assertTrue(items.none { it.isChecked || it.checkedBy != null || it.checkedAt != null })
            assertTrue(
                app.store
                    .activeLists(ACCOUNT_A)
                    .first()
                    .isEmpty(),
            )
            assertEquals(
                listOf(list.id),
                app.store
                    .templates(ACCOUNT_A)
                    .first()
                    .map { it.id },
            )
            // Already a template: nothing more to do.
            assertNull(app.repository.moveToTemplates(stored))

            now = now.plusSeconds(60)
            val back = app.repository.moveToLists(stored)!!
            assertFalse(back.isTemplate)
            assertFalse(app.list(list)!!.isTemplate)
            assertEquals(now, app.list(list)!!.updatedAt)
            assertEquals(
                listOf(list.id),
                app.store
                    .activeLists(ACCOUNT_A)
                    .first()
                    .map { it.id },
            )
            // An everyday list isn't "moved to lists".
            assertNull(app.repository.moveToLists(back))
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a shared list never moves to templates, so its members keep it`() =
        runTest {
            val owned = shared.copy(shareRole = ShareRole.OWNER)
            val ticked = milk.copy(isChecked = true, checkedBy = "Sam", checkedAt = T0)
            val app = start { put(owned, ticked) }

            assertNull(app.repository.moveToTemplates(owned))
            assertNull(app.repository.moveToTemplates(owned.copy(shareRole = ShareRole.VIEWER)))
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            assertFalse(app.list(owned)!!.isTemplate)
            assertEquals(listOf(ticked), app.items(owned))
            assertEquals(T0, app.list(owned)!!.updatedAt)
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `restoring an archived shared copy stays on this device, and a revoked copy comes back read-only`() =
        runTest {
            val archived = shared.copy(isArchived = true, archiveReason = "Seasonal", completedAt = T0)
            val revoked = shared.copy(id = id(6), name = "Left", shareRole = ShareRole.REVOKED, isArchived = true)
            val app =
                start {
                    put(archived, milk)
                    put(revoked, eggs)
                }

            assertFalse(app.repository.restoreFromArchive(archived)!!.isArchived)
            val back = app.repository.restoreFromArchive(revoked)!!
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            assertTrue(backend.metadataPatches.isEmpty())
            assertTrue(backend.calls.isEmpty())
            assertNull(app.list(archived)!!.completedAt)
            assertFalse(back.isArchived)
            assertTrue(back.isSharedViewer)
            // A revoked copy still takes no edits.
            assertNull(app.repository.rename(back, "Mine"))
            assertEquals(
                setOf("Party", "Left"),
                app.store
                    .activeLists(ACCOUNT_A)
                    .first()
                    .map { it.name }
                    .toSet(),
            )
            assertTrue(
                app.store
                    .archivedLists(ACCOUNT_A)
                    .first()
                    .isEmpty(),
            )
        }

    // Ported iOS tests

    /** iOS ModelLogicTests `addAndRemoveItemMaintainMembershipAndTimestamp`. */
    @Test
    fun `add and remove item maintain membership and timestamp`() =
        runTest {
            val app = start { put(personal.copy(updatedAt = Instant.EPOCH)) }

            app.repository.addItem(personal, milk)
            assertEquals(1, app.items(personal).size)
            assertTrue(app.list(personal)!!.updatedAt > Instant.EPOCH)

            app.repository.deleteItem(personal, milk.id)
            assertTrue(app.items(personal).isEmpty())
        }

    /** iOS Round2AppShellTests (AppShellOrderingTests) `restoringAListClearsItsCompletion`. */
    @Test
    fun `restoring a list clears its completion`() =
        runTest {
            val archived = personal.copy(isArchived = true, completedAt = T0)
            val app = start { put(archived) }

            app.repository.restoreFromArchive(archived)

            val restored = app.list(archived)!!
            assertFalse(restored.isArchived)
            assertNull(restored.completedAt)
        }

    /** iOS ShareAndCycleTests (CollectedItemsTests) `clearingRemovesOnlyCollectedItems`. */
    @Test
    fun `clearing removes only collected items`() =
        runTest {
            val app = start { put(personal.copy(completedAt = T0), milk.copy(isChecked = true), eggs) }

            val cleared = app.repository.clearCollected(personal)

            assertEquals(1, cleared)
            assertEquals(listOf("Eggs"), app.items(personal).map { it.name })
            assertNull(app.list(personal)?.completedAt)
            // Gone from storage, not just from the list.
            assertNull(app.db.listItemDao().item(PERSONAL_SCOPE, milk.id))
        }

    /** iOS ShareAndCycleTests (CollectedItemsTests) `clearingANothingCollectedListChangesNothing`. */
    @Test
    fun `clearing a nothing collected list changes nothing`() =
        runTest {
            val app = start { put(personal, milk, eggs) }
            assertEquals(0, app.repository.clearCollected(personal))
            assertEquals(2, app.items(personal).size)
            assertEquals(T0, app.list(personal)?.updatedAt)
        }

    // Links, and the Undo windows

    @Test
    fun `a link's items go after the list's last, with the person's emoji and the recipe, sent without a feed entry`() =
        runTest {
            val app = start { put(shared, milk) }
            app.db.customEmojiMappingDao().upsert(CustomEmojiMappingEntity(id(50), "cake", "🎂", T0))
            val imports = ListLinkImports(app.store, app.repository, auth, RoomRememberedEmoji(app.db), clock = { now })

            // Widgets and shortcuts write iOS's upper-case ids.
            imports.addItems(DeepLink.AddItems(shared.id.toString().uppercase(), listOf("Cake", "Eggs"), "Birthday"))
            runCurrent()
            assertTrue(backend.requests().isEmpty())
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            val added = app.items(shared).filter { it.id != milk.id }.sortedBy { it.sortOrder }
            assertEquals(listOf("Cake", "Eggs"), added.map { it.name })
            assertEquals(listOf(1, 2), added.map { it.sortOrder })
            assertEquals(listOf("🎂", ""), added.map { it.emoji })
            assertEquals(AisleCategory.DAIRY, added[1].category)
            assertTrue(added.all { it.recipeSource == "Birthday" })
            assertEquals(listOf("upsert", "upsert"), backend.requests())
            assertTrue(backend.activity.isEmpty())
        }

    @Test
    fun `a link for a list that isn't here, or can't be edited, adds nothing`() =
        runTest {
            val viewing = shared.copy(id = id(5), shareRole = ShareRole.VIEWER)
            val theirs = shared.copy(id = id(6), sharedAccountScope = ACCOUNT_B)
            val app =
                start {
                    put(viewing)
                    put(theirs)
                }
            val imports = ListLinkImports(app.store, app.repository, auth, RoomRememberedEmoji(app.db), clock = { now })

            for (listId in listOf(viewing.id.toString(), theirs.id.toString(), id(7).toString(), "not-a-list")) {
                imports.addItems(DeepLink.AddItems(listId, listOf("Cake"), null))
            }
            runCurrent()

            assertTrue(app.items(viewing).isEmpty() && app.items(theirs).isEmpty())
            assertTrue(backend.calls.isEmpty())
        }

    // Recipes (iOS RecipeImportSheet.addIngredientsToList and ContentView.handleRecipeLink)

    private val pesto =
        ParsedRecipe(
            name = "Pesto pasta",
            imageUrl = "https://example.com/pesto.jpg",
            servings = "4",
            prepTime = "10m",
            cookTime = "15m",
            ingredients = listOf("400g spaghetti", "2 garlic cloves", "50g pine nuts", "1 large bunch of basil", "Milk"),
            instructions = listOf("Boil the pasta.", "Blend the rest."),
            sourceUrl = "https://example.com/pesto-pasta",
        )

    private fun recipeImports(app: App) =
        RecipeImports(RecipePageFetcher({ false }), app.repository, RoomRememberedEmoji(app.db), clock = { now })

    @Test
    fun `Import Recipe fetches what was typed over https and says why when there's no recipe, in iOS's words`() =
        runTest {
            val app = start()
            val asked = mutableListOf<String>()
            val page =
                """
                <html><head><script type="application/ld+json">
                {"@context": "https://schema.org", "@type": "Recipe", "name": "Pesto pasta", "recipeYield": 4,
                 "prepTime": "PT10M", "cookTime": "PT15M", "recipeIngredient": ["400g spaghetti", "50g pine nuts"]}
                </script></head></html>
                """.trimIndent()
            val replies =
                mapOf(
                    "https://example.com/pesto" to RecipePage.Html(page),
                    "https://example.com/blog" to RecipePage.Html("<html>No recipe here</html>"),
                    "https://example.com/huge" to RecipePage.TooLarge,
                    "https://example.com/offline" to RecipePage.FetchFailed("The Internet connection appears to be offline."),
                )
            val imports =
                RecipeImports(
                    { url: String -> replies[url] ?: RecipePage.InvalidUrl.also { asked += url } },
                    app.repository,
                    RoomRememberedEmoji(app.db),
                    clock = { now },
                    parsing = EmptyCoroutineContext,
                )

            val found = imports.fetch("  example.com/pesto ")
            assertEquals(
                RecipeFetch.Found(
                    ParsedRecipe(
                        "Pesto pasta",
                        null,
                        "4",
                        "10m",
                        "15m",
                        listOf("400g spaghetti", "50g pine nuts"),
                        emptyList(),
                        "https://example.com/pesto",
                    ),
                ),
                found,
            )
            assertEquals(RecipeFetch.Failed("No recipe data found on this page."), imports.fetch("example.com/blog"))
            assertEquals(RecipeFetch.Failed("Could not parse the recipe data."), imports.fetch("https://example.com/huge"))
            assertEquals(
                RecipeFetch.Failed("Could not fetch the page: The Internet connection appears to be offline."),
                imports.fetch("example.com/offline"),
            )
            assertEquals(RecipeFetch.Failed("The URL is not valid."), imports.fetch("http://example.com/pesto"))
            assertEquals(listOf("http://example.com/pesto"), asked)
        }

    private suspend fun App.recipes(list: ClearList) =
        db
            .recipeDao()
            .observeRecipes(list.sharedAccountScope ?: PERSONAL_SCOPE, list.id)
            .first()

    @Test
    fun `a recipe's chosen ingredients go after the list's last item, in the recipe's order, and the recipe stays with the list`() =
        runTest {
            val app = start { put(personal, milk, eggs) }
            app.db.customEmojiMappingDao().upsert(CustomEmojiMappingEntity(id(50), "50g pine nuts", "🌰", T0))

            val added = recipeImports(app).add(personal, pesto, setOf(4, 0, 2))
            runCurrent()

            val items = app.items(personal).filter { it.recipeSource != null }.sortedBy { it.sortOrder }
            assertEquals(added.map { it.id }.toSet(), items.map { it.id }.toSet())
            assertEquals(listOf("400g spaghetti", "50g pine nuts", "Milk"), items.map { it.name })
            assertEquals(listOf(2, 3, 4), items.map { it.sortOrder })
            assertEquals(listOf("", "🌰", ""), items.map { it.emoji })
            assertEquals(AisleCategory.DAIRY, items[2].category)
            assertTrue(items.all { it.recipeSource == "Pesto pasta" && it.createdAt == now && !it.isChecked })
            assertEquals(now, app.list(personal)?.updatedAt)
            val recipe = app.recipes(personal).single().toDomain()
            assertEquals(
                Recipe(
                    id = recipe.id,
                    name = "Pesto pasta",
                    sourceUrl = "https://example.com/pesto-pasta",
                    imageUrl = "https://example.com/pesto.jpg",
                    servings = "4",
                    prepTime = "10m",
                    cookTime = "15m",
                    ingredients = pesto.ingredients,
                    instructions = pesto.instructions,
                    createdAt = now,
                    updatedAt = now,
                ),
                recipe,
            )
            // A personal list tells the server nothing.
            assertTrue(backend.calls.isEmpty())
            // Deleting the list takes its recipe with it (iOS's cascade).
            app.repository.deleteList(personal)
            runCurrent()
            assertTrue(app.recipes(personal).isEmpty())
        }

    @Test
    fun `a recipe's ingredients reach a shared list's members at once, each in the feed, and the recipe stays on this device`() =
        runTest {
            val app = start { put(shared, milk) }

            recipeImports(app).add(shared, pesto, setOf(1, 3))
            runCurrent()

            assertEquals(listOf("upsert", "upsert"), backend.requests())
            assertEquals(listOf("2 garlic cloves", "1 large bunch of basil"), backend.upserted.map { it.text("name") })
            assertEquals(listOf("Pesto pasta", "Pesto pasta"), backend.upserted.map { it.text("recipe_source") })
            assertEquals(
                listOf(Logged(ActivityAction.ADDED, "2 garlic cloves"), Logged(ActivityAction.ADDED, "1 large bunch of basil")),
                backend.activity,
            )
            assertEquals("Pesto pasta", app.recipes(shared).single().name)
        }

    @Test
    fun `a view-only copy, a list that has gone, or nothing chosen takes no ingredients and no recipe`() =
        runTest {
            val viewing = shared.copy(shareRole = ShareRole.VIEWER)
            val app = start { put(viewing) }
            val imports = recipeImports(app)

            assertTrue(imports.add(viewing, pesto, setOf(0, 1)).isEmpty())
            assertTrue(imports.add(personal, pesto, setOf(0)).isEmpty())
            assertTrue(imports.add(viewing, pesto, setOf(9)).isEmpty())
            runCurrent()

            assertTrue(app.items(viewing).isEmpty())
            assertTrue(app.recipes(viewing).isEmpty())
            assertTrue(
                app.db
                    .recipeDao()
                    .observeRecipes(PERSONAL_SCOPE, personal.id)
                    .first()
                    .isEmpty(),
            )
            assertTrue(backend.calls.isEmpty())
        }

    /** The shared-recipe server: one recipe, its ingredients, and the imports counted. */
    private class FakeSharedRecipes(
        private val failure: Exception? = null,
    ) : SharedRecipes {
        val imports = mutableListOf<Pair<String, UUID>>()

        override suspend fun fetchRecipe(shareCode: String): SharedRecipe {
            failure?.let { throw it }
            return SharedRecipe("r-1", "Banana bread", servings = 8, shareCode = shareCode, authorId = "a", saveCount = 0, importCount = 3)
        }

        override suspend fun fetchIngredients(recipeId: String): List<SharedRecipeIngredient> =
            listOf(
                SharedRecipeIngredient("i-1", "2 large ripe bananas", "banana", "🍌", null, null, "fruit & veg", false, 0),
                SharedRecipeIngredient("i-2", "Self-raising flour", "flour", null, 250.0, "g", "bakery", false, 1),
                SharedRecipeIngredient("i-3", "Oat milk", "milk", null, 2.0, null, "beverages", true, 2),
            )

        override suspend fun recordImport(
            recipeId: String,
            listId: UUID,
        ) {
            imports += recipeId to listId
        }
    }

    @Test
    fun `a shared recipe's link adds its ingredients to this device's Groceries, opens it and counts the import`() =
        runTest {
            val groceries = personal.copy(listType = ListType.GROCERY)
            val other =
                ClearList(id = id(3), name = "Party food", listType = ListType.GROCERY, isPinned = true, createdAt = T0, updatedAt = T0)
            val app =
                start {
                    put(groceries, milk)
                    put(other)
                }
            app.db.customEmojiMappingDao().upsert(CustomEmojiMappingEntity(id(50), "oat milk", "🥛", T0))
            val settings = InMemoryAppSettings()
            settings.set(AppSetting.NATIVE_GROCERY_LIST_ID, groceries.id.toString().uppercase())
            val server = FakeSharedRecipes()
            val links =
                RecipeLinkImports(server, app.store, app.repository, auth, settings, RoomRememberedEmoji(app.db), this, clock = { now })

            links.importRecipe(DeepLink.Recipe("ABCD1234"))
            runCurrent()

            val added = app.items(groceries).filter { it.recipeSource == "Banana bread" }.sortedBy { it.sortOrder }
            assertEquals(listOf("2 large ripe bananas", "Self-raising flour", "Oat milk"), added.map { it.name })
            assertEquals(listOf(1, 2, 3), added.map { it.sortOrder })
            assertEquals(listOf(1.0, 250.0, 2.0), added.map { it.quantity })
            assertEquals(listOf("each", "g", "each"), added.map { it.unit })
            // Only the person's own emoji, never the recipe's; the recipe's aisle when it names one, else the catalog's.
            assertEquals(listOf("", "", "🥛"), added.map { it.emoji })
            assertEquals(listOf(AisleCategory.PRODUCE, AisleCategory.BAKERY, AisleCategory.BEVERAGES), added.map { it.category })
            assertTrue(app.items(other).isEmpty())
            assertEquals(groceries.id.toString(), settings[AppSetting.OPEN_LIST_ID])
            assertEquals(listOf("r-1" to groceries.id), server.imports)
            assertNull(links.notice.value)
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a recipe link goes to the first writable grocery list, else the first writable list, else says to make one`() =
        runTest {
            val viewing = shared.copy(id = id(5), shareRole = ShareRole.VIEWER, listType = ListType.GROCERY, isPinned = true)
            val todo = ClearList(id = id(3), name = "Jobs", listType = ListType.TODO, createdAt = T0, updatedAt = T0)
            val app =
                start {
                    put(viewing)
                    put(todo)
                }
            val server = FakeSharedRecipes()
            val settings = InMemoryAppSettings()
            val links =
                RecipeLinkImports(server, app.store, app.repository, auth, settings, RoomRememberedEmoji(app.db), this, clock = { now })

            // The view-only grocery copy is passed over: the to-do list is the only writable one.
            links.importRecipe(DeepLink.Recipe("ABCD1234"))
            runCurrent()
            assertEquals(3, app.items(todo).size)
            assertTrue(app.items(viewing).isEmpty())
            assertEquals(todo.id.toString(), settings[AppSetting.OPEN_LIST_ID])

            app.repository.deleteList(todo)
            runCurrent()
            links.importRecipe(DeepLink.Recipe("ABCD1234"))
            runCurrent()
            assertEquals(RecipeLinkNotice("Create a list first, then open the recipe link again."), links.notice.value)
            assertEquals(1, server.imports.size)
            links.dismissNotice()
            assertNull(links.notice.value)
        }

    @Test
    fun `a recipe link that fails says why in iOS's words, and one for an account that has changed says nothing`() =
        runTest {
            val app = start { put(personal) }
            for ((failure, message) in listOf(
                UnknownHostException("Unable to resolve host") to "The Internet connection appears to be offline.",
                SupabaseError.Http(404, "Recipe not found (code: ZZZZ)") to "Supabase error 404: Recipe not found (code: ZZZZ)",
            )) {
                val links =
                    RecipeLinkImports(
                        FakeSharedRecipes(failure),
                        app.store,
                        app.repository,
                        auth,
                        InMemoryAppSettings(),
                        RoomRememberedEmoji(app.db),
                        this,
                    )
                links.importRecipe(DeepLink.Recipe("ZZZZ"))
                runCurrent()
                assertEquals(RecipeLinkNotice(message), links.notice.value)
            }

            // The reply arrives for an account that has signed out meanwhile: nothing is added and nothing is said.
            val gate = CompletableDeferred<Unit>()
            val slow =
                object : SharedRecipes by FakeSharedRecipes() {
                    override suspend fun fetchRecipe(shareCode: String): SharedRecipe {
                        gate.await()
                        return FakeSharedRecipes().fetchRecipe(shareCode)
                    }
                }
            val links = RecipeLinkImports(slow, app.store, app.repository, auth, InMemoryAppSettings(), RoomRememberedEmoji(app.db), this)
            links.importRecipe(DeepLink.Recipe("ABCD1234"))
            runCurrent()
            auth.signOut()
            gate.complete(Unit)
            runCurrent()
            assertNull(links.notice.value)
            assertTrue(app.items(personal).isEmpty())
        }

    @Test
    fun `a list deleted with Undo goes when the window ends, a shared one through the engine`() =
        runTest {
            val app =
                start {
                    put(personal, milk)
                    put(shared, eggs)
                }
            val shown = listOf(personal, shared)
            val deleter = ListDeleterFactory(app.repository, backgroundScope).create(backgroundScope) { shown }

            deleter.delete(personal)
            assertTrue(deleter.isHidden(personal))
            advanceTimeBy(5_000)
            runCurrent()
            assertNotNull(app.list(personal))

            // A second delete finishes the first at once.
            deleter.delete(shared)
            runCurrent()
            assertNull(app.list(personal))
            assertTrue(deleter.isHidden(shared))

            advanceTimeBy(6_001)
            runCurrent()
            assertEquals(listOf("leave"), backend.requests())
            assertNull(app.list(shared))
            assertFalse(deleter.isHidden(shared))
        }

    @Test
    fun `a shared list that can't be deleted offline comes back with the reason`() =
        runTest {
            val app = start { put(shared) }
            val deleter = ListDeleterFactory(app.repository, backgroundScope).create(backgroundScope) { listOf(shared) }

            backend.offline = true
            deleter.delete(shared)
            deleter.commit()
            runCurrent()

            assertNotNull(app.list(shared))
            assertFalse(deleter.isHidden(shared))
            assertEquals("“Party” is still on this device. offline", deleter.state.value.errorMessage)
        }

    @Test
    fun `undo keeps the list, and a list sync removed meanwhile isn't deleted again`() =
        runTest {
            val app = start { put(personal, milk) }
            var shown = listOf(personal)
            val deleter = ListDeleterFactory(app.repository, backgroundScope).create(backgroundScope) { shown }

            deleter.delete(personal)
            deleter.undo()
            advanceTimeBy(7_000)
            runCurrent()
            assertNotNull(app.list(personal))

            deleter.delete(personal)
            shown = emptyList()
            deleter.commit()
            runCurrent()
            assertNotNull(app.list(personal))
        }

    @Test
    fun `an item deleted with Undo is sent and removed when its window ends, and recorded until then`() =
        runTest {
            val app = start { put(shared, milk, eggs) }
            val pending = PendingItemDelete(app.prefs)
            var shownItems = app.items(shared)
            val undo = ItemDeleteUndoFactory(app.repository, pending, backgroundScope).create(backgroundScope, { shared }) { shownItems }

            assertTrue(undo.delete(milk, listIsReadOnly = false))
            assertEquals(milk.id, pending.recordedId)
            advanceTimeBy(3_000)
            runCurrent()
            assertEquals(2, app.items(shared).size)
            assertTrue(backend.requests().isEmpty())

            advanceTimeBy(1_001)
            runCurrent()
            assertEquals(listOf("Eggs"), app.items(shared).map { it.name })
            assertEquals(listOf("delete"), backend.requests())
            assertNull(pending.recordedId)

            // Undone, nothing is deleted.
            shownItems = app.items(shared)
            undo.delete(eggs, listIsReadOnly = false)
            assertEquals(eggs, undo.undo())
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(listOf("Eggs"), app.items(shared).map { it.name })
        }

    @Test
    fun `the screens' queries see this account's lists and items, by copy`() =
        runTest {
            val copyB = shared.copy(sharedAccountScope = ACCOUNT_B)
            val template = personal.copy(id = id(3), name = "Basics", isTemplate = true)
            val archived = personal.copy(id = id(4), name = "Old", isArchived = true)
            val app =
                start {
                    put(shared, milk)
                    put(copyB, milk.copy(name = "B's milk"), eggs)
                    put(personal, eggs.copy(id = id(13)))
                    put(template)
                    put(archived)
                }

            assertEquals(
                setOf("Party", "Groceries"),
                app.store
                    .activeLists(ACCOUNT_A)
                    .first()
                    .map { it.name }
                    .toSet(),
            )
            assertEquals(
                listOf("Basics"),
                app.store
                    .templates(ACCOUNT_A)
                    .first()
                    .map { it.name },
            )
            assertEquals(
                listOf("Old"),
                app.store
                    .archivedLists(ACCOUNT_A)
                    .first()
                    .map { it.name },
            )
            assertEquals(
                listOf("Groceries"),
                app.store
                    .activeLists(ClearList.GUEST_SCOPE)
                    .first()
                    .map { it.name },
            )
            val items = app.store.visibleItems(ACCOUNT_A).first()
            assertEquals(setOf(shared.key, personal.key), items.keys)
            assertEquals(listOf("Milk"), items.getValue(shared.key).map { it.name })
            assertEquals(
                2,
                app.store
                    .visibleItems(ACCOUNT_B)
                    .first()
                    .getValue(copyB.key)
                    .size,
            )
            assertEquals(2, app.store.copies(shared.id).size)
        }

    @Test
    fun `an edit saves only the copy it is editing`() =
        runTest {
            val app = start { put(shared) }
            val refused = runCatching { app.store.edit(shared.key) { saveList(shared.copy(sharedAccountScope = ACCOUNT_B)) } }
            assertTrue(refused.exceptionOrNull() is IllegalArgumentException)
            assertNull(app.store.list(shared.copy(sharedAccountScope = ACCOUNT_B).key))
            assertNull(app.store.edit(personal.key) { "never runs" })
        }
}
