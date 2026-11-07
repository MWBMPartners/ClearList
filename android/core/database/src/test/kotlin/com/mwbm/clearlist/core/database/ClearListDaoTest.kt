package com.mwbm.clearlist.core.database

import androidx.room3.useReaderConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.bareItem
import com.mwbm.clearlist.core.database.Fixtures.bareList
import com.mwbm.clearlist.core.database.Fixtures.fullList
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.database.entity.ClearListEntity
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import com.mwbm.clearlist.core.database.entity.RecipeEntity
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClearListDaoTest : DatabaseTest() {
    private val lists get() = db.clearListDao()
    private val items get() = db.listItemDao()

    private suspend fun save(
        list: ClearList,
        vararg listItems: com.mwbm.clearlist.core.model.ListItem,
    ) {
        val entity = list.toEntity()
        lists.upsert(entity)
        items.upsertAll(listItems.map { it.toEntity(list.id, entity.accountScope) })
    }

    @Test
    fun `a list keeps every field`() =
        runTest {
            val list = fullList()
            save(list)

            assertEquals(list, lists.list(ACCOUNT_A, list.id)?.toDomain())
        }

    @Test
    fun `a personal list keeps its empty fields`() =
        runTest {
            val list = bareList()
            save(list)

            val stored = lists.list(PERSONAL_SCOPE, list.id)
            assertEquals(list, stored?.toDomain())
            assertNull(stored?.toDomain()?.sharedAccountScope)
        }

    @Test
    fun `ids are stored as lowercase text and instants as fixed-width UTC text`() =
        runTest {
            val upper = java.util.UUID.fromString("ABCDEF01-2345-4678-9ABC-DEF012345678")
            save(bareList(id = upper))

            val (id, createdAt) =
                db.useReaderConnection { connection ->
                    connection.usePrepared("SELECT id, createdAt FROM lists") { row ->
                        check(row.step())
                        row.getText(0) to row.getText(1)
                    }
                }
            assertEquals("abcdef01-2345-4678-9abc-def012345678", id)
            assertEquals("2026-10-28T09:15:30.123456789Z", createdAt)
        }

    @Test
    fun `two accounts' copies of one shared list and a personal list with the same id stay separate`() =
        runTest {
            val listId = id(1)
            save(fullList(listId, ACCOUNT_A).copy(name = "A's copy"), bareItem(id(20)).copy(name = "A's milk"))
            save(fullList(listId, ACCOUNT_B).copy(name = "B's copy"), bareItem(id(20)).copy(name = "B's milk"))
            save(bareList(listId, name = "Personal"))

            assertEquals("A's copy", lists.list(ACCOUNT_A, listId)?.name)
            assertEquals("B's copy", lists.list(ACCOUNT_B, listId)?.name)
            assertEquals("Personal", lists.list(PERSONAL_SCOPE, listId)?.name)
            assertEquals(3, lists.copies(listId).size)

            lists.delete(ACCOUNT_A, listId)

            assertNull(lists.list(ACCOUNT_A, listId))
            assertNull(items.item(ACCOUNT_A, id(20)))
            assertEquals("B's milk", items.item(ACCOUNT_B, id(20))?.name)
            assertEquals("Personal", lists.list(PERSONAL_SCOPE, listId)?.name)
        }

    @Test
    fun `saving a list again updates it in place and keeps its items`() =
        runTest {
            val list = bareList()
            save(list, bareItem())

            save(list.copy(name = "Renamed"))

            assertEquals("Renamed", lists.list(PERSONAL_SCOPE, list.id)?.name)
            assertEquals(listOf(bareItem().id), items.items(PERSONAL_SCOPE, list.id).map { it.id })
        }

    @Test
    fun `deleting a list deletes its items, their photos and its recipes`() =
        runTest {
            val list = fullList()
            save(list, bareItem())
            items.upsertPhoto(ListItemPhotoEntity(ACCOUNT_A, bareItem().id, byteArrayOf(1, 2, 3)))
            db.recipeDao().upsert(RecipeEntity(id = id(30), name = "Pancakes", listAccountScope = ACCOUNT_A, listId = list.id))

            assertEquals(1, lists.delete(ACCOUNT_A, list.id))

            assertEquals(emptyList<Any>(), items.items(ACCOUNT_A, list.id))
            assertNull(items.photo(ACCOUNT_A, bareItem().id))
            assertNull(db.recipeDao().recipe(id(30)))
        }

    @Test
    fun `sharing a list in place moves its items, photos and recipes to the account's scope`() =
        runTest {
            val list = bareList()
            save(list, bareItem())
            items.upsertPhoto(ListItemPhotoEntity(PERSONAL_SCOPE, bareItem().id, byteArrayOf(9)))
            db.recipeDao().upsert(RecipeEntity(id = id(30), listAccountScope = PERSONAL_SCOPE, listId = list.id))

            assertEquals(1, lists.moveToScope(list.id, fromScope = PERSONAL_SCOPE, toScope = ACCOUNT_A))
            lists.upsert(list.copy(isSharedRemotely = true, sharedAccountScope = ACCOUNT_A, shareRole = ShareRole.OWNER).toEntity())

            assertNull(lists.list(PERSONAL_SCOPE, list.id))
            assertEquals(ACCOUNT_A, lists.list(ACCOUNT_A, list.id)?.toDomain()?.sharedAccountScope)
            assertEquals(listOf(bareItem().id), items.items(ACCOUNT_A, list.id).map { it.id })
            assertEquals(listOf(9.toByte()), items.photo(ACCOUNT_A, bareItem().id)?.photoData?.toList())
            assertEquals(ACCOUNT_A, db.recipeDao().recipe(id(30))?.listAccountScope)
        }

    @Test
    fun `an account's lists are what it can see, as iOS isVisible says`() =
        runTest {
            save(bareList(id(1), name = "Personal"))
            save(fullList(id(2), ACCOUNT_A).copy(name = "A's shared", isArchived = false, isTemplate = false))
            save(fullList(id(3), ACCOUNT_B).copy(name = "B's shared", isArchived = false, isTemplate = false))

            lists.observeHomeLists(ACCOUNT_A).test {
                assertEquals(setOf("Personal", "A's shared"), awaitItem().map { it.name }.toSet())
            }
            lists.observeHomeLists(ClearList.GUEST_SCOPE).test {
                assertEquals(listOf("Personal"), awaitItem().map { it.name })
            }
            assertEquals(listOf("A's shared"), lists.sharedLists(ACCOUNT_A).map { it.name })
            assertEquals(emptyList<ClearListEntity>(), lists.sharedLists(ClearList.GUEST_SCOPE))
        }

    @Test
    fun `home shows pinned lists first, then the most recently updated, without archived lists or templates`() =
        runTest {
            save(bareList(id(1), name = "Old", updatedAt = T0))
            save(bareList(id(2), name = "New", updatedAt = T0.plusSeconds(60)))
            save(bareList(id(3), name = "Pinned", updatedAt = T0.minusSeconds(60)).copy(isPinned = true))
            save(bareList(id(4), name = "Archived", updatedAt = T0.plusSeconds(120)).copy(isArchived = true))
            save(bareList(id(5), name = "b template").copy(isTemplate = true))
            save(bareList(id(6), name = "A template").copy(isTemplate = true))

            lists.observeHomeLists(ACCOUNT_A).test { assertEquals(listOf("Pinned", "New", "Old"), awaitItem().map { it.name }) }
            lists.observeTemplates(ACCOUNT_A).test { assertEquals(listOf("A template", "b template"), awaitItem().map { it.name }) }
            lists.observeArchivedLists(ACCOUNT_A).test { assertEquals(listOf("Archived"), awaitItem().map { it.name }) }
        }

    @Test
    fun `removing a deleted account's data takes only its shared copies`() =
        runTest {
            save(bareList(id(1), name = "Personal"), bareItem(id(10)))
            save(fullList(id(2), ACCOUNT_A), bareItem(id(11)))
            save(fullList(id(3), ACCOUNT_B), bareItem(id(12)))

            assertEquals(1, lists.deleteSharedLists(ACCOUNT_A))

            assertEquals(setOf(id(1), id(3)), lists.allLists().map { it.id }.toSet())
            assertNull(items.item(ACCOUNT_A, id(11)))
            assertEquals(id(12), items.item(ACCOUNT_B, id(12))?.id)
        }

    @Test
    fun `a watched list emits when it changes`() =
        runTest {
            val list = bareList()
            lists.observeList(PERSONAL_SCOPE, list.id).test {
                assertNull(awaitItem())
                save(list)
                assertEquals(list, awaitItem()?.toDomain())
                save(list.copy(name = "Renamed"))
                assertEquals("Renamed", awaitItem()?.name)
                lists.delete(PERSONAL_SCOPE, list.id)
                assertNull(awaitItem())
            }
        }

    /**
     * Places and dates (M4, iOS `ClearList.place`, ModelsPlace.swift:68-84): the end and all six place fields round-trip;
     * a place needs its name and both coordinates; clearing it clears all six columns.
     */
    @Test
    fun `a list's place and end round-trip`() =
        runTest {
            val place = Place("Café Müller", "Zürich, Schweiz", 47.376887, 8.541694, "I6FD7B6A1B8C2D3E4", "Europe/Zurich")
            val list =
                bareList().copy(
                    eventDate = T0,
                    eventEndDate = T0.plusSeconds(3 * 86_400).plusNanos(5),
                    eventPlace = place.name,
                    place = place,
                )
            save(list)
            assertEquals(list, lists.list(PERSONAL_SCOPE, list.id)?.toDomain())

            // A half place (no longitude) reads as none, its stored fields left as they are.
            lists.upsert(list.toEntity().copy(placeLongitude = null))
            assertNull(lists.list(PERSONAL_SCOPE, list.id)?.toDomain()?.place)
            assertEquals("Café Müller", lists.list(PERSONAL_SCOPE, list.id)?.placeName)

            // Clearing the place clears all six.
            save(list.copy(place = null))
            val cleared = lists.list(PERSONAL_SCOPE, list.id)!!
            assertEquals(
                listOf<Any?>(null, null, null, null, null, null),
                listOf(
                    cleared.placeName,
                    cleared.placeAddress,
                    cleared.placeLatitude,
                    cleared.placeLongitude,
                    cleared.placeMapsId,
                    cleared.placeTimeZoneId,
                ),
            )
            assertEquals(list.eventEndDate, cleared.eventEndDate)
        }
}
