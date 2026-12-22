package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.StoredItem
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import com.mwbm.clearlist.core.database.entity.RecipeEntity
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMode
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSettlementSnapshot
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** The engine's store on Room: what a scope can reach, sharing in place, and Stop Sharing's re-keying. */
@RunWith(AndroidJUnit4::class)
class RoomSharedListStoreTest : DatabaseTest() {
    private val store by lazy { RoomSharedListStore(db) }
    private val listId = id(1)
    private val personal = ClearList(id = id(2), name = "Mine", createdAt = T0, updatedAt = T0)

    private fun shared(
        scope: String,
        name: String = "Shared",
        role: ShareRole = ShareRole.EDITOR,
    ) = ClearList(
        id = listId,
        name = name,
        isSharedRemotely = true,
        sharedAccountScope = scope,
        shareRole = role,
        createdAt = T0,
        updatedAt = T0,
    )

    private fun item(
        n: Int,
        name: String,
    ) = ListItem(id = id(100 + n), name = name, sortOrder = n, createdAt = T0)

    private suspend fun put(
        list: ClearList,
        vararg items: ListItem,
    ) {
        store.saveList(list)
        val scope = list.sharedAccountScope ?: ACCOUNT_A
        items.forEach { store.saveItem(list.id, it, scope) }
    }

    private fun photo(
        scope: String,
        itemId: UUID,
        byte: Int,
    ) = ListItemPhotoEntity(scope, itemId, ByteArray(64) { byte.toByte() })

    @Test
    fun `each account reaches its own copy of a shared list and never the other's`() =
        runTest {
            val milkA = item(1, "Milk (A)")
            val milkB = milkA.copy(name = "Milk (B)")
            put(shared(ACCOUNT_A, "A's copy"), milkA)
            put(shared(ACCOUNT_B, "B's copy"), milkB)

            assertEquals("A's copy", store.list(listId, ACCOUNT_A)?.name)
            assertEquals("B's copy", store.list(listId, ACCOUNT_B)?.name)
            assertEquals(listOf("Milk (A)"), store.items(listId, ACCOUNT_A).map { it.name })
            assertEquals(StoredItem(milkB, listId), store.item(milkA.id, ACCOUNT_B))

            // Writes for B change only B's rows.
            store.saveItem(listId, milkB.copy(quantity = 3.0), ACCOUNT_B)
            store.setAddedBy(milkA.id, "Jo", ACCOUNT_B)
            assertEquals(1.0, store.item(milkA.id, ACCOUNT_A)?.item?.quantity)
            assertNull(store.item(milkA.id, ACCOUNT_A)?.item?.addedBy)
            assertEquals("Jo", store.item(milkA.id, ACCOUNT_B)?.item?.addedBy)
            store.deleteItem(milkA.id, ACCOUNT_B)
            assertNull(store.item(milkA.id, ACCOUNT_B))
            assertNotNull(store.item(milkA.id, ACCOUNT_A))
            store.deleteList(listId, ACCOUNT_B)
            assertNull(store.list(listId, ACCOUNT_B))
            assertEquals("A's copy", store.list(listId, ACCOUNT_A)?.name)
            assertEquals(1, store.items(listId, ACCOUNT_A).size)
        }

    @Test
    fun `personal lists are everyone's, shared copies only their account's, and a guest sees no shared copy`() =
        runTest {
            val tea = item(1, "Tea")
            put(personal, tea)
            put(shared(ACCOUNT_A))

            assertEquals("Mine", store.list(personal.id, ACCOUNT_B)?.name)
            assertEquals("Mine", store.list(personal.id, ClearList.GUEST_SCOPE)?.name)
            assertEquals(listOf("Tea"), store.items(personal.id, ACCOUNT_B).map { it.name })
            assertNull(store.list(listId, ClearList.GUEST_SCOPE))
            assertNull(store.list(listId, ACCOUNT_B))
            assertTrue(store.items(listId, ACCOUNT_B).isEmpty())
            // An item of a personal list is never a shared item (iOS `fetchItem`).
            assertNull(store.item(tea.id, ACCOUNT_A))
            assertEquals(listOf(listId), store.sharedLists(ACCOUNT_A).map { it.id })
            assertTrue(store.sharedLists(ClearList.GUEST_SCOPE).isEmpty())
            assertEquals(setOf(personal.id, listId), store.allLists().map { it.id }.toSet())
        }

    @Test
    fun `nothing is saved onto a list that has gone`() =
        runTest {
            store.saveItem(listId, item(1, "Milk"), ACCOUNT_A)
            assertTrue(store.items(listId, ACCOUNT_A).isEmpty())
            put(shared(ACCOUNT_A))
            store.deleteList(listId, ACCOUNT_A)
            store.saveItem(listId, item(1, "Milk"), ACCOUNT_A)
            assertNull(store.item(item(1, "Milk").id, ACCOUNT_A))
        }

    @Test
    fun `recording who added an item changes nothing else`() =
        runTest {
            val milk = item(1, "Milk").copy(quantity = 2.0, notes = "Oat")
            put(shared(ACCOUNT_A), milk)
            store.setAddedBy(milk.id, "Sam", ACCOUNT_A)
            assertEquals(milk.copy(addedBy = "Sam"), store.item(milk.id, ACCOUNT_A)?.item)
        }

    @Test
    fun `an update changes the row as stored now, on the copy it names only, keeping its photo`() =
        runTest {
            val milk = item(1, "Milk").copy(addedBy = "Jo", isChecked = true)
            put(shared(ACCOUNT_A, "A's copy"), milk)
            put(shared(ACCOUNT_B, "B's copy"), milk.copy(name = "Milk (B)"))
            put(personal, item(2, "Tea"))
            put(shared(ACCOUNT_A).copy(id = id(3), name = "Other"), item(4, "Bread"))
            db.listItemDao().upsertPhoto(photo(ACCOUNT_A, milk.id, 7))

            assertEquals("A's copy!", store.updateList(listId, ACCOUNT_A) { it.copy(name = it.name + "!") }?.name)
            assertEquals("A's copy!", store.list(listId, ACCOUNT_A)?.name)
            assertEquals("B's copy", store.list(listId, ACCOUNT_B)?.name)
            assertEquals(milk.copy(name = "Oat milk"), store.updateItem(listId, milk.id, ACCOUNT_A) { it.copy(name = "Oat milk") })
            assertEquals(StoredItem(milk.copy(name = "Oat milk"), listId), store.item(milk.id, ACCOUNT_A))
            assertEquals("Milk (B)", store.items(listId, ACCOUNT_B).single().name)
            assertEquals(photo(ACCOUNT_A, milk.id, 7), db.listItemDao().photo(ACCOUNT_A, milk.id))
            // A personal list's item is updated through its list, as `items` reaches it.
            assertEquals("Green tea", store.updateItem(personal.id, id(102), ACCOUNT_B) { it.copy(name = "Green tea") }?.name)

            // Gone, or not of that list: nothing is written.
            assertNull(store.updateList(id(9), ACCOUNT_A) { it.copy(name = "New") })
            assertNull(store.updateItem(listId, id(102), ACCOUNT_A) { it.copy(name = "Moved") })
            assertNull(store.updateItem(listId, id(104), ACCOUNT_A) { it.copy(name = "Moved") })
            assertEquals("Bread", store.items(id(3), ACCOUNT_A).single().name)
            assertNull(store.updateItem(listId, id(199), ACCOUNT_A) { it.copy(name = "New") })
            assertNull(store.list(id(9), ACCOUNT_A))
            assertEquals("Green tea", store.items(personal.id, ACCOUNT_A).single().name)
            // An update can't move a row to another copy.
            assertTrue(
                failureOf { store.updateList(listId, ACCOUNT_A) { it.copy(sharedAccountScope = ACCOUNT_B) } } is IllegalArgumentException,
            )
            assertEquals("B's copy", store.list(listId, ACCOUNT_B)?.name)
        }

    @Test
    fun `sharing a personal list in place takes its items, photos and recipes into the account's scope`() =
        runTest {
            val milk = item(1, "Milk")
            val list = personal.copy(id = listId)
            put(list, milk)
            db.listItemDao().upsertPhoto(photo(PERSONAL_SCOPE, milk.id, 7))
            db.recipeDao().upsert(RecipeEntity(id = id(50), name = "Pancakes", listAccountScope = PERSONAL_SCOPE, listId = listId))

            store.saveList(list.copy(isSharedRemotely = true, sharedAccountScope = ACCOUNT_A, shareRole = ShareRole.OWNER))

            assertNull(db.clearListDao().list(PERSONAL_SCOPE, listId))
            assertEquals(ShareRole.OWNER, store.list(listId, ACCOUNT_A)?.shareRole)
            assertEquals(StoredItem(milk, listId), store.item(milk.id, ACCOUNT_A))
            assertEquals(photo(ACCOUNT_A, milk.id, 7), db.listItemDao().photo(ACCOUNT_A, milk.id))
            assertEquals(ACCOUNT_A, db.recipeDao().recipe(id(50))?.listAccountScope)
            // Another account sees neither the list nor a personal copy of it.
            assertNull(store.list(listId, ACCOUNT_B))
        }

    @Test
    fun `stop sharing gives the list and its items new ids and loses no photo or recipe`() =
        runTest {
            val milk = item(1, "Milk").copy(addedBy = "Jo", notes = "Oat")
            val eggs = item(2, "Eggs")
            val bread = item(3, "Bread")
            put(shared(ACCOUNT_A, role = ShareRole.OWNER), milk, eggs, bread)
            // B's copy of the same list must not be touched.
            put(shared(ACCOUNT_B), milk)
            db.listItemDao().upsertPhoto(photo(ACCOUNT_A, milk.id, 1))
            db.listItemDao().upsertPhoto(photo(ACCOUNT_A, eggs.id, 2))
            db.listItemDao().upsertPhoto(photo(ACCOUNT_B, milk.id, 9))
            db.recipeDao().upsert(RecipeEntity(id = id(50), name = "Pancakes", listAccountScope = ACCOUNT_A, listId = listId))
            db.recipeDao().upsert(RecipeEntity(id = id(51), name = "Omelette", listAccountScope = ACCOUNT_A, listId = listId))
            val detached =
                store.list(listId, ACCOUNT_A)!!.copy(
                    id = id(9),
                    isSharedRemotely = false,
                    sharedAccountScope = null,
                    shareRole = null,
                    shareOwnerId = null,
                )

            store.rekeyList(listId, ACCOUNT_A, detached)

            assertNull(store.list(listId, ACCOUNT_A))
            assertEquals(detached, store.list(detached.id, ACCOUNT_A))
            val items = store.items(detached.id, ACCOUNT_A)
            assertEquals(listOf("Milk", "Eggs", "Bread"), items.map { it.name })
            assertTrue(items.none { it.id in setOf(milk.id, eggs.id, bread.id) })
            // Every field but the id is kept.
            assertEquals(milk, items[0].copy(id = milk.id))
            // Each photo moved with its item.
            assertEquals(photo(PERSONAL_SCOPE, items[0].id, 1), db.listItemDao().photo(PERSONAL_SCOPE, items[0].id))
            assertEquals(photo(PERSONAL_SCOPE, items[1].id, 2), db.listItemDao().photo(PERSONAL_SCOPE, items[1].id))
            assertNull(db.listItemDao().photo(PERSONAL_SCOPE, items[2].id))
            assertNull(db.listItemDao().photo(ACCOUNT_A, milk.id))
            // Both recipes now belong to the personal copy.
            listOf(id(50), id(51)).forEach {
                val recipe = db.recipeDao().recipe(it)
                assertEquals(PERSONAL_SCOPE, recipe?.listAccountScope)
                assertEquals(detached.id, recipe?.listId)
            }
            // B's copy is as it was.
            assertEquals(listOf(milk), store.items(listId, ACCOUNT_B))
            assertEquals(photo(ACCOUNT_B, milk.id, 9), db.listItemDao().photo(ACCOUNT_B, milk.id))
        }

    @Test
    fun `a stop sharing that fails half way changes nothing`() =
        runTest {
            val milk = item(1, "Milk")
            put(shared(ACCOUNT_A, role = ShareRole.OWNER), milk)
            db.listItemDao().upsertPhoto(photo(ACCOUNT_A, milk.id, 1))
            // The new id is taken, so the list's re-key fails after its items were re-keyed.
            put(personal)
            val detached = shared(ACCOUNT_A).copy(id = personal.id, isSharedRemotely = false, sharedAccountScope = null, shareRole = null)

            val failure = failureOf { store.rekeyList(listId, ACCOUNT_A, detached) }

            assertNotNull(failure)
            assertEquals(listOf(milk), store.items(listId, ACCOUNT_A))
            assertEquals(photo(ACCOUNT_A, milk.id, 1), db.listItemDao().photo(ACCOUNT_A, milk.id))
            assertEquals("Mine", store.list(personal.id, ACCOUNT_A)?.name)
        }

    @Test
    fun `stop sharing reaches only the caller's copy`() =
        runTest {
            put(shared(ACCOUNT_B), item(1, "Milk"))
            store.rekeyList(listId, ACCOUNT_A, personal.copy(id = id(9)))
            assertNull(store.list(id(9), ACCOUNT_A))
            assertNotEquals(null, store.list(listId, ACCOUNT_B))
            assertEquals(1, store.items(listId, ACCOUNT_B).size)
        }

    /**
     * The tree's store calls (M5 design §8): sharing a personal tree moves every list (and its items and photos) to the
     * account's scope at once, Stop Sharing re-keys the whole tree with the ids it's given, keeping its shape, and a
     * subtree is deleted with its items.
     */
    @Test
    fun `subtree deletes, tree rekeys and scope moves are one transaction each`() =
        runTest {
            val trip = ClearList(id = id(10), name = "Italy", layout = "itinerary", createdAt = T0, updatedAt = T0)
            val rome =
                ClearList(
                    id = id(11),
                    name = "Rome",
                    layout = "itinerary",
                    parentListId = trip.id,
                    rootListId = trip.id,
                    createdAt = T0,
                    updatedAt = T0,
                )
            val sub = rome.copy(id = id(12), name = "Trastevere", parentListId = rome.id)
            val plan = item(1, "Colosseum")
            put(trip)
            put(rome, plan)
            put(sub)
            db.listItemDao().upsertPhoto(photo(PERSONAL_SCOPE, plan.id, 3))
            assertEquals(listOf(trip.id, rome.id, sub.id), store.listsInTree(trip.id, ACCOUNT_A).map { it.id }.sortedBy { it.toString() })

            fun shared(list: ClearList) = list.copy(isSharedRemotely = true, sharedAccountScope = ACCOUNT_A, shareRole = ShareRole.OWNER)
            store.saveLists(listOf(trip, rome, sub).map(::shared))
            assertEquals(ACCOUNT_A, store.list(rome.id, ACCOUNT_A)?.sharedAccountScope)
            assertEquals(listOf(plan), store.items(rome.id, ACCOUNT_A))
            assertEquals(photo(ACCOUNT_A, plan.id, 3), db.listItemDao().photo(ACCOUNT_A, plan.id))

            // Stop Sharing: personal again, new ids, the shape kept under them.
            val renamed = mapOf(trip.id to id(20), rome.id to id(21), sub.id to id(22), plan.id to id(120))

            fun detached(list: ClearList) =
                list.copy(
                    id = renamed.getValue(list.id),
                    parentListId = list.parentListId?.let(renamed::getValue),
                    rootListId = list.rootListId?.let(renamed::getValue),
                )
            store.rekeyTree(ACCOUNT_A, listOf(trip, rome, sub).map { it.id to detached(it) }, renamed)
            assertNull(store.list(rome.id, ACCOUNT_A))
            assertEquals(detached(rome), store.list(id(21), ACCOUNT_A))
            assertEquals(listOf(plan.copy(id = id(120))), store.items(id(21), ACCOUNT_A))
            assertEquals(photo(PERSONAL_SCOPE, id(120), 3), db.listItemDao().photo(PERSONAL_SCOPE, id(120)))
            assertEquals(listOf(id(20), id(21), id(22)), store.listsInTree(id(20), ACCOUNT_A).map { it.id }.sortedBy { it.toString() })

            store.deleteSubtree(listOf(id(22), id(21)), ACCOUNT_A)
            assertEquals(listOf(id(20)), store.listsInTree(id(20), ACCOUNT_A).map { it.id })
            assertNull(db.listItemDao().item(PERSONAL_SCOPE, id(120)))
        }

    /**
     * Seams review S5: a list given new ids (Stop Sharing, a stop moved out or detached, a re-adoption) keeps its personal
     * bills and settlements, re-pointed in the same transaction (`bills.listId` has no foreign key), so its "Bills (n)" still
     * finds them; another list's are untouched.
     */
    @Test
    fun `personal bills follow a list that takes new ids`() =
        runTest {
            val bills = RoomBillStore(db) { T0 }
            val draft = BillDraft(currency = "GBP", lines = listOf(BillDraft.Line(name = "Pasta", quantity = 1, totalMinor = 1200)))

            suspend fun bill(list: UUID) =
                bills.create(draft, list, listOf(BillPerson.Me, BillPerson.Guest("Sam")), BillPerson.Me, BillMode.ONE_PAID)
            put(shared(ACCOUNT_A, role = ShareRole.OWNER), item(1, "Milk"))
            put(personal)
            val mine = bill(listId)
            val others = bill(personal.id)
            val settlement =
                bills.addSettlement(BillSettlementSnapshot.Party.Guest("Sam"), BillSettlementSnapshot.Party.Me, 600, "GBP", listId, mine.id)

            fun detached(id: UUID) =
                shared(ACCOUNT_A).copy(id = id, isSharedRemotely = false, sharedAccountScope = null, shareRole = null, shareOwnerId = null)
            store.rekeyTree(ACCOUNT_A, listOf(listId to detached(id(9))), emptyMap())

            assertEquals(listOf(mine.id), bills.bills(id(9)).map { it.id })
            assertTrue(bills.bills(listId).isEmpty())
            assertEquals(listOf(settlement), bills.settlements(id(9)).map { it.id })
            assertTrue(bills.settlements(listId).isEmpty())
            assertEquals(listOf(others.id), bills.bills(personal.id).map { it.id })

            // A single list's re-key does the same.
            store.rekeyList(id(9), PERSONAL_SCOPE, store.list(id(9), PERSONAL_SCOPE)!!.copy(id = id(8)))
            assertEquals(listOf(mine.id), bills.bills(id(8)).map { it.id })
            assertEquals(listOf(settlement), bills.settlements(id(8)).map { it.id })
            assertTrue(bills.bills(id(9)).isEmpty())
        }

    /** `TripHubRepository`'s writes (V2 P7): a copied trip or an accepted stay is stored whole or not at all. */
    @Test
    fun `a tree is saved in one transaction or not at all`() =
        runTest {
            store.saveTree(listOf(personal), mapOf(personal.id to listOf(item(1, "Milk"))), ACCOUNT_A)
            assertEquals(listOf("Milk"), store.items(personal.id, ACCOUNT_A).map { it.name })
            val gone = id(9)
            val failed =
                runCatching {
                    store.saveTree(
                        listOf(personal.copy(name = "Changed")),
                        mapOf(personal.id to listOf(item(1, "Oat milk")), gone to listOf(item(2, "Eggs"))),
                        ACCOUNT_A,
                    )
                }
            assertTrue(failed.isFailure)
            assertEquals("Mine", store.list(personal.id, ACCOUNT_A)?.name)
            assertEquals(listOf("Milk"), store.items(personal.id, ACCOUNT_A).map { it.name })
        }
}
