package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.PurchaseRecord
import com.mwbm.clearlist.core.featureslogic.ShoppingPath
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration

/**
 * What the list screen reads and the stores it writes besides the list: the copy an account sees by id (also once
 * it is shared in place), its items and photo badges, the household, purchase history and learned routes.
 */
@RunWith(AndroidJUnit4::class)
class ListScreenStoresTest : DatabaseTest() {
    private val store by lazy { RoomListStore(db) }
    private val personal = ClearList(id = id(1), name = "Groceries", listType = ListType.GROCERY, createdAt = T0, updatedAt = T0)
    private val sharedA =
        ClearList(
            id = id(2),
            name = "Party",
            isSharedRemotely = true,
            sharedAccountScope = ACCOUNT_A,
            shareRole = ShareRole.EDITOR,
            createdAt = T0,
            updatedAt = T0,
        )
    private val milk = ListItem(id = id(10), name = "Milk", sortOrder = 1, createdAt = T0)
    private val eggs = ListItem(id = id(11), name = "Eggs", sortOrder = 0, createdAt = T0)

    @Test
    fun `a list is followed by id as the account sees it, personal or its own shared copy`() =
        runTest {
            store.insertList(personal, listOf(milk))
            store.insertList(sharedA)
            store.insertList(sharedA.copy(name = "B's party", sharedAccountScope = ACCOUNT_B))

            assertEquals("Groceries", store.observeList(personal.id, ACCOUNT_A).first()?.name)
            assertEquals("Groceries", store.observeList(personal.id, ClearList.GUEST_SCOPE).first()?.name)
            assertEquals("Party", store.observeList(sharedA.id, ACCOUNT_A).first()?.name)
            assertEquals("B's party", store.observeList(sharedA.id, ACCOUNT_B).first()?.name)
            // A guest sees no shared copy, and nobody sees a list that isn't here.
            assertNull(store.observeList(sharedA.id, ClearList.GUEST_SCOPE).first())
            assertNull(store.observeList(id(99), ACCOUNT_A).first())
        }

    @Test
    fun `due items are the open ones with a date, on the lists the account sees that aren't archived or templates`() =
        runTest {
            val soon = T0.plus(Duration.ofHours(2))
            val later = T0.plus(Duration.ofDays(2))
            store.insertList(
                personal,
                listOf(
                    milk.copy(dueDate = later),
                    eggs.copy(dueDate = soon, isChecked = true),
                    ListItem(id = id(13), name = "Bread", createdAt = T0),
                ),
            )
            store.insertList(sharedA, listOf(ListItem(id = id(14), name = "Cake", dueDate = soon, createdAt = T0)))
            store.insertList(
                sharedA.copy(name = "B's party", sharedAccountScope = ACCOUNT_B),
                listOf(ListItem(id = id(15), name = "B's cake", dueDate = soon, createdAt = T0)),
            )
            val archived = personal.copy(id = id(3), name = "Old", isArchived = true)
            store.insertList(archived, listOf(ListItem(id = id(16), name = "Old", dueDate = soon, createdAt = T0)))
            val template = personal.copy(id = id(4), name = "Weekly", isTemplate = true)
            store.insertList(template, listOf(ListItem(id = id(17), name = "Weekly", dueDate = soon, createdAt = T0)))

            val forA = store.dueItems(ACCOUNT_A).first()
            assertEquals(listOf("Cake" to "Party", "Milk" to "Groceries"), forA.map { (item, list) -> item.name to list.name })
            assertEquals(later, forA.last().first.dueDate)
            assertEquals(listOf("Milk"), store.dueItems(ClearList.GUEST_SCOPE).first().map { it.first.name })

            // Ticked, it leaves.
            store.edit(personal.key) { saveItem(milk.copy(dueDate = later, isChecked = true)) }
            assertEquals(listOf("Cake"), store.dueItems(ACCOUNT_A).first().map { it.first.name })
        }

    @Test
    fun `a list shared in place is still followed, with its items, and its deletion ends it`() =
        runTest {
            store.insertList(personal, listOf(milk))
            store.observeList(personal.id, ACCOUNT_A).test {
                assertNull(checkNotNull(awaitItem()).sharedAccountScope)
                val shared = personal.copy(isSharedRemotely = true, sharedAccountScope = ACCOUNT_A, shareRole = ShareRole.OWNER)
                db.clearListDao().moveToScope(personal.id, PERSONAL_SCOPE, ACCOUNT_A)
                db.clearListDao().upsert(shared.toEntity())
                var latest = awaitItem()
                while (latest?.sharedAccountScope != ACCOUNT_A) latest = awaitItem()
                assertEquals(personal.id, latest.id)
                assertEquals(listOf("Milk"), store.observeItems(shared.key).first().map { it.name })
                store.edit(shared.key) { deleteList() }
                while (latest != null) latest = awaitItem()
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `a copy's items come in their stored order, and the rows with a photo are known without the image`() =
        runTest {
            store.insertList(personal, listOf(milk, eggs))
            store.insertList(sharedA, listOf(milk.copy(id = id(12), name = "Party milk")))
            db.listItemDao().upsertPhoto(ListItemPhotoEntity(PERSONAL_SCOPE, milk.id, byteArrayOf(1, 2, 3)))

            assertEquals(listOf("Eggs", "Milk"), store.observeItems(personal.key).first().map { it.name })
            assertEquals(listOf("Party milk"), store.observeItems(sharedA.key).first().map { it.name })
            assertEquals(setOf(milk.id), store.observeItemIdsWithPhotos(personal.key).first())
            assertTrue(store.observeItemIdsWithPhotos(sharedA.key).first().isEmpty())

            store.observeItems(personal.key).test {
                assertEquals(2, awaitItem().size)
                store.edit(personal.key) { deleteItem(eggs.id) }
                assertEquals(listOf("Milk"), awaitItem().map { it.name })
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `the household comes oldest first`() =
        runTest {
            val me = HouseholdMember(id = id(20), name = "Me", isCurrentUser = true, createdAt = T0.plusSeconds(60))
            val sam = HouseholdMember(id = id(21), name = "Sam", createdAt = T0)
            db.householdMemberDao().upsert(me.toEntity())
            db.householdMemberDao().upsert(sam.toEntity())
            assertEquals(listOf("Sam", "Me"), store.householdMembers().first().map { it.name })
        }

    @Test
    fun `purchase history is kept by name and taken back by the recorder`() =
        runTest {
            val history = RoomPurchaseHistoryStore(db)
            var now = T0
            val recorder = PurchaseHistoryRecorder(history) { now }
            val item = milk.copy(name = "  Milk ", quantity = 2.0, unit = "L")

            recorder.toggled(personal, item.withChecked(true, null, now))
            history.save(PurchaseRecord.create("Bread", 1.0, "each", T0, listName = "Groceries"))
            assertEquals(listOf("milk"), history.records("MILK ").map { it.itemName })
            assertEquals("Groceries", history.records("milk").single().listName)
            assertEquals(2, history.all().size)

            now += Duration.ofMinutes(5)
            recorder.toggled(personal, item.withChecked(false, null, now))
            assertTrue(history.records("milk").isEmpty())
            assertEquals(listOf("bread"), history.all().map { it.itemName })
        }

    @Test
    fun `a learned route is found by the store's name, trimmed and in any case`() =
        runTest {
            val layout = LearnedStoreLayout("groceries", listOf("dairy", "produce"), 0.9, 4, T0)
            db.aisleMemoryDao().upsertLayout(layout.toEntity(id(30)))
            val routes = RoomAisleMemoryStore(db)
            assertEquals(layout, routes.learnedLayout(" Groceries "))
            assertNull(routes.learnedLayout("Party"))
        }

    /** Settings ▸ Data (iOS `refreshHistoryCount` and `clearHistory`, ViewsSettingsView.swift:942-957). */
    @Test
    fun `Settings counts only list check-offs, follows them, and Clear removes every record`() =
        runTest {
            val history = RoomPurchaseHistoryStore(db)
            history.checkOffCount().test {
                assertEquals(0, awaitItem())
                history.save(PurchaseRecord.create("Milk", 1.0, "each", T0, listName = "Groceries"))
                assertEquals(1, awaitItem())
                // A receipt line an older iOS build wrote: kept, but not counted.
                history.save(PurchaseRecord(itemName = "eggs", quantity = 1.0, unit = "each", purchasedAt = T0, storeName = "Tesco"))
                expectNoEvents()
                history.save(PurchaseRecord.create("Bread", 1.0, "each", T0, listName = "Weekly"))
                assertEquals(2, awaitItem())
                history.clear()
                assertEquals(0, awaitItem())
            }
            assertEquals(emptyList<PurchaseRecord>(), history.all())
        }

    /** Settings ▸ Learned Shopping Routes (iOS `@Query` by `lastUpdatedAt` and `AisleMemoryService.deleteLayout`). */
    @Test
    fun `Settings follows the learned routes newest first, and Reset forgets a route with its trips`() =
        runTest {
            val routes = RoomAisleMemoryStore(db)
            repeat(3) { trip ->
                routes.recordPath(ShoppingPath("Aldi", listOf("produce", "dairy"), 5, T0.plusSeconds(trip * 60L)))
                routes.recordPath(ShoppingPath(" Tesco ", listOf("dairy", "frozen"), 5, T0.plusSeconds(3600L + trip * 60)))
            }
            routes.layouts().test {
                assertEquals(listOf("tesco", "aldi"), awaitItem().map { it.storeName })
                routes.deleteLayout("  TESCO")
                assertEquals(listOf("aldi"), awaitItem().map { it.storeName })
            }
            assertEquals(emptyList<Any>(), db.aisleMemoryDao().paths("tesco"))
            assertEquals(3, db.aisleMemoryDao().paths("aldi").size)
            // Learned afresh: one trip isn't enough.
            routes.recordPath(ShoppingPath("Tesco", listOf("dairy", "frozen"), 5, T0.plusSeconds(7200)))
            assertNull(routes.learnedLayout("tesco"))
        }
}
