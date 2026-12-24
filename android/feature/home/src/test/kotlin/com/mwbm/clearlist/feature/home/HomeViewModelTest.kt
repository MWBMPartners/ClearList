package com.mwbm.clearlist.feature.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.CalendarEvent
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.FakeCalendarEvents
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.HomeFeedStore
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListDeleterFactory
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TravelDetectionService
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAisleMemoryStore
import com.mwbm.clearlist.core.database.RoomHomeCardsStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.RoomUserCustomItemStore
import com.mwbm.clearlist.core.database.entity.HouseholdMemberEntity
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.CustomEmojiMapping
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ListTidy
import com.mwbm.clearlist.core.featureslogic.OpenListRequest
import com.mwbm.clearlist.core.featureslogic.OpenTotals
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.model.TripType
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
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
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

    /** The device's calendar (no access until a test gives it). */
    private val calendar = FakeCalendarEvents()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")
    private var now: Instant = t0.plusSeconds(3_600)

    /** The view model's clock: [now]. */
    private val clock =
        object : Clock() {
            override fun getZone(): ZoneId = ZoneOffset.UTC

            override fun withZone(zone: ZoneId?): Clock = this

            override fun instant(): Instant = now
        }

    private val accountA = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val accountB = "a0b1c2d3-e4f5-4a6b-8c7d-9e0f1a2b3c4d"

    private val groceries = ClearList(id = testId(1), name = "Groceries", isPinned = true, createdAt = t0, updatedAt = t0)
    private val party = ClearList(id = testId(2), name = "Party", createdAt = t0, updatedAt = t0.plusSeconds(60))
    private val old = ClearList(id = testId(3), name = "Old", createdAt = t0, updatedAt = t0)
    private val basics = ClearList(id = testId(4), name = "Basics", isTemplate = true, createdAt = t0, updatedAt = t0)
    private val done = ClearList(id = testId(5), name = "Done", isArchived = true, createdAt = t0, updatedAt = t0)
    private val ours =
        ClearList(
            id = testId(6),
            name = "Ours",
            isSharedRemotely = true,
            sharedAccountScope = accountA,
            shareRole = ShareRole.EDITOR,
            createdAt = t0,
            updatedAt = t0.minusSeconds(60),
        )
    private val theirs = ours.copy(id = testId(7), name = "Theirs", sharedAccountScope = accountB, updatedAt = t0.plusSeconds(600))
    private val milk = ListItem(id = testId(10), name = "Milk", createdAt = t0)
    private val eggs = ListItem(id = testId(11), name = "Eggs", isChecked = true, sortOrder = 1, createdAt = t0)

    private class Home(
        val vm: HomeViewModel,
        val store: RoomListStore,
        val repository: ListRepository,
        val db: ClearlistDatabase,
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
            inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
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
        val trips = TripRepository(RoomSharedListStore(db), engine, auth, { now })
        val vm =
            HomeViewModel(
                store,
                auth,
                settings,
                ListDeleterFactory(repository, backgroundScope, trips),
                repository,
                GroupRepository(store, repository, engine),
                trips,
                RoomHomeCardsStore(db),
                engine,
                RoomRememberedEmoji(db),
                RoomAisleMemoryStore(db),
                clock,
                TravelDetectionService(calendar, RoomHomeCardsStore(db), clock::instant) { ZoneOffset.UTC },
                RoomPurchaseHistoryStore(db),
                RoomUserCustomItemStore(db),
                HomeFeedStore(settings, clock),
                V2Switch(settings, true),
            )
        runCurrent()
        return Home(vm, store, repository, db)
    }

    private val Home.content get() = vm.state.value.content

    private fun Home.names(section: List<ClearList>) = section.map { it.name }

    @Test
    fun `a suggested folder is made with its lists, and Undo takes it back`() =
        runTest {
            val home = home { insertList(party) }
            home.vm.acceptSuggestion(ListTidy.Suggestion(null, "Food", listOf(party.id.toString()), listOf("word:food")))
            runCurrent()
            val filed = home.vm.state.value.filed!!
            assertEquals("Food", filed.folder.name)
            assertEquals(listOf(party.id), filed.lists)
            assertEquals(emptyList<String>(), home.names(home.content.sections.regular))

            home.vm.undoSuggestion()
            runCurrent()
            assertEquals(null, home.vm.state.value.filed)
            assertEquals(listOf(party.name), home.names(home.content.sections.regular))
            assertEquals(emptyList<ClearList>(), home.content.groups.map { it.group })
        }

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
                    insertList(party, listOf(ListItem(id = testId(12), name = "Milkshake")))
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
                    db.householdMemberDao().upsert(
                        HouseholdMemberEntity(id = testId(40), name = "Xavi", isCurrentUser = true, createdAt = t0),
                    )
                    insertList(
                        groceries,
                        listOf(milk.copy(assignedTo = "Xavi"), ListItem(id = testId(13), name = "Bread", assignedTo = "Sam")),
                    )
                    insertList(ours, listOf(milk.copy(id = testId(14), assignedTo = "Me", assignedToUserId = accountA.uppercase())))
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

    @Test
    fun `a widget link's request for a list that never opens is dropped with it`() =
        runTest {
            val home = home()
            home.vm.openRequests.test {
                // A list this device doesn't have: the request waits, then goes after 30 seconds (iOS `ListOpenAction.clear`).
                val missing = "00000000-0000-4000-a000-0000000000ee"
                settings.set(AppSetting.OPEN_LIST_ACTION, "$missing|add")
                settings.set(AppSetting.OPEN_LIST_ID, missing)
                runCurrent()
                advanceTimeBy(OpenListRequest.EXPIRY - 1.seconds)
                runCurrent()
                assertEquals("$missing|add", settings[AppSetting.OPEN_LIST_ACTION])
                advanceTimeBy(2.seconds)
                runCurrent()
                assertEquals("", settings[AppSetting.OPEN_LIST_ACTION])
                assertEquals("", settings[AppSetting.OPEN_LIST_ID])
            }
        }

    @Test
    fun `each row action writes the list through the repository`() =
        runTest {
            val home =
                home {
                    insertList(groceries, listOf(milk, eggs))
                    insertList(party)
                }
            home.vm.togglePin(party)
            home.vm.togglePermanent(party)
            runCurrent()
            val pinned = home.store.list(party.key)!!
            assertTrue(pinned.isPinned)
            assertTrue(pinned.isPermanent)

            home.vm.togglePin(pinned)
            home.vm.togglePermanent(pinned)
            home.vm.rename(groceries, "  Weekly shop ")
            runCurrent()
            assertFalse(home.store.list(party.key)!!.isPinned)
            assertFalse(home.store.list(party.key)!!.isPermanent)
            assertEquals("Weekly shop", home.store.list(groceries.key)!!.name)
            // A blank name changes nothing.
            home.vm.rename(groceries, "   ")
            runCurrent()
            assertEquals("Weekly shop", home.store.list(groceries.key)!!.name)

            home.vm.clearCollected(groceries)
            runCurrent()
            assertEquals(listOf("Milk"), home.store.items(groceries.key).map { it.name })

            home.vm.archive(party, "Seasonal")
            runCurrent()
            val archived = home.store.list(party.key)!!
            assertTrue(archived.isArchived)
            assertEquals("Seasonal", archived.archiveReason)
            assertEquals(1, home.content.archivedCount)
            assertEquals(listOf("Weekly shop"), home.names(home.content.lists))
        }

    /** iOS ClearlistUITests `testSwipeDeletesAListWithUndo`, at the view model: Undo brings it back, the window's end deletes it. */
    @Test
    fun testSwipeDeletesAListWithUndo() =
        runTest {
            val home = home { insertList(party) }
            for (pass in listOf("undo", "delete")) {
                home.vm.delete(party)
                runCurrent()
                assertTrue(pass, home.content.lists.isEmpty())
                assertEquals(
                    pass,
                    "Deleted “Party”",
                    home.vm.state.value.pendingDelete
                        ?.message,
                )
                if (pass == "undo") {
                    home.vm.undoDelete()
                    runCurrent()
                    assertEquals(listOf("Party"), home.names(home.content.lists))
                }
            }
            // Nothing is deleted until the 6 s window ends.
            advanceTimeBy(5.seconds)
            runCurrent()
            assertEquals("Party", home.store.list(party.key)?.name)
            advanceTimeBy(1.seconds + 1.seconds)
            runCurrent()
            assertNull(home.vm.state.value.pendingDelete)
            assertNull(home.store.list(party.key))
        }

    @Test
    fun `Buy Again offers the newest receipt from the last 30 days, until its card is dismissed`() =
        runTest {
            val receipt = Receipt(id = testId(30), storeName = "Tesco", receiptDate = now.minusSeconds(86_400), total = 12.0)
            val home =
                home { db ->
                    insertList(groceries)
                    db.receiptDao().save(
                        Receipt(id = testId(31), storeName = "Aldi", receiptDate = now.minusSeconds(40 * 86_400), total = 3.0).toEntity(),
                        emptyList(),
                    )
                }
            // Only an old receipt: no card.
            assertNull(home.vm.state.value.cards.buyAgain)

            home.db.receiptDao().save(receipt.toEntity(), emptyList())
            runCurrent()
            assertEquals(
                "Tesco",
                home.vm.state.value.cards.buyAgain
                    ?.storeName,
            )

            home.vm.dismissBuyAgain(receipt)
            runCurrent()
            assertNull(home.vm.state.value.cards.buyAgain)
            // iOS keeps the receipt's id as `uuidString`, upper case.
            assertEquals(receipt.id.toString().uppercase(), settings[AppSetting.BUY_AGAIN_DISMISSED_RECEIPT_ID])
        }

    @Test
    fun `a list finished half an hour ago is offered for archiving, until dismissed`() =
        runTest {
            val finished = party.copy(completedAt = now.minusSeconds(31 * 60))
            val fresh = old.copy(completedAt = now.minusSeconds(60))
            val home =
                home {
                    insertList(finished, listOf(eggs))
                    insertList(fresh, listOf(eggs.copy(id = testId(15))))
                }
            assertEquals(
                listOf("Party"),
                home.vm.state.value.cards.nudges
                    .map { it.name },
            )
            home.vm.dismissNudge(finished)
            runCurrent()
            assertTrue(
                home.vm.state.value.cards.nudges
                    .isEmpty(),
            )
        }

    @Test
    fun `a trip becomes a packing list, stored with the trip marked, and the card goes`() =
        runTest {
            val trip =
                DetectedTrip(
                    id = testId(50),
                    destination = "Lisbon",
                    startDate = now.plusSeconds(10 * 86_400),
                    endDate = now.plusSeconds(13 * 86_400),
                    tripTypeRaw = TripType.CITY.raw,
                    detectedAt = now,
                )
            val home = home { db -> db.detectedTripDao().upsert(trip.toEntity()) }
            assertEquals(
                "Lisbon",
                home.vm.state.value.cards.trip
                    ?.destination,
            )

            val list = home.vm.createPackingList(trip)
            runCurrent()
            assertEquals("Trip to Lisbon", home.store.list(list.key)?.name)
            assertEquals(ListType.PACKING, list.listType)
            assertTrue(home.store.items(list.key).isNotEmpty())
            assertNull(home.vm.state.value.cards.trip)
            assertEquals(
                list.id,
                home.db
                    .detectedTripDao()
                    .all()
                    .single()
                    .convertedListID,
            )

            // Travel Detection off: no card for a pending trip.
            home.db.detectedTripDao().upsert(trip.copy(id = testId(51)).toEntity())
            settings.set(AppSetting.TRAVEL_DETECTION_ENABLED, false)
            runCurrent()
            assertNull(home.vm.state.value.cards.trip)
        }

    /** iOS HomeView's `.task` (ViewsHomeView.swift:260-267): the calendar's trips become the card, once per event. */
    @Test
    fun `Home's calendar scan offers the next trip, only with Calendar Scanning on and the calendar readable`() =
        runTest {
            calendar.events +=
                CalendarEvent("7", "Flight to Lisbon", null, null, now.plusSeconds(10 * 86_400), now.plusSeconds(14 * 86_400), false)
            val home = home()

            // No access yet: nothing read.
            home.vm.scanCalendar()
            runCurrent()
            assertNull(home.vm.state.value.cards.trip)
            assertTrue(calendar.windows.isEmpty())

            // Calendar Scanning off: nothing read either.
            calendar.access = true
            settings.set(AppSetting.TRAVEL_DETECTION_ENABLED, false)
            home.vm.scanCalendar()
            runCurrent()
            assertTrue(calendar.windows.isEmpty())

            settings.set(AppSetting.TRAVEL_DETECTION_ENABLED, true)
            home.vm.scanCalendar()
            runCurrent()
            val trip = checkNotNull(home.vm.state.value.cards.trip)
            assertEquals("Lisbon", trip.destination)
            assertEquals("7", trip.calendarEventId)

            // Dismissed, it isn't offered again by the next scan.
            home.vm.dismissTrip(trip)
            runCurrent()
            home.vm.scanCalendar()
            runCurrent()
            assertNull(home.vm.state.value.cards.trip)
            assertEquals(
                1,
                home.db
                    .detectedTripDao()
                    .all()
                    .size,
            )
        }

    @Test
    fun `Compact's quick add adds a typed item to the chosen list, with the remembered emoji and the catalog's aisle`() =
        runTest {
            val home =
                home { db ->
                    insertList(groceries)
                    insertList(party)
                    db.customEmojiMappingDao().upsert(
                        CustomEmojiMapping(itemName = EmojiMemory.key("Milk"), emoji = "🥛", updatedAt = t0).toEntity(),
                    )
                }
            assertEquals(
                "Groceries",
                home.vm.state.value.quickAddTarget
                    ?.name,
            )
            assertTrue(home.vm.quickAdd(" Milk ", groceries))
            runCurrent()
            val added = home.store.items(groceries.key).single()
            assertEquals("Milk", added.name)
            assertEquals("🥛", added.emoji)
            assertEquals(AisleCategory.DAIRY, added.category)

            home.vm.chooseQuickAddList(party)
            runCurrent()
            assertEquals(
                "Party",
                home.vm.state.value.quickAddTarget
                    ?.name,
            )
            assertFalse(home.vm.quickAdd("   ", party))
        }

    @Test
    fun `Compact's quick add takes the usual amount and learns the item for Your Items, as the add bar does`() =
        runTest {
            // iOS `ListDetailView.addItem(named:to:smartSuggestions:in:)`, ViewsListDetailView.swift:1277-1291.
            val name = "Granny's chutney"
            val home =
                home { db ->
                    insertList(groceries)
                    insertList(party)
                    val purchases = RoomPurchaseHistoryStore(db)
                    // Three check-offs of 2 kg on a list: enough for the usual amount.
                    repeat(3) { day ->
                        val boughtAt = t0.minusSeconds(86_400L * (day + 1))
                        purchases.save(PurchaseRecord.create(name, 2.0, "kg", boughtAt, listName = "Groceries"))
                    }
                }
            assertTrue(home.vm.quickAdd(name, groceries))
            runCurrent()
            val added = home.store.items(groceries.key).single()
            assertEquals(2.0, added.quantity, 0.0)
            assertEquals("kg", added.unit)
            // Learnt for the list's type, as the add bar learns it.
            assertEquals(listOf(name), RoomUserCustomItemStore(home.db).forListType(groceries.listType).map { it.name })

            // With Smart Quantity Suggestions off, one each.
            settings.set(AppSetting.SMART_SUGGESTIONS, false)
            assertTrue(home.vm.quickAdd(name, party))
            runCurrent()
            val plain = home.store.items(party.key).single()
            assertEquals(1.0, plain.quantity, 0.0)
            assertEquals("each", plain.unit)
        }

    // Trips (holiday plan M5, design 3.3; iOS ViewsHomeView.swift `archiveShown`, ViewsArchivedListsView.swift restore)

    private val trip = ClearList(id = testId(30), name = "Spring tour", layout = TripLayout.ITINERARY, createdAt = t0, updatedAt = t0)
    private val stop =
        ClearList(
            id = testId(31),
            name = "London",
            layout = TripLayout.ITINERARY,
            parentListId = trip.id,
            rootListId = trip.id,
            isArchived = true,
            archiveReason = TripLayout.FILED_REASON,
            createdAt = t0,
            updatedAt = t0,
        )
    private val orphan =
        stop.copy(id = testId(32), name = "Paris", parentListId = testId(99), rootListId = testId(99), updatedAt = t0.plusSeconds(5))

    @Test
    fun `stops never show on home or in the archive`() =
        runTest {
            val home =
                home {
                    insertList(trip)
                    insertList(stop, listOf(milk))
                    insertList(orphan)
                }
            // Home lists the trip, never its stops.
            assertEquals(listOf("Spring tour"), home.names(home.content.sections.regular))
            // The archive lists no stop of a trip that is here; an orphan (its trip isn't) shows.
            assertEquals(
                listOf("Paris"),
                home.vm.state.value.archive.entries
                    .map { it.list.name },
            )
        }

    @Test
    fun `restoring an orphaned stop makes it an everyday list`() =
        runTest {
            val home =
                home {
                    insertList(trip)
                    insertList(orphan)
                }
            home.vm.restore(orphan)
            runCurrent()
            val restored = home.store.list(orphan.key)!!
            assertFalse(restored.isArchived)
            assertNull(restored.parentListId)
            assertNull(restored.rootListId)
            assertTrue(restored.isEverydayList)
            assertEquals(listOf("Paris", "Spring tour"), home.names(home.content.sections.regular).sorted())
            assertTrue(
                home.vm.state.value.archive.entries
                    .isEmpty(),
            )
        }

    // The archive (iOS ArchivedListsView, fed by Home's archive query and deleter)

    @Test
    fun `the archive shows this account's archived lists newest first, and restores one as an open list`() =
        runTest {
            val finished = done.copy(completedAt = t0, archiveReason = "Completed")
            val older = done.copy(id = testId(20), name = "Christmas", updatedAt = t0.minusSeconds(86_400), archiveReason = "Seasonal")
            val notOurs = theirs.copy(id = testId(21), name = "Their archive", isArchived = true)
            val home =
                home {
                    insertList(finished, listOf(milk, eggs))
                    insertList(older)
                    insertList(notOurs)
                    insertList(party)
                }
            val archive = home.vm.state.value.archive
            assertEquals(listOf("Done", "Christmas"), archive.entries.map { it.list.name })
            assertEquals(2, archive.entry(finished.key)?.stats?.totalCount)
            assertEquals(1, archive.entry(finished.key)?.stats?.checkedCount)
            assertEquals(home.content.archivedCount, archive.entries.size)

            home.vm.restore(archive.entries.first().list)
            runCurrent()

            assertEquals(
                listOf("Christmas"),
                home.vm.state.value.archive.entries
                    .map { it.list.name },
            )
            val restored = home.store.list(finished.key)!!
            assertFalse(restored.isArchived)
            assertNull(restored.completedAt)
            assertEquals(now, restored.updatedAt)
            // Back on Home, at the top as the most recently updated, with no "done, archive it?" nudge.
            assertEquals(
                "Done",
                home.content.sections.regular
                    .first()
                    .name,
            )
            assertTrue(
                home.vm.state.value.cards.nudges
                    .isEmpty(),
            )
            assertEquals(1, home.content.archivedCount)
        }

    @Test
    fun `deleting from the archive hides the list at once, Undo brings it back, and the window's end deletes it`() =
        runTest {
            val home = home { insertList(done, listOf(milk)) }
            val archived =
                home.vm.state.value.archive.entries
                    .single()
                    .list

            home.vm.delete(archived)
            runCurrent()
            assertTrue(home.vm.state.value.archive.isEmpty)
            assertEquals(0, home.content.archivedCount)
            assertEquals(
                "Deleted “Done”",
                home.vm.state.value.pendingDelete
                    ?.message,
            )

            home.vm.undoDelete()
            runCurrent()
            assertEquals(
                listOf("Done"),
                home.vm.state.value.archive.entries
                    .map { it.list.name },
            )
            assertNull(home.vm.state.value.pendingDelete)

            home.vm.delete(archived)
            advanceTimeBy(6.seconds)
            runCurrent()
            assertNull(home.store.list(done.key))
            assertTrue(home.store.items(done.key).isEmpty())
            assertTrue(home.vm.state.value.archive.isEmpty)
            assertNull(home.vm.state.value.pendingDelete)
        }

    @Test
    fun `a copy whose access ended sits in the archive like any other, comes back read-only, and is deleted here only`() =
        runTest {
            // What iOS's handleRevocation leaves: the shared copy, archived, its role "revoked".
            val revoked = ours.copy(id = testId(30), name = "Their party", shareRole = ShareRole.REVOKED, isArchived = true)
            val gone = revoked.copy(id = testId(31), name = "Old party", updatedAt = t0.minusSeconds(3_600))
            val home =
                home {
                    insertList(revoked, listOf(milk, eggs))
                    insertList(gone, listOf(milk.copy(id = testId(32))))
                }
            val archive = home.vm.state.value.archive
            assertEquals(listOf("Their party", "Old party"), archive.entries.map { it.list.name })
            assertEquals(2, archive.entry(revoked.key)?.stats?.totalCount)

            // Restore: back on Home, still the read-only copy (nothing is asked of the server).
            home.vm.restore(revoked)
            runCurrent()
            val restored = home.store.list(revoked.key)!!
            assertFalse(restored.isArchived)
            assertEquals(ShareRole.REVOKED, restored.shareRole)
            assertTrue(restored.isSharedViewer)
            assertTrue(home.names(home.content.sections.regular).contains("Their party"))

            // Delete: "Deleted “Old party”" (not "Left"), and once the window ends it's gone here, with no request.
            backend.offline = false
            backend.calls.clear()
            home.vm.delete(gone)
            runCurrent()
            assertEquals(
                "Deleted “Old party”",
                home.vm.state.value.pendingDelete
                    ?.message,
            )
            advanceTimeBy(6.seconds)
            runCurrent()
            assertNull(home.store.list(gone.key))
            assertTrue(home.store.items(gone.key).isEmpty())
            assertTrue(backend.requests().isEmpty())
            assertTrue(backend.activity.isEmpty())
        }

    @Test
    fun `an archived list's view reads the route learned for its store, and the person's emoji`() =
        runTest {
            val home =
                home { db ->
                    insertList(done, listOf(milk))
                    db.aisleMemoryDao().upsertLayout(
                        LearnedStoreLayout(
                            "done",
                            listOf(AisleCategory.DAIRY.raw, AisleCategory.BAKERY.raw),
                            confidence = 0.9,
                            tripCount = 3,
                            lastUpdatedAt = t0,
                        ).toEntity(),
                    )
                    db.customEmojiMappingDao().upsert(
                        CustomEmojiMapping(itemName = EmojiMemory.key("Milk"), emoji = "🥛", updatedAt = t0).toEntity(),
                    )
                }
            assertEquals(listOf(AisleCategory.DAIRY, AisleCategory.BAKERY), home.vm.learnedLayout(done)?.aisleOrder)
            assertNull(home.vm.learnedLayout(party))
            assertEquals("🥛", home.vm.rememberedEmoji()[EmojiMemory.key("Milk")])
        }

    // Templates (ViewsHomeView.swift: template rows and menus, the Start List prompt)

    @Test
    fun `a template starts a list with the typed name, or its own for a blank one, and stays as it was`() =
        runTest {
            // iOS Cycle3ListUXTests promptStartsWithTheTemplateNameAndUsesTheTypedOne and blankNameKeepsTheTemplateName.
            val template = basics.copy(name = "Weekly Basics", emoji = "🧺", listType = ListType.GROCERY)
            val ticked = milk.copy(isChecked = true, checkedBy = "Sam", checkedAt = t0)
            val unticked = eggs.copy(isChecked = false)
            val home = home { insertList(template, listOf(ticked, unticked)) }
            val shown = home.vm.template(template.id)!!
            assertEquals("Weekly Basics", shown.name)

            val started = home.vm.startFromTemplate(shown, "  Saturday Shop \n")!!
            runCurrent()
            assertEquals("Saturday Shop", started.name)
            assertFalse(started.isTemplate)
            assertEquals(ListType.GROCERY, started.listType)
            val items = home.store.items(started.key)
            assertEquals(listOf("Eggs", "Milk"), items.map { it.name }.sorted())
            assertTrue(items.none { it.isChecked || it.checkedBy != null })
            // The template itself is untouched.
            assertTrue(home.store.list(template.key)!!.isTemplate)
            assertEquals(listOf(ticked, unticked), home.store.items(template.key).sortedBy { it.sortOrder })
            assertEquals(listOf("Saturday Shop"), home.names(home.content.lists))
            assertEquals(listOf("Weekly Basics"), home.names(home.content.sections.templates))

            assertEquals("Weekly Basics", home.vm.startFromTemplate(shown, "   ")?.name)
        }

    @Test
    fun `a template deleted while the prompt is up starts nothing`() =
        runTest {
            // iOS Cycle3ListUXTests templateDeletedWhilePromptIsUpStartsNothing.
            val home = home { insertList(basics, listOf(milk)) }
            val shown = home.vm.template(basics.id)!!
            home.store.edit(basics.key) { deleteList() }
            runCurrent()

            assertNull(home.vm.startFromTemplate(shown, "Weekend"))
            runCurrent()
            assertEquals("Basics", shown.name)
            assertNull(home.vm.template(basics.id))
            assertFalse(home.content.hasAnyLists)
        }

    @Test
    fun `Save Copy, Move to Templates and Move to Lists show on Home as stored, and a shared list never becomes a template`() =
        runTest {
            val pinnedParty = party.copy(isPinned = true, isPermanent = true)
            val home =
                home {
                    insertList(pinnedParty, listOf(milk, eggs))
                    insertList(ours, listOf(milk.copy(id = testId(12))))
                }

            home.vm.saveCopyAsTemplate(pinnedParty)
            runCurrent()
            val copy =
                home.content.sections.templates
                    .single()
            assertEquals("Party", copy.name)
            assertEquals(2, home.content.stats(copy).totalCount)
            assertEquals(0, home.content.stats(copy).checkedCount)
            assertEquals(listOf("Party"), home.names(home.content.sections.pinned))

            home.vm.moveToTemplates(pinnedParty)
            runCurrent()
            assertTrue(
                home.content.sections.pinned
                    .isEmpty(),
            )
            assertEquals(listOf("Party", "Party"), home.names(home.content.sections.templates))
            val moved = home.store.list(pinnedParty.key)!!
            assertTrue(moved.isTemplate && !moved.isPinned && !moved.isPermanent)
            assertTrue(home.store.items(pinnedParty.key).none { it.isChecked })

            home.vm.moveToLists(moved)
            runCurrent()
            assertEquals(listOf("Party", "Ours"), home.names(home.content.sections.regular))
            assertEquals(1, home.content.sections.templates.size)

            // A shared list stays where it is (its members would lose it).
            home.vm.moveToTemplates(ours)
            runCurrent()
            assertFalse(home.store.list(ours.key)!!.isTemplate)
            assertTrue(
                home.content.sections.regular
                    .any { it.id == ours.id },
            )
            // Its copy is the person's own template.
            home.vm.saveCopyAsTemplate(ours)
            runCurrent()
            val sharedCopy =
                home.content.sections.templates
                    .first { it.id != copy.id }
            assertFalse(sharedCopy.isSharedRemotely)
            assertEquals(accountA, sharedCopy.backupAccountScope)
        }
}
