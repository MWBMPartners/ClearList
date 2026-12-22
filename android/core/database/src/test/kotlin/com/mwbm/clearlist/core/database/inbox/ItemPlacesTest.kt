package com.mwbm.clearlist.core.database.inbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.ListExtras
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.inbox.keptListId
import com.mwbm.clearlist.core.data.isLinked
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** One thing in several lists and "Kept for later", over Room: iOS `UniversalListsTests`. Made-up data. */
@RunWith(AndroidJUnit4::class)
class ItemPlacesTest {
    private val phones = mutableListOf<InboxPhone>()

    @After
    fun close() = phones.forEach { it.db.close() }

    private fun TestScope.phone() = InboxPhone(this).also { phones += it }

    private fun InboxPhone.extras() = ListExtras(lists, repository, prefs) { account }

    private val facts = ItemFacts().setConcepts(listOf("tile")).stored

    private suspend fun InboxPhone.list(
        name: String,
        id: java.util.UUID = java.util.UUID.randomUUID(),
    ) = ClearList(id = id, name = name, backupAccountScope = account).also { lists.insertList(it) }

    @Test
    fun `removing the item with the details hands them to the row that stays`() =
        runTest {
            val phone = phone()
            val restaurants = phone.list("Restaurants")
            val weekend = phone.list("Weekend")
            val party = phone.list("Party")
            val original = ListItem(name = "The Copper Pot", notes = "Ask for the window", estimatedPrice = 30.0, factsJson = facts)
            phone.repository.addItems(restaurants) { _, _ -> listOf(original) }
            phone.lists.edit(restaurants.key) { savePhoto(original.id, byteArrayOf(1, 2, 3)) }
            val extras = phone.extras()

            val first = extras.showIn(original, weekend)!!
            val second = extras.showIn(original, party)!!
            assertNull(first.factsJson ?: first.notes)
            assertEquals(listOf("Party", "Weekend"), extras.stillIn(original))
            assertNull(extras.showIn(first, restaurants))

            phone.repository.deleteItem(restaurants, original.id)

            val heir = phone.itemsOf(weekend).single()
            assertNull(heir.sameItemId)
            assertEquals("Ask for the window", heir.notes)
            assertEquals(30.0, heir.estimatedPrice!!, 0.0)
            assertEquals(facts, heir.factsJson)
            assertNotNull(phone.lists.observePhoto(weekend.key, heir.id).first())
            assertEquals(heir.id, phone.itemsOf(party).single { it.id == second.id }.sameItemId)
        }

    @Test
    fun `kept for later moves out with its photo, comes back on undo and is never grouped`() =
        runTest {
            val phone = phone()
            val kept = phone.list("Kept for later", keptListId(phone.account))
            val home = phone.list("Home")
            val paint = ListItem(name = "Paint")
            phone.repository.addItems(kept) { _, _ -> listOf(paint) }
            phone.lists.edit(kept.key) { savePhoto(paint.id, byteArrayOf(4)) }
            val extras = phone.extras()

            assertEquals(listOf("Home"), extras.targets(kept, paint).map { it.name })
            val move = extras.move(paint, kept, home)!!
            assertEquals(emptyList<ListItem>(), phone.itemsOf(kept))
            assertNotNull(phone.lists.observePhoto(home.key, paint.id).first())
            extras.undo(move)
            assertEquals(listOf("Paint"), phone.itemsOf(kept).map { it.name })
            assertTrue(phone.itemsOf(home).isEmpty())

            val groups = GroupRepository(phone.lists, phone.repository, phone.engine)
            val group = groups.createGroup("Trips", "📁")!!
            assertNotNull(groups.addList(group, kept))
            assertNull(phone.lists.list(kept.key)!!.groupId)
            assertTrue(!extras.offersPurpose(kept))
        }

    @Test
    fun `deleting a trip or a stop hands details to a list that remains`() =
        runTest {
            val phone = phone()
            val home = phone.list("Home")
            val root = ClearList(name = "Lisbon", layout = TripLayout.ITINERARY, backupAccountScope = phone.account)
            val stop = ClearList(name = "Alfama", parentListId = root.id, rootListId = root.id, backupAccountScope = phone.account)
            phone.lists.insertList(root)
            phone.lists.insertList(stop)
            val extras = phone.extras()
            val trips = TripRepository(RoomSharedListStore(phone.db), phone.engine, phone.auth, handingOver = phone.repository::handingOver)

            for ((from, delete) in listOf<Pair<ClearList, suspend () -> Unit>>(
                stop to { trips.deleteStop(stop) },
                root to { trips.deleteTrip(root) },
            )) {
                val original = ListItem(name = "Cafe ${from.name}", notes = from.name)
                phone.repository.addItems(from) { _, _ -> listOf(original) }
                val row = extras.showIn(original, home)!!
                assertEquals(ListExtras.Places(keptIn = from.name), extras.placeLines().first()[row.id])
                assertEquals(ListExtras.Places(alsoIn = listOf("Home")), extras.placeLines().first()[original.id])

                delete()

                val heir = phone.itemsOf(home).single { it.id == row.id }
                assertNull(heir.sameItemId)
                assertEquals(from.name, heir.notes)
                assertNull(extras.placeLines().first()[row.id])
            }
        }

    @Test
    fun `ticking one row ticks the item's own rows, records it once and Undo takes it back`() =
        runTest {
            val phone = phone()
            val shop = phone.list("Shop").copy(listType = ListType.GROCERY).also { phone.lists.edit(it.key) { _ -> saveList(it) } }
            val party = phone.list("Party").copy(listType = ListType.GROCERY).also { phone.lists.edit(it.key) { _ -> saveList(it) } }
            val original = ListItem(name = "Lemons")
            phone.repository.addItems(shop) { _, _ -> listOf(original) }
            val history = RoomPurchaseHistoryStore(phone.db)
            val recorder = PurchaseHistoryRecorder(history, { phone.lists.isLinked(it, phone.account) }, { phone.now })
            val repository =
                ListRepository(phone.lists, phone.engine, phone.auth, clock = { phone.now }, purchased = recorder::record)
            val row = ListExtras(phone.lists, repository, phone.prefs) { phone.account }.showIn(original, party)!!

            val ticked = repository.toggle(party, row.id)!!
            recorder.toggled(party, ticked)
            assertTrue(phone.itemsOf(shop).single().isChecked)
            assertEquals(1, history.all().size)

            val unticked = repository.toggle(shop, original.id)!!
            recorder.toggled(shop, unticked)
            assertTrue(!phone.itemsOf(party).single().isChecked)
            assertTrue(history.all().isEmpty())
        }

    @Test
    fun `Undo puts every row back, the one that already disagreed too`() =
        runTest {
            val phone = phone()
            val shop = phone.list("Shop")
            val party = phone.list("Party")
            val original = ListItem(name = "Lemons")
            phone.repository.addItems(shop) { _, _ -> listOf(original) }
            val row = phone.extras().showIn(original, party)!!
            phone.lists.edit(shop.key) { _ -> saveItem(item(original.id)!!.copy(isChecked = true)) }

            val was = phone.repository.rowsOf(row)
            phone.repository.toggle(party, row.id)
            phone.repository.undoTick(party, row.id, was, done = true)

            assertTrue(phone.itemsOf(shop).single().isChecked)
            assertTrue(!phone.itemsOf(party).single().isChecked)
        }

    @Test
    fun `a scheduled reset unticks the item's other own rows and keeps what was bought`() =
        runTest {
            val phone = phone()
            val shop = phone.list("Shop").copy(listType = ListType.GROCERY).also { phone.lists.edit(it.key) { _ -> saveList(it) } }
            val weekly = phone.list("Weekly").copy(listType = ListType.GROCERY).also { phone.lists.edit(it.key) { _ -> saveList(it) } }
            val original = ListItem(name = "Lemons")
            phone.repository.addItems(shop) { _, _ -> listOf(original) }
            val history = RoomPurchaseHistoryStore(phone.db)
            val recorder = PurchaseHistoryRecorder(history, { phone.lists.isLinked(it, phone.account) }, { phone.now })
            var now = phone.now
            val repository = ListRepository(phone.lists, phone.engine, phone.auth, clock = { now }, purchased = recorder::record)
            val row = ListExtras(phone.lists, repository, phone.prefs) { phone.account }.showIn(original, weekly)!!
            repository.toggle(weekly, row.id)
            val bought = history.all()

            now = now.plusSeconds(3_600)
            repository.resetForNewCycle(weekly, now.minusSeconds(60))

            assertTrue(!phone.itemsOf(weekly).single().isChecked)
            assertTrue(!phone.itemsOf(shop).single().isChecked)
            assertEquals(bought, history.all())
        }

    @Test
    fun `a price or cost written to a linked row goes to its item, and clearing it clears the item's`() =
        runTest {
            val phone = phone()
            val shop = phone.list("Shop")
            val party = phone.list("Party")
            val original = ListItem(name = "Cake")
            phone.repository.addItems(shop) { _, _ -> listOf(original) }
            val row = phone.extras().showIn(original, party)!!

            phone.repository.editItem(party, row.id) { it.copy(costMinor = 900, currency = "GBP") }
            assertEquals(900L, phone.itemsOf(shop).single().costMinor)
            assertNull(phone.itemsOf(party).single().costMinor)

            phone.repository.editItem(party, row.id) { it.copy(name = "Big cake") }
            assertEquals(900L, phone.itemsOf(shop).single().costMinor)

            phone.repository.editItem(party, row.id) { it.copy(costMinor = null, currency = null) }
            assertNull(phone.itemsOf(shop).single().costMinor)
        }
}
