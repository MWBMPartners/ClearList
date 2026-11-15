package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.BookingWriter
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.FakeShoppingNotices
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListLinkImports
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.RecipeImports
import com.mwbm.clearlist.core.data.ShareImports
import com.mwbm.clearlist.core.data.ShareResult
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.StoreClearlistLocalApi
import com.mwbm.clearlist.core.data.TripDetails
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.CustomEmojiMappingEntity
import com.mwbm.clearlist.core.featureslogic.AppGroupInboxError
import com.mwbm.clearlist.core.featureslogic.BookingContext
import com.mwbm.clearlist.core.featureslogic.BookingEndpoint
import com.mwbm.clearlist.core.featureslogic.BookingEntry
import com.mwbm.clearlist.core.featureslogic.BookingKind
import com.mwbm.clearlist.core.featureslogic.BookingPlace
import com.mwbm.clearlist.core.featureslogic.BookingReview
import com.mwbm.clearlist.core.featureslogic.ParsedRecipe
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CoroutineScope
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
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * iOS `CompanionInboxTests` and `IntentPerformTests` (ClearlistTests) for what an import, a link or an intent must never lose or
 * misdirect, over the real Room store, repository and sync engine: Android applies them in the app's process where iOS queues them in
 * the App Group (PLAN §6.3), so the same rules are checked on [ShareImports], [ListLinkImports], [RecipeImports] and
 * [StoreClearlistLocalApi] directly. Signed in as account A; the time is an hour after [T0].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class CompanionInboxPortTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val settings = InMemoryAppSettings()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now: Instant = T0.plusSeconds(3_600)

    private inner class World(
        val db: ClearlistDatabase,
        val auth: AuthClient,
    ) {
        val store = RoomListStore(db)
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), scope)
        val repository = ListRepository(store, engine, auth, clock = { now })
        val emoji = RoomRememberedEmoji(db)
        val shares =
            ShareImports(
                store,
                repository,
                RoomHomeCardsStore(db),
                auth,
                settings,
                emoji,
                RoomPurchaseHistoryStore(db),
                { now },
                { ZoneOffset.UTC },
            )
        val trips = TripRepository(RoomSharedListStore(db), engine, auth, { now }, { ZoneId.of("Europe/London") })
        val links = ListLinkImports(store, repository, auth, emoji, clock = { now })
        val api =
            StoreClearlistLocalApi(
                shares,
                CompanionToggles(
                    store,
                    repository,
                    PurchaseHistoryRecorder(RoomPurchaseHistoryStore(db), { now }),
                    auth,
                    ShoppingActivityService(FakeShoppingNotices()) { auth.accountScope },
                    { now },
                ),
                repository,
                emoji,
                settings,
                auth,
                { now },
            )

        suspend fun names(list: ClearList) = store.items(list.key).sortedBy { it.sortOrder }.map { it.name }

        suspend fun list(list: ClearList) = store.list(list.key)
    }

    private lateinit var scope: CoroutineScope

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    private suspend fun TestScope.world(seed: suspend RoomListStore.() -> Unit = {}): World {
        scope = backgroundScope
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        RoomListStore(db).seed()
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase())),
                backgroundScope,
            )
        return World(db, auth).also {
            backend.offline = true
            it.engine.configure()
            runCurrent()
            backend.offline = false
            backend.calls.clear()
        }
    }

    private fun list(
        n: Int,
        name: String,
        type: ListType = ListType.GENERAL,
        archived: Boolean = false,
    ) = ClearList(id = id(n), name = name, listType = type, isArchived = archived, createdAt = T0, updatedAt = T0)

    private fun item(
        n: Int,
        name: String,
        order: Int = 0,
    ) = ListItem(id = id(n), name = name, sortOrder = order, createdAt = T0)

    private fun snapshot(
        list: ClearList,
        scope: String?,
        vararg items: ListItem,
    ) = WidgetListSnapshot(
        id = list.id.toString(),
        name = list.name,
        emoji = "🛒",
        accentColorHex = "#34C759",
        isPinned = false,
        items = items.map { WidgetItemSnapshot(it.id.toString(), it.name, "", 1.0, "each", it.isChecked) },
        accountScope = scope,
        isReadOnly = false,
    )

    @Test
    fun anImportToAnOpenWritableListIsNeverRedirected() =
        runTest {
            val groceries = list(1, "Groceries", ListType.GROCERY)
            val todo = list(2, "To do")
            val w =
                world {
                    insertList(groceries, emptyList())
                    insertList(todo, emptyList())
                }
            val result = w.shares.addItems(todo.id.toString(), w.auth.accountScope, listOf("Call"), null)
            assertTrue("Added, not Redirected: $result", result is ShareResult.Added)
            assertEquals(listOf("Call"), w.names(todo))
            assertTrue(w.names(groceries).isEmpty())
        }

    /**
     * iOS also keeps an amount the queued item came with; no Android producer sends one (the share sheet, a link and every intent send
     * names, and the amount is the remembered or the default one), so only the duplicate half applies.
     */
    @Test
    fun anImportedItemIsNotMergedWithADuplicate() =
        runTest {
            val groceries = list(1, "Groceries", ListType.GROCERY)
            val w = world { insertList(groceries, listOf(item(10, "Milk"))) }
            w.shares.addItems(groceries.id.toString(), w.auth.accountScope, listOf("Milk"), null)
            assertEquals(listOf("Milk", "Milk"), w.names(groceries))
        }

    @Test
    fun addItemsToAnArchivedListStillAddsThem() =
        runTest {
            // Today's behaviour: the link looks the list up by id, visibility and writability, not by archived state.
            val archived = list(1, "Old", archived = true)
            val w = world { insertList(archived, emptyList()) }
            w.links.addItems(DeepLink.AddItems(archived.id.toString(), listOf("Milk", "Eggs"), null))
            assertEquals(listOf("Milk", "Eggs"), w.names(archived))
        }

    @Test
    fun aSavedEmojiIsKeptOnEveryWayItemsAreAdded() =
        runTest {
            val groceries = list(1, "Groceries", ListType.GROCERY)
            val w = world { insertList(groceries, emptyList()) }
            w.db.customEmojiMappingDao().upsert(CustomEmojiMappingEntity(id(50), "milk", "🐄", T0))
            w.shares.addItems(groceries.id.toString(), w.auth.accountScope, listOf("Milk"), null)
            w.api.createList("Trip", "general", listOf("Milk"))
            w.links.addItems(DeepLink.AddItems(groceries.id.toString(), listOf("milk"), null))

            val trip =
                w.store
                    .activeLists(w.auth.accountScope)
                    .first()
                    .first { it.name == "Trip" }
            assertEquals(
                "Import and link",
                listOf("🐄", "🐄"),
                w.store
                    .items(groceries.key)
                    .sortedBy { it.sortOrder }
                    .map { it.emoji },
            )
            assertEquals("Create list", listOf("🐄"), w.store.items(trip.key).map { it.emoji })
        }

    /**
     * An import, a link and a recipe move the list they add to in Home order, and an add that adds nothing moves no list (iOS
     * marks a list updated as each item is added: `ClearList.addItem`, and the companion's `append`).
     */
    @Test
    fun aListIsMarkedUpdatedWhenItemsAreAddedAndOnlyThen() =
        runTest {
            val target = list(1, "Groceries", ListType.GROCERY)
            val other = list(2, "To do")
            val w =
                world {
                    insertList(target, emptyList())
                    insertList(other, emptyList())
                }
            val long = T0
            w.shares.addItems(target.id.toString(), w.auth.accountScope, listOf("Milk"), null)
            assertTrue("An import moves the list in Home order", w.list(target)!!.updatedAt > long)
            assertEquals("A list that got nothing does not move", long, w.list(other)!!.updatedAt)

            w.store.insertList(target.copy(updatedAt = long), w.store.items(target.key))
            w.links.addItems(DeepLink.AddItems(target.id.toString(), listOf("Eggs"), null))
            assertTrue("A link", w.list(target)!!.updatedAt > long)

            w.store.insertList(target.copy(updatedAt = long), w.store.items(target.key))
            val recipe =
                ParsedRecipe(
                    name = "Pancakes",
                    imageUrl = null,
                    servings = null,
                    prepTime = null,
                    cookTime = null,
                    ingredients = listOf("Flour"),
                    instructions = emptyList(),
                    sourceUrl = "https://example.com/pancakes",
                )
            RecipeImports(RecipePageFetcherNone, w.repository, w.emoji, clock = { now }).add(target, recipe, setOf(0))
            assertTrue("A recipe", w.list(target)!!.updatedAt > long)

            assertEquals("Still, after all three", long, w.list(other)!!.updatedAt)

            // Nothing to add (iOS: nothing queued): no list moves.
            w.store.insertList(target.copy(updatedAt = long), w.store.items(target.key))
            w.shares.addItems(target.id.toString(), w.auth.accountScope, emptyList(), null)
            assertEquals("An add that adds nothing", long, w.list(target)!!.updatedAt)
            assertEquals(long, w.list(other)!!.updatedAt)
        }

    /** iOS `BookingImportTests.tripDatesProposalUsesTheStopDetailsSave`: a new trip made from a booking has exactly the dates and place a Stop Details save gives. */
    @Test
    fun tripDatesProposalUsesTheStopDetailsSave() =
        runTest {
            val w = world()
            val london = ZoneId.of("Europe/London")
            val paris = Place("Paris", "France", 48.85, 2.35, null, "Europe/Paris")
            val made = w.repository.createList(ClearList(name = "Direct", layout = TripLayout.ITINERARY, createdAt = T0, updatedAt = T0))
            TripDetails.save(
                w.repository,
                made,
                "Direct",
                paris,
                "2026-06-02",
                "2026-06-04",
                listOf(made),
                mapOf(made.id to emptyList()),
                london,
            )
            val direct = w.store.copies(made.id).single()
            val lutetia = BookingPlace("Hôtel Lutetia", null, "Paris", "France", null, "Europe/Paris")
            val review =
                BookingReview(
                    listOf(
                        BookingEntry(
                            kind = BookingKind.HOTEL,
                            title = "Hôtel Lutetia",
                            start = BookingEndpoint("2026-06-02", "15:00", lutetia),
                            end = BookingEndpoint("2026-06-04", "11:00"),
                        ),
                    ),
                    BookingContext.newTrip("2026-05-20", london, resolved = mapOf("Paris, France" to paris)),
                )
            assertEquals("2026-06-02", review.tripDates?.firstDay)
            val result = BookingWriter(w.repository, w.trips, w.store, { london }, { now }).apply(review, null)!!
            val imported = w.store.copies(result.rootId).single()
            assertEquals("the same noons", listOf(direct.eventDate, direct.eventEndDate), listOf(imported.eventDate, imported.eventEndDate))
            assertEquals("the same place pair", listOf(direct.eventPlace, direct.place), listOf(imported.eventPlace, imported.place))
        }

    // iOS IntentPerformTests: account switch (IOS-T44)

    @Test
    fun addItemsRefusesAListFromAnotherAccount() =
        runTest {
            val theirs = list(1, "Other")
            val w = world { insertList(theirs, emptyList()) }
            try {
                w.api.addItems(snapshot(theirs, ACCOUNT_B), listOf("x"), null)
                fail("wrote")
            } catch (_: AppGroupInboxError.AccountChanged) {
            }
            assertTrue(w.names(theirs).isEmpty())
        }

    @Test
    fun checkOffRefusesAListSnapshotFromAnotherAccount() =
        runTest {
            val groceries = list(1, "Groceries", ListType.GROCERY)
            val milk = item(10, "Milk")
            val w = world { insertList(groceries, listOf(milk)) }
            try {
                w.api.checkOff(listOf("Milk"), snapshot(groceries, ACCOUNT_B, milk))
                fail("wrote")
            } catch (_: AppGroupInboxError.AccountChanged) {
            }
            assertFalse(
                w.store
                    .items(groceries.key)
                    .single()
                    .isChecked,
            )
        }

    /**
     * iOS also refuses a new list and a packing list after the switch, because its API remembers the account that started the intent and
     * its queues are per account. Android has no queue to misdirect (the change is made in the app's own process) and a personal
     * list belongs to no account, so those two have no refusal to test; the two that name a list read for an account are refused.
     */
    @Test
    fun writesRefuseAfterAccountSwitch() =
        runTest {
            val groceries = list(1, "Groceries", ListType.GROCERY)
            val milk = item(10, "Milk")
            val w = world { insertList(groceries, listOf(milk)) }
            val read = snapshot(groceries, w.auth.accountScope, milk)

            // The API remembers the account that was active when the intent started.
            w.api.createList("Before", "general", emptyList())
            assertNotNull(
                w.store
                    .activeLists(w.auth.accountScope)
                    .first()
                    .firstOrNull { it.name == "Before" },
            )

            // Another account becomes active before the writes land.
            w.auth.signOut()

            suspend fun refused(body: suspend () -> Unit) {
                try {
                    body()
                    fail("write reached the new account")
                } catch (_: AppGroupInboxError.AccountChanged) {
                }
            }
            refused { w.api.addItems(read, listOf("Eggs"), null) }
            refused { w.api.checkOff(listOf("Milk"), read) }

            // Nothing reached the lists read for the first account, and what was written before the switch is kept.
            assertEquals(listOf("Milk"), w.names(groceries))
            assertFalse(
                w.store
                    .items(groceries.key)
                    .single()
                    .isChecked,
            )
            assertNotNull(
                w.store
                    .activeLists(ACCOUNT_A)
                    .first()
                    .firstOrNull { it.name == "Before" },
            )
        }

    /** The rule behind Android's late rename: the write goes to the list as stored now, so a gone or read-only list is never renamed. */
    @Test
    fun aLateTitleNeverRenamesOnAGoneOrReadOnlyList() =
        runTest {
            val shared =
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
            val link = "https://www.example.com/kettle"
            val kettle = item(10, "example.com").copy(link = link)
            val w = world { insertList(shared, listOf(kettle)) }

            fun rename(stored: ListItem) = stored.copy(name = "Kettle 1.7L")

            // An available list the person can edit takes the name.
            assertEquals("Kettle 1.7L", w.repository.editItem(shared, kettle.id, ::rename)?.name)

            // Demoted to a viewer within the load's window (the editor's copy of the list is the stale one).
            w.store.insertList(shared.copy(shareRole = ShareRole.VIEWER), w.store.items(shared.key).map { it.copy(name = "example.com") })
            assertNull(w.repository.editItem(shared, kettle.id, ::rename))
            assertEquals(
                "example.com",
                w.store
                    .items(shared.key)
                    .single()
                    .name,
            )

            // Deleted meanwhile.
            val gone = shared.copy(id = id(2))
            assertNull(w.repository.editItem(gone, kettle.id, ::rename))
            assertNull(w.store.list(gone.key))
        }
}

/** A recipe page fetcher that is never asked. */
private val RecipePageFetcherNone: suspend (String) -> com.mwbm.clearlist.core.network.RecipePage = { error("not asked") }
