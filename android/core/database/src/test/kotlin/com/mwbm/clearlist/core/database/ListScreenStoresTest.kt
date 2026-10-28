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
}
