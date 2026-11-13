package com.mwbm.clearlist.feature.share

import android.content.Context
import androidx.room3.Room
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ShareImports
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomCustomEmojiStore
import com.mwbm.clearlist.core.database.RoomHomeCardsStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.SharedContent
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/**
 * The share sheet over the real Room store, repository and sync engine (iOS ClearlistShare's `ShareView` with
 * `ContentView.processImportQueue` and `processTravelImportQueue` applying what it queues): what it opens on, the items
 * added as iOS adds a queued import, a list gone meanwhile, another account, and a booking made into a trip and its
 * packing list. Signed in as Sam; the time is 09:41 UTC on 30 October 2026.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ShareViewModelTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val backend = FakeBackend()
    private val settings = InMemoryAppSettings()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val t0 = Instant.parse("2026-10-30T09:00:00Z")
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val london = ZoneId.of("Europe/London")

    private fun id(n: Int) = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private val groceries =
        ClearList(
            id = id(1),
            name = "Groceries",
            emoji = "🛒",
            listType = ListType.GROCERY,
            isPinned = true,
            createdAt = t0,
            updatedAt = t0,
        )
    private val loml = ClearList(id = id(2), name = "Things to do with the LOML", listType = ListType.TODO, createdAt = t0, updatedAt = t0)
    private val bread = ListItem(id = id(10), name = "Sourdough", category = AisleCategory.BAKERY, sortOrder = 4, createdAt = t0)
    private val party =
        loml.copy(id = id(3), name = "Party", isSharedRemotely = true, sharedAccountScope = account, shareRole = ShareRole.EDITOR)

    private val inbox: com.mwbm.clearlist.core.data.BookingInboxStore by lazy {
        com.mwbm.clearlist.core.data
            .BookingInboxStore(
                java.nio.file.Files
                    .createTempDirectory("booking-inbox")
                    .toFile(),
            )
    }

    private class World(
        val store: RoomListStore,
        val db: ClearlistDatabase,
        val auth: AuthClient,
        val vm: () -> ShareViewModel,
    )

    private object Host : ListAlertsHost {
        override val isAuthenticated: Boolean = true
        override val accountScope: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

        override suspend fun notifyList(
            listId: UUID,
            kind: ListAlertKind,
            itemIds: List<UUID>,
        ) = NotifyReply(200, "{}")

        override suspend fun registerPushDevice(
            token: String,
            environment: String,
            platform: PushPlatform,
        ) = Unit

        override suspend fun unregisterPushDevice(token: String) = Unit

        override fun hasUnsentItems(listId: UUID): Boolean = false
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        opened.forEach { it.close() }
    }

    private suspend fun TestScope.world(
        signedInAs: String = account,
        seed: suspend ClearlistDatabase.(RoomListStore) -> Unit = {},
    ): World {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            Room
                .inMemoryDatabaseBuilder(context, ClearlistDatabase::class.java)
                .setDriver(AndroidSQLiteDriver())
                .setQueryCoroutineContext(StandardTestDispatcher(testScheduler))
                .build()
                .also { opened += it }
        val store = RoomListStore(db)
        db.seed(store)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, signedInAs.uppercase())),
                backgroundScope,
            )
        val socket =
            object : RealtimeSocket {
                override fun send(text: String): Boolean = true

                override fun close(code: Int) = Unit
            }
        val realtime =
            RealtimeClient(backgroundScope, RealtimeSocketFactory { _, _, _ -> socket }, "https://example.invalid", "anon") {
                auth.currentAccessToken
            }
        val alerts = ListAlerts(InMemoryPreferenceStore(), Host, backgroundScope)
        val engine =
            SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope, alerts, realtime)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        engine.loadMyDisplayName()
        backend.calls.clear()
        val repository = ListRepository(store, engine, auth, clock = { now })
        val imports =
            ShareImports(
                store,
                repository,
                RoomHomeCardsStore(db),
                auth,
                settings,
                RoomRememberedEmoji(db),
                RoomPurchaseHistoryStore(db),
                { now },
                { london },
            )
        return World(store, db, auth) { ShareViewModel(imports, Clock.fixed(now, ZoneOffset.UTC), inbox, auth).also { it.zone = london } }
    }

    private fun TestScope.open(
        world: World,
        content: SharedContent,
    ): ShareViewModel {
        val vm = world.vm()
        vm.start(content)
        runCurrent()
        return vm
    }

    @Test
    fun `the sheet opens on the account's lists it can change, the grocery list chosen`() =
        runTest {
            settings.set(AppSetting.NATIVE_GROCERY_LIST_ID, groceries.id.toString().uppercase())
            val viewing = party.copy(id = id(4), name = "Their list", shareRole = ShareRole.VIEWER)
            val world =
                world {
                    it.insertList(loml.copy(updatedAt = now))
                    it.insertList(groceries)
                    it.insertList(viewing)
                    it.insertList(groceries.copy(id = id(5), name = "Old trip", isArchived = true))
                }
            val form = checkNotNull(open(world, SharedContent.ofText("Milk, Eggs", null)).state.value.form)
            // Home's order (pinned first), without the view-only copy or the archived list.
            assertEquals(listOf("Groceries", "Things to do with the LOML"), form.lists.map { it.name })
            assertEquals(groceries.id.toString(), form.selectedListId)
            assertTrue(form.lists.all { it.accountScope == account })
            assertEquals(listOf("Milk", "Eggs"), form.items.map { it.name })
        }

    @Test
    fun `add puts the ticked items on the list as iOS applies a queued import`() =
        runTest {
            val world =
                world {
                    it.insertList(groceries, listOf(bread))
                    RoomCustomEmojiStore(this) { now }.save("Milk", "🥛")
                    // Bought three times as 2 litres: the remembered amount.
                    val history = RoomPurchaseHistoryStore(this)
                    repeat(3) { n ->
                        history.save(
                            PurchaseRecord(
                                itemName = "milk",
                                quantity = 2.0,
                                unit = "L",
                                purchasedAt =
                                    t0.minusSeconds(
                                        n * 86_400L,
                                    ),
                                listName = "Groceries",
                            ),
                        )
                    }
                }
            val vm = open(world, SharedContent.ofText("Milk, Eggs, Pasta", "Chicken tikka masala"))
            // A title was shared too: one item named after it.
            assertEquals(
                listOf("Chicken tikka masala"),
                vm.state.value.form
                    ?.items
                    ?.map { it.name },
            )

            val list = open(world, SharedContent.ofText("Milk, Eggs, Pasta", null))
            list.toggle(2)
            list.setRecipe("Tikka Masala")
            list.add()
            runCurrent()
            assertTrue(list.state.value.finished)
            val items = world.store.items(groceries.key).sortedBy { it.sortOrder }
            assertEquals(listOf("Sourdough", "Milk", "Eggs"), items.map { it.name })
            val (milk, eggs) = items.drop(1)
            // After the list's last item, the person's own emoji, the catalog's aisle, the remembered amount.
            assertEquals(5 to 6, milk.sortOrder to eggs.sortOrder)
            assertEquals("🥛", milk.emoji)
            assertEquals("", eggs.emoji)
            assertEquals(AisleCategory.DAIRY, milk.category)
            assertEquals(2.0 to "L", milk.quantity to milk.unit)
            assertEquals(1.0 to "each", eggs.quantity to eggs.unit)
            assertEquals(listOf("Tikka Masala", "Tikka Masala"), listOf(milk.recipeSource, eggs.recipeSource))
            assertEquals(now, world.store.list(groceries.key)?.updatedAt)
        }

    @Test
    fun `on a shared list the items are sent after the pause, with nothing in the feed`() =
        runTest {
            val world = world { it.insertList(party) }
            val vm = open(world, SharedContent.ofText("Balloons, Cake", null))
            vm.chooseList(party.id.toString())
            vm.add()
            runCurrent()
            assertTrue(backend.upserted.isEmpty() && backend.patches.isEmpty())
            advanceTimeBy(500)
            runCurrent()
            assertEquals(2, backend.calls.count { it == "upsert" || it == "patch" })
            assertTrue(backend.activity.none { it.action == ActivityAction.ADDED })
        }

    @Test
    fun `a list gone meanwhile sends the items to the primary list and says so`() =
        runTest {
            settings.set(AppSetting.NATIVE_GROCERY_LIST_ID, groceries.id.toString())
            val world =
                world {
                    it.insertList(groceries)
                    it.insertList(loml)
                }
            val vm = open(world, SharedContent.ofText("Milk, Eggs", null))
            vm.chooseList(loml.id.toString())
            // Archived on the phone before Add.
            world.store.edit(loml.key) { saveList(it.copy(isArchived = true)) }
            vm.add()
            runCurrent()
            assertEquals(ShareState.Redirected("Groceries", 2), vm.state.value.redirected)
            assertFalse(vm.state.value.finished)
            assertEquals(listOf("Milk", "Eggs"), world.store.items(groceries.key).map { it.name })
            assertTrue(world.store.items(loml.key).isEmpty())
            vm.dismissRedirect()
            assertTrue(vm.state.value.finished)
        }

    @Test
    fun `with every list gone the sheet says there are none`() =
        runTest {
            val world = world { it.insertList(loml) }
            val vm = open(world, SharedContent.ofText("Milk, Eggs", null))
            world.store.edit(loml.key) { deleteList() }
            vm.add()
            runCurrent()
            val form = checkNotNull(vm.state.value.form)
            assertTrue(form.lists.isEmpty())
            assertEquals("", form.selectedListId)
            assertFalse(form.canAdd)
            assertFalse(vm.state.value.finished)
        }

    @Test
    fun `lists read for an account that has since signed out aren't written to`() =
        runTest {
            val world = world { it.insertList(groceries) }
            val vm = open(world, SharedContent.ofText("Milk, Eggs", null))
            world.auth.signOut()
            runCurrent()
            vm.add()
            runCurrent()
            assertEquals(ShareError.ACCOUNT_CHANGED, vm.state.value.error)
            assertFalse(checkNotNull(vm.state.value.form).isAdding)
            assertFalse(vm.state.value.finished)
            assertTrue(world.store.items(groceries.key).isEmpty())
            vm.dismissError()
            assertNull(vm.state.value.error)
        }

    @Test
    fun `a booking becomes a trip from the share sheet and its packing list`() =
        runTest {
            val world =
                world {
                    RoomCustomEmojiStore(this) { now }.save("Passport", "🛂")
                }
            val vm = open(world, SharedContent.ofText("Your flight to Barcelona is confirmed. Booking reference ABC123.", null))
            val form = checkNotNull(vm.state.value.form)
            assertTrue(form.isTravelBooking)
            vm.setDestination("Barcelona")
            vm.setTripType("beach")
            vm.setEnd(LocalDate.of(2026, 11, 2))
            vm.createPackingList()
            runCurrent()
            assertTrue(vm.state.value.finished)
            val trip =
                world.db
                    .detectedTripDao()
                    .all()
                    .single()
                    .toDomain()
            assertEquals("Barcelona", trip.destination)
            assertEquals("shareSheet", trip.source)
            assertEquals("beach", trip.tripTypeRaw)
            assertEquals(now, trip.startDate)
            // The day picked, the time of day kept.
            assertEquals(Instant.parse("2026-11-02T09:41:00Z"), trip.endDate)
            assertTrue(trip.rawText!!.startsWith("Your flight to Barcelona"))
            val list =
                world.store
                    .activeLists("")
                    .first()
                    .single()
            assertEquals("Trip to Barcelona", list.name)
            assertEquals(ListType.PACKING, list.listType)
            assertTrue(trip.isConvertedToList)
            assertEquals(list.id, trip.convertedListId)
            val items = world.store.items(list.key)
            assertTrue(items.isNotEmpty())
            assertEquals("🛂", items.first { it.name == "Passport" }.emoji)
        }

    @Test
    fun `switching to item import sticks, and opening again doesn't detect travel again`() =
        runTest {
            val world = world { it.insertList(groceries) }
            val vm = open(world, SharedContent.ofText("Your flight to Barcelona is confirmed, gate B", null))
            assertTrue(
                vm.state.value.form!!
                    .isTravelBooking,
            )
            vm.switchToItemImport()
            vm.start(SharedContent.ofText("Your flight to Barcelona is confirmed, gate B", null))
            runCurrent()
            assertFalse(
                vm.state.value.form!!
                    .isTravelBooking,
            )
            assertEquals(
                listOf("Your flight to Barcelona is confirmed", "gate B"),
                vm.state.value.form!!
                    .items
                    .map { it.name },
            )
        }

    @Test
    fun `nothing is added twice, nor without a list`() =
        runTest {
            val world = world { it.insertList(groceries) }
            val vm = open(world, SharedContent.ofText("Milk", null))
            vm.add()
            vm.add()
            runCurrent()
            assertEquals(1, world.store.items(groceries.key).size)
            val empty = open(world(), SharedContent.ofText("Milk", null))
            empty.add()
            runCurrent()
            assertFalse(empty.state.value.finished)
        }

    private val bookingText = "Booking confirmation for The Zetter Townhouse, London. Check-in 15:00, check-out 11:00. Ref ZT4821."

    private fun TestScope.openBooking(
        world: World,
        content: SharedContent,
        booking: ShareBooking,
    ): ShareViewModel {
        val vm = world.vm()
        vm.start(content, booking)
        runCurrent()
        return vm
    }

    @Test
    fun `text of at least twenty characters can be imported as a booking and is kept prepared for the app`() =
        runTest {
            val world = world { it.insertList(groceries) }
            val raw = "Booking\u200B confirmation   for The Zetter Townhouse\r\nCheck-in 2 June"
            val vm = openBooking(world, SharedContent.ofText(raw, null), ShareBooking(raw, null))
            assertTrue(vm.state.value.canImportBooking)
            vm.importBooking()
            vm.importBooking() // the button works once
            runCurrent()
            val id = checkNotNull(vm.state.value.importedId)
            val kept = checkNotNull(inbox.entry(id, account))
            assertEquals("Booking confirmation for The Zetter Townhouse\nCheck-in 2 June", kept.text)
            assertEquals(1, inbox.entries(account).size)
            assertNull(vm.state.value.error)
        }

    @Test
    fun `short text and a link can't be imported as a booking`() =
        runTest {
            val world = world { it.insertList(groceries) }
            assertFalse(
                openBooking(world, SharedContent.ofText("Milk, Eggs", null), ShareBooking("Milk, Eggs", null)).state.value.canImportBooking,
            )
            val page = "https://www.example.com/booking/confirmation/123456"
            assertFalse(openBooking(world, SharedContent.ofText(page, "Booking"), ShareBooking(page, null)).state.value.canImportBooking)
            val vm = openBooking(world, SharedContent.ofText("Milk, Eggs", null), ShareBooking("Milk, Eggs", null))
            vm.importBooking()
            runCurrent()
            assertNull(vm.state.value.importedId)
            assertTrue(inbox.entries(account).isEmpty())
        }

    @Test
    fun `a shared pdf is copied into the inbox with its name, and one over ten megabytes is refused`() =
        runTest {
            val world = world { it.insertList(groceries) }
            val pdf = "%PDF-1.4 ticket".toByteArray()
            val vm = openBooking(world, SharedContent(null, null), ShareBooking(null, SharedPdf("Ticket.pdf", pdf.size.toLong()) { pdf }))
            assertEquals("Ticket.pdf", vm.state.value.pdfName)
            assertTrue(vm.state.value.canImportBooking && !vm.state.value.pdfTooLarge)
            vm.importBooking()
            runCurrent()
            val entry = checkNotNull(inbox.entry(checkNotNull(vm.state.value.importedId), account))
            assertTrue(entry.hasPdf && entry.pdfName == "Ticket.pdf" && entry.text == null)
            assertEquals(pdf.toList(), inbox.pdf(entry)?.toList())

            val big = openBooking(world, SharedContent(null, null), ShareBooking(null, SharedPdf("Big.pdf", 10_000_001L) { null }))
            assertTrue(big.state.value.pdfTooLarge)
            assertFalse(big.state.value.canImportBooking)
            // A sender that doesn't say its size: the read finds it too big.
            val unknown = openBooking(world, SharedContent(null, null), ShareBooking(null, SharedPdf("Odd.pdf", null) { null }))
            unknown.importBooking()
            runCurrent()
            assertEquals(ShareError.BOOKING_NOT_SAVED, unknown.state.value.error)
            assertNull(unknown.state.value.importedId)
        }

    @Test
    fun `a booking kept for the app is only offered to the account that shared it`() =
        runTest {
            val world = world { it.insertList(groceries) }
            val vm = openBooking(world, SharedContent.ofText(bookingText, null), ShareBooking(bookingText, null))
            vm.importBooking()
            runCurrent()
            val id = checkNotNull(vm.state.value.importedId)
            assertNull(inbox.entry(id, "someone-else"))
            assertEquals(id, inbox.entries(account).single().id)
        }
}
