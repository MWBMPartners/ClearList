package com.mwbm.clearlist.feature.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ask.AskActions
import com.mwbm.clearlist.core.data.ask.AskAppliedLedger
import com.mwbm.clearlist.core.data.ask.AskCommandCard
import com.mwbm.clearlist.core.data.ask.AskHome
import com.mwbm.clearlist.core.data.ask.AskReceipts
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAnalyticsStore
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomReceiptStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.RoomUserCustomItemStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/** The bar on Home, over receipts on the device (iOS `AskReceiptsTests`). Everything here is made up. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB")
class AskReceiptsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now: Instant = Instant.parse("2026-10-28T10:00:00Z")
    private val groceries = ClearList(id = testId(1), name = "Groceries", createdAt = now, updatedAt = now)

    private class Line(
        val name: String,
        val shelf: AisleCategory,
        val quantity: Int,
        val price: Double,
    )

    private fun receipt(
        store: String,
        daysAgo: Long,
        vararg lines: Line,
    ) = Receipt(
        storeName = store,
        receiptDate = now.minus(Duration.ofDays(daysAgo)),
        total = lines.sumOf { it.quantity * it.price },
        storeAddress = "1 Test Street",
        paymentMethod = "Visa",
        createdAt = now,
        items = lines.map { ReceiptItem(name = it.name, category = it.shelf, quantity = it.quantity, unitPrice = it.price) },
    )

    private val shop =
        receipt("Corner Shop", 2, Line("Oat Milk", AisleCategory.DAIRY, 2, 1.5), Line("AA Batteries", AisleCategory.HOUSEHOLD, 1, 6.0))
    private val garden = receipt("Garden Centre", 400, Line("Terracotta Pot", AisleCategory.OTHER, 1, 4.0))

    private class Harness(
        val store: RoomListStore,
        val actions: AskActions,
        val home: AskHome,
    )

    @After
    fun tearDown() = opened.forEach { it.close() }

    private suspend fun TestScope.harness(): Harness {
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        store.insertList(groceries, emptyList())
        RoomReceiptStore(db).apply {
            save(shop)
            save(garden)
        }
        val config = SupabaseConfig("https://example.invalid", "anon")
        val auth =
            AuthClient(config, HttpTransport { _, _ -> HttpResponse(500, "") }, InMemorySessionStore(null), backgroundScope)
        val engine =
            SharedListSyncEngine(
                auth,
                FakeBackend().apply { offline = true },
                RoomSharedListStore(db),
                InMemoryPreferenceStore(),
                backgroundScope,
            )
        engine.configure()
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val actions =
            AskActions(
                store,
                ListRepository(store, engine, auth, clock = clock::instant),
                engine,
                auth,
                InMemoryAppSettings(),
                RoomRememberedEmoji(db),
                RoomUserCustomItemStore(db),
                RoomPurchaseHistoryStore(db),
                clock,
                zone = { ZoneId.of("Europe/London") },
                locale = { Locale.UK },
                receiptStore = RoomAnalyticsStore(db),
            )
        // Ask ClearList is off: nothing can leave the device.
        val home = AskHome(actions, { null }, { AskAppliedLedger(InMemoryPreferenceStore(), it) })
        return Harness(store, actions, home)
    }

    private suspend fun Harness.typing(text: String): AskCommandCard? {
        assertTrue(text, home.submit(text, groceries.id))
        return home.card.value
    }

    private suspend fun Harness.items() = actions.read().items(groceries).map { it.name }

    private fun words(text: AskText) = askString(context, text)

    @Test
    fun `one receipt shows everything it says`() =
        runTest {
            val h = harness()
            val card = requireNotNull(h.typing("corner shop receipt"))
            assertTrue(words(card.title), words(card.title).startsWith("Corner Shop, "))
            assertEquals(
                listOf("2 × Oat Milk", "AA Batteries", "Total", "Paid with: Visa", "Address: 1 Test Street"),
                card.rows.map { words(it.text) },
            )
            assertEquals(listOf("£3.00", "£6.00", "£9.00", null, null), card.rows.map { it.amount })
            assertEquals(listOf("Open Receipt", "Add as Item"), card.buttons.map { words(it.title) })
            assertEquals(AskCommandCard.Press.Receipts(receiptId = shop.id), card.buttons[0].press)
            assertEquals(emptyList<String>(), h.items())
            assertNull(h.home.receiptsRequest.value)
        }

    @Test
    fun `questions are answered from the receipts`() =
        runTest {
            val h = harness()

            suspend fun title(text: String) = words(requireNotNull(h.typing(text)).title)
            assertEquals("£4.00 spent at “garden centre”", title("how much did I spend at the garden centre"))
            val milk = requireNotNull(h.typing("how much did I spend on milk"))
            assertEquals("£3.00 spent on “milk”", words(milk.title))
            assertTrue(milk.rows.any { words(it.text) == "2 × Oat Milk" })
            assertTrue(milk.rows.any { it.receiptId == shop.id })
            assertTrue(title("when did I last buy batteries").startsWith("AA Batteries, last bought on "))
            assertEquals("Terracotta Pot: £4.00", title("how much was the terracotta pot"))
            assertEquals("No receipts for “aldi”", title("find my Aldi receipt"))
            assertEquals("Nothing was added", emptyList<String>(), h.items())
        }

    @Test
    fun `the word alone opens the section`() =
        runTest {
            val h = harness()
            val card = requireNotNull(h.typing("receipts"))
            assertEquals(AskCommandCard.Press.Receipts(), h.home.receiptsRequest.value)
            assertEquals("Opened Receipts", words(card.title))
            h.home.receiptsOpened()
            assertNull(h.home.receiptsRequest.value)
            assertEquals(emptyList<String>(), h.items())
        }

    @Test
    fun `the keyboard stays after a plain add and goes down over something to read`() =
        runTest {
            val h = harness()
            h.typing("oats")
            assertTrue(h.home.keepsTyping)
            h.typing("corner shop receipt")
            assertFalse(h.home.keepsTyping)
            h.typing("receipts")
            assertFalse("the Receipts page is opening", h.home.keepsTyping)
            h.home.receiptsOpened()
            h.typing("plum jam")
            assertTrue(h.home.keepsTyping)
        }

    /** Quick add works as it always did, and Ask keeps what the receipts can't answer. */
    @Test
    fun `other words are still items`() =
        runTest {
            val h = harness()
            for (text in listOf("oats", "receipt book", "how much is a new boiler")) h.typing(text)
            assertEquals(3, h.items().size)
            val receipts = AskReceipts(h.actions)
            assertNull(receipts.result("how much did I spend at Aldi", askAvailable = true))
            assertNotNull(receipts.result("how much did I spend at Aldi", askAvailable = false))
            assertNull(receipts.result("how much is a new boiler", askAvailable = false))
        }
}
