package com.mwbm.clearlist.feature.home

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListDeleterFactory
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.entity.HouseholdMemberEntity
import com.mwbm.clearlist.core.featureslogic.OpenListRequest
import com.mwbm.clearlist.core.featureslogic.OpenTotals
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * Home's view model over the real Room store, repository and sync engine (against the engine's scripted server):
 * what it shows and in what order, search, counts, lists hidden while a delete waits, and the open-list request.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class HomeViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val settings = InMemoryAppSettings()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")
    private var now: Instant = t0.plusSeconds(3_600)

    private val accountA = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val accountB = "a0b1c2d3-e4f5-4a6b-8c7d-9e0f1a2b3c4d"

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private val groceries = ClearList(id = id(1), name = "Groceries", isPinned = true, createdAt = t0, updatedAt = t0)
    private val party = ClearList(id = id(2), name = "Party", createdAt = t0, updatedAt = t0.plusSeconds(60))
    private val old = ClearList(id = id(3), name = "Old", createdAt = t0, updatedAt = t0)
    private val basics = ClearList(id = id(4), name = "Basics", isTemplate = true, createdAt = t0, updatedAt = t0)
    private val done = ClearList(id = id(5), name = "Done", isArchived = true, createdAt = t0, updatedAt = t0)
    private val ours =
        ClearList(
            id = id(6),
            name = "Ours",
            isSharedRemotely = true,
            sharedAccountScope = accountA,
            shareRole = ShareRole.EDITOR,
            createdAt = t0,
            updatedAt = t0.minusSeconds(60),
        )
    private val theirs = ours.copy(id = id(7), name = "Theirs", sharedAccountScope = accountB, updatedAt = t0.plusSeconds(600))
    private val milk = ListItem(id = id(10), name = "Milk", createdAt = t0)
    private val eggs = ListItem(id = id(11), name = "Eggs", isChecked = true, sortOrder = 1, createdAt = t0)

    private class Home(
        val vm: HomeViewModel,
        val store: RoomListStore,
        val repository: ListRepository,
    )

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    /** Home for [account] over what [seed] stored; Room, the engine and the view model all run on the test scheduler. */
    private suspend fun TestScope.home(
        account: String? = accountA,
        seed: suspend RoomListStore.(ClearlistDatabase) -> Unit = {},
    ): Home {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        val store = RoomListStore(db)
        store.seed(db)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(account?.let { SupabaseSession("jwt", "r", 4_102_444_800, it.uppercase()) }),
                backgroundScope,
            )
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        backend.offline = true
        engine.configure()
        val repository = ListRepository(store, engine, auth, clock = { now })
        val vm = HomeViewModel(store, auth, settings, ListDeleterFactory(repository, backgroundScope))
        runCurrent()
        return Home(vm, store, repository)
    }

    private val Home.content get() = vm.state.value.content

    private fun Home.names(section: List<ClearList>) = section.map { it.name }

    @Test
    fun `Home shows this account's lists in iOS's order, with their counts and the archive's`() =
        runTest {
            val home =
                home {
                    insertList(groceries, listOf(milk, eggs))
                    for (list in listOf(party, old, basics, done, ours, theirs)) insertList(list)
                }

            val state = home.vm.state.value
            assertTrue(state.loaded)
            val sections = home.content.sections
            assertEquals(listOf("Groceries"), home.names(sections.pinned))
            assertEquals(listOf("Party", "Old", "Ours"), home.names(sections.regular))
            assertEquals(listOf("Basics"), home.names(sections.templates))
            assertTrue(home.content.hasAnyLists)
            assertEquals(1, home.content.archivedCount)
            assertEquals(2, home.content.stats(groceries).totalCount)
            assertEquals(1, home.content.stats(groceries).uncheckedCount)
            assertEquals(OpenTotals(remaining = 1, lists = 4), home.content.openTotals)
            assertEquals("Groceries", home.content.primaryWritableList?.name)
        }

    @Test
    fun `signed out, Home shows only personal lists`() =
        runTest {
            val home =
                home(account = null) {
                    insertList(party)
                    insertList(ours)
                }
            assertEquals(listOf("Party"), home.names(home.content.lists))
        }

    @Test
    fun `with no lists Home is empty, and a template alone is something to show`() =
        runTest {
            val home = home()
            assertTrue(home.vm.state.value.loaded)
            assertFalse(home.content.hasAnyLists)
            // A template alone is something to show.
            home.store.insertList(basics)
            runCurrent()
            assertTrue(home.content.hasAnyLists)
            assertTrue(home.content.lists.isEmpty())
        }

    @Test
    fun `Home follows every write`() =
        runTest {
            val home =
                home {
                    insertList(party, listOf(milk))
                    insertList(old)
                }
            assertEquals(listOf("Party", "Old"), home.names(home.content.sections.regular))

            home.repository.addItem(old, eggs.copy(isChecked = false))
            runCurrent()
            // Adding an item updates the list, which moves it to the top.
            assertEquals(listOf("Old", "Party"), home.names(home.content.sections.regular))
            assertEquals(1, home.content.stats(old).uncheckedCount)

            home.repository.toggle(party, milk.id)
            home.repository.setPinned(party, true)
            runCurrent()
            assertEquals(listOf("Party"), home.names(home.content.sections.pinned))
            assertEquals(0, home.content.stats(party).uncheckedCount)

            home.repository.archive(old, null)
            runCurrent()
            assertTrue(
                home.content.sections.regular
                    .isEmpty(),
            )
            assertEquals(1, home.content.archivedCount)
        }

    @Test
    fun `search finds lists by name, then lists holding matching items, or says nothing matched`() =
        runTest {
            val home =
                home {
                    insertList(groceries, listOf(milk))
                    insertList(party, listOf(ListItem(id = id(12), name = "Milkshake")))
                    insertList(basics)
                }

            home.vm.search("GROC")
            runCurrent()
            assertEquals(listOf("Groceries"), home.names(home.content.sections.pinned))
            assertTrue(
                home.content.sections.regular
                    .isEmpty(),
            )

            home.vm.search("milk")
            runCurrent()
            assertEquals(
                listOf("Groceries", "Party"),
                home.content.sections.itemMatches
                    .map { it.list.name },
            )
            assertFalse(home.vm.state.value.showsNoResults)

            home.vm.search("zebra")
            runCurrent()
            assertTrue(home.vm.state.value.showsNoResults)
            assertEquals("zebra", home.vm.state.value.query)
            // Counts and the header's totals don't follow the search.
            assertEquals(OpenTotals(remaining = 2, lists = 2), home.content.openTotals)
        }

    @Test
    fun `the items given to the user count by household name on personal lists`() =
        runTest {
            val home =
                home { db ->
                    db.householdMemberDao().upsert(HouseholdMemberEntity(id = id(40), name = "Xavi", isCurrentUser = true, createdAt = t0))
                    insertList(groceries, listOf(milk.copy(assignedTo = "Xavi"), ListItem(id = id(13), name = "Bread", assignedTo = "Sam")))
                    insertList(ours, listOf(milk.copy(id = id(14), assignedTo = "Me", assignedToUserId = accountA.uppercase())))
                }
            assertEquals(1, home.content.yours(groceries))
            assertEquals(1, home.content.yours(ours))
        }

    @Test
    fun `a list waiting out its delete is hidden, and back after Undo`() =
        runTest {
            val home = home { insertList(party) }

            home.vm.delete(party)
            runCurrent()
            assertTrue(home.content.lists.isEmpty())
            assertFalse(home.content.hasAnyLists)
            assertEquals(
                "Deleted “Party”",
                home.vm.state.value.pendingDelete
                    ?.message,
            )

            home.vm.undoDelete()
            runCurrent()
            assertEquals(listOf("Party"), home.names(home.content.lists))
            assertNull(home.vm.state.value.pendingDelete)

            home.vm.delete(party)
            home.vm.commitDelete()
            runCurrent()
            assertNull(home.store.list(party.key))
            assertTrue(home.content.lists.isEmpty())
        }

    @Test
    fun `a list Home is asked to open opens once it is here, in either case, and the request is cleared`() =
        runTest {
            val home = home { insertList(groceries) }

            home.vm.openRequests.test {
                settings.set(AppSetting.OPEN_LIST_ID, groceries.id.toString().uppercase())
                runCurrent()
                assertEquals(groceries.id, awaitItem())
                assertEquals("", settings[AppSetting.OPEN_LIST_ID])

                // A list a join is still bringing: the request waits for it, retried on every change.
                settings.set(AppSetting.OPEN_LIST_ID, party.id.toString())
                runCurrent()
                advanceTimeBy(10.seconds)
                home.store.insertList(old)
                runCurrent()
                expectNoEvents()
                home.store.insertList(party)
                runCurrent()
                assertEquals(party.id, awaitItem())
                assertEquals("", settings[AppSetting.OPEN_LIST_ID])

                // The same list asked for again opens again.
                settings.set(AppSetting.OPEN_LIST_ID, party.id.toString())
                runCurrent()
                assertEquals(party.id, awaitItem())
                expectNoEvents()
            }
        }

    @Test
    fun `a template opens too, but not an archived list or another account's copy`() =
        runTest {
            val home =
                home {
                    insertList(basics)
                    insertList(done)
                    insertList(theirs)
                }
            home.vm.openRequests.test {
                for (list in listOf(done, theirs)) {
                    settings.set(AppSetting.OPEN_LIST_ID, list.id.toString())
                    runCurrent()
                    expectNoEvents()
                }
                settings.set(AppSetting.OPEN_LIST_ID, basics.id.toString())
                runCurrent()
                assertEquals(basics.id, awaitItem())
            }
        }

    @Test
    fun `a request that hasn't resolved after 30 seconds is dropped, and a new one starts its own 30 seconds`() =
        runTest {
            val home = home()
            home.vm.openRequests.test {
                settings.set(AppSetting.OPEN_LIST_ID, party.id.toString())
                runCurrent()
                advanceTimeBy(OpenListRequest.EXPIRY - 1.seconds)
                runCurrent()
                assertEquals(party.id.toString(), settings[AppSetting.OPEN_LIST_ID])

                settings.set(AppSetting.OPEN_LIST_ID, old.id.toString())
                runCurrent()
                advanceTimeBy(20.seconds)
                runCurrent()
                assertEquals(old.id.toString(), settings[AppSetting.OPEN_LIST_ID])
                advanceTimeBy(10.seconds + 1.seconds)
                runCurrent()
                assertEquals("", settings[AppSetting.OPEN_LIST_ID])

                // Dropped, it doesn't open when the list arrives later.
                home.store.insertList(old)
                runCurrent()
                expectNoEvents()
            }
        }
}
