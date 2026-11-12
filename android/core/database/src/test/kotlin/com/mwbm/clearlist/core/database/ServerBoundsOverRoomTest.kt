package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.Logged
import com.mwbm.clearlist.core.data.PersonalBackup
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.SupabaseRows
import com.mwbm.clearlist.core.sync.SyncedItemFields
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * M8i: this device keeps what the server got. iOS cuts its own models to the server's bounds whenever it sends them
 * (`outgoingFields`/`outgoingMetadata`, ServicesSharedListSyncEngine.swift:1486-1494; `shareList` :385-386;
 * `activateSharedCopy` :1137; the personal backup's `Snapshot`, ServicesSupabaseService.swift:30-32), so its copy is
 * the server's and every other member's. Here over Room, with the real engine, repository and backup, for a name of
 * more than 1000 Unicode scalars whose last character, a family emoji, straddles the limit (modelled on iOS
 * `modelsAreBroughtWithinTheServersColumns` and `textIsCutByServerCharactersWithoutSplittingAnEmoji`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ServerBoundsOverRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now: Instant = T0.plusSeconds(3_600)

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
    private val personal = ClearList(id = id(2), name = "Groceries", backupAccountScope = ACCOUNT_A, createdAt = T0, updatedAt = T0)
    private val milk = ListItem(id = id(10), name = "Milk", sortOrder = 0, createdAt = T0)

    private inner class App(
        val db: ClearlistDatabase,
        val engine: SharedListSyncEngine,
        val auth: AuthClient,
    ) {
        val store = RoomListStore(db)
        val sharedStore = RoomSharedListStore(db)
        val repository = ListRepository(store, engine, auth, clock = { now })

        suspend fun list(list: ClearList) = store.list(list.key)!!

        suspend fun items(list: ClearList) = store.items(list.key)
    }

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    /** Signed in as account A over what [seed] stored; the engine configured offline, then online with the profile name. */
    private suspend fun TestScope.start(seed: suspend RoomListStore.() -> Unit = {}): App {
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        RoomListStore(db).seed()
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
        backend.pulls.clear()
        return App(db, engine, auth)
    }

    private suspend fun RoomListStore.put(
        list: ClearList,
        vararg items: ListItem,
    ) = insertList(list, items.toList())

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.content

    /** An item with every bounded field past its limit. */
    private fun tooLong(item: ListItem) =
        item.copy(name = LONG_NAME, notes = LONG_NOTES, quantity = 250_000.0, estimatedPrice = 1e12, assignedTo = LONG_PERSON)

    /** [tooLong]'s fields as the server takes them. */
    private fun assertCut(item: ListItem) {
        assertEquals(CUT_NAME, item.name)
        assertEquals(CUT_NOTES, item.notes)
        assertEquals(100_000.0, item.quantity, 0.0)
        assertEquals(ServerBounds.MAX_AMOUNT, item.estimatedPrice!!, 0.0)
        assertEquals(CUT_PERSON, item.assignedTo)
    }

    @Test
    fun `the cut never splits the emoji at the limit`() {
        // What iOS's `ServerBounds.text` gives: the family emoji would take the name to 1003 scalars, so it goes whole.
        assertEquals(1003 + " and the rest".length, LONG_NAME.codePointCount(0, LONG_NAME.length))
        assertEquals(CUT_NAME, ServerBounds.text(LONG_NAME, ServerBounds.NAME_LENGTH))
        assertEquals(CUT_LIST_NAME, ServerBounds.text(LONG_LIST_NAME, ServerBounds.NAME_LENGTH))
        assertEquals(CUT_NOTES, ServerBounds.text(LONG_NOTES, ServerBounds.NOTES_LENGTH))
        assertEquals(CUT_PERSON, ServerBounds.text(LONG_PERSON, ServerBounds.DISPLAY_NAME_LENGTH))
    }

    // Shared lists: cut where they're written, as iOS cuts the model it sends

    @Test
    fun `an item added to a shared list is stored exactly as it was sent`() =
        runTest {
            val app = start { put(shared) }

            val added = app.repository.addItem(shared, tooLong(ListItem(id = id(12), createdAt = now)))!!
            runCurrent()

            val row = backend.upserted.single()
            assertEquals(CUT_NAME, row.text("name"))
            assertEquals(CUT_NOTES, row.text("notes"))
            assertEquals(CUT_PERSON, row.text("assignee_name"))
            val stored = app.items(shared).single()
            assertCut(stored)
            // What the screen got back, plus who added it (recorded when it's first sent).
            assertEquals(stored, added.copy(addedBy = "Sam"))
            val sent = SyncedItemFields.from(stored).fullBodyFields()
            assertEquals(sent, JsonObject(row.filterKeys { it in sent }))
            // The feed names it as the server stores it.
            assertEquals(listOf(Logged(ActivityAction.ADDED, CUT_NAME)), backend.activity)
        }

    /**
     * Links on items (M1, iOS `fitServerBounds`, ServicesSharedListItemMerge.swift:100-101): a link the server's CHECK
     * would refuse is dropped where a shared row is written, never cut, so the row goes without it; a valid one is
     * PATCHed alone, and one that breaks the CHECK later clears it with an explicit null.
     */
    @Test
    fun `a link outside the server's check is dropped where the row is written`() =
        runTest {
            val app = start { put(shared, milk) }
            val kettle = "https://example.com/kettle"

            val added =
                app.repository.addItem(
                    shared,
                    ListItem(id = id(12), name = "Kettle", link = "https://example.com/a b", createdAt = now),
                )!!
            runCurrent()

            assertNull(added.link)
            assertFalse("link" in backend.upserted.single())
            assertNull(app.items(shared).single { it.id == id(12) }.link)

            app.repository.editItem(shared, milk.id) { it.copy(link = kettle) }
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertEquals(JsonObject(mapOf("link" to JsonPrimitive(kettle))), backend.patches.last().second)
            assertEquals(kettle, app.items(shared).single { it.id == milk.id }.link)

            app.repository.editItem(shared, milk.id) { it.copy(link = "https://example.com/" + "a".repeat(ServerBounds.LINK_LENGTH)) }
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()
            assertEquals(JsonObject(mapOf("link" to JsonNull)), backend.patches.last().second)
            assertNull(app.items(shared).single { it.id == milk.id }.link)
        }

    @Test
    fun `an item edited on a shared list is stored exactly as its patch sent it`() =
        runTest {
            val app = start { put(shared, milk) }

            val edited = app.repository.editItem(shared, milk.id) { tooLong(it) }!!
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            val patch = backend.patches.single().second
            assertEquals(CUT_NAME, patch.text("name"))
            assertEquals(CUT_NOTES, patch.text("notes"))
            assertEquals(CUT_PERSON, patch.text("assignee_name"))
            val stored = app.items(shared).single()
            assertCut(stored)
            assertEquals(stored, edited)
        }

    @Test
    fun `a ticked item on a shared list is stored as its push sent it`() =
        runTest {
            // A name the device already held past the limit goes out cut with the tick, and stays cut here.
            val app = start { put(shared, milk.copy(name = LONG_NAME)) }

            app.repository.toggle(shared, milk.id)
            runCurrent()

            assertEquals(
                CUT_NAME,
                backend.patches
                    .single()
                    .second
                    .text("name"),
            )
            assertEquals(CUT_NAME, app.items(shared).single().name)
            assertEquals(listOf(Logged(ActivityAction.CHECKED, CUT_NAME)), backend.activity)
        }

    @Test
    fun `a shared list's name, budget and place are stored exactly as they were sent`() =
        runTest {
            val app = start { put(shared) }

            val edited = app.repository.editList(shared) { it.copy(name = LONG_LIST_NAME, budget = -5.0, eventPlace = LONG_PERSON) }!!
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            val patch = backend.metadataPatches.single().second
            assertEquals(CUT_LIST_NAME, patch.text("name"))
            assertEquals("0.0", patch.text("budget"))
            assertEquals(CUT_PERSON, patch.text("event_place"))
            val stored = app.list(shared)
            assertEquals(CUT_LIST_NAME, stored.name)
            assertEquals(0.0, stored.budget!!, 0.0)
            assertEquals(CUT_PERSON, stored.eventPlace)
            assertEquals(stored, edited)
        }

    /**
     * Places and dates (M4 design §1.5): a shared list's place is fitted where its row is written, with the text naming
     * it (iOS `ClearList.fitServerBounds`, ServicesSharedListItemMerge.swift:207-223): trimmed, rounded to 6 decimals, an
     * invalid Maps ID dropped; an end more than 366 days after the start is dropped, so it's never sent; a place outside
     * the coordinates' range is dropped and the text kept.
     */
    @Test
    fun `a place outside the server's checks is dropped where the row is written`() =
        runTest {
            val app = start { put(shared) }

            val raw = Place(" Park Güell ", null, 41.41449251, 2.15269731, "bad id", "Europe/Madrid")
            val edited = app.repository.setEvent(shared, T0, T0.plusSeconds(367L * 86_400), " Park Güell ", raw)!!
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            val patch = backend.metadataPatches.single().second
            assertEquals("Park Güell", patch.text("event_place"))
            assertEquals("Park Güell", patch.text("place_name"))
            assertEquals("41.414493", patch.text("place_lat"))
            assertEquals("2.152697", patch.text("place_lng"))
            assertEquals(JsonNull, patch["place_maps_id"])
            assertEquals("Europe/Madrid", patch.text("place_tz"))
            assertFalse("event_end_at" in patch)
            val stored = app.list(shared)
            assertEquals("Park Güell", stored.eventPlace)
            assertEquals(Place("Park Güell", null, 41.414493, 2.152697, null, "Europe/Madrid"), stored.place)
            assertNull(stored.eventEndDate)
            assertEquals(stored, edited)

            val pole = app.repository.setEvent(stored, T0, null, "North Pole", Place("North Pole", latitude = 91.0, longitude = 0.0))!!
            assertNull(pole.place)
            assertEquals("North Pole", pole.eventPlace)
            assertNull(app.list(shared).place)
        }

    @Test
    fun `a view-only copy is never cut, as nothing of it is sent`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER, name = LONG_LIST_NAME)
            val app = start { put(viewer, milk.copy(name = LONG_NAME)) }

            app.repository.setPinned(viewer, true)
            advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE)
            runCurrent()

            assertTrue(backend.metadataPatches.isEmpty())
            assertEquals(LONG_LIST_NAME, app.list(viewer).name)
            assertEquals(LONG_NAME, app.items(viewer).single().name)
        }

    @Test
    fun `sharing a list stores the rows it uploads`() =
        runTest {
            val app = start { put(personal.copy(name = LONG_LIST_NAME), tooLong(milk)) }

            app.engine.shareList(personal.id)
            runCurrent()

            val stored = app.sharedStore.list(personal.id, ACCOUNT_A)!!
            assertEquals(CUT_LIST_NAME, stored.name)
            assertEquals(CUT_LIST_NAME, backend.listRows.single().text("name"))
            val item = app.sharedStore.items(personal.id, ACCOUNT_A).single()
            assertCut(item)
            assertEquals(CUT_NAME, backend.upserted.single().text("name"))
        }

    @Test
    fun `an item the engine sends from storage is cut where it's stored, keeping the rest of the row`() =
        runTest {
            // Made offline before the first pull: the first full pull uploads it (iOS `reconcile` pushes it).
            val held = milk.copy(name = LONG_NAME, isChecked = true, checkedBy = "Sam", checkedAt = T0, addedBy = "Sam", sortOrder = 7)
            val app = start { put(shared, held) }
            app.db.listItemDao().upsertPhoto(ListItemPhotoEntity(ACCOUNT_A, milk.id, byteArrayOf(1, 2, 3)))
            backend.remoteLists[shared.id] =
                RemoteList(
                    id = shared.id.toString(),
                    userId = "owner",
                    name = shared.name,
                    emoji = shared.emoji,
                    listType = shared.listType.raw,
                    accentColorHex = shared.accentColorHex,
                    updatedAt = "2026-10-28T12:00:00+00:00",
                )

            app.engine.reconcile(shared.id)
            runCurrent()

            assertEquals(CUT_NAME, backend.upserted.single().text("name"))
            val stored = app.items(shared).single()
            assertEquals(held.copy(name = CUT_NAME), stored)
            assertArrayEquals(
                byteArrayOf(1, 2, 3),
                app.db
                    .listItemDao()
                    .photo(ACCOUNT_A, milk.id)
                    ?.photoData,
            )
        }

    // Personal lists: kept whole until the backup takes them, as iOS's are

    @Test
    fun `a personal list keeps its full text until a backup takes it, then is stored exactly as it was sent`() =
        runTest {
            val app = start { put(personal) }
            app.repository.rename(personal, LONG_LIST_NAME)
            app.repository.addItem(personal, tooLong(milk))
            runCurrent()
            // iOS cuts a personal list only in the backup's snapshot.
            assertEquals(LONG_LIST_NAME, app.list(personal).name)
            assertEquals(LONG_NAME, app.items(personal).single().name)
            assertTrue(backend.upserted.isEmpty())

            val lists = mutableListOf<JsonObject>()
            val items = mutableListOf<JsonObject>()
            val prefs = InMemoryPreferenceStore()
            PersonalBackup.syncAll(app.auth, app.sharedStore, prefs, PersonalBackup.Uploader({ lists += it }, { items += it }))
            runCurrent()

            val stored = app.list(personal)
            val storedItem = app.items(personal).single()
            assertEquals(CUT_LIST_NAME, stored.name)
            assertCut(storedItem)
            // A backup row: sole-writer, its tree structure only once set (M5 §4.10, ServicesSupabaseService.swift:37-40).
            assertEquals(listOf(SupabaseRows.list(stored, ACCOUNT_A, soleWriter = true, backup = true)), lists)
            assertEquals(listOf(SupabaseRows.item(storedItem, personal.id, ACCOUNT_A, soleWriter = true)), items)
            // Nothing else on the list moved: the cut isn't an edit.
            assertEquals(now, stored.updatedAt)

            // The next backup finds nothing new.
            lists.clear()
            PersonalBackup.syncAll(app.auth, app.sharedStore, prefs, PersonalBackup.Uploader({ lists += it }, { items += it }))
            assertTrue(lists.isEmpty())
        }

    private companion object {
        /** Five scalars: man, ZWJ, woman, ZWJ, girl. */
        const val FAMILY = "👨‍👩‍👧"
        val LONG_NAME = "n".repeat(998) + FAMILY + " and the rest"
        val CUT_NAME = "n".repeat(998)
        val LONG_LIST_NAME = "L".repeat(997) + "é" + FAMILY + "!"
        val CUT_LIST_NAME = "L".repeat(997) + "é"
        val LONG_NOTES = "x".repeat(9_996) + FAMILY
        val CUT_NOTES = "x".repeat(9_996)
        val LONG_PERSON = "p".repeat(199) + FAMILY
        val CUT_PERSON = "p".repeat(199)
    }
}
