package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.PersonalBackup
import com.mwbm.clearlist.core.data.SharedListAccountTransitions
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import com.mwbm.clearlist.core.database.entity.RecipeEntity
import com.mwbm.clearlist.core.datastore.DataStorePreferenceStore
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SharedPullCursor
import com.mwbm.clearlist.core.sync.UniversalColumns
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * The real `SharedListSyncEngine` (and `PersonalBackup`) over the Room and
 * DataStore stores the app uses, against the engine tests' scripted server.
 * Each [App] is one process: a database file and preference files on disk,
 * so [App.quit] and a new [launch] are a relaunch. Room and DataStore run on
 * the test scheduler, so `runCurrent()` lets every write and request finish.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class EngineOverRoomTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val sessions: SessionStore = InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase()))
    private val opened = mutableListOf<ClearlistDatabase>()

    inner class App(
        val db: ClearlistDatabase,
        val prefs: DataStorePreferenceStore,
        val auth: AuthClient,
        val engine: SharedListSyncEngine,
        private val process: Job,
    ) {
        val store = RoomSharedListStore(db)

        /** The process ends: whatever reached the disk is all the next launch finds. */
        suspend fun quit() {
            process.cancelAndJoin()
            db.close()
        }
    }

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    /** Signing in as account B: the token exchange, then the profile upsert. */
    private val signInAsB =
        HttpTransport { request, _ ->
            if ("grant_type=id_token" in request.url.toString()) {
                HttpResponse(
                    200,
                    """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"${ACCOUNT_B.uppercase()}"}}""",
                )
            } else {
                HttpResponse(201, "")
            }
        }

    /**
     * Starts the app over what's on disk: [seed] writes to the database first
     * (as earlier sessions would have), then the engine starts up, offline
     * unless asked, so each test decides what the server answers.
     */
    private suspend fun TestScope.launch(
        offline: Boolean = true,
        seed: suspend RoomSharedListStore.(ClearlistDatabase) -> Unit = {},
    ): App {
        val process = Job(backgroundScope.coroutineContext.job)
        val scope = CoroutineScope(backgroundScope.coroutineContext + process)
        val db =
            Room
                .databaseBuilder(context, ClearlistDatabase::class.java, ClearlistDatabase.FILE_NAME)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        val prefs = DataStorePreferenceStore.open(File(folder.root, "datastore"), scope)
        lateinit var engine: SharedListSyncEngine
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                signInAsB,
                sessions,
                scope,
                SharedListAccountTransitions(scope) { engine },
            )
        val store = RoomSharedListStore(db)
        store.seed(db)
        engine = SharedListSyncEngine(auth, backend, store, prefs, scope)
        backend.offline = offline
        engine.configure()
        runCurrent()
        backend.offline = false
        backend.calls.clear()
        backend.pulls.clear()
        return App(db, prefs, auth, engine, process)
    }

    private fun sharedList(
        scope: String = ACCOUNT_A,
        id: UUID = LIST,
        name: String = "Party",
        role: ShareRole = ShareRole.EDITOR,
    ) = ClearList(id = id, name = name, isSharedRemotely = true, sharedAccountScope = scope, shareRole = role, shareOwnerId = "owner")

    private fun row(
        item: ListItem,
        listId: UUID = LIST,
        updatedAt: String = "2026-10-28T12:00:00.000001+00:00",
        name: String = item.name,
        quantity: Double = item.quantity,
        deletedAt: String? = null,
    ) = RemoteListItem(
        id = item.id.toString(),
        listId = listId.toString(),
        name = name,
        emoji = item.emoji,
        quantity = quantity,
        unit = item.unit,
        category = item.category.raw,
        sortOrder = item.sortOrder,
        isChecked = item.isChecked,
        deletedAt = deletedAt,
        updatedAt = updatedAt,
        lastModifiedBy = "someone-else",
    )

    private fun serverList(list: ClearList) =
        RemoteList(
            id = list.id.toString(),
            userId = "owner",
            name = list.name,
            emoji = list.emoji,
            listType = list.listType.raw,
            accentColorHex = list.accentColorHex,
            updatedAt = "2026-10-28T12:00:00+00:00",
        )

    private fun JsonObject.string(key: String) = (this[key] as? JsonPrimitive)?.content

    /** iOS `UniversalResendTests`: written before the columns are seen, sent once they are, with no further edit. */
    @Test
    fun `details and a purpose written too early are sent without another edit`() =
        runTest {
            UniversalColumns.live = false
            try {
                val tile = ListItem(id = MILK, name = "Tile")
                val app = launch { saveList(sharedList(role = ShareRole.OWNER)) }
                val written = tile.copy(factsJson = "{\"v\":1,\"type\":\"tile\"}")
                val list = sharedList(role = ShareRole.OWNER).copy(purpose = "Bathroom ideas")
                app.store.saveList(list)
                app.store.saveItem(LIST, written, ACCOUNT_A)
                app.engine.pushItem(written, list)
                app.engine.pushListMetadata(list)
                runCurrent()
                app.engine.flushQueues()
                runCurrent()

                fun sent() = (backend.upserted + backend.patches.map { it.second } + backend.metadataPatches.map { it.second }).toString()
                assertFalse(sent().contains("tile\""))
                assertFalse(sent().contains("Bathroom ideas"))

                backend.onProbe = { UniversalColumns.seen() }
                app.engine.flushQueues()
                runCurrent()
                assertTrue(sent(), backend.patches.any { "facts" in it.second })
                assertTrue(sent(), backend.metadataPatches.any { it.second.string("purpose") == "Bathroom ideas" })
                app.quit()
            } finally {
                UniversalColumns.live = false
            }
        }

    @Test
    fun `sharing a personal list uploads it and keeps it, its photo and its recipe under the account`() =
        runTest {
            val app = launch()
            val list = ClearList(id = LIST, name = "Party")
            val milk = ListItem(id = MILK, name = "Milk")
            app.store.saveList(list)
            app.store.saveItem(LIST, milk, ACCOUNT_A)
            app.db.listItemDao().upsertPhoto(ListItemPhotoEntity(PERSONAL_SCOPE, MILK, byteArrayOf(1, 2, 3)))
            app.db.recipeDao().upsert(RecipeEntity(id = RECIPE, name = "Pancakes", listAccountScope = PERSONAL_SCOPE, listId = LIST))

            val invite = app.engine.shareList(LIST)
            runCurrent()

            assertEquals(LIST.toString(), invite.listId)
            assertEquals(listOf("listRows", "listRow", "owner", "upsert", "invite"), backend.requests())
            assertEquals("Sam", backend.upserted.single().string("added_by"))
            val stored = app.store.list(LIST, ACCOUNT_A)!!
            assertEquals(ShareRole.OWNER, stored.shareRole)
            assertEquals(ACCOUNT_A, stored.sharedAccountScope)
            assertNull(app.db.clearListDao().list(PERSONAL_SCOPE, LIST))
            assertEquals(
                "Sam",
                app.store
                    .item(MILK, ACCOUNT_A)
                    ?.item
                    ?.addedBy,
            )
            assertEquals(
                3,
                app.db
                    .listItemDao()
                    .photo(ACCOUNT_A, MILK)
                    ?.photoData
                    ?.size,
            )
            assertEquals(
                ACCOUNT_A,
                app.db
                    .recipeDao()
                    .recipe(RECIPE)
                    ?.listAccountScope,
            )
            // The baselines the upload established are in A's own preference file.
            assertNotNull(app.prefs.getString("clearlist.coopQueue.$ACCOUNT_A.itemJournal"))
            assertTrue(File(folder.root, "datastore/clearlist.scope.$ACCOUNT_A.preferences_pb").isFile)
        }

    @Test
    fun `a pull applies the server's rows to Room and its cursor survives a relaunch`() =
        runTest {
            val milk = ListItem(id = MILK, name = "Milk")
            val gone = ListItem(id = UUID.randomUUID(), name = "Gone", sortOrder = 1)
            val bread = ListItem(id = UUID.randomUUID(), name = "Bread", sortOrder = 2)
            val first =
                launch {
                    saveList(sharedList())
                    saveItem(LIST, milk, ACCOUNT_A)
                    saveItem(LIST, gone, ACCOUNT_A)
                }
            backend.remoteLists[LIST] = serverList(sharedList())
            backend.remoteItems[LIST] =
                listOf(
                    row(milk, name = "Oat milk", updatedAt = "2026-10-28T12:00:00.000001+00:00"),
                    row(gone, updatedAt = "2026-10-28T12:00:01+00:00", deletedAt = "2026-10-28T12:00:01+00:00"),
                    row(bread, updatedAt = "2026-10-28T12:00:05.123456+00:00"),
                )

            first.engine.reconcile(LIST)
            runCurrent()

            assertEquals(listOf("Oat milk", "Bread"), first.store.items(LIST, ACCOUNT_A).map { it.name })
            assertEquals(Instant.parse("2026-10-28T12:00:05.123456Z"), SharedPullCursor(first.prefs, ACCOUNT_A).lastSync(LIST))
            first.quit()

            val second = launch()
            second.engine.reconcile(LIST)
            runCurrent()
            // The next pull starts where the last completed one ended, to the microsecond.
            assertEquals(listOf<Pair<UUID, Instant?>>(LIST to Instant.parse("2026-10-28T12:00:05.123456Z")), backend.pulls)
            assertEquals(listOf("Oat milk", "Bread"), second.store.items(LIST, ACCOUNT_A).map { it.name })
        }

    @Test
    fun `offline edits wait in the journal and go out in order once back online`() =
        runTest {
            val list = sharedList()
            val milk = ListItem(id = MILK, name = "Milk")
            val eggs = ListItem(id = EGGS, name = "Eggs", sortOrder = 1)
            backend.remoteLists[LIST] = serverList(list)
            backend.remoteItems[LIST] = listOf(row(milk), row(eggs))
            val app =
                launch(offline = false) {
                    saveList(list)
                    saveItem(LIST, milk, ACCOUNT_A)
                    saveItem(LIST, eggs, ACCOUNT_A)
                }

            backend.offline = true
            val renamed = list.copy(name = "Birthday")
            app.store.saveList(renamed)
            app.engine.pushListMetadata(renamed)
            app.engine.itemWillBeDeleted(eggs, renamed)
            app.store.deleteItem(EGGS, ACCOUNT_A)
            val more = milk.copy(quantity = 6.0)
            app.store.saveItem(LIST, more, ACCOUNT_A)
            app.engine.pushItem(more, renamed)
            runCurrent()
            assertTrue(backend.requests().isEmpty())
            assertTrue(app.engine.hasUnsentItems(LIST))

            backend.offline = false
            app.engine.flushQueues()
            runCurrent()
            assertEquals(listOf("metadata", "delete", "patch"), backend.requests())
            assertEquals(
                "Birthday",
                backend.metadataPatches
                    .single()
                    .second
                    .string("name"),
            )
            assertEquals(JsonObject(mapOf("quantity" to JsonPrimitive(6.0))), backend.patches.single().second)
            assertFalse(app.engine.hasUnsentItems(LIST))
        }

    /**
     * iOS `ItemLinkTests.aBaselineSavedOnAPulledItemIsPushed` (M9e §3.1): a starting price saved on an item a pull wrote (the
     * Link section's load, or a first check) goes out as one PATCH of the four columns alone. Android's engine diffs the
     * item's fields against the server's, where iOS hashes them for its echo check.
     */
    @Test
    fun `a baseline saved on a pulled item is pushed`() =
        runTest {
            val list = sharedList()
            val link = "https://www.johnlewis.com/le-creuset-casserole/p123"
            val casserole = ListItem(id = MILK, name = "Casserole")
            backend.remoteLists[LIST] = serverList(list)
            backend.remoteItems[LIST] = listOf(row(casserole).copy(link = link))
            val app = launch(offline = false) { saveList(list) }
            app.engine.reconcile(LIST)
            runCurrent()
            val pulled = app.store.items(LIST, ACCOUNT_A).single()
            assertEquals(link, pulled.link)
            assertNull(pulled.linkPrice)
            backend.calls.clear()

            val baseline = LinkPriceBaseline(23_900, "GBP", Instant.parse("2026-10-03T09:41:00Z"), "427696a74965f92b")
            val priced = pulled.copy(linkPrice = baseline)
            app.store.saveItem(LIST, priced, ACCOUNT_A)
            app.engine.itemEdited(priced, list)
            app.engine.flushQueues()
            runCurrent()
            val patch = backend.patches.single().second
            assertEquals(setOf("link_price_minor", "link_price_currency", "link_price_at", "link_price_key"), patch.keys)
            assertEquals("427696a74965f92b", patch.string("link_price_key"))
            assertEquals("2026-10-03T09:41:00Z", patch.string("link_price_at"))
            assertEquals(
                baseline,
                app.store
                    .items(LIST, ACCOUNT_A)
                    .single()
                    .linkPrice,
            )
        }

    @Test
    fun `no request leaves before its journal entry is on disk`() =
        runTest {
            val list = sharedList()
            val milk = ListItem(id = MILK, name = "Milk")
            backend.remoteLists[LIST] = serverList(list)
            backend.remoteItems[LIST] = listOf(row(milk))
            val app =
                launch(offline = false) {
                    saveList(list)
                    saveItem(LIST, milk, ACCOUNT_A)
                }
            val preferences = File(folder.root, "datastore")
            assertTrue(preferences.setWritable(false))
            try {
                val more = milk.copy(quantity = 2.0)
                app.store.saveItem(LIST, more, ACCOUNT_A)
                app.engine.pushItem(more, list)
                runCurrent()
                // Online, but the journal couldn't be saved: sending now could lose the edit to a crash.
                assertTrue(backend.requests().isEmpty())
                assertTrue(app.engine.hasUnsentItems(LIST))
            } finally {
                preferences.setWritable(true)
            }
            app.engine.flushQueues()
            runCurrent()
            assertEquals(listOf("patch"), backend.requests())
            assertFalse(app.engine.hasUnsentItems(LIST))
        }

    @Test
    fun `a relaunch restores the queues from disk and puts lost edits back on the rows`() =
        runTest {
            val list = sharedList()
            val milk = ListItem(id = MILK, name = "Milk")
            val eggs = ListItem(id = EGGS, name = "Eggs", sortOrder = 1)
            backend.remoteLists[LIST] = serverList(list)
            backend.remoteItems[LIST] = listOf(row(milk), row(eggs))
            val first =
                launch(offline = false) {
                    saveList(list)
                    saveItem(LIST, milk, ACCOUNT_A)
                    saveItem(LIST, eggs, ACCOUNT_A)
                }

            backend.offline = true
            first.engine.itemWillBeDeleted(eggs, list)
            first.store.deleteItem(EGGS, ACCOUNT_A)
            val renamed = milk.copy(name = "Oat milk")
            first.store.saveItem(LIST, renamed, ACCOUNT_A)
            first.engine.pushItem(renamed, list)
            val added = ListItem(name = "Bread", sortOrder = 2)
            first.store.saveItem(LIST, added, ACCOUNT_A)
            first.engine.itemAdded(added, list)
            runCurrent()
            assertTrue(backend.requests().isEmpty())
            // The process dies; say the database lost the last writes but the journal had reached the disk.
            first.store.saveItem(LIST, milk, ACCOUNT_A)
            first.store.deleteItem(added.id, ACCOUNT_A)
            first.quit()

            backend.offline = true
            val second = launch()
            assertEquals(listOf("Oat milk", "Bread"), second.store.items(LIST, ACCOUNT_A).map { it.name })
            assertTrue(second.engine.hasUnsentItems(LIST))
            second.engine.flushQueues()
            runCurrent()
            assertEquals(listOf("delete", "patch", "upsert"), backend.requests())
            assertEquals(JsonObject(mapOf("name" to JsonPrimitive("Oat milk"))), backend.patches.single().second)
            assertEquals("Bread", backend.upserted.single().string("name"))
            assertFalse(second.engine.hasUnsentItems(LIST))
        }

    /**
     * Crossing out (docs/plans/designs/M2-cross-out.md §9.2; iOS `offlineCrossOutSurvivesRestartAndMergesARemoteRename`
     * end to end): a cross-out made offline is journalled with who and when, survives the process dying (even when the
     * row lost it), and goes out after a relaunch as the pair alone.
     */
    @Test
    fun `a crossed-out item survives a restart in the journal and replays`() =
        runTest {
            val list = sharedList()
            val milk = ListItem(id = MILK, name = "Milk")
            backend.remoteLists[LIST] = serverList(list)
            backend.remoteItems[LIST] = listOf(row(milk))
            val first =
                launch(offline = false) {
                    saveList(list)
                    saveItem(LIST, milk, ACCOUNT_A)
                }

            backend.offline = true
            val crossed = milk.withCrossedOut(true, "Sam", Instant.parse("2026-11-07T09:00:00.400Z"))
            first.store.saveItem(LIST, crossed, ACCOUNT_A)
            first.engine.pushItem(crossed, list)
            runCurrent()
            assertTrue(backend.requests().isEmpty())
            // The process dies; say the database lost the cross-out but the journal had reached the disk.
            first.store.saveItem(LIST, milk, ACCOUNT_A)
            first.quit()

            backend.offline = true
            val second = launch()
            val restored = second.store.items(LIST, ACCOUNT_A).single()
            assertTrue(restored.isCrossedOut)
            assertEquals("Sam", restored.crossedOutBy)
            assertEquals(Instant.parse("2026-11-07T09:00:00Z"), restored.crossedOutAt)
            assertTrue(second.engine.hasUnsentItems(LIST))
            second.engine.flushQueues()
            runCurrent()
            assertEquals(listOf("patch"), backend.requests())
            assertEquals(
                JsonObject(mapOf("crossed_out_at" to JsonPrimitive("2026-11-07T09:00:00Z"), "crossed_out_by" to JsonPrimitive("Sam"))),
                backend.patches.single().second,
            )
            assertFalse(second.engine.hasUnsentItems(LIST))
        }

    @Test
    fun `stop sharing keeps the list as a personal copy with new ids, its photo and recipe, and backs it up under the new id`() =
        runTest {
            val app = launch()
            val milk = ListItem(id = MILK, name = "Milk")
            app.store.saveList(sharedList(role = ShareRole.OWNER).copy(backupAccountScope = ACCOUNT_A))
            app.store.saveItem(LIST, milk, ACCOUNT_A)
            app.db.listItemDao().upsertPhoto(ListItemPhotoEntity(ACCOUNT_A, MILK, byteArrayOf(9)))
            app.db.recipeDao().upsert(RecipeEntity(id = RECIPE, name = "Pancakes", listAccountScope = ACCOUNT_A, listId = LIST))

            val newId = app.engine.stopSharing(LIST)
            runCurrent()

            assertEquals(listOf("unshare"), backend.requests())
            assertNull(app.store.list(LIST, ACCOUNT_A))
            val detached = app.store.list(newId, ACCOUNT_A)!!
            assertFalse(detached.isSharedRemotely)
            val item = app.store.items(newId, ACCOUNT_A).single()
            assertEquals("Milk", item.name)
            assertTrue(item.id != MILK)
            assertTrue(
                byteArrayOf(9).contentEquals(
                    app.db
                        .listItemDao()
                        .photo(PERSONAL_SCOPE, item.id)
                        ?.photoData,
                ),
            )
            assertEquals(
                newId,
                app.db
                    .recipeDao()
                    .recipe(RECIPE)
                    ?.listId,
            )

            val lists = mutableListOf<JsonObject>()
            val items = mutableListOf<JsonObject>()
            PersonalBackup.syncAll(app.auth, app.store, app.prefs, PersonalBackup.Uploader({ lists += it }, { items += it }))
            assertEquals(listOf(newId.toString()), lists.map { it.string("id") })
            assertEquals(listOf(item.id.toString()), items.map { it.string("id") })
            assertNotNull(app.prefs.getString(PersonalBackup.ledgerKey(ACCOUNT_A)))
        }

    @Test
    fun `an account switch keeps each account's copy, queue and preference file to itself`() =
        runTest {
            val milk = ListItem(id = MILK, name = "Milk")
            val app =
                launch {
                    saveList(sharedList(ACCOUNT_A, name = "A's copy"))
                    saveItem(LIST, milk, ACCOUNT_A)
                    saveList(sharedList(ACCOUNT_B, name = "B's copy"))
                    saveItem(LIST, milk, ACCOUNT_B)
                }

            backend.offline = true
            val aEdit = milk.copy(quantity = 3.0)
            app.store.saveItem(LIST, aEdit, ACCOUNT_A)
            app.engine.pushItem(aEdit, app.store.list(LIST, ACCOUNT_A)!!)
            runCurrent()

            app.auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce")
            runCurrent()
            assertEquals(ACCOUNT_B, app.auth.accountScope)
            backend.calls.clear()

            // B edits its own copy; A's copy and A's unsent edit are untouched.
            backend.offline = false
            val bList = app.store.list(LIST, ACCOUNT_B)!!
            assertEquals("B's copy", bList.name)
            val bEdit = milk.copy(name = "Oat milk")
            app.store.saveItem(LIST, bEdit, ACCOUNT_B)
            app.engine.pushItem(bEdit, bList)
            runCurrent()
            assertEquals(listOf("patch"), backend.requests())
            assertEquals(JsonObject(mapOf("name" to JsonPrimitive("Oat milk"))), backend.patches.single().second)
            assertEquals(
                3.0,
                app.store
                    .item(MILK, ACCOUNT_A)
                    ?.item
                    ?.quantity,
            )
            assertEquals(
                "Milk",
                app.store
                    .item(MILK, ACCOUNT_A)
                    ?.item
                    ?.name,
            )
            assertTrue(app.prefs.getString("clearlist.coopQueue.$ACCOUNT_A.itemJournal")!!.contains("3.0"))
            assertTrue(File(folder.root, "datastore/clearlist.scope.$ACCOUNT_B.preferences_pb").isFile)

            // B's deletion takes only B's copy and B's keys.
            app.engine.removeDeletedAccountData(ACCOUNT_B)
            runCurrent()
            assertNull(app.store.list(LIST, ACCOUNT_B))
            assertTrue(app.prefs.keys("clearlist.").none { ACCOUNT_B in it })
            assertEquals("A's copy", app.store.list(LIST, ACCOUNT_A)?.name)
            assertNotNull(app.prefs.getString("clearlist.coopQueue.$ACCOUNT_A.itemJournal"))
            app.quit()
            // Nothing of B is left on disk once the next launch has tidied up.
            sessionsBackToA()
            launch()
            assertFalse(File(folder.root, "datastore/clearlist.scope.$ACCOUNT_B.preferences_pb").exists())
        }

    @Test
    fun `back as the first account after a relaunch, its unsent edit goes out`() =
        runTest {
            val milk = ListItem(id = MILK, name = "Milk")
            val first =
                launch {
                    saveList(sharedList(ACCOUNT_A))
                    saveItem(LIST, milk, ACCOUNT_A)
                }
            backend.offline = true
            val aEdit = milk.copy(quantity = 3.0)
            first.store.saveItem(LIST, aEdit, ACCOUNT_A)
            first.engine.pushItem(aEdit, first.store.list(LIST, ACCOUNT_A)!!)
            runCurrent()
            first.auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce")
            runCurrent()
            first.quit()

            sessionsBackToA()
            val second = launch()
            assertEquals(ACCOUNT_A, second.auth.accountScope)
            second.engine.flushQueues()
            runCurrent()
            assertEquals(listOf("patch"), backend.requests())
            assertEquals(JsonObject(mapOf("quantity" to JsonPrimitive(3.0))), backend.patches.single().second)
        }

    @Test
    fun `a member removed while away keeps an archived read-only copy in Room`() =
        runTest {
            val app =
                launch {
                    saveList(sharedList())
                    saveItem(LIST, ListItem(id = MILK, name = "Milk"), ACCOUNT_A)
                }
            backend.members = listOf(ListShareMember("row-owner", LIST.toString(), "owner", "owner"))
            app.engine.refreshMembers(LIST)
            runCurrent()
            val revoked = app.store.list(LIST, ACCOUNT_A)!!
            assertEquals(ShareRole.REVOKED, revoked.shareRole)
            assertTrue(revoked.isArchived)
            assertEquals(listOf("Milk"), app.store.items(LIST, ACCOUNT_A).map { it.name })
        }

    @Test
    fun `an item deletion interrupted by the app dying is found at the next launch`() =
        runTest {
            val first = launch()
            PendingItemDelete(first.prefs).record(MILK)
            runCurrent()
            first.quit()
            assertEquals(MILK, PendingItemDelete(launch().prefs).takeInterrupted())
        }

    /** The session store as signing out of B and back into A leaves it. */
    private fun sessionsBackToA() {
        sessions.saveState(
            com.mwbm.clearlist.core.network
                .PersistedAuthState(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase())),
        )
    }

    private companion object {
        val LIST: UUID = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val MILK: UUID = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val EGGS: UUID = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val RECIPE: UUID = UUID.fromString("44444444-4444-4444-8444-444444444444")
    }
}
